package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.layered.client.LayeredLookEditor;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.data.filter.EqualityFilter;
import net.kroia.stockmarket.data.table.record.MarketPriceStruct;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexDefinition.Leg;
import net.kroia.stockmarket.investment.IndexPosition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.investment.InvestmentAccount;
import net.kroia.stockmarket.investment.InvestmentAdminAction;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.screen.ModSettingsScreen;
import net.kroia.stockmarket.screen.TradeScreen;
import net.kroia.stockmarket.screen.custom.DisplayChartScreen;
import net.kroia.stockmarket.screen.index.IndexClient;
import net.kroia.stockmarket.screen.index.IndexDeleteDialog;
import net.kroia.stockmarket.screen.index.IndexIconEditor;
import net.kroia.stockmarket.screen.index.IndexSettingsScreen;
import net.kroia.stockmarket.screen.index.ManualMarketDialog;
import net.kroia.stockmarket.screen.index.MarketDeleteWarningDialog;
import net.kroia.stockmarket.screen.investment.InvestmentAdminScreen;
import net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentSettingsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentSwitchOffDialog;
import net.kroia.stockmarket.screen.investment.InvestmentTab;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.Supplier;

/**
 * SM-444: the documentation pictures of the 2.4.0 screens (indices, investments, cascade depth, display full screen),
 * on the market world of {@link DocsScreenshotSuite} (its fixture is built here when this suite runs alone:
 * {@code --only stockmarket/sm_docs_shots/DocsInvestmentShotsSuite}). Same client options as that suite.
 * <p>
 * The create-index shots come first (no investment data needed). {@code investment_fixture} then opens positions on the
 * player's account, three indices and some days of profit and open interest history; {@code cleanup} (last) removes
 * them again.
 */
public class DocsInvestmentShotsSuite extends DocsScreenshotSuite {

    private static final long HOUR_MS = 3_600_000L;
    /** Money (whole coins) a position is worth. */
    private static final double POSITION_VALUE = 800;
    /** Money (whole coins) moved into the investment account. */
    private static final long MAIN_MONEY = 8_000;
    /** Two layers (blue bars, a small red pickaxe bottom right); dark tints, the index card is white. */
    private static final String LAYERED_ICON = "[{\"symbol\":\"stockmarket:bars\",\"tint\":-14659376},"
            + "{\"symbol\":\"stockmarket:pickaxe\",\"tint\":-2084816,\"small\":true,\"slot\":8}]";

    /** Indices created by {@link #test_investmentFixture()}: industry metals, gemstones, builder's mix. */
    private final List<Integer> indices = new ArrayList<>();
    private boolean ready;
    private boolean enabledBefore;
    private String leveragesBefore;
    private Long oiFactorBefore;

    @Override
    public void registerTests() {
        addTest("fixture", this::test_fixture);
        addTest("create_index", () -> shot("stockmarket/indices/create-index.png", this::createIndexEditor));
        addTest("add_item", () -> shot("stockmarket/indices/add-item.png", this::addItem));
        addTest("manual_market", () -> shot("stockmarket/indices/manual-market.png", this::manualMarket));
        addTest("icon_editor", () -> shot("stockmarket/indices/icon-editor.png", this::iconEditor));
        addTest("display_fullscreen", () -> shot("stockmarket/display-fullscreen.png", this::displayFullscreen));
        addTest("investment_fixture", this::test_investmentFixture);
        investmentShot("index_settings", "stockmarket/indices/index-settings.png", this::indexSettings);
        investmentShot("retire_index", "stockmarket/indices/retire-index.png", this::retireIndex);
        investmentShot("market_delete_warning", "stockmarket/indices/market-delete-warning.png", this::marketDeleteWarning);
        investmentShot("trade_index", "stockmarket/indices/trade-index.png", this::tradeIndex);
        investmentShot("portfolio", "stockmarket/investments-portfolio.png", () -> portfolio(0));
        investmentShot("statistics", "stockmarket/investments-statistics.png", () -> portfolio(2)); // History tab + profit chart
        investmentShot("trade", "stockmarket/investments-trade.png", this::investmentTrade);
        investmentShot("cascade_depth", "stockmarket/plugins/cascade-depth-settings.png", this::cascadeSettings);
        investmentShot("mod_settings_investment", "stockmarket/mod-settings-investment.png", this::modSettingsInvestment);
        investmentShot("investment_settings", "stockmarket/investment-settings.png", this::investmentSettings);
        investmentShot("switch_off", "stockmarket/investment-switch-off.png", this::switchOff);
        investmentShot("investment_admin", "stockmarket/investment-admin.png", this::investmentAdmin);
        investmentShot("market_statistics", "stockmarket/investment-market-statistics.png", this::marketStatistics);
        addTest("cleanup", this::test_cleanup);
    }

