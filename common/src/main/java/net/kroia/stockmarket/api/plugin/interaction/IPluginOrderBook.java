package net.kroia.stockmarket.api.plugin.interaction;

import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.modutilities.Tuple;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public interface IPluginOrderBook {
    /**
     * Gets all buy orders, currently in the order book.
     * @return List of all orders in the book.
     */
    @NotNull List<Order> getBuyOrders();
    /**
     * Gets all sell orders, currently in the order book.
     * @return List of all orders in the book.
     */
    @NotNull List<Order> getSellOrders();

    /**
     * Gets all orders, that are created since the last update.
     * @return List of new orders.
     */
    @NotNull List<Order> getNewOrders();

    /**
     * Gets the total volume of orders in the book,
     * between the given price range (inclusive).
     * Prices are defined as real price, not the internal unscaled price.
     * Meaning it can be 0.1f while the internal price is 10 (if scale is 100).
     * @param minPrice Minimum price (inclusive)
     * @param maxPrice Maximum price (inclusive)
     * @return Total volume of orders in the given price range.
     *         The volume is also scaled.
     *         For Items that can be traded in fractions, the volume can be a fraction of 1.
     */
    float getRealVolume(double minPrice, double maxPrice);

    /**
     * Gets the total volume of orders at the given price.
     * @param backendPrice The price to get the volume at.
     *                     This is the internal unscaled price value!
     * @return Total volume of orders at the given price.
     */
    float getRealVolume(long backendPrice);

    float getRealVirtualVolume(long backendPrice);

    /**
     * Like {@link #getRealVolume(double, double)}, but only counts the virtual orderbook depth.
     * Resting limit orders (for example player orders) are not included.
     * <p>
     * The sign follows the same convention as {@link #getRealVolume(double, double)}:
     * positive for buy-side depth, negative for sell-side depth.
     * <p>
     * Default: {@code 0}, meaning "no virtual depth information available". There is no
     * way to derive this from the other methods of this interface (the per-level
     * {@link #getRealVirtualVolume(long)} would need a real-to-backend price conversion
     * that is not exposed here), and throwing would turn a missing override into a runtime
     * crash. Returning 0 keeps callers that size orders from virtual depth safely inert.
     * Implementers that back a real orderbook MUST override this for accurate
     * virtual-depth sizing.
     *
     * @param minPrice Minimum real price (inclusive)
     * @param maxPrice Maximum real price (inclusive)
     * @return Signed virtual volume in the given price range, or {@code 0} if the
     *         implementation does not provide virtual-depth information.
     */
    default float getRealVirtualVolume(double minPrice, double maxPrice)
    {
        return 0;
    }

    /**
     * Exact virtual volume a market order must consume to move the price from the current market
     * price to {@code targetRealPrice}, read level by level the way the matching engine walks the
     * book (including the depth memory outside the orderbook window). Only the side the order eats
     * is counted: asks for a target above the price, bids for a target below. Resting limit orders
     * are not counted (the walk would fill them too, so the real move is never larger).
     * <p>
     * A market order of exactly this size ends at or before the target; use it to size orders that
     * must not overshoot.
     * <p>
     * Default: {@code 0} ("no depth information"), which keeps order sizing callers inert.
     *
     * @param targetRealPrice the real price the order should move the market to
     * @param capReal         stop counting once this many real items are reached (the caller's order
     *                        limit); {@link Double#POSITIVE_INFINITY} = no cap
     * @return signed real volume: negative = ask volume a buy consumes (target above the price),
     *         positive = bid volume a sell consumes (target below), 0 if the target is the current
     *         price or there is no volume in between
     */
    default float getRealVirtualVolumeToPrice(double targetRealPrice, double capReal)
    {
        return 0;
    }

    /**
     * SM-334: the virtual volume "available" to a market order towards {@code targetRealPrice}: starting at the
     * current market price, walk one price level at a time in that direction (asks for a target above the price,
     * bids for one below), skip empty levels up to the first level that holds volume, however deep, and sum that
     * level and the next {@code levels - 1} levels. Read the way the matching walk reads the book (incl. the depth
     * memory), like {@link #getRealVirtualVolumeToPrice}; the search and the sum stop at the target. Resting limit
     * orders are not counted.
     * <p>
     * Default: {@code 0} ("no depth information"), which keeps order sizing callers inert.
     *
     * @param targetRealPrice the real price an order would move the market towards (direction and search limit)
     * @param levels          number of price levels to sum, counted from the first level with volume
     * @param capReal         stop counting once this many real items are reached; {@link Double#POSITIVE_INFINITY} = no cap
     * @return signed real volume like {@link #getRealVirtualVolumeToPrice}: negative = asks (target above),
     *         positive = bids (target below), 0 if there is no volume up to the target
     */
    default float getRealVirtualAvailableVolume(double targetRealPrice, int levels, double capReal)
    {
        return 0;
    }

    long getRawVolume(long backendPrice);

    float getRawVirtualVolume(long backendPrice);


    /**
     * Gets the price range where it is possible to change the volume of the virtual order-book.
     * @return A tuple containing the minimum and maximum editable price.
     */
    @NotNull Tuple<@NotNull Double,@NotNull  Double> getEditablePriceRange();

    /**
     * Gets the price range where it is possible to change the volume of the virtual order-book,
     * using the internal unscaled price values.
     * @return A tuple containing the minimum and maximum editable price.
     */
    @NotNull Tuple<@NotNull Long,@NotNull  Long> getEditableBackendPriceRange();

    /**
     * Creates a uniform distribution of volume between the given price range (inclusive).
     * The area of the volume distribution is equal to the given volume.
     * @param minPrice Minimum price (inclusive)
     * @param maxPrice Maximum price (inclusive)
     * @param volume Total volume to distribute between the given price range.
     *               The volume is always positive.
     *               The backend will determine the correct sign to match the correct side of the order book (Buy/Sell).
     */
    void setRawVolume(double minPrice, double maxPrice, float volume);

    /**
     * Sets the volume distribution using the given array of volume values.
     * @param backendStartPrice The price at which the first volume value is set.
     *                          This is the internal unscaled price value!
     * @param volume Array of volume values.
     *               Each volume element can be positive or negative but if a negative volume is in the buy side of the order book,
     *               it will be set to 0 and vice versa for the sell side of the order book.
     */
    void setRawVolume(long backendStartPrice, float[] volume);


    /**
     * Adds a uniform distribution of volume between the given price range (inclusive).
     * The area of the added volume distribution is equal to the given volume.
     * @param minPrice Minimum price (inclusive)
     * @param maxPrice Maximum price (inclusive)
     * @param volume Total volume to add between the given price range.
     *               The volume is always positive.
     *               The backend will determine the correct sign to match the correct side of the order book (Buy/Sell).
     */
    void addRawVolume(double minPrice, double maxPrice, float volume);

    /**
     * Adds the volume distribution using the given array of volume values.
     * @param backendStartPrice The price at which the first volume value is added.
     *                          This is the internal unscaled price value!
     * @param volume Array of volume values.
     *               Each volume element can be positive or negative but if a negative volume is in the buy side of the order book,
     *               it will be set to 0 and vice versa for the sell side of the order book.
     */
    void addRawVolume(long backendStartPrice, float[] volume);


    void resetVirtualVolume();

    /**
     * Sets how fast the remembered virtual depth outside the editable range recovers, per side. A factor
     * f &gt; 1 refills that side's missing volume f times faster and removes its excess f times slower;
     * f &lt; 1 the other way round; 1 = the configured recovery half-life. Applied with the other cached
     * manipulations; values stay until set again (or the volume distribution plugin is removed). Default: no-op.
     *
     * @param bidFactor multiplier for the buy side (prices below the editable range)
     * @param askFactor multiplier for the sell side (prices above the editable range)
     */
    default void setVirtualDepthSideFactors(float bidFactor, float askFactor) {}



    /**
     * The provided function is used to calculate the order book volume that is not inside the editable price range,
     * since in that region volume values can not be stored.
     * @param distributionCalculator that takes a price as an input and returns the volume at that price.
     *                                   The volume must be >= 0, The sign will be determined internally to match the correct
     *                                   side of the order book (Buy/Sell).
     *                                   Values <= 0 will be clamped to 0.
     */
    void registerDefaultVolumeDistributionCalculator(IVolumeDistributionCalculator distributionCalculator);

    /**
     * Removes the default volume distribution function from the system.
     */
    void unregisterDefaultVolumeDistributionCalculator(IVolumeDistributionCalculator distributionCalculator);

    /**
     * Gets the volume at the given price
     * The value is based on the IVolumeDistributionCalculator objects
     * <p>
     * #96: the calculators are evaluated centred on the market's fair price
     * ({@link IPluginMarket#getEquilibriumPrice()}: the flow equilibrium, else the default price), not on the
     * current price, so the default depth does not follow a dumped or pumped price. The bid/ask split stays at
     * the current market price.
     *
     * @param pickPrice the real value price at which the volume gets measured
     * @return positive volume for buy orders (below the current price), negative volume for sell orders
     *         (at or above it). The real volume at the given price
     */
    float getDefaultRealVolume(double pickPrice);

    /**
     * Like {@link #getDefaultRealVolume(double)}, but evaluates the volume distribution calculators centred on
     * {@code centerPrice} and splits bid/ask there, instead of the fair price and the current price. Used to
     * read the <i>default</i> book around the market's default price, whatever the price is now (T-208
     * permanent impact capacity). SM-340: only the calculators' static profile
     * ({@link IVolumeDistributionCalculator#getStaticVolume}), so the slow-average wall does not count.
     * <p>
     * Default: falls back to {@link #getDefaultRealVolume(double)}, for implementations that cannot re-centre.
     *
     * @param centerPrice the real market price the distribution is centred on
     * @param pickPrice   the real price at which the volume is measured
     * @return positive volume for buy orders (below {@code centerPrice}), negative for sell orders
     *         (at or above it); real units, per backend price level
     */
    default float getDefaultRealVolumeAround(double centerPrice, double pickPrice)
    {
        return getDefaultRealVolume(pickPrice);
    }

    /**
     * SM-437: the sum of the registered calculators' {@link IVolumeDistributionCalculator#getRevision() revisions}.
     * A change means the default book's static profile changed and measures of it (the NetFlowPlugin's book
     * depth) must be refreshed.
     * <p>
     * Default: 0 (never changes).
     *
     * @return the revision sum
     */
    default long getDefaultVolumeRevision()
    {
        return 0;
    }

    float getDefaultRawVolume(double pickPrice);

    /**
     * Batch variant of {@link #getDefaultRawVolume(double)}.
     * Computes the default raw volume for {@code count} consecutive backend price levels,
     * starting at {@code backendStartPrice}.
     * Loop-invariant values (current market price, fair price, item fraction scale factor) are fetched
     * only once for the whole range, which makes this considerably cheaper than calling
     * {@link #getDefaultRawVolume(double)} once per price level.
     *
     * @param backendStartPrice the first backend (internal unscaled) price level to sample
     * @param count the number of consecutive backend price levels to sample
     * @return an array of length {@code count} where index {@code i} holds the default raw
     *         volume at backend price {@code backendStartPrice + i}.
     *         Positive volume for buy orders (below the current market price),
     *         negative volume for sell orders (at or above the current market price).
     */
    float[] getDefaultRawVolume(long backendStartPrice, int count);

    /**
     * Gets the total capital (volume × price) in the given backend price range.
     * Useful for measuring monetary depth in a price region.
     * @param startPrice the start of the price range (backend/unscaled price)
     * @param endPrice the end of the price range (backend/unscaled price)
     * @return the total capital in the price range
     */
    float getCapital(long startPrice, long endPrice);

    /**
     * Gets all buy orders within the given backend price range.
     * @param startPrice the minimum price (backend/unscaled, inclusive)
     * @param endPrice the maximum price (backend/unscaled, inclusive)
     * @return list of buy orders in the price range
     */
    @NotNull List<Order> getBuyOrders(long startPrice, long endPrice);

    /**
     * Gets all sell orders within the given backend price range.
     * @param startPrice the minimum price (backend/unscaled, inclusive)
     * @param endPrice the maximum price (backend/unscaled, inclusive)
     * @return list of sell orders in the price range
     */
    @NotNull List<Order> getSellOrders(long startPrice, long endPrice);
}
