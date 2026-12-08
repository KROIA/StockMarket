package net.kroia.stockmarket.testing.tests;

import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

/** SM-433: offline tests of the investment margin math ({@link InvestmentMath}). Scale factor 100. */
public class InvestmentMathTestSuite extends TestSuite
{
    private static final long SF = 100;

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INVESTMENT_MATH; }

    @Override
    public boolean needsGame() { return false; }

    @Override
    public void registerTests()
    {
        addTest("unrealized_longAndShort", this::test_unrealized);
        addTest("requiredMargin_roundsUp", this::test_requiredMargin);
        addTest("available_minOfBalanceAndEquity", this::test_available);
        addTest("lossFraction_emptyPool", this::test_lossFraction);
        addTest("liquidationPrice_longAndShort", this::test_liquidationPrice);
        addTest("applyFill_addAverages", this::test_applyFill_add);
        addTest("applyFill_reduceRealizes", this::test_applyFill_reduce);
        addTest("applyFill_shortCloseRealizes", this::test_applyFill_short);
        addTest("mulDiv_saturates", this::test_mulDiv);
        addTest("liquidationPrice_cross", this::test_liquidationPriceCross);
        addTest("entryReserve_roundsUp", this::test_entryReserve);
        addTest("stopLoss_validRange", this::test_stopLossValid);
        addTest("stopLoss_triggered", this::test_stopLossTriggered);
        addTest("takeProfits_trimNewestFirst", this::test_trimToTotal);
    }

    private TestResult test_unrealized()
    {
        // 10 items (raw 1000) bought for 1000 (raw 100000) = entry price 100; price 120 (raw 12000).
        long lng = InvestmentMath.unrealized(1000, 100000, 12000, SF);
        long sht = InvestmentMath.unrealized(-1000, 100000, 12000, SF);
        if (lng != 20000 || sht != -20000) return fail("expected +20000 / -20000, got " + lng + " / " + sht);
        if (InvestmentMath.unrealized(0, 0, 12000, SF) != 0) return fail("flat must be 0");
        return pass("long gains and short loses the same on a rise");
    }

    private TestResult test_requiredMargin()
    {
        if (InvestmentMath.requiredMargin(1001, 10) != 101) return fail("1001 / 10 must round up to 101");
        if (InvestmentMath.requiredMargin(1000, 1) != 1000) return fail("1x margin = entry value");
        if (InvestmentMath.requiredMargin(0, 5) != 0) return fail("no position, no margin");
        return pass("entry value / leverage, rounded up");
    }

    private TestResult test_available()
    {
        // Balance 1000, required 200: profit → limited by balance (800); loss 300 → limited by equity (500).
        if (InvestmentMath.available(1000, 1100, 200) != 800) return fail("profit case");
        if (InvestmentMath.available(1000, 700, 200) != 500) return fail("loss case");
        if (InvestmentMath.available(1000, 100, 200) != 0) return fail("never below 0");
        if (InvestmentMath.maxOpenValue(500, 10) != 5000) return fail("available x leverage");
        return pass("min(balance - required, equity - required) >= 0");
    }

    private TestResult test_lossFraction()
    {
        if (Math.abs(InvestmentMath.lossFraction(-750, 1000) + 0.75) > 1e-9) return fail("-750 / 1000");
        if (InvestmentMath.lossFraction(0, 0) != 0) return fail("empty pool without loss is 0");
        if (InvestmentMath.lossFraction(-1, 0) != Double.NEGATIVE_INFINITY) return fail("a loss on an empty pool liquidates");
        return pass("unrealized / balance");
    }

    private TestResult test_liquidationPrice()
    {
        // Design example: balance 1000, position worth 10000 at entry 100 (100 items, raw 10000) → liquidated after 9.5 %.
        long longPrice = InvestmentMath.liquidationPrice(10000, 1000000, 100000, -0.95, SF);
        long shortPrice = InvestmentMath.liquidationPrice(-10000, 1000000, 100000, -0.95, SF);
        if (longPrice != 9050) return fail("long: expected raw 9050 (90.50), got " + longPrice);
        if (shortPrice != 10950) return fail("short: expected raw 10950 (109.50), got " + shortPrice);
        // Same balance with a position worth 2000 → 47.5 %.
        long small = InvestmentMath.liquidationPrice(2000, 200000, 100000, -0.95, SF);
        if (small != 5250) return fail("small long: expected raw 5250, got " + small);
        // Loss at the liquidation price is exactly -95 % of the balance.
        long loss = InvestmentMath.unrealized(10000, 1000000, longPrice, SF);
        if (loss != -95000) return fail("loss at the liquidation price should be -95000, got " + loss);
        return pass("liquidation prices match the design examples");
    }

    private TestResult test_applyFill_add()
    {
        InvestmentMath.Fill f = InvestmentMath.applyFill(1000, 100000, 1000, -120000);
        if (f.size() != 2000 || f.entryValue() != 220000 || f.realized() != 0) return fail("got " + f);
        InvestmentMath.Fill s = InvestmentMath.applyFill(0, 0, -500, 60000);
        if (s.size() != -500 || s.entryValue() != 60000) return fail("open short got " + s);
        return pass("adding sums entry values (average entry price)");
    }

    private TestResult test_applyFill_reduce()
    {
        // Long 20 items for 2200; sell 10 for 1500 → entry part 1100, realized +400.
        InvestmentMath.Fill f = InvestmentMath.applyFill(2000, 220000, -1000, 150000);
        if (f.size() != 1000 || f.entryValue() != 110000 || f.realized() != 40000) return fail("half: " + f);
        InvestmentMath.Fill c = InvestmentMath.applyFill(1000, 110000, -1000, 90000);
        if (c.size() != 0 || c.entryValue() != 0 || c.realized() != -20000) return fail("close: " + c);
        // Oversized fill (defensive): the rest opens the other way.
        InvestmentMath.Fill o = InvestmentMath.applyFill(1000, 100000, -1500, 150000);
        if (o.size() != -500 || o.entryValue() != 50000 || o.realized() != 0) return fail("flip: " + o);
        return pass("reducing realizes the reduced part");
    }

    private TestResult test_applyFill_short()
    {
        // Short 10 items for 1000; buy back for 800 → +200.
        InvestmentMath.Fill f = InvestmentMath.applyFill(-1000, 100000, 1000, -80000);
        if (f.size() != 0 || f.realized() != 20000) return fail("got " + f);
        return pass("short closed lower realizes a profit");
    }

    private TestResult test_liquidationPriceCross()
    {
        // Long 100 items at 100, main balance 1000, other cross positions -500: liquidated at -95 % = -950 → own loss -450.
        long p = InvestmentMath.liquidationPrice(10000, 1000000, 100000, -50000, -0.95, SF);
        if (p != 9550) return fail("expected raw 9550, got " + p);
        if (InvestmentMath.liquidationPrice(10000, 1000000, 100000, 0, -0.95, SF) != 9050) return fail("others 0 must equal the isolated price");
        return pass("cross liquidation price holds the other positions at their value");
    }

    private TestResult test_entryReserve()
    {
        // 10.01 items at 100 = 1001 (raw 100100) at 3x → 33366.67, rounded up.
        if (InvestmentMath.entryReserve(1001, 10000, 3, SF) != 33367) return fail("got " + InvestmentMath.entryReserve(1001, 10000, 3, SF));
        if (InvestmentMath.entryReserve(-1001, 10000, 3, SF) != 33367) return fail("a sell entry reserves the same");
        return pass("volume x limit price / leverage, rounded up");
    }

    private TestResult test_stopLossValid()
    {
        // Long: liquidation 9050, price 10000 → only (9050, 10000) exclusive.
        if (!InvestmentMath.stopLossValid(100, 9500, 9050, 10000)) return fail("long inside refused");
        if (InvestmentMath.stopLossValid(100, 9050, 9050, 10000)) return fail("long at the liquidation price allowed");
        if (InvestmentMath.stopLossValid(100, 10000, 9050, 10000)) return fail("long at the price allowed");
        if (InvestmentMath.stopLossValid(100, 10500, 9050, 10000)) return fail("long above the price allowed");
        // Short: price 10000, liquidation 10950.
        if (!InvestmentMath.stopLossValid(-100, 10500, 10950, 10000)) return fail("short inside refused");
        if (InvestmentMath.stopLossValid(-100, 9500, 10950, 10000)) return fail("short below the price allowed");
        if (InvestmentMath.stopLossValid(-100, 11000, 10950, 10000)) return fail("short beyond liquidation allowed");
        if (InvestmentMath.stopLossValid(0, 9500, 0, 10000)) return fail("flat allowed");
        return pass("stop loss strictly between liquidation and current price");
    }

    private TestResult test_stopLossTriggered()
    {
        if (!InvestmentMath.stopLossTriggered(100, 9500, 9500)) return fail("long at the stop");
        if (InvestmentMath.stopLossTriggered(100, 9500, 9501)) return fail("long above the stop");
        if (!InvestmentMath.stopLossTriggered(-100, 10500, 10600)) return fail("short above the stop");
        if (InvestmentMath.stopLossTriggered(-100, 10500, 10499)) return fail("short below the stop");
        if (InvestmentMath.stopLossTriggered(100, 0, 1)) return fail("0 means off");
        return pass("long triggers at or below, short at or above");
    }

    private TestResult test_trimToTotal()
    {
        long[] t = InvestmentMath.trimToTotal(new long[]{500, 300, 200}, 600);
        if (t[0] != 500 || t[1] != 100 || t[2] != 0) return fail("expected 500/100/0, got " + java.util.Arrays.toString(t));
        long[] same = InvestmentMath.trimToTotal(new long[]{500, 300}, 900);
        if (same[0] != 500 || same[1] != 300) return fail("within the size nothing changes");
        long[] none = InvestmentMath.trimToTotal(new long[]{500, 300}, 0);
        if (none[0] != 0 || none[1] != 0) return fail("flat cancels all");
        return pass("the newest take profits shrink first");
    }

    private TestResult test_mulDiv()
    {
        if (InvestmentMath.mulDiv(Long.MAX_VALUE, 10, 1) != Long.MAX_VALUE) return fail("must saturate");
        if (InvestmentMath.mulDiv(300, 7, 2) != 1050) return fail("plain");
        return pass("saturating a*b/c");
    }
}
