package net.kroia.stockmarket.testing.tests;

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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * SM-447: the StockMarket display's Lua view control, tested through its plain logic class with a stub host (no CC:
 * Tweaked, no block needed): owner and setting gates, view validation and tag format, market and pair rules.
 * Run with {@code --only stockmarket/sm_display_view}.
 */
public class DisplayViewLogicTestSuite extends TestSuite {

    private static StockMarketModBackend.ServerInstances backend;

    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        DisplayViewLogicTestSuite.backend = backend;
    }

    /** Records what the logic asks of the display. */
    private static final class StubHost implements DisplayViewHost {
        UUID owner = UUID.randomUUID();
        ItemID market, pair;
        boolean autoScale;
        CompoundTag view;
        int views;

        @Override public UUID owner() { return owner; }
        @Override public ItemID market() { return market; }
        @Override public ItemID pair() { return pair; }
        @Override public boolean autoScale() { return autoScale; }
        @Override public CompoundTag view() { return view; }
        @Override public void applyMarket(ItemID m, ItemID p) { market = m; pair = p; view = null; }
        @Override public void applyAutoScale(boolean on) { autoScale = on; }
        @Override public void applyView(CompoundTag v) { view = v; views++; }
    }

    private final TestFixture fixture = new TestFixture("DisplayView");
    private boolean settingBefore;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.DISPLAY_VIEW;
    }

    @Override
    public void registerTests() {
        addTest("no_owner_answers_nil", () -> guard(this::noOwner));
        addTest("setting_off_refuses", () -> guard(this::settingOff));
        addTest("set_view_tag_and_validation", () -> guard(this::viewTag));
        addTest("set_view_keeps_timeframe", () -> guard(this::keepsTimeframe));
        addTest("market_and_pair_rules", () -> guard(this::marketRules));
        addTest("auto_scale_and_get_view", () -> guard(this::autoScaleAndGetView));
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

    private TestResult noOwner() throws Exception {
        StubHost host = new StubHost();
        host.owner = null;
        DisplayViewLogic logic = new DisplayViewLogic(host);
        Object[][] results = {await(logic.getMarket()), await(logic.setMarket("minecraft:stone")), await(logic.setPair("minecraft:stone")),
                await(logic.clearPair()), await(logic.setAutoScale(true)), await(logic.setView(10, 0, 1, 2, null)), await(logic.getView())};
        for (Object[] r : results)
            if (!isError(r, "no owner"))
                return fail("expected nil, \"no owner\"");
        return host.views == 0 && !host.autoScale ? pass("every method answers nil, no owner and changes nothing") : fail("a call changed the display");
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
        return host.views == 1 ? pass("tag format and the four refusals ok") : fail("a refused view was applied");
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
        if (!isError(await(logic.setPair("minecraft:stone")), "no market set"))
            return fail("pair without a market not refused");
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
        r = await(logic.setPair((double) b.getShort()));
        if (r.length != 1 || host.pair == null || host.pair.getShort() != b.getShort())
            return fail("setPair did not reach the display: " + java.util.Arrays.toString(r) + " market=" + host.market + " pair=" + host.pair);
        r = await(logic.setMarket((double) b.getShort()));
        if (r.length != 1 || host.pair == null || host.pair.getShort() != b.getShort())
            return fail("setMarket dropped the pair: " + java.util.Arrays.toString(r) + " market=" + host.market + " pair=" + host.pair);
        await(logic.clearPair());
        return host.pair == null && host.market != null ? pass("market and pair rules ok") : fail("clearPair left the pair");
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
}
