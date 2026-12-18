package net.kroia.stockmarket.investment;

import net.kroia.stockmarket.stockmarket.market.core.Orderbook;
import net.kroia.stockmarket.stockmarket.market.core.VirtualOrderbook;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * SM-462: reads one side of a market's book into the level list {@link IndexWalk} consumes. Read only: it looks at
 * the virtual levels and the resting real orders like {@code DepthSimulation} does, but collects the levels instead of
 * summing them. Real orders and virtual volume at the same price are listed as separate levels.
 */
final class IndexDepth
{
    private IndexDepth() {}

    /**
     * @param book         the book (not changed)
     * @param currentPrice the market's current price, where the walk starts (inclusive)
     * @param asks         true = the sell side upward (asks), false = the buy side downward (bids)
     * @param maxVolume    stop collecting once this raw volume is listed
     * @return the levels, in the order a market order consumes them
     */
    static IndexWalk.Depth collect(Orderbook book, long currentPrice, boolean asks, long maxVolume)
    {
        List<long[]> levels = new ArrayList<>(); // {price, volume}
        long listed = 0;
        long price = currentPrice;
        long end = asks ? Long.MAX_VALUE : 1;
        // virtual volume, level by level
        while (listed < maxVolume && price >= 1)
        {
            long vol = book.getRawVirtualVolumeRounded(price);
            if (asks ? vol < 0 : vol > 0)
            {
                long take = Math.abs(vol);
                levels.add(new long[]{price, take});
                listed += take;
                price += asks ? 1 : -1;
            }
            else
            {
                long from = price + (asks ? 1 : -1);
                if (from < 1) break;
                long found = book.findVirtualVolume(from, end, asks);
                if (found == VirtualOrderbook.NO_VOLUME) break;
                price = found;
            }
        }
        // resting real orders (a player's own investment legs included: they are liquidity like any other)
        List<Order> real = new ArrayList<>(asks ? book.getSellLimitOrders() : book.getBuyLimitOrders());
        for (Order o : real)
        {
            long remaining = Math.abs(o.getRemainingVolume());
            if (remaining > 0 && (asks ? o.getStartPrice() >= currentPrice : o.getStartPrice() <= currentPrice))
                levels.add(new long[]{o.getStartPrice(), remaining});
        }
        levels.sort(asks ? Comparator.comparingLong(l -> l[0]) : Comparator.comparingLong((long[] l) -> l[0]).reversed());
        List<long[]> cut = new ArrayList<>();
        long sum = 0;
        for (long[] l : levels)
        {
            cut.add(l);
            sum += l[1];
            if (sum >= maxVolume) break;
        }
        long[] prices = new long[cut.size()], volumes = new long[cut.size()];
        for (int i = 0; i < prices.length; i++)
        {
            prices[i] = cut.get(i)[0];
            volumes[i] = cut.get(i)[1];
        }
        return new IndexWalk.Depth(prices, volumes);
    }
}
