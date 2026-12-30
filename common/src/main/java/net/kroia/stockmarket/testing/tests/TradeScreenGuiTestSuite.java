package net.kroia.stockmarket.testing.tests;

import java.util.Locale;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.stockmarket.screen.uiElements.Numbers;
import net.kroia.stockmarket.screen.uiElements.PendingOrdersPanel;
import net.kroia.stockmarket.screen.uiElements.TransactionHistoryPanel;
import net.kroia.stockmarket.networking.request.CreateOrderRequest;
import net.kroia.modutilities.NbtCompat;
import net.kroia.banksystem.banking.bankmanager.BankManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.geometry.Rectangle;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IPriceDataProvider;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.data.table.record.MarketPriceStruct;
import net.kroia.stockmarket.api.marketmanager.IAsyncMarketManager;
import net.kroia.stockmarket.minecraft.block.StockMarketBlocks;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.stockmarket.screen.ManagementScreen;
import net.kroia.stockmarket.screen.TradeScreen;
import net.kroia.stockmarket.screen.custom.DisplayChartScreen;
import net.kroia.stockmarket.screen.custom.DisplayConfigScreen;
import net.kroia.stockmarket.screen.uiElements.MarketItemButton;
import net.kroia.stockmarket.screen.uiElements.trading_panel.InterMarketTradingPanel;
import net.kroia.stockmarket.screen.uiElements.trading_panel.TradingPanel;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.screen.widgets.DisplayCandlestickChart;
import net.kroia.stockmarket.stockmarket.market.AsyncMarket;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.stockmarket.marketmanager.AsyncMarketManager;
import net.kroia.stockmarket.stockmarket.marketmanager.PlayerPreferences;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.PriceHistoryData;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.autotest.AutoTest;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.kroia.testkit.gui.Layout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * TK-3: drives the real trade screen (and, SM-362, the management screen's market grid) on the game client with
 * TestKit's {@link Gui} (a
 * {@link net.kroia.testkit.TestSuite.Side#CLIENT} suite: runs on the client's test thread after it joined, before
 * the server suites). Registered on the client only (DevBootstrap), so a dedicated server never loads it.
 * <p>
 * The trade screen is built from ModUtilities GuiElements, which TestKit sees only through ModUtilities'
 * {@link net.kroia.testkit.gui.GuiLocator}. Without it the screen shows no elements to the driver and every test
 * skips with "needs the ModUtilities GuiLocator".
 */
public class TradeScreenGuiTestSuite extends TestSuite {

    /** Client ticks to wait for the screen to open and for its market data to arrive. */
    private static final int OPEN_TICKS = 200, DATA_TICKS = 200; // upper limits: the server can stall for 5 s
    /** Fixed wait before looking at the screen, and the first try before the market list is requested again. */
    private static final int SETTLE_TICKS = 20;
    /** Wait for one server round trip (admin flag, ItemID, market create/delete). */
    private static final long WAIT_MS = 10_000;
    /** Item of the temporary market the +10 and management tests use (also used by CrossServerTradeScenarioSuite, never at the same time). */
    private static ItemStack item() { return new ItemStack(Items.DEAD_BUSH); }
    /** Second temporary market, the "want" side of the pair-mode test. */
    private static ItemStack pairItem() { return new ItemStack(Items.FERN); }
    /** SM-386: a market no other test creates, so it has no stored prices when its chart opens. */
    private static ItemStack noHistoryItem() { return new ItemStack(Items.LARGE_FERN); }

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
        addTest("layout_full_hd_scale_2_and_3", this::test_layout);
        addTest("german_button_texts_fit", this::test_germanButtonTexts); // SM-550
        addTest("german_order_row_columns_do_not_touch", this::test_germanOrderRow); // SM-550
        addTest("removed_market_answers_maintenance", this::test_removedMarketAnswersMaintenance); // SM-533
        addTest("layout_market_closed", this::test_layoutMarketClosed); // SM-367
        addTest("chart_texts_do_not_overlap", this::test_chartTexts); // SM-367
        addTest("chart_widens_to_new_price", this::test_chartWidensToNewPrice); // SM-368
        addTest("chart_ignores_undrawable_view", this::test_chartIgnoresUndrawableView); // SM-539
        addTest("chart_zoom_and_centre_tiny_rates", this::test_chartTinyRates); // SM-544
        addTest("new_market_chart_has_no_zero_candle", this::test_newMarketChartHasNoZeroCandle); // SM-386
        addTest("pair_rate_shows_item_names", this::test_pairRateNames); // SM-368
        addTest("plus10_button_raises_quantity", this::test_plus10);
        addTest("chart_key_hint_only_on_operated_charts", this::test_chartKeyHint); // SM-550
        addTest("order_boxes_read_back_with_german_locale", this::test_orderBoxNumbers); // SM-552
        addTest("order_buttons_grey_out_with_reason", this::test_orderButtonReasons); // SM-551
        addTest("lists_show_loading_then_empty_line", this::test_emptyListLines); // SM-551
        addTest("every_order_refusal_has_a_text", this::test_refusalTexts); // SM-550
        addTest("management_no_duplicate_markets", this::test_management_no_duplicate_markets);
        addTest("management_create_from_presets", this::test_management_create_from_presets); // SM-362
        addTest("display_chart_configure_button", this::test_display_chart_configure_button); // SM-360
        addTest("display_sneak_use_opens_setup", this::test_display_sneak_use_opens_setup); // SM-360
        addTest("display_config_from_far_corner", this::test_display_config_from_far_corner); // SM-376
        addTest("display_reconfigure_through_ui", this::test_display_reconfigure_through_ui); // SM-360, SM-364
    }

    /** SM-550 (R11): a chart names its controls; a wall display's chart does not. */
    private TestResult test_chartKeyHint() {
        boolean chart = Gui.onClient(() -> new CandlestickChart().isKeyHintVisible());
        boolean display = Gui.onClient(() -> new DisplayCandlestickChart().isKeyHintVisible());
        return assertTrue("key hint on the trade chart (" + chart + ") and not on a display (" + display + ")", chart && !display);
    }

    /**
     * SM-533: the trade screen asks a market without live data whether it is under maintenance. For a market the
     * server no longer has, the real answer over the network must be "yes", not empty (that crashed the client).
     */
    private TestResult test_removedMarketAnswersMaintenance() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        ItemID gone = new ItemID(Short.MAX_VALUE); // no market uses it
        if (client.MARKET_MANAGER.getMarket(gone) != null) return skip("the test id is in use");
        return assertEquals("maintenance answer for a market that does not exist", Boolean.TRUE,
                await(AsyncMarket.createClientMarket(gone).isUnderMaintenanceAsync(), WAIT_MS));
    }

    /**
     * SM-376: a player next to the far end of a long screen, more than 8 blocks from its top-left (controller)
     * block, can still set it up. Done the way a player does it: right-click the west end of an unconfigured 11x1
     * screen, pick a temporary market ({@link #withTemporaryMarket}) in the setup screen and click Apply; the screen
     * then shows that market. The server used to measure the distance to the controller only and drop the setup
     * silently. Also checks that a spot 9 blocks beyond the screen stays out of reach. Needs the integrated server
     * (sp) to build the screen next to the player.
     */
    private TestResult test_display_config_from_far_corner() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to place a display");
        return withTemporaryMarket(client, id -> {
            // 11x1 above the player, facing NORTH (its right is WEST): the controller is the east end, 10 blocks away
            BlockPos westEnd = Gui.onClient(() -> Minecraft.getInstance().player.blockPosition().above(3));
            BlockPos[] row = new BlockPos[11];
            for (int i = 0; i < row.length; i++) row[i] = westEnd.east(i);
            BlockPos controller = row[row.length - 1];
            BlockState[] before = await(server.submit(() -> {
                BlockState[] states = new BlockState[row.length];
                for (int i = 0; i < row.length; i++) states[i] = server.overworld().getBlockState(row[i]);
                return states;
            }), WAIT_MS);
            try {
                String problem = await(server.submit(() -> {
                    for (BlockPos p : row) server.overworld().setBlock(p, displayFacingNorth(), Block.UPDATE_ALL);
                    if (!(server.overworld().getBlockEntity(controller) instanceof StockMarketDisplayBlockEntity c)
                            || !c.isController() || c.getGroupWidth() != row.length)
                        return "no 11x1 screen with its controller at " + controller;
                    if (c.isWithinReach(Vec3.atCenterOf(westEnd.west(9))))
                        return "a spot 9 blocks beyond the screen counts as in reach";
                    return null;
                }), WAIT_MS);
                if (problem != null) return fail(problem);
                if (!Gui.waitUntil(() -> Minecraft.getInstance().level.getBlockEntity(westEnd) instanceof StockMarketDisplayBlockEntity d
                        && d.isActive() && d.getControllerEntity() != null, OPEN_TICKS))
                    return fail("the 11x1 screen did not reach the client");

                problem = rightClickDisplay(westEnd, DisplayConfigScreen.class);
                if (problem == null) problem = chooseMarketInSetup(id);
                if (problem != null) return fail(problem);
                boolean applied = Gui.waitUntil(() -> Minecraft.getInstance().level.getBlockEntity(controller) instanceof StockMarketDisplayBlockEntity d
                        && id.equals(d.getSelectedItemID()), OPEN_TICKS);
                return assertTrue("market chosen below the west end " + westEnd + " shown by the screen (controller "
                        + controller + ")", applied);
            } finally {
                Gui.onClient(() -> ClientCompat.setScreen(null)); // SM-550: a changed screen would ask
                await(server.submit(() -> {
                    for (int i = 0; i < row.length; i++) server.overworld().setBlock(row[i], before[i], Block.UPDATE_ALL);
                }), WAIT_MS);
            }
        });
    }

    /** Raw price of the market a display shows first in {@link #test_display_reconfigure_through_ui}; the second gets 1/100 of it. */
    private static final long DISPLAY_PRICE_HIGH = 500_000;

    /**
     * SM-419: moves a temporary market to {@code raw} and keeps it there. Server thread only.
     * <p>
     * The price plugins aim at the default price (the creation price) and the TargetPriceBot trades the price back to
     * it; its own rate-limited target starts at the creation price and moves only 0.5%/s, so a new default price alone
     * would not stop it. So the default price follows the set price and the virtual order book is switched off: the
     * bot, NetFlowPlugin and VolatilityPlugin skip markets without one. Set directly, not through setSettings: that
     * gets the settings by reference and would miss the enabled-to-disabled transition. The market is deleted after
     * the test.
     */
    private static void setTestPrice(IServerMarket market, long raw) {
        market.getSettings().defaultPrice = raw;
        market.getSettings().virtualOrderbookEnabled = false;
        market.getOrderbook().setVirtualDisabled(true);
        market.test_setCurrentMarketPrice(raw);
    }

    /**
     * SM-360 + SM-364 the way a player does it. A display shows market A (high price). The player right-clicks it
     * (chart screen), clicks "Configure Display", picks market B (1/100 of A's price) with the setup's search box
     * and list, and clicks Apply. The display then shows B, and its chart in the world has B's price in view and
     * no longer A's (SM-364: it used to keep A's price range, so the new market's candles were off the chart).
     * <p>
     * SM-387: before the display is placed, the player zooms into A's trade screen chart, so its saved view no
     * longer reaches A's later price. A new display chart used to start from that view, which never widens to new
     * prices; now it fits itself and has A's later price in view. Two temporary markets
     * ({@link #withTemporaryMarket}); needs the integrated server (sp) to place the display in front of the player at
     * eye level, where its chart is drawn.
     */
    private TestResult test_display_reconfigure_through_ui() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to place a display");
        return withTemporaryMarket(client, a -> withTemporaryMarket(client, pairItem(), b -> {
            // Two blocks in front of the player at eye level, the screen facing the player (displayFacingNorth): the
            // in-world chart is drawn every frame, as for a player looking at it. The block in between is cleared.
            BlockPos feet = Gui.onClient(() -> Minecraft.getInstance().player.blockPosition());
            BlockPos pos = feet.south(2).above(), between = feet.south().above();
            BlockState[] before = await(server.submit(() -> new BlockState[]{
                    server.overworld().getBlockState(pos), server.overworld().getBlockState(between)}), WAIT_MS);
            try {
                String problem = await(server.submit(() -> {
                    StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
                    IServerMarket high = backend == null ? null : backend.MARKET_MANAGER.getServerMarketManager().getMarket(a);
                    IServerMarket low = backend == null ? null : backend.MARKET_MANAGER.getServerMarketManager().getMarket(b);
                    if (high == null || low == null) return "the temporary markets are not on the server";
                    setTestPrice(high, DISPLAY_PRICE_HIGH);
                    high.getCurrentMarketPriceStructAndReset(); // the live candle forgets the creation price
                    setTestPrice(low, DISPLAY_PRICE_HIGH / 100);
                    low.getCurrentMarketPriceStructAndReset();
                    return null;
                }), WAIT_MS);
                if (problem != null) return fail(problem);

                // SM-387: zoom into A's trade screen chart (5 wheel steps up around its middle); closing the screen
                // saves that view, which no longer reaches A's later price (+10%)
                GuiNode tradeNode = openTradeChart(a);
                if (tradeNode == null) return skip("needs the ModUtilities GuiLocator (no chart node on the trade screen)");
                CandlestickChart tradeChart = (CandlestickChart) tradeNode.handle();
                // 90%: the temporary market's own trading moves the set price a little right away; this only tells
                // the set price from the market's creation price
                if (!waitForPriceInView(client, a, tradeChart, DISPLAY_PRICE_HIGH * 9 / 10))
                    return fail("market A's trade screen chart never had its price in view: " + tradeChartState(client, a, tradeChart));
                for (int i = 0; i < 5; i++)
                    Gui.scroll(tradeNode, 1);
                double laterPrice = Gui.onClient(() -> client.MARKET_MANAGER.getMarket(a).getCurrentMarketRealPrice()) * 11 / 10;
                if (Gui.onClient(tradeChart::getMaxVisiblePrice) >= laterPrice)
                    return fail("zooming did not narrow market A's trade screen chart below " + laterPrice + ": "
                            + tradeChartState(client, a, tradeChart));
                Gui.close();

                problem = await(server.submit(() -> {
                    ServerLevel level = server.overworld();
                    level.removeBlock(between, false);
                    level.setBlock(pos, displayFacingNorth(), Block.UPDATE_ALL);
                    if (!(level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d)) return "no display at " + pos;
                    d.setConfig(StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART, a);
                    return null;
                }), WAIT_MS);
                if (problem != null) return fail(problem);
                if (!Gui.waitUntil(() -> Minecraft.getInstance().level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d
                        && d.isActive() && a.equals(d.getSelectedItemID()), OPEN_TICKS))
                    return fail("the display configured for " + a + " did not reach the client");
                Gui.close();
                if (!aimAt(pos)) return fail("the crosshair does not reach the display at " + pos);
                if (!Gui.waitUntil(() -> chartRange(pos, a) != null, OPEN_TICKS))
                    return fail("the display's chart did not connect to market A: " + chartState(client, pos, a));
                // A second, different price once the chart is connected: the chart follows a price that moved after
                // it fitted its range.
                await(server.submit(() -> {
                    IServerMarket high = StockMarketModBackend.getServerInstances().MARKET_MANAGER.getServerMarketManager().getMarket(a);
                    if (high != null) setTestPrice(high, DISPLAY_PRICE_HIGH * 11 / 10);
                }), WAIT_MS);

                // A in the world: its second price arrived and is on the chart (SM-387: not the trade screen's view)
                boolean showsA = Gui.waitUntil(() -> {
                    ClientMarket m = client.MARKET_MANAGER.getMarket(a);
                    return m != null && m.getCurrentMarketPrice() > DISPLAY_PRICE_HIGH
                            && inView(chartRange(pos, a), m.getCurrentMarketRealPrice());
                }, OPEN_TICKS * 2);
                if (!showsA) return fail("the display's chart does not show market A's price: " + chartState(client, pos, a));
                double priceA = Gui.onClient(() -> client.MARKET_MANAGER.getMarket(a).getCurrentMarketRealPrice());

                problem = rightClickDisplay(pos, DisplayChartScreen.class);
                if (problem == null)
                    problem = clickShown(Button.class, Gui.onClient(() -> Component.translatable("gui.stockmarket.display_config_screen.title").getString()));
                if (problem != null) return fail(problem);
                Gui.waitForScreen(DisplayConfigScreen.class, OPEN_TICKS);
                TestResult r = assertSetupPreselects(a);
                if (!r.passed()) return r;
                problem = chooseMarketInSetup(b);
                if (problem != null) return fail(problem);

                if (!Gui.waitUntil(() -> Minecraft.getInstance().level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d
                        && b.equals(d.getSelectedItemID()), OPEN_TICKS))
                    return fail("the display did not switch to market B " + b + " after Apply");
                boolean showsB = Gui.waitUntil(() -> {
                    ClientMarket m = client.MARKET_MANAGER.getMarket(b);
                    double[] range = chartRange(pos, b);
                    return m != null && inView(range, m.getCurrentMarketRealPrice()) && !inView(range, priceA);
                }, OPEN_TICKS * 2);
                return assertTrue("after the switch the display's chart shows market B's price and not A's (" + priceA
                        + "): " + chartState(client, pos, b), showsB);
            } finally {
                Gui.onClient(() -> ClientCompat.setScreen(null)); // SM-550: a changed screen would ask
                await(server.submit(() -> {
                    server.overworld().setBlock(pos, before[0], Block.UPDATE_ALL);
                    server.overworld().setBlock(between, before[1], Block.UPDATE_ALL);
                }), WAIT_MS);
            }
        }));
    }

    /** A Stock Market Display block whose screen faces north, i.e. towards a player standing north of it. */
    private static BlockState displayFacingNorth() {
        return StockMarketBlocks.STOCKMARKET_DISPLAY_BLOCK.get().defaultBlockState()
                .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH);
    }

    /**
     * Turns the player towards the north-facing display block at {@code pos} ({@link #displayFacingNorth}; the player
     * stands below or north of it) and waits until the crosshair is on it. Aims into the thin panel through its
     * screen side. Only the client's view turns, like moving the mouse.
     *
     * @return true once the crosshair is on {@code pos}
     */
    private static boolean aimAt(BlockPos pos) {
        Vec3 target = new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.94); // inside the thin panel (z 14..16 of 16)
        Gui.onClient(() -> {
            var player = Minecraft.getInstance().player;
            Vec3 d = target.subtract(player.getEyePosition());
            player.setYRot((float) Math.toDegrees(Math.atan2(-d.x, d.z)));
            player.setXRot((float) -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z))));
        });
        return Gui.waitUntil(() -> Minecraft.getInstance().hitResult instanceof BlockHitResult hit
                && hit.getType() == HitResult.Type.BLOCK && pos.equals(hit.getBlockPos()), DATA_TICKS);
    }

    /**
     * A real right-click (use key) on the display block at {@code pos}: closes any screen, aims, uses, and waits
     * for {@code screen} to open.
     *
     * @return null, or what went wrong
     */
    private static @Nullable String rightClickDisplay(BlockPos pos, Class<? extends net.minecraft.client.gui.screens.Screen> screen) {
        Gui.close();
        if (!aimAt(pos)) return "the crosshair does not reach the display at " + pos;
        if (!Gui.useItem()) return "right-clicking the display at " + pos + " did nothing";
        Gui.waitForScreen(screen, OPEN_TICKS);
        Gui.waitTicks(1); // first layout
        return null;
    }

    /**
     * In the open display setup screen: clicks the market search box, types the market's name, clicks its icon in
     * the market grid (SM-413: icons only, no name rows), then Apply, like a player choosing a market.
     *
     * @return null, or what was missing
     */
    private static @Nullable String chooseMarketInSetup(ItemID market) {
        Gui.waitTicks(1); // first layout
        String name = Gui.onClient(() -> market.getStack().getHoverName().getString());
        List<GuiNode> boxes = shownTopFirst(TextBox.class, null);
        if (boxes.isEmpty()) return "no search box on the display setup screen";
        Gui.click(boxes.get(0)); // the market search; the pair search is further down
        Gui.type(name);
        List<GuiNode> icons = shownTopFirst(MarketItemButton.class, null);
        icons.removeIf(n -> !market.equals(((MarketItemButton) n.handle()).getMarketID()));
        if (icons.isEmpty()) return "no '" + name + "' icon in the setup screen's market grid after searching for it";
        MarketItemButton icon = (MarketItemButton) icons.get(0).handle();
        // SM-413: the icon shows the full vanilla item tooltip of the market's exact stack (enchantments etc.)
        if (Gui.onClient(() -> !icon.isShowTooltip() || icon.getHoverTooltipSupplier() != null
                || !ItemStack.isSameItemSameComponents(icon.getItemStack(), market.getStack())))
            return "the '" + name + "' icon does not show the market item's full vanilla tooltip";
        Gui.click(icons.get(0)); // the market grid; the pair grid is further down
        return clickShown(Button.class, Gui.onClient(() -> Component.translatable("gui.stockmarket.display_config_screen.apply").getString()));
    }

    /** Clicks the topmost shown element of {@code type} that reads {@code text}. @return null, or what was missing */
    private static @Nullable String clickShown(Class<?> type, String text) {
        List<GuiNode> found = shownTopFirst(type, text);
        if (found.isEmpty()) return "no shown " + type.getSimpleName() + " '" + text + "' on " + Gui.onClient(() -> String.valueOf(ClientCompat.screen()));
        Gui.click(found.get(0));
        return null;
    }

    /** @return the shown elements of {@code type} (reading {@code text}, if not null), topmost first */
    private static List<GuiNode> shownTopFirst(Class<?> type, @Nullable String text) {
        List<GuiNode> found = new ArrayList<>(Gui.findAll(n -> n.visible() && type.isInstance(n.handle())
                && (text == null || text.equals(n.text()))));
        found.sort(Comparator.comparingInt(GuiNode::y));
        return found;
    }

    /**
     * @return {lowest, highest} price the in-world chart of the display at {@code pos} has in view, or null while it
     * shows another market or is not connected yet. Client thread.
     */
    private static double @Nullable [] chartRange(BlockPos pos, ItemID market) {
        if (!(Minecraft.getInstance().level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d)
                || !(d.getChart() instanceof DisplayCandlestickChart chart)
                || !chart.isConnected() || !market.equals(chart.getTargetMarketID()))
            return null;
        return new double[]{chart.getMinVisiblePrice(), chart.getMaxVisiblePrice()};
    }

    /** @return true if {@code price} lies in {@code range} ({@link #chartRange}); false for no range or NaN */
    private static boolean inView(double @Nullable [] range, double price) {
        return range != null && price >= range[0] && price <= range[1];
    }

    /**
     * Diagnostic: the display's chart range and the market's client price, plus why the range is what it is:
     * canvas height 0 means the chart was never drawn with candles (the canvas is sized only while drawing); view
     * is the price window (chartviewRect y/height as viewY/viewH); autoWiden false means a copied view that never
     * widens to new prices (e.g. taken from the trade screen); candles shows the count and the newest one's range.
     */
    private static String chartState(StockMarketModBackend.ClientInstances client, BlockPos pos, ItemID market) {
        return Gui.onClient(() -> {
            double[] range = chartRange(pos, market);
            ClientMarket m = client.MARKET_MANAGER.getMarket(market);
            String state = "chart " + (range == null ? "not connected to " + market : range[0] + ".." + range[1])
                    + ", price " + (m == null ? "unknown" : m.getCurrentMarketRealPrice() + " (raw " + m.getCurrentMarketPrice() + ")");
            if (!(Minecraft.getInstance().level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d)
                    || !(d.getChart() instanceof DisplayCandlestickChart chart))
                return state + ", no display chart at " + pos;
            return state + ", canvas height " + chart.getCanvasBounds().height + ", view " + chart.getViewportState()
                    + ", autoWiden " + chartField(chart, "autoWidenVertical") + ", candles " + candleSummary(chart);
        });
    }

    /** Diagnostic: the chart's candle count, the lowest price of them all and the newest candle's range. Client thread. */
    private static String candleSummary(CandlestickChart chart) {
        if (!(chartField(chart, "data") instanceof PriceHistoryData h)) return "no data";
        if (h.getCandles().isEmpty()) return "0";
        long lowest = h.getCandles().stream().mapToLong(c -> Math.min(c.low, c.open)).min().getAsLong();
        PriceHistoryData.Candle newest = h.getCandles().getLast();
        return h.getCandles().size() + " (lowest " + h.toRealPrice(lowest) + ", newest " + h.toRealPrice(newest.low)
                + ".." + h.toRealPrice(newest.high) + ")";
    }

    /** Diagnostic: a private field of {@link CandlestickChart} (test-only reflection), or "?" if it cannot be read. */
    private static @Nullable Object chartField(CandlestickChart chart, String name) {
        try {
            java.lang.reflect.Field field = CandlestickChart.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(chart);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "?";
        }
    }

    /**
     * SM-360: the full-screen display chart has a "Configure Display" button (top right, layout clean at Full HD
     * @2 and @3) that opens the display setup with the chart's market preselected. The screen is opened at a
     * position far above the player with no display there, so nothing is written back to a display.
     */
    private TestResult test_display_chart_configure_button() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        return withTemporaryMarket(client, id -> {
            BlockPos pos = Gui.onClient(() -> Minecraft.getInstance().player.blockPosition().above(200));
            Gui.onClient(() -> ClientCompat.setScreen(new DisplayChartScreen(pos, id, null, pos.asLong(), null)));
            Gui.waitForScreen(DisplayChartScreen.class, OPEN_TICKS);
            Gui.waitTicks(1); // first layout
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator (no GuiElement nodes on the display chart screen)");
            List<Layout.Problem> scale2 = Gui.layoutProblems(1920, 1080, 2);
            TestResult r = assertTrue("1920x1080 @2: " + scale2, scale2.isEmpty());
            if (!r.passed()) return r;
            List<Layout.Problem> scale3 = Gui.layoutProblems(1920, 1080, 3);
            r = assertTrue("1920x1080 @3: " + scale3, scale3.isEmpty());
            if (!r.passed()) return r;

            String title = Gui.onClient(() -> Component.translatable("gui.stockmarket.display_config_screen.title").getString());
            List<GuiNode> buttons = Gui.findAll(n -> n.visible() && n.handle() instanceof Button && title.equals(n.text()));
            r = assertEquals("visible '" + title + "' buttons on the chart screen", 1, buttons.size());
            if (!r.passed()) return r;
            Gui.click(buttons.get(0));
            Gui.waitForScreen(DisplayConfigScreen.class, OPEN_TICKS);
            Gui.waitTicks(1); // first layout
            // SM-413: the setup screen's two market icon grids fit at Full HD @2 and @3
            List<Layout.Problem> setup2 = Gui.layoutProblems(1920, 1080, 2);
            r = assertTrue("setup screen 1920x1080 @2: " + setup2, setup2.isEmpty());
            if (!r.passed()) return r;
            List<Layout.Problem> setup3 = Gui.layoutProblems(1920, 1080, 3);
            r = assertTrue("setup screen 1920x1080 @3: " + setup3, setup3.isEmpty());
            if (!r.passed()) return r;
            return assertSetupPreselects(id);
        });
    }

    /**
     * SM-360: on a configured display, right-click opens the chart and sneak + right-click (vanilla only lets an
     * empty-handed sneak reach the block) opens the setup with the display's market preselected. Calls the
     * display block's use directly with a stand-in player whose sneak flag is set. Needs the integrated server
     * (sp) to place the display next to the player.
     */
    private TestResult test_display_sneak_use_opens_setup() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to place a display");
        return withTemporaryMarket(client, id -> {
            BlockPos pos = Gui.onClient(() -> Minecraft.getInstance().player.blockPosition().above(3));
            BlockState display = StockMarketBlocks.STOCKMARKET_DISPLAY_BLOCK.get().defaultBlockState()
                    .setValue(HorizontalDirectionalBlock.FACING, Direction.NORTH);
            BlockState before = await(server.submit(() -> server.overworld().getBlockState(pos)), WAIT_MS);
            try {
                await(server.submit(() -> {
                    ServerLevel level = server.overworld();
                    level.setBlock(pos, display, Block.UPDATE_ALL);
                    if (level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d)
                        d.setConfig(StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART, id);
                }), WAIT_MS);
                if (!Gui.waitUntil(() -> Minecraft.getInstance().level != null
                        && Minecraft.getInstance().level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d
                        && d.isActive() && id.equals(d.getSelectedItemID()), OPEN_TICKS))
                    return fail("the configured display at " + pos + " did not reach the client");

                Gui.onClient(() -> useDisplay(pos, true));
                Gui.waitForScreen(DisplayConfigScreen.class, DATA_TICKS);
                TestResult r = assertSetupPreselects(id);
                if (!r.passed()) return r;
                Gui.close();

                Gui.onClient(() -> useDisplay(pos, false));
                Gui.waitForScreen(DisplayChartScreen.class, DATA_TICKS);
                return pass("sneak + right-click opened the setup, right-click the chart");
            } finally {
                Gui.onClient(() -> ClientCompat.setScreen(null)); // SM-550: a changed screen would ask
                await(server.submit(() -> { server.overworld().setBlock(pos, before, Block.UPDATE_ALL); }), WAIT_MS);
            }
        });
    }

    /** Right-clicks the display at {@code pos} with empty hands as a stand-in player; call on the client thread. */
    private static void useDisplay(BlockPos pos, boolean sneaking) {
        Minecraft mc = Minecraft.getInstance();
        RemotePlayer player = new RemotePlayer(mc.level, mc.player.getGameProfile());
        player.setShiftKeyDown(sneaking);
        mc.level.getBlockState(pos).useWithoutItem(mc.level, player,
                new BlockHitResult(Vec3.atCenterOf(pos), Direction.SOUTH, pos, false));
    }

    /** The open display setup screen shows {@code id} as the selected market. */
    private TestResult assertSetupPreselects(ItemID id) {
        String selected = Gui.onClient(() -> Component.translatable("gui.stockmarket.display_config_screen.selected",
                id.getStack().getHoverName().getString()).getString());
        return assertTrue("setup screen shows '" + selected + "'",
                !Gui.findAll(n -> n.visible() && "Label".equals(n.type()) && selected.equals(n.text())).isEmpty());
    }

    /** Opens the trade screen on the client thread (its constructor touches client state) and waits for it. */
    private static @Nullable String open() {
        Gui.onClient(() -> TradeScreen.openScreen());
        Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
        Gui.waitTicks(SETTLE_TICKS);
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
            return "needs the ModUtilities GuiLocator (no GuiElement nodes on the trade screen)";
        return null;
    }

    /**
     * No element outside the screen, no overlapping siblings and no clipped text, at Full HD (1920x1080) with GUI
     * scale 2 and with GUI scale 3. Full HD is the smallest window size the layout is checked at.
     */
    private TestResult test_layout() {
        try {
            String skip = open();
            if (skip != null) return skip(skip);
            List<Layout.Problem> scale2 = Gui.layoutProblems(1920, 1080, 2);
            TestResult r = assertTrue("1920x1080 @2: " + scale2, scale2.isEmpty());
            if (!r.passed()) return r;
            List<Layout.Problem> scale3 = Gui.layoutProblems(1920, 1080, 3);
            return assertTrue("1920x1080 @3: " + scale3, scale3.isEmpty());
        } finally {
            Gui.close();
        }
    }

    /**
     * SM-550: a screen opened after a switch to German reads German texts, and each button showing one of them is
     * wide enough for it.
     */
    private TestResult test_germanButtonTexts() {
        return LangTextInGameTestSuite.withLanguage("de_de", () -> {
            try {
                String skip = open();
                if (skip != null) return skip(skip);
                String news = Gui.onClient(() -> Component.translatable("gui.stockmarket.trade_screen.news").getString());
                List<GuiNode> buttons = Gui.findAll(n -> n.visible() && n.handle() instanceof Button && news.equals(n.text()));
                TestResult r = assertEquals("visible '" + news + "' buttons", 1, buttons.size());
                if (!r.passed()) return r;
                Button b = (Button) buttons.get(0).handle();
                int[] size = Gui.onClient(() -> new int[]{b.getTextWidth(news), b.getWidth()});
                return assertTrue("'" + news + "' is " + size[0] + " wide in a button of " + size[1], size[0] <= size[1] - 2);
            } finally {
                Gui.close();
            }
        });
    }

    /** SM-550: in pending, history and market trade rows the amount starts after the whole German "Verkauf". */
    private TestResult test_germanOrderRow() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        return withTemporaryMarket(client, id -> LangTextInGameTestSuite.withLanguage("de_de", () -> {
            try {
                OrderRows screen = Gui.onClient(() -> new OrderRows(id));
                Gui.open(screen); // without a screen nothing is laid out
                Gui.waitTicks(5); // first layout
                String problem = Gui.onClient(screen::problem);
                return assertTrue(String.valueOf(problem), problem == null);
            } finally {
                Gui.close();
            }
        }));
    }

    /** The three order lists, each with one sell of 3. */
    static final class OrderRows extends StockMarketGuiScreen {
        private final List<GuiElement> panels;
        private final Runnable fill;

        OrderRows(ItemID id) {
            super(Component.literal("Order row test"));
            var player = Minecraft.getInstance().player.getUUID();
            long now = System.currentTimeMillis();
            var pending = new net.kroia.stockmarket.screen.uiElements.PendingOrdersPanel();
            var history = new net.kroia.stockmarket.screen.uiElements.OrderHistoryPanel();
            var trades = new net.kroia.stockmarket.screen.uiElements.TransactionHistoryPanel();
            panels = List.of(pending, history, trades);
            panels.forEach(this::addElement);
            fill = () -> {
                pending.updateOrders(List.of(new net.kroia.stockmarket.stockmarket.market.core.order.Order(id,
                        net.kroia.stockmarket.stockmarket.market.core.order.Order.Type.LIMIT, -3, 100, now, player, 1)));
                var records = List.of(new net.kroia.stockmarket.data.table.record.OrderRecordStruct(id.getShort(), 1, player, 0, -3, 100, now));
                history.updateRecords(records);
                trades.updateRecords(records);
                pending.applyPendingOrders();
                history.applyPendingRecords();
                trades.applyPendingRecords();
            };
        }

        @Override
        protected void updateLayout(net.kroia.modutilities.gui.Gui gui) {
            for (int i = 0; i < panels.size(); i++) panels.get(i).setBounds(4, 4 + i * 64, getWidth() - 8, 60);
        }

        /** @return what is wrong with a row, or null */
        @Nullable String problem() {
            fill.run(); // here, in one client task: the panels' own server request cannot replace the rows in between
            String sell = Component.translatable("gui.stockmarket.order_row.sell").getString();
            for (GuiElement panel : panels) {
                String where = panel.getClass().getSimpleName() + ": ";
                List<GuiElement> all = new java.util.ArrayList<>(panel.getChilds());
                for (int i = 0; i < all.size(); i++) all.addAll(all.get(i).getChilds());
                Label type = null;
                for (GuiElement e : all)
                    if (e instanceof Label l && sell.equals(l.getText())) type = l;
                if (type == null) return where + "no row with '" + sell + "'";
                List<GuiElement> row = type.getParent().getChilds();
                GuiElement amount = row.get(row.indexOf(type) + 1);
                if (type.getWidth() <= 0 || type.getTextWidth(sell) > type.getWidth() - 2 * type.getPadding())
                    return where + "'" + sell + "' is cut in " + type.getWidth();
                if (amount.getLeft() < type.getRight())
                    return where + "the amount starts at " + amount.getLeft() + ", '" + sell + "' ends at " + type.getRight();
            }
            return null;
        }
    }

    /**
     * SM-367: with the market closed, the "Market Closed" label has its own row above the trading panel (it used
     * to cover the panel's tab row), so the layout check finds nothing at 1920x1080 with GUI scale 2 and 3. The
     * temporary market is closed with {@code /stockmarket close} (master only, see {@link #withTemporaryMarket}).
     */
    private TestResult test_layoutMarketClosed() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        return withTemporaryMarket(client, id -> {
            Gui.sendCommand("stockmarket close " + id.getShort());
            Gui.onClient(() -> TradeScreen.openScreen(id));
            Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator (no GuiElement nodes on the trade screen)");
            String closed = Gui.onClient(() -> Component.translatable("gui.stockmarket.trade_screen.market_closed").getString());
            List<GuiNode> shown = List.of();
            for (int t = 0; t < OPEN_TICKS && shown.isEmpty(); t++) { // Gui.findAll belongs on the test thread
                Gui.waitTicks(1);
                shown = Gui.findAll(n -> n.visible() && n.handle() instanceof Label && closed.equals(n.text()));
            }
            if (shown.isEmpty()) return fail("no '" + closed + "' label within " + OPEN_TICKS + " ticks of closing market " + id
                    + "; trading area: " + describeTradingArea());
            List<Layout.Problem> scale2 = Gui.layoutProblems(1920, 1080, 2);
            TestResult r = assertTrue("market closed, 1920x1080 @2: " + scale2, scale2.isEmpty());
            if (!r.passed()) return r;
            List<Layout.Problem> scale3 = Gui.layoutProblems(1920, 1080, 3);
            r = assertTrue("market closed, 1920x1080 @3: " + scale3, scale3.isEmpty());
            if (!r.passed()) return r;
            // SM-429: a long maintenance reason or frozen-account text scrolls inside the label (render clips it, Label.java:172)
            String problem = scrollProblem((Label) shown.get(0).handle());
            if (problem != null) return fail("market-closed label: " + problem);
            // SM-429: the scrolling banner label is wider than its box on purpose, so its TEXT problem is expected;
            // every other problem (OUTSIDE, OVERLAP, TEXT of other elements) still counts.
            Object bannerHandle = shown.get(0).handle();
            List<Layout.Problem> longText = Gui.layoutProblems(1920, 1080, 3).stream()
                    .filter(pr -> !(pr.kind() == Layout.Kind.TEXT && pr.node().handle() == bannerHandle))
                    .toList();
            return assertTrue("market closed with a long reason, 1920x1080 @3: " + longText, longText.isEmpty());
        });
    }

    /**
     * SM-429: puts a long text on {@code label}, which must scroll it (no "...") and keep the full text.
     *
     * @return what is wrong with the label, or null
     */
    private static @Nullable String scrollProblem(Label label) {
        return Gui.onClient(() -> {
            String text = "A text far too long for this label to show in one piece ".repeat(6);
            label.setText(text);
            if (label.isEllipsisEnabled()) return "ellipsis is on, the text would be cut instead of scrolling";
            if (!label.isAutoScrollEnabled()) return "auto-scroll is off, the long text could not be read";
            if (!text.equals(label.getDisplayedText())) return "displayed text is not the full text: " + label.getDisplayedText();
            return null;
        });
    }

    /**
     * MU-177 (SM-367, SM-368): puts a long text on {@code label}, which must show it cut to its width with "..." at
     * the end.
     *
     * @return what is wrong with the shown text, or null
     */
    private static @Nullable String ellipsisProblem(Label label) {
        return Gui.onClient(() -> {
            label.setText("A text far too long for this label to show in one piece ".repeat(6));
            String shown = label.getDisplayedText();
            int inner = label.getWidth() - 2 * label.getPadding();
            if (!shown.endsWith("...")) return "long text shown as '" + shown + "', no ellipsis";
            if (label.getTextWidth(shown) > inner)
                return "'" + shown + "' is " + label.getTextWidth(shown) + " px wide, the label only " + inner;
            return null;
        });
    }

    /**
     * SM-367: the chart's own texts (price labels, current-price badge, time and date labels) never overlap and
     * stay inside the chart. The layout check cannot see them (the chart paints them itself), so the chart reports
     * the boxes it drew ({@link CandlestickChart#getDrawnTextBoxes()}). Runs on fixed candles (no market needed) at
     * the trade screen's chart size and at the news mini chart's size, with GUI scale 2 and 3. The current price
     * sits just under a grid line, so the badge must push that line's label aside, and the shown candles cross
     * midnight, so a date row is drawn.
     */
    private TestResult test_chartTexts() {
        int oldScale = Gui.guiScale();
        try {
            for (int scale : new int[]{2, 3}) {
                Gui.setGuiScale(scale);
                for (boolean mini : new boolean[]{false, true}) {
                    ChartScreen screen = Gui.onClient(() -> new ChartScreen(mini, 157.95));
                    Gui.open(screen);
                    Gui.waitTicks(10);
                    String problem = Gui.onClient(() -> textBoxProblem(screen.chart));
                    if (problem != null)
                        return fail("GUI scale " + scale + (mini ? ", mini chart: " : ", trade chart: ") + problem);
                }
            }
            return pass("no overlapping chart texts at GUI scale 2 and 3");
        } finally {
            Gui.close();
            Gui.setGuiScale(oldScale);
        }
    }

    /**
     * SM-368: the chart is fitted to the price range once; when the price then leaves that range while the newest
     * candle is in view, the range widens so the candle stays visible (it used to slide out under the chart).
     */
    private TestResult test_chartWidensToNewPrice() {
        try {
            ChartScreen screen = Gui.onClient(() -> new ChartScreen(false, 157.95));
            Gui.open(screen);
            Gui.waitTicks(10);
            double fittedMin = Gui.onClient(screen.chart::getMinVisiblePrice);
            if (fittedMin <= 140) return fail("fitted range already reaches 140.00 (bottom " + fittedMin + "), test data too wide");
            Gui.onClient(() -> screen.data.setCurrentMarketPrice(14000)); // 140.00, below the fitted range
            Gui.waitTicks(10);
            double min = Gui.onClient(screen.chart::getMinVisiblePrice);
            return assertTrue("chart bottom " + min + " (fitted " + fittedMin + ") reaches the new price 140.00", min <= 140);
        } finally {
            Gui.close();
        }
    }

    /**
     * SM-539: a view with extreme values (saved in a world or sent to the display) is ignored and the chart keeps
     * drawing. A normal view still loads. Each bad view is checked and undone in one client task, so no frame is
     * drawn with it even if the chart takes it (that frame would hang the game).
     */
    private TestResult test_chartIgnoresUndrawableView() {
        try {
            LoadableChart chart = Gui.onClient(LoadableChart::new);
            ChartScreen screen = Gui.onClient(() -> new ChartScreen(false, 157.95, chart));
            Gui.open(screen);
            Gui.waitTicks(10);
            String problem = Gui.onClient(() -> {
                CompoundTag before = chart.state();
                for (CompoundTag bad : PortSmokeTestSuite.undrawableViewports()) {
                    chart.load(bad);
                    if (!before.equals(chart.state())) {
                        chart.load(before);
                        return "took the view " + bad;
                    }
                }
                return null;
            });
            if (problem != null) return fail(problem);
            Gui.waitTicks(5);
            if (Gui.onClient(() -> chart.getDrawnTextBoxes().isEmpty())) return fail("the chart drew nothing");
            CompoundTag wanted = Gui.onClient(() -> {
                CompoundTag tag = chart.state();
                tag.putDouble("viewY", 100);
                tag.putDouble("viewH", 100);
                chart.load(tag);
                return tag;
            });
            Gui.waitTicks(5);
            TestResult r = assertEquals("a normal view after loading and drawing", wanted, Gui.onClient(chart::state));
            // small ranges (item/item rates), also the smallest one at a huge price: loaded, kept, and the frames return
            for (double[] view : new double[][]{{0.001, 1e-4}, {1e6, 1e-7}, {1e15, 1e-7}}) {
                if (!r.passed()) return r;
                CompoundTag small = Gui.onClient(() -> {
                    CompoundTag tag = chart.state();
                    tag.putDouble("viewY", view[0]);
                    tag.putDouble("viewH", view[1]);
                    chart.load(tag);
                    return tag;
                });
                Gui.waitTicks(5);
                r = assertEquals("a small view after loading and drawing", small, Gui.onClient(chart::state));
            }
            return r;
        } finally {
            Gui.close();
        }
    }

    /**
     * SM-544: a pair chart with rates around 0.0015 (moving by 0.0001) can be centred on its candles and zoomed in
     * vertically; a price far outside a tiny range is drawn on its own side of the chart.
     */
    private TestResult test_chartTinyRates() {
        try {
            LoadableChart chart = Gui.onClient(LoadableChart::new);
            ChartScreen screen = Gui.onClient(() -> new ChartScreen(false, 0.00155, chart, 10_000_000));
            Gui.open(screen);
            Gui.waitTicks(10);
            String problem = Gui.onClient(() -> {
                chart.setAutoScaleY(false);
                chart.autoCenterView();
                double height = NbtCompat.getDouble(chart.state(), "viewH");
                if (!(height > 1e-6 && height < 0.001)) return "centred view height " + height;
                chart.scroll(1);
                double zoomed = NbtCompat.getDouble(chart.state(), "viewH");
                if (!(zoomed < height)) return "zooming in changed the height from " + height + " to " + zoomed;
                CompoundTag tag = chart.state();
                tag.putDouble("viewY", 0.0015);
                tag.putDouble("viewH", 1e-7);
                chart.load(tag);
                int above = chart.toCanvasSpaceY(1000), top = chart.toCanvasSpaceY(0.0015001), below = chart.toCanvasSpaceY(-1000);
                return above < top && top < below ? null : "wrong side: above " + above + ", top " + top + ", below " + below;
            });
            Gui.waitTicks(5);
            return problem == null ? pass("tiny rates are centred, zoomed and placed") : fail(problem);
        } finally {
            Gui.close();
        }
    }

    /** SM-539: a chart whose stored view a test can load and read. */
    private static final class LoadableChart extends CandlestickChart {
        void scroll(double delta) { mouseScrolledOverElement(delta); }
        void load(CompoundTag tag) { deserializeViewport(tag); }
        CompoundTag state() { return serializeViewport(); }
    }

    /**
     * SM-386: the trade screen chart of a market with no stored prices yet (created just now, {@link #noHistoryItem()})
     * has no candle at price 0. The history answer for such a market used to hold one candle at price 0: the chart
     * fitted its range to 0..0 and then drew a spike from 0 up to the price. Now, once the price is in view, every
     * candle lies at a real price. Runs where {@link #withTemporaryMarket} can create the market (sp, mp).
     */
    private TestResult test_newMarketChartHasNoZeroCandle() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        return withTemporaryMarket(client, noHistoryItem(), id -> {
            GuiNode node = openTradeChart(id);
            if (node == null) return skip("needs the ModUtilities GuiLocator (no chart node on the trade screen)");
            CandlestickChart chart = (CandlestickChart) node.handle();
            boolean shown = waitForPriceInView(client, id, chart, 1);
            String state = tradeChartState(client, id, chart);
            if (!shown) return fail("the new market's chart never had its price in view: " + state);
            boolean zeroCandle = Gui.onClient(() -> chartField(chart, "data") instanceof PriceHistoryData h
                    && h.getCandles().stream().anyMatch(c -> c.low <= 0 || c.open <= 0));
            return assertTrue("no candle at price 0 on the new market's chart: " + state, !zeroCandle);
        });
    }

    /** Opens the trade screen on {@code market}. @return its chart's node, or null without the ModUtilities GuiLocator */
    private static @Nullable GuiNode openTradeChart(ItemID market) {
        Gui.onClient(() -> TradeScreen.openScreen(market)); // preselects the market
        Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
        Gui.waitTicks(1); // first layout
        List<GuiNode> charts = shownTopFirst(CandlestickChart.class, null);
        return charts.isEmpty() ? null : charts.get(0);
    }

    /**
     * Waits until {@code chart} has candles and {@code market}'s price, at least {@code minRawPrice}, in view: the
     * history answer is in, the price has arrived and the chart fitted its range.
     *
     * @return true once that is so, false after {@code 2 * OPEN_TICKS}
     */
    private static boolean waitForPriceInView(StockMarketModBackend.ClientInstances client, ItemID market,
                                              CandlestickChart chart, long minRawPrice) {
        return Gui.waitUntil(() -> {
            ClientMarket m = client.MARKET_MANAGER.getMarket(market);
            return m != null && m.getCurrentMarketPrice() >= minRawPrice
                    && chartField(chart, "data") instanceof PriceHistoryData h && !h.getCandles().isEmpty()
                    && chart.getMinVisiblePrice() <= m.getCurrentMarketRealPrice()
                    && m.getCurrentMarketRealPrice() <= chart.getMaxVisiblePrice();
        }, OPEN_TICKS * 2);
    }

    /**
     * Diagnostic: a chart's price range, the market's client price and the chart's candles. SM-419: also the
     * server's price and live candle (raw), and the client market's price stream state, to tell a server price
     * that fell back apart from a price stream that never delivered. Called from the test thread.
     */
    private static String tradeChartState(StockMarketModBackend.ClientInstances client, ItemID market, CandlestickChart chart) {
        long[] server = serverPrice(market); // {raw, open, low, high} or null; read before the client thread
        return Gui.onClient(() -> {
            ClientMarket m = client.MARKET_MANAGER.getMarket(market);
            int scale = m == null ? 0 : m.getItemFractionScaleFactor();
            String serverState = server == null ? "server n/a" : "server price "
                    + (m == null ? "?" : BankManager.convertToRealAmountStatic(server[0], scale)) + " (raw " + server[0]
                    + "), server candle raw " + server[1] + "/" + server[2] + "/" + server[3] + " (open/low/high)";
            String clientState = m == null ? "client market null" : "client market @"
                    + Integer.toHexString(System.identityHashCode(m)) + " raw " + m.getCurrentMarketPrice()
                    + ", subscribers " + m.getStreamSubscriberCount() + ", price stream "
                    + (clientMarketField(m, "marketPriceUpdateStreamID") instanceof UUID id ? id : "none");
            return "chart " + chart.getMinVisiblePrice() + ".." + chart.getMaxVisiblePrice() + ", price "
                    + (m == null ? "unknown" : m.getCurrentMarketRealPrice()) + ", autoWiden "
                    + chartField(chart, "autoWidenVertical") + ", candles " + candleSummary(chart)
                    + ", " + serverState + ", " + clientState;
        });
    }

    /** Diagnostic: the integrated server's {raw price, live candle open, low, high} of a market, or null. Test thread. */
    private static long @Nullable [] serverPrice(ItemID market) {
        try {
            MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
            if (server == null) return null;
            return server.submit(() -> {
                StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
                IServerMarket sm = backend == null ? null : backend.MARKET_MANAGER.getServerMarketManager().getMarket(market);
                if (sm == null) return null;
                MarketPriceStruct c = sm.getCurrentMarketPriceStruct();
                return new long[]{sm.getCurrentMarketPrice(), c.open(), c.low(), c.high()};
            }).get(WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    /** Diagnostic: a private field of {@link ClientMarket} (test-only reflection), or "?" if it cannot be read. */
    private static @Nullable Object clientMarketField(ClientMarket market, String name) {
        try {
            java.lang.reflect.Field field = ClientMarket.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(market);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return "?";
        }
    }

    /**
     * SM-368: in item-for-item mode with a pair restored from the player's preferences (not picked in the selector),
     * the trade panel's rate text ends in both item names (it used to end in a bare "/"), and it shows the same rate
     * as the pair selector above it. Runs on two temporary markets ({@link #withTemporaryMarket}).
     */
    private TestResult test_pairRateNames() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        return withTemporaryMarket(client, have -> withTemporaryMarket(client, pairItem(), want -> {
            ItemID[] oldPair = Gui.onClient(() -> {
                PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
                ItemID[] old = {prefs.getLastPairHaveMarketID(), prefs.getLastPairWantMarketID()};
                prefs.setLastPairHaveMarketID(have);
                prefs.setLastPairWantMarketID(want);
                StockMarketGuiElement.updatePlayerPreferences(prefs);
                return old;
            });
            try {
                Gui.onClient(() -> TradeScreen.openScreen(have));
                Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
                if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                    return skip("needs the ModUtilities GuiLocator (no GuiElement nodes on the trade screen)");
                String pairMode = Gui.onClient(() -> Component.translatable("gui.stockmarket.trade_screen.mode_pair").getString());
                List<GuiNode> modeButton = Gui.findAll(n -> n.visible() && n.handle() instanceof Button && pairMode.equals(n.text()));
                if (modeButton.isEmpty()) return fail("no '" + pairMode + "' button; trading area: " + describeTradingArea());
                Gui.click(modeButton.get(0));
                String[] rateText = Gui.onClient(() -> {
                    String haveName = have.getStack().getHoverName().getString(), wantName = want.getStack().getHoverName().getString();
                    String full = Component.translatable("gui.stockmarket.inter_market_market_exchange.rate", "\u0001", haveName, wantName).getString();
                    return new String[]{full.substring(0, full.indexOf('\u0001')), full.substring(full.indexOf('\u0001') + 1),
                            " " + haveName + " / " + wantName};
                });
                String prefix = rateText[0], suffix = rateText[1], selectorSuffix = rateText[2];
                String panelRate = null, selectorRate = null;
                for (int t = 0; t < OPEN_TICKS && (panelRate == null || selectorRate == null); t++) {
                    Gui.waitTicks(1);
                    panelRate = selectorRate = null;
                    for (GuiNode n : Gui.findAll(n -> n.visible() && n.text() != null)) { // one snapshot: same tick
                        String text = n.text();
                        if (text.startsWith(prefix) && text.endsWith(suffix) && text.length() > prefix.length() + suffix.length())
                            panelRate = text.substring(prefix.length(), text.length() - suffix.length());
                        else if (text.endsWith(selectorSuffix))
                            selectorRate = text.substring(0, text.length() - selectorSuffix.length());
                    }
                }
                if (panelRate == null) return fail("no rate text '" + prefix + "..." + suffix + "' within " + OPEN_TICKS
                        + " ticks; trading area: " + describeTradingArea());
                if (selectorRate == null) return fail("no pair selector rate '..." + selectorSuffix + "'");
                TestResult r = assertEquals("trade panel rate vs pair selector rate", selectorRate, panelRate);
                if (!r.passed()) return r;
                // the selector's item-name labels cut a long name with "..." (the trade panel's own name label does not)
                String wantName = Gui.onClient(() -> want.getStack().getHoverName().getString());
                List<GuiNode> nameLabels = Gui.findAll(n -> n.visible() && n.handle() instanceof Label l
                        && l.isEllipsisEnabled() && wantName.equals(n.text()));
                if (nameLabels.isEmpty()) return fail("no item-name label '" + wantName + "' with ellipsis in the pair selector");
                String problem = ellipsisProblem((Label) nameLabels.get(0).handle());
                return problem == null ? pass("rates match (" + panelRate + "), long item names end in '...'")
                        : fail("pair selector item name: " + problem);
            } finally {
                Gui.close();
                Gui.onClient(() -> {
                    PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
                    prefs.setLastPairHaveMarketID(oldPair[0]);
                    prefs.setLastPairWantMarketID(oldPair[1]);
                    StockMarketGuiElement.updatePlayerPreferences(prefs);
                });
            }
        }));
    }

    /** @return why the chart's drawn texts are wrong (too few, outside the chart, overlapping), or null */
    private static @Nullable String textBoxProblem(CandlestickChart chart) {
        List<Rectangle> boxes = chart.getDrawnTextBoxes();
        if (boxes.size() < 5) return "only " + boxes.size() + " chart texts drawn";
        for (int i = 0; i < boxes.size(); i++) {
            Rectangle a = boxes.get(i);
            if (a.x < 0 || a.y < 0 || a.x + a.width > chart.getWidth() || a.y + a.height > chart.getHeight())
                return "text " + box(a) + " outside the " + chart.getWidth() + "x" + chart.getHeight() + " chart";
            for (int j = i + 1; j < boxes.size(); j++) {
                Rectangle b = boxes.get(j);
                if (a.x < b.x + b.width && b.x < a.x + a.width && a.y < b.y + b.height && b.y < a.y + a.height)
                    return "texts " + box(a) + " and " + box(b) + " overlap";
            }
        }
        return null;
    }

    private static String box(Rectangle r) {
        return "[" + r.x + "," + r.y + " " + r.width + "x" + r.height + "]";
    }

    /**
     * A screen with one chart on fixed 5-minute candles (18:00 to 04:00 local time, prices 150-160).
     * {@code mini} gives the chart the news mini chart's size, otherwise the trade screen's.
     */
    static final class ChartScreen extends StockMarketGuiScreen {
        final CandlestickChart chart;
        /** The chart's candles; a test may move the price (client thread). */
        final PriceHistoryData data;
        private final boolean mini;

        /** @param currentPrice the live price (close of the newest candle) */
        ChartScreen(boolean mini, double currentPrice) {
            this(mini, currentPrice, new CandlestickChart());
        }

        ChartScreen(boolean mini, double currentPrice, CandlestickChart chart) {
            this(mini, currentPrice, chart, 100);
        }

        /** @param scale raw price units per 1.0: the candles are at raw 15000 to 16000 */
        ChartScreen(boolean mini, double currentPrice, CandlestickChart chart, int scale) {
            super(Component.literal("Chart test"));
            this.chart = chart;
            this.mini = mini;
            addElement(chart);
            long start = LocalDate.of(2026, 11, 24).atTime(18, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
            List<PriceHistoryData.Candle> candles = new ArrayList<>();
            for (int i = 0; i < 120; i++) {
                long open = 15500 + Math.round(450 * Math.sin(i / 9.0));
                long close = 15500 + Math.round(450 * Math.sin((i + 1) / 9.0));
                candles.add(new PriceHistoryData.Candle(start + i * 300_000L, open,
                        Math.max(open, close) + 20, Math.min(open, close) - 20, 10 + i % 7));
            }
            data = new PriceHistoryData(ItemID.INVALID_ID, scale, candles, Math.round(currentPrice * scale));
            String key = "test:chart:" + System.identityHashCode(data); // own viewport, nothing restored from an earlier run
            chart.setPriceDataProvider(new IPriceDataProvider() {
                @Override public PriceHistoryData getPriceHistoryData(long candleTimeDelta) { return data; }
                @Override public double getCurrentMarketRealPrice() { return data.getCurrentMarketRealPrice(); }
                @Override public ItemID getItemID() { return ItemID.INVALID_ID; }
                @Override public String getViewportKey() { return key; }
            });
        }

        @Override
        protected void updateLayout(net.kroia.modutilities.gui.Gui gui) {
            int w = getWidth() - 8, h = getHeight() - 8;
            if (mini) chart.setBounds(4, 4, Math.max(160, w / 4), 90); // NewsPluginGuiElement: height max(90, 30%)
            else chart.setBounds(4, 4, w * 3 / 4 - w / 10, h * 2 / 3); // TradeScreen.updateLayout
        }
    }

    /**
     * Clicking the shown order panel's "+10" button raises the quantity in that panel's amount box by 10.
     * <p>
     * The order panels are hidden while no market is shown (an --only run starts in a world without markets), so the
     * test runs on a temporary market for {@link #item()} ({@link #withTemporaryMarket}).
     * <p>
     * On an untrusted slave the order panels are hidden for players (T-123) and the master answers no admin-flag
     * read, so nothing is clicked or awaited there: the test checks the hidden state instead
     * ({@link #assertUntrustedSlaveHidesPlus10()}). On a trusted slave the test skips (see
     * {@link #withTemporaryMarket}).
     */
    private TestResult test_plus10() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        if (Gui.onClient(StockMarketGuiElement::isUntrustedSlave))
            return assertUntrustedSlaveHidesPlus10();
        return withTemporaryMarket(client, id -> {
            Gui.onClient(() -> TradeScreen.openScreen(id)); // preselects the market
            Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator (no GuiElement nodes on the trade screen)");
            // the order panels show once the market's trading status (price stream) says it is open
            GuiNode[] found = null;
            for (int t = 0; t < OPEN_TICKS && (found = findPlus10()) == null; t++)
                Gui.waitTicks(1);
            if (found == null) return fail("no shown '+10' button with an amount box in its panel within " + OPEN_TICKS
                    + " ticks of opening market " + id + "; trading area: " + describeTradingArea());
            GuiNode button = found[0];
            TextBox box = (TextBox) found[1].handle();
            double before = Gui.onClient(box::getDouble);
            Gui.click(button);
            double after = Gui.onClient(box::getDouble);
            return assertEquals("amount after +10 (was " + before + ")", before + 10, after);
        });
    }

    /**
     * SM-552: on a computer with a decimal comma the order boxes still hold plain numbers with a point, without
     * exponent or ".0", and read their own text back. Also checks the list number forms (SM-550).
     */
    private TestResult test_orderBoxNumbers() {
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            List<String> texts = Gui.onClient(() -> {
                TradingPanel money = new TradingPanel(q -> {}, q -> {}, (q, p) -> {}, (q, p) -> {});
                money.setMarketQuantity(10_000_000);
                money.setLimitPrice(15.67);
                money.setLimitQuantity(5);
                InterMarketTradingPanel pair = new InterMarketTradingPanel(q -> {}, q -> {}, (q, p) -> {}, (q, p) -> {});
                pair.setQuantity(12.5);
                List<String> found = new ArrayList<>();
                for (TabElement tabs : List.of(money, pair))
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        for (GuiElement e : tabs.getTabElement(i).getChilds())
                            if (e instanceof TextBox box && !box.getText().isEmpty())
                                found.add(box.getText() + "=" + box.getDouble());
                return found;
            });
            for (String expected : List.of("10000000=1.0E7", "15.67=15.67", "5=5.0", "12.5=12.5")) {
                TestResult r = assertTrue("a box reads " + expected + "; boxes: " + texts, texts.contains(expected));
                if (!r.passed()) return r;
            }
            return assertEquals("list number forms", "12'450.00 1'280 12.5",
                    Numbers.money(1_245_000L) + " " + Numbers.amount(128_000L) + " " + Numbers.amount(1_250L));
        } finally {
            Locale.setDefault(before);
        }
    }

    /** SM-551: Buy, Sell and the minus row stay in place; when unusable they are greyed with the reason. */
    private TestResult test_orderButtonReasons() {
        String problem = Gui.onClient(() -> {
            TradingPanel panel = new TradingPanel(q -> {}, q -> {}, (q, p) -> {}, (q, p) -> {});
            GuiElement market = panel.getTabElement(0);
            Button buy = buttonOf(market, "gui.stockmarket.market_order_panel.buy");
            Button sell = buttonOf(market, "gui.stockmarket.market_order_panel.sell");
            Button minus10 = null;
            for (GuiElement e : market.getChilds())
                if (e instanceof Button b && "-10".equals(b.getText())) minus10 = b;
            if (buy == null || sell == null || minus10 == null) return "buttons missing";
            List<String> bad = new ArrayList<>();
            expect(bad, "no quantity", buy, "enter_quantity");
            expect(bad, "-10 at 0", minus10, "enter_quantity");
            panel.setMarketQuantity(5);
            expect(bad, "no balance answer", buy, "loading");
            expect(bad, "-10 at 5", minus10, "below_step");
            panel.setCurrentMarketPrice(10);
            panel.setMoneyBalance(40);
            panel.setItemBalance(3);
            expect(bad, "40 money for 50", buy, "not_enough_money");
            expect(bad, "3 of 5 items", sell, "not_enough_items");
            panel.setMoneyBalance(50);
            panel.setItemBalance(5);
            expect(bad, "exactly enough money", buy, null);
            expect(bad, "exactly enough items", sell, null);
            panel.setMarketOpen(false);
            expect(bad, "closed", buy, "market_closed");
            return bad.isEmpty() ? null : String.join("; ", bad);
        });
        return assertNull("order button states", problem);
    }

    private static void expect(List<String> bad, String state, Button button, @Nullable String reason) {
        String text = button.getHoverTooltipSupplier() == null ? "" : button.getHoverTooltipSupplier().get();
        String expected = reason == null ? "" : Component.translatable("gui.stockmarket.trade_panel.reason." + reason).getString();
        if (!button.isEnabled() || button.isInteractive() != (reason == null) || !expected.equals(text))
            bad.add(state + ": shown " + button.isEnabled() + ", usable " + button.isInteractive() + ", tooltip '" + text + "'");
    }

    private static @Nullable Button buttonOf(GuiElement panel, String key) {
        String text = Component.translatable(key).getString();
        for (GuiElement e : panel.getChilds())
            if (e instanceof Button b && text.equals(b.getText())) return b;
        return null;
    }

    /** SM-551: a list says "Loading..." until its first answer, then what is missing. */
    private TestResult test_emptyListLines() {
        String got = Gui.onClient(() -> {
            PendingOrdersPanel pending = new PendingOrdersPanel();
            TransactionHistoryPanel trades = new TransactionHistoryPanel();
            pending.applyPendingOrders();
            trades.applyPendingRecords();
            String before = pending.getRowCount() + " " + lineOf(pending) + " " + lineOf(trades);
            pending.updateOrders(List.of());
            trades.updateRecords(List.of());
            pending.applyPendingOrders();
            trades.applyPendingRecords();
            return before + " | " + pending.getRowCount() + " " + lineOf(pending) + " " + lineOf(trades);
        });
        String expected = Gui.onClient(() -> {
            String loading = Component.translatable("gui.stockmarket.list.loading").getString();
            return "-1 " + loading + " " + loading + " | 0 "
                    + Component.translatable("gui.stockmarket.pending_orders_panel.empty").getString() + " "
                    + Component.translatable("gui.stockmarket.transaction_history_panel.empty").getString();
        });
        return assertEquals("empty list lines", expected, got);
    }

    /** @return the text of the label inside the panel's list, or "" */
    private static String lineOf(GuiElement panel) {
        for (GuiElement child : panel.getChilds())
            if (child instanceof VerticalListView list)
                for (GuiElement row : list.getChilds())
                    if (row instanceof Label l) return l.getText();
        return "";
    }

    /** SM-550: every refusal the server can answer has its own translated text. */
    private TestResult test_refusalTexts() {
        List<String> missing = Gui.onClient(() -> {
            List<String> codes = new ArrayList<>(List.of("NO_SUCH_MARKET_HAVE", "MARKET_CLOSED_WANT", "NOT_ENOUGH_ITEMS",
                    "UNABLE_TO_LOCK_ITEMS", "NO_SERVER", "UNTRUSTED_SLAVE", "ENQUEUE_FAILED"));
            for (CreateOrderRequest.Status status : CreateOrderRequest.Status.values())
                if (status != CreateOrderRequest.Status.CREATED) codes.add(status.name());
            String general = TradeScreen.orderRefusal("NOT_A_CODE", 0).getString();
            codes.removeIf(code -> {
                String text = TradeScreen.orderRefusal(code, 5).getString();
                return !text.equals(general) && !text.startsWith("message.") && !text.startsWith("Order refused (");
            });
            return codes;
        });
        return assertTrue("refusals without a text: " + missing, missing.isEmpty());
    }

    /**
     * SM-362: overlapping market-list refreshes list each market only once in the Management screen's Overview grid.
     * One "Create selected" starts one refresh per created market (ADDED broadcast) plus one from the Create tab, so
     * answers arrive while other requests are still in flight; the old grid appended a full copy of the list per
     * answer. The test opens the screen with a temporary market ({@link #withTemporaryMarket}), fires two ADDED
     * refreshes back to back on the client thread and checks that the market's icon is in the grid exactly once.
     */
    private TestResult test_management_no_duplicate_markets() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        return withTemporaryMarket(client, id -> {
            Gui.onClient(ManagementScreen::openScreen);
            ManagementScreen screen = Gui.waitForScreen(ManagementScreen.class, OPEN_TICKS);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator (no GuiElement nodes on the management screen)");
            // the grid fills once the screen's own market-list request is answered
            for (int t = 0; t < OPEN_TICKS && marketIcons() == 0; t++)
                Gui.waitTicks(1);
            TestResult r = assertEquals("grid icons of market " + id + " after opening", 1, marketIcons());
            if (!r.passed()) return r;
            Gui.onClient(() -> {
                screen.onMarketsChanged(MarketChangedPacket.Kind.ADDED, null);
                screen.onMarketsChanged(MarketChangedPacket.Kind.ADDED, null);
            });
            Gui.waitTicks(SETTLE_TICKS); // both answers arrive
            return assertEquals("grid icons of market " + id + " after two overlapping refreshes", 1, marketIcons());
        });
    }

    /**
     * SM-362 the way the user found it: Management screen, "Create Markets" tab, click up to two presets whose
     * market does not exist yet (from the first category that has any), "Create selected", then the "Overview" tab:
     * each new market is in the Overview grid exactly once (the grid used to list it once per overlapping refresh).
     * The created markets are deleted afterwards. A temporary market ({@link #withTemporaryMarket}) supplies the
     * admin flag; master only.
     */
    private TestResult test_management_create_from_presets() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        return withTemporaryMarket(client, admin -> {
            List<ItemStack> picked = new ArrayList<>();
            try {
                Gui.onClient(ManagementScreen::openScreen);
                Gui.waitForScreen(ManagementScreen.class, OPEN_TICKS);
                if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                    return skip("needs the ModUtilities GuiLocator (no GuiElement nodes on the management screen)");
                Gui.waitTicks(1); // first layout
                String problem = clickShown(Label.class, Gui.onClient(() -> Component.translatable("gui.stockmarket.create_market_tab.title").getString()));
                if (problem != null) return fail(problem);
                List<MarketPresetCategory> categories = await(Gui.onClient(() -> client.PRESET_MANAGER.getCategoriesAsync()), WAIT_MS);
                for (MarketPresetCategory category : categories) {
                    String name = Gui.onClient(() -> category.displayName(Minecraft.getInstance().options.languageCode));
                    // Polled here, not in Gui.waitUntil: its condition runs on the client thread, where Gui.findAll throws
                    boolean shown = false;
                    for (int t = 0; t <= OPEN_TICKS && !(shown = !shownTopFirst(Button.class, name).isEmpty()); t++)
                        Gui.waitTicks(1);
                    if (!shown)
                        return fail("no category button '" + name + "' on the Create Markets tab");
                    clickShown(Button.class, name);
                    Gui.waitTicks(2); // the grid is rebuilt
                    for (GuiNode next; picked.size() < 2 && (next = newPreset(client, picked)) != null; ) {
                        GuiNode preset = next;
                        picked.add(Gui.onClient(() -> ((ItemView) preset.handle()).getItemStack().copy()));
                        Gui.click(preset);
                        Gui.waitTicks(1);
                    }
                    if (!picked.isEmpty()) break;
                }
                if (picked.isEmpty()) return skip("every preset already has a market");

                problem = clickShown(Button.class, Gui.onClient(() -> Component.translatable("gui.stockmarket.create_market_tab.create_all").getString()));
                if (problem != null) return fail(problem);
                if (!Gui.waitUntil(() -> picked.stream().allMatch(stack -> marketOf(client, stack) != null), OPEN_TICKS))
                    return fail("not all picked presets became markets: " + picked);
                Gui.waitTicks(SETTLE_TICKS); // the market-list refreshes of the creation arrive
                problem = clickShown(Label.class, Gui.onClient(() -> Component.translatable("gui.stockmarket.management_screen.tab_overview").getString()));
                if (problem != null) return fail(problem);
                Gui.waitTicks(SETTLE_TICKS);
                for (ItemStack stack : picked) {
                    List<GuiNode> icons = Gui.findAll(n -> "MarketItemView".equals(n.type()));
                    int count = Gui.onClient(() -> (int) icons.stream()
                            .filter(n -> ItemStack.isSameItemSameComponents(((ItemView) n.handle()).getItemStack(), stack)).count());
                    TestResult r = assertEquals("Overview grid entries of the new market " + stack, 1, count);
                    if (!r.passed()) return r;
                }
                return pass("each of the " + picked.size() + " markets created from presets is listed once");
            } finally {
                Gui.close();
                for (ItemStack stack : picked) {
                    ItemID created = Gui.onClient(() -> marketOf(client, stack));
                    if (created == null) continue;
                    try {
                        await(Gui.onClient(() -> client.MARKET_MANAGER.requestDeleteMarket(created)), WAIT_MS);
                    } catch (RuntimeException ignored) {
                        // best effort, like the temporary market's cleanup
                    }
                }
            }
        });
    }

    /**
     * @return the first shown preset in the Create Markets grid whose market does not exist and that is not in
     * {@code picked} yet, or null
     */
    private static @Nullable GuiNode newPreset(StockMarketModBackend.ClientInstances client, List<ItemStack> picked) {
        for (GuiNode n : shownTopFirst(ItemView.class, null)) {
            if (!"SelectableItemView".equals(n.type())) continue;
            boolean fresh = Gui.onClient(() -> {
                ItemStack stack = ((ItemView) n.handle()).getItemStack();
                return marketOf(client, stack) == null && picked.stream().noneMatch(p -> ItemStack.isSameItemSameComponents(p, stack));
            });
            if (fresh) return n;
        }
        return null;
    }

    /** @return the market of exactly this item (components included, as the Create tab compares), or null. Client thread. */
    private static @Nullable ItemID marketOf(StockMarketModBackend.ClientInstances client, ItemStack stack) {
        for (ItemID id : client.MARKET_MANAGER.getAvailableMarkets())
            if (ItemStack.isSameItemSameComponents(id.getStack(), stack)) return id;
        return null;
    }

    /**
     * @return how many icons of the Management screen's Overview market grid show {@link #item()}. Counts only
     * {@code MarketItemView}s: the Create tab's preset grid holds other ItemViews.
     */
    private static int marketIcons() {
        List<GuiNode> icons = Gui.findAll(n -> "MarketItemView".equals(n.type()));
        return Gui.onClient(() -> (int) icons.stream()
                .filter(n -> ((ItemView) n.handle()).getItemStack().is(item().getItem())).count());
    }

    /**
     * Runs {@code body} with a temporary market for {@link #item()}, created the way the management screen does: the
     * player gets the StockMarket admin flag with {@code /stockmarket op} (the autotest player is an op; master only)
     * and the create request goes out from the client. Before {@code body} runs, the client has the market cached.
     * In {@code finally}, also when the body fails, the open screen is closed, the market deleted and the admin flag
     * reset.
     * <p>
     * Skips on a slave before any admin read: {@code /stockmarket op} is master-only, so neither the admin flag nor
     * the market can be set there. SM-378: the slave is detected from TestKit's {@link AutoTest#serverRole()} (the
     * cell's role for the joined server), not from a client setting read on the client thread.
     *
     * @param client the client instances (the player is in a world)
     * @param body   the test; gets the market's ItemID, its result is returned
     */
    private TestResult withTemporaryMarket(StockMarketModBackend.ClientInstances client, Function<ItemID, TestResult> body) {
        return withTemporaryMarket(client, item(), body);
    }

    /** {@link #withTemporaryMarket(StockMarketModBackend.ClientInstances, Function)} for the market of {@code item}. */
    private TestResult withTemporaryMarket(StockMarketModBackend.ClientInstances client, ItemStack item, Function<ItemID, TestResult> body) {
        // no server round trip; /stockmarket op answers command_master_only on a slave
        if (AutoTest.serverRole().isSlave())
            return skip("/stockmarket op is master-only: no admin flag or temporary market on a slave");
        IAsyncMarketManager async = AsyncMarketManager.createClientManager(); // admin flag + exists checks
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        boolean wasAdmin = Boolean.TRUE.equals(await(Gui.onClient(() -> async.isStockmarketAdminAsync(self)), WAIT_MS));
        ItemID market = null;
        try {
            if (!wasAdmin) {
                Gui.sendCommand("stockmarket op");
                boolean admin = false;
                for (int i = 0; i < 20 && !admin; i++) { // the command runs on the server: poll its effect
                    Gui.waitTicks(5);
                    admin = Boolean.TRUE.equals(await(Gui.onClient(() -> async.isStockmarketAdminAsync(self)), WAIT_MS));
                }
                if (!admin)
                    return skip("no StockMarket admin flag after /stockmarket op (a slave refuses it: master only)");
            }
            market = await(Gui.onClient(() -> ItemID.getOrRegisterFromItemStackClientSide(item)), WAIT_MS);
            ItemID id = market;
            // a run aborted before its cleanup leaves the market behind: delete it so the create below succeeds
            if (Boolean.TRUE.equals(await(Gui.onClient(() -> async.marketExistsAsync(id)), WAIT_MS)))
                await(Gui.onClient(() -> client.MARKET_MANAGER.requestDeleteMarket(id)), WAIT_MS);
            if (!Boolean.TRUE.equals(await(Gui.onClient(() -> client.MARKET_MANAGER.requestCreateMarket(id)), WAIT_MS)))
                return fail("temporary market for " + id + " not created");
            // the create normally caches the market; if its factor read failed, the market list request loads it
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, SETTLE_TICKS)) {
                Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
                if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, OPEN_TICKS))
                    return fail("market " + id + " created but never reached the client's market list");
            }
            return body.apply(id);
        } finally {
            Gui.close();
            ItemID id = market;
            if (id != null) {
                try {
                    await(Gui.onClient(() -> client.MARKET_MANAGER.requestDeleteMarket(id)), WAIT_MS);
                } catch (RuntimeException ignored) {
                    // best effort; the admin flag below is still reset
                }
            }
            if (!wasAdmin) {
                Gui.sendCommand("stockmarket deop");
                // SM-428: the next test reads wasAdmin right away; wait until the deop is applied or it sees a stale true
                boolean admin = true;
                for (int i = 0; i < 20 && admin; i++) {
                    Gui.waitTicks(5);
                    admin = !Boolean.FALSE.equals(await(Gui.onClient(() -> async.isStockmarketAdminAsync(self)), WAIT_MS));
                }
            }
        }
    }

    /**
     * Untrusted slave: the trade screen shows the untrusted banner and no visible "+10" button. Opens the screen
     * without a preselected market (no market can be created here); the panels are disabled at construction
     * regardless of the market.
     */
    private TestResult assertUntrustedSlaveHidesPlus10() {
        try {
            String skip = open();
            if (skip != null) return skip(skip);
            String banner = Gui.onClient(() -> Component.translatable("gui.stockmarket.untrusted_slave.banner_line1").getString());
            TestResult r = assertTrue("untrusted-slave banner shown; trading area: " + describeTradingArea(),
                    !Gui.findAll(n -> n.visible() && n.height() > 0
                            && n.handle() instanceof net.kroia.stockmarket.screen.uiElements.WrappedText w && banner.equals(w.getText())).isEmpty());
            if (!r.passed()) return r;
            return assertNull("no visible '+10' button on an untrusted slave", findPlus10());
        } finally {
            Gui.close();
        }
    }

    /** Diagnostic: subtrees of the trading panels and the closed/maintenance banner, capped at ~3000 chars. */
    static String describeTradingArea() { // also used by ScreenTradeClientSteps
        StringBuilder sb = new StringBuilder();
        for (GuiNode n : Gui.findAll(n -> n.handle() instanceof TradingPanel || n.handle() instanceof InterMarketTradingPanel
                || ("Label".equals(n.type()) && (n.text().contains("Closed") || n.text().contains("Maintenance"))))) {
            describe(n, 0, sb);
            sb.append(" | ");
        }
        if (sb.isEmpty()) sb.append("none found; roots: ").append(Gui.nodes());
        return sb.length() > 3000 ? sb.substring(0, 3000) + "..." : sb.toString();
    }

    private static void describe(GuiNode n, int depth, StringBuilder sb) {
        sb.append(n.type());
        if (!n.text().isEmpty()) sb.append(" '").append(n.text()).append("'");
        sb.append(" v=").append(n.visible() ? 1 : 0)
                .append(" [").append(n.x()).append(',').append(n.y()).append(' ').append(n.width()).append('x').append(n.height()).append(']');
        if (depth >= 5 || n.children().isEmpty()) return;
        sb.append(" {");
        for (GuiNode c : n.children()) {
            sb.append(' ');
            describe(c, depth + 1, sb);
        }
        sb.append(" }");
    }

    /** @return the first shown "+10" button and the amount box of the same panel, or null */
    private static GuiNode @Nullable [] findPlus10() {
        for (GuiNode root : Gui.nodes()) {
            GuiNode[] found = findPlus10(root);
            if (found != null) return found;
        }
        return null;
    }

    /** Depth first over shown nodes only: a hidden panel's buttons do not count. */
    private static GuiNode @Nullable [] findPlus10(GuiNode panel) {
        if (!panel.visible()) return null;
        for (GuiNode child : panel.children()) {
            if (child.visible() && child.handle() instanceof Button && "+10".equals(child.text())) {
                GuiNode[] box = {null};
                panel.forEach(n -> {
                    if (box[0] == null && n.visible() && n.handle() instanceof TextBox) box[0] = n;
                });
                if (box[0] != null) return new GuiNode[]{child, box[0]};
            }
        }
        for (GuiNode child : panel.children()) {
            GuiNode[] found = findPlus10(child);
            if (found != null) return found;
        }
        return null;
    }
}
