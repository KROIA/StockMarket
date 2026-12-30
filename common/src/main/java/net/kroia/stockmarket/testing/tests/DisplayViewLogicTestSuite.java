package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawFrame;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingHost;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLogic;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.integration.computercraft.DisplayViewHost;
import net.kroia.stockmarket.integration.computercraft.DisplayViewLogic;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * SM-447: the StockMarket display's Lua view control, tested through its plain logic class with a stub host (no CC:
 * Tweaked, no block needed): setting gate, view validation and tag format, market and pair rules.
 * Run with {@code --only stockmarket/sm_display_view}.
 */
public class DisplayViewLogicTestSuite extends TestSuite {

    private static StockMarketModBackend.ServerInstances backend;

    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        DisplayViewLogicTestSuite.backend = backend;
    }

    /** Records what the logic asks of the display. */
    static final class StubHost implements DisplayViewHost {
        ItemID market, pair;
        boolean autoScale;
        CompoundTag view;
        int views;

        @Override public ItemID market() { return market; }
        @Override public ItemID pair() { return pair; }
        @Override public boolean autoScale() { return autoScale; }
        @Override public CompoundTag view() { return view; }
        @Override public void applyMarket(ItemID m, ItemID p) { market = m; pair = p; view = null; }
        @Override public void applyAutoScale(boolean on) { autoScale = on; }
        @Override public void applyView(CompoundTag v) { view = v; views++; }
    }

    /** SM-447: a display without a block: keeps the frame the logic sends, like the block entity's server side. */
    private static final class StubDrawingHost implements DrawingHost {
        final DisplayDrawing drawing = new DisplayDrawing(ComputerCraftSupport.DISPLAY_LIMITS);
        DrawFrame sent;

        @Override public net.minecraft.world.level.block.entity.BlockEntity blockEntity() { return null; } // not used by the logic
        @Override public net.minecraft.core.BlockPos displayPos() { return new net.minecraft.core.BlockPos(1, 2, 3); }
        @Override public DisplayDrawing drawing() { return drawing; }
        @Override public int[] canvasSize() { return new int[]{512, 256}; }
        @Override public void sendFrame(DrawFrame frame) { sent = frame; }
        boolean placeholder = true;
        @Override public boolean isPlaceholderEnabled() { return placeholder; }
        @Override public void setPlaceholderEnabled(boolean enabled) { placeholder = enabled; }
        @Override public void applyFrame(DrawFrame frame) { drawing.setShown(frame); }
    }

    private final TestFixture fixture = new TestFixture("DisplayView");
    private boolean settingBefore;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.DISPLAY_VIEW;
    }

    @Override
    public void registerTests() {
        addTest("ownerless_display_accepts_calls", () -> guard(this::ownerlessAccepts));
        addTest("get_id", () -> guard(this::getId));
        addTest("setting_off_refuses", () -> guard(this::settingOff));
        addTest("set_view_tag_and_validation", () -> guard(this::viewTag));
        addTest("set_view_keeps_timeframe", () -> guard(this::keepsTimeframe));
        addTest("set_view_refuses_extreme_values", () -> guard(this::extremeViews)); // SM-539
        addTest("market_and_pair_rules", () -> guard(this::marketRules));
        addTest("index_key_roundtrip", () -> guard(this::indexKeyRoundtrip)); // SM-500
        addTest("auto_scale_and_get_view", () -> guard(this::autoScaleAndGetView));
        addTest("draw_render_stores_frame", () -> guard(this::drawRenderStoresFrame));
        addTest("shown_frame_nbt_round_trip", () -> guard(this::frameNbtRoundTrip));
    }

    @Override
    public void setup() {
        if (backend == null)
            throw new RuntimeException("DisplayViewLogicTestSuite requires backend to be set");
        fixture.setBackend(backend);
        settingBefore = backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
    }

    @Override
    public void teardown() {
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(settingBefore);
        fixture.cleanup();
    }

    private interface Body { TestResult run() throws Exception; }

    private TestResult guard(Body body) {
        try {
            return body.run();
        } catch (Exception e) {
            return fail("Exception: " + e);
        }
    }

    private static Object[] await(CompletableFuture<Object[]> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static boolean isError(Object[] result, String text) {
        return result.length == 2 && result[0] == null && text.equals(result[1]);
    }

    /** SM-447: a display has no owner, so view calls and drawing calls work without one. */
    private TestResult ownerlessAccepts() throws Exception {
        StubHost host = new StubHost();
        DisplayViewLogic logic = new DisplayViewLogic(host);
        if (!ok(await(logic.setAutoScale(true))) || !host.autoScale)
            return fail("setAutoScale refused on an ownerless display");
        if (!ok(await(logic.setView(10, 0, 1, 2, null))) || host.views != 1)
            return fail("setView refused on an ownerless display");
        StubDrawingHost draw = new StubDrawingHost();
        DrawingLogic dl = new DrawingLogic(draw);
        if (!drawSome(dl) || !ok(dl.render()) || draw.sent == null)
            return fail("drawing refused on an ownerless display");
        return pass("view and drawing calls work without an owner");
    }

    private TestResult getId() {
        DrawingLogic logic = new DrawingLogic(new StubDrawingHost());
        Object[] r = logic.getId();
        return "1,2,3".equals(logic.id()) && r.length == 1 && "1,2,3".equals(r[0]) ? pass("getId and id() return the host's display position")
                : fail("getId: " + java.util.Arrays.toString(r));
    }

    private TestResult settingOff() throws Exception {
        StubHost host = new StubHost();
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(false);
        Object[] r = await(new DisplayViewLogic(host).setAutoScale(true));
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        return isError(r, "disabled on this server") && !host.autoScale ? pass("refused while the setting is off") : fail("expected nil, disabled on this server");
    }

    private TestResult viewTag() throws Exception {
        StubHost host = new StubHost();
        DisplayViewLogic logic = new DisplayViewLogic(host);
        Object[] ok = await(logic.setView(20, 3, 10, 30, 60000L));
        CompoundTag t = host.view;
        if (ok.length != 1 || t == null)
            return fail("valid view refused");
        if (NbtCompat.getDouble(t, "viewW") != 20 || NbtCompat.getDouble(t, "viewX") != 23 || NbtCompat.getDouble(t, "viewY") != 10
                || NbtCompat.getDouble(t, "viewH") != 20 || NbtCompat.getDouble(t, "zoom") != 20 || NbtCompat.getLong(t, "candleDeltaMs") != 60000L)
            return fail("wrong tag: " + t);
        String[] bad = {"candles must be at least 5", "back must be 0 or more", "price range must be 0 <= minPrice < maxPrice", "timeframe must be positive"};
        Object[][] refused = {await(logic.setView(4, 0, 1, 2, null)), await(logic.setView(10, -1, 1, 2, null)),
                await(logic.setView(10, 0, 2, 2, null)), await(logic.setView(10, 0, 1, 2, 0L))};
        for (int i = 0; i < bad.length; i++)
            if (!isError(refused[i], bad[i]))
                return fail("case " + i + " not refused with: " + bad[i]);
        if (host.views != 1)
            return fail("a refused view was applied");
        // SM-527: an item price is never below zero, an index price can be
        if (!isError(await(logic.setView(10, 0, -5, 5, null)), "price range must be 0 <= minPrice < maxPrice"))
            return fail("negative price accepted for an item market");
        host.market = net.kroia.stockmarket.investment.IndexTrading.key(1);
        if (!ok(await(logic.setView(10, 0, -5, 5, null))) || NbtCompat.getDouble(host.view, "viewY") != -5)
            return fail("negative price refused for an index");
        return pass("tag format, refusals and negative index prices ok");
    }

    /** SM-539: numbers that froze the game of every player near the display are refused with a Lua error. */
    private TestResult extremeViews() throws Exception {
        StubHost host = new StubHost();
        host.market = net.kroia.stockmarket.investment.IndexTrading.key(1); // an index may use negative prices
        DisplayViewLogic logic = new DisplayViewLogic(host);
        double inf = Double.POSITIVE_INFINITY, nan = Double.NaN;
        double[][] bad = {{10, 0, 1e18, 1e18 + 128}, {10, 0, -1e18, 0}, {10, 0, 0, 1e18}, {1e18, 0, 1, 2},
                {10, 1e18, 1, 2}, {10, 0, 1, 1 + 1e-9}, {nan, 0, 1, 2}, {inf, 0, 1, 2}, {-10, 0, 1, 2}, {0, 0, 1, 2},
                {10, nan, 1, 2}, {10, inf, 1, 2}, {10, 0, nan, 2}, {10, 0, 1, nan}, {10, 0, -inf, 2}, {10, 0, 1, inf},
                {10, 0, 2, 1}};
        for (double[] v : bad) {
            Object[] r = await(logic.setView(v[0], v[1], v[2], v[3], null));
            if (r.length != 2 || r[0] != null || host.views != 0)
                return fail("accepted: " + java.util.Arrays.toString(v));
        }
        if (!isError(await(logic.setView(10, 0, 1e18, 1e18 + 128, null)), "view out of range"))
            return fail("expected nil, view out of range");
        if (!ok(await(logic.setView(10, 0, 0.001, 0.0011, null))) || Math.abs(NbtCompat.getDouble(host.view, "viewH") - 1e-4) > 1e-12)
            return fail("small range of an item/item rate refused");
        return ok(await(logic.setView(10, 0, 1, 2, null))) && host.views == 2
                ? pass("extreme views refused, a normal one still applies") : fail("normal view refused afterwards");
    }

    private TestResult keepsTimeframe() throws Exception {
        StubHost host = new StubHost();
        DisplayViewLogic logic = new DisplayViewLogic(host);
        await(logic.setView(20, 0, 1, 2, 120000L));
        await(logic.setView(30, 0, 1, 2, null));
        return NbtCompat.getLong(host.view, "candleDeltaMs") == 120000L && NbtCompat.getDouble(host.view, "viewW") == 30
                ? pass("a view without timeframe keeps the stored one") : fail("timeframe lost: " + host.view);
    }

    private TestResult marketRules() throws Exception {
        StubHost host = new StubHost();
        DisplayViewLogic logic = new DisplayViewLogic(host);
        if (!isError(await(logic.setMarket("money")), "no market for money"))
            return fail("money accepted as a market");
        if (!isError(await(logic.setMarket("minecraft:no_such_item_447")), "unknown item minecraft:no_such_item_447"))
            return fail("unknown item not refused");
        ItemID a = fixture.createMarket("a").getItemID();
        ItemID b = fixture.createMarket("b").getItemID();
        // scratch markets are paper + marker component: a name resolves to plain paper, so address them by ItemID number like Lua does
        Object[] r = await(logic.setMarket((double) a.getShort()));
        if (r.length != 1 || host.market == null || host.market.getShort() != a.getShort())
            return fail("setMarket did not reach the display: " + java.util.Arrays.toString(r) + " market=" + host.market + " pair=" + host.pair);
        // SM-488: setPair(item, pairItem) sets both on a fresh display in one call
        StubHost fresh = new StubHost();
        DisplayViewLogic freshLogic = new DisplayViewLogic(fresh);
        r = await(freshLogic.setPair((double) a.getShort(), (double) b.getShort()));
        if (r.length != 1 || fresh.market == null || fresh.market.getShort() != a.getShort() || fresh.pair == null || fresh.pair.getShort() != b.getShort())
            return fail("setPair did not set both: " + java.util.Arrays.toString(r) + " market=" + fresh.market + " pair=" + fresh.pair);
        // refused calls change nothing (unknown item, money, same item twice)
        StubHost untouched = new StubHost();
        DisplayViewLogic untouchedLogic = new DisplayViewLogic(untouched);
        if (!isError(await(untouchedLogic.setPair((double) a.getShort(), "minecraft:no_such_item_488")), "unknown item minecraft:no_such_item_488")
                || !isError(await(untouchedLogic.setPair((double) a.getShort(), "money")), "no market for money")
                || !isError(await(untouchedLogic.setPair((double) a.getShort(), (double) a.getShort())), "pair item must differ from the market item"))
            return fail("setPair refusals wrong");
        if (untouched.market != null || untouched.pair != null)
            return fail("a refused setPair changed the display: market=" + untouched.market + " pair=" + untouched.pair);
        r = await(logic.setPair((double) a.getShort(), (double) b.getShort()));
        if (r.length != 1 || host.pair == null || host.pair.getShort() != b.getShort())
            return fail("setPair did not reach the display: " + java.util.Arrays.toString(r) + " market=" + host.market + " pair=" + host.pair);
        r = await(logic.setMarket((double) b.getShort()));
        if (r.length != 1 || host.pair == null || host.pair.getShort() != b.getShort())
            return fail("setMarket dropped the pair: " + java.util.Arrays.toString(r) + " market=" + host.market + " pair=" + host.pair);
        await(logic.clearPair());
        return host.pair == null && host.market != null ? pass("market and pair rules ok") : fail("clearPair left the pair");
    }

    /** SM-500: an index key survives the stored short (NBT/packet form), and getMarket reports it as "index". */
    @SuppressWarnings("unchecked")
    private TestResult indexKeyRoundtrip() throws Exception {
        ItemID key = net.kroia.stockmarket.investment.IndexTrading.key(7);
        ItemID back = net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity.idFromShort(key.getShort());
        if (back.getShort() != key.getShort() || !net.kroia.stockmarket.investment.IndexTrading.isIndexKey(back))
            return fail("index key lost in the short round trip: " + back.getShort());
        StubHost host = new StubHost();
        host.market = key;
        Map<String, Object> row = (Map<String, Object>) await(new DisplayViewLogic(host).getMarket())[0];
        return Integer.valueOf(7).equals(row.get("index")) && !row.containsKey("item")
                ? pass("index key round trip and getMarket index") : fail("getMarket row: " + row);
    }

    @SuppressWarnings("unchecked")
    private TestResult autoScaleAndGetView() throws Exception {
        StubHost host = new StubHost();
        DisplayViewLogic logic = new DisplayViewLogic(host);
        if (await(logic.getView()).length != 0)
            return fail("getView without a stored view should return nothing");
        await(logic.setAutoScale(true));
        await(logic.setView(12, 2, 5, 9, 60000L));
        Map<String, Object> v = (Map<String, Object>) await(logic.getView())[0];
        boolean same = (double) v.get("candles") == 12 && (double) v.get("back") == 2 && (double) v.get("minPrice") == 5
                && (double) v.get("maxPrice") == 9 && (long) v.get("timeframeMs") == 60000L && Boolean.TRUE.equals(v.get("autoScale"));
        return same ? pass("getView returns what setView stored") : fail("getView: " + v);
    }

    private static boolean ok(Object[] r) {
        return r.length == 1 && Boolean.TRUE.equals(r[0]);
    }

    /** Draws a line, a chart-space rect and a text through the logic and renders. */
    private static boolean drawSome(DrawingLogic logic) {
        return ok(logic.drawLine(0, 0, 100, 50, 0xFF0000, null)) && ok(logic.drawRect(10, 10, 20, 20, 0x00FF00, true, "chart"))
                && ok(logic.drawText(5, 5, "hi", 0xFFFFFF, null));
    }

    private TestResult drawRenderStoresFrame() {
        StubDrawingHost host = new StubDrawingHost();
        DrawingLogic logic = new DrawingLogic(host);
        Object[] size = logic.getCanvasSize();
        if (size.length != 2 || (int) size[0] != 512 || (int) size[1] != 256)
            return fail("getCanvasSize: " + java.util.Arrays.toString(size));
        if (!drawSome(logic) || host.drawing.pendingCount() != 3)
            return fail("draw calls not collected, pending " + host.drawing.pendingCount());
        if (!host.drawing.shown().isEmpty())
            return fail("a frame was shown before render()");
        if (!ok(logic.render()))
            return fail("render refused");
        return !host.drawing.shown().isEmpty() && host.drawing.shown().calls().size() == 3 && host.drawing.pendingCount() == 0 && host.sent == host.drawing.shown()
                ? pass("render shows and sends the 3 collected calls and clears the pending list") : fail("frame not stored: " + host.drawing.shown());
    }

    private TestResult frameNbtRoundTrip() {
        StubDrawingHost host = new StubDrawingHost();
        DrawingLogic logic = new DrawingLogic(host);
        drawSome(logic);
        logic.render();
        CompoundTag tag = new CompoundTag();
        host.drawing.shown().save(tag);
        DrawFrame loaded = DrawFrame.load(tag);
        StubDrawingHost other = new StubDrawingHost();
        boolean changed = other.drawing.setShown(loaded);
        return changed && loaded.equals(host.drawing.shown()) && DrawFrame.fromBytes(host.drawing.shown().toBytes()).equals(loaded)
                ? pass("shown frame survives NBT and the network codec") : fail("round trip differs: " + loaded);
    }
}
