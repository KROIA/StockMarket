package net.kroia.stockmarket.investment;

import net.kroia.stockmarket.stockmarket.market.core.MatchingEngine;

/**
 * SM-462: the walk of an index (design section 17.1). Pure arithmetic, no game state, so it is tested offline.
 * <p>
 * One function serves execution, the buying cap and (later) the depth display. It walks the books of all legs in
 * lockstep in steps of 0.01 index units. A positive leg uses the side the direction takes (buy the index: the leg's
 * asks), a negative leg the opposite side (buy the index: the leg's bids). The marginal index price of a step is
 * {@code Σ quantity × marginal leg price}; it only rises on the buy side and only falls on the sell side, also with
 * negative legs, so the walk is well defined. It stops when a leg runs out, the price limit is crossed, the money
 * budget is used up or the maximum is reached.
 * <p>
 * Units: index volumes are raw ({@code 1 index unit = scaleFactor raw}); a step is {@code scaleFactor / 100} raw
 * (at least 1). A leg's raw volume is {@code |quantity| × raw index units}. Prices and money are raw like everywhere
 * else: {@code money = volume × price ÷ scaleFactor}.
 */
public final class IndexWalk
{
    private IndexWalk() {}

    /**
     * One side of one leg's book, in the order the walk consumes it (asks ascending, bids descending).
     *
     * @param prices  raw price per level
     * @param volumes raw volume per level, &gt; 0
     */
    public record Depth(long[] prices, long[] volumes)
    {
        /** @return the total raw volume of all levels */
        public long total()
        {
            long sum = 0;
            for (long v : volumes) sum += v;
            return sum;
        }
    }

    /**
     * What the walk found.
     *
     * @param units         raw index units that can be filled (a multiple of the step), 0 when nothing fills
     * @param averagePrice  average index price of the filled units (raw money per index unit, may be negative); 0
     *                      when nothing fills
     * @param legVolume     raw volume per leg, absolute: {@code units × |quantity|}
     * @param legMoney      raw money per leg, absolute (what the leg's volume costs or brings)
     * @param limitingLeg   the leg whose book ended the walk; -1 when the limit, the budget or the maximum did
     * @param endPrice      marginal index price of the last filled step (the price after the walk); 0 when nothing fills
     */
    public record Result(long units, long averagePrice, long[] legVolume, long[] legMoney, int limitingLeg, long endPrice) {}

    /** @return the raw size of one step: 0.01 index units */
    public static long step(long scaleFactor)
    {
        return Math.max(1, scaleFactor / 100);
    }

