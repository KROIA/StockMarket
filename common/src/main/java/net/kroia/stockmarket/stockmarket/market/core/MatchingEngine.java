package net.kroia.stockmarket.stockmarket.market.core;


import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.InterMarketOrder;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.Consumer;
import java.util.function.LongFunction;

public class MatchingEngine
{
    private static StockMarketModBackend.ServerInstances BACKEND_INSTANCES;
    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        BACKEND_INSTANCES = backend;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Shared types and static depth-consumption methods
    //  Used by both the regular MatchingEngine loop and CrossMarketMatchingEngine.
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Result of consuming depth at a single price level (virtual + real orders).
     * @param volumeConsumed total volume consumed (positive)
     * @param dollarAmount   total dollars exchanged (positive)
     */
    public record DepthConsumeResult(long volumeConsumed, long dollarAmount) {}

    /**
     * Consumes buy-side depth at a specific price level.
     * Fills virtual depth first, then real buy limit orders (FIFO).
     * Handles counterparty bank operations for real orders.
     *
     * <p><b>Counterparty bookkeeping.</b> This runs outside {@code market}'s own
     * {@link #update(long)} loop, so none of the engine's callbacks fire by themselves.
     * Every resting <i>player</i> buy order that is touched here therefore gets, directly
     * on {@code market}:</p>
     * <ul>
     *   <li>a net-flow credit of {@code +fillPotential} — the resting buyer <b>received</b>
     *       items, which is demand, and {@link ServerMarket#addPlayerItemFlow(long)} turns a
     *       positive (received) volume into a negative flow contribution;</li>
     *   <li>{@link ServerMarket#notifyOrderConsumed(Order)} when it is fully filled, or
     *       {@link ServerMarket#notifyOrderCanceled(Order)} when its remainder is dropped
     *       (broke buyer / missing bank account). The cancel notification is what releases
     *       the buyer's still-locked money; dropping the order silently used to leak it.</li>
     * </ul>
     * <p>Virtual depth and bot orders are deliberately not flow-credited: neither is real
     * player supply or demand. The <i>taker</i> side of the trade is credited by the caller,
     * so a player-to-player fill nets to zero on this market.</p>
     *
     * @param market     the market to consume from (supplies the orderbook, the item for
     *                   counterparty bank resolution, and the bookkeeping callbacks)
     * @param price      the price level to consume at
     * @param maxVolume  maximum volume to consume (positive)
     * @return consumed volume and dollar amount received from selling into buy-side
     */
    public static DepthConsumeResult consumeBuySideDepthAtPrice(
            ServerMarket market, long price, long maxVolume, Rounding rounding)
    {
        final Orderbook orderbook = market.getOrderbook();
        final ItemID itemID = market.getItemID();
        long remaining = maxVolume;   // positive, counts down as we sell into buy-side
        long totalConsumed = 0;       // total volume consumed (positive)
        long totalDollars  = 0;       // total dollars received (positive)
        final long SF = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;

        // ── 1. Consume virtual buy-side depth at this price ─────────────────
        long virtualVol = orderbook.getRawVirtualVolumeRounded(price);
        if (virtualVol > 0)
        {
            long toFill = Math.min(remaining, virtualVol);
            // fillVirtual expects negative volume to consume buy-side depth
            long filled = orderbook.fillVirtual(price, -toFill);
            // filled is negative (consumed from buy-side); take absolute value
            long absFilled = Math.abs(filled);
            long cost = rounding.cost(price, absFilled);
            totalConsumed += absFilled;
            totalDollars  += cost;
            remaining     -= absFilled;
        }

        if (remaining <= 0)
            return new DepthConsumeResult(totalConsumed, totalDollars);

        // ── 2. Consume real buy limit orders at this price ──────────────────
        // Snapshot to avoid ConcurrentModificationException
        List<Order> buyOrderSnapshot = new ArrayList<>(orderbook.getBuyLimitOrders());
        // order -> true if its remainder was canceled, false if it was fully consumed.
        // A map (not a list) so an order that is both capped-and-canceled and then
        // reported filled can never be removed or notified twice.
        Map<Order, Boolean> toRemove = new LinkedHashMap<>();

        for (Order buyOrder : buyOrderSnapshot)
        {
            if (remaining <= 0) break;
            if (buyOrder.getStartPrice() != price) continue;

            long fillPotential = Math.min(buyOrder.getRemainingVolume(), remaining);
            if (fillPotential <= 0) continue;

            if (buyOrder.isPlayerOrder())
            {
                // Resolve counterparty bank accounts
                BankPair other = resolveCounterpartyBanksStatic(buyOrder, itemID);
                if (other == null)
                {
                    toRemove.put(buyOrder, true);  // unusable account, cancel the whole order
                    continue;
                }

                long reserved = buyOrder.getOpenMoneyReservation(); // before edit()
                long funds = spendableFunds(other.moneyBank, reserved);
                if (restingFillCost(buyOrder, fillPotential) > funds)
                {
                    fillPotential = affordableVolume(funds, price);
                    toRemove.put(buyOrder, true);  // buyer is broke, cancel remainder
                }

                if (fillPotential <= 0) continue;

                long cost = rounding.cost(buyOrder, fillPotential);
                // Update counterparty order: receives items (+fillPotential), pays money (-cost)
                buyOrder.edit(fillPotential, -cost);
                settle(other.itemBank::deposit, fillPotential);
                payBuy(other.moneyBank, cost, reserved);
                // Flow: the resting buyer received +fillPotential items on THIS market → demand.
                market.addPlayerItemFlow(fillPotential);

                totalConsumed += fillPotential;
                totalDollars  += cost;
                remaining     -= fillPotential;

                if (buyOrder.isFilled())
                    toRemove.putIfAbsent(buyOrder, false);
            }
            else
            {
                // Bot order — no bank operations and no player flow
                long cost = rounding.cost(buyOrder, fillPotential);
                buyOrder.edit(fillPotential, -cost);
                if (buyOrder.isInvestmentOrder()) market.reportInvestmentFill(buyOrder, fillPotential, -cost);

                totalConsumed += fillPotential;
                totalDollars  += cost;
                remaining     -= fillPotential;

                if (buyOrder.isFilled())
                    toRemove.putIfAbsent(buyOrder, false);
            }
        }

        // Deferred removal of consumed/canceled orders, each with the bookkeeping the
        // engine's own loop would have fired (unlock the remainder + save the history record).
        for (Map.Entry<Order, Boolean> e : toRemove.entrySet())
        {
            orderbook.removeOrder(e.getKey());
            if (e.getValue())
                market.notifyOrderCanceled(e.getKey());
            else
                market.notifyOrderConsumed(e.getKey());
        }

        return new DepthConsumeResult(totalConsumed, totalDollars);
    }