    private void investmentShot(String name, String file, Supplier<String> prepare) {
        addTest(name, () -> ready ? shot(file, prepare) : skip("investment fixture not built"));
    }

    // ---------------------------------------------------------------- fixture (server side)

    private static StockMarketModBackend.ServerInstances backend() {
        return StockMarketModBackend.getServerInstances();
    }

    private static InvestmentManager manager() {
        return backend().INVESTMENT_MANAGER;
    }

    private static MinecraftServer server() {
        return Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
    }

    private <T> T onServerSync(Supplier<T> call) {
        return await(server().submit(call), 60_000);
    }

    private static ServerMarket market(Item item) {
        return backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(fixture.market(item));
    }

    /** One position of the fixture: market, long (+1) or short (-1), current price / entry price. */
    private record Pos(Item item, int sign, double end, int leverage, boolean closed) {}

    /** Current / entry index price of the two index positions (long Industry Metals, short Gemstones). */
    private static final double[] INDEX_END = {1.07, 0.93};

    private static final List<Pos> POSITIONS = List.of(
            new Pos(Items.IRON_INGOT, 1, 1.06, 10, false),
            new Pos(Items.DIAMOND, 1, 1.09, 3, false),
            new Pos(Items.GOLD_INGOT, 1, 0.92, 3, false),
            new Pos(Items.EMERALD, -1, 1.07, 2, false),
            new Pos(Items.COPPER_INGOT, 1, 1.06, 3, true),
            new Pos(Items.REDSTONE, -1, 0.95, 2, true),
            new Pos(Items.LAPIS_LAZULI, 1, 0.97, 2, true));

    private TestResult test_investmentFixture() {
        if (fixture == null) return skip(String.valueOf(fixtureProblem));
        try {
            // the admin screen needs the BankSystem admin flag (else set only by DocsWorldShotsSuite's alerts)
            if (!Boolean.TRUE.equals(await(BankSystemMod.getAPI().getServerBankManager().getAsync()
                    .setBanksystemAdminModeAsync(fixture.self(), true), WAIT_MS)))
                return fail("BankSystem admin flag not set");
            long scale = onServerSync(() -> (long) backend().BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor());
            String problem = onServerSync(() -> openPositions(scale));
            if (problem != null) return fail(problem);
            if (!waitServer(() -> filled())) return fail("positions not filled: " + onServerSync(this::describePositions));
            onServerSync(this::shiftEntries);
            onServerSync(this::writeProfitHistory);
            problem = onServerSync(() -> {
                for (Pos p : POSITIONS)
                    if (p.closed()) {
                        Result r = manager().closePosition(fixture.account(), market(p.item()).getItemID(), null);
                        if (r != Result.SUCCESS) return "close of " + p.item() + " refused: " + r;
                    }
                return null;
            });
            if (problem != null) return fail(problem);
            if (!waitServer(() -> POSITIONS.stream().filter(Pos::closed).allMatch(p -> size(p.item()) == 0)))
                return fail("positions not closed: " + onServerSync(this::describePositions));
            problem = onServerSync(() -> attachOrders(scale));
            if (problem != null) return fail(problem);
            onServerSync(this::writeMarketSeries);
            smoothPriceHistory();
            ready = true;
            return pass(onServerSync(this::describePositions));
        } catch (RuntimeException e) {
            return fail("investment fixture: " + e);
        }
    }