    /**
     * Walks the legs.
     *
     * @param quantities  signed leg quantities (never 0)
     * @param depths      per leg the book side the walk consumes: for a leg whose quantity is positive and a buy of
     *                    the index the asks, for a negative leg the bids; the other way round for a sell. See
     *                    {@link #sideIsAsk}.
     * @param buy         true = buying index units (price rises), false = selling (price falls)
     * @param limitPrice  raw index price the walk may not cross (buy: marginal price at most; sell: at least);
     *                    {@code null} = no limit
     * @param maxUnits    most raw index units to fill; {@link Long#MAX_VALUE} = no maximum
     * @param maxGross    most gross money (Σ |leg money|) the fill may use; {@link Long#MAX_VALUE} = no budget
     * @param scaleFactor raw units per item
     */
    public static Result walk(int[] quantities, Depth[] depths, boolean buy, Long limitPrice, long maxUnits, long maxGross,
                              long scaleFactor)
    {
        int n = quantities.length;
        long step = step(scaleFactor);
        int[] level = new int[n];
        long[] left = new long[n]; // volume left on the current level
        long[] vol = new long[n], money = new long[n];
        for (int i = 0; i < n; i++) left[i] = depths[i].volumes().length > 0 ? depths[i].volumes()[0] : 0;
        long steps = 0, maxSteps = maxUnits == Long.MAX_VALUE ? Long.MAX_VALUE : maxUnits / step;
        double netMoney = 0, gross = 0; // netMoney: Σ sign(q) × leg money; double keeps the average exact enough
        long endPrice = 0;
        int limiting = -1;
        MatchingEngine.Rounding[] rounding = new MatchingEngine.Rounding[n]; // SM-554: per leg order, like the execution
        for (int i = 0; i < n; i++) rounding[i] = new MatchingEngine.Rounding(sideIsAsk(quantities[i], buy));

        while (steps < maxSteps)
        {
            int out = exhausted(depths, level, left);
            if (out >= 0) { limiting = out; break; }

            long marginal = 0;
            for (int i = 0; i < n; i++) marginal += (long) quantities[i] * depths[i].prices()[level[i]];
            if (limitPrice != null && (buy ? marginal > limitPrice : marginal < limitPrice)) break;

            // Fast path: how many whole steps fit inside the current level of every leg.
            long chunk = maxSteps - steps;
            for (int i = 0; i < n; i++)
                chunk = Math.min(chunk, left[i] / ((long) Math.abs(quantities[i]) * step));
            if (chunk > 0)
            {
                double stepGross = 0;
                for (int i = 0; i < n; i++)
                    stepGross += (double) Math.abs(quantities[i]) * step * depths[i].prices()[level[i]] / scaleFactor;
                if (maxGross != Long.MAX_VALUE && stepGross > 0)
                    chunk = Math.min(chunk, (long) Math.floor((maxGross - gross) / stepGross));
                if (chunk <= 0) break; // the budget is used up
                for (int i = 0; i < n; i++)
                {
                    long v = chunk * Math.abs(quantities[i]) * step;
                    long m = rounding[i].cost(depths[i].prices()[level[i]], v);
                    vol[i] += v;
                    money[i] += m;
                    left[i] -= v;
                    gross += m;
                    netMoney += Integer.signum(quantities[i]) * m;
                    if (left[i] == 0) advance(depths[i], level, left, i);
                }
                steps += chunk;
                endPrice = marginal;
                continue;
            }

            // Slow path: one step that spans several levels of at least one leg.
            int[] lv = level.clone();
            long[] lf = left.clone();
            long[] stepMoney = new long[n];
            long stepGross = 0;
            double stepPrice = 0;
            boolean enough = true;
            MatchingEngine.Rounding[] tried = new MatchingEngine.Rounding[n];
            for (int i = 0; i < n; i++) tried[i] = rounding[i].copy();
            for (int i = 0; i < n && enough; i++)
            {
                long need = Math.abs(quantities[i]) * step;
                while (need > 0)
                {
                    if (lv[i] >= depths[i].volumes().length) { limiting = i; enough = false; break; }
                    long take = Math.min(need, lf[i]);
                    stepMoney[i] += tried[i].cost(depths[i].prices()[lv[i]], take);
                    // SM-554: the step's price is the exact one, the carried fraction must not move it past a limit
                    stepPrice += Integer.signum(quantities[i]) * (double) depths[i].prices()[lv[i]] * take / step;
                    lf[i] -= take;
                    need -= take;
                    if (lf[i] == 0)
                    {
                        lv[i]++;
                        lf[i] = lv[i] < depths[i].volumes().length ? depths[i].volumes()[lv[i]] : 0;
                    }
                }
                stepGross += stepMoney[i];
            }
            if (!enough) break;
            long stepIndexPrice = Math.round(stepPrice);
            if (limitPrice != null && (buy ? stepIndexPrice > limitPrice : stepIndexPrice < limitPrice)) break;
            if (maxGross != Long.MAX_VALUE && gross + stepGross > maxGross) break;
            for (int i = 0; i < n; i++)
            {
                vol[i] += Math.abs(quantities[i]) * step;
                money[i] += stepMoney[i];
                netMoney += Integer.signum(quantities[i]) * stepMoney[i];
            }
            gross += stepGross;
            level = lv;
            rounding = tried;
            left = lf;
            steps++;
            endPrice = stepIndexPrice;
        }

        long units = steps * step;
        if (units == 0) return new Result(0, 0, new long[n], new long[n], limiting, 0);
        // netMoney is what a buy of the index pays; the average price per index unit is netMoney × scale ÷ units
        long average = Math.round(netMoney * scaleFactor / units);
        return new Result(units, average, vol, money, limiting, endPrice);
    }

    /**
     * @param quantity the leg's signed quantity
     * @param buy      buying the index
     * @return true when the walk consumes the leg's asks (it buys the leg), false for its bids (it sells the leg)
     */
    public static boolean sideIsAsk(int quantity, boolean buy)
    {
        return (quantity > 0) == buy;
    }

    /** @return the first leg that has no volume left, or -1 */
    private static int exhausted(Depth[] depths, int[] level, long[] left)
    {
        for (int i = 0; i < depths.length; i++)
            if (level[i] >= depths[i].volumes().length || left[i] <= 0) return i;
        return -1;
    }

    private static void advance(Depth d, int[] level, long[] left, int i)
    {
        level[i]++;
        left[i] = level[i] < d.volumes().length ? d.volumes()[level[i]] : 0;
    }
}
