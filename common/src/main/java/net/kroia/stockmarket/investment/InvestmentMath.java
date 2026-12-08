package net.kroia.stockmarket.investment;

/**
 * SM-433: pure margin math of the investment accounts (design section 3.3). No game state, so it is tested offline.
 * <p>
 * Units: volumes and prices are raw (× scale factor), money is raw. A position is a signed {@code size} (positive =
 * long, negative = short) and an {@code entryValue}: the positive money its fills cost (long) or brought in (short).
 * Value of a raw volume at a raw price = {@code |volume| × price ÷ scaleFactor}.
 */
public final class InvestmentMath
{
    private InvestmentMath() {}

    /**
     * Result of {@link #applyFill}.
     *
     * @param size       new signed size
     * @param entryValue new entry value (≥ 0, 0 when flat)
     * @param realized   profit (or loss, negative) realized by the reducing part of the fill
     */
    public record Fill(long size, long entryValue, long realized) {}

    /** {@code a × b ÷ c}, saturated to the long range instead of overflowing. {@code c} must be > 0. */
    public static long mulDiv(long a, long b, long c)
    {
        try {
            return Math.multiplyExact(a, b) / c;
        } catch (ArithmeticException e) {
            double v = (double) a * (double) b / (double) c;
            return v >= Long.MAX_VALUE ? Long.MAX_VALUE : v <= Long.MIN_VALUE ? Long.MIN_VALUE : (long) v;
        }
    }

    /** Value of {@code |size|} items at {@code price}. */
    public static long marketValue(long size, long price, long scaleFactor)
    {
        return mulDiv(Math.abs(size), price, scaleFactor);
    }

    /**
     * Unrealized profit of a position at a price: long = value − entry, short = entry − value.
     *
     * @return 0 for a flat position
     */
    public static long unrealized(long size, long entryValue, long price, long scaleFactor)
    {
        if (size == 0) return 0;
        long value = marketValue(size, price, scaleFactor);
        return size > 0 ? value - entryValue : entryValue - value;
    }

    /** Margin a position needs: entry value ÷ leverage, rounded up. */
    public static long requiredMargin(long entryValue, int leverage)
    {
        if (entryValue <= 0) return 0;
        int lev = Math.max(1, leverage);
        return (entryValue + lev - 1) / lev;
    }

    /**
     * Money that may leave the pool or back a new order: min(balance − required, equity − required), never below 0.
     *
     * @param balance  pool balance
     * @param equity   pool balance + unrealized profit of the pool's positions
     * @param required required margin of the pool's positions
     */
    public static long available(long balance, long equity, long required)
    {
        return Math.max(0, Math.min(balance - required, equity - required));
    }

    /**
     * SM-436: open-interest cap of one side of a market (design section 5).
     *
     * @param override       the market's absolute cap in real items: -1 = use the factor, 0 = unlimited
     * @param factor         the global factor (× max order volume); ≤ 0 = unlimited
     * @param maxOrderVolume the market's max order volume in real items; ≤ 0 = unlimited
     * @param scaleFactor    raw units per item
     * @return the cap in raw units; {@link Long#MAX_VALUE} = unlimited
     */
    public static long openInterestCap(long override, long factor, long maxOrderVolume, long scaleFactor)
    {
        long items = override >= 0 ? override : factor <= 0 || maxOrderVolume <= 0 ? 0 : mulDiv(factor, maxOrderVolume, 1);
        return items <= 0 ? Long.MAX_VALUE : mulDiv(items, scaleFactor, 1);
    }

    /**
     * SM-436: how much an opening order may still add to one side of a market.
     *
     * @param cap  the side's cap ({@link #openInterestCap})
     * @param used what the side already holds (positions, resting entries, pending opening orders)
     * @return the room in raw units, ≥ 0
     */
    public static long openInterestRoom(long cap, long used)
    {
        return cap == Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(0, cap - used);
    }

    /** Largest value an order may open: available × leverage (saturated). */
    public static long maxOpenValue(long available, int leverage)
    {
        return mulDiv(Math.max(0, available), Math.max(1, leverage), 1);
    }

    /**
     * Loss percentage of a pool as a fraction: unrealized ÷ balance (−1 = equity 0).
     *
     * @return 0 without an unrealized loss on an empty pool; negative infinity for a loss on a pool with balance ≤ 0
     */
    public static double lossFraction(long unrealized, long balance)
    {
        if (balance <= 0) return unrealized < 0 ? Double.NEGATIVE_INFINITY : 0;
        return (double) unrealized / (double) balance;
    }

