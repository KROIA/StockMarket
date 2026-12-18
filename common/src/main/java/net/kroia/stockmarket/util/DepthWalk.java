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
 * <p>Index case ({@link #cumulativeByIndexPrice}): any number of legs with a fixed signed quantity each. The legs are
 * walked in lockstep, the marginal index price is the sum of quantity times leg price, a leg with a negative quantity
 * uses the opposite side of its book.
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

    /**
     * Result of {@link #cumulativeByIndexPrice}.
     *
     * @param cumulative index units fillable per price bin (same convention as {@link #cumulativeByRate})
     * @param limiting   per bin the index of the leg that limits the volume at that price (the leg whose book chunk
     *                   ran dry last on the way to the bin), or -1 when no step reaches the bin yet
     */
    public record IndexResult(double[] cumulative, int[] limiting) {}

    /**
     * Walks an index (fixed signed quantity per leg) and returns the cumulative index units per index price bin.
     * Every step takes the same number of index units from every leg, {@code |quantity|} per unit, until one leg's
     * current chunk is used up; the marginal index price of the step is the sum of {@code quantity × chunk price}.
     * The price only rises on the buy side and only falls on the sell side, also with negative legs (they use the
     * other side of their book). The walk ends when a leg has no chunk left (that leg then limits everything beyond).
     * Index prices may be zero or negative, so the bins are not restricted to positive prices.
     *
     * @param legs       the legs in index order; {@code quantity} is signed, {@code asks} of the given leg is ignored
     *                   (the side follows from the quantity and {@code buy}), the volumes carry the leg's book
     * @param buy        true = buy the index (rising price), false = sell it (falling price)
     * @param priceStart lower edge of the first bin
     * @param priceEnd   upper edge of the last bin
     * @param bins       number of equal bins between the edges
     * @return cumulative units per bin: buy = fillable at an index price up to the bin's upper edge, sell = at a
     *         price down to its lower edge; bins the walk does not reach hold 0 on the start side and the total
     *         beyond it
     */
    public static IndexResult cumulativeByIndexPrice(List<Leg> legs, boolean buy, double priceStart, double priceEnd, int bins)
    {
        double[] out = new double[Math.max(bins, 0)];
        int[] limiting = new int[out.length];
        java.util.Arrays.fill(limiting, -1);
        int n = legs.size();
        if (n == 0 || bins <= 0 || !(priceEnd > priceStart)) return new IndexResult(out, limiting);
        List<List<Slot>> slots = new ArrayList<>(n);
        for (Leg l : legs)
        {
            // positive leg: bought with the index (asks) when buying; negative leg: the other side
            boolean asks = (l.quantity() > 0) == buy;
            slots.add(slots(new Leg(l.quantity(), asks, l.startPrice(), l.endPrice(), l.volumes())));
        }
        double binW = (priceEnd - priceStart) / bins;
        double[] perBin = new double[bins];
        int[] limAt = new int[bins];
        java.util.Arrays.fill(limAt, -1);
        int[] pos = new int[n];
        int endLeg = -1, lastBin = -1;
        while (true)
        {
            endLeg = -1;
            for (int i = 0; i < n; i++) if (pos[i] >= slots.get(i).size()) { endLeg = i; break; }
            if (endLeg >= 0) break; // a leg ran out of volume
            double du = Double.MAX_VALUE, price = 0;
            int lim = -1;
            for (int i = 0; i < n; i++)
            {
                Slot s = slots.get(i).get(pos[i]);
                double q = legs.get(i).quantity();
                price += q * s.price;
                double fits = s.volume / Math.abs(q == 0 ? 1 : q);
                if (fits < du) { du = fits; lim = i; }
            }
            int bin = (int) Math.floor((price - priceStart) / binW);
            boolean inView = true;
            if (buy) { if (bin < 0) bin = 0; if (bin >= bins) inView = false; }
            else     { if (bin >= bins) bin = bins - 1; if (bin < 0) inView = false; }
            if (!inView) { endLeg = lim; break; } // the rest lies outside the shown price range
            perBin[bin] += du;
            limAt[bin] = lim;
            lastBin = bin;
            for (int i = 0; i < n; i++)
            {
                Slot s = slots.get(i).get(pos[i]);
                s.volume -= du * Math.abs(legs.get(i).quantity());
                if (s.volume <= 1e-9) pos[i]++;
            }
        }
        if (lastBin >= 0 && endLeg >= 0) limAt[lastBin] = endLeg;
        double sum = 0;
        int cur = -1;
        if (buy) for (int i = 0; i < bins; i++) { sum += perBin[i]; out[i] = sum; if (limAt[i] >= 0) cur = limAt[i]; limiting[i] = cur; }
        else     for (int i = bins - 1; i >= 0; i--) { sum += perBin[i]; out[i] = sum; if (limAt[i] >= 0) cur = limAt[i]; limiting[i] = cur; }
        return new IndexResult(out, limiting);
    }
}
