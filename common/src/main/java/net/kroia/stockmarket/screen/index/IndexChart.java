package net.kroia.stockmarket.screen.index;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.screen.investment.IndexPriceProvider;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.screen.widgets.OrderbookVolumeHistogram;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * SM-470: shows an index in a {@link CandlestickChart} (and its depth in an {@link OrderbookVolumeHistogram}) the way
 * the investment trade view does: candles built from the leg candles ({@link IndexPriceProvider}), depth estimated from
 * the leg books. Subscribes to the leg markets' price streams until {@link #hide}.
 */
public final class IndexChart {
    private IndexChart() {}

    /**
     * Binds the chart (and optionally the histogram) to an index.
     *
     * @param chart the chart
     * @param depth the depth histogram, or null
     * @param def   the index
     * @return the provider to pass to {@link #hide}, or null when a leg has no market (nothing is changed then)
     */
    public static @Nullable IndexPriceProvider show(CandlestickChart chart, @Nullable OrderbookVolumeHistogram depth, IndexDefinition def) {
        List<ClientMarket> legs = new ArrayList<>();
        for (IndexDefinition.Leg l : def.legs()) {
            ClientMarket m = IndexClient.market(l.item());
            if (m == null) return null;
            legs.add(m);
        }
        for (ClientMarket m : legs) m.subscribeToMarketPriceUpdate();
        IndexPriceProvider provider = new IndexPriceProvider(def, legs);
        boolean signed = false;
        for (IndexDefinition.Leg l : def.legs()) signed |= l.quantity() < 0;
        chart.setAllowNegativePrices(signed);
        chart.setPriceDataProvider(provider);
        if (depth != null) {
            List<OrderbookVolumeHistogram.IndexLeg> hist = new ArrayList<>();
            for (int i = 0; i < legs.size(); i++) {
                IndexDefinition.Leg l = def.legs().get(i);
                hist.add(new OrderbookVolumeHistogram.IndexLeg(legs.get(i), l.quantity(), ClientMarketManager.marketStack(l.item()).getHoverName().getString()));
            }
            depth.setIndex(hist);
        }
        return provider;
    }

    /**
     * Unbinds the chart again and drops the leg subscriptions.
     *
     * @param chart    the chart
     * @param depth    the histogram passed to {@link #show}, or null
     * @param provider what {@link #show} returned; null = nothing to do
     */
    public static void hide(CandlestickChart chart, @Nullable OrderbookVolumeHistogram depth, @Nullable IndexPriceProvider provider) {
        if (provider == null) return;
        for (ClientMarket m : provider.legs()) m.unsubscribeFromMarketPriceUpdate();
        chart.setPriceDataProvider(null);
        chart.setAllowNegativePrices(false);
        if (depth != null) depth.setIndex(null);
    }
}