    /** Server thread: settings, money, indices and all market orders. Returns a problem or null. */
    private @Nullable String openPositions(long scale) {
        var settings = backend().SERVER_SETTINGS.INVESTMENT;
        enabledBefore = settings.ENABLED.get();
        leveragesBefore = settings.LEVERAGE_LIST.get();
        oiFactorBefore = settings.MAX_OPEN_INTEREST_FACTOR.get();
        settings.ENABLED.set(true);
        settings.LEVERAGE_LIST.set("1,2,3,5,10");
        settings.MAX_OPEN_INTEREST_FACTOR.set(1000L);
        int account = fixture.account();
        manager().closeAccount(account, "docs shots");
        manager().test_removeAccount(account);
        Result r = manager().transfer(account, InvestmentManager.TransferKind.BANK_TO_MAIN, null, MAIN_MONEY * scale, null);
        if (r != Result.SUCCESS) return "deposit refused: " + r;

        indices.clear();
        String problem = createIndex("Industry Metals", "item:minecraft:iron_ingot",
                leg(Items.IRON_INGOT, 4), leg(Items.GOLD_INGOT, 1), leg(Items.COPPER_INGOT, 8));
        if (problem == null) problem = createIndex("Gemstones", "item:minecraft:diamond",
                leg(Items.DIAMOND, 1), leg(Items.EMERALD, 1), leg(Items.LAPIS_LAZULI, 4));
        if (problem == null) problem = createIndex("Builder's Mix", LAYERED_ICON,
                leg(Items.IRON_INGOT, 1), leg(Items.COAL, 2), leg(Items.OAK_LOG, 4));
        if (problem != null) return problem;

        for (Pos p : POSITIONS) {
            ServerMarket m = market(p.item());
            double price = MarketManager.convertToRealAmountStatic(m.getCurrentMarketPrice());
            long units = Math.max(1, Math.round(POSITION_VALUE / price)) * scale;
            boolean isolated = p.item() == Items.IRON_INGOT;
            if (isolated) {
                // margin of a 10x position plus 10 percent
                long margin = (long) (units / (double) scale * price * scale * 1.1 / p.leverage());
                r = manager().transfer(account, InvestmentManager.TransferKind.MAIN_TO_ISOLATED, m.getItemID(), margin, null);
                if (r != Result.SUCCESS) return "isolated transfer refused: " + r;
            }
            r = manager().placeMarketOrder(account, m.getItemID(), p.sign() * units, isolated, p.leverage(), null);
            if (r != Result.SUCCESS) return "order on " + p.item() + " refused: " + r;
        }
        for (int i = 0; i < 2; i++) { // long Industry Metals, short Gemstones
            IndexDefinition d = manager().indices().get(indices.get(i));
            double price = MarketManager.convertToRealAmountStatic(manager().indices().price(d));
            long units = Math.max(1, Math.round(POSITION_VALUE / price)) * scale;
            r = manager().indices().placeMarketOrder(account, d.id, i == 0 ? units : -units, false, 2, null);
            if (r != Result.SUCCESS) return "order on " + d.name + " refused: " + r;
        }
        return null;
    }

    private static Leg leg(Item item, int quantity) {
        return new Leg(fixture.market(item), quantity);
    }

    private @Nullable String createIndex(String name, String icon, Leg... legs) {
        // leftovers of an aborted run
        for (IndexDefinition d : List.copyOf(manager().indices().all()))
            if (d.name.equals(name)) manager().indices().retire(d.id, "docs shots");
        IndexTrading.CreateResult r = manager().indices().create(name, icon, new int[]{1, 2, 3, 5}, List.of(legs));
        if (r.def() == null) return "index " + name + ": " + r.problem();
        // the index chart starts at the creation: as old as most of the legs' candle history
        try {
            Field created = IndexDefinition.class.getDeclaredField("createdMs");
            created.setAccessible(true);
            created.setLong(r.def(), System.currentTimeMillis() - 30 * HOUR_MS);
        } catch (ReflectiveOperationException e) {
            return "index " + name + ": " + e;
        }
        indices.add(r.def().id);
        return null;
    }

    private static long size(Item item) {
        InvestmentAccount a = manager().getAccount(fixture.account());
        InvestmentAccount.ItemState s = a == null ? null : a.items.get(fixture.market(item));
        return s == null ? 0 : s.size;
    }

