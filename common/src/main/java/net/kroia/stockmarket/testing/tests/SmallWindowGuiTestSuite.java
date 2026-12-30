package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.client.ClientGuiSettings;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.modutilities.gui.elements.ExpandablePanel;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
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
import java.util.function.Supplier;

/**
 * SM-559: every screen at Minecraft's default window (854x480 = 427x240 GUI units) in all four languages: nothing
 * clickable may be cut off by a parent or the window, or lie over another clickable element ({@link InsideWindow}).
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
        addTest("small_window_trade_screen", () -> run(this::tradeScreen));
        addTest("small_window_investment_tab", () -> run(this::investmentTab));
        addTest("small_window_management", () -> run(this::management));
        addTest("small_window_market_dialogs", () -> run(this::marketDialogs));
        addTest("small_window_index_dialogs", () -> run(this::indexDialogs));
        addTest("small_window_settings", () -> run(this::settings));
        addTest("small_window_investment_admin", () -> run(this::investmentAdmin));
        addTest("small_window_news_and_plugins", () -> run(this::newsAndPlugins));
        addTest("small_window_displays", () -> run(this::displays));
    }

    // ── frame ────────────────────────────────────────────────────────────────

    /** Sets up the world, runs {@code screens} once per language and reports what was found. */
    private TestResult run(Runnable screens) {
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
                    screens.run();
                    return null;
                });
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
        loaded("setup", () -> client.MARKET_MANAGER.getMarket(id) != null && client.MARKET_MANAGER.getMarket(second) != null);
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
            InsideWindow.check(shown).forEach(f -> add(screen, state, f));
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

    private void loaded(String screen, BooleanSupplier onClient) {
        if (!Gui.waitUntil(onClient, LOAD_TICKS)) problem(screen, "data did not arrive");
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
            loaded("TradeScreen", trade::isInvestmentsTabShown);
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
            for (int tab = 0; tab < 2; tab++) {
                selectTab(field(trade, "interMarketTradingPanel"), tab);
                look("TradeScreen", "pair, exchange tab " + tab);
            }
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
            loaded("Investments", () -> view.getSnapshot() != null && world.second().equals(view.getShownMarket()));
            InvestmentOrderPanel panel = view.getOrderPanel();
            orderStates(panel, "item with position");
            Gui.onClient(() -> view.showMarket(world.market()));
            loaded("Investments", () -> world.market().equals(view.getShownMarket()));
            orderStates(panel, "item without position");
            call(view.getMarketList(), "setIndices", true);
            Gui.onClient(() -> view.showIndex(world.index()));
            loaded("Investments", () -> IndexTrading.key(world.index()).equals(view.getShownMarket()));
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
            loaded("Portfolio", () -> tab.getPortfolio().getStatistics() != null);
            for (int list = 0; list < 4; list++) {
                selectTab(tab.getPortfolio().getTabs(), list);
                look("Portfolio", "list tab " + list);
            }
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
            look("ManagementScreen", "overview, nothing selected");
            call(screen, "onMarketSelected", world.second());
            Gui.waitTicks(20);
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
            loaded("ManagementScreen", () -> !((List<?>) field(index, "templates")).isEmpty());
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
        loaded(screen, () -> !((List<?>) field(tab, "visibleCategories")).isEmpty());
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
            loaded("IndexSettingsScreen", () -> field(settings, "info") != null);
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
            look(name, "opened");
        });
    }

    private void settings() {
        screen("ModSettingsScreen", () -> {
            Gui.onClient(() -> ModSettingsScreen.open(null));
            ModSettingsScreen mod = Gui.waitForScreen(ModSettingsScreen.class, LOAD_TICKS);
            loaded("ModSettingsScreen", mod::isLoaded);
            look("ModSettingsScreen", "as opened");
            Gui.onClient(() -> expand(mod.getGui().getElements()));
            look("ModSettingsScreen", "all sections open");
        });
        screen("InvestmentSettingsScreen", () -> {
            var screen = open(() -> new InvestmentSettingsScreen(null));
            loaded("InvestmentSettingsScreen", screen::isLoaded);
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
            loaded("InvestmentMarketStatsScreen", () -> stats.getSelected() != null);
            Gui.onClient(() -> stats.select(world.second()));
            Gui.waitTicks(20);
            look("InvestmentMarketStatsScreen", "market selected");
        });
        screen("InvestmentAdminScreen", () -> {
            ManagementScreen parent = open(ManagementScreen::new);
            var admin = open(() -> new InvestmentAdminScreen(world.setup().account, parent));
            loaded("InvestmentAdminScreen", admin::isLoaded);
            look("InvestmentAdminScreen", "account");
            call(admin, "queue", InvestmentAdminAction.of(InvestmentAdminAction.Kind.CLOSE_POSITION, world.second(), 0, 0, false));
            call(admin, "queue", InvestmentAdminAction.of(InvestmentAdminAction.Kind.LOCK_ITEM, world.market(), 0, 0, true));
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
            loaded("PluginManagementScreen", () -> !plugins.entries().isEmpty());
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
        loaded("PluginManagementScreen", () -> !plugins.entries().isEmpty());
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
}
