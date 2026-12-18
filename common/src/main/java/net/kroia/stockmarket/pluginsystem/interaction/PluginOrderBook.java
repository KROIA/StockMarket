package net.kroia.stockmarket.pluginsystem.interaction;

import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.plugin.interaction.IPluginOrderBook;
import net.kroia.stockmarket.api.plugin.interaction.IVolumeDistributionCalculator;
import net.kroia.stockmarket.pluginsystem.plugin.core.cache.MarketCache;
import net.kroia.stockmarket.pluginsystem.plugin.core.cache.VirtualOrderBookCache;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.Orderbook;
import net.kroia.stockmarket.stockmarket.market.core.VirtualOrderbook;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.modutilities.Tuple;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

public class PluginOrderBook implements IPluginOrderBook
{
    private static StockMarketModBackend.ServerInstances BACKEND_INSTANCES;
    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        BACKEND_INSTANCES = backend;
    }



    private final ServerMarket serverMarket;
    private final Orderbook orderbook;
    private final MarketCache cache;

    private final List<IVolumeDistributionCalculator> volumeDistributionCalculators = new ArrayList<>();


    public PluginOrderBook(@NotNull ServerMarket serverMarket,
                        @NotNull MarketCache cache)
    {
        this.serverMarket = serverMarket;
        this.orderbook = serverMarket.getOrderbook();
        // #96: set before the provider is registered, the provider reads the fair price through the cache
        this.cache = cache;
        // Register the default-volume provider used to fill the VirtualOrderbook with virtual liquidity
        // on re-center (large price moves) and reset.
        // Contract of test_setDefaultVolumeProviderFunction: REAL price in -> REAL volume out.
        // ServerMarket.defaultVolumeProvider(long) adapts this to the raw VirtualOrderbook contract
        // (backend price in -> raw volume out) by converting the backend price to a real price before
        // invoking this function and scaling the returned real volume up to raw volume.
        // Therefore no raw/real conversion must be done here.
        serverMarket.test_setDefaultVolumeProviderFunction(this::getDefaultRealVolume);
        //serverMarket.test_resetVirtualOrderBookVolume();
    }

    @Override
    public @NotNull List<Order> getBuyOrders() {
        return orderbook.getBuyOrders().stream().toList();
    }

    @Override
    public @NotNull List<Order> getSellOrders() {
        return orderbook.getSellOrders().stream().toList();
    }

    @Override
    public @NotNull List<Order> getNewOrders() {
        return serverMarket.getIncomingOrders();
    }

    @Override
    public float getRealVolume(double minPrice, double maxPrice) {
        if(minPrice > maxPrice)
        {
            double tmp = minPrice;
            minPrice = maxPrice;
            maxPrice = tmp;
        }
        return orderbook.getRealVolume(minPrice, maxPrice);
    }

    @Override
    public float getRealVirtualVolume(double minPrice, double maxPrice) {
        if(minPrice > maxPrice)
        {
            double tmp = minPrice;
            minPrice = maxPrice;
            maxPrice = tmp;
        }
        return orderbook.getRealVirtualVolume(minPrice, maxPrice);
    }

    /** {@inheritDoc} Counts from the orderbook's raw current price, where the matching walk starts. */
    @Override
    public float getRealVirtualVolumeToPrice(double targetRealPrice, double capReal) {
        long from = serverMarket.getCurrentMarketPrice();
        long to = Math.max(1, MarketManager.convertToRawAmountStatic(targetRealPrice)); // sells stop at price 1
        if (to == from)
            return 0;
        boolean up = to > from;
        long cap = Double.isFinite(capReal) ? MarketManager.convertToRawAmountStatic(capReal) : Long.MAX_VALUE;
        float real = (float) MarketManager.convertToRealAmountStatic(orderbook.getRawVirtualSideVolume(from, to, up, cap));
        return up ? -real : real;
    }

    /** {@inheritDoc} SM-334: searches from the orderbook's raw current price, where the matching walk starts. */
    @Override
    public float getRealVirtualAvailableVolume(double targetRealPrice, int levels, double capReal) {
        long from = serverMarket.getCurrentMarketPrice();
        long to = Math.max(1, MarketManager.convertToRawAmountStatic(targetRealPrice)); // sells stop at price 1
        if (to == from || levels <= 0)
            return 0;
        boolean up = to > from;
        long first = orderbook.findVirtualVolume(from, to, up);
        if (first == VirtualOrderbook.NO_VOLUME)
            return 0;
        long last = up ? Math.min(to, first + levels - 1) : Math.max(to, first - levels + 1);
        long cap = Double.isFinite(capReal) ? MarketManager.convertToRawAmountStatic(capReal) : Long.MAX_VALUE;
        float real = (float) MarketManager.convertToRealAmountStatic(orderbook.getRawVirtualSideVolume(first, last, up, cap));
        return up ? -real : real;
    }

    @Override
    public float getRealVolume(long backendPrice) {
        return (float)MarketManager.convertToRealAmountStatic(orderbook.getRawVolume(backendPrice));
    }

    @Override
    public float getRealVirtualVolume(long backendPrice)
    {
        float rawVirtualValue = orderbook.getRawVirtualVolume(backendPrice);
        int scaleFactor = BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        return rawVirtualValue/scaleFactor;
    }

    @Override
    public long getRawVolume(long backendPrice)
    {
        return orderbook.getRawVolume(backendPrice);
    }

    @Override
    public float getRawVirtualVolume(long backendPrice)
    {
        return orderbook.getRawVirtualVolume(backendPrice);
    }

    @Override
    public @NotNull Tuple<@NotNull Double, @NotNull Double> getEditablePriceRange() {
        return orderbook.getEditableRealPriceRange();
    }

    @Override
    public @NotNull Tuple<@NotNull Long, @NotNull Long> getEditableBackendPriceRange() {
        return orderbook.getEditableRawPriceRange();
    }

    @Override
    public void setRawVolume(double minPrice, double maxPrice, float volume) {
        cache.addManipulation(minPrice, maxPrice, volume, VirtualOrderBookCache.ManipulationOperator.SET);
    }

    @Override
    public void setRawVolume(long backendStartPrice, float[] volume) {
        cache.addManipulation(backendStartPrice, volume, VirtualOrderBookCache.ManipulationOperator.SET);
    }

    @Override
    public void addRawVolume(double minPrice, double maxPrice, float volume) {
        cache.addManipulation(minPrice, maxPrice, volume, VirtualOrderBookCache.ManipulationOperator.ADD);
    }

    @Override
    public void addRawVolume(long backendStartPrice, float[] volume) {
        cache.addManipulation(backendStartPrice, volume, VirtualOrderBookCache.ManipulationOperator.ADD);
    }

    @Override
    public void resetVirtualVolume()
    {
        cache.resetVirtualVolume();
    }

    @Override
    public void setVirtualDepthSideFactors(float bidFactor, float askFactor) {
        cache.setVirtualDepthSideFactors(bidFactor, askFactor);
    }

    @Override
    public void registerDefaultVolumeDistributionCalculator(IVolumeDistributionCalculator distributionCalculator) {
        volumeDistributionCalculators.add(distributionCalculator);
    }

    @Override
    public void unregisterDefaultVolumeDistributionCalculator(IVolumeDistributionCalculator distributionCalculator) {
        volumeDistributionCalculators.remove(distributionCalculator);
    }

    /**
     * Shared distribution evaluation used by the single-price and batch default-volume methods.
     * Sums the absolute volumes of all registered distribution calculators, evaluated around
     * {@code centerPrice}, and applies the buy/sell sign convention at the market price (positive
     * below it, negative at or above it).
     *
     * @param centerPrice the real price the calculators centre their distribution on
     * @param currentMarketPrice the real price the bid/ask split is made at (loop-invariant, fetched by the caller)
     * @param pickPrice the real value price at which the volume gets measured
     * @param staticOnly SM-340: true = {@link IVolumeDistributionCalculator#getStaticVolume} (no history terms)
     * @return the signed real volume at the given price
     */
    private float computeDefaultRealVolume(double centerPrice, float currentMarketPrice, double pickPrice, boolean staticOnly)
    {
        float volume = 0;
        for(IVolumeDistributionCalculator distributionCalculator : volumeDistributionCalculators)
        {
            volume += Math.abs(staticOnly ? distributionCalculator.getStaticVolume(centerPrice, pickPrice)
                    : distributionCalculator.getVolume(centerPrice, pickPrice));
        }
        if(currentMarketPrice > pickPrice)
            return volume;
        return -volume;
    }

    /**
     * #96: the price the default depth is centred on: the market's fair price, i.e. the flow equilibrium E
     * ({@link net.kroia.stockmarket.api.plugin.interaction.IPluginMarket#getEquilibriumPrice()}), which is the
     * default price D while no plugin publishes an equilibrium (NetFlowPlugin removed or disabled).
     * <p>
     * Centring on the last traded price instead let a dump drag the whole default book (and, through the
     * calculator's D / P normalisation, thousands of times its depth) down to the crashed price, where the
     * dumped items could be bought back for almost nothing: a money printer.
     *
     * @param currentMarketPrice the current real market price, used only if the fair price is not positive
     * @return the real centre price, &gt; 0 unless the market price is not either
     */
    private double depthCenter(float currentMarketPrice)
    {
        double fair = cache.getPluginMarket().getEquilibriumPrice();
        return fair > 0 ? fair : currentMarketPrice;
    }

    /**
     * {@inheritDoc}
     * #96: the distribution is centred on the market's fair price ({@link #depthCenter}), the bid/ask split
     * is at the current market price.
     */
    @Override
    public float getDefaultRealVolume(double pickPrice)
    {
        float currentMarketPrice = (float)MarketManager.convertToRealAmountStatic(serverMarket.getCurrentMarketPrice());
        return computeDefaultRealVolume(depthCenter(currentMarketPrice), currentMarketPrice, pickPrice, false);
    }
    /**
     * {@inheritDoc} Evaluates the registered calculators' static profile ({@link IVolumeDistributionCalculator#getStaticVolume},
     * SM-340: without the slow-average wall) centred on {@code centerPrice} and splits bid/ask there.
     */
    @Override
    public float getDefaultRealVolumeAround(double centerPrice, double pickPrice)
    {
        return computeDefaultRealVolume((float) centerPrice, (float) centerPrice, pickPrice, true);
    }

    /** {@inheritDoc} */
    @Override
    public long getDefaultVolumeRevision()
    {
        long sum = 0;
        for (IVolumeDistributionCalculator c : volumeDistributionCalculators)
            sum += c.getRevision();
        return sum;
    }

    @Override
    public float getDefaultRawVolume(double pickPrice)
    {
        return getDefaultRealVolume(pickPrice) * BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
    }

    /**
     * Batch variant of {@link #getDefaultRawVolume(double)} for a contiguous backend price range.
     * The current market price, the depth centre ({@link #depthCenter}) and the item fraction scale
     * factor are fetched once for the whole range instead of once per price level, avoiding the
     * per-call overhead of the single-price method in hot loops.
     *
     * @param backendStartPrice the first backend (internal unscaled) price level to sample
     * @param count the number of consecutive backend price levels to sample
     * @return array of length {@code count}; index {@code i} holds the default raw volume
     *         at backend price {@code backendStartPrice + i}
     */
    @Override
    public float[] getDefaultRawVolume(long backendStartPrice, int count)
    {
        if(count <= 0)
            return new float[0];

        // Hoist all loop-invariant lookups out of the per-price-level loop.
        float currentMarketPrice = (float)MarketManager.convertToRealAmountStatic(serverMarket.getCurrentMarketPrice());
        double center = depthCenter(currentMarketPrice);
        int scaleFactor = BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();

        float[] volumes = new float[count];
        for(int i = 0; i < count; i++)
        {
            double pickPrice = MarketManager.convertToRealAmountStatic(backendStartPrice + i);
            volumes[i] = computeDefaultRealVolume(center, currentMarketPrice, pickPrice, false) * scaleFactor;
        }
        return volumes;
    }

    @Override
    public float getCapital(long startPrice, long endPrice) {
        return orderbook.getCapital(startPrice, endPrice);
    }

    @Override
    public @NotNull List<Order> getBuyOrders(long startPrice, long endPrice) {
        return orderbook.getBuyOrders(startPrice, endPrice);
    }

    @Override
    public @NotNull List<Order> getSellOrders(long startPrice, long endPrice) {
        return orderbook.getSellOrders(startPrice, endPrice);
    }
}
