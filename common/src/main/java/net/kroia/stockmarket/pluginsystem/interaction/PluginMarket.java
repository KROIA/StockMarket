package net.kroia.stockmarket.pluginsystem.interaction;

import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.api.plugin.interaction.IPluginMarket;
import net.kroia.stockmarket.pluginsystem.plugin.core.cache.MarketCache;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import org.jetbrains.annotations.NotNull;

public class PluginMarket implements IPluginMarket
{
    private final IServerMarket serverMarket;
    private final MarketCache cache;


    public PluginMarket(@NotNull IServerMarket serverMarket,
                        @NotNull MarketCache cache)
    {
        this.serverMarket = serverMarket;
        this.cache = cache;
    }


    @Override
    public @NotNull ItemID getMarketID() {
        return serverMarket.getItemID();
    }

    /** {@inheritDoc} {@code MarketSettings.maxOrderVolume} is stored in real items, so it is returned as-is. */
    @Override
    public double getMaxRealOrderVolume()
    {
        return serverMarket.getSettings().maxOrderVolume;
    }

    /*@Override
    public int getStreamPacketSendTickInterval() {
        return 0;
    }

    @Override
    public void setStreamPacketSendTickInterval(int interval) {

    }*/

    @Override
    public double getDefaultRealPrice() {
        return MarketManager.convertToRealAmountStatic(serverMarket.getDefaultPrice());
    }

    /**
     * Applies a permanent default-price change directly to the market settings
     * (not cache-buffered — see the interface Javadoc). Non-positive or non-finite
     * values are ignored defensively so a broken plugin can never zero a market.
     */
    @Override
    public void setDefaultRealPrice(double defaultRealPrice) {
        if (!(defaultRealPrice > 0) || Double.isInfinite(defaultRealPrice)) return;
        serverMarket.getSettings().defaultPrice = MarketManager.convertToRawAmountStatic(defaultRealPrice);
    }

    @Override
    public double getPrice() {
        return MarketManager.convertToRealAmountStatic(serverMarket.getCurrentMarketPrice());
    }

    /*@Override
    public float getPriceOf(TradingPair pair) {
        return 0;
    }*/

    @Override
    public double convertBackendPriceToRealPrice(long backendPrice) {
        return MarketManager.convertToRealAmountStatic(backendPrice);
    }

    @Override
    public long convertRealPriceToBackendPrice(double realPrice) {
        return MarketManager.convertToRawAmountStatic(realPrice);
    }

    @Override
    public void setTargetPrice(double targetPrice)
    {
        cache.setNextTargetPrice(targetPrice);
    }

    @Override
    public double getPreviousTargetPrice() {
        return cache.getLastTargetPrice();
    }

    @Override
    public double getTargetPrice() {
        return cache.getNextTargetPrice();
    }

    @Override
    public void addToTargetPrice(double delta) {
        cache.addToNextTargetPrice(delta);
    }

    /** {@inheritDoc} Buffered in the market cache, rolled over by {@link MarketCache#apply()}. */
    @Override
    public void setEquilibriumPrice(double equilibriumPrice) {
        cache.setNextEquilibrium(equilibriumPrice);
    }

    /** {@inheritDoc} */
    @Override
    public double getEquilibriumPrice() {
        double e = cache.getEquilibrium();
        return Double.isNaN(e) ? getDefaultRealPrice() : e;
    }

    /** {@inheritDoc} */
    @Override
    public boolean isTargetPriceSetThisTick() {
        return cache.isTargetSetThisTick();
    }

    @Override
    public long placeOrder(double amount, double price) {
        Order order = new Order(serverMarket.getItemID(), Order.Type.LIMIT,
                MarketManager.convertToRawAmountStatic(amount), convertRealPriceToBackendPrice(price), System.currentTimeMillis());
        cache.addLimitOrder(order);
        return order.getTime();
    }

    @Override
    public void placeOrder(double amount) {
        cache.addMarketOrder(amount);
    }

    @Override
    public float getNaturalAbundance() {
        return serverMarket.getSettings().naturalAbundance;
    }

    @Override
    public double getNetPlayerItemFlow() {
        return MarketManager.convertToRealAmountStatic(serverMarket.getNetPlayerItemFlow());
    }

    /** {@inheritDoc} Non-finite values are ignored. */
    @Override
    public void setNetPlayerItemFlow(double netPlayerItemFlow) {
        if (Double.isNaN(netPlayerItemFlow) || Double.isInfinite(netPlayerItemFlow)) return;
        serverMarket.setNetPlayerItemFlow(MarketManager.convertToRawAmountStatic(netPlayerItemFlow));
    }

    /** {@inheritDoc} Summed by the master's InvestmentManager; 0 where it does not exist (slaves, offline). */
    @Override
    public double getOpenInterestLong() {
        return MarketManager.convertToRealAmountStatic(openInterest()[0]);
    }

    /** {@inheritDoc} Summed by the master's InvestmentManager; 0 where it does not exist (slaves, offline). */
    @Override
    public double getOpenInterestShort() {
        return MarketManager.convertToRealAmountStatic(openInterest()[1]);
    }

    /** @return {@code {long, short}} raw open interest of this market, zeros without an InvestmentManager */
    private long[] openInterest() {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend == null || backend.INVESTMENT_MANAGER == null) return new long[2];
        return backend.INVESTMENT_MANAGER.getOpenInterest(serverMarket.getItemID());
    }

    @Override
    public double getFadedNetPlayerItemFlow() {
        return MarketManager.convertToRealAmountStatic(Math.round(serverMarket.getFadedNetPlayerItemFlow()));
    }

    /** {@inheritDoc} Non-finite values are ignored. */
    @Override
    public void setFadedNetPlayerItemFlow(double fadedNetPlayerItemFlow) {
        if (Double.isNaN(fadedNetPlayerItemFlow) || Double.isInfinite(fadedNetPlayerItemFlow)) return;
        serverMarket.setFadedNetPlayerItemFlow(MarketManager.convertToRawAmountStatic(fadedNetPlayerItemFlow));
    }



    @Override
    public boolean isMarketOpen() {
        // Open = not under maintenance AND inside trading hours.
        return !serverMarket.isUnderMaintenance() && serverMarket.isTradingOpen();
    }

    /** {@inheritDoc} Delegates to the underlying {@link net.kroia.stockmarket.stockmarket.market.MarketSettings#virtualOrderbookEnabled} flag. */
    @Override
    public boolean isVirtualOrderbookEnabled() {
        return serverMarket.getSettings().virtualOrderbookEnabled;
    }

    /** {@inheritDoc} */
    @Override
    public void clearVirtualOrderbook() {
        serverMarket.clearVirtualOrderbook();
    }

    /** {@inheritDoc} */
    @Override
    public void resetVirtualOrderbook() {
        serverMarket.resetVirtualOrderbook();
    }

    @Override
    public float getCurrentCandleTradedVolume() {
        return serverMarket.getCurrentCandleTradedVolume();
    }
}
