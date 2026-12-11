package net.kroia.stockmarket.util;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure (game-free) walk over the depth chunks of several markets, used by the trade screen to estimate the
 * order book depth of a synthetic product (an item-for-item pair today, an index later). Display only: the real
 * execution walks the real books on the master.
 *
 * <p>Pair case: two legs. Leg 0 is the traded item B, leg 1 the paying item A. Buying B walks the asks of B and
 * the bids of A, selling B walks the bids of B and the asks of A. The marginal rate is the price of B divided by
 * the price of A. It only rises on the buy side and only falls on the sell side.
 *
 * <p>ponytail: only the ratio form (leg 0 over leg 1, value matched) exists. The index form (fixed quantity per
 * leg, marginal price = sum of quantity times leg price) for SM-466 is a second method on this class.
 */
public final class DepthWalk
{
    private DepthWalk() {}

    /**
     * Depth chunks of one side of one market, as delivered by {@code OrderbookVolumeRequest}.
     *
     * @param quantity   units of this leg per one unit of the product (leg 0: 1 for a pair; the result is divided
     *                   by it). Ignored for the paying leg of a pair, its amount follows the prices.
     * @param asks       true = this leg is consumed on its ask side (volumes &lt; 0), false = on its bid side (volumes &gt; 0)
     * @param startPrice price at the start of chunk 0
     * @param endPrice   price at the end of the last chunk
     * @param volumes    signed volume per chunk (bids positive, asks negative); a chunk counts at its middle price
     */
    public record Leg(double quantity, boolean asks, double startPrice, double endPrice, float[] volumes) {}

    /** One walked chunk: price and still unused volume. */
    private static final class Slot
    {
        final double price;
        double volume;
        Slot(double price, double volume) { this.price = price; this.volume = volume; }
    }

    /** Chunks of the leg's side, best price first (asks: lowest first, bids: highest first). */
    private static List<Slot> slots(Leg leg)
    {
        List<Slot> out = new ArrayList<>();
        int n = leg.volumes().length;
        if (n == 0) return out;
        double delta = (leg.endPrice() - leg.startPrice()) / n;
        for (int i = 0; i < n; i++)
        {
            double v = leg.volumes()[i];
            if (leg.asks() ? v >= 0 : v <= 0) continue;
            double price = leg.startPrice() + delta * (i + 0.5);
            if (price > 0) out.add(new Slot(price, Math.abs(v)));
        }
        out.sort(leg.asks() ? Comparator.comparingDouble(s -> s.price) : Comparator.comparingDouble((Slot s) -> s.price).reversed());
        return out;
    }

    /**
     * Walks a pair and returns the cumulative product volume per rate bin.
     *
     * @param legs        exactly 2 legs: [0] = traded item B, [1] = paying item A; both on the sides the direction takes
     * @param rateStart   lower edge of the first bin
     * @param rateEnd     upper edge of the last bin
     * @param bins        number of equal bins between the edges
     * @return per bin the units of B (leg 0 volume divided by its quantity) fillable at a rate up to the bin's far
     *         edge from the walk start: rising walk (buy B, B asks) = rate &lt;= upper edge of the bin, falling
     *         walk (sell B, B bids) = rate &gt;= lower edge of the bin. Bins the walk does not reach hold 0 on the
     *         start side, and the final total beyond it.
     */
    public static double[] cumulativeByRate(List<Leg> legs, double rateStart, double rateEnd, int bins)
    {
        double[] out = new double[Math.max(bins, 0)];
        if (legs.size() != 2 || bins <= 0 || !(rateEnd > rateStart)) return out;
        Leg target = legs.get(0);
        boolean rising = target.asks();
        List<Slot> b = slots(target);
        List<Slot> a = slots(legs.get(1));
        double q = target.quantity() > 0 ? target.quantity() : 1;
        double binW = (rateEnd - rateStart) / bins;

        // Volume of B per bin of the rate it was walked at, summed after the walk.
        double[] perBin = new double[bins];
        int ia = 0;
        for (Slot sb : b)
        {
            // Money value of this B chunk is paid by the A chunks in order until the chunk is covered.
            while (sb.volume > 1e-12 && ia < a.size())
            {
                Slot sa = a.get(ia);
                double rate = sb.price / sa.price;
                // B volume this A chunk can pay for: its volume times price A, divided by price B
                double fillB = Math.min(sb.volume, sa.volume * sa.price / sb.price);
                sb.volume -= fillB;
                sa.volume -= fillB * sb.price / sa.price;
                if (sa.volume <= 1e-12) ia++;
                int bin = (int) Math.floor((rate - rateStart) / binW);
                if (rising) { if (bin < 0) bin = 0; if (bin >= bins) continue; }
                else        { if (bin >= bins) bin = bins - 1; if (bin < 0) continue; }
                perBin[bin] += fillB / q;
            }
            if (ia >= a.size()) break; // the payer ran out
        }
        // Accumulate from the walk start outwards.
        double sum = 0;
        if (rising) for (int i = 0; i < bins; i++) { sum += perBin[i]; out[i] = sum; }
        else        for (int i = bins - 1; i >= 0; i--) { sum += perBin[i]; out[i] = sum; }
        return out;
    }
}
