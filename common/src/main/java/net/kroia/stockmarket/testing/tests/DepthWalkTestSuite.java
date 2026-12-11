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
        addTest("index_buy_limitingLeg", this::test_indexBuy);
        addTest("index_negativeLeg_usesOtherSide", this::test_indexNegativeLeg);
        addTest("index_negativePrice_binsBelowZero", this::test_indexNegativePrice);
        addTest("index_sell_fallingPrice", this::test_indexSell);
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

    /** One chunk around {@code price} holding {@code vol} on the asks (negative volume) or bids (positive) of a leg. */
    private static Leg idx(int quantity, double price, float vol, boolean askBook)
    {
        return new Leg(quantity, askBook, price - 1, price + 1, new float[]{askBook ? -vol : vol});
    }

    /** [+1 A, +1 B] bought: A asks 10 at 10, B asks 5 at 20. Marginal price 30, B runs out after 5 units. */
    private TestResult test_indexBuy()
    {
        DepthWalk.IndexResult r = DepthWalk.cumulativeByIndexPrice(List.of(idx(1, 10, 10, true), idx(1, 20, 5, true)), true, 25, 35, 2);
        if (r.cumulative()[0] != 0 || Math.abs(r.cumulative()[1] - 5) > 1e-6) return fail("expected [0, 5]: " + r.cumulative()[0] + " " + r.cumulative()[1]);
        if (r.limiting()[1] != 1) return fail("leg 1 (B) must limit, got " + r.limiting()[1]);
        return pass("5 units at 30, limited by B");
    }

    /** [+1 A, -1 C] bought: A asks 10 at 10, C bids 4 at 3 (the short leg sells into the bids). Price 7, 4 units. */
    private TestResult test_indexNegativeLeg()
    {
        DepthWalk.IndexResult r = DepthWalk.cumulativeByIndexPrice(List.of(idx(1, 10, 10, true), idx(-1, 3, 4, false)), true, 5, 9, 4);
        // price 7 lies in bin 2 ([7,8))
        if (Math.abs(r.cumulative()[2] - 4) > 1e-6 || Math.abs(r.cumulative()[3] - 4) > 1e-6) return fail("expected 4 from bin 2: " + java.util.Arrays.toString(r.cumulative()));
        if (r.limiting()[3] != 1) return fail("the short leg must limit, got " + r.limiting()[3]);
        return pass("4 units at 7 (C bids)");
    }

    /** [+1 A at 2, -1 C at 5] bought: price -3 (below zero). */
    private TestResult test_indexNegativePrice()
    {
        DepthWalk.IndexResult r = DepthWalk.cumulativeByIndexPrice(List.of(idx(1, 2, 3, true), idx(-1, 5, 10, false)), true, -5, 0, 5);
        // price -3 lies in bin 2 ([-3,-2))
        if (r.cumulative()[1] != 0 || Math.abs(r.cumulative()[2] - 3) > 1e-6) return fail("expected 3 from bin 2: " + java.util.Arrays.toString(r.cumulative()));
        return pass("3 units at -3");
    }

    /** [+1 A] sold into 10 bids at price 10: falling walk, counted from the high end down. */
    private TestResult test_indexSell()
    {
        DepthWalk.IndexResult r = DepthWalk.cumulativeByIndexPrice(List.of(idx(1, 10, 10, false)), false, 8, 12, 4);
        if (r.cumulative()[3] != 0 || Math.abs(r.cumulative()[2] - 10) > 1e-6 || Math.abs(r.cumulative()[0] - 10) > 1e-6)
            return fail("expected 10 from bin 2 downwards: " + java.util.Arrays.toString(r.cumulative()));
        return pass("10 units at 10, counted downwards");
    }
}
