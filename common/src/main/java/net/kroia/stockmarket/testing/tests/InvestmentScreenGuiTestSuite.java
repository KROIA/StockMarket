package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.investment.InvestmentAccount;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.screen.investment.InvestmentOrderPanel;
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
