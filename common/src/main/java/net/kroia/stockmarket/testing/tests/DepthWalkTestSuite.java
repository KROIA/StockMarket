package net.kroia.stockmarket.testing.tests;

import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.DepthWalk;
import net.kroia.stockmarket.util.DepthWalk.Leg;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.List;

/** SM-460: offline tests of the pair depth walk ({@link DepthWalk}). */
public class DepthWalkTestSuite extends TestSuite
{
    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.DEPTH_WALK; }

    @Override
    public boolean needsGame() { return false; }

    @Override
    public void registerTests()
    {
        addTest("buy_risingRate_cumulative", this::test_buy);
        addTest("sell_fallingRate_cumulative", this::test_sell);
        addTest("payerRunsOut_stopsWalk", this::test_payerRunsOut);
    }

    // B asks: 10 units at price 10 (chunk 0, range 8..12 in 4 chunks -> chunk 1 = 9..10? use 1 chunk).
    private static Leg bAsks(double price, float vol) { return new Leg(1, true, price - 1, price + 1, new float[]{-vol}); }
    private static Leg aBids(double price, float vol) { return new Leg(1, false, price - 1, price + 1, new float[]{vol}); }
    private static Leg bBids(double price, float vol) { return new Leg(1, false, price - 1, price + 1, new float[]{vol}); }
    private static Leg aAsks(double price, float vol) { return new Leg(1, true, price - 1, price + 1, new float[]{-vol}); }

    /** B ask 10 x 10 = 100 money, A bid 5 x 40 = 200 money: all 10 B at rate 2. */
    private TestResult test_buy()
    {
        double[] r = DepthWalk.cumulativeByRate(List.of(bAsks(10, 10), aBids(5, 40)), 1, 3, 4); // bins of 0.5
        // rate 2 falls into bin 2 ([2,2.5)); cumulative holds from there on
        if (r[0] != 0 || r[1] != 0) return fail("bins below rate 2 must be empty: " + r[0] + " " + r[1]);
        if (Math.abs(r[2] - 10) > 1e-6 || Math.abs(r[3] - 10) > 1e-6) return fail("expected 10 from bin 2: " + r[2] + " " + r[3]);
        return pass("10 B at rate 2");
    }

    /** B bid 10 x 10, A ask 5 x 40: falling walk, cumulative counts from the high rate down. */
    private TestResult test_sell()
    {
        double[] r = DepthWalk.cumulativeByRate(List.of(bBids(10, 10), aAsks(5, 40)), 1, 3, 4);
        if (r[3] != 0) return fail("bin above rate 2 must be empty: " + r[3]);
        if (Math.abs(r[2] - 10) > 1e-6 || Math.abs(r[0] - 10) > 1e-6) return fail("expected 10 from bin 2 downwards: " + r[2] + " " + r[0]);
        return pass("10 B at rate 2, counted downwards");
    }

    /** B wants 100 money but A bids only cover 50 money (10 x 5): only 5 B fill. */
    private TestResult test_payerRunsOut()
    {
        double[] r = DepthWalk.cumulativeByRate(List.of(bAsks(10, 10), aBids(5, 10)), 1, 3, 4);
        if (Math.abs(r[3] - 5) > 1e-6) return fail("expected 5 B, got " + r[3]);
        return pass("payer limits the walk to 5 B");
    }
}
