package net.kroia.stockmarket.stockmarket.market.core;

import net.kroia.stockmarket.stockmarket.market.core.order.Order;

/**
 * Receives every fill of an investment order (see {@link Order#isInvestmentOrder()}), for the taker
 * and for the resting side. Implemented by the investment manager; the matching engine only reports,
 * it holds no investment logic.
 *
 * <p>Calls are made on the server thread at the end of {@link MatchingEngine#update(long)}, after the
 * whole matching pass, so the listener may place or cancel orders without disturbing the pass. A taker is
 * reported once per matched order with the sum of its fills; a resting order once per fill.</p>
 */
public interface IInvestmentFillListener
{
    /**
     * @param order        the investment order that was filled (already updated with this fill)
     * @param filledVolume raw volume filled in this report, positive for a buy and negative for a sell
     *                     (same sign convention as {@link Order#getFilledVolume()})
     * @param money        raw money moved in this report, negative for a buy (paid) and positive for a
     *                     sell (received); nothing is booked in any bank account
     */
    void onInvestmentFill(Order order, long filledVolume, long money);
}
