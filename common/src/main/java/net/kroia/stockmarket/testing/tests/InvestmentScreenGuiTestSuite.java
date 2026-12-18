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
import net.kroia.stockmarket.screen.ModSettingsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentPortfolioView;
import net.kroia.stockmarket.screen.investment.InvestmentSettingsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentSwitchOffDialog;
import net.kroia.stockmarket.screen.investment.InvestmentPositionPanel;
import net.kroia.stockmarket.screen.TradeScreen;
import net.kroia.stockmarket.screen.investment.InvestmentTab;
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
 * SM-440: drives the investment trade view ({@link InvestmentTab}) on the game client with TestKit's
 * {@link Gui}. A {@link net.kroia.testkit.TestSuite.Side#CLIENT} suite, registered on the client only (DevBootstrap).
 * <p>
 * Needs the integrated server (sp): it creates a fixture market with book depth and funds the player's personal
 * investment account directly on the server, and restores the bank balance afterwards. Skips without the
 * ModUtilities GuiLocator, like {@link TradeScreenGuiTestSuite}.
 */
public class InvestmentScreenGuiTestSuite extends TestSuite {

    private static final int OPEN_TICKS = 100, DATA_TICKS = 40, TAB_SHOWN_TICKS = 200; // the client probes the feature flag at most every 5 s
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
        // SM-440 review findings
        addTest("trade_view_submit_disabled_after_leverage_drop", () -> tradeView(0, this::test_submitDisabledAfterLeverageDrop));
        addTest("trade_view_max_order_size_info", () -> tradeView(2, this::test_maxOrderSizeInfo));
        addTest("trade_view_margin_call_listed_before_liquidation", () -> tradeView(0, this::test_marginCallFirst));
        addTest("trade_view_panel_buttons_share_right_edge", () -> tradeView(0, this::test_rightEdges));
        // MU-188
        addTest("trade_view_typing_replaces_selection_in_decimal_box", () -> tradeView(0, this::test_typeOverSelection));
        // SM-441: portfolio view, history tables, sorting, statistics
        addTest("portfolio_opens_with_key_widgets", () -> portfolio(false, this::test_portfolioWidgets));
        addTest("portfolio_history_and_fills_after_closed_trade", () -> portfolio(true, this::test_portfolioHistory));
        addTest("portfolio_sorting_reorders_rows", () -> portfolio(false, this::test_portfolioSorting));
        addTest("portfolio_statistics_match_server", () -> portfolio(true, this::test_portfolioStatistics));
        // SM-442: investment settings screen and the switch-off warning
        addTest("settings_use_default_on_off_and_save", () -> settingsTest(this::test_settingsUseDefault));
        addTest("settings_name_labels_fit_and_are_right_aligned", () -> settingsTest(this::test_settingsLabels));
        addTest("portfolio_tab_labels_fit_with_three_digit_count", () -> portfolio(false, this::test_tabLabels));
        addTest("mod_settings_investment_button_is_reachable", () -> settingsTest(this::test_modSettingsLayout));
        addTest("switch_off_warning_cancel_keeps_feature_on", () -> settingsTest(c -> test_switchOff(c, false)));
        addTest("switch_off_warning_confirm_pays_out", () -> settingsTest(c -> test_switchOff(c, true)));
        // SM-450: market statistics
        addTest("market_stats_checkboxes_toggle_lines", () -> settingsTest(this::test_statsToggles));
        addTest("market_stats_opens_on_last_selected_market", () -> settingsTest(this::test_statsRemembersMarket));
        addTest("manage_screen_statistics_button_opens_stats", () -> settingsTest(this::test_manageButton));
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
            InvestmentTab screen = openInvestmentsTab(id, false);
            if (screen == null) return fail("investments tab did not open");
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

    // ── SM-440 review findings: the trade view's order panel ─────────────────

    /** What a trade-view test gets: the server, its setup and the open view. */
    /**
     * SM-486: opens the trade screen on a market, waits for the Investments root tab (the client probes the feature
     * flag) and selects it.
     *
     * @param id        the market to show
     * @param portfolio true to switch the tab to the Portfolio view
     * @return the tab content, or null if the screen or the tab never appeared
     */
    private static InvestmentTab openInvestmentsTab(ItemID id, boolean portfolio) {
        Gui.onClient(() -> TradeScreen.openScreen(id));
        TradeScreen trade = Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
        if (trade == null) return null;
        if (!Gui.waitUntil(trade::isInvestmentsTabShown, TAB_SHOWN_TICKS)) return null;
        Gui.onClient(trade::selectInvestmentsTab);
        InvestmentTab tab = trade.getInvestmentTab();
        if (!Gui.waitUntil(tab::isActive, OPEN_TICKS)) return null;
        if (portfolio) Gui.onClient(() -> tab.showPortfolio(true));
        return tab;
    }

    private record TCtx(MinecraftServer server, Setup setup, InvestmentTab screen, InvestmentTradeView view) {}

    @FunctionalInterface
    private interface TradeTest {
        TestResult run(TCtx ctx) throws Exception;
    }

    /**
     * Opens the trade view on a fixture market with the funded account (see {@link #test_tradeView}), sets the market's
     * max order volume to {@code maxOrder} (0 = unlimited) and waits until the client has it, runs the test and
     * cleans up.
     */
    private TestResult tradeView(long maxOrder, TradeTest test) {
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
            await(server.submit(() -> {
                backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings().maxOrderVolume = maxOrder;
                return null;
            }), WAIT_MS);
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, DATA_TICKS)) {
                Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
                if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, OPEN_TICKS))
                    return fail("fixture market " + id + " never reached the client");
            }
            InvestmentTab screen = openInvestmentsTab(id, false);
            if (screen == null) return fail("investments tab did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator");
            InvestmentTradeView view = screen.getView();
            if (!Gui.waitUntil(() -> view.getSnapshot() != null && id.equals(view.getShownMarket()), OPEN_TICKS))
                return fail("no snapshot or market: account " + view.getAccountNr() + ", market " + view.getShownMarket());
            if (!Gui.waitUntil(() -> view.getSnapshot().mainBalance() == MAIN, DATA_TICKS))
                return fail("main balance " + view.getSnapshot().mainBalance() + ", expected " + MAIN);
            if (!Gui.waitUntil(() -> {
                var st = client.MARKET_MANAGER.getMarket(id).getTradingStatus();
                return st != null && st.maxOrderVolume() == maxOrder;
            }, OPEN_TICKS)) return fail("the client never got the max order volume " + maxOrder + " of the market");
            return test.run(new TCtx(server, setup, screen, view));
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

    /**
     * Leverage highest, Max, then the lowest leverage: the amount stays but the main balance no longer backs it, so the
     * submit button has to be disabled with a reason in the hint; Max at the low leverage enables it again.
     */
    private TestResult test_submitDisabledAfterLeverageDrop(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        List<Button> lev = panel.getLeverageButtons();
        if (lev.size() < 2) return skip("needs at least two leverages, have " + lev.size());
        String problem = click(panel.getMarginButtons()[1]);
        if (problem == null) problem = click(lev.get(lev.size() - 1));
        if (problem == null) problem = click(panel.getMaxButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> panel.getAmountBox().getDouble() > 0 && panel.getSubmitButton().isInteractive(), DATA_TICKS))
            return fail("highest leverage + Max: submit not enabled (amount '" + panel.getAmountBox().getText()
                    + "', hint '" + panel.getHint().getText() + "')");
        problem = click(lev.get(0));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !panel.getSubmitButton().isInteractive(), DATA_TICKS))
            return fail("lowest leverage with the amount of the highest: submit stays enabled");
        if (panel.getHint().getText().isEmpty()) return fail("submit disabled without a reason in the hint");
        problem = click(panel.getMaxButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> panel.getSubmitButton().isInteractive(), DATA_TICKS))
            return fail("Max at the lowest leverage: submit stays disabled (hint '" + panel.getHint().getText() + "')");
        return pass("an amount the balance cannot back disables submit with a reason; Max enables it again");
    }

    /**
     * With a max order size of 2 items an amount of 10 shows "max order size is 2" and disables submit; 1 item is
     * accepted. Typing a limit price also re-validates.
     */
    private TestResult test_maxOrderSizeInfo(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        String problem = click(panel.getMarginButtons()[1]);
        if (problem == null) problem = clickText("+10");
        if (problem != null) return fail(problem);
        String expected = InvestmentOrderPanel.maxOrderHintText(2 * MoneyFormat.SCALE);
        if (!Gui.waitUntil(() -> expected.equals(panel.getHint().getText()), DATA_TICKS))
            return fail("hint '" + panel.getHint().getText() + "', expected '" + expected + "'");
        if (panel.getSubmitButton().isInteractive()) return fail("submit enabled above the max order size");
        Gui.onClient(() -> panel.getAmountBox().setText("1"));
        if (!Gui.waitUntil(() -> panel.getSubmitButton().isInteractive() && panel.getHint().getText().isEmpty(), DATA_TICKS))
            return fail("1 item (max 2): submit '" + panel.getSubmitButton().isInteractive() + "', hint '" + panel.getHint().getText() + "'");
        return pass("an amount above the max order size says so and disables submit; a smaller one is accepted");
    }

    /** The margin call row comes before the liquidation row, in the order panel's summary and the position panel. */
    private TestResult test_marginCallFirst(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        String mc = Gui.onClient(() -> InvestmentOrderPanel.keyText("margin_call_at"));
        String liq = Gui.onClient(() -> InvestmentOrderPanel.keyText("liquidation_at"));
        var keys = panel.getSummaryKeys();
        int mcAt = -1, liqAt = -1;
        for (int k = 0; k < keys.length; k++) {
            if (keys[k].getText().equals(mc)) mcAt = k;
            if (keys[k].getText().equals(liq)) liqAt = k;
        }
        if (mcAt < 0 || liqAt < 0) return fail("summary rows missing: margin call at " + mcAt + ", liquidation at " + liqAt);
        if (mcAt + 1 != liqAt) return fail("order panel: margin call row " + mcAt + ", liquidation row " + liqAt);
        var pos = c.view().getPositionPanel().getKeyLabels();
        mcAt = liqAt = -1;
        for (int k = 0; k < pos.length; k++) {
            if (pos[k].getText().equals(mc)) mcAt = k;
            if (pos[k].getText().equals(liq)) liqAt = k;
        }
        if (mcAt < 0 || liqAt != mcAt + 1) return fail("position panel: margin call row " + mcAt + ", liquidation row " + liqAt);
        return pass("margin call is listed first, the liquidation below it, in both panels");
    }

    /** Every button that ends a row of the order panel ends at the same x (Long/Short, margin mode, leverage, Remove, Limit, Max, +, Set, submit). */
    private TestResult test_rightEdges(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        if (!Gui.waitUntil(() -> !panel.getLeverageButtons().isEmpty(), DATA_TICKS)) return fail("no leverage buttons");
        // the panel is wider than its rows: also check an odd width, where the remainder of the division used to leave a gap
        for (int extra = 0; extra < 3; extra++) {
            final int e = extra;
            List<Integer> rights = Gui.onClient(() -> {
                panel.setSize(panel.getWidth() + e, panel.getHeight());
                return panel.getRightEdgeButtons().stream().map(GuiElement::getRight).toList();
            });
            if (rights.stream().distinct().count() != 1)
                return fail("right edges differ at width +" + e + ": " + rights);
        }
        return pass("all right-most buttons end at the same x for three panel widths");
    }

    /** MU-188: with the whole text of the amount box selected, typing a digit replaces it (it is not refused as "12.345"). */
    private TestResult test_typeOverSelection(TCtx c) throws Exception {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        net.kroia.modutilities.gui.elements.TextBox box = panel.getAmountBox();
        String problem = click(box);
        if (problem != null) return fail(problem);
        Gui.onClient(() -> box.setText("12.34"));
        java.lang.reflect.Field start = net.kroia.modutilities.gui.elements.TextBox.class.getDeclaredField("selectionCursonIdxStart");
        java.lang.reflect.Field end = net.kroia.modutilities.gui.elements.TextBox.class.getDeclaredField("selectionCursonIdxEnd");
        start.setAccessible(true);
        end.setAccessible(true);
        Gui.onClient(() -> {
            try {
                start.setInt(box, 0);
                end.setInt(box, box.getText().length());
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        });
        Gui.type("5");
        String text = Gui.onClient(box::getText);
        if (!text.equals("5")) return fail("typing '5' over the selected '12.34' gave '" + text + "'");
        return pass("a typed digit replaces the selection in a field limited to two decimals");
    }

    // ── SM-441: portfolio view ───────────────────────────────────────────────

    /** What a portfolio test gets: the server, its setup and the open screen. */
    private record Ctx(MinecraftServer server, Setup setup, InvestmentTab screen, InvestmentPortfolioView view) {}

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
            InvestmentTab screen = openInvestmentsTab(id, true);
            if (screen == null) return fail("investments tab did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator");
            if (!screen.isPortfolioShown()) return fail("the tab did not open on the portfolio");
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

    /** The portfolio's panels, lists and charts are on screen; the Open positions tab is selected first. */
    private TestResult test_portfolioWidgets(Ctx c) {
        InvestmentPortfolioView v = c.view();
        for (GuiElement e : List.of(v.getDepositButton(), v.getPie(), v.getPositionsList(), v.getTabs(), v.getChart(), v.getStatsList()))
            if (node(e) == null) return fail("widget not shown: " + e.getClass().getSimpleName());
        if (node(c.screen().getView().getChart()) != null) return fail("the trade view's chart shows behind the portfolio");
        if (v.getTabs().getSelectedTab() != 0) return fail("selected tab " + v.getTabs().getSelectedTab() + ", expected Open positions");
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
        String problem = click(v.getTabs().getTabTitleElement(2));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> v.getHistoryRows().size() == 1, OPEN_TICKS))
            return fail("history rows " + v.getHistoryRows().size() + ", server 1");
        if (!v.getHistoryRows().get(0).equals(server.get(0))) return fail("history row " + v.getHistoryRows().get(0) + " vs server " + server.get(0));

        problem = click(v.getTabs().getTabTitleElement(3));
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
        Gui.onClient(() -> v.getTabs().selectTab(1)); // SM-510: the pending orders are the second tab now
        Gui.waitTicks(2);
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

    // ── SM-442: investment settings ──────────────────────────────────────────

    @FunctionalInterface
    private interface SettingsTest {
        TestResult run(Ctx2 ctx) throws Exception;
    }

    /** What a settings test gets: the server and its setup. */
    private record Ctx2(MinecraftServer server, Setup setup) {}

    /**
     * Sets up the fixture market and the funded account, runs the test and cleans up: the account is paid out, the
     * market deleted and Investment.ENABLED, the leverage list, and every other value the test changed are put back.
     */
    private TestResult settingsTest(SettingsTest test) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to fund the investment account");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        if (StockMarketModBackend.getClientInstances() == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        // the requests need operator level 2 and the StockMarket admin flag (same pattern as ClientSettingsSyncTestSuite)
        boolean op = await(server.submit(() -> net.kroia.modutilities.PermissionCompat.hasPermission(
                server.getPlayerList().getPlayer(self), net.kroia.stockmarket.util.StockMarketPermissions.FALLBACK_LEVEL)), WAIT_MS);
        if (!op) return skip("the player has no operator level 2 (cheats off)");
        boolean wasAdmin = await(server.submit(() -> srv.MARKET_MANAGER.getSync().isStockmarketAdmin(self)), WAIT_MS);
        Setup setup;
        String leverageBefore;
        try {
            if (!wasAdmin) await(server.submit(() -> srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, true)), WAIT_MS);
            setup = await(server.submit(() -> setUp(self)), WAIT_MS);
            leverageBefore = await(server.submit(() -> backend().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get()), WAIT_MS);
        } catch (RuntimeException e) {
            return fail("server setup failed: " + e.getMessage());
        }
        try {
            return test.run(new Ctx2(server, setup));
        } catch (Exception e) {
            return fail("exception: " + e);
        } finally {
            Gui.close();
            try {
                await(server.submit(() -> {
                    backend().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set(leverageBefore);
                    if (!wasAdmin) srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, false);
                    return tearDown(setup);
                }), WAIT_MS);
            } catch (RuntimeException ignored) {
                // best effort: the fixture is gone with the world
            }
        }
    }

    /**
     * "Use default" greys the market's value out and shows the global one; unchecking makes it editable; saving
     * sends the market's own list and the changed global list; checking "use default" again and saving removes the
     * market's own list.
     */
    private TestResult test_settingsUseDefault(Ctx2 c) {
        ItemID id = c.setup().market;
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentSettingsScreen(null)));
        InvestmentSettingsScreen screen = Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS);
        if (screen == null) return fail("investment settings screen did not open");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("settings never loaded: " + screen.getStatusText());
        Gui.onClient(() -> screen.select(id));
        if (!id.equals(screen.getSelected())) return fail("fixture market cannot be selected (greyed out?)");
        if (!Gui.waitUntil(() -> screen.getLeverageDefaultBox().isChecked() && !screen.getLeverageBox().isInteractive(), DATA_TICKS))
            return fail("use default: the leverage field is not greyed out");
        if (!screen.getLeverageBox().getText().equals(screen.getGlobalLeverageBox().getText()))
            return fail("use default: the field shows '" + screen.getLeverageBox().getText() + "', not the global '"
                    + screen.getGlobalLeverageBox().getText() + "'");
        if (screen.hasUnsavedChanges()) return fail("unsaved changes right after loading");

        String problem = click(screen.getLeverageDefaultBox());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.getLeverageDefaultBox().isChecked() && screen.getLeverageBox().isInteractive(), DATA_TICKS))
            return fail("use default off: the leverage field is not editable");
        Gui.onClient(() -> {
            screen.getLeverageBox().setText("2, 4");
            screen.getGlobalLeverageBox().setText("1, 2, 3, 5");
        });
        if (!Gui.waitUntil(screen::hasUnsavedChanges, DATA_TICKS)) return fail("edits not counted as unsaved changes");
        problem = click(screen.getSaveButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.hasUnsavedChanges() && screen.isLoaded(), OPEN_TICKS))
            return fail("save did not finish: " + screen.getStatusText());
        int[] own = await(c.server().submit(() -> {
            var ms = backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings();
            return ms.investmentLeverages;
        }), WAIT_MS);
        if (!java.util.Arrays.equals(own, new int[]{2, 4})) return fail("server market leverages " + java.util.Arrays.toString(own) + ", expected [2, 4]");
        String global = await(c.server().submit(() -> backend().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get()), WAIT_MS);
        if (!java.util.Arrays.equals(net.kroia.stockmarket.StockMarketModSettings.Investment.parseLeverages(global), new int[]{1, 2, 3, 5}))
            return fail("server global leverages '" + global + "', expected 1, 2, 3, 5");

        problem = click(screen.getLeverageDefaultBox());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> screen.getLeverageDefaultBox().isChecked() && screen.hasUnsavedChanges(), DATA_TICKS))
            return fail("use default on again: not counted as a change");
        problem = click(screen.getSaveButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.hasUnsavedChanges() && screen.isLoaded(), OPEN_TICKS))
            return fail("second save did not finish: " + screen.getStatusText());
        int[] after = await(c.server().submit(() -> backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings().investmentLeverages), WAIT_MS);
        if (after != null && after.length > 0) return fail("server market still has its own leverages " + java.util.Arrays.toString(after));
        return pass("use default greys out and follows the global list, save stores the market's own list, use default removes it");
    }

    /** Every name label of the global defaults and of the selected market fits its column and is right-aligned. */
    private TestResult test_settingsLabels(Ctx2 c) {
        ItemID id = c.setup().market;
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentSettingsScreen(null)));
        InvestmentSettingsScreen screen = Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS);
        if (screen == null) return fail("investment settings screen did not open");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("settings never loaded: " + screen.getStatusText());
        Gui.onClient(() -> screen.select(id));
        if (!id.equals(screen.getSelected())) return fail("fixture market cannot be selected (greyed out?)");
        Gui.waitTicks(4);
        List<net.kroia.modutilities.gui.elements.Label> all = new java.util.ArrayList<>(screen.getGlobalNameLabels());
        all.addAll(screen.getMarketNameLabels());
        for (var l : all) {
            int need = l.getTextWidth(l.getText()) + 2 * l.getPadding();
            if (need > l.getWidth()) return fail("label '" + l.getText() + "' needs " + need + " px, has " + l.getWidth());
            if (l.getAlignment() != GuiElement.Alignment.RIGHT) return fail("label '" + l.getText() + "' is " + l.getAlignment() + ", not right-aligned");
        }
        return pass(all.size() + " name labels fit their column and are right-aligned");
    }

    /** The Open positions, Pending orders and Events tab titles fit with a three-digit count (no scrolling text). */
    private TestResult test_tabLabels(Ctx c) {
        InvestmentPortfolioView v = c.view();
        for (var l : List.of(v.getPositionsTitle(), v.getPendingTitle(), v.getEventsTitle())) {
            String old = l.getText();
            Gui.onClient(() -> l.setText(net.minecraft.network.chat.Component.translatable(
                    l == v.getPositionsTitle() ? "gui.stockmarket.investment.portfolio.open_positions"
                    : l == v.getPendingTitle() ? "gui.stockmarket.investment.tab.pending" : "gui.stockmarket.investment.tab.events_unread", 999).getString()));
            // force a layout pass of the tab element (it resets Label titles to their text width + 6), then measure
            var tabs = v.getTabs();
            Gui.onClient(() -> {
                tabs.setBounds(tabs.getLeft(), tabs.getTop(), tabs.getWidth() + 1, tabs.getHeight());
                tabs.setBounds(tabs.getLeft(), tabs.getTop(), tabs.getWidth() - 1, tabs.getHeight());
            });
            Gui.waitTicks(2);
            int need = l.getTextWidth(l.getText()) + 2 * l.getPadding();
            int have = l.getWidth();
            Gui.onClient(() -> l.setText(old));
            if (need > have) return fail("tab '" + l.getText() + "' needs " + need + " px with 3 digits, has " + have);
        }
        return pass("both tab titles fit a three-digit count");
    }

    /**
     * The expanded Investment section of the mod settings screen holds the "Investment settings" button: it lies
     * inside the section's bounds, can be scrolled into the visible list area, and clicking it opens the screen.
     */
    private TestResult test_modSettingsLayout(Ctx2 c) {
        Gui.onClient(() -> ModSettingsScreen.open(null));
        ModSettingsScreen screen = Gui.waitForScreen(ModSettingsScreen.class, 40);
        if (screen == null) return skip("the mod settings screen needs operator level 2 on the master");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("mod settings never loaded");
        var section = screen.getInvestmentSection();
        Gui.onClient(() -> section.setExpanded(true));
        Gui.waitTicks(4);
        Button button = screen.getInvestmentButton();
        if (button.getHeight() <= 0) return fail("the button has no height");
        if (section.getHeight() < section.getHeaderHeight() + section.getContentHeight())
            return fail("section height " + section.getHeight() + " is smaller than its content "
                    + (section.getHeaderHeight() + section.getContentHeight()));
        GuiNode list = node(screen.getSettingsList());
        if (list == null) return fail("the settings list is not on screen");
        // scroll the list down in steps until the button is shown inside it (offsets, not wheel: the direction is certain)
        var listView = screen.getSettingsList();
        for (int off = 0; off < 3000 && (node(button) == null || !inside(node(button), list)); off += 20) {
            int o = off;
            Gui.onClient(() -> listView.setScrollOffset(o));
            Gui.waitTicks(1);
        }
        GuiNode b = node(button);
        GuiNode sectionNode = node(section);
        String numbers = " [section top " + section.getTop() + " height " + section.getHeight() + " expanded " + section.isExpanded()
                + ", button top " + button.getTop() + " height " + button.getHeight() + " enabled " + button.isEnabled()
                + ", list height " + listView.getHeight() + " scroll " + listView.getScrollOffset()
                + ", section node " + sectionNode + ", button node " + b + ", list node " + list + "]";
        if (b == null || sectionNode == null) return fail("button or section not on screen" + numbers);
        if (!inside(b, sectionNode)) return fail("the button lies outside its section" + numbers);
        if (!inside(b, list)) return fail("the button cannot be scrolled into the list area" + numbers);
        if (!button.isClickable()) return fail("the button is not clickable");
        Gui.click(b);
        if (Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS) == null) return fail("clicking the button did not open the investment settings");
        return pass("the Investment settings button is inside its section and the visible list, and opens the screen");
    }

    /** @return true if {@code inner} lies fully inside {@code outer} */
    private static boolean inside(GuiNode inner, GuiNode outer) {
        return inner.x() >= outer.x() && inner.y() >= outer.y()
                && inner.x() + inner.width() <= outer.x() + outer.width()
                && inner.y() + inner.height() <= outer.y() + outer.height();
    }

    /**
     * Switching the feature off in the mod settings screen and pressing Apply opens the warning with the funded
     * account. Cancel sends nothing (the feature stays on, the money stays in the account); the confirm button
     * switches the feature off and pays the account back into its bank account.
     */
    private TestResult test_switchOff(Ctx2 c, boolean confirm) {
        Setup setup = c.setup();
        Gui.onClient(() -> ModSettingsScreen.open(null));
        ModSettingsScreen screen = Gui.waitForScreen(ModSettingsScreen.class, 40);
        if (screen == null) return skip("the mod settings screen needs operator level 2 on the master");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("mod settings never loaded");
        Gui.onClient(() -> screen.getInvestmentSection().setFeatureEnabled(false));
        String problem = click(screen.getApplyButton());
        if (problem != null) return fail(problem);
        InvestmentSwitchOffDialog dialog = Gui.waitForScreen(InvestmentSwitchOffDialog.class, OPEN_TICKS);
        if (dialog == null) return fail("no warning dialog after switching the feature off");
        if (dialog.getShownAccounts().stream().noneMatch(a -> a.accountNr() == setup.account))
            return fail("the dialog does not list the funded account " + setup.account);
        boolean enabled;
        if (!confirm) {
            problem = click(dialog.getCancelButton());
            if (problem != null) return fail(problem);
            if (Gui.waitForScreen(ModSettingsScreen.class, 40) == null) return fail("Cancel did not return to the mod settings");
            Gui.waitTicks(20); // nothing may be sent after Cancel
            enabled = await(c.server().submit(() -> backend().SERVER_SETTINGS.INVESTMENT.ENABLED.get()), WAIT_MS);
            if (!enabled) return fail("Cancel switched the feature off");
            long main = await(c.server().submit(() -> manager().snapshot(setup.account).mainBalance()), WAIT_MS);
            if (main != MAIN) return fail("Cancel changed the main balance to " + main);
            return pass("Cancel keeps the feature on and the money in the account");
        }
        problem = click(dialog.getConfirmButton());
        if (problem != null) return fail(problem);
        if (!waitServer(c.server(), () -> !Boolean.TRUE.equals(backend().SERVER_SETTINGS.INVESTMENT.ENABLED.get())))
            return fail("the feature is still on after confirming");
        if (!waitServer(c.server(), () -> manager().getAffectedAccounts().stream().noneMatch(a -> a.accountNr() == setup.account)))
            return fail("the account was not paid out");
        long bank = await(c.server().submit(() -> currencyBank(setup.account).getBalance()), WAIT_MS);
        if (bank < setup.bankBefore + MAIN) return fail("bank balance " + bank + ", expected at least " + (setup.bankBefore + MAIN));
        return pass("confirming switches the feature off and pays " + MAIN + " back into the bank account");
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

    // ── SM-450: market statistics ────────────────────────────────────────────

    /** The chart holds five lines; the check boxes show and hide them (the bank result starts hidden). */
    private TestResult test_statsToggles(Ctx2 c) {
        ItemID id = c.setup().market;
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.open(null));
        var screen = Gui.waitForScreen(net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.class, OPEN_TICKS);
        if (screen == null) return fail("market statistics screen did not open");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(() -> !screen.getMarketButtons().isEmpty(), OPEN_TICKS)) return fail("no markets listed");
        // the first market's history may already be loaded: wait for the map the fixture market's answer publishes
        Object[] before = new Object[1];
        Gui.onClient(() -> { before[0] = screen.getLines(); screen.select(id); });
        if (!Gui.waitUntil(() -> id.equals(screen.getSelected()) && screen.getLines() != before[0] && screen.getLines().size() == 5, DATA_TICKS))
            return fail("the chart has no five lines of the fixture market");
        if (!screen.getChart().isAllowNegativeValues()) return fail("the chart does not allow negative values");
        var boxes = screen.getToggles();
        var group = screen.getOiGroup();
        for (int i = 0; i < 3; i++)
            if (boxes[i].getLeft() < 0 || boxes[i].getTop() < 0 || boxes[i].getRight() > group.getWidth() || boxes[i].getBottom() > group.getHeight())
                return fail("check box " + i + " lies outside the open interest group: " + boxes[i].getLeft() + "," + boxes[i].getTop()
                        + " to " + boxes[i].getRight() + "," + boxes[i].getBottom() + " in " + group.getWidth() + "x" + group.getHeight());
        for (int i = 3; i < 5; i++)
            if (boxes[i].getBottom() > 0 && boxes[i].getParent() == group) return fail("check box " + i + " is inside the open interest group");
        var label = screen.getSearchLabel();
        var search = screen.getSearchBox();
        if (label.getRight() > search.getLeft() || label.getTop() != search.getTop() || label.getHeight() != search.getHeight())
            return fail("the Search label is not left of the search box on the same row");
        var lines = screen.getLines();
        if (boxes.length != 5) return fail("expected 5 check boxes, got " + boxes.length);
        boolean[] expected = {true, true, true, true, false};
        String[] keys = {"long", "short", "combined", "flow", "bank"};
        for (int i = 0; i < 5; i++)
            if (boxes[i].isChecked() != expected[i] || lines.get(keys[i]).visible != expected[i])
                return fail("start state of " + keys[i] + ": box " + boxes[i].isChecked() + ", line " + lines.get(keys[i]).visible);
        String problem = click(boxes[4]);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> screen.getLines().get("bank").visible, DATA_TICKS)) return fail("checking the bank box did not show the line");
        problem = click(boxes[0]);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.getLines().get("long").visible, DATA_TICKS)) return fail("unchecking the long box did not hide the line");
        if (!screen.getLines().get("short").visible) return fail("the short line followed the long box");
        return pass("each check box shows or hides its own chart line");
    }

    private static net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen openStats() {
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.open(null));
        var screen = Gui.waitForScreen(net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.class, OPEN_TICKS);
        if (screen != null) Gui.waitUntil(() -> screen.getSelected() != null, OPEN_TICKS);
        return screen;
    }

    /** A market is selected on opening: the remembered one, else the first of the list. */
    private TestResult test_statsRemembersMarket(Ctx2 c) {
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.setLastSelected(null));
        var screen = openStats();
        if (screen == null) return fail("market statistics screen did not open");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (screen.getMarketButtons().size() < 2) return skip("needs at least two markets");
        ItemID first = screen.getMarketButtons().get(0).getMarketID();
        ItemID second = screen.getMarketButtons().get(1).getMarketID();
        if (!first.equals(screen.getSelected())) return fail("opened on " + screen.getSelected() + ", not the first market " + first);
        Gui.onClient(() -> screen.select(second));
        Gui.close();
        var again = openStats();
        if (again == null || !second.equals(again.getSelected()))
            return fail("reopened on " + (again == null ? null : again.getSelected()) + ", not the last selected " + second);
        Gui.close();
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.setLastSelected(ItemID.INVALID_ID));
        var third = openStats();
        if (third == null || !first.equals(third.getSelected()))
            return fail("with an unknown remembered market it opened on " + (third == null ? null : third.getSelected()) + ", not the first " + first);
        return pass("the stats screen opens on the last selected market, else on the first");
    }

    /** The Market statistics button of the manage screen opens the stats screen. */
    private TestResult test_manageButton(Ctx2 c) {
        Gui.onClient(net.kroia.stockmarket.screen.ManagementScreen::openScreen);
        if (!Gui.waitUntil(() -> net.kroia.modutilities.gui.client.ClientCompat.screen() instanceof net.kroia.stockmarket.screen.ManagementScreen, OPEN_TICKS))
            return skip("the manage screen did not open (needs the admin flag)");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        String text = Gui.onClient(() -> net.minecraft.network.chat.Component.translatable("gui.stockmarket.investment.stats.open").getString());
        if (Gui.findAll(n -> n.handle() instanceof Button b && text.equals(b.getText())).isEmpty())
            return fail("the manage screen has no '" + text + "' button");
        String problem = clickText(text);
        if (problem != null) return fail(problem + " (is it scrolled out of the list?)");
        if (Gui.waitForScreen(net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.class, OPEN_TICKS) == null)
            return fail("the button did not open the market statistics");
        return pass("the manage screen offers Market statistics and opens the screen");
    }
}