    private boolean filled() {
        InvestmentAccount a = manager().getAccount(fixture.account());
        for (Pos p : POSITIONS) {
            InvestmentAccount.ItemState s = a.items.get(fixture.market(p.item()));
            if (s == null || s.size == 0 || s.pendingOrder != null) return false;
        }
        for (int i = 0; i < 2; i++) {
            IndexPosition p = a.indices.get(indices.get(i));
            if (p == null || p.units == 0) return false;
        }
        return true;
    }

    private String describePositions() {
        StringBuilder sb = new StringBuilder();
        for (Pos p : POSITIONS) sb.append(p.item()).append('=').append(size(p.item())).append(' ');
        InvestmentAccount a = manager().getAccount(fixture.account());
        for (int id : indices) {
            IndexPosition p = a == null ? null : a.indices.get(id);
            sb.append("index ").append(id).append('=').append(p == null ? 0 : p.units).append(' ');
        }
        return sb.toString();
    }

    /**
     * Server thread: gives the positions their profit or loss by moving the entry values (moving the market price
     * instead does not survive the engine).
     */
    private Void shiftEntries() {
        InvestmentAccount a = manager().getAccount(fixture.account());
        for (Pos p : POSITIONS) {
            InvestmentAccount.ItemState s = a.items.get(fixture.market(p.item()));
            s.entryValue = Math.round(s.entryValue / p.end());
            s.tradeEntryMoney = Math.round(s.tradeEntryMoney / p.end());
        }
        for (int i = 0; i < INDEX_END.length; i++) {
            IndexPosition p = a.indices.get(indices.get(i));
            for (int leg = 0; leg < p.legEntry.length; leg++) p.legEntry[leg] = Math.round(p.legEntry[leg] / INDEX_END[i]);
            p.tradeEntryValue = Math.round(p.tradeEntryValue / INDEX_END[i]);
        }
        return null;
    }

    /**
     * Server thread (one task, so no engine tick sees the intermediate prices): five days of profit points, each at
     * prices on a noisy path from the position's entry price to the current price, where the markets stay.
     */
    private Void writeProfitHistory() {
        Map<Pos, Long> current = new LinkedHashMap<>();
        for (Pos p : POSITIONS) current.put(p, market(p.item()).getCurrentMarketPrice());
        Random random = new Random(11);
        long now = System.currentTimeMillis();
        int steps = 40;
        for (int k = 0; k <= steps; k++) {
            double t = k / (double) steps;
            for (var e : current.entrySet()) {
                double noise = k == 0 || k == steps ? 0 : random.nextGaussian() * 0.012;
                double entry = 1 / e.getKey().end();
                market(e.getKey().item()).test_setCurrentMarketPrice(
                        Math.max(1, Math.round(e.getValue() * (entry + (1 - entry) * t + noise))));
            }
            manager().test_recordProfits(fixture.account(), now - (steps - k) * 3 * HOUR_MS);
        }
        for (Pos p : POSITIONS) market(p.item()).test_resetVirtualOrderBookVolume();
        return null;
    }

    /**
     * The fixture orders moved the prices within a minute. Waits for that candle to be stored, then writes every
     * market's history again, ending at the price it has now, and lets the client load its markets anew.
     */
    private void smoothPriceHistory() {
        for (int i = 0; i < 15; i++) Gui.waitTicks(100);
        long seed = 101;
        for (Item item : List.of(Items.IRON_INGOT, Items.DIAMOND, Items.GOLD_INGOT, Items.EMERALD, Items.COAL,
                Items.COPPER_INGOT, Items.REDSTONE, Items.LAPIS_LAZULI, Items.WHEAT, Items.OAK_LOG)) {
            ItemID id = fixture.market(item);
            long price = onServerSync(() -> market(item).getCurrentMarketPrice());
            await(backend().MARKET_PRICE_HISTORY_MANAGER.removeHistory(Optional.empty(),
                    Optional.of(new EqualityFilter(id.getShort()))), 60_000);
            await(backend().MARKET_PRICE_HISTORY_MANAGER.save(history(id, price, seed++)), 60_000);
        }
        var client = StockMarketModBackend.getClientInstances();
        Gui.onClient(() -> {
            ClientCompat.setScreen(null);
            ((Map<?, ?>) field(client.MARKET_MANAGER, "clientMarkets")).clear(); // drops the cached candles
        });
        await(Gui.onClient(() -> client.MARKET_MANAGER.requestMarkets()), 60_000);
        Gui.waitTicks(20);
    }

