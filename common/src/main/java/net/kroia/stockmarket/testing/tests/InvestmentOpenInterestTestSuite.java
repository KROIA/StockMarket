package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentMath.OpenInterestPoint;
import net.kroia.stockmarket.networking.request.InvestmentOpenInterestRequest;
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
 * SM-450: the open-interest history of a market: a point per change (and none for an unchanged value), one point per
 * candle period (the last value wins), the thinning of old points, the positions of real accounts reaching the
 * history through the engine tick, and the permission of {@link InvestmentOpenInterestRequest}. Every test uses its own
 * market and deletes its rows in {@code finally}.
 */
public class InvestmentOpenInterestTestSuite extends TestSuite
{
    private static StockMarketModBackend.ServerInstances backend;

    /** Called by DevBootstrap on the master. */
    public static void setBackend(StockMarketModBackend.ServerInstances b) { backend = b; }

    private static final long PRICE = 10000;
    private static final long BANK_MONEY = 10_000_000;
    private static final long FAR = Long.MAX_VALUE / 4;

    private final TestFixture fixture = new TestFixture("investment_oi");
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
        addTest("openInterest_recordedOnChange_notWhenUnchanged", () -> run(this::test_onChange));
        addTest("openInterest_onePointPerPeriod_lastValueWins", () -> run(this::test_perPeriod));
        addTest("openInterest_oldPointsThinned", () -> run(this::test_thinning));
        addTest("openInterest_positionsReachHistoryThroughTick", () -> run(this::test_positions));
        addTest("openInterest_request_permission", () -> run(this::test_request));
    }

    @Override
    public void setup()
    {
        if (backend == null || backend.INVESTMENT_MANAGER == null)
            throw new RuntimeException("InvestmentOpenInterestTestSuite requires the master backend");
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

    // ── helpers ──────────────────────────────────────────────────────────────

    private ItemID newMarket(String name)
    {
        ServerMarket m = (ServerMarket) fixture.createMarket(name);
        manager.test_removeOpenInterest(m.getItemID()); // no rows of an earlier run
        return m.getItemID();
    }

    private List<OpenInterestPoint> history(ItemID id) throws Exception
    {
        return manager.openInterestHistory(id, 0, FAR).get(30, TimeUnit.SECONDS);
    }

    /** Start of a candle period a few hours ago: young enough that nothing is thinned. */
    private long periodStart()
    {
        long p = manager.openInterestPeriodMs();
        return Math.floorDiv(System.currentTimeMillis() - 3 * 3_600_000L, p) * p;
    }

    private static String show(List<OpenInterestPoint> l)
    {
        StringBuilder sb = new StringBuilder();
        for (OpenInterestPoint p : l) sb.append('(').append(p.openLong()).append(',').append(p.openShort()).append(')');
        return sb.toString();
    }

    // ── tests ────────────────────────────────────────────────────────────────

    private TestResult test_onChange() throws Exception
    {
        ItemID id = newMarket("oi_change");
        try {
            long p = manager.openInterestPeriodMs(), t = periodStart();
            manager.recordOpenInterest(id, 0, 0, t);             // nothing open, no row yet: nothing written
            manager.recordOpenInterest(id, 5, 0, t + p);         // opened
            manager.recordOpenInterest(id, 5, 0, t + 2 * p);     // unchanged
            manager.recordOpenInterest(id, 5, 2, t + 3 * p);     // short side changed
            manager.recordOpenInterest(id, 5, 2, t + 4 * p);     // unchanged
            manager.recordOpenInterest(id, 0, 0, t + 5 * p);     // fully closed: a zero row
            List<OpenInterestPoint> h = history(id);
            if (h.size() != 3) return fail("expected 3 points, got " + h.size() + " " + show(h));
            if (h.get(0).time() != t + p || h.get(0).openLong() != 5 || h.get(0).openShort() != 0) return fail("first point " + show(h));
            if (h.get(1).openLong() != 5 || h.get(1).openShort() != 2) return fail("second point " + show(h));
            if (h.get(2).openLong() != 0 || h.get(2).openShort() != 0) return fail("third point " + show(h));
            // the range query: the last point before the range starts the line
            List<OpenInterestPoint> part = manager.openInterestHistory(id, t + 3 * p, FAR).get(30, TimeUnit.SECONDS);
            if (part.size() != 3 || part.get(0).time() != t + p) return fail("range without the carried point " + show(part));
            return pass("a row only when the value changed; a zero row when the market was emptied; the range starts with the carried point");
        } finally {
            manager.test_removeOpenInterest(id);
        }
    }

    private TestResult test_perPeriod() throws Exception
    {
        ItemID id = newMarket("oi_period");
        try {
            long p = manager.openInterestPeriodMs(), t = periodStart();
            manager.recordOpenInterest(id, 1, 0, t);
            manager.recordOpenInterest(id, 2, 0, t + 1);
            manager.recordOpenInterest(id, 3, 1, t + p - 1);     // still the same period: the row is overwritten
            manager.recordOpenInterest(id, 4, 1, t + p);         // next period: a new row
            List<OpenInterestPoint> h = history(id);
            if (h.size() != 2) return fail("expected 2 points, got " + h.size() + " " + show(h));
            if (h.get(0).openLong() != 3 || h.get(0).openShort() != 1) return fail("the last value of the period did not win: " + show(h));
            if (h.get(1).openLong() != 4 || h.get(1).time() != t + p) return fail("second period " + show(h));
            return pass("changes inside one candle period overwrite its row (last value wins); the next period gets its own row");
        } finally {
            manager.test_removeOpenInterest(id);
        }
    }

    private TestResult test_thinning() throws Exception
    {
        ItemID id = newMarket("oi_thin");
        Long periodBefore = backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.get();
        try {
            backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.set(1000L);
            long bucket = 15 * 60_000L;
            long now = System.currentTimeMillis();
            long base = Math.floorDiv(now - 3 * 86_400_000L, bucket) * bucket; // start of a 15 minute bucket three days ago
            for (int k = 0; k < 10; k++) manager.recordOpenInterest(id, k + 1, 0, base + k * 1000L); // ten rows in that bucket
            manager.recordOpenInterest(id, 50, 0, now - 60_000L);                                    // a young row
            manager.recordOpenInterest(id, 51, 0, now - 30_000L);                                    // another one the same day
            if (history(id).size() != 12) return fail("setup rows: " + history(id).size());
            manager.test_thinOpenInterest(id, now);
            List<OpenInterestPoint> h = history(id);
            if (h.size() != 3) return fail("expected the newest row of the old bucket and the two young rows, got " + h.size() + " " + show(h));
            if (h.get(0).openLong() != 10) return fail("the newest row of the bucket was not kept: " + show(h));
            if (h.get(1).openLong() != 50 || h.get(2).openLong() != 51) return fail("a young row was thinned: " + show(h));
            // far in the future everything is older than a year: one row per day stays, nothing is dropped by age
            manager.test_thinOpenInterest(id, now + 400L * 86_400_000L);
            h = history(id);
            if (h.size() != 2) return fail("expected one row per day after a year, got " + h.size() + " " + show(h));
            if (h.get(0).openLong() != 10 || h.get(1).openLong() != 51) return fail("the newest row of each day was not kept: " + show(h));
            return pass("rows older than a day keep the newest per 15 minutes, young rows stay, rows older than a year stay as one per day");
        } finally {
            backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.set(periodBefore);
            manager.test_removeOpenInterest(id);
        }
    }

    private TestResult test_positions() throws Exception
    {
        ServerMarket m = (ServerMarket) fixture.createMarket("oi_positions");
        ItemID id = m.getItemID();
        manager.test_removeOpenInterest(id);
        m.test_setDefaultVolumeProviderFunction(p -> 50f / scale);
        m.test_setCurrentMarketPrice(PRICE);
        m.test_clearOrderbook();
        m.test_clearIncomingOrderBuffers();
        m.test_resetVirtualOrderBookVolume();
        int nr = -1;
        try {
            IServerBankAccount account = fixture.createBankAccount("trader");
            account.createBank(backend.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID(), BANK_MONEY);
            nr = account.getAccountNumber();
            if (manager.transfer(nr, InvestmentManager.TransferKind.BANK_TO_MAIN, null, 100_000, null) != Result.SUCCESS) return fail("deposit refused");
            if (manager.placeMarketOrder(nr, id, 2L * scale, false, 1, null) != Result.SUCCESS) return fail("order refused");
            for (int i = 0; i < 3; i++) { m.update(); manager.tick(); }
            long[] oi = manager.getOpenInterest(id);
            if (oi[0] != 2L * scale) return fail("open interest " + oi[0]);
            List<OpenInterestPoint> h = history(id);
            if (h.isEmpty() || h.get(h.size() - 1).openLong() != 2L * scale || h.get(h.size() - 1).openShort() != 0)
                return fail("the tick did not record the position: " + show(h));
            if (manager.placeMarketOrder(nr, id, -2L * scale, false, 1, null) != Result.SUCCESS) return fail("closing order refused");
            for (int i = 0; i < 3; i++) { m.update(); manager.tick(); }
            h = history(id);
            if (h.get(h.size() - 1).openLong() != 0 || h.size() > 2) return fail("closed position not recorded as zero: " + show(h));
            return pass("an opened and a closed position reach the history through the engine tick");
        } finally {
            m.test_clearOrderbook();
            m.test_clearIncomingOrderBuffers();
            if (nr >= 0) manager.test_removeAccount(nr);
            manager.test_removeOpenInterest(id);
        }
    }

    private TestResult test_request() throws Exception
    {
        ItemID id = newMarket("oi_request");
        java.util.UUID player = fixture.createUser("oi450");
        var markets = backend.MARKET_MANAGER.getSync();
        var request = new InvestmentOpenInterestRequest();
        var in = new InvestmentOpenInterestRequest.InputData(id, 0, FAR);
        try {
            long t = periodStart();
            manager.recordOpenInterest(id, 7, 3, t);
            var anon = request.handleOnMasterServer(in, "", null).get(30, TimeUnit.SECONDS);
            if (anon.success() || !anon.points().isEmpty()) return fail("no sender was served");
            markets.setStockmarketAdminMode(player, false);
            var plain = request.handleOnMasterServer(in, "", player).get(30, TimeUnit.SECONDS);
            if (plain.success() || !plain.points().isEmpty()) return fail("a non-admin was served");
            markets.setStockmarketAdminMode(player, true); // admin, but not an online operator: still refused
            var offline = request.handleOnMasterServer(in, "", player).get(30, TimeUnit.SECONDS);
            if (offline.success()) return fail("a player that is not an online operator was served");
            var slave = request.handleOnMasterServer(in, "untrusted_slave_450", player).get(30, TimeUnit.SECONDS);
            if (slave.success() || !slave.message().contains("not trusted")) return fail("an untrusted slave was served: " + slave.message());
            var data = InvestmentOpenInterestRequest.answer(in).get(30, TimeUnit.SECONDS);
            if (!data.success() || data.points().size() != 1 || data.points().get(0).openLong() != 7 || data.points().get(0).openShort() != 3)
                return fail("the answer holds the wrong points: " + show(data.points()));
            // the wire form round-trips
            var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), net.kroia.modutilities.UtilitiesPlatform.getServer().registryAccess());
            request.encodeOutput(buf, data);
            var back = request.decodeOutput(buf);
            if (!back.equals(data)) return fail("the answer changed on the wire");
            return pass("the request refuses no sender, non-admins, non-operators and untrusted slaves; the answer carries the points over the wire");
        } finally {
            markets.setStockmarketAdminMode(player, false);
            manager.test_removeOpenInterest(id);
        }
    }
}
