package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.banksystem.screen.widgets.BalanceHistoryChart;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.stockmarket.investment.InvestmentAccount;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentStatistics;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.screen.investment.InvestmentOrderPanel;
import net.kroia.stockmarket.screen.investment.InvestmentPortfolioView;
import net.kroia.stockmarket.screen.investment.InvestmentPositionPanel;
import net.kroia.stockmarket.screen.investment.InvestmentTradeScreen;
import net.kroia.stockmarket.screen.investment.InvestmentTradeView;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.UUID;

/**
 * SM-440: drives the investment trade view ({@link InvestmentTradeScreen}) on the game client with TestKit's
 * {@link Gui}. A {@link net.kroia.testkit.TestSuite.Side#CLIENT} suite, registered on the client only (DevBootstrap).
 * <p>
 * Needs the integrated server (sp): it creates a fixture market with book depth and funds the player's personal
 * investment account directly on the server, and restores the bank balance afterwards. Skips without the
 * ModUtilities GuiLocator, like {@link TradeScreenGuiTestSuite}.
 */
public class InvestmentScreenGuiTestSuite extends TestSuite {

    private static final int OPEN_TICKS = 100, DATA_TICKS = 40;
    private static final long WAIT_MS = 10_000;
    /** Raw market price of the fixture market. */
    private static final long PRICE = 10_000;
    /** Raw money moved into the main balance. */
    private static final long MAIN = 1_000_000;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.INVESTMENT_GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("trade_view_places_short_market_order", this::test_tradeView);
        // SM-441: portfolio view, history tables, sorting, statistics
        addTest("portfolio_opens_with_key_widgets", () -> portfolio(false, this::test_portfolioWidgets));
        addTest("portfolio_history_and_fills_after_closed_trade", () -> portfolio(true, this::test_portfolioHistory));
        addTest("portfolio_sorting_reorders_rows", () -> portfolio(false, this::test_portfolioSorting));
        addTest("portfolio_statistics_match_server", () -> portfolio(true, this::test_portfolioStatistics));
    }

    /** Everything the test sets up on the integrated server, and what it restores. */
    private static final class Setup {
        TestFixture fixture;
        ItemID market;
        int account;
        long bankBefore;
        Boolean enabledBefore;
    }

    /**
     * Opens the view on a fixture market with the player's funded account: the chart, market list, order and
     * position panels are there; Isolated with an amount and no isolated balance highlights Add and greys Submit;
     * after switching to Cross, Short + 1 + Submit opens a short position on the server, and the margin mode is then
     * fixed in the panel.
     */
    private TestResult test_tradeView() {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to fund the investment account");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Setup setup;
        try {
            setup = await(server.submit(() -> setUp(self)), WAIT_MS);
        } catch (RuntimeException e) {
            return fail("server setup failed: " + e.getMessage());
        }
        try {
            ItemID id = setup.market;
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, DATA_TICKS)) {
                Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
                if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, OPEN_TICKS))
                    return fail("fixture market " + id + " never reached the client");
            }
            Gui.onClient(() -> InvestmentTradeScreen.openScreen(id, -1));
            InvestmentTradeScreen screen = Gui.waitForScreen(InvestmentTradeScreen.class, OPEN_TICKS);
            if (screen == null) return fail("investment trade screen did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator");
            InvestmentTradeView view = screen.getView();
            if (!Gui.waitUntil(() -> view.getSnapshot() != null && id.equals(view.getShownMarket()), OPEN_TICKS))
                return fail("no snapshot or market: account " + view.getAccountNr() + ", market " + view.getShownMarket());
            if (view.getAccountNr() != setup.account)
                return fail("view shows account " + view.getAccountNr() + ", personal account is " + setup.account);
            if (!Gui.waitUntil(() -> view.getSnapshot().mainBalance() == MAIN, DATA_TICKS))
                return fail("main balance " + view.getSnapshot().mainBalance() + ", expected " + MAIN);

            InvestmentOrderPanel panel = view.getOrderPanel();
            for (GuiElement e : List.of(view.getChart(), view.getMarketList(), panel, view.getPositionPanel(),
                    panel.getLongButton(), panel.getShortButton(), panel.getSubmitButton(), panel.getAddButton()))
                if (node(e) == null) return fail("widget not shown: " + e.getClass().getSimpleName());
            if (panel.getLeverageButtons().isEmpty()) return fail("no leverage buttons");

            // isolated, 1 item, no isolated balance: Add is highlighted and Submit greyed
            String problem = click(panel.getMarginButtons()[0]);
            if (problem == null) problem = click(panel.getShortButton());
            if (problem == null) problem = clickText("+1");
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> panel.isAddHighlighted() && !panel.getSubmitButton().isInteractive(), DATA_TICKS))
                return fail("isolated without balance: Add highlighted " + panel.isAddHighlighted()
                        + ", submit interactive " + panel.getSubmitButton().isInteractive());

            // cross: the main balance covers it, the short goes through
            problem = click(panel.getMarginButtons()[1]);
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> panel.getSubmitButton().isInteractive(), DATA_TICKS))
                return fail("cross with a funded main balance: submit stays greyed (hint '" + panel.getHint().getText() + "')");
            problem = click(panel.getSubmitButton());
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> view.getLastResult() != null, OPEN_TICKS)) return fail("no answer to the order");
            if (view.getLastResult() != Result.SUCCESS) return fail("order refused: " + view.getLastResult());

            long size = await(server.submit(() -> {
                InvestmentAccount a = manager().getAccount(setup.account);
                InvestmentAccount.ItemState s = a == null ? null : a.items.get(id);
                return s == null ? 0L : s.size;
            }), WAIT_MS);
            if (size >= 0) return fail("server position size " + size + " after the short");
            if (!Gui.waitUntil(() -> !panel.getMarginButtons()[0].isInteractive() && !panel.getMarginButtons()[1].isInteractive(), DATA_TICKS))
                return fail("margin mode not fixed in the panel after the fill");
            return pass("short of " + size + " opened through the panel");
        } finally {
            Gui.close();
            try {
                await(server.submit(() -> tearDown(setup)), WAIT_MS);
            } catch (RuntimeException ignored) {
                // best effort: the fixture is gone with the world
            }
        }
    }

    // ── SM-441: portfolio view ───────────────────────────────────────────────

    /** What a portfolio test gets: the server, its setup and the open screen. */
    private record Ctx(MinecraftServer server, Setup setup, InvestmentTradeScreen screen, InvestmentPortfolioView view) {}

    @FunctionalInterface
    private interface PortfolioTest {
        TestResult run(Ctx ctx) throws Exception;
    }

    /**
     * Sets up the funded account on a fixture market, optionally trades one closed position (open long 1, close),
     * opens the screen on the Portfolio view, runs the test and cleans up (account paid out and its history removed,
     * bank balance and setting restored, market deleted).
     */
    private TestResult portfolio(boolean closedTrade, PortfolioTest test) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to fund the investment account");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Setup setup;
        try {
            setup = await(server.submit(() -> setUp(self)), WAIT_MS);
        } catch (RuntimeException e) {
            return fail("server setup failed: " + e.getMessage());
        }
        try {
            ItemID id = setup.market;
            if (closedTrade) {
                String problem = closedTrade(server, setup);
                if (problem != null) return fail(problem);
            }
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, DATA_TICKS)) {
                Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
                if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, OPEN_TICKS))
                    return fail("fixture market " + id + " never reached the client");
            }
            Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentTradeScreen(id, -1, true)));
            InvestmentTradeScreen screen = Gui.waitForScreen(InvestmentTradeScreen.class, OPEN_TICKS);
            if (screen == null) return fail("investment screen did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator");
            if (!screen.isPortfolioShown()) return fail("the screen did not start on the portfolio");
            InvestmentTradeView trade = screen.getView();
            if (!Gui.waitUntil(() -> trade.getSnapshot() != null && trade.getAccountNr() == setup.account, OPEN_TICKS))
                return fail("no snapshot of account " + setup.account + " (shown " + trade.getAccountNr() + ")");
            return test.run(new Ctx(server, setup, screen, screen.getPortfolio()));
        } catch (Exception e) {
            return fail("exception: " + e);
        } finally {
            Gui.close();
            try {
                await(server.submit(() -> tearDown(setup)), WAIT_MS);
            } catch (RuntimeException ignored) {
                // best effort: the fixture is gone with the world
            }
        }
    }

    /** Opens a long of 1 item at market and closes it again; waits for both fills. Returns a problem or null. */
    private String closedTrade(MinecraftServer server, Setup setup) {
        long scale = await(server.submit(() -> backend().BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor()), WAIT_MS);
        Result opened = await(server.submit(() -> manager().placeMarketOrder(setup.account, setup.market, scale, false,
                manager().snapshot(setup.account).leverages().get(0), null)), WAIT_MS);
        if (opened != Result.SUCCESS) return "opening order refused: " + opened;
        if (!waitServer(server, () -> positionSize(setup) > 0)) return "the long never filled";
        Result closed = await(server.submit(() -> manager().closePosition(setup.account, setup.market, null)), WAIT_MS);
        if (closed != Result.SUCCESS) return "close refused: " + closed;
        if (!waitServer(server, () -> {
            InvestmentHistory h = manager().getHistory(setup.account);
            return positionSize(setup) == 0 && h != null && h.unreadCount() > 0;
        })) return "the position never closed";
        return null;
    }

    private static long positionSize(Setup setup) {
        InvestmentAccount a = manager().getAccount(setup.account);
        InvestmentAccount.ItemState st = a == null ? null : a.items.get(setup.market);
        return st == null ? 0 : st.size;
    }

    /** Polls a server-side condition once every two ticks. */
    private boolean waitServer(MinecraftServer server, java.util.function.BooleanSupplier condition) {
        for (int i = 0; i < OPEN_TICKS / 2; i++) {
            if (await(server.submit(condition::getAsBoolean), WAIT_MS)) return true;
            Gui.waitTicks(2);
        }
        return false;
    }

    /** The portfolio's panels, lists and charts are on screen; the pending-orders tab is selected first. */
    private TestResult test_portfolioWidgets(Ctx c) {
        InvestmentPortfolioView v = c.view();
        for (GuiElement e : List.of(v.getDepositButton(), v.getPie(), v.getPositionsList(), v.getTabs(), v.getChart(), v.getStatsList()))
            if (node(e) == null) return fail("widget not shown: " + e.getClass().getSimpleName());
        if (node(c.screen().getView().getChart()) != null) return fail("the trade view's chart shows behind the portfolio");
        if (v.getTabs().getSelectedTab() != 0) return fail("selected tab " + v.getTabs().getSelectedTab() + ", expected Pending orders");
        if (!Gui.waitUntil(() -> v.getStatistics() != null, OPEN_TICKS)) return fail("no statistics from the server");
        if (v.getChart().getSeries().isEmpty()) return fail("profit chart has no Total line");
        return pass("account panel, pie chart, positions, tabs, profit chart and per-item list shown");
    }

    /**
     * After a closed trade the History tab lists it as the server has it, the Events tab lists the fills (unread
     * ones orange), and the trade view's Fills tab lists the opening and closing fill of the item.
     */
    private TestResult test_portfolioHistory(Ctx c) throws Exception {
        InvestmentPortfolioView v = c.view();
        List<InvestmentHistory.ClosedPosition> server = await(await(c.server().submit(() -> manager().historyPage(
                c.setup().account, InvestmentHistory.PageKind.CLOSED, 0, 50, false)), WAIT_MS), WAIT_MS).closed();
        if (server.size() != 1) return fail("server has " + server.size() + " closed positions, expected 1");
        String problem = click(v.getTabs().getTabTitleElement(1));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> v.getHistoryRows().size() == 1, OPEN_TICKS))
            return fail("history rows " + v.getHistoryRows().size() + ", server 1");
        if (!v.getHistoryRows().get(0).equals(server.get(0))) return fail("history row " + v.getHistoryRows().get(0) + " vs server " + server.get(0));

        problem = click(v.getTabs().getTabTitleElement(2));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> v.getEventRows().size() >= 2, OPEN_TICKS)) return fail("events " + v.getEventRows().size() + ", expected the two fills");
        if (v.getEventRows().stream().noneMatch(InvestmentPortfolioView.EventRow::unread)) return fail("no event shown unread");
        boolean read = waitServer(c.server(), () -> manager().getHistory(c.setup().account).unreadCount() == 0);
        if (!read) return fail("opening the Events tab did not mark the events read");

        Gui.onClient(() -> c.screen().showPortfolio(false));
        InvestmentPositionPanel panel = c.screen().getView().getPositionPanel();
        if (!Gui.waitUntil(() -> c.setup().market.equals(c.screen().getView().getShownMarket()), OPEN_TICKS))
            return fail("trade view does not show the fixture market");
        problem = click(panel.getTabs().getTabTitleElement(2));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> panel.getFillRows().size() == 2, OPEN_TICKS)) return fail("fills " + panel.getFillRows().size() + ", expected 2");
        return pass("history row equals the server's, events listed and marked read, 2 fills in the trade view");
    }

    /** Two limit entries at different prices: a click on the Price header sorts ascending, a second click descending. */
    private TestResult test_portfolioSorting(Ctx c) {
        long scale = await(c.server().submit(() -> backend().BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor()), WAIT_MS);
        // higher price placed first: the default order (Item, ties in placement order) is then descending, so the
        // first click has to reorder the rows
        for (long price : new long[]{PRICE * 9 / 10, PRICE * 8 / 10}) {
            Result r = await(c.server().submit(() -> manager().placeLimitOrder(c.setup().account, c.setup().market, scale, price,
                    false, manager().snapshot(c.setup().account).leverages().get(0), null)), WAIT_MS);
            if (r != Result.SUCCESS) return fail("limit entry at " + price + " refused: " + r);
        }
        InvestmentPortfolioView v = c.view();
        if (!Gui.waitUntil(() -> v.getShownPending().size() == 2, OPEN_TICKS)) return fail("pending rows " + v.getShownPending().size() + ", expected 2");
        final int priceColumn = 4;
        String problem = clickColumn(v.getPendingHeader(), priceColumn);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> prices(v).equals(List.of(PRICE * 8 / 10, PRICE * 9 / 10)), DATA_TICKS))
            return fail("after one click: prices " + prices(v) + ", expected ascending");
        problem = clickColumn(v.getPendingHeader(), priceColumn);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> prices(v).equals(List.of(PRICE * 9 / 10, PRICE * 8 / 10)), DATA_TICKS))
            return fail("after two clicks: prices " + prices(v) + ", expected descending");
        return pass("price column sorts the pending orders ascending, then descending");
    }

    private static List<Long> prices(InvestmentPortfolioView v) {
        return v.getShownPending().stream().map(InvestmentPortfolioView.PendingRow::price).toList();
    }

    /** The totals, the per-item rows and the chart lines are the server's statistics. */
    private TestResult test_portfolioStatistics(Ctx c) {
        InvestmentPortfolioView v = c.view();
        InvestmentStatistics server = await(await(c.server().submit(() -> manager().statistics(c.setup().account, 0,
                System.currentTimeMillis())), WAIT_MS), WAIT_MS);
        if (server.closedPositions() != 1) return fail("server statistics: " + server.closedPositions() + " closed positions");
        if (!Gui.waitUntil(() -> v.getStatistics() != null && v.getStatistics().closedPositions() == 1, OPEN_TICKS))
            return fail("no statistics with the closed trade on the client");
        InvestmentStatistics shown = v.getStatistics();
        if (shown.won() != server.won() || shown.lost() != server.lost() || shown.realized() != server.realized()
                || shown.paidIn() != server.paidIn() || shown.unrealized() != server.unrealized())
            return fail("client " + shown.won() + "/" + shown.lost() + "/" + shown.realized() + "/" + shown.paidIn()
                    + " vs server " + server.won() + "/" + server.lost() + "/" + server.realized() + "/" + server.paidIn());
        String closedText = Gui.onClient(() -> v.getTotalValues()[0].getText());
        if (!closedText.startsWith("1 ")) return fail("closed positions shown as '" + closedText + "'");
        String realizedText = Gui.onClient(() -> v.getTotalValues()[5].getText());
        if (!realizedText.contains(MoneyFormat.format(Math.abs(server.realized()))))
            return fail("realized shown as '" + realizedText + "', server " + MoneyFormat.format(server.realized()));
        if (v.getStatRows().size() != server.items().size()) return fail("per-item rows " + v.getStatRows().size() + " vs " + server.items().size());
        if (v.getStatRows().get(0).trades() != 1 || v.getStatRows().get(0).realized() != server.realized())
            return fail("item row " + v.getStatRows().get(0));
        List<BalanceHistoryChart.LineSeries> series = v.getChart().getSeries();
        if (series.size() != server.items().size() + 1) return fail("chart lines " + series.size() + ", expected items + Total");
        BalanceHistoryChart.LineSeries total = series.get(series.size() - 1);
        if (total.color != 0xFFFFD700) return fail("Total line colour " + Integer.toHexString(total.color));
        double last = total.points.get(total.points.size() - 1).value();
        if (Math.abs(last - (double) server.totalProfit() / MoneyFormat.SCALE) > 1e-6)
            return fail("Total line ends at " + last + ", server total profit " + server.totalProfit());
        return pass("totals, per-item row and chart lines match the server's statistics");
    }

    /** Clicks a header column the way a player does. */
    private static String clickColumn(net.kroia.modutilities.gui.elements.SortableListHeader<?> header, int column) {
        GuiNode n = node(header);
        if (n == null) return "header not on screen";
        // node coordinates are scaled by the ModUtilities gui scale, the column geometry is not
        double scale = header.getWidth() > 0 ? (double) n.width() / header.getWidth() : 1;
        Gui.click(n.x() + (header.getColumnX(column) + header.getColumnWidth(column) / 2.0) * scale, n.centerY(), 0);
        Gui.waitTicks(2);
        return null;
    }

    // ── server side (integrated server thread) ───────────────────────────────

    private static StockMarketModBackend.ServerInstances backend() {
        return StockMarketModBackend.getServerInstances();
    }

    private static InvestmentManager manager() {
        return backend().INVESTMENT_MANAGER;
    }

    private static IServerBank currencyBank(int account) {
        var backend = backend();
        IServerBankAccount a = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(account);
        if (a == null) throw new IllegalStateException("no bank account " + account);
        IServerBank bank = a.getOrCreateBank(backend.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID());
        if (bank == null) throw new IllegalStateException("no currency bank in account " + account);
        return bank;
    }

    /** Fixture market with depth at {@link #PRICE}, investments on, {@link #MAIN} in the player's main balance. */
    private static Setup setUp(UUID player) {
        var backend = backend();
        Setup s = new Setup();
        s.enabledBefore = backend.SERVER_SETTINGS.INVESTMENT.ENABLED.get();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
        s.fixture = new TestFixture("inv_gui");
        s.fixture.setBackend(backend);
        long scale = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        IServerMarket market = s.fixture.createMarket("inv_gui");
        market.test_setDefaultVolumeProviderFunction(p -> 50f / scale);
        market.test_setCurrentMarketPrice(PRICE);
        market.test_clearOrderbook();
        market.test_resetVirtualOrderBookVolume();
        s.market = market.getItemID();
        s.account = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getPersonalBankAccountNr(player);
        manager().closeAccount(s.account, "SM-440 GUI test setup"); // leftovers of an aborted run
        manager().test_removeAccount(s.account); // SM-441: start with an empty history
        IServerBank bank = currencyBank(s.account);
        s.bankBefore = bank.getBalance();
        bank.deposit(MAIN);
        if (manager().transfer(s.account, TransferKind.BANK_TO_MAIN, null, MAIN, null) != Result.SUCCESS)
            throw new IllegalStateException("deposit into the main balance refused");
        return s;
    }

    /** Closes the investment account, puts the bank balance back, deletes the market and restores the setting. */
    private static Void tearDown(Setup s) {
        var backend = backend();
        try {
            manager().closeAccount(s.account, "SM-440 GUI test cleanup");
            manager().test_removeAccount(s.account); // SM-441: drop the history rows the test created
            IServerBank bank = currencyBank(s.account);
            long diff = bank.getBalance() - s.bankBefore;
            if (diff > 0) bank.withdraw(diff);
            else if (diff < 0) bank.deposit(-diff);
        } finally {
            s.fixture.cleanup();
            backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(s.enabledBefore);
        }
        return null;
    }

    // ── client helpers ───────────────────────────────────────────────────────

    private static GuiNode node(GuiElement element) {
        List<GuiNode> found = Gui.findAll(n -> n.visible() && n.handle() == element);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Clicks a widget the way a player does; returns a problem text or null. */
    private static String click(GuiElement element) {
        GuiNode n = node(element);
        if (n == null) return "widget not on screen: " + (element instanceof Button b ? b.getText() : element.getClass().getSimpleName());
        Gui.click(n);
        Gui.waitTicks(2);
        return null;
    }

    private static String clickText(String text) {
        List<GuiNode> found = Gui.findAll(n -> n.visible() && n.handle() instanceof Button b && text.equals(b.getText()));
        if (found.isEmpty()) return "no button '" + text + "'";
        Gui.click(found.get(0));
        Gui.waitTicks(2);
        return null;
    }
}
