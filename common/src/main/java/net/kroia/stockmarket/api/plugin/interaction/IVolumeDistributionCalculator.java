package net.kroia.stockmarket.api.plugin.interaction;

public interface IVolumeDistributionCalculator {


    /**
     * Function that defines the volume in the virtual order book for a given real price
     * The real price is the price that has already been scaled, for example: 0.58 Dollar
     *
     * The returned volume defines the amount of virtual buy limit orders (if positive) or
     * the virtual sell limit order (if negative)
     * @param marketPrice, the price the distribution is centred on -> the volume at this position should be around 0.
     *                     #96: the order book passes the market's fair price here (the flow equilibrium, else the
     *                     default price), not the last traded price; the bid/ask sign is applied by the order book
     * @param volumePickPrice, the price on which the volume gets measured and returned
     *                         the returned value can be positive or negative,
     *                         volume below the current market price will always count as positive
     *                         volume above the current market price will always count as negative
     * @return Virtual order book volume at the given price
     */
    float getVolume(double marketPrice, double volumePickPrice);

    /**
     * SM-340: the static depth profile only, without terms that react to the market's recent history (e.g. the
     * slow-average wall of the default volume distribution plugin). Used where the book's normal shape is
     * measured ({@link IPluginOrderBook#getDefaultRealVolumeAround}, the NetFlowPlugin's depth calibration).
     *
     * @param marketPrice     the price the distribution is centred on, see {@link #getVolume}
     * @param volumePickPrice the price on which the volume gets measured
     * @return the static volume at the pick price (default: {@link #getVolume})
     */
    default float getStaticVolume(double marketPrice, double volumePickPrice) {
        return getVolume(marketPrice, volumePickPrice);
    }

    /**
     * SM-437: a counter the calculator bumps whenever its static profile changed in a way the price model must see
     * at once (e.g. the cascade depth grew with the open interest). The NetFlowPlugin re-measures the book when the
     * sum over all calculators ({@link IPluginOrderBook#getDefaultVolumeRevision()}) changes.
     *
     * @return the revision (default: 0, never changes)
     */
    default long getRevision() {
        return 0;
    }

}
