package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.client.ClientGuiSettings;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.elements.ExpandablePanel;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.investment.InvestmentAdminAction;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;
import net.kroia.stockmarket.pluginsystem.plugins.screen.NewsDialogScreen;
import net.kroia.stockmarket.pluginsystem.plugins.screen.NewsEventDetailsScreen;
import net.kroia.stockmarket.pluginsystem.plugins.screen.NewsPluginGuiElement;
import net.kroia.stockmarket.pluginsystem.screen.PluginGuiElement;
import net.kroia.stockmarket.screen.CreateMarketScreen;
import net.kroia.stockmarket.screen.ManagementScreen;
import net.kroia.stockmarket.screen.MarketManagementScreen;
import net.kroia.stockmarket.screen.MarketSelectorPopup;
import net.kroia.stockmarket.screen.ModSettingsScreen;
import net.kroia.stockmarket.screen.NewsScreen;
import net.kroia.stockmarket.screen.PluginDetailScreen;
import net.kroia.stockmarket.screen.PluginManagementScreen;
import net.kroia.stockmarket.screen.TradeScreen;
import net.kroia.stockmarket.screen.custom.DisplayChartScreen;
import net.kroia.stockmarket.screen.custom.DisplayConfigScreen;
import net.kroia.stockmarket.screen.index.IndexDeleteDialog;
import net.kroia.stockmarket.screen.index.IndexIconEditor;
import net.kroia.stockmarket.screen.index.IndexSettingsScreen;
import net.kroia.stockmarket.screen.index.ItemPickerDialog;
import net.kroia.stockmarket.screen.index.ManualMarketDialog;
import net.kroia.stockmarket.screen.index.MarketDeleteWarningDialog;
import net.kroia.stockmarket.screen.investment.InvestmentAdminDialog;
import net.kroia.stockmarket.screen.investment.InvestmentAdminScreen;
import net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentOrderPanel;
import net.kroia.stockmarket.screen.investment.InvestmentSettingsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentSwitchOffDialog;
import net.kroia.stockmarket.screen.investment.InvestmentTab;
import net.kroia.stockmarket.screen.investment.InvestmentTradeView;
import net.kroia.stockmarket.screen.investment.InvestmentTransferDialog;
import net.kroia.stockmarket.screen.uiElements.PairSelectorWidget;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.stockmarket.marketmanager.PlayerPreferences;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.kroia.stockmarket.util.StockMarketPermissions;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.compat.InputCompat;
import net.kroia.testkit.gui.Gui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * SM-559: every screen at Minecraft's default window (854x480 = 427x240 GUI units) in all four languages: nothing
 * clickable may be cut off by a parent or the window, or lie over another clickable element ({@link InsideWindow}).
 * A test also fails when it looked at fewer states than it has to.
 * All finds are collected and also logged as "SM559 ..." lines. Client side, needs the integrated master server (sp).
 */
public class SmallWindowGuiTestSuite extends TestSuite {

    private static final int WIDTH = 427, HEIGHT = 240;
    private static final int LOAD_TICKS = 200; // upper limit: the server can stall for 5 s
    private static final long WAIT_MS = 10_000;
    private static final List<String> LANGUAGES = List.of("en_us", "de_de", "de_ch", "zh_cn");
    private static final String INDEX_NAME = "Industrial Metals and Stones 1";

    /** What the screens show, on the integrated server. */
    private record World(MinecraftServer server, InvestmentScreenGuiTestSuite.Setup setup, ItemID second, int index,
                         IndexTrading.Info info) {
        ItemID market() { return setup.market; }
    }

    private static final class Seen {
        final InsideWindow.Find find;
        final Set<String> states = new LinkedHashSet<>(), languages = new LinkedHashSet<>();
        Seen(InsideWindow.Find find) { this.find = find; }
    }