    /**
     * Consumes sell-side depth at a specific price level.
     * Fills virtual depth first, then real sell limit orders (FIFO).
     * Handles counterparty bank operations for real orders.
     *
     * <p><b>Counterparty bookkeeping.</b> Mirror image of
     * {@link #consumeBuySideDepthAtPrice}: every resting
     * <i>player</i> sell order touched here is flow-credited on {@code market} with
     * {@code fillPotential}, which is <b>negative</b> on this side (the resting seller
     * <b>gave</b> items away), so it registers as supply. Fully filled orders fire
     * {@link ServerMarket#notifyOrderConsumed(Order)}; orders whose remainder is dropped
     * (out of stock / missing bank account) fire {@link ServerMarket#notifyOrderCanceled(Order)},
     * which unlocks the seller's still-reserved items.</p>
     *
     * @param market         the market to consume from (supplies the orderbook, the item for
     *                       counterparty bank resolution, and the bookkeeping callbacks)
     * @param price          the price level to consume at
     * @param maxVolume      maximum volume to consume (positive)
     * @param availableFunds maximum dollars available to spend (Long.MAX_VALUE for bots)
     * @return consumed volume and dollar amount spent buying from sell-side
     */
    public static DepthConsumeResult consumeSellSideDepthAtPrice(
            ServerMarket market, long price, long maxVolume, long availableFunds, Rounding rounding)
    {
        final Orderbook orderbook = market.getOrderbook();
        final ItemID itemID = market.getItemID();
        long remaining = maxVolume;   // positive, counts down as we buy from sell-side
        long totalConsumed = 0;       // total volume bought (positive)
        long totalDollars  = 0;       // total dollars spent (positive)
        final long SF = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;

        // ── 1. Consume virtual sell-side depth at this price ────────────────
        long virtualVol = orderbook.getRawVirtualVolumeRounded(price);
        if (virtualVol < 0)
        {
            long maxByFunds;
            if (price <= 0 || availableFunds >= Long.MAX_VALUE / SF)
                maxByFunds = remaining;
            else
                maxByFunds = rounding.affordable(availableFunds, price);

            long toFill = Math.min(remaining, Math.min(Math.abs(virtualVol), maxByFunds));
            if (toFill > 0)
            {
                // fillVirtual expects positive volume to consume sell-side depth
                long filled = orderbook.fillVirtual(price, toFill);
                // filled is positive (bought from sell-side)
                long absFilled = Math.abs(filled);
                long cost = rounding.cost(price, absFilled);
                totalConsumed  += absFilled;
                totalDollars   += cost;
                remaining      -= absFilled;
                availableFunds -= cost;
            }
        }

        if (remaining <= 0)
            return new DepthConsumeResult(totalConsumed, totalDollars);

        // ── 2. Consume real sell limit orders at this price ─────────────────
        // Snapshot to avoid ConcurrentModificationException
        List<Order> sellOrderSnapshot = new ArrayList<>(orderbook.getSellLimitOrders());
        // order -> true if its remainder was canceled, false if it was fully consumed (see buy side).
        Map<Order, Boolean> toRemove = new LinkedHashMap<>();

        for (Order sellOrder : sellOrderSnapshot)
        {
            if (remaining <= 0 || availableFunds <= 0) break;
            if (sellOrder.getStartPrice() != price) continue;

            // sellOrder.getRemainingVolume() is negative for sells
            // fillPotential is negative (sell-side convention)
            long fillPotential = -Math.min(-sellOrder.getRemainingVolume(), remaining);
            if (fillPotential >= 0) continue;

            if (sellOrder.isPlayerOrder())
            {
                // Resolve counterparty (seller) bank accounts
                BankPair other = resolveCounterpartyBanksStatic(sellOrder, itemID);
                if (other == null)
                {
                    toRemove.put(sellOrder, true);  // unusable account, cancel the whole order
                    continue;
                }

                // Cap fill to what the seller actually has in stock
                long sellerStock = other.itemBank.getTotalBalance();
                if (sellerStock < -fillPotential)
                {
                    fillPotential = -sellerStock;   // partial — seller is out of stock
                    toRemove.put(sellOrder, true);  // cancel remainder of sell order
                }

                // Cap fill to what the buyer can still afford
                if (availableFunds < rounding.copy().cost(sellOrder, -fillPotential))
                {
                    fillPotential = -Math.min(-fillPotential, sellOrder.isPlayerOrder() || sellOrder.isInvestmentOrder()
                            ? affordableVolume(availableFunds, price) : rounding.affordable(availableFunds, price));
                }

                if (fillPotential >= 0) continue;

                long cost = -rounding.cost(sellOrder, -fillPotential); // negative like fillPotential
                sellOrder.edit(fillPotential, -cost);
                settle(other.itemBank::withdrawLockedPrefered, -fillPotential);
                settle(other.moneyBank::deposit, -cost);
                // Flow: fillPotential is negative here — the resting seller GAVE items
                // away on THIS market → supply.
                market.addPlayerItemFlow(fillPotential);

                long absConsumed = -fillPotential;
                long absCost     = -cost;
                totalConsumed  += absConsumed;
                totalDollars   += absCost;
                remaining      -= absConsumed;
                availableFunds -= absCost;

                if (sellOrder.isFilled())
                    toRemove.putIfAbsent(sellOrder, false);
            }
            else
            {
                // Bot order — no bank operations and no player flow
                if (availableFunds < rounding.copy().cost(sellOrder, -fillPotential))
                    fillPotential = -Math.min(-fillPotential, sellOrder.isPlayerOrder() || sellOrder.isInvestmentOrder()
                            ? affordableVolume(availableFunds, price) : rounding.affordable(availableFunds, price));

                if (fillPotential >= 0) continue;

                long cost = -rounding.cost(sellOrder, -fillPotential); // negative like fillPotential
                sellOrder.edit(fillPotential, -cost);
                if (sellOrder.isInvestmentOrder()) market.reportInvestmentFill(sellOrder, fillPotential, -cost);

                long absConsumed = -fillPotential;
                long absCost     = -cost;
                totalConsumed  += absConsumed;
                totalDollars   += absCost;
                remaining      -= absConsumed;
                availableFunds -= absCost;

                if (sellOrder.isFilled())
                    toRemove.putIfAbsent(sellOrder, false);
            }
        }

        // Deferred removal of consumed/canceled orders, each with the bookkeeping the
        // engine's own loop would have fired (unlock the remainder + save the history record).
        for (Map.Entry<Order, Boolean> e : toRemove.entrySet())
        {
            orderbook.removeOrder(e.getKey());
            if (e.getValue())
                market.notifyOrderCanceled(e.getKey());
            else
                market.notifyOrderConsumed(e.getKey());
        }

        return new DepthConsumeResult(totalConsumed, totalDollars);
    }