    /**
     * Liquidation price of an isolated position: entry price + threshold × balance ÷ size.
     *
     * @param threshold the liquidation loss as a negative fraction (−0.95)
     * @return the raw price; 0 for a flat position (never negative)
     */
    public static long liquidationPrice(long size, long entryValue, long balance, double threshold, long scaleFactor)
    {
        return liquidationPrice(size, entryValue, balance, 0, threshold, scaleFactor);
    }

    /**
     * SM-434: liquidation price of a position whose pool also holds other positions (cross margin), with the other
     * positions held at their current value: entry price + (threshold × balance − others) ÷ size.
     *
     * @param othersUnrealized unrealized profit of the pool's other positions (0 for an isolated pool)
     * @return the raw price; 0 for a flat position (never negative)
     */
    public static long liquidationPrice(long size, long entryValue, long balance, long othersUnrealized, double threshold, long scaleFactor)
    {
        if (size == 0) return 0;
        double entryPrice = (double) entryValue * scaleFactor / Math.abs(size);
        double price = entryPrice + (threshold * balance - othersUnrealized) * scaleFactor / size;
        return Math.max(0, Math.round(price));
    }

    /** SM-434: margin a resting limit entry reserves: value at the limit price ÷ leverage, rounded up. */
    public static long entryReserve(long volume, long limitPrice, int leverage, long scaleFactor)
    {
        return requiredMargin(marketValue(volume, limitPrice, scaleFactor), leverage);
    }

    /**
     * SM-434: whether a stop loss may be set: strictly between the liquidation price and the current price
     * (long: liquidation &lt; stop &lt; price; short: price &lt; stop &lt; liquidation).
     *
     * @param liquidationPrice the position's liquidation price; 0 = none (a long that cannot be liquidated)
     */
    public static boolean stopLossValid(long size, long stopLoss, long liquidationPrice, long price)
    {
        if (size == 0 || stopLoss <= 0) return false;
        return size > 0 ? stopLoss > liquidationPrice && stopLoss < price
                        : stopLoss > price && (liquidationPrice == 0 || stopLoss < liquidationPrice);
    }

    /** SM-434: whether the price reached a stop loss (long: price ≤ stop, short: price ≥ stop). 0 = off. */
    public static boolean stopLossTriggered(long size, long stopLoss, long price)
    {
        if (size == 0 || stopLoss <= 0) return false;
        return size > 0 ? price <= stopLoss : price >= stopLoss;
    }

    /**
     * SM-434 reduce-only: cuts take-profit volumes so their total is at most {@code max}, taking from the last ones
     * first (the newest orders shrink, the oldest stay).
     *
     * @param volumes amounts (≥ 0) in placing order; not changed
     * @param max     the position size (≥ 0)
     * @return the new amounts, 0 = cancel
     */
    public static long[] trimToTotal(long[] volumes, long max)
    {
        long[] out = volumes.clone();
        long excess = -Math.max(0, max);
        for (long v : out) excess += v;
        for (int i = out.length - 1; i >= 0 && excess > 0; i--)
        {
            long cut = Math.min(out[i], excess);
            out[i] -= cut;
            excess -= cut;
        }
        return out;
    }

    // ── SM-435: history and statistics ───────────────────────────────────────

    /**
     * SM-450: one point of a market's open-interest history.
     *
     * @param time      epoch milliseconds
     * @param openLong  open long positions (raw item units)
     * @param openShort open short positions (raw item units)
     */
    public record OpenInterestPoint(long time, long openLong, long openShort) {}

    /**
     * SM-435: one point of a profit series.
     *
     * @param time       epoch milliseconds
     * @param realized   profit realized so far (raw money)
     * @param unrealized profit of the open position at the market price of that moment (raw money)
     */
    public record ProfitPoint(long time, long realized, long unrealized)
    {
        /** @return realized + unrealized: where the line of the profit chart stands */
        public long profit() { return realized + unrealized; }
    }

    /**
     * SM-435: an amount as a fraction of a base (0.25 = +25 %). Used for the account totals (base = money paid in)
     * and the result of a closed position (base = the covering balance when it was closed).
     *
     * @return NaN when the base is ≤ 0: no percentage is shown then (design section 3.3)
     */
    public static double fractionOf(long amount, long base)
    {
        return base <= 0 ? Double.NaN : (double) amount / (double) base;
    }

    /** SM-435: average price of a volume traded for an amount of money: |money| × scale ÷ |volume|; 0 without volume. */
    public static long averagePrice(long volume, long money, long scaleFactor)
    {
        return volume == 0 ? 0 : mulDiv(Math.abs(money), scaleFactor, Math.abs(volume));
    }

    private static final long MINUTE_MS = 60_000L, HOUR_MS = 60 * MINUTE_MS, DAY_MS = 24 * HOUR_MS;