    private final Map<String, Seen> finds = new LinkedHashMap<>();
    private String language;
    private World world;
    private int looked; // states really checked in the current language
    private Predicate<GuiElement> hidden = e -> false;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("small_window_trade_screen", () -> run(14, this::tradeScreen));
        addTest("small_window_investment_tab",
                () -> run(16 + InvestmentTransferDialog.Mode.values().length, this::investmentTab));
        addTest("small_window_management", () -> run(9, this::management));
        addTest("small_window_market_dialogs", () -> run(3, this::marketDialogs));
        addTest("small_window_index_dialogs", () -> run(6, this::indexDialogs));
        addTest("small_window_settings", () -> run(5, this::settings));
        addTest("small_window_investment_admin", () -> run(4, this::investmentAdmin));
        addTest("small_window_news_and_plugins", () -> run(11, this::newsAndPlugins));
        addTest("small_window_displays", () -> run(5, this::displays));
        addTest("small_window_questions", () -> run(16, this::questions));
        addTest("small_window_check_can_fail", this::counterCheck);
    }

    // ── frame ────────────────────────────────────────────────────────────────

    /**
     * Sets up the world, runs {@code screens} once per language and reports what was found.
     *
     * @param states how many states have to be checked per language
     */
    private TestResult run(int states, Runnable screens) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer)");
        var srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave() || StockMarketModBackend.getClientInstances() == null)
            return skip("needs the integrated master server");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        if (!await(server.submit(() -> PermissionCompat.hasPermission(
                server.getPlayerList().getPlayer(self), StockMarketPermissions.FALLBACK_LEVEL)), WAIT_MS))
            return skip("the player has no operator level 2 (cheats off)");

        finds.clear();
        language = null;
        var bank = srv.BANK_SYSTEM_API.getServerBankManager().getSync();
        boolean wasAdmin = await(server.submit(() -> srv.MARKET_MANAGER.getSync().isStockmarketAdmin(self)), WAIT_MS);
        boolean wasBankAdmin = await(server.submit(() -> bank.isBanksystemAdmin(self)), WAIT_MS);
        int mcScale = Gui.guiScale();
        int libraryScale = Gui.onClient(() -> ClientGuiSettings.get().gui.guiScale.get());
        InvestmentScreenGuiTestSuite.Setup setup = null;
        int[] index = {-1};
        try {
            // "follow Minecraft" at GUI scale 2: the same scaling as in a real 854x480 window, whatever the test window is
            Gui.setGuiScale(2);
            Gui.onClient(() -> ClientGuiSettings.get().gui.guiScale.set(-1));
            await(server.submit(() -> {
                srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, true);
                bank.setBanksystemAdminMode(self, true);
            }), WAIT_MS);
            setup = await(server.submit(() -> InvestmentScreenGuiTestSuite.setUp(self)), WAIT_MS);
            world = fill(server, setup, index);
            for (String lang : LANGUAGES) {
                language = lang;
                LangTextInGameTestSuite.withLanguage(lang, () -> {
                    looked = 0;
                    screens.run();
                    return null;
                });
                if (looked < states) problem("run", "only " + looked + " of " + states + " states were checked");
            }
        } catch (RuntimeException e) {
            StockMarketMod.LOGGER.error("SM559 aborted", e);
            problem("run", "aborted: " + e);
        } finally {
            close();
            InvestmentScreenGuiTestSuite.Setup done = setup;
            try {
                await(server.submit(() -> {
                    if (index[0] >= 0) manager().indices().retire(index[0], "SM-559 cleanup");
                    if (done != null) {
                        done.fixture.cleanup(); // first: deleting a market refunds its orders, then the balance is put back
                        InvestmentScreenGuiTestSuite.tearDown(done);
                    }
                    srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, wasAdmin);
                    bank.setBanksystemAdminMode(self, wasBankAdmin);
                }), WAIT_MS);
            } finally {
                Gui.onClient(() -> ClientGuiSettings.get().gui.guiScale.set(libraryScale));
                Gui.setGuiScale(mcScale);
            }
        }
        return report();
    }

    private static InvestmentManager manager() {
        return StockMarketModBackend.getServerInstances().INVESTMENT_MANAGER;
    }

    /** A second market with a long item name, an index of both, a position in each and a pending limit order. */
    private World fill(MinecraftServer server, InvestmentScreenGuiTestSuite.Setup setup, int[] index) {
        var srv = StockMarketModBackend.getServerInstances();
        var client = StockMarketModBackend.getClientInstances();
        long scale = await(server.submit(() -> (long) srv.BANK_SYSTEM_API.getServerBankManager().getSync()
                .getItemFractionScaleFactor()), WAIT_MS);
        ItemID second = await(server.submit(() -> {
            IServerMarket market = setup.fixture.createMarket("sm559", new ItemStack(Items.POLISHED_BLACKSTONE_BRICK_STAIRS));
            market.test_setDefaultVolumeProviderFunction(p -> 50f / scale);
            market.test_setCurrentMarketPrice(10_000);
            market.test_clearOrderbook();
            market.test_resetVirtualOrderBookVolume();
            var bank = srv.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(setup.account)
                    .getOrCreateBank(srv.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID());
            bank.deposit(100_000_000_00L); // long numbers; tearDown puts the balance back
            return market.getItemID();
        }), WAIT_MS);
        IndexTrading.Info info = await(server.submit(() -> {
            var created = manager().indices().create(INDEX_NAME, InvestmentScreenGuiTestSuite.LAYERED_ICON,
                    new int[]{1, 2, 3, 5, 10},
                    List.of(new IndexDefinition.Leg(setup.market, 1), new IndexDefinition.Leg(second, 2)));
            if (created.def() == null) throw new IllegalStateException("index not created: " + created.problem());
            index[0] = created.def().id;
            return manager().indices().info(created.def());
        }), WAIT_MS);
        String positions = await(server.submit(() -> {
            var a = manager().placeMarketOrder(setup.account, second, scale, false,
                    manager().snapshot(setup.account).leverages().get(0), null);
            var b = manager().indices().placeMarketOrder(setup.account, index[0], scale, false, 2, null);
            return a == InvestmentManager.Result.SUCCESS && b == InvestmentManager.Result.SUCCESS ? null : a + " / " + b;
        }), WAIT_MS);
        if (positions != null) problem("setup", "positions refused: " + positions);
        ItemID id = setup.market;
        Gui.onClient(() -> client.MARKET_MANAGER.requestMarkets());
        loaded("setup", "markets", () -> client.MARKET_MANAGER.getMarket(id) != null && client.MARKET_MANAGER.getMarket(second) != null);
        await(Gui.onClient(() -> client.MARKET_MANAGER.getMarket(id)
                .createLimitBuyOrder(setup.account, 1, MarketManager.convertToRealAmountStatic(9_000))), WAIT_MS);
        return new World(server, setup, second, index[0], info);
    }

    private void add(String screen, String state, InsideWindow.Find find) {
        Seen seen = finds.computeIfAbsent(screen + "|" + find.id(), k -> new Seen(
                new InsideWindow.Find(find.label(), find.id(), screen + " " + find.text())));
        seen.states.add(state);
        seen.languages.add(language == null ? "-" : language);
    }

    /** Something that kept a screen or state from being looked at: fails the test like a find. */
    private void problem(String screen, String what) {
        add(screen, "setup", new InsideWindow.Find(false, "SETUP" + what, "SETUP " + what));
    }

    private TestResult report() {
        StringBuilder controls = new StringBuilder(), labels = new StringBuilder();
        for (Seen s : finds.values()) {
            String line = s.find.text() + " states=" + s.states + " lang=" + s.languages;
            StockMarketMod.LOGGER.info("SM559 {} {}", s.find.label() ? "LABEL" : "CONTROL", line);
            (s.find.label() ? labels : controls).append('\n').append(line);
        }
        if (finds.isEmpty()) return pass("everything fits into " + WIDTH + "x" + HEIGHT);
        return fail("CONTROLS:" + controls + "\n=== PLAIN LABELS / DISPLAY ONLY:" + labels);
    }

    /** Lays the open screen out for the small window and collects its problems. */
    private void look(String screen, String state) {
        Gui.onClient(() -> {
            if (ClientCompat.screen() != null) InputCompat.resize(ClientCompat.screen(), WIDTH, HEIGHT);
        });
        Gui.waitTicks(2);
        Gui.onClient(() -> {
            if (!(ClientCompat.screen() instanceof GuiScreen shown)) {
                problem(screen, state + ": not open");
                return;
            }
            if (shown instanceof StockMarketGuiScreen && shown.getGui().getGuiScale() != 0.5f)
                problem(screen, "GUI scale is " + shown.getGui().getGuiScale() + " instead of 0.5");
            var result = InsideWindow.check(shown, hidden);
            result.finds().forEach(f -> add(screen, state, f));
            // a chart display is view only; everything else has something to click, or it was not really there
            if (result.controls().isEmpty() && !screen.equals("DisplayChartScreen"))
                problem(screen, state + ": nothing clickable found");
            else looked++;
        });
    }

    /** One screen: an exception is a find, the others are still looked at. */
    private void screen(String name, Runnable body) {
        try {
            body.run();
        } catch (RuntimeException e) {
            StockMarketMod.LOGGER.error("SM559 {}", name, e);
            problem(name, e.toString());
        } finally {
            close();
        }
    }

    private void loaded(String screen, String what, BooleanSupplier onClient) {
        if (!Gui.waitUntil(onClient, LOAD_TICKS)) problem(screen, what + " did not arrive");
    }

    /** The state a check is about has to be there, else the check says nothing. */
    private void require(String screen, String what, BooleanSupplier onClient) {
        if (!Gui.onClient(onClient::getAsBoolean)) problem(screen, what + " was not reached");
    }

    private static <T extends Screen> T open(Supplier<T> screen) {
        T opened = Gui.onClient(() -> {
            T s = screen.get();
            ClientCompat.setScreen(s);
            return s;
        });
        Gui.waitTicks(2);
        return opened;
    }

    private static Object current() {
        return Gui.onClient(() -> ClientCompat.screen());
    }

    private static void close() {
        Gui.onClient(() -> {
            if (ClientCompat.screen() instanceof PluginManagementScreen plugins) {
                plugins.forms().forEach(PluginGuiElement::discardChanges);
                plugins.onClose();
            } else if (ClientCompat.screen() instanceof PluginDetailScreen detail) {
                detail.onClose();
            }
            ClientCompat.setScreen(null); // never asks about unsaved changes
        });
        Gui.waitTicks(1);
    }

    private static Object field(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
                // inherited: look in the superclass
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException("no field " + name + " in " + target.getClass().getName());
    }

    private static void set(Object target, String name, Object value) {
        try {
            var f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Calls a private method on the client thread: a button that is cut off cannot be clicked to get there. */
    private static void call(Object target, String name, Object... args) {
        Gui.onClient(() -> {
            for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass())
                for (var m : type.getDeclaredMethods())
                    if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                        try {
                            m.setAccessible(true);
                            m.invoke(target, args);
                            return;
                        } catch (ReflectiveOperationException e) {
                            throw new IllegalStateException(name, e);
                        }
                    }
            throw new IllegalStateException("no method " + name + " in " + target.getClass().getName());
        });
    }

    private static void selectTab(Object tabs, int tab) {
        Gui.onClient(() -> ((TabElement) tabs).selectTab(tab));
    }

    // ── screens ──────────────────────────────────────────────────────────────

    private void tradeScreen() {
        screen("TradeScreen", () -> {
            PlayerPreferences prefs = Gui.onClient(StockMarketGuiElement::getPlayerPreferences);
            ItemID last = prefs.getLastMarketID(), have = prefs.getLastPairHaveMarketID(), want = prefs.getLastPairWantMarketID();
            Gui.onClient(() -> {
                prefs.setLastPairHaveMarketID(world.market());
                prefs.setLastPairWantMarketID(world.second());
                StockMarketGuiElement.updatePlayerPreferences(prefs);
                TradeScreen.openScreen(world.second()); // the long item name
            });
            TradeScreen trade = Gui.waitForScreen(TradeScreen.class, LOAD_TICKS);
            loaded("TradeScreen", "the Investments tab", trade::isInvestmentsTabShown);
            for (ItemID market : List.of(world.second(), world.market())) { // the second one has the pending order
                if (market.equals(world.market())) call(trade, "switchMarket", market);
                Gui.waitTicks(10);
                for (int tab = 0; tab < 2; tab++) {
                    selectTab(field(trade, "tradingPanel"), tab);
                    look("TradeScreen", "money, order tab " + tab);
                }
                for (int tab = 0; tab < 3; tab++) {
                    selectTab(field(trade, "ordersTabElement"), tab);
                    look("TradeScreen", "money, history tab " + tab);
                }
            }
            call(trade, "setMarketGroup", PairSelectorWidget.Tab.COMPANIES);
            look("TradeScreen", "companies group");
            call(trade, "setMarketGroup", PairSelectorWidget.Tab.COMMODITIES);
            call(trade, "setMode", true);
            Gui.waitTicks(10);
            require("TradeScreen", "pair mode", () -> ((GuiElement) field(trade, "interMarketTradingPanel")).isEnabled());
            for (int tab = 0; tab < 2; tab++) {
                selectTab(field(trade, "interMarketTradingPanel"), tab);
                look("TradeScreen", "pair, exchange tab " + tab);
            }
            Object selector = field(trade, "pairSelectorWidget");
            call(selector, "openDropdown", pairSide());
            Gui.waitTicks(10);
            require("TradeScreen", "the open pair selector", () -> ((GuiElement) field(selector, "dropdownFrame")).isEnabled());
            look("TradeScreen", "pair selector open");
            call(trade, "setMode", false);
            close();
            Gui.onClient(() -> { // the player's own last markets back
                prefs.setLastMarketID(last);
                prefs.setLastPairHaveMarketID(have);
                prefs.setLastPairWantMarketID(want);
                StockMarketGuiElement.updatePlayerPreferences(prefs);
            });
        });
    }

    private void investmentTab() {
        screen("Investments", () -> {
            InvestmentTab tab = InvestmentScreenGuiTestSuite.openInvestmentsTab(world.second(), false);
            if (tab == null) {
                problem("Investments", "tab did not open");
                return;
            }
            InvestmentTradeView view = tab.getView();
            // the view prefers the market last looked at over the one the tab was opened with
            Gui.onClient(() -> view.showMarket(world.second()));
            loaded("Investments", "the item with a position",
                    () -> view.getSnapshot() != null && world.second().equals(view.getShownMarket()));
            InvestmentOrderPanel panel = view.getOrderPanel();
            orderStates(panel, "item with position");
            Gui.onClient(() -> view.showMarket(world.market()));
            loaded("Investments", "the item without a position", () -> world.market().equals(view.getShownMarket()));
            orderStates(panel, "item without position");
            call(view.getMarketList(), "setIndices", true);
            Gui.onClient(() -> view.showIndex(world.index()));
            loaded("Investments", "the index", () -> IndexTrading.key(world.index()).equals(view.getShownMarket()));
            Gui.waitTicks(20);
            orderStates(panel, "index selected");
            call(view.getMarketList(), "setIndices", false);

            Screen trade = (Screen) current();
            for (var mode : InvestmentTransferDialog.Mode.values()) {
                open(() -> new InvestmentTransferDialog(ClientCompat.screen(), view, mode, true));
                Gui.waitTicks(5);
                look("InvestmentTransferDialog", mode.name());
                Gui.onClient(() -> ClientCompat.setScreen(trade));
            }

            Gui.onClient(() -> tab.showPortfolio(true));
            loaded("Portfolio", "the statistics", () -> tab.getPortfolio().getStatistics() != null);
            for (int list = 0; list < 4; list++) {
                selectTab(tab.getPortfolio().getTabs(), list);
                look("Portfolio", "list tab " + list);
            }
            Gui.onClient(() -> { // the names of the account values end in "..." when they don't fit
                for (Label name : (Label[]) field(tab.getPortfolio(), "accountKeys"))
                    if (!name.getDisplayedText().equals(name.getText()))
                        problem("Portfolio", "'" + name.getText() + "' is cut to '" + name.getDisplayedText() + "'");
            });
        });
    }

    private void orderStates(InvestmentOrderPanel panel, String market) {
        for (boolean limit : new boolean[]{false, true})
            for (boolean isolated : new boolean[]{true, false}) {
                Gui.onClient(() -> {
                    set(panel, "limitMode", limit);
                    set(panel, "isolated", isolated);
                    ((TextBox) field(panel, "amountBox")).setText("123456.78");
                    if (limit) ((TextBox) field(panel, "limitPriceBox")).setText("123456.78");
                });
                call(panel, "layoutChanged");
                call(panel, "changed");
                look("Investments", market + ", " + (limit ? "limit" : "market") + (isolated ? ", isolated" : ", cross"));
            }
    }

    private void management() {
        screen("ManagementScreen", () -> {
            ManagementScreen screen = open(ManagementScreen::new);
            Object tabs = field(screen, "tabElement");
            Gui.waitTicks(20);
            // on purpose: without a selection these three are moved off screen with size 0 (CurrentMarketManagerWidget),
            // only "Selected market" and the buttons for all markets show
            hidden = e -> e.getParent() != null && e.getParent().getClass().getSimpleName().equals("CurrentMarketManagerWidget")
                    && e.getWidth() == 0 && e.getHeight() == 0 && e.getPosition().x == -1000;
            look("ManagementScreen", "overview, nothing selected");
            hidden = e -> false;
            call(screen, "onMarketSelected", world.second());
            Gui.waitTicks(20);
            require("ManagementScreen", "the selected market", () -> world.second().equals(screen.getSelectedMarketID()));
            look("ManagementScreen", "overview, market selected");
            call(screen, "onIndexSelected", world.info());
            Gui.waitTicks(20);
            look("ManagementScreen", "overview, index selected");

            selectTab(tabs, 1);
            Object create = field(screen, "createMarketTab");
            if (selectLargestCategory("ManagementScreen", create)) {
                look("ManagementScreen", "create markets");
                call(create, "onSelectAllClicked");
                look("ManagementScreen", "create markets, all selected");
            }

            selectTab(tabs, 2);
            Object index = field(screen, "createIndexTab");
            look("ManagementScreen", "create index, empty");
            loaded("ManagementScreen", "the templates", () -> !((List<?>) field(index, "templates")).isEmpty());
            Object template = Gui.onClient(() -> ((List<?>) field(index, "templates")).stream()
                    .max(Comparator.comparingInt(t -> ((List<?>) field(t, "legs")).size())).orElse(null));
            if (template != null) call(index, "loadTemplate", template);
            Gui.waitTicks(10);
            look("ManagementScreen", "create index, template loaded");

            selectTab(tabs, 3);
            Object presets = field(screen, "presetEditorTab");
            if (selectLargestCategory("ManagementScreen", presets)) {
                look("ManagementScreen", "presets, category selected");
                call(presets, "onNewCategoryClicked");
                look("ManagementScreen", "presets, new category");
            }
        });
    }

    /** Selects the category with the most presets in the Create Markets or Presets tab. */
    private boolean selectLargestCategory(String screen, Object tab) {
        loaded(screen, "the categories", () -> !((List<?>) field(tab, "visibleCategories")).isEmpty());
        String name = Gui.onClient(() -> ((List<?>) field(tab, "visibleCategories")).stream()
                .map(c -> (net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory) c)
                .max(Comparator.comparingInt(c -> c.getPresets().size())).map(c -> c.getCategory()).orElse(null));
        if (name == null) return false;
        call(tab, "onCategorySelected", name);
        Gui.waitTicks(5);
        return true;
    }

    private void marketDialogs() {
        screen("MarketManagementScreen", () -> {
            ManagementScreen parent = open(ManagementScreen::new);
            open(() -> new MarketManagementScreen(parent, world.second()));
            Gui.waitTicks(20);
            look("MarketManagementScreen", "market settings");
        });
        screen("CreateMarketScreen", () -> {
            ManagementScreen parent = open(ManagementScreen::new);
            open(() -> new CreateMarketScreen(parent));
            Gui.waitTicks(20);
            look("CreateMarketScreen", "opened");
        });
        screen("MarketSelectorPopup", () -> {
            ManagementScreen parent = open(ManagementScreen::new);
            open(() -> new MarketSelectorPopup(parent, id -> {}));
            Gui.waitTicks(20);
            look("MarketSelectorPopup", "opened");
        });
    }

    private void indexDialogs() {
        dialog("IndexSettingsScreen", parent -> {
            var settings = open(() -> new IndexSettingsScreen(parent, world.index()));
            loaded("IndexSettingsScreen", "the index", () -> field(settings, "info") != null);
        });
        dialog("IndexDeleteDialog", parent -> open(() -> new IndexDeleteDialog(parent, world.info(), () -> {})));
        dialog("MarketDeleteWarningDialog", parent ->
                open(() -> new MarketDeleteWarningDialog(parent, world.market(), List.of(world.info(), world.info()), () -> {})));
        dialog("ItemPickerDialog", parent -> open(() -> new ItemPickerDialog(parent, s -> false, s -> {})));
        dialog("ManualMarketDialog", parent ->
                open(() -> new ManualMarketDialog(parent, "minecraft:polished_blackstone_brick_stairs", ok -> {})));
        dialog("IndexIconEditor", parent -> {
            Gui.onClient(() -> IndexIconEditor.open(parent, InvestmentScreenGuiTestSuite.LAYERED_ICON, text -> {}));
            Gui.waitTicks(10);
        });
    }

    private void dialog(String name, Consumer<ManagementScreen> show) {
        screen(name, () -> {
            show.accept(open(ManagementScreen::new));
            Gui.waitTicks(10);
            if (current() instanceof ManagementScreen) problem(name, "the dialog did not open");
            else look(name, "opened");
        });
    }

    private void settings() {
        screen("ModSettingsScreen", () -> {
            Gui.onClient(() -> ModSettingsScreen.open(null));
            ModSettingsScreen mod = Gui.waitForScreen(ModSettingsScreen.class, LOAD_TICKS);
            loaded("ModSettingsScreen", "the settings", mod::isLoaded);
            look("ModSettingsScreen", "as opened");
            Gui.onClient(() -> expand(mod.getGui().getElements()));
            look("ModSettingsScreen", "all sections open");
        });
        screen("InvestmentSettingsScreen", () -> {
            var screen = open(() -> new InvestmentSettingsScreen(null));
            loaded("InvestmentSettingsScreen", "the settings", screen::isLoaded);
            look("InvestmentSettingsScreen", "as opened");
            Gui.onClient(() -> screen.select(world.second()));
            Gui.waitTicks(10);
            look("InvestmentSettingsScreen", "market selected");
        });
        screen("InvestmentSwitchOffDialog", () -> {
            List<InvestmentManager.AffectedAccount> accounts = new ArrayList<>();
            for (int i = 0; i < 12; i++)
                accounts.add(new InvestmentManager.AffectedAccount(100_000 + i, 25, 25, 100_000_000_00L, -100_000_000_00L));
            Gui.onClient(() -> {
                String key = "gui.stockmarket.investment.switch_off.";
                InvestmentSwitchOffDialog.open(null, Component.translatable(key + "title").getString(),
                        Component.translatable(key + "message", accounts.size()).getString(),
                        Component.translatable(key + "confirm").getString(), accounts, () -> {});
            });
            Gui.waitTicks(5);
            look("InvestmentSwitchOffDialog", "12 accounts");
        });
    }

    private static void expand(List<GuiElement> elements) {
        for (GuiElement e : List.copyOf(elements)) {
            if (e instanceof ExpandablePanel panel) panel.setExpanded(true);
            expand(e instanceof ListView list ? list.getChilds() : e.getRenderedChilds());
        }
    }

    private void investmentAdmin() {
        screen("InvestmentMarketStatsScreen", () -> {
            Gui.onClient(() -> InvestmentMarketStatsScreen.open(null));
            var stats = Gui.waitForScreen(InvestmentMarketStatsScreen.class, LOAD_TICKS);
            loaded("InvestmentMarketStatsScreen", "the statistics", () -> stats.getSelected() != null);
            Gui.onClient(() -> stats.select(world.second()));
            Gui.waitTicks(20);
            look("InvestmentMarketStatsScreen", "market selected");
        });
        screen("InvestmentAdminScreen", () -> {
            ManagementScreen parent = open(ManagementScreen::new);
            var admin = open(() -> new InvestmentAdminScreen(world.setup().account, parent));
            loaded("InvestmentAdminScreen", "the account", admin::isLoaded);
            look("InvestmentAdminScreen", "account");
            call(admin, "queue", InvestmentAdminAction.of(InvestmentAdminAction.Kind.CLOSE_POSITION, world.second(), 0, 0, false));
            call(admin, "queue", InvestmentAdminAction.of(InvestmentAdminAction.Kind.LOCK_ITEM, world.market(), 0, 0, true));
            require("InvestmentAdminScreen", "two queued changes", () -> ((List<?>) field(admin, "queue")).size() == 2);
            look("InvestmentAdminScreen", "queued changes");
            open(() -> InvestmentAdminDialog.amount(admin, Component.translatable("gui.stockmarket.investment.admin.amount_title",
                    "Polished Blackstone Brick Stairs").getString(), 100_000_000_00L, v -> {}));
            look("InvestmentAdminDialog", "amount");
        });
    }

    private void newsAndPlugins() {
        screen("NewsScreen", () -> {
            open(NewsScreen::new);
            Gui.waitTicks(20);
            look("NewsScreen", "opened");
        });
        screen("PluginManagementScreen", () -> {
            PluginManagementScreen plugins = open(() -> new PluginManagementScreen(null));
            loaded("PluginManagementScreen", "the plugins", () -> !plugins.entries().isEmpty());
            look("PluginManagementScreen", "list");
            var entry = Gui.onClient(() -> plugins.entries().get(0));
            popup("PluginCreatePopup", plugins);
            popup("MarketSubscribeScreen", plugins, entry.getInstanceID(),
                    List.of(world.market(), world.second()), List.of(world.market()));
        });
        int count = 0;
        for (int i = 0; i == 0 || i < count; i++) {
            int at = i;
            int[] entries = {0};
            screen("PluginDetailScreen", () -> pluginDetail(at, entries));
            count = entries[0];
        }
    }

    /** The private popups of the plugin screen. */
    private void popup(String simpleName, PluginManagementScreen parent, Object... more) {
        open(() -> {
            try {
                var constructor = Class.forName(PluginManagementScreen.class.getName() + "$" + simpleName)
                        .getDeclaredConstructors()[0];
                constructor.setAccessible(true);
                List<Object> args = new ArrayList<>(List.of(parent));
                args.addAll(List.of(more));
                return (Screen) constructor.newInstance(args.toArray());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        look(simpleName, "opened");
        Gui.onClient(() -> ClientCompat.setScreen(parent));
    }

    /** The own screen of plugin entry {@code at}, if it has one; the news plugin's tabs and dialogs with it. */
    private void pluginDetail(int at, int[] count) {
        PluginManagementScreen plugins = open(() -> new PluginManagementScreen(null));
        loaded("PluginManagementScreen", "the plugins", () -> !plugins.entries().isEmpty());
        count[0] = Gui.onClient(() -> plugins.entries().size());
        if (at >= count[0]) return;
        var entry = Gui.onClient(() -> plugins.entries().get(at));
        if (!(Gui.onClient(() -> field(entry, "pluginGuiElement")) instanceof PluginGuiElement<?, ?> form)
                || !Gui.onClient(form::needsCustomScreen))
            return;
        String type = form.getClass().getSimpleName();
        call(entry, "onOpenPluginScreen");
        Gui.waitForScreen(PluginDetailScreen.class, LOAD_TICKS);
        Gui.onClient(() -> form.setActiveMarket(world.second()));
        Gui.waitTicks(20);
        look("PluginDetailScreen", type);
        if (!(form instanceof NewsPluginGuiElement news)) return;
        for (int tab = 0; tab < 3; tab++) {
            selectTab(field(news, "tabElement"), tab);
            Gui.waitTicks(10);
            look("PluginDetailScreen", type + " tab " + tab);
            if (tab == 1) cooldownRows(news, type);
        }
        Screen detail = (Screen) current();
        String headline = "Record harvest sends polished blackstone brick stairs to an all time high";
        open(() -> new NewsEventDetailsScreen(detail, news, InvestmentScreenGuiTestSuite.newsEvent("sm559", headline,
                world.second(), "minecraft:polished_blackstone_brick_stairs")));
        Gui.waitTicks(5);
        look("NewsEventDetailsScreen", "one market");
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) lines.add(headline);
        open(() -> NewsDialogScreen.confirmDialogWithOption(detail, Component.translatable("gui.stockmarket.news_plugin.reset_stacked_title"),
                lines, Component.translatable("gui.modutilities.save"), Component.translatable("gui.stockmarket.news_plugin.tab_scheduler"),
                false, b -> {}));
        look("NewsDialogScreen", "20 lines with option");
        Gui.onClient(() -> ClientCompat.setScreen(detail));
    }

    /** The All Events rows with the Reset cooldown button, which only shows while a cooldown runs. */
    private void cooldownRows(NewsPluginGuiElement news, String type) {
        List<?> rows = (List<?>) field(field(news, "allEventsTab"), "rows");
        loaded("PluginDetailScreen", "the event rows", () -> !rows.isEmpty());
        Gui.onClient(() -> rows.forEach(row -> ((Button) field(row, "resetCooldownButton")).setEnabled(true)));
        look("PluginDetailScreen", type + " cooldown running");
        Gui.onClient(() -> {
            if (rows.isEmpty()) return;
            Button reset = (Button) field(rows.get(0), "resetCooldownButton");
            int room = reset.getLeft() - ((GuiElement) field(rows.get(0), "enabledBox")).getRight();
            StockMarketMod.LOGGER.info("SM559 room for the event name beside '{}': {} of {}", reset.getText(), room,
                    ((GuiElement) rows.get(0)).getWidth());
            if (room < 120) problem("PluginDetailScreen", "only " + room + " left for the event name beside '" + reset.getText() + "'");
        });
    }

    private void displays() {
        var chart = StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART;
        Map<String, Supplier<Screen>> screens = new LinkedHashMap<>();
        screens.put("DisplayConfigScreen none", () -> new DisplayConfigScreen(BlockPos.ZERO,
                StockMarketDisplayBlockEntity.DisplayType.NONE, null, null));
        screens.put("DisplayConfigScreen market", () -> new DisplayConfigScreen(BlockPos.ZERO, chart, world.second(), null));
        screens.put("DisplayConfigScreen pair", () -> new DisplayConfigScreen(BlockPos.ZERO, chart, world.second(), world.market()));
        screens.put("DisplayChartScreen market", () -> new DisplayChartScreen(BlockPos.ZERO, world.second(), null,
                BlockPos.ZERO.asLong(), null));
        screens.put("DisplayChartScreen pair", () -> new DisplayChartScreen(BlockPos.ZERO, world.second(), world.market(),
                BlockPos.ZERO.asLong(), null));
        screens.forEach((key, supplier) -> {
            String[] name = key.split(" ");
            screen(name[0], () -> {
                open(supplier);
                Gui.waitTicks(10);
                look(name[0], name[1]);
            });
        });
    }

    /** @return the constant of the pair selector's private side enum for the "have" slot */
    private static Object pairSide() {
        try {
            return Class.forName(PairSelectorWidget.class.getName() + "$Side").getEnumConstants()[0];
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    // ── question windows ─────────────────────────────────────────────────────

    /** @return a text of this mod in the current language */
    private static String text(String key, Object... args) {
        return Component.translatable("gui.stockmarket." + key, args).getString();
    }

    /**
     * The question windows with this mod's texts and long arguments, built from the same keys as their call sites, over a
     * screen of this mod (whose GUI scale they take over). ModUtilities' own words stay in the client's language.
     */
    private void questions() {
        String name = INDEX_NAME, headline = "Record harvest sends polished blackstone brick stairs to an all time high";
        question("unsaved", p -> QuestionScreen.unsavedChanges(p, () -> {}, () -> {})
                .disableAction(text("mod_settings_screen.apply.unavailable")));
        ask("delete market", "management_screen.ask_remove_title", "management_screen.ask_remove_message",
                "management_screen.remove_market");
        ask("maintenance all", "management_screen.general.maintenance_all_markets",
                "management_screen.maintenance_all.question", "management_screen.general.maintenance_all_markets");
        ask("end maintenance all", "management_screen.general.end_maintenance_all_markets",
                "management_screen.end_maintenance_all.question", "management_screen.general.end_maintenance_all_markets");
        ask("max order size", "mod_settings_screen.apply_all_max_order.confirm_title",
                "mod_settings_screen.apply_all_max_order.confirm_message", "mod_settings_screen.apply_all_max_order",
                "1000", "100000000");
        ask("trading hours", "market_settings_widget.apply_all_hours_confirm.title",
                "market_settings_widget.apply_all_hours_confirm.message", "market_settings_widget.apply_all_hours",
                "23:59", "23:59");
        ask("plugin apply all", "plugin_gui.apply_all_confirm_title", "plugin_gui.apply_all_confirm_message",
                "plugin_gui.apply_all", name, "1000");
        ask("delete plugin", "plugin_management_screen.delete_confirm_title",
                "plugin_management_screen.delete_confirm_message", "plugin_management_screen.delete_confirm_button", name);
        ask("delete category", "preset_editor_tab.delete_question.title", "preset_editor_tab.delete_question",
                "preset_editor_tab.delete", name);
        ask("delete template", "index_admin.create.delete_template.question.title",
                "index_admin.create.delete_template.question", "index_admin.delete.action", name);
        ask("replace template", "index_admin.create.replace.title", "index_admin.create.replace.question",
                "index_admin.create.replace.action");
        ask("clear news", "news_screen.clear.title", "news_screen.clear.question", "news_screen.clear_button");
        ask("clear order history", "order_history_panel.clear.question_title", "order_history_panel.clear.question",
                "order_history_panel.clear");
        ask("stop all events", "news_plugin.stop_all_confirm_title", "news_plugin.stop_all_confirm_message",
                "news_plugin.stop_all");
        question("trigger event", p -> new QuestionScreen(p, text("news_plugin.confirm_trigger_requirements_title"),
                String.join("\n", text("news_plugin.confirm_trigger_message", "23h 59m", headline),
                        text("news_plugin.confirm_trigger_requirements"), headline, headline, headline, "sm559"),
                text("news_plugin.confirm_trigger_yes"), () -> {}));
        question("admin save", p -> {
            StringBuilder lines = new StringBuilder();
            for (int i = 1; i <= 12; i++)
                lines.append(i).append(" - ").append(text("investment.admin.eff_pays", "100,000,000.00")).append('\n');
            return new QuestionScreen(p, text("investment.admin.confirm_title", 12, 100_000),
                    lines + "\n" + text("investment.admin.confirm_warn"), QuestionWindow.word("save"), () -> {})
                    .width(440).danger();
        });
    }

    private void ask(String name, String title, String message, String action, Object... args) {
        question(name, p -> new QuestionScreen(p, text(title), text(message, args), text(action), () -> {}).danger());
    }

    private void question(String name, java.util.function.Function<Screen, QuestionScreen> build) {
        String screenName = "Question '" + name + "'"; // part of the find's key: all windows have the same elements
        screen(screenName, () -> {
            Screen parent = open(ManagementScreen::new);
            QuestionScreen question = open(() -> build.apply(parent));
            look(screenName, "open");
            // geometry alone cannot see a title or button word that is wider than its box
            Gui.onClient(() -> {
                for (GuiElement e : question.getWindow().getRenderedChilds()) {
                    String words = e instanceof Button b ? b.getText() : e instanceof Label l ? l.getText() : null;
                    if (words != null && e.getTextWidth(words) > e.getWidth())
                        add(screenName, "open", new InsideWindow.Find(false, "TEXT" + words, "TEXT CUT '" + words + "' needs "
                                + e.getTextWidth(words) + ", has " + e.getWidth()));
                }
            });
        });
    }

    // ── the check itself ─────────────────────────────────────────────────────

    /** One fault of each kind, built on purpose. */
    private static final class Broken extends GuiScreen {
        private final TabElement tabs = new TabElement();
        private final Button outsideTab = new Button("outside tab"), outsideWindow = new Button("outside window"),
                first = new Button("first"), second = new Button("second"), over = new Button("over");
        private final Label covered = new Label("covered text");

        Broken() {
            super(Component.literal("SM-559 counter-check"));
            Frame page = new Frame();
            page.addChild(outsideTab);
            tabs.addTab("tab", page);
            for (GuiElement e : new GuiElement[]{tabs, outsideWindow, first, second, covered, over}) addElement(e);
        }

        @Override
        protected void updateLayout(net.kroia.modutilities.gui.Gui gui) {
            tabs.setBounds(0, 0, 150, 60);
            outsideTab.setBounds(5, 80, 60, 16); // inside the window, but below the tab's page
            outsideWindow.setBounds(getWidth() + 10, 5, 60, 16);
            first.setBounds(5, 100, 60, 16);
            second.setBounds(35, 100, 60, 16);
            covered.setBounds(5, 130, 80, 12);
            over.setBounds(20, 130, 40, 16);
        }
    }

    /** Proves that {@link InsideWindow} reports these faults and nothing else. */
    private TestResult counterCheck() {
        try {
            open(Broken::new);
            List<String> found = Gui.onClient(() -> InsideWindow.check(ClientCompat.screen()).stream()
                    .map(InsideWindow.Find::text).toList());
            List<String> expected = List.of("CUT Button 'outside tab'", "CUT Button 'outside window'",
                    "OVERLAP Button 'first'", "TEXT UNDER Label 'covered text'");
            boolean all = found.size() == expected.size()
                    && expected.stream().allMatch(e -> found.stream().anyMatch(f -> f.startsWith(e)));
            return all ? pass("exactly the built faults were reported")
                    : fail("expected " + expected + ", reported " + found);
        } finally {
            close();
        }
    }
}
