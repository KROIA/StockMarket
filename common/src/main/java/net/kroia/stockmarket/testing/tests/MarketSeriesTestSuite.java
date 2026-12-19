package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.data.MarketSeriesStore.Point;
import net.kroia.stockmarket.networking.request.MarketSeriesRequest;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * SM-450: the per-market series store ({@code MarketSeriesStore}): a first point for a market without rows, a point
 * only on change, one point per candle period (the last value wins), no duplicate after a restart, the thinning of old
 * points (nothing dropped by age), the series fed by the engine (open interest, net flow, virtual bank result) and
 * the permission of {@link MarketSeriesRequest}. Every test uses its own market and deletes its rows in {@code finally}.
 */
public class MarketSeriesTestSuite extends TestSuite
{
    private static StockMarketModBackend.ServerInstances backend;

    /** Called by DevBootstrap on the master. */
    public static void setBackend(StockMarketModBackend.ServerInstances b) { backend = b; }

    private static final long PRICE = 10000;
    private static final long BANK_MONEY = 10_000_000;
    private static final long FAR = Long.MAX_VALUE / 4;

    private final TestFixture fixture = new TestFixture("market_series");
    private InvestmentManager manager;
    private int scale;
    private Boolean enabledBefore;
    private String leveragesBefore;
    private Long oiFactorBefore;

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INVESTMENT; }

    @Override
    public void registerTests()
    {
        addTest("series_firstPoint_forMarketWithoutRows_evenZero", () -> run(this::test_firstPoint));
        addTest("series_recordedOnChange_notWhenUnchanged", () -> run(this::test_onChange));
        addTest("series_onePointPerPeriod_lastValueWins", () -> run(this::test_perPeriod));
        addTest("series_noDuplicateAfterRestart", () -> run(this::test_restart));
        addTest("series_oldPointsThinned_neverDropped", () -> run(this::test_thinning));
        addTest("series_positionsReachOpenInterestThroughSampling", () -> run(this::test_positions));
        addTest("series_netFlow_andBankResult_recorded", () -> run(this::test_flowAndBank));
        addTest("series_request_permissionAndAnswer", () -> run(this::test_request));
    }

    @Override
    public void setup()
    {
        if (backend == null || backend.INVESTMENT_MANAGER == null)
            throw new RuntimeException("MarketSeriesTestSuite requires the master backend");
        fixture.setBackend(backend);
        manager = backend.INVESTMENT_MANAGER;
        scale = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        enabledBefore = backend.SERVER_SETTINGS.INVESTMENT.ENABLED.get();
        leveragesBefore = backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get();
        oiFactorBefore = backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.get();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
        backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set("1,2,3,5,10");
        backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(1000L);
    }

    @Override
    public void teardown()
    {
        fixture.cleanup();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(enabledBefore);
        backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set(leveragesBefore);
        backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(oiFactorBefore);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** A test body that may throw. */
    private interface Body { TestResult run() throws Exception; }

    private TestResult run(Body body)
    {
        try {
            return body.run();
        } catch (Exception e) {
            return fail("Exception: " + e);
        }
    }

    private ServerMarket newMarket(String name)
    {
        ServerMarket m = (ServerMarket) fixture.createMarket(name);
        manager.series().remove(m.getItemID()); // no rows of an earlier run
        return m;
    }

    private List<Point> history(String key, ItemID id) throws Exception
    {
        return manager.series().history(List.of(key), id, 0, FAR).get(30, TimeUnit.SECONDS).get(key);
    }

    /** Start of a candle period a few hours ago: young enough that nothing is thinned. */
    private long periodStart()
    {
        long p = manager.seriesPeriodMs();
        return Math.floorDiv(System.currentTimeMillis() - 3 * 3_600_000L, p) * p;
    }

    private static String show(List<Point> l)
    {
        StringBuilder sb = new StringBuilder();
        for (Point p : l) sb.append('(').append(p.value()).append('@').append(p.time()).append(')');
        return sb.toString();
    }

    private void record(String key, ItemID id, long value, long now)
    {
        manager.series().record(key, id, value, now, manager.seriesPeriodMs());
    }

    private static final String OI_LONG = InvestmentManager.SERIES_OI_LONG, OI_SHORT = InvestmentManager.SERIES_OI_SHORT,
            FLOW = InvestmentManager.SERIES_NET_FLOW, BANK = InvestmentManager.SERIES_BANK_RESULT;

    // ── tests ────────────────────────────────────────────────────────────────

    private TestResult test_firstPoint() throws Exception
    {
        ServerMarket m = newMarket("series_first");
        ItemID id = m.getItemID();
        try {
            manager.sampleSeries(System.currentTimeMillis()); // what the tick does for every market
            for (String key : List.of(OI_LONG, OI_SHORT, FLOW, BANK))
            {
                List<Point> h = history(key, id);
                if (h.size() != 1 || h.get(0).value() != 0) return fail(key + ": expected one point with 0, got " + show(h));
            }
            manager.sampleSeries(System.currentTimeMillis() + 1);
            if (history(OI_LONG, id).size() != 1) return fail("an unchanged value wrote a second point");
            return pass("a market without rows gets a first point (0) for every series; an unchanged value adds none");
        } finally {
            manager.series().remove(id);
        }
    }

    private TestResult test_onChange() throws Exception
    {
        ItemID id = newMarket("series_change").getItemID();
        try {
            long p = manager.seriesPeriodMs(), t = periodStart();
            record(OI_LONG, id, 0, t);          // first point, 0 is a value
            record(OI_LONG, id, 5, t + p);      // changed
            record(OI_LONG, id, 5, t + 2 * p);  // unchanged
            record(OI_LONG, id, 2, t + 3 * p);  // changed
            record(OI_LONG, id, 2, t + 4 * p);  // unchanged
            record(OI_LONG, id, 0, t + 5 * p);  // back to zero
            List<Point> h = history(OI_LONG, id);
            long[] expected = {0, 5, 2, 0};
            if (h.size() != expected.length) return fail("expected 4 points, got " + show(h));
            for (int i = 0; i < expected.length; i++) if (h.get(i).value() != expected[i]) return fail("point " + i + ": " + show(h));
            List<Point> part = manager.series().history(List.of(OI_LONG), id, t + 3 * p, FAR).get(30, TimeUnit.SECONDS).get(OI_LONG);
            if (part.size() != 3 || part.get(0).time() != t + p) return fail("range without the carried point " + show(part));
            return pass("the first point is written (also 0), then only changes; the range starts with the carried point");
        } finally {
            manager.series().remove(id);
        }
    }

    private TestResult test_perPeriod() throws Exception
    {
        ItemID id = newMarket("series_period").getItemID();
        try {
            long p = manager.seriesPeriodMs(), t = periodStart();
            record(OI_SHORT, id, 1, t);
            record(OI_SHORT, id, 2, t + 1);
            record(OI_SHORT, id, 3, t + p - 1);   // still the same period: the row is overwritten
            record(OI_SHORT, id, 4, t + p);       // next period: a new row
            List<Point> h = history(OI_SHORT, id);
            if (h.size() != 2) return fail("expected 2 points, got " + show(h));
            if (h.get(0).value() != 3) return fail("the last value of the period did not win: " + show(h));
            if (h.get(1).value() != 4 || h.get(1).time() != t + p) return fail("second period " + show(h));
            return pass("changes inside one candle period overwrite its row (last value wins); the next period gets its own row");
        } finally {
            manager.series().remove(id);
        }
    }

    private TestResult test_restart() throws Exception
    {
        ItemID id = newMarket("series_restart").getItemID();
        try {
            long now = System.currentTimeMillis();
            record(OI_LONG, id, 7, now - 3 * manager.seriesPeriodMs());
            if (history(OI_LONG, id).size() != 1) return fail("setup row missing");
            manager.series().forgetState(id);                    // as after a restart
            record(OI_LONG, id, 7, now);                         // starts the read of the stored row, writes nothing yet
            history(OI_LONG, id);                                // the read has run (the db-worker is FIFO)
            record(OI_LONG, id, 7, now);                         // same value as the stored row: no duplicate
            if (history(OI_LONG, id).size() != 1) return fail("a duplicate was written after the restart: " + show(history(OI_LONG, id)));
            record(OI_LONG, id, 8, now);                         // a real change is written
            if (history(OI_LONG, id).size() != 2) return fail("a change after the restart was not written");
            return pass("after a restart the stored last row is read once, so an unchanged value writes no duplicate");
        } finally {
            manager.series().remove(id);
        }
    }

    private TestResult test_thinning() throws Exception
    {
        ItemID id = newMarket("series_thin").getItemID();
        Long periodBefore = backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.get();
        try {
            backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.set(1000L);
            long bucket = 15 * 60_000L;
            // noon UTC of the previous day: the "same day" rows below never straddle midnight, whatever the real time is
            long now = Math.floorDiv(System.currentTimeMillis(), 86_400_000L) * 86_400_000L - 12 * 3_600_000L;
            long base = Math.floorDiv(now - 3 * 86_400_000L, bucket) * bucket; // start of a 15 minute bucket three days ago
            for (int k = 0; k < 10; k++) record(OI_LONG, id, k + 1, base + k * 1000L); // ten rows in that bucket
            record(OI_LONG, id, 50, now - 60_000L);                                    // a young row
            record(OI_LONG, id, 51, now - 30_000L);                                    // another one the same day
            if (history(OI_LONG, id).size() != 12) return fail("setup rows: " + history(OI_LONG, id).size());
            manager.series().thin(id, now);
            List<Point> h = history(OI_LONG, id);
            if (h.size() != 3) return fail("expected the newest row of the old bucket and the two young rows, got " + show(h));
            if (h.get(0).value() != 10 || h.get(1).value() != 50 || h.get(2).value() != 51) return fail("wrong rows kept: " + show(h));
            // far in the future everything is older than a year: one row per day stays, nothing is dropped by age
            manager.series().thin(id, now + 400L * 86_400_000L);
            h = history(OI_LONG, id);
            if (h.size() != 2) return fail("expected one row per day after a year, got " + show(h));
            if (h.get(0).value() != 10 || h.get(1).value() != 51) return fail("the newest row of each day was not kept: " + show(h));
            return pass("rows older than a day keep the newest per 15 minutes, young rows stay, rows older than a year stay as one per day");
        } finally {
            backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.set(periodBefore);
            manager.series().remove(id);
        }
    }

    /** Opens a position on the market, steps the engine and returns the account number. */
    private int openPosition(ServerMarket m, long size)
    {
        m.test_setDefaultVolumeProviderFunction(p -> 50f / scale);
        m.test_setCurrentMarketPrice(PRICE);
        m.test_clearOrderbook();
        m.test_clearIncomingOrderBuffers();
        m.test_resetVirtualOrderBookVolume();
        IServerBankAccount account = fixture.createBankAccount("trader");
        account.createBank(backend.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID(), BANK_MONEY);
        int nr = account.getAccountNumber();
        if (manager.transfer(nr, InvestmentManager.TransferKind.BANK_TO_MAIN, null, 100_000, null) != Result.SUCCESS)
            throw new IllegalStateException("deposit refused");
        if (manager.placeMarketOrder(nr, m.getItemID(), size, false, 1, null) != Result.SUCCESS)
            throw new IllegalStateException("order refused");
        step(m, 3);
        return nr;
    }

    private void step(ServerMarket m, int times)
    {
        for (int i = 0; i < times; i++) { m.update(); manager.tick(); }
    }

    private TestResult test_positions() throws Exception
    {
        ServerMarket m = newMarket("series_positions");
        ItemID id = m.getItemID();
        int nr = -1;
        try {
            nr = openPosition(m, 2L * scale);
            manager.sampleSeries(List.of(id), System.currentTimeMillis());
            List<Point> lng = history(OI_LONG, id);
            if (lng.isEmpty() || lng.get(lng.size() - 1).value() != 2L * scale) return fail("long open interest not recorded: " + show(lng));
            List<Point> sht = history(OI_SHORT, id);
            if (sht.isEmpty() || sht.get(sht.size() - 1).value() != 0) return fail("short open interest not recorded: " + show(sht));
            if (manager.placeMarketOrder(nr, id, -2L * scale, false, 1, null) != Result.SUCCESS) return fail("closing order refused");
            step(m, 3);
            manager.sampleSeries(List.of(id), System.currentTimeMillis());
            lng = history(OI_LONG, id);
            if (lng.get(lng.size() - 1).value() != 0) return fail("closed position not recorded as zero: " + show(lng));
            return pass("an opened and a closed position reach the long and short open-interest series");
        } finally {
            m.test_clearOrderbook();
            m.test_clearIncomingOrderBuffers();
            if (nr >= 0) manager.test_removeAccount(nr);
            manager.series().remove(id);
        }
    }

    private TestResult test_flowAndBank() throws Exception
    {
        ServerMarket m = newMarket("series_flow");
        ItemID id = m.getItemID();
        int nr = -1;
        long flowBefore = m.getNetPlayerItemFlow();
        try {
            long t = periodStart();
            m.setNetPlayerItemFlow(0);
            manager.sampleSeries(List.of(id), t);
            m.setNetPlayerItemFlow(-3L * scale);
            manager.sampleSeries(List.of(id), t + manager.seriesPeriodMs());
            List<Point> flow = history(FLOW, id);
            if (flow.size() != 2 || flow.get(0).value() != 0 || flow.get(1).value() != -3L * scale) return fail("net flow series: " + show(flow));
            // a player win moves the virtual bank result
            nr = openPosition(m, 2L * scale);
            m.test_setCurrentMarketPrice(PRICE * 2);
            if (manager.placeMarketOrder(nr, id, -2L * scale, false, 1, null) != Result.SUCCESS) return fail("closing order refused");
            step(m, 3);
            long live = manager.getVirtualBankResult(id);
            manager.sampleSeries(List.of(id), t + 2 * manager.seriesPeriodMs());
            List<Point> bank = history(BANK, id);
            if (bank.isEmpty() || bank.get(bank.size() - 1).value() != live) return fail("bank result series " + show(bank) + " vs live " + live);
            return pass("the net flow and the virtual bank result are recorded as series, on change");
        } finally {
            m.setNetPlayerItemFlow(flowBefore);
            m.test_clearOrderbook();
            m.test_clearIncomingOrderBuffers();
            if (nr >= 0) manager.test_removeAccount(nr);
            manager.series().remove(id);
        }
    }

    private TestResult test_request() throws Exception
    {
        ItemID id = newMarket("series_request").getItemID();
        java.util.UUID player = fixture.createUser("oi450");
        var markets = backend.MARKET_MANAGER.getSync();
        var request = new MarketSeriesRequest();
        var in = new MarketSeriesRequest.InputData(id, List.of(OI_LONG, OI_SHORT, "no_such_series"), 0, FAR);
        try {
            long t = periodStart();
            record(OI_LONG, id, 7, t);
            record(OI_SHORT, id, 3, t);
            var anon = request.handleOnMasterServer(in, "", null).get(30, TimeUnit.SECONDS);
            if (anon.success() || !anon.series().isEmpty()) return fail("no sender was served");
            markets.setStockmarketAdminMode(player, false);
            var plain = request.handleOnMasterServer(in, "", player).get(30, TimeUnit.SECONDS);
            if (plain.success() || !plain.series().isEmpty()) return fail("a non-admin was served");
            markets.setStockmarketAdminMode(player, true); // admin, but not an online operator: still refused
            var offline = request.handleOnMasterServer(in, "", player).get(30, TimeUnit.SECONDS);
            if (offline.success()) return fail("a player that is not an online operator was served");
            var slave = request.handleOnMasterServer(in, "untrusted_slave_450", player).get(30, TimeUnit.SECONDS);
            if (slave.success() || !slave.message().contains("not trusted")) return fail("an untrusted slave was served: " + slave.message());
            var data = MarketSeriesRequest.answer(in).get(30, TimeUnit.SECONDS);
            if (!data.success() || data.series().size() != 2 || data.series().containsKey("no_such_series"))
                return fail("the answer holds the wrong series: " + data.series().keySet());
            if (data.series().get(OI_LONG).get(0).value() != 7 || data.series().get(OI_SHORT).get(0).value() != 3)
                return fail("the answer holds the wrong points");
            // the wire form round-trips
            var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), net.kroia.modutilities.UtilitiesPlatform.getServer().registryAccess());
            request.encodeOutput(buf, data);
            var back = request.decodeOutput(buf);
            if (!back.equals(data)) return fail("the answer changed on the wire");
            return pass("the request refuses no sender, non-admins, non-operators and untrusted slaves; the answer carries the asked series over the wire");
        } finally {
            markets.setStockmarketAdminMode(player, false);
            manager.series().remove(id);
        }
    }
}
