package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.api.market.IPriceDataProvider;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.util.PriceHistoryData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * SM-466 (design I16): the candles of an index, built on the client from the candles of its legs, like
 * {@code CrossRateMarket} builds pair candles, but with the weighted sum {@code Σ quantity × leg price} instead of a
 * ratio. Candles of the legs are matched by time; the history starts at the creation of the index.
 * <ul>
 *   <li>Open and close are exact (close = the next candle's open, the live price for the newest).</li>
 *   <li>High and low are approximated as the outer bound: per leg the high for a positive quantity and the low for a
 *       negative one (the other way round for the low). The real extreme can lie inside that bound.</li>
 *   <li>Prices may be negative (an index with a short leg).</li>
 * </ul>
 * Nothing is stored: the data is recomputed when a leg's candle list changed, and the live price is written into the
 * newest candle on every call (the chart asks every frame).
 */
public final class IndexPriceProvider implements IPriceDataProvider
{
    private final IndexDefinition def;
    private final List<ClientMarket> legs;

    /** Per candle delta: the computed data and what it was computed from (list sizes and newest times). */
    private static final class Cache
    {
        PriceHistoryData data;
        long fingerprint = Long.MIN_VALUE;
    }
    private final Map<Long, Cache> cache = new HashMap<>();

    /**
     * @param def  the index
     * @param legs the markets of the legs, in leg order
     */
    public IndexPriceProvider(IndexDefinition def, List<ClientMarket> legs)
    {
        this.def = def;
        this.legs = legs;
    }

    /** @return the markets of the legs, in leg order */
    public List<ClientMarket> legs() { return legs; }

    /** SM-480: last price computed while every leg had a live price (0 before the first one) */
    private long lastGoodRaw;
    private double lastGoodReal;

    /** SM-480: @return whether every leg has a live price; before that the sum is partial (the total may be negative with short legs, so check the legs) */
    public boolean legsReady()
    {
        for (ClientMarket m : legs) if (m.getCurrentMarketPrice() <= 0) return false;
        return true;
    }

    /** @return the index price at the legs' current prices, raw (same scale as the legs' prices); the last complete one while a leg has no price yet */
    long currentRaw()
    {
        if (!legsReady()) return lastGoodRaw;
        long sum = 0;
        for (int i = 0; i < legs.size(); i++) sum += (long) def.legs().get(i).quantity() * legs.get(i).getCurrentMarketPrice();
        return lastGoodRaw = sum;
    }

    @Override
    public double getCurrentMarketRealPrice()
    {
        if (!legsReady()) return lastGoodReal;
        double sum = 0;
        for (int i = 0; i < legs.size(); i++) sum += def.legs().get(i).quantity() * legs.get(i).getCurrentMarketRealPrice();
        return lastGoodReal = sum;
    }

    @Override
    public @NotNull ItemID getItemID() { return IndexTrading.key(def.id); }

    @Override
    public @NotNull String getViewportKey() { return "index:" + def.id; }

    /**
     * SM-507: whether a leg still has to load older candles for this index. False once the leg's loaded history starts at or
     * before the creation of the index (older candles are cut off in {@link #compute}), or when the server has no more.
     * Without this the chart saw "more data" forever (a leg always has older data than the index) and refetched on every
     * drag event: "Loading data" flashed and the candle list was rebuilt while the legs' lists changed.
     */
    private boolean legNeedsOlder(ClientMarket m, long candleDeltaMs)
    {
        if (!m.hasMoreOlderData(candleDeltaMs)) return false;
        PriceHistoryData d = m.getPriceHistoryData(candleDeltaMs);
        return d == null || d.getCandles().isEmpty() || d.getCandles().getFirst().openTimestamp > def.createdMs;
    }

    @Override
    public boolean hasMoreOlderData(long candleDeltaMs)
    {
        // the history starts at the creation of the index: no use paging before it, whatever the legs have
        for (ClientMarket m : legs) if (legNeedsOlder(m, candleDeltaMs)) return true;
        return false;
    }

    @Override
    public @NotNull CompletableFuture<Boolean> requestOlderData(long candleDeltaMs, long beforeTimestamp)
    {
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (ClientMarket m : legs) if (legNeedsOlder(m, candleDeltaMs)) futures.add(m.requestOlderData(candleDeltaMs, beforeTimestamp));
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).handle((v, err) -> {
            if (err != null) return false;
            for (CompletableFuture<Boolean> f : futures) if (f.join()) return true;
            return false;
        });
    }

    @Override
    public @Nullable PriceHistoryData getPriceHistoryData(long candleTimeDelta)
    {
        List<PriceHistoryData> legData = new ArrayList<>();
        long fingerprint = 17;
        for (ClientMarket m : legs)
        {
            PriceHistoryData d = m.getPriceHistoryData(candleTimeDelta);
            if (d == null || d.getCandles().isEmpty()) return null;
            legData.add(d);
            fingerprint = fingerprint * 31 + d.getCandles().size();
            fingerprint = fingerprint * 31 + d.getCandles().getLast().openTimestamp;
            fingerprint = fingerprint * 31 + d.getCandles().getFirst().openTimestamp;
        }
        Cache c = cache.computeIfAbsent(candleTimeDelta, k -> new Cache());
        if (c.data == null || c.fingerprint != fingerprint)
        {
            c.data = compute(candleTimeDelta, legData, c.data);
            c.fingerprint = fingerprint;
        }
        if (c.data != null && legsReady()) c.data.setCurrentMarketPrice(toScale(c.data, getCurrentMarketRealPrice())); // live price + newest high/low
        return c.data;
    }

    private static long toScale(PriceHistoryData d, double real) { return Math.round(real * d.getItemScaleFactor()); }

    /** Merges the legs' candles (time-matched, oldest first) into the index candles. */
    private @Nullable PriceHistoryData compute(long delta, List<PriceHistoryData> legData, @Nullable PriceHistoryData previous)
    {
        int n = legs.size();
        int scale = legData.get(0).getItemScaleFactor();
        long tolerance = delta / 2;
        int[] ptr = new int[n];
        List<PriceHistoryData.Candle> out = new ArrayList<>();
        for (PriceHistoryData.Candle spine : legData.get(0).getCandles())
        {
            if (spine.openTimestamp + delta <= def.createdMs) continue; // the index did not exist yet
            double open = 0, high = 0, low = 0;
            boolean ok = true;
            for (int i = 0; i < n && ok; i++)
            {
                List<PriceHistoryData.Candle> list = legData.get(i).getCandles();
                while (ptr[i] < list.size() && list.get(ptr[i]).openTimestamp < spine.openTimestamp - tolerance) ptr[i]++;
                if (ptr[i] >= list.size() || Math.abs(list.get(ptr[i]).openTimestamp - spine.openTimestamp) > tolerance) { ok = false; break; }
                PriceHistoryData.Candle c = list.get(ptr[i]);
                PriceHistoryData d = legData.get(i);
                int q = def.legs().get(i).quantity();
                open += q * d.toRealPrice(c.open);
                // outer bound: a positive leg at its high makes the index high, a negative leg at its low does
                high += q * d.toRealPrice(q > 0 ? c.high : c.low);
                low += q * d.toRealPrice(q > 0 ? c.low : c.high);
            }
            if (!ok) continue;
            high = Math.max(high, open);
            low = Math.min(low, open);
            out.add(new PriceHistoryData.Candle(spine.openTimestamp, Math.round(open * scale), Math.round(high * scale),
                    Math.round(low * scale), 0f, spine.gameTime));
        }
        if (out.isEmpty()) return null;
        // the close of a candle is the open of the next: the range has to contain it
        for (int i = 0; i < out.size() - 1; i++)
        {
            PriceHistoryData.Candle c = out.get(i);
            long close = out.get(i + 1).open;
            c.high = Math.max(c.high, Math.max(c.open, close));
            c.low = Math.min(c.low, Math.min(c.open, close));
        }
        // keep the extremes the newest candle collected so far across a recompute
        PriceHistoryData.Candle newest = out.getLast();
        if (previous != null && !previous.getCandles().isEmpty() && previous.getCandles().getLast().openTimestamp == newest.openTimestamp)
        {
            newest.high = Math.max(newest.high, previous.getCandles().getLast().high);
            newest.low = Math.min(newest.low, previous.getCandles().getLast().low);
        }
        return new PriceHistoryData(getItemID(), scale, out, newest.open); // live price is written by getPriceHistoryData once the legs have one
    }
}
