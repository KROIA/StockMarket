package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexWalk;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.List;

/**
 * SM-462: offline tests of the index walk ({@link IndexWalk}, design 17.1) and the pure rules of an index definition
 * ({@link IndexDefinition}). Scale factor 100, so one step (0.01 index units) is 1 raw index unit and a leg's raw
 * volume is {@code |quantity| × raw index units}.
 */
public class IndexWalkTestSuite extends TestSuite
{
    private static final long SF = 100;

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INDEX_WALK; }

    @Override
    public boolean needsGame() { return false; }

    @Override
    public void registerTests()
    {
        addTest("walk_singleLeg_crossesLevels", this::test_singleLeg);
        addTest("walk_twoLegs_lockstepAndLimitingLeg", this::test_twoLegs);
        addTest("walk_negativeLeg_usesOppositeSide", this::test_negativeLeg);
        addTest("walk_priceLimit_stopsBeforeCrossing", this::test_limit);
        addTest("walk_stepSpansLevels_slowPath", this::test_slowPath);
        addTest("walk_moneyBudget_capsGross", this::test_budget);
        addTest("walk_sell_usesBidsOfPositiveLegs", this::test_sell);
        addTest("walk_emptyBook_fillsNothing", this::test_empty);
        addTest("walk_priceCanBeNegative", this::test_negativePrice);
        addTest("walk_moneyRoundsLikeTheOrders", this::test_rounding); // SM-554
        addTest("walk_carriedFraction_doesNotPassTheLimit", this::test_limitWithFraction); // SM-554
        addTest("definition_shapeLimits", this::test_shape);
        addTest("definition_commonTradingHours", this::test_hours);
    }

    private static IndexWalk.Depth depth(long[] prices, long[] volumes) { return new IndexWalk.Depth(prices, volumes); }

    private TestResult test_singleLeg()
    {
        var d = depth(new long[]{1000, 1100}, new long[]{500, 500});
        var r = IndexWalk.walk(new int[]{1}, new IndexWalk.Depth[]{d}, true, null, 600, Long.MAX_VALUE, SF);
        if (r.units() != 600) return fail("units " + r.units());
        if (r.legVolume()[0] != 600) return fail("leg volume " + r.legVolume()[0]);
        if (r.legMoney()[0] != 5000 + 1100) return fail("money " + r.legMoney()[0]);
        if (r.averagePrice() != 1017) return fail("average " + r.averagePrice() + " expected 1017 (6100 x 100 / 600)");
        if (r.endPrice() != 1100) return fail("end price " + r.endPrice());
        return pass("one leg: both levels used, average and end price right");
    }

    private TestResult test_twoLegs()
    {
        var a = depth(new long[]{1000}, new long[]{1000});
        var b = depth(new long[]{500}, new long[]{600});
        var r = IndexWalk.walk(new int[]{1, 2}, new IndexWalk.Depth[]{a, b}, true, null, Long.MAX_VALUE, Long.MAX_VALUE, SF);
        if (r.units() != 300) return fail("units " + r.units() + " expected 300 (600 / 2)");
        if (r.limitingLeg() != 1) return fail("limiting leg " + r.limitingLeg());
        if (r.legVolume()[0] != 300 || r.legVolume()[1] != 600) return fail("leg volumes " + r.legVolume()[0] + "/" + r.legVolume()[1]);
        if (r.averagePrice() != 2000) return fail("average " + r.averagePrice() + " expected 1 x 1000 + 2 x 500");
        return pass("the leg that runs out limits the walk, volumes keep the quantities' proportion");
    }

    private TestResult test_negativeLeg()
    {
        var a = depth(new long[]{1000}, new long[]{1000});          // asks of A (bought)
        var b = depth(new long[]{400, 300}, new long[]{200, 1000});  // bids of B (sold: quantity -1)
        var r = IndexWalk.walk(new int[]{1, -1}, new IndexWalk.Depth[]{a, b}, true, null, 300, Long.MAX_VALUE, SF);
        if (r.units() != 300) return fail("units " + r.units());
        if (r.legMoney()[0] != 3000 || r.legMoney()[1] != 800 + 300) return fail("money " + r.legMoney()[0] + "/" + r.legMoney()[1]);
        if (r.averagePrice() != 633) return fail("average " + r.averagePrice() + " expected (3000 - 1100) x 100 / 300");
        if (r.endPrice() != 700) return fail("end price " + r.endPrice() + " (1000 - 300): the price rises as the bids fall");
        if (!IndexWalk.sideIsAsk(1, true) || IndexWalk.sideIsAsk(-1, true) || IndexWalk.sideIsAsk(1, false) || !IndexWalk.sideIsAsk(-1, false))
            return fail("sideIsAsk");
        return pass("a negative leg walks the bids when the index is bought; the marginal price still rises");
    }

    private TestResult test_limit()
    {
        var a = depth(new long[]{1000}, new long[]{1000});
        var b = depth(new long[]{400, 300}, new long[]{200, 1000});
        var r = IndexWalk.walk(new int[]{1, -1}, new IndexWalk.Depth[]{a, b}, true, 650L, Long.MAX_VALUE, Long.MAX_VALUE, SF);
        if (r.units() != 200) return fail("units " + r.units() + " expected 200: the second level costs 700 > 650");
        if (r.averagePrice() != 600) return fail("average " + r.averagePrice());
        return pass("the walk stops before the marginal price crosses the limit");
    }

    private TestResult test_slowPath()
    {
        // quantity 3: one step needs 3 raw, the first level only has 2
        var a = depth(new long[]{1000, 1100}, new long[]{2, 10});
        var r = IndexWalk.walk(new int[]{3}, new IndexWalk.Depth[]{a}, true, null, 2, Long.MAX_VALUE, SF);
        if (r.units() != 2) return fail("units " + r.units());
        if (r.legVolume()[0] != 6) return fail("volume " + r.legVolume()[0]);
        if (r.legMoney()[0] != 20 + 11 + 33) return fail("money " + r.legMoney()[0] + " expected 64");
        return pass("a step that spans two levels is priced across both");
    }

    private TestResult test_budget()
    {
        var a = depth(new long[]{1000}, new long[]{10000});
        var r = IndexWalk.walk(new int[]{1}, new IndexWalk.Depth[]{a}, true, null, Long.MAX_VALUE, 2500, SF);
        if (r.units() != 250 || r.legMoney()[0] != 2500) return fail("units " + r.units() + " money " + r.legMoney()[0]);
        return pass("the gross money budget caps the units");
    }

    private TestResult test_sell()
    {
        var a = depth(new long[]{1000, 900}, new long[]{100, 100});
        var b = depth(new long[]{500}, new long[]{1000});
        var r = IndexWalk.walk(new int[]{1, 1}, new IndexWalk.Depth[]{a, b}, false, null, 150, Long.MAX_VALUE, SF);
        if (r.units() != 150) return fail("units " + r.units());
        // A: 100 @ 1000 + 50 @ 900 = 1000 + 450; B: 150 @ 500 = 750; sold for 2200 over 150 units
        if (r.legMoney()[0] != 1450 || r.legMoney()[1] != 750) return fail("money " + r.legMoney()[0] + "/" + r.legMoney()[1]);
        if (r.averagePrice() != 1467) return fail("average " + r.averagePrice() + " expected 2200 x 100 / 150");
        var cut = IndexWalk.walk(new int[]{1, 1}, new IndexWalk.Depth[]{a, b}, false, 1450L, 150, Long.MAX_VALUE, SF);
        if (cut.units() != 100) return fail("a sell limit stops when the price falls below it: " + cut.units());
        return pass("selling walks the bids; a sell limit is a floor");
    }

    private TestResult test_empty()
    {
        var a = depth(new long[]{1000}, new long[]{1000});
        var none = depth(new long[0], new long[0]);
        var r = IndexWalk.walk(new int[]{1, 1}, new IndexWalk.Depth[]{a, none}, true, null, 100, Long.MAX_VALUE, SF);
        if (r.units() != 0 || r.limitingLeg() != 1) return fail("units " + r.units() + " limiting " + r.limitingLeg());
        return pass("an empty side of one leg empties the index side and names the leg");
    }

    private TestResult test_negativePrice()
    {
        var a = depth(new long[]{100}, new long[]{1000});
        var b = depth(new long[]{300}, new long[]{1000});
        var r = IndexWalk.walk(new int[]{1, -1}, new IndexWalk.Depth[]{a, b}, true, null, 100, Long.MAX_VALUE, SF);
        if (r.averagePrice() != -200 || r.endPrice() != -200) return fail("average " + r.averagePrice() + " end " + r.endPrice());
        return pass("an index price below zero is walked and reported with its sign");
    }

    // SM-554: 37 raw at 150 = 55.5: a bought leg pays 56, a sold leg brings 55
    private TestResult test_rounding()
    {
        var a = depth(new long[]{150}, new long[]{1000});
        var buy = IndexWalk.walk(new int[]{1}, new IndexWalk.Depth[]{a}, true, null, 37, Long.MAX_VALUE, SF);
        var sell = IndexWalk.walk(new int[]{1}, new IndexWalk.Depth[]{a}, false, null, 37, Long.MAX_VALUE, SF);
        if (buy.legMoney()[0] != 56 || sell.legMoney()[0] != 55) return fail("money " + buy.legMoney()[0] + "/" + sell.legMoney()[0]);
        return pass("the quote rounds like the execution");
    }

    // SM-554: the last step takes 0.01 at 1.01 and 0.01 at 1.50 = 2.51 > 2.10, although only 0.02 more is charged
    private TestResult test_limitWithFraction()
    {
        var a = depth(new long[]{101, 150}, new long[]{1003, 1000});
        var r = IndexWalk.walk(new int[]{2}, new IndexWalk.Depth[]{a}, true, 210L, Long.MAX_VALUE, Long.MAX_VALUE, SF);
        if (r.units() != 501 || r.legVolume()[0] != 1002 || r.legMoney()[0] != 1013)
            return fail("units " + r.units() + " volume " + r.legVolume()[0] + " money " + r.legMoney()[0]);
        return pass("a step over the limit is not taken");
    }

    private TestResult test_shape()
    {
        ItemID a = new ItemID((short) 11, null), b = new ItemID((short) 12, null);
        int[] lev = {1, 2, 5};
        var ok = List.of(new IndexDefinition.Leg(a, 1), new IndexDefinition.Leg(b, -2));
        if (IndexDefinition.checkShape("Metals", "", ok, lev) != IndexDefinition.Problem.OK) return fail("a valid shape was refused");
        if (IndexDefinition.checkShape(" ", "", ok, lev) != IndexDefinition.Problem.NAME_EMPTY) return fail("empty name");
        if (IndexDefinition.checkShape("x".repeat(33), "", ok, lev) != IndexDefinition.Problem.NAME_TOO_LONG) return fail("33 characters");
        if (IndexDefinition.checkShape("x".repeat(32), "", ok, lev) != IndexDefinition.Problem.OK) return fail("32 characters");
        if (IndexDefinition.checkShape("n", "", List.of(), lev) != IndexDefinition.Problem.NO_LEGS) return fail("no legs");
        if (IndexDefinition.checkShape("n", "", List.of(new IndexDefinition.Leg(a, 0)), lev) != IndexDefinition.Problem.QUANTITY_RANGE) return fail("quantity 0");
        if (IndexDefinition.checkShape("n", "", List.of(new IndexDefinition.Leg(a, 65)), lev) != IndexDefinition.Problem.QUANTITY_RANGE) return fail("quantity 65");
        if (IndexDefinition.checkShape("n", "", List.of(new IndexDefinition.Leg(a, -64), new IndexDefinition.Leg(b, 64)), lev) != IndexDefinition.Problem.OK) return fail("+-64");
        if (IndexDefinition.checkShape("n", "", List.of(new IndexDefinition.Leg(a, -1)), lev) != IndexDefinition.Problem.NO_POSITIVE_LEG) return fail("no positive leg");
        if (IndexDefinition.checkShape("n", "", List.of(new IndexDefinition.Leg(a, 1), new IndexDefinition.Leg(a, 2)), lev) != IndexDefinition.Problem.DUPLICATE_ITEM) return fail("same item twice");
        var many = new java.util.ArrayList<IndexDefinition.Leg>();
        for (int i = 1; i <= 11; i++) many.add(new IndexDefinition.Leg(new ItemID((short) i, null), 1));
        if (IndexDefinition.checkShape("n", "", many, lev) != IndexDefinition.Problem.TOO_MANY_LEGS) return fail("11 legs");
        if (IndexDefinition.checkShape("n", "", many.subList(0, 10), lev) != IndexDefinition.Problem.OK) return fail("10 legs");
        if (IndexDefinition.checkShape("n", "", ok, new int[]{2, 1}) != IndexDefinition.Problem.LEVERAGE_LIST) return fail("descending leverages");
        if (IndexDefinition.checkShape("n", "", ok, new int[]{0}) != IndexDefinition.Problem.LEVERAGE_LIST) return fail("leverage 0");
        if (!IndexDefinition.sameName(" Metals", "metals ")) return fail("names compare ignoring case and spaces");
        return pass("name, legs, quantities, leverage list and the unique-leg rule");
    }

    private TestResult test_hours()
    {
        // 08:00-20:00 and 18:00-06:00 (wraps) share 18:00-20:00 and 08:00... no: 08-20 vs 18-06 share 18:00-20:00
        if (!IndexDefinition.haveCommonHours(List.of(new int[]{480, 1200}, new int[]{1080, 360}))) return fail("18:00-20:00 is common");
        if (IndexDefinition.haveCommonHours(List.of(new int[]{480, 720}, new int[]{780, 1020}))) return fail("08-12 and 13-17 share nothing");
        if (!IndexDefinition.haveCommonHours(List.of(new int[]{0, 1440}, new int[]{480, 720}))) return fail("always open covers anything");
        return pass("windows, also over midnight, intersect or not");
    }
}