    /** The candle walk of {@link DocsScreenshotSuite} (private there). */
    @SuppressWarnings("unchecked")
    private static List<MarketPriceStruct> history(ItemID id, long endPrice, long seed) {
        try {
            Method m = DocsScreenshotSuite.class.getDeclaredMethod("history", ItemID.class, long.class, long.class);
            m.setAccessible(true);
            return (List<MarketPriceStruct>) m.invoke(null, id, endPrice, seed);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Server thread: stop loss and take profit of the iron position, a take profit on each index position. */
    private @Nullable String attachOrders(long scale) {
        int account = fixture.account();
        ServerMarket iron = market(Items.IRON_INGOT);
        long price = iron.getCurrentMarketPrice();
        Result r = manager().setStopLoss(account, iron.getItemID(), Math.round(price * 0.97));
        if (r != Result.SUCCESS) return "stop loss refused: " + r;
        r = manager().placeTakeProfit(account, iron.getItemID(), size(Items.IRON_INGOT), Math.round(price * 1.04), null);
        if (r != Result.SUCCESS) return "take profit refused: " + r;
        for (int i = 0; i < 2; i++) {
            IndexDefinition d = manager().indices().get(indices.get(i));
            long units = manager().getAccount(account).indices.get(d.id).units;
            long limit = Math.round(manager().indices().price(d) * (units > 0 ? 1.15 : 0.85));
            r = manager().indices().placeTakeProfit(account, d.id, Math.abs(units), limit);
            if (r != Result.SUCCESS) return "take profit on " + d.name + " refused: " + r;
        }
        return null;
    }

    /** Server thread: five days of open interest, net flow and bank result of the iron and diamond markets. */
    private Void writeMarketSeries() {
        var series = manager().series();
        long period = manager().seriesPeriodMs(), now = System.currentTimeMillis();
        long scale = backend().BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        Random random = new Random(5);
        for (Item item : List.of(Items.IRON_INGOT, Items.DIAMOND)) {
            ItemID id = fixture.market(item);
            long[] oi = manager().getOpenInterest(id);
            series.remove(id);
            double lng = 0.4, sht = 0.3, flow = 0, result = 0;
            for (int h = 120; h > 0; h -= 2) {
                lng = Math.max(0.1, lng + random.nextGaussian() * 0.08 + 0.01);
                sht = Math.max(0.1, sht + random.nextGaussian() * 0.07 + 0.005);
                flow += random.nextGaussian() * 6;
                result += random.nextGaussian() * 25 + 2;
                long t = now - h * HOUR_MS;
                long base = Math.max(oi[0] + oi[1], 40 * scale);
                series.record(InvestmentManager.SERIES_OI_LONG, id, Math.round(base * lng), t, period);
                series.record(InvestmentManager.SERIES_OI_SHORT, id, Math.round(base * sht), t, period);
                series.record(InvestmentManager.SERIES_NET_FLOW, id, Math.round(flow) * scale, t, period);
                series.record(InvestmentManager.SERIES_BANK_RESULT, id, Math.round(result) * scale, t, period);
            }
        }
        series.flush();
        return null;
    }

    private boolean waitServer(Supplier<Boolean> condition) {
        for (int i = 0; i < 200; i++) {
            if (onServerSync(condition)) return true;
            Gui.waitTicks(2);
        }
        return false;
    }

    private TestResult test_cleanup() {
        if (fixture == null || leveragesBefore == null) return skip("nothing to clean up");
        onServerSync(() -> {
            manager().closeAccount(fixture.account(), "docs shots cleanup");
            manager().test_removeAccount(fixture.account());
            for (int id : indices) manager().indices().retire(id, "docs shots cleanup");
            for (Item item : List.of(Items.DIAMOND, Items.WHEAT))
                manager().setMarketSettings(fixture.market(item), null, null, -1);
            for (Item item : List.of(Items.IRON_INGOT, Items.DIAMOND))
                manager().series().remove(fixture.market(item));
            manager().series().flush();
            var settings = backend().SERVER_SETTINGS.INVESTMENT;
            settings.ENABLED.set(enabledBefore);
            settings.LEVERAGE_LIST.set(leveragesBefore);
            settings.MAX_OPEN_INTEREST_FACTOR.set(oiFactorBefore);
            return null;
        });
        indices.clear();
        ready = false;
        return pass("account closed, indices retired, settings restored");
    }

    // ---------------------------------------------------------------- shots: indices

    /** The management screen, returned as the parent of the dialogs. */
    private StockMarketGuiScreen managementScreen() {
        management();
        return Gui.onClient(() -> (StockMarketGuiScreen) Minecraft.getInstance().screen);
    }

    private void setScreen(Supplier<net.minecraft.client.gui.screens.Screen> screen) {
        Gui.onClient(() -> ClientCompat.setScreen(screen.get()));
        Gui.waitTicks(DATA_TICKS);
    }

    /** Create Index tab, Metals template, plus nether quartz (no market), copper short. */
    private @Nullable String createIndexEditor() {
        openMetalsTemplate();
        openPicker("nether quartz");
        Gui.click(itemView(Items.QUARTZ));
        Gui.waitTicks(DATA_TICKS);
        List<GuiNode> minus = Gui.findAll(n -> n.visible() && n.handle() instanceof Button b && "-".equals(b.getText()));
        if (minus.size() < 4) return "expected 4 leg rows, found " + minus.size();
        Gui.click(minus.get(2)); // copper: 1 -> -1
        Gui.waitTicks(30);
        return null;
    }

    private void openMetalsTemplate() {
        management();
        Gui.click("Create Index");
        Gui.waitTicks(DATA_TICKS);
        Gui.click("Metals");
        Gui.waitTicks(DATA_TICKS);
    }

    private void openPicker(String search) {
        Gui.click(IndexClient.tr("create.add_item"));
        Gui.waitTicks(20);
        Gui.click(Gui.find(n -> n.visible() && n.handle() instanceof TextBox, "item search field"));
        Gui.type(search);
        Gui.waitTicks(10);
    }

    private @Nullable String addItem() {
        openMetalsTemplate();
        openPicker("ingot");
        return null;
    }

    private @Nullable String manualMarket() {
        StockMarketGuiScreen parent = managementScreen();
        setScreen(() -> new ManualMarketDialog(parent, "minecraft:netherite_ingot", ok -> {}));
        Object dialog = Gui.onClient(() -> Minecraft.getInstance().screen);
        Gui.onClient(() -> {
            ((TextBox) field(dialog, "price")).setText("650");
            ((TextBox) field(dialog, "abundance")).setText("2");
            ((TextBox) field(dialog, "maxOrder")).setText("64");
        });
        Gui.waitTicks(5);
        return null;
    }

    private @Nullable String iconEditor() {
        StockMarketGuiScreen parent = managementScreen();
        Gui.onClient(() -> IndexIconEditor.open(parent, LAYERED_ICON, text -> {}));
        Gui.waitTicks(DATA_TICKS);
        GuiNode editor = Gui.find(n -> n.handle() instanceof LayeredLookEditor, "layered look editor");
        // select the second layer (the small one), so "Small" shows ticked
        GuiElement row = (GuiElement) ((List<?>) field(editor.handle(), "rows")).get(1);
        Gui.click(Gui.find(n -> n.handle() == row, "second layer row"));
        Gui.waitTicks(10);
        return null;
    }

    private @Nullable String indexSettings() {
        StockMarketGuiScreen parent = managementScreen();
        setScreen(() -> new IndexSettingsScreen(parent, indices.get(0)));
        Gui.waitTicks(DATA_TICKS);
        return null;
    }

    private IndexTrading.Info info(int i) {
        return onServerSync(() -> manager().indices().info(manager().indices().get(indices.get(i))));
    }

    private @Nullable String retireIndex() {
        StockMarketGuiScreen parent = managementScreen();
        IndexTrading.Info info = info(0);
        setScreen(() -> new IndexDeleteDialog(parent, info, () -> {}));
        return null;
    }

    private @Nullable String marketDeleteWarning() {
        StockMarketGuiScreen parent = managementScreen();
        List<IndexTrading.Info> contained = List.of(info(0), info(2));
        setScreen(() -> new MarketDeleteWarningDialog(parent, fixture.market(Items.IRON_INGOT), contained, () -> {}));
        return null;
    }

    // ---------------------------------------------------------------- shots: investments

    /** Trade screen, Investments tab of the fixture account. */
    private InvestmentTab investmentsTab() {
        Gui.onClient(() -> TradeScreen.openScreen(fixture.market(Items.IRON_INGOT)));
        TradeScreen trade = Gui.waitForScreen(TradeScreen.class, 100);
        if (!Gui.waitUntil(trade::isInvestmentsTabShown, 200)) throw new IllegalStateException("no Investments tab");
        Gui.onClient(trade::selectInvestmentsTab);
        InvestmentTab tab = trade.getInvestmentTab();
        if (!Gui.waitUntil(tab::isActive, 100)) throw new IllegalStateException("Investments tab not active");
        Gui.onClient(() -> tab.showPortfolio(false));
        if (!Gui.waitUntil(() -> tab.getView().getSnapshot() != null, 100)) throw new IllegalStateException("no account snapshot");
        if (tab.getView().getAccountNr() != fixture.account()) Gui.onClient(() -> tab.getView().setAccount(fixture.account()));
        Gui.waitTicks(DATA_TICKS);
        return tab;
    }

    private @Nullable String tradeIndex() {
        InvestmentTab tab = investmentsTab();
        String indicesButton = Gui.onClient(() -> Component.translatable("gui.stockmarket.investment.index.switch_indices").getString());
        Gui.click(indicesButton);
        Gui.onClient(() -> tab.getView().showIndex(indices.get(0)));
        ItemID key = IndexTrading.key(indices.get(0));
        if (!Gui.waitUntil(() -> key.equals(tab.getView().getShownMarket()), 200)) return "the index is not shown";
        Gui.waitTicks(DATA_TICKS * 2);
        return null;
    }

    private @Nullable String investmentTrade() {
        InvestmentTab tab = investmentsTab();
        Gui.onClient(() -> tab.getView().showMarket(fixture.market(Items.IRON_INGOT)));
        Gui.waitTicks(DATA_TICKS * 2);
        return null;
    }

    /** The portfolio with the given list tab (0 open positions, 2 history). */
    private @Nullable String portfolio(int listTab) {
        InvestmentTab tab = investmentsTab();
        Gui.onClient(() -> tab.showPortfolio(true));
        if (!Gui.waitUntil(() -> tab.getPortfolio().getStatistics() != null, 200)) return "no statistics";
        Gui.onClient(() -> tab.getPortfolio().getTabs().selectTab(listTab));
        Gui.waitTicks(DATA_TICKS);
        return null;
    }

    private @Nullable String cascadeSettings() {
        String problem = pluginEntry("orderbook");
        if (problem != null) return problem;
        Gui.waitTicks(DATA_TICKS); // open interest arrives with the plugin's data stream
        GuiNode cascade = Gui.find(n -> n.handle() instanceof CheckBox c && c.getText().toLowerCase().contains("cascade"),
                "cascade depth check box");
        scrollToElement((GuiElement) cascade.handle(), 10);
        return null;
    }

    private @Nullable String modSettingsInvestment() {
        ModSettingsScreen screen = modSettingsScreen();
        Gui.onClient(() -> screen.getInvestmentSection().setExpanded(true));
        Gui.waitTicks(10);
        scrollToElement(screen.getInvestmentSection(), 0);
        return null;
    }

    private ModSettingsScreen modSettingsScreen() {
        Gui.onClient(() -> ModSettingsScreen.open(null));
        ModSettingsScreen screen = Gui.waitForScreen(ModSettingsScreen.class, 40);
        if (!Gui.waitUntil(screen::isLoaded, 100)) throw new IllegalStateException("mod settings never loaded");
        Gui.waitTicks(10);
        return screen;
    }

    private @Nullable String investmentSettings() {
        onServerSync(() -> {
            manager().setMarketSettings(fixture.market(Items.DIAMOND), null, new int[]{1, 2, 3}, -1);
            manager().setMarketSettings(fixture.market(Items.WHEAT), false, null, -1);
            return null;
        });
        setScreen(() -> new InvestmentSettingsScreen(null));
        InvestmentSettingsScreen screen = Gui.waitForScreen(InvestmentSettingsScreen.class, 100);
        if (!Gui.waitUntil(screen::isLoaded, 100)) return "investment settings never loaded: " + screen.getStatusText();
        Gui.onClient(() -> screen.select(fixture.market(Items.DIAMOND)));
        Gui.waitTicks(DATA_TICKS);
        return null;
    }

    /** Only opens the warning; nothing is confirmed, the feature stays on. */
    private @Nullable String switchOff() {
        ModSettingsScreen screen = modSettingsScreen();
        Gui.onClient(() -> screen.getInvestmentSection().setFeatureEnabled(false));
        Gui.click(Gui.find(n -> n.handle() == screen.getApplyButton(), "Apply button"));
        Gui.waitForScreen(InvestmentSwitchOffDialog.class, 100);
        Gui.waitTicks(DATA_TICKS);
        return null;
    }

    /** The admin screen with three queued (unsaved) changes. */
    private @Nullable String investmentAdmin() {
        StockMarketGuiScreen parent = managementScreen();
        setScreen(() -> new InvestmentAdminScreen(fixture.account(), parent));
        Object screen = Gui.onClient(() -> Minecraft.getInstance().screen);
        if (!Gui.waitUntil(() -> field(screen, "data") != null, 100)) return "the account never loaded";
        Gui.onClient(() -> {
            queue(screen, InvestmentAdminAction.Kind.CLOSE_POSITION, Items.EMERALD, false);
            queue(screen, InvestmentAdminAction.Kind.LOCK_ITEM, Items.GOLD_INGOT, true);
        });
        Gui.waitTicks(DATA_TICKS);
        return null;
    }

    private static void queue(Object screen, InvestmentAdminAction.Kind kind, Item item, boolean flag) {
        try {
            Method m = InvestmentAdminScreen.class.getDeclaredMethod("queue", InvestmentAdminAction.class);
            m.setAccessible(true);
            m.invoke(screen, InvestmentAdminAction.of(kind, fixture.market(item), 0, 0, flag));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private @Nullable String marketStatistics() {
        Gui.onClient(() -> {
            InvestmentMarketStatsScreen.setLastSelected(fixture.market(Items.IRON_INGOT));
            InvestmentMarketStatsScreen.open(null);
        });
        InvestmentMarketStatsScreen screen = Gui.waitForScreen(InvestmentMarketStatsScreen.class, 100);
        if (!Gui.waitUntil(() -> screen.getSelected() != null, 100)) return "no market selected";
        Gui.waitTicks(DATA_TICKS * 2);
        return null;
    }

    private @Nullable String displayFullscreen() {
        setScreen(() -> new DisplayChartScreen(BlockPos.ZERO, fixture.market(Items.DIAMOND), null, BlockPos.ZERO.asLong(), null));
        Gui.waitTicks(DATA_TICKS);
        Gui.key(org.lwjgl.glfw.GLFW.GLFW_KEY_SPACE); // fit the visible candles
        Gui.waitTicks(5);
        return null;
    }

    // ---------------------------------------------------------------- helpers

    private static Object field(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Scrolls the list view that holds {@code element} (at any depth) so the element is {@code margin} below its top. */
    private static void scrollToElement(GuiElement element, int margin) {
        Gui.onClient(() -> {
            GuiElement row = element;
            GuiElement parent = row.getParent();
            int y = row.getTop();
            while (parent != null && !(parent instanceof ListView)) {
                if (!(parent.getParent() instanceof ListView)) y += parent.getTop(); // stop below the list's scroll container
                parent = parent.getParent();
            }
            // y is the position in the list's content (independent of the current offset); setScrollOffset clamps
            if (parent instanceof ListView list) list.setScrollOffset(y - margin);
        });
        Gui.waitTicks(5);
    }
}