    /**
     * SM-435: tiered retention of a profit series, the method of BankSystem's balance history
     * ({@code BalanceHistoryManager.applyTieredRetention}): younger than 1 day all rows stay; 1 to 7 days the newest
     * row per 15 minutes; 7 to 30 days per hour; 30 days to 1 year per day; older rows are dropped. Unlike BankSystem
     * the buckets are aligned to the epoch, so running it again with a later {@code now} never thins a band twice.
     *
     * @param times row times, ascending
     * @param now   current epoch milliseconds
     * @return per row whether it is kept
     */
    public static boolean[] keepTiered(long[] times, long now)
    {
        return keepTiered(times, now, true);
    }

    /**
     * Like {@link #keepTiered(long[], long)}, but with {@code dropOld} false the rows older than a year are not
     * dropped: they stay thinned to the newest row per day.
     */
    public static boolean[] keepTiered(long[] times, long now, boolean dropOld)
    {
        boolean[] keep = new boolean[times.length];
        long prevBucket = Long.MIN_VALUE;
        long prevWidth = 0;
        for (int i = times.length - 1; i >= 0; i--) // newest first: the first row seen in a bucket is its newest
        {
            long age = now - times[i];
            long width;
            if (age <= DAY_MS) { keep[i] = true; continue; }
            else if (age <= 7 * DAY_MS) width = 15 * MINUTE_MS;
            else if (age <= 30 * DAY_MS) width = HOUR_MS;
            else if (age <= 365 * DAY_MS) width = DAY_MS;
            else if (dropOld) continue;
            else width = DAY_MS;
            long bucket = Math.floorDiv(times[i], width);
            if (width != prevWidth || bucket != prevBucket)
            {
                keep[i] = true;
                prevWidth = width;
                prevBucket = bucket;
            }
        }
        return keep;
    }

    /**
     * SM-435: sum of several profit series (the Total line of the profit chart). Each series holds its last value
     * between its points (rows that did not change are not stored) and counts 0 before its first point.
     *
     * @param series the series, each ascending by time
     * @return one point per distinct time of all series, ascending
     */
    public static java.util.List<ProfitPoint> sumSeries(java.util.List<java.util.List<ProfitPoint>> series)
    {
        java.util.TreeSet<Long> times = new java.util.TreeSet<>();
        for (java.util.List<ProfitPoint> s : series)
            for (ProfitPoint p : s) times.add(p.time());
        int[] idx = new int[series.size()];
        java.util.List<ProfitPoint> out = new java.util.ArrayList<>(times.size());
        for (long t : times)
        {
            long realized = 0, unrealized = 0;
            for (int k = 0; k < series.size(); k++)
            {
                java.util.List<ProfitPoint> s = series.get(k);
                while (idx[k] < s.size() && s.get(idx[k]).time() <= t) idx[k]++;
                if (idx[k] == 0) continue;
                ProfitPoint p = s.get(idx[k] - 1);
                realized += p.realized();
                unrealized += p.unrealized();
            }
            out.add(new ProfitPoint(t, realized, unrealized));
        }
        return out;
    }

    /**
     * Applies one fill to a position. A fill in the position's direction adds to it (entry values add up, so the
     * entry price averages); a fill against it reduces it and realizes the profit of the reduced part. A fill larger
     * than the position (should not happen: orders are capped, no flip) opens the rest in the other direction.
     *
     * @param size       current signed size
     * @param entryValue current entry value
     * @param fillVolume signed filled volume (+ bought, − sold)
     * @param fillMoney  money of the fill, any sign (only its amount is used)
     */
    public static Fill applyFill(long size, long entryValue, long fillVolume, long fillMoney)
    {
        long cost = Math.abs(fillMoney);
        if (fillVolume == 0) return new Fill(size, entryValue, 0);
        if (size == 0 || Long.signum(size) == Long.signum(fillVolume))
            return new Fill(size + fillVolume, entryValue + cost, 0);

        long absSize = Math.abs(size), absFill = Math.abs(fillVolume);
        long closed = Math.min(absSize, absFill);
        long entryPart = closed == absSize ? entryValue : mulDiv(entryValue, closed, absSize);
        long moneyPart = closed == absFill ? cost : mulDiv(cost, closed, absFill);
        long realized = size > 0 ? moneyPart - entryPart : entryPart - moneyPart;
        long newSize = size + Long.signum(fillVolume) * closed;
        long newEntry = newSize == 0 ? 0 : entryValue - entryPart;
        if (absFill > absSize) // defensive: the rest opens the other way
        {
            newSize = Long.signum(fillVolume) * (absFill - closed);
            newEntry = cost - moneyPart;
        }
        return new Fill(newSize, newEntry, realized);
    }
}