    /**
     * Returns the total matchable volume at a price level (virtual + real limit orders).
     *
     * @param orderbook the orderbook to query
     * @param price     the price level
     * @param isBuySide true for buy-side depth (positive), false for sell-side (positive result either way)
     * @return total matchable volume at this price (always positive or zero)
     */
    public static long getMatchableVolume(Orderbook orderbook, long price, boolean isBuySide)
    {
        long total = 0;
        long virtualVol = orderbook.getRawVirtualVolumeRounded(price);

        if (isBuySide)
        {
            // Buy-side virtual depth is positive
            if (virtualVol > 0)
                total += virtualVol;

            // Count real buy limit orders at this price
            for (Order order : orderbook.getBuyLimitOrders())
            {
                if (order.getStartPrice() == price)
                    total += order.getRemainingVolume();  // positive for buy orders
            }
        }
        else
        {
            // Sell-side virtual depth is negative; return absolute value
            if (virtualVol < 0)
                total += Math.abs(virtualVol);

            // Count real sell limit orders at this price
            for (Order order : orderbook.getSellLimitOrders())
            {
                if (order.getStartPrice() == price)
                    total += Math.abs(order.getRemainingVolume());  // negative for sell orders, take abs
            }
        }

        return total;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Cross-market bilateral matching (static entry point)
    //  Walks both orderbooks simultaneously — have-market buy-side DOWN,
    //  want-market sell-side UP. Uses the shared depth-consumption methods above.
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Executes a limit inter-market order using bilateral depth walking.
     *
     * <p>Algorithm overview:</p>
     * <ol>
     *   <li>Start at current market prices for both markets</li>
     *   <li>Check cross rate: if wantPrice * SF / havePrice &gt; limit, stop</li>
     *   <li>Sell have-items into buy-side depth (if money buffer needs funding)</li>
     *   <li>Buy want-items from sell-side depth (using money buffer)</li>
     *   <li>Advance prices when depth exhausted at current level</li>
     *   <li>Update both market prices atomically at end</li>
     *   <li>Persist state on order (transactionMoneyBalance, remaining volumes)</li>
     * </ol>
     *
     * <p>Money flows through {@link InterMarketOrder#getTransactionMoneyBalance()} as a
     * dollar buffer — sells deposit here, buys withdraw. No temporary Order objects are
     * created. On completion/cancellation, the remaining buffer is deposited to the
     * player's money bank by ServerMarketManager.</p>
     *
     * <h2>Stop Conditions</h2>
     * <ol>
     *   <li>Cross rate at current price pair exceeds crossMarketLimitPrice</li>
     *   <li>Want-item target volume reached (order filled)</li>
     *   <li>Have-item locked volume exhausted (sell budget spent)</li>
     *   <li>No depth on either side</li>
     * </ol>
     *
     * @param order             the inter-market limit order to execute
     * @param haveMarket        market for the "sell" item (sell into buy-side depth, price walks DOWN)
     * @param wantMarket        market for the "buy" item (buy from sell-side depth, price walks UP)
     * @param playerBankAccount player's bank account (null for bot orders)
     * @param tradingCurrencyID the money item ID used as intermediary
     * @return FILLED if target volume reached, PARTIAL_FILL if some progress made,
     *         SKIPPED if cross rate is unfavorable at current prices
     */
    public static InterMarketExecutor.ExecutionResult executeCrossMarketLimitOrder(
            InterMarketOrder order,
            ServerMarket haveMarket,
            ServerMarket wantMarket,
            @Nullable IServerBankAccount playerBankAccount,
            ItemID tradingCurrencyID)
    {
        final long SF = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;

        // Sample starting prices: sell into buy-side (price walks DOWN), buy from sell-side (price walks UP)
        long haveSamplePrice = haveMarket.getCurrentMarketPrice();
        long wantSamplePrice  = wantMarket.getCurrentMarketPrice();

        // Read order state (persisted across ticks for partial fills)
        long wantTargetVolume      = order.getBuyOrder().getRemainingVolume();            // positive, items still to buy
        long haveLockedVolume     = Math.abs(order.getSellOrder().getRemainingVolume()); // positive, items still available to sell
        long crossMarketLimitPrice = order.getCrossRateLimit();
        long transactionMoneyBalance = order.getTransactionMoneyBalance();

        // Track whether any progress was made this tick
        boolean madeProgress = false;
        long lastHaveFillPrice = haveSamplePrice;
        long lastWantFillPrice = wantSamplePrice;

        // Main loop. Per-tick work guard only: empty levels are skipped in one step, so each
        // iteration consumes depth; an unfinished order keeps walking from there next tick.
        Rounding sellMoney = new Rounding(false), buyMoney = new Rounding(true); // SM-554: once per tick and leg
        int timeout = 10000;
        while (timeout-- > 0)
        {
            // 1. Rate check
            if (haveSamplePrice <= 0)
                break;
            long crossMarketPrice = wantSamplePrice * SF / haveSamplePrice;
            if (crossMarketPrice > crossMarketLimitPrice)
                break;

            // 2. Stop conditions
            if (wantTargetVolume <= 0)
                break;
            // T-171: sell budget spent and the buffer can't buy even one raw unit -> nothing
            // left to do. (haveToSell is capped at haveLockedVolume below, so without this
            // stop the loop would idle until the timeout instead of over-selling.)
            if (haveLockedVolume <= 0
                    && (wantSamplePrice <= 0 || buyMoney.affordable(transactionMoneyBalance, wantSamplePrice) <= 0))
                break;

            // 3. Read depth at current prices. #94: the virtual window follows the walk like in
            //    the regular engine; a fill outside the window was not stored (the level kept its
            //    default volume and could be sold again).
            haveMarket.getOrderbook().updateDynamicArrayOffset(haveSamplePrice);
            wantMarket.getOrderbook().updateDynamicArrayOffset(wantSamplePrice);
            long haveVolume = getMatchableVolume(haveMarket.getOrderbook(), haveSamplePrice, true);
            long wantVolume  = getMatchableVolume(wantMarket.getOrderbook(), wantSamplePrice, false);

            if (wantVolume <= 0)
            {
                // No depth here: skip the empty levels, at most up to where the rate check stops
                long maxWant = mulDivSaturated(saturatedAdd(crossMarketLimitPrice, 1), haveSamplePrice, SF);
                long next = nextDepthLevel(wantMarket.getOrderbook(), wantSamplePrice + 1, maxWant, true);
                if (next < 0)
                    break;
                wantSamplePrice = next;
                continue;
            }
            if(haveVolume <= 0)
            {
                // No depth here: skip the empty levels, at most down to where the rate check stops
                long minHave = mulDivSaturated(wantSamplePrice, SF, saturatedAdd(crossMarketLimitPrice, 1));
                long next = nextDepthLevel(haveMarket.getOrderbook(), haveSamplePrice - 1, Math.max(1, minHave), false);
                if (next < 0)
                    break;
                haveSamplePrice = next;
                continue;
            }

            // 4. Sell have-items if needed to fund want-item purchase
            long canAffordWant = (wantSamplePrice > 0) ? buyMoney.affordable(transactionMoneyBalance, wantSamplePrice) : 0;

            if (canAffordWant < wantVolume && canAffordWant < wantTargetVolume)
            {
                long wantWeNeed = Math.min(wantVolume, wantTargetVolume);
                // T-172: dollars, on the same scale as transactionMoneyBalance. SM-554: rounded like the
                // buy itself, else a tiny rest is never affordable and never funded.
                long dollarsNeeded = tradeCost(wantSamplePrice, wantWeNeed, true) - transactionMoneyBalance;
                if (dollarsNeeded < 0) dollarsNeeded = 0;

                // dollars -> have-volume: dollars * SF / price
                long haveToSell = (haveSamplePrice > 0) ? mulDivSaturated(dollarsNeeded, SF, haveSamplePrice) : 0;
                if (haveSamplePrice > 0 && haveToSell < Long.MAX_VALUE
                        && mulDivSaturated(haveToSell, haveSamplePrice, SF) < dollarsNeeded)
                    haveToSell += 1;  // round up

                haveToSell = Math.min(haveToSell, haveVolume);
                // T-171: never sell more than the order still has locked (its sell budget).
                haveToSell = Math.min(haveToSell, haveLockedVolume);

                if (haveToSell > 0)
                {
                    // T-171: only check here that the locked have-items cover the sale; withdraw
                    // after consuming, and only the volume actually consumed. The depth consumer
                    // can take less than haveToSell (broke/unresolvable resting buyer), and
                    // withdrawing up front lost that difference (neither sold nor re-locked).
                    IServerBank haveItemBank = null;
                    if (!order.isBotOrder() && playerBankAccount != null)
                    {
                        haveItemBank = playerBankAccount.getBank(order.getSellItemID());
                        if (haveItemBank == null || haveItemBank.getLockedBalance() < haveToSell)
                            break;
                    }

                    DepthConsumeResult consumed = consumeBuySideDepthAtPrice(
                            haveMarket, haveSamplePrice, haveToSell, sellMoney);
                    withdrawSoldHaveItems(haveItemBank, consumed.volumeConsumed());

                    haveLockedVolume -= consumed.volumeConsumed();
                    transactionMoneyBalance += consumed.dollarAmount();
                    haveVolume -= consumed.volumeConsumed();

                    if (consumed.volumeConsumed() > 0)
                    {
                        order.getSellOrder().edit(-consumed.volumeConsumed(), consumed.dollarAmount());
                        // Flow (taker side, have-market): the player handed over
                        // volumeConsumed() items, so the signed fill is NEGATIVE → supply.
                        // No ServerMarket.update() runs on this path, so the engine's
                        // per-tick accumulator would be discarded; credit directly.
                        // The resting counterparties were already credited inside
                        // consumeBuySideDepthAtPrice with the opposite sign, so a
                        // player-to-player fill nets to zero here and only the portion
                        // taken from virtual depth moves this market's flow.
                        if (!order.isBotOrder())
                            haveMarket.addPlayerItemFlow(-consumed.volumeConsumed());
                        madeProgress = true;
                        lastHaveFillPrice = haveSamplePrice;
                    }
                }
            }

            // 5. Buy want-items with available balance
            long wantToBuy = Math.min(wantVolume, wantTargetVolume);
            if (wantSamplePrice > 0)
            {
                long canBuy = buyMoney.affordable(transactionMoneyBalance, wantSamplePrice);
                wantToBuy = Math.min(wantToBuy, canBuy);
            }

            if (wantToBuy > 0)
            {
                DepthConsumeResult consumed = consumeSellSideDepthAtPrice(
                        wantMarket, wantSamplePrice, wantToBuy, transactionMoneyBalance, buyMoney);

                transactionMoneyBalance -= consumed.dollarAmount();
                wantTargetVolume -= consumed.volumeConsumed();
                wantVolume -= consumed.volumeConsumed();

                if (!order.isBotOrder() && playerBankAccount != null && consumed.volumeConsumed() > 0)
                {
                    IServerBank wantItemBank = playerBankAccount.getOrCreateBank(order.getBuyItemID());
                    if (wantItemBank != null)
                        settle(wantItemBank::deposit, consumed.volumeConsumed());
                }

                if (consumed.volumeConsumed() > 0)
                {
                    order.getBuyOrder().edit(consumed.volumeConsumed(), -consumed.dollarAmount());
                    // Flow (taker side, want-market): the player RECEIVED volumeConsumed()
                    // items, so the signed fill is POSITIVE → demand. Same reasoning as the
                    // have-market credit above (no update() on this path; resting
                    // counterparties already credited with the opposite sign inside
                    // consumeSellSideDepthAtPrice).
                    if (!order.isBotOrder())
                        wantMarket.addPlayerItemFlow(consumed.volumeConsumed());
                    madeProgress = true;
                    lastWantFillPrice = wantSamplePrice;
                }
            }

            // 6. Advance prices when depth exhausted
            if (haveVolume <= 0) haveSamplePrice -= 1;
            if (wantVolume <= 0) wantSamplePrice += 1;
            if (haveSamplePrice <= 0)
                break;
        }

        // 7. Sell remaining rounding dust: per-level rounding can leave a few raw units
        //    unsold because the main loop only sells when it needs dollars for Gold
        //    purchases. Only clean up small remainders (≤1% of original target) to avoid
        //    selling large amounts that the main loop intentionally skipped due to rate limits.
        long originalTarget = Math.abs(order.getSellOrder().getTargetVolume());
        long dustThreshold = Math.max(originalTarget / 100, 2);
        if (haveLockedVolume > 0 && haveLockedVolume <= dustThreshold
                && madeProgress && !order.isBotOrder() && playerBankAccount != null)
        {
            IServerBank haveItemBank = playerBankAccount.getBank(order.getSellItemID());
            // T-171: same as the main loop - consume first, withdraw only what was sold; the
            // unsold rest simply stays locked. (Previously: withdraw all, then lockAmount(unsold),
            // which locked other *free* items instead of returning the withdrawn ones.)
            long sellPrice = lastHaveFillPrice > 0 ? lastHaveFillPrice : haveSamplePrice;
            // SM-554: don't give away a rest that is worth 0 money, it stays locked and is released
            if (haveItemBank != null && haveItemBank.getLockedBalance() >= haveLockedVolume
                    && tradeCost(sellPrice, haveLockedVolume, false) > 0)
            {
                DepthConsumeResult consumed = consumeBuySideDepthAtPrice(
                        haveMarket, sellPrice, haveLockedVolume, sellMoney);
                withdrawSoldHaveItems(haveItemBank, consumed.volumeConsumed());

                haveLockedVolume -= consumed.volumeConsumed();
                transactionMoneyBalance += consumed.dollarAmount();
                order.getSellOrder().edit(-consumed.volumeConsumed(), consumed.dollarAmount());
                // Flow (taker side, have-market): this dust sweep is a real sell of
                // volumeConsumed() items by the player, so the signed fill is NEGATIVE
                // → supply. Guarded by !isBotOrder() above, so no extra check is needed.
                haveMarket.addPlayerItemFlow(-consumed.volumeConsumed());

                if (consumed.volumeConsumed() > 0)
                    lastHaveFillPrice = sellPrice;
            }
        }

        // 8. Update reported market prices only if fills occurred, using the last actual fill prices.
        //    Uses setCurrentMarketPriceNoRedistribute to avoid shifting the VirtualOrderbook's
        //    DynamicIndexedArray window — the bilateral walk already consumed depth directly
        //    via fillVirtual, and redistributing would regenerate default volumes at new price
        //    levels, draining depth that wasn't actually traded.
        if (madeProgress)
        {
            haveMarket.setCurrentMarketPriceNoRedistribute(lastHaveFillPrice);
            wantMarket.setCurrentMarketPriceNoRedistribute(lastWantFillPrice);
        }

        // 9. Persist state on order
        order.setTransactionMoneyBalance(transactionMoneyBalance);

        // 10. Determine result
        long remainingSell = Math.abs(order.getSellOrder().getRemainingVolume());
        // SM-554: a money rest that can't buy one raw unit ends the order too and is paid out
        boolean sellExhausted = remainingSell <= 0
                && (wantSamplePrice <= 0 || buyMoney.affordable(transactionMoneyBalance, wantSamplePrice) <= 0);
        if (wantTargetVolume <= 0 || order.isFilled() || sellExhausted)
            return InterMarketExecutor.ExecutionResult.FILLED;
        else if (madeProgress)
            return InterMarketExecutor.ExecutionResult.PARTIAL_FILL;
        else
            return InterMarketExecutor.ExecutionResult.SKIPPED;
    }

    /**
     * Finds the next level from {@code from} toward {@code to} (inclusive) that holds depth on
     * one side: virtual volume or a real limit order. Exact, like the regular walk's gap skip.
     * The virtual search is finite: upward it ends at the virtual book's price ceiling
     * ({@link VirtualOrderbook#getAskCeiling()}), downward at {@code to} (&ge; 1).
     *
     * @param orderbook the book to search
     * @param from      first level to check
     * @param to        last level to check; the search walks toward it
     * @param askSide   true: sell-side depth (walk up), false: buy-side depth (walk down)
     * @return the level, or -1 if none
     */
    private static long nextDepthLevel(Orderbook orderbook, long from, long to, boolean askSide)
    {
        if (askSide ? from > to : from < to)
            return -1;
        // Nearest real order in range
        long best = -1;
        for (Order o : askSide ? orderbook.getSellLimitOrders() : orderbook.getBuyLimitOrders())
        {
            long p = o.getStartPrice();
            boolean inRange = askSide ? (p >= from && p <= to) : (p <= from && p >= to);
            if (inRange && (best < 0 || (askSide ? p < best : p > best)))
                best = p;
        }
        long virtual = orderbook.findVirtualVolume(from, best >= 0 ? best : to, askSide);
        return virtual != VirtualOrderbook.NO_VOLUME ? virtual : best;
    }

    /**
     * T-171: removes the have-items the bilateral walk actually sold from the player's
     * locked balance. Called after {@link #consumeBuySideDepthAtPrice}, with exactly the
     * consumed volume, so unsold items stay locked (and are unlocked by the manager when
     * the order completes or is cancelled).
     *
     * @param haveItemBank the player's have-item bank, or null for bot orders (no-op)
     * @param sold         raw volume consumed by the depth walk (positive)
     */
    private static void withdrawSoldHaveItems(@Nullable IServerBank haveItemBank, long sold)
    {
        if (haveItemBank == null || sold <= 0)
            return;
        BankStatus status = settle(haveItemBank::withdrawLocked, sold);
        // Should not fail: the caller checked getLockedBalance() >= requested volume >= sold.
        if (status != BankStatus.SUCCESS && BACKEND_INSTANCES != null)
            BACKEND_INSTANCES.LOGGER.error("[MatchingEngine] Inter-market sell: could not withdraw "
                    + sold + " sold locked have-items: " + status);
    }

    /**
     * SM-318: runs one trade-settlement bank call inside BankSystem's {@code callerLogs} scope, so the
     * master writes no RAW_CHANGE row for it. Every settlement call here belongs to a player order fill
     * that {@code Order.edit} records and {@code OrderLedger} writes as a TRADE row; without the scope
     * each fill would be logged twice. Only the bank call is wrapped, never the order callbacks, so
     * listeners that move money on their own still get their rows. On a slave the scope does nothing
     * (the matching engine runs on the master only).
     *
     * @param bankCall the bound bank method, e.g. {@code bank::deposit}
     * @param amount   raw amount passed to it
     * @return the bank call's status
     */
    private static BankStatus settle(LongFunction<BankStatus> bankCall, long amount)
    {
        return BankSystemMod.getAPI().getLedger().callerLogs(() -> bankCall.apply(amount));
    }

    /** Tiny value-holder to return two banks together. */
    private static final class BankPair
    {
        final IServerBank itemBank;
        final IServerBank moneyBank;
        BankPair(IServerBank i, IServerBank m) { itemBank = i; moneyBank = m; }
    }

    private final ItemID itemID;
    private final Orderbook orderbook;
    // ── Order walk (#88, #94) ────────────────────────────────────────────────
    // An order walks the book level by level and consumes ALL volume in its way (virtual and
    // real, in price order) until it is filled, its limit is passed, or funds/items run out.
    // A real order is only matched once every level before it is empty. Empty levels are
    // skipped in one step (Orderbook#findVirtualVolume), never by jumping over volume.
    // A limit remainder only rests once the walk consumed everything up to its limit; the
    // market price is then the limit, so the book is never crossed.
    // T-198: there is no walk level limit. A walk ends because the virtual book has no default
    // ask volume above its price ceiling (VirtualOrderbook#getAskCeiling) and no bids below price 1.

    /** Next price level the current order's walk examines (persists across its drain calls). */
    private long walkNext;
    /** Set by the drains: the walk consumed every level up to and including its stop price. */
    private boolean walkReachedStop = false;
    private Rounding walkRounding; // SM-554: money rounding of the running walk
    /**
     * Set by {@link #processBuy}/{@link #processSell}: the order still has volume and the walk
     * consumed everything (virtual and real) up to and including its limit price. Only then may
     * a limit remainder rest (see {@link #processLimitOrder}).
     */
    private boolean walkReachedLimit = false;

    private final PriorityQueue<Order> buyMarketOrders_inputBuffer;
    private final PriorityQueue<Order> sellMarketOrders_inputBuffer;
    private final PriorityQueue<Order> buyLimitOrders_inputBuffer;
    private final PriorityQueue<Order> sellLimitOrders_inputBuffer;

    private final @NotNull Consumer<Order> consumedOrderCallback;
    private final @NotNull Consumer<Order> cancelOrderCallback;

    private final @NotNull Consumer<Long> priceChanged;

    // SM-432: receiver of the investment fill reports and the reports queued during the current update
    private @Nullable IInvestmentFillListener investmentFillListener;
    private final List<InvestmentFill> pendingInvestmentFills = new ArrayList<>();


    private final Orderbook.LongPair pair_cache =  new Orderbook.LongPair();
    private long currentMarketPrice;
    // T-175: long, not float - a float sum drops small fills once it holds a huge one (> 2^24 raw).
    private long tradedVolumeSinceLastReset = 0;
    private long playerFilledVolumeSinceLastReset = 0;


    public MatchingEngine(ItemID itemID, Orderbook orderbook,
                          PriorityQueue<Order> buyMarketOrders_inputBuffer,
                          PriorityQueue<Order> sellMarketOrders_inputBuffer,
                          PriorityQueue<Order> buyLimitOrders_inputBuffer,
                          PriorityQueue<Order> sellLimitOrders_inputBuffer,
                          @NotNull Consumer<Order> consumedOrderCallback,
                          @NotNull Consumer<Order> cancelOrderCallback,
                          @NotNull Consumer<Long> priceChanged)
    {
        this.itemID = itemID;
        this.orderbook = orderbook;

        this.buyMarketOrders_inputBuffer = buyMarketOrders_inputBuffer;
        this.sellMarketOrders_inputBuffer = sellMarketOrders_inputBuffer;
        this.buyLimitOrders_inputBuffer = buyLimitOrders_inputBuffer;
        this.sellLimitOrders_inputBuffer = sellLimitOrders_inputBuffer;

        this.consumedOrderCallback = consumedOrderCallback;
        this.cancelOrderCallback = cancelOrderCallback;

        this.priceChanged = priceChanged;
    }

    // Total matched trade volume accumulated during the last update() call, in RAW units
    // (real items * ITEM_FRACTION_SCALE_FACTOR)
    public long getLastTradedVolume() { return tradedVolumeSinceLastReset; }

    // Net raw volume filled by player orders during the last update() call (buys positive, sells negative).
    // Counted per fill so the player's market impact is known while a large order is still filling.
    public long getLastPlayerFilledVolume() { return playerFilledVolumeSinceLastReset; }

    /**
     * SM-432: sets the receiver of the investment fill reports (see {@link IInvestmentFillListener}).
     *
     * @param listener the investment manager, or null for none
     */
    public void setInvestmentFillListener(@Nullable IInvestmentFillListener listener)
    {
        this.investmentFillListener = listener;
    }

    /** SM-432: queues a fill report; it is delivered at the end of {@link #update(long)}. */
    public void reportInvestmentFill(Order order, long filledVolume, long money)
    {
        if (investmentFillListener != null && filledVolume != 0)
            pendingInvestmentFills.add(new InvestmentFill(order, filledVolume, money));
    }

    private record InvestmentFill(Order order, long filledVolume, long money) {}

    public void update(long currentMarketPrice)
    {
        this.currentMarketPrice = currentMarketPrice;
        tradedVolumeSinceLastReset = 0;
        playerFilledVolumeSinceLastReset = 0;

        if(!buyLimitOrders_inputBuffer.isEmpty())
        {
            for(Order order : buyLimitOrders_inputBuffer)
            {
                processLimitOrder(order);
            }
            buyLimitOrders_inputBuffer.clear();
        }
        if(!sellLimitOrders_inputBuffer.isEmpty())
        {
            for(Order order : sellLimitOrders_inputBuffer)
            {
                processLimitOrder(order);
            }
            sellLimitOrders_inputBuffer.clear();
        }
        if(!sellMarketOrders_inputBuffer.isEmpty())
        {
            for(Order order : sellMarketOrders_inputBuffer)
            {
                // INTER_MARKET orders with startPrice > 0 use it as a price floor
                // (set by InterMarketExecutor to enforce cross-rate limits). startPrice = 0 means no floor.
                long minPrice = (order.getType() == Order.Type.INTER_MARKET && order.getStartPrice() > 0)
                        ? order.getStartPrice() : 0;
                processMarketOrder(order, minPrice, Long.MAX_VALUE);
            }
            sellMarketOrders_inputBuffer.clear();
        }
        if(!buyMarketOrders_inputBuffer.isEmpty())
        {
            for(Order order : buyMarketOrders_inputBuffer)
            {
                // INTER_MARKET orders with startPrice > 0 use it as a price cap
                // (set by InterMarketExecutor to enforce cross-rate limits). startPrice = 0 means no cap.
                long maxPrice = (order.getType() == Order.Type.INTER_MARKET && order.getStartPrice() > 0)
                        ? order.getStartPrice() : Long.MAX_VALUE;
                processMarketOrder(order, 0, maxPrice);
            }
            buyMarketOrders_inputBuffer.clear();
        }

        priceChanged.accept(this.currentMarketPrice);

        // SM-432: deliver the investment fill reports after the pass, so a listener can place orders safely
        if (!pendingInvestmentFills.isEmpty())
        {
            List<InvestmentFill> fills = new ArrayList<>(pendingInvestmentFills);
            pendingInvestmentFills.clear();
            IInvestmentFillListener listener = investmentFillListener;
            if (listener != null)
                for (InvestmentFill fill : fills)
                    listener.onInvestmentFill(fill.order(), fill.filledVolume(), fill.money());
        }
    }

    /**
     * Places a limit order. A buy below / sell above the market price rests directly. Otherwise
     * it walks the book like a market order capped at its limit (#94): it consumes everything in
     * its way and stops as soon as it is filled. A remainder rests only if the walk consumed all
     * volume up to its limit; the market price is then the limit, so the book is not crossed.
     * If the walk stopped short (funds/items ran out) the remainder is canceled.
     *
     * @param order the incoming limit order
     */
    private void processLimitOrder(Order order)
    {
        long limit = order.getStartPrice();
        if(order.isBuyOrder() ? limit < currentMarketPrice : limit > currentMarketPrice)
        {
            orderbook.putOrder(order);
            return;
        }
        if(!processMarketOrder(order, limit, limit) || order.isFilled())
            return;
        if(walkReachedLimit)
        {
            // Nothing is left on the other side up to the limit -> the price is the limit now
            currentMarketPrice = limit;
            orderbook.setCurrentMarketPrice(limit);
            orderbook.putOrder(order);
        }
        else
            orderCanceled(order);   // never rest crossed
    }

    /**
     * Executes a stockmarket order against the order book.
     *
     * Sign convention (preserved from original):
     *   order.getRemainingVolume() < 0  →  SELL  (player gives items, receives money)
     *   order.getRemainingVolume() > 0  →  BUY   (player gives money, receives items)
     *
     * currentMarketPrice is mutable class-level state; it walks down on SELL, up on BUY.
     *
     * @return false if the order was canceled before it could walk (missing banks), else true
     */
    private boolean processMarketOrder(Order order, long minAcceptedPrice, long maxAcceptedPrice)
    {
        // SM-432: an investment taker is reported once with everything this walk filled
        long filledBefore = order.getFilledVolume();
        long moneyBefore = order.getTransferredMoney();
        boolean walked = walkMarketOrder(order, minAcceptedPrice, maxAcceptedPrice);
        if (order.isInvestmentOrder())
            reportInvestmentFill(order, order.getFilledVolume() - filledBefore, order.getTransferredMoney() - moneyBefore);
        return walked;
    }

    private boolean walkMarketOrder(Order order, long minAcceptedPrice, long maxAcceptedPrice)
    {
        walkReachedLimit = false;
        // ── Resolve the submitting player's bank accounts ──────────────────────
        // SM-432: an investment order never touches a bank account, whatever its bankAccountNr is
        IServerBankAccount account = order.isInvestmentOrder() ? null : getBankAccount(order.getBankAccountNr());
        long orderVolume = order.getRemainingVolume();
        if (account == null)
        {
            if (orderVolume < 0)
                processBotSell(order, orderVolume, minAcceptedPrice);
            else
                processBotBuy(order, orderVolume, maxAcceptedPrice);
            return true;
        }

        IServerBank itemBank  = account.getBank(itemID);
        IServerBank moneyBank = account.getBank(BACKEND_INSTANCES.MARKET_MANAGER.getSync().getTradingCurrencyID());

        // For buy orders, create the item bank if it doesn't exist yet
        // (inter-market buy legs bypass CreateOrderRequest which normally creates the bank)
        if (itemBank == null && orderVolume > 0)
            itemBank = account.getOrCreateBank(itemID);

        if (itemBank == null || moneyBank == null) { orderCanceled(order); return false; }



        // ── Route by direction ─────────────────────────────────────────────────
        if (orderVolume < 0)
            processSell(order, orderVolume, itemBank, moneyBank, minAcceptedPrice);
        else
            processBuy(order, orderVolume, itemBank, moneyBank, maxAcceptedPrice);
        orderbook.setCurrentMarketPrice(currentMarketPrice);
        return true;
    }

// ═══════════════════════════════════════════════════════════════════════════
//  SELL
// ═══════════════════════════════════════════════════════════════════════════

    private void processSell(Order order, long orderVolume, @Nullable IServerBank itemBank, @Nullable IServerBank moneyBank, long minimalAcceptedPrice)
    {
        if(itemBank != null) {
            // Cap sell volume to what the player actually holds
            long available = itemBank.getTotalBalance();
            if (available < -orderVolume)
                orderVolume = -available;                         // still negative
        }

        // Quick check: is there enough depth to fill at all?
        //if (!orderbook.getPriceWhenConsumingVolume(orderVolume, pair_cache)) return;

        long itemDelta  = 0;   // items leaving seller's account  (will be negative)
        long moneyDelta = 0;   // money entering seller's account (will be positive)

        // ── Iterate real BUY order in the matchable price range ──────────────
        PriorityQueue<Order> buyOrders = orderbook.getBuyLimitOrders();
        // Copy to a temporary list to avoid ConcurrentModificationException
        // (the loop body calls orderbook.removeOrder which modifies the PriorityQueue)
        List<Order> buyOrderSnapshot = new ArrayList<>(buyOrders);
        // PriorityQueue copies are in heap order, not priority order: match best price first
        buyOrderSnapshot.sort(buyOrders.comparator());
        List<Order> buyOrdersToRemove = new ArrayList<>();
        boolean sellEarlyReturn = false;
        startWalk(false);

        for (Order buyOrder : buyOrderSnapshot)
        {
            // Fill any virtual volume that sits above the buy order's price
            long[] result = drainVirtualSell(orderVolume, itemDelta, moneyDelta, Math.max(minimalAcceptedPrice, buyOrder.getStartPrice()));

            order.edit(result[1] - itemDelta, result[2] - moneyDelta);

            orderVolume = result[0];
            itemDelta   = result[1];
            moneyDelta  = result[2];

            // #88: a real order is only matched once the walk consumed every level above it
            if (orderVolume >= 0 || !walkReachedStop)
            {
                sellEarlyReturn = true;
                break;
            }
            // Next real bid is below the limit: everything down to the limit is consumed
            if (buyOrder.getStartPrice() < minimalAcceptedPrice)
            {
                walkReachedLimit = true;
                sellEarlyReturn = true;
                break;
            }

            // ── Match against this real buy order ─────────────────────────────
            long fillPotential = buyOrder.getRemainingVolume(); // positive
            if(fillPotential > -orderVolume)
                fillPotential = -orderVolume;

            if (buyOrder.isPlayerOrder())
            {
                // Resolve counterparty accounts
                BankPair other = resolveCounterpartyBanks(buyOrder);
                if (other == null)
                {
                    buyOrdersToRemove.add(buyOrder);
                    orderCanceled(buyOrder);
                    continue;
                }

                long reserved = buyOrder.getOpenMoneyReservation(); // before edit()
                long funds = spendableFunds(other.moneyBank, reserved);
                // SM-537: cancel only after the fill is settled, the cancel releases the rest of the lock
                boolean buyerShort = restingFillCost(buyOrder, fillPotential) > funds;
                if (buyerShort)
                {
                    fillPotential = affordableVolume(funds, buyOrder.getStartPrice()); // partial – buyer is broke
                    buyOrdersToRemove.add(buyOrder);
                }

                long cost = walkRounding.cost(buyOrder, fillPotential);
                buyOrder.edit(fillPotential, -cost);
                order.edit(-fillPotential, cost);
                trackPlayerFill(buyOrder, fillPotential);
                settle(other.itemBank::deposit, fillPotential);
                payBuy(other.moneyBank, cost, reserved);
                orderVolume += fillPotential;
                itemDelta   -= fillPotential;
                moneyDelta  += cost;
                currentMarketPrice  = buyOrder.getStartPrice();
                tradedVolumeSinceLastReset += Math.abs(fillPotential);

                if (buyOrder.isFilled()) {
                    buyOrdersToRemove.add(buyOrder);
                    orderConsumed(buyOrder);
                }
                else if (buyerShort)
                    orderCanceled(buyOrder);          // cancel remainder of buy order
            }
            else
            {
                // Bot / virtual limit order — no counterparty account needed
                long cost = walkRounding.cost(buyOrder, fillPotential);
                buyOrder.edit(fillPotential, -cost);
                order.edit(-fillPotential, cost);
                if (buyOrder.isInvestmentOrder()) reportInvestmentFill(buyOrder, fillPotential, -cost);
                orderVolume += fillPotential;
                itemDelta   -= fillPotential;
                moneyDelta  += cost;
                currentMarketPrice  = buyOrder.getStartPrice();
                tradedVolumeSinceLastReset += Math.abs(fillPotential);
                if (buyOrder.isFilled()) {
                    buyOrdersToRemove.add(buyOrder);
                    orderConsumed(buyOrder);
                }
            }

            if (orderVolume >= 0)
            {
                sellEarlyReturn = true;
                break;
            }
        }

        // Deferred removal: remove matched/consumed/canceled orders from the actual PriorityQueue
        for (Order toRemove : buyOrdersToRemove)
            orderbook.removeOrder(toRemove);

        if (sellEarlyReturn)
        {
            commitSell(itemBank, moneyBank, itemDelta, moneyDelta, order);
            return;
        }

        // ── Real order exhausted — drain remaining virtual depth ─────────────
        long[] result = drainVirtualSell(orderVolume, itemDelta, moneyDelta, minimalAcceptedPrice);

        order.edit(result[1] - itemDelta, result[2] - moneyDelta);
        orderVolume = result[0];
        itemDelta   = result[1];
        moneyDelta  = result[2];
        walkReachedLimit = walkReachedStop && orderVolume < 0;

        commitSell(itemBank, moneyBank, itemDelta, moneyDelta, order);
    }
    private void processBotSell(Order order, long orderVolume, long minimalAcceptedPrice)
    {
        processSell(order, orderVolume, null, null, minimalAcceptedPrice);
    }


// ═══════════════════════════════════════════════════════════════════════════
//  BUY
// ═══════════════════════════════════════════════════════════════════════════

    private void processBuy(Order order, long orderVolume, @Nullable IServerBank itemBank, @Nullable IServerBank moneyBank, long maximalAcceptedPrice)
    {
        long availableFunds = Long.MAX_VALUE;
        long ownReserved = 0;   // SM-537: taken before the walk books the cost on the order
        if(moneyBank != null) {
            // SM-554: an inter-market buy leg has no lock, it pays from the free balance (holds the sale proceeds)
            if (order.getType() != Order.Type.INTER_MARKET)
                ownReserved = order.getOpenMoneyReservation();
            availableFunds = spendableFunds(moneyBank, ownReserved);
            long maxAffordable = (currentMarketPrice > 0)
                    ? affordableVolume(availableFunds, currentMarketPrice)
                    : orderVolume;
            if (maxAffordable < orderVolume)
                orderVolume = maxAffordable;
        }

        // Quick check: is there enough depth to fill at all?
        //if (!orderbook.getPriceWhenConsumingVolume(orderVolume, pair_cache)) return;

        long itemDelta  = 0;   // items entering buyer's account  (will be positive)
        long moneyDelta = 0;   // money leaving  buyer's account  (will be negative)

        // ── Iterate real SELL order in the matchable price range ─────────────
        PriorityQueue<Order> sellOrders = orderbook.getSellLimitOrders();
        // Copy to a temporary list to avoid ConcurrentModificationException
        // (the loop body calls orderbook.removeOrder which modifies the PriorityQueue)
        List<Order> sellOrderSnapshot = new ArrayList<>(sellOrders);
        // PriorityQueue copies are in heap order, not priority order: match best price first
        sellOrderSnapshot.sort(sellOrders.comparator());
        List<Order> sellOrdersToRemove = new ArrayList<>();
        boolean buyEarlyReturn = false;
        startWalk(true);

        for (Order sellOrder : sellOrderSnapshot)
        {
            // Fill any virtual volume that sits below the sell order's price
            long[] result = drainVirtualBuy(orderVolume, itemDelta, moneyDelta,
                    Math.min(maximalAcceptedPrice, sellOrder.getStartPrice()), availableFunds);

            order.edit(result[1] - itemDelta, result[2] - moneyDelta);

            orderVolume    = result[0];
            itemDelta      = result[1];
            moneyDelta     = result[2];
            availableFunds = result[3];

            // #88: a real order is only matched once the walk consumed every level below it
            if (orderVolume <= 0 || !walkReachedStop)
            {
                buyEarlyReturn = true;
                break;
            }
            // Next real ask is above the limit: everything up to the limit is consumed
            if (sellOrder.getStartPrice() > maximalAcceptedPrice)
            {
                walkReachedLimit = true;
                buyEarlyReturn = true;
                break;
            }

            // ── Match against this real sell order ────────────────────────────
            long fillPotential = sellOrder.getRemainingVolume(); // negative
            if (-fillPotential > orderVolume)
                fillPotential = -orderVolume;

            if (sellOrder.isPlayerOrder())
            {
                // Resolve counterparty (seller) accounts
                BankPair other = resolveCounterpartyBanks(sellOrder);
                if (other == null)
                {
                    sellOrdersToRemove.add(sellOrder);
                    orderCanceled(sellOrder);
                    continue;
                }

                // Cap fill to what the seller actually has in stock
                long sellerStock = other.itemBank.getTotalBalance();
                // SM-537: cancel only after the fill is settled, the cancel unlocks the rest of the items
                boolean sellerShort = sellerStock < -fillPotential;
                if (sellerShort)
                {
                    fillPotential = -sellerStock;              // partial – seller is out of stock
                    sellOrdersToRemove.add(sellOrder);
                }

                // Cap fill to what the buyer can still afford
                if (availableFunds < walkRounding.copy().cost(sellOrder, -fillPotential))
                {
                    fillPotential = -Math.min(-fillPotential, sellOrder.isPlayerOrder() || sellOrder.isInvestmentOrder()
                            ? affordableVolume(availableFunds, sellOrder.getStartPrice())
                            : walkRounding.affordable(availableFunds, sellOrder.getStartPrice()));
                }

                if (fillPotential >= 0)
                {
                    if (sellerShort)
                        orderCanceled(sellOrder);
                    buyEarlyReturn = true;   // buyer is broke: stop, the ask stays ahead
                    break;
                }

                long cost = -walkRounding.cost(sellOrder, -fillPotential); // negative like fillPotential
                sellOrder.edit(fillPotential, -cost);
                order.edit(-fillPotential, cost);
                trackPlayerFill(sellOrder, fillPotential);
                settle(other.itemBank::withdrawLockedPrefered, -fillPotential);
                settle(other.moneyBank::deposit, -cost);
                orderVolume    += fillPotential;
                itemDelta      -= fillPotential;
                moneyDelta     += cost;
                availableFunds += cost;
                currentMarketPrice  = sellOrder.getStartPrice();
                tradedVolumeSinceLastReset += Math.abs(fillPotential);

                if (sellOrder.isFilled()) {
                    sellOrdersToRemove.add(sellOrder);
                    orderConsumed(sellOrder);
                }
                else if (sellerShort)
                    orderCanceled(sellOrder);                 // cancel remainder of sell order
            }
            else
            {
                // Bot / virtual limit order — no counterparty account needed
                if (availableFunds < walkRounding.copy().cost(sellOrder, -fillPotential))
                    fillPotential = -Math.min(-fillPotential, sellOrder.isPlayerOrder() || sellOrder.isInvestmentOrder()
                            ? affordableVolume(availableFunds, sellOrder.getStartPrice())
                            : walkRounding.affordable(availableFunds, sellOrder.getStartPrice()));

                if (fillPotential >= 0) { buyEarlyReturn = true; break; }   // buyer is broke

                long cost = -walkRounding.cost(sellOrder, -fillPotential); // negative like fillPotential
                sellOrder.edit(fillPotential, -cost);
                order.edit(-fillPotential, cost);
                if (sellOrder.isInvestmentOrder()) reportInvestmentFill(sellOrder, fillPotential, -cost);
                orderVolume    += fillPotential;
                itemDelta      -= fillPotential;
                moneyDelta     += cost;
                availableFunds += cost;
                currentMarketPrice  = sellOrder.getStartPrice();
                tradedVolumeSinceLastReset += Math.abs(fillPotential);

                if (sellOrder.isFilled()) {
                    sellOrdersToRemove.add(sellOrder);
                    orderConsumed(sellOrder);
                }
            }

            if (orderVolume <= 0)
            {
                buyEarlyReturn = true;
                break;
            }
        }

        // Deferred removal: remove matched/consumed/canceled orders from the actual PriorityQueue
        for (Order toRemove : sellOrdersToRemove)
            orderbook.removeOrder(toRemove);

        if (buyEarlyReturn)
        {
            commitBuy(itemBank, moneyBank, itemDelta, moneyDelta, order, ownReserved);
            return;
        }

        // ── Real order exhausted — drain remaining virtual depth ─────────────
        long[] result = drainVirtualBuy(orderVolume, itemDelta, moneyDelta,
                maximalAcceptedPrice, availableFunds);

        order.edit(result[1] - itemDelta, result[2] - moneyDelta);
        orderVolume = result[0];
        itemDelta   = result[1];
        moneyDelta  = result[2];
        walkReachedLimit = walkReachedStop && orderVolume > 0;

        commitBuy(itemBank, moneyBank, itemDelta, moneyDelta, order, ownReserved);
    }
    private void processBotBuy(Order order, long orderVolume, long maximalAcceptedPrice)
    {
        processBuy(order, orderVolume, null, null, maximalAcceptedPrice);
    }


// ═══════════════════════════════════════════════════════════════════════════
//  Shared helpers
// ═══════════════════════════════════════════════════════════════════════════

    /**
     * Starts the walk of a new order at the current market price.
     *
     * @param up true for a buy (walks up), false for a sell (walks down); both start at the price
     */
    private void startWalk(boolean up)
    {
        walkNext = currentMarketPrice;
        walkReachedStop = false;
        walkRounding = new Rounding(up);
    }

    /**
     * Walks down from the walk position, consuming virtual buy-side volume level by level,
     * until the remaining sell volume is 0 or every level down to {@code stopPrice} is consumed.
     * Empty levels are skipped exactly via {@link Orderbook#findVirtualVolume}. Sets
     * {@link #walkReachedStop} when nothing is left on the bid side down to {@code stopPrice}
     * (price floor 1).
     * <p>
     * Termination (T-198, no level counter): every iteration either fills at least one raw unit
     * (orderVolume moves toward 0), or moves {@code next} strictly down toward the finite
     * {@code end >= 1}, or breaks. Each findVirtualVolume call is bounded by {@code end}.
     *
     * @param orderVolume  current remaining volume (negative = still needs filling)
     * @param itemDelta    accumulated item delta so far
     * @param moneyDelta   accumulated money delta so far
     * @param stopPrice    lowest level to consume (inclusive)
     * @return             long[3] = { orderVolume, itemDelta, moneyDelta }
     */
    private long[] drainVirtualSell(long orderVolume, long itemDelta, long moneyDelta, long stopPrice)
    {
        walkReachedStop = false;
        long end = Math.max(stopPrice, 1);
        long next = walkNext;
        boolean passed = false;
        while (orderVolume < 0)
        {
            if (next < end) { passed = true; break; }
            orderbook.updateDynamicArrayOffset(next);
            long virtualVol = orderbook.getRawVirtualVolumeRounded(next);
            if (virtualVol > 0)
            {
                long filled = orderbook.fillVirtual(next, orderVolume);
                long virtualCost = -walkRounding.cost(next, -filled); // negative like filled
                itemDelta  += filled;
                moneyDelta -= virtualCost;
                orderVolume -= filled;
                tradedVolumeSinceLastReset += Math.abs(filled);
                if (filled == 0)
                    break;   // cannot happen (bid level, sell volume left); guards an endless loop
                currentMarketPrice = next;
                // If we emptied this price level, step down
                if (virtualVol + filled == 0 && orderVolume != 0)
                    next -= 1;
            }
            else
            {
                long found = next > end ? orderbook.findVirtualVolume(next - 1, end, false) : VirtualOrderbook.NO_VOLUME;
                if (found == VirtualOrderbook.NO_VOLUME) { next = end; passed = true; break; }
                next = found;
            }
        }
        walkNext = next;
        if (passed)
            walkReachedStop = true;
        return new long[]{ orderVolume, itemDelta, moneyDelta };
    }

    /**
     * Walks up from the walk position, consuming virtual sell-side volume level by level,
     * until the remaining buy volume is 0, the buyer runs out of funds, or every level up to
     * {@code stopPrice} is consumed. Empty levels are skipped exactly via
     * {@link Orderbook#findVirtualVolume}. Sets {@link #walkReachedStop} when nothing is left on
     * the ask side up to {@code stopPrice} (or up to the virtual book's price ceiling, above which
     * no default ask volume exists; a market buy's remainder is then canceled by its commit).
     * <p>
     * Termination (T-198, no level counter): every iteration either fills at least one raw unit,
     * or moves {@code next} strictly up (findVirtualVolume returns a level &gt; next), or breaks.
     * findVirtualVolume itself never searches past {@code max(window end, ceiling)}, so a search
     * toward {@code stopPrice = Long.MAX_VALUE} is finite and returns NO_VOLUME at the ceiling.
     *
     * @param orderVolume    current remaining volume (positive = still needs filling)
     * @param itemDelta      accumulated item delta so far
     * @param moneyDelta     accumulated money delta so far  (negative, growing)
     * @param stopPrice      highest level to consume (inclusive)
     * @param availableFunds buyer's remaining spendable balance
     * @return               long[4] = { orderVolume, itemDelta, moneyDelta, availableFunds }
     */
    private long[] drainVirtualBuy(long orderVolume, long itemDelta, long moneyDelta,
                                   long stopPrice, long availableFunds)
    {
        walkReachedStop = false;
        long end = stopPrice;
        long next = walkNext;
        boolean passed = false;
        while (orderVolume > 0)
        {
            if (next > end) { passed = true; break; }
            orderbook.updateDynamicArrayOffset(next);
            long virtualVol = orderbook.getRawVirtualVolumeRounded(next);
            if (virtualVol < 0)
            {
                long maxByFunds;
                if (next <= 0 || availableFunds >= Long.MAX_VALUE / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR) {
                    maxByFunds = orderVolume;
                } else {
                    maxByFunds = walkRounding.affordable(availableFunds, next);
                }
                long wantToFill = Math.min(orderVolume, maxByFunds);

                if (wantToFill <= 0)
                    break;   // buyer is broke

                long filled = orderbook.fillVirtual(next, wantToFill);
                long cost = walkRounding.cost(next, filled);
                itemDelta      += filled;
                moneyDelta     -= cost;
                availableFunds -= cost;
                orderVolume    -= filled;
                tradedVolumeSinceLastReset += Math.abs(filled);
                if (filled == 0)
                    break;   // cannot happen (ask level, funds checked); guards an endless loop
                currentMarketPrice = next;

                // If we emptied this price level, step up
                if (virtualVol + filled == 0 && orderVolume != 0)
                    next += 1;
            }
            else
            {
                long found = next < end ? orderbook.findVirtualVolume(next + 1, end, true) : VirtualOrderbook.NO_VOLUME;
                if (found == VirtualOrderbook.NO_VOLUME) { next = end; passed = true; break; }
                next = found;
            }
        }
        walkNext = next;
        if (passed)
            walkReachedStop = true;
        return new long[]{ orderVolume, itemDelta, moneyDelta, availableFunds };
    }

    /** @return {@code a + b} for non-negative {@code b}, saturated at Long.MAX_VALUE */
    static long saturatedAdd(long a, long b)
    {
        long r = a + b;
        return r < a ? Long.MAX_VALUE : r;
    }


    /** Commit a completed (or partially completed) SELL and fire orderConsumed. */
    private void commitSell(@Nullable IServerBank itemBank, @Nullable IServerBank moneyBank,
                            long itemDelta, long moneyDelta, Order order)
    {
        if(itemBank != null)
            settle(itemBank::withdrawLockedPrefered, -itemDelta);  // itemDelta is negative → withdraw positive
        if(moneyBank != null)
            settle(moneyBank::deposit, moneyDelta);
        trackPlayerFill(order, itemDelta);
        if(order.isFilled())
            orderConsumed(order);
        else
        {
            if(order.isMarketOrder())
                orderCanceled(order);
        }
    }

    /**
     * Commit a completed (or partially completed) BUY and fire orderConsumed.
     *
     * @param ownReserved what was left of this order's own money lock before the walk, see {@link #payBuy}
     */
    private void commitBuy(@Nullable IServerBank itemBank, @Nullable IServerBank moneyBank,
                           long itemDelta, long moneyDelta, Order order, long ownReserved)
    {
        if(moneyBank != null)
            payBuy(moneyBank, -moneyDelta, ownReserved);  // moneyDelta is negative → withdraw positive
        if(itemBank != null)
            settle(itemBank::deposit, itemDelta);
        trackPlayerFill(order, itemDelta);
        if(order.isFilled())
            orderConsumed(order);
        else
        {
            if(order.isMarketOrder())
                orderCanceled(order);
        }
    }

    /**
     * SM-537: money a buy may spend: the free balance plus what is left of its own lock.
     * The rest of the locked balance belongs to other orders and payments.
     */
    private static long spendableFunds(IServerBank moneyBank, long ownReserved)
    {
        return saturatedAdd(Math.max(0, moneyBank.getBalance()),
                Math.max(0, Math.min(ownReserved, moneyBank.getLockedBalance())));
    }

    /**
     * SM-537: pays a buy fill. At most {@code ownReserved} comes from the locked balance, the rest
     * from the free balance. Locked money of others is only used if the free balance is too small.
     * <p>#93: an INTER_MARKET buy leg has no lock of its own ({@code ownReserved} = 0): it spends the
     * proceeds of the sell leg, which are in the free balance.</p>
     */
    private static void payBuy(IServerBank moneyBank, long cost, long ownReserved)
    {
        long fromFree = Math.min(Math.max(0, cost - ownReserved), Math.max(0, moneyBank.getBalance()));
        if (fromFree > 0)
            settle(moneyBank::withdraw, fromFree);
        if (cost > fromFree)
            settle(moneyBank::withdrawLockedPrefered, cost - fromFree);
    }

    /** Looks up item + money bank for a counterparty order. Returns null if unavailable. */
    private BankPair resolveCounterpartyBanks(Order counterOrder)
    {
        @Nullable IServerBankAccount acct = getBankAccount(counterOrder.getBankAccountNr());
        if (acct == null)
            return null;
        IServerBank ib = acct.getBank(itemID);
        IServerBank mb = acct.getBank(BACKEND_INSTANCES.MARKET_MANAGER.getSync().getTradingCurrencyID());
        return (ib == null || mb == null) ? null : new BankPair(ib, mb);
    }

    /** Static overload for use by the shared depth-consumption methods. Takes itemID as a parameter. */
    private static BankPair resolveCounterpartyBanksStatic(Order counterOrder, ItemID itemID)
    {
        if (BACKEND_INSTANCES == null) return null;
        IServerBankAccount acct = BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync()
                .getBankAccount(counterOrder.getBankAccountNr());
        if (acct == null) return null;
        IServerBank ib = acct.getBank(itemID);
        IServerBank mb = acct.getBank(BACKEND_INSTANCES.MARKET_MANAGER.getSync().getTradingCurrencyID());
        return (ib == null || mb == null) ? null : new BankPair(ib, mb);
    }

















    @Nullable IServerBankAccount getBankAccount(int bankAccountID)
    {
        return BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(bankAccountID);
    }
    @Nullable IServerBank getItemBank(int bankAccountID)
    {
        IServerBankAccount account = getBankAccount(bankAccountID);
        if(account != null)
        {
            IServerBank bank = account.getBank(itemID);
            if(bank == null)
            {
                error("No bank for item: "+itemID+ " in bank acocunt: "+bankAccountID);
            }
            return bank;
        }
        error("No bank account with the accountNR: "+bankAccountID);
        return null;
    }
    @Nullable IServerBank getMoneyBank(int bankAccountID)
    {
        IServerBankAccount account = getBankAccount(bankAccountID);
        ItemID moneyID = BACKEND_INSTANCES.MARKET_MANAGER.getSync().getTradingCurrencyID();
        if(account != null && moneyID != null)
        {
            IServerBank bank = account.getBank(moneyID);
            if(bank == null)
            {
                error("No bank for item: "+moneyID+ " in bank acocunt: "+bankAccountID);
            }
            return bank;
        }
        if(moneyID == null)
        {
            error("No currency set in the settings!");
        }
        if(account == null)
        {
            error("No bank account with the accountNR: "+bankAccountID);
        }
        return null;
    }


    /**
     * Adds a player order's fill to the per-update player volume, positive when the player
     * received items (buy) and negative when the player gave them away (sell).
     * {@link ServerMarket#update()} drains this into the market's net player item flow.
     *
     * <p>INTER_MARKET legs are counted like any other player order. They are real orders
     * routed through {@code putOrder} + {@code update()} by
     * {@link InterMarketExecutor}, they move real items and real money, and an
     * item-for-item trade is economically a sell on the have-market plus a buy on the
     * want-market — so both legs belong in their own market's flow. (They were excluded
     * here on the mistaken belief that the executor credited them itself; it never did,
     * and the parent {@code InterMarketOrder}'s inner orders are only mirrored for
     * bookkeeping — they are never submitted to a market, so there is no double count.)</p>
     *
     * <p>Bot orders are still excluded: they are not real player supply or demand.</p>
     */
    private void trackPlayerFill(Order order, long filledVolume)
    {
        if (order.isPlayerOrder())
            playerFilledVolumeSinceLastReset += filledVolume;
    }
    private void orderConsumed(Order order)
    {
        consumedOrderCallback.accept(order);
    }
    private void orderCanceled(Order order)
    {
        cancelOrderCallback.accept(order);
    }



    protected void info(String message) {
        BACKEND_INSTANCES.LOGGER.debug("[MatchingEngine:"+itemID+"]: "+message);
    }
    protected void error(String message) {
        BACKEND_INSTANCES.LOGGER.error("[MatchingEngine:"+itemID+"]: "+message);
    }
    protected void error(String message, Throwable throwable) {
        BACKEND_INSTANCES.LOGGER.error("[MatchingEngine:"+itemID+"]: "+message, throwable);
    }
    protected void warn(String message) {
        BACKEND_INSTANCES.LOGGER.warn("[MatchingEngine:"+itemID+"]: "+message);
    }
    protected void debug(String message) {
        BACKEND_INSTANCES.LOGGER.debug("[MatchingEngine:"+itemID+"]: "+message);
    }

    /**
     * BUG-SM-6 (SM-554): money of a volume at one price, rounded against the INCOMING order: up when
     * it buys, down when it sells. Walks round once over all their fills, see {@link Rounding}. So an
     * incoming order never gains from being split, except at most one raw unit per resting player
     * order it hits, paid by that order.
     *
     * @param price        raw price, not negative
     * @param volume       raw volume of the fill, not negative
     * @param incomingBuys true if the order that takes the liquidity buys
     * @return the raw money, saturated at Long.MAX_VALUE
     */
    public static long tradeCost(long price, long volume, boolean incomingBuys)
    {
        long SF = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
        long cost = mulDivSaturated(price, volume, SF);
        // remainder of price * volume / SF, computed without the (possibly overflowing) product
        if (incomingBuys && cost < Long.MAX_VALUE && (price % SF) * (volume % SF) % SF != 0)
            cost++;
        return cost;
    }

    /**
     * SM-554: the money of one fill against a resting order at its price. For player and investment
     * orders it is the difference of what is still open before and after the fill (buy: rounded up,
     * sell: rounded down), so however the order is cut, a resting buy pays in total its open value
     * rounded up and a resting sell gets it rounded down. A resting player buy whose lock is short
     * (rounding while it was incoming, old save) pays no more than the lock, but at least the fill's
     * value rounded down. A resting bot order is not tracked: the incoming order bears the rounding
     * (walks book it on their {@link Rounding}).
     *
     * @param resting the resting order, before this fill is booked on it
     * @param fill    raw volume of the fill, not negative, at most the open volume
     * @return the raw money, never more than {@code tradeCost(price, fill, true)}
     */
    public static long restingFillCost(Order resting, long fill)
    {
        long price = resting.getStartPrice();
        boolean restingSells = resting.isSellOrder();
        if (!resting.isPlayerOrder() && !resting.isInvestmentOrder())
            return tradeCost(price, fill, restingSells);

        long SF = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
        // difference of the open values without computing them (they can saturate): the value of
        // the fill, plus the carry of the two fractions
        long filled = (price % SF) * (fill % SF) % SF;
        long rest = (price % SF) * ((Math.abs(resting.getRemainingVolume()) - fill) % SF) % SF;
        boolean carry = restingSells ? filled + rest >= SF : (rest == 0 ? filled > 0 : filled + rest > SF);
        long floor = tradeCost(price, fill, false);
        long cost = carry && floor < Long.MAX_VALUE ? floor + 1 : floor;
        if (!restingSells && resting.isPlayerOrder())
            cost = Math.max(floor, Math.min(cost, resting.getOpenMoneyReservation()));
        return cost;
    }

    /**
     * SM-554: rounds the money of one incoming order's walk once, not per price level: the order pays
     * the exact sum of its fills against virtual volume and bot orders rounded up (buy) or gets it
     * rounded down (sell). Per level, thin depth would cost up to one raw unit on every level.
     * Fills against resting player and investment orders are rounded by {@link #restingFillCost}.
     * One instance per walk and side.
     */
    public static final class Rounding
    {
        private final boolean buys;
        private long fraction; // 1/SF units: paid ahead (buy) or not yet paid out (sell), below SF

        public Rounding(boolean incomingBuys) { buys = incomingBuys; }

        /** @return a copy, to try fills without booking them */
        public Rounding copy()
        {
            Rounding r = new Rounding(buys);
            r.fraction = fraction;
            return r;
        }

        /** Books one fill and returns its money. */
        public long cost(long price, long volume)
        {
            long SF = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
            long whole = tradeCost(price, volume, false);
            long rest = (price % SF) * (volume % SF) % SF;
            boolean carry = buys ? rest > fraction : fraction + rest >= SF;
            fraction = buys ? (carry ? SF : 0) + fraction - rest : (fraction + rest) % SF;
            return carry && whole < Long.MAX_VALUE ? whole + 1 : whole;
        }

        /** Books a fill against a resting order (before it is edited) and returns its money. */
        public long cost(Order resting, long volume)
        {
            return resting.isPlayerOrder() || resting.isInvestmentOrder()
                    ? restingFillCost(resting, volume) : cost(resting.getStartPrice(), volume);
        }

        /** @return the largest volume a buy can take at {@code price} with {@code funds} */
        public long affordable(long funds, long price)
        {
            long SF = BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
            return price > 0 && funds < Long.MAX_VALUE / SF - 1
                    ? (funds * SF + fraction) / price : affordableVolume(funds, price);
        }
    }

    /**
     * Returns the largest volume whose {@link #tradeCost} is covered by {@code funds}, also when it
     * is rounded up: {@code floor(funds * SF / price)}.
     * <p>T-176: {@code funds * SF} is overflow-safe ({@link #mulDivSaturated}); huge funds
     * saturate at {@code Long.MAX_VALUE} instead of wrapping to a negative volume.
     * Every caller (player buy cap, counterparty caps, bilateral walk) goes through here.</p>
     */
    public static long affordableVolume(long funds, long price)
    {
        return mulDivSaturated(funds, BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR, price);
    }

    /**
     * Overflow-safe {@code a * b / c} (truncating division, like plain long math).
     * Uses the plain long product when it fits; otherwise computes exactly with
     * {@link BigInteger} and saturates the result to {@code Long.MAX_VALUE} /
     * {@code Long.MIN_VALUE}. Shared by the matching engine and the inter-market executor
     * for volume x price and dollar x rate products that can exceed 2^63 (T-172, T-176).
     *
     * @param a first factor
     * @param b second factor
     * @param c divisor, must not be 0
     * @return {@code a * b / c}, saturated to the long range
     */
    public static long mulDivSaturated(long a, long b, long c)
    {
        long hi = Math.multiplyHigh(a, b);
        long lo = a * b;
        if ((hi == 0 && lo >= 0) || (hi == -1 && lo < 0))
            return lo / c;  // product fits in a long
        BigInteger r = BigInteger.valueOf(a).multiply(BigInteger.valueOf(b)).divide(BigInteger.valueOf(c));
        if (r.bitLength() < 64)
            return r.longValue();
        return r.signum() < 0 ? Long.MIN_VALUE : Long.MAX_VALUE;
    }
}
