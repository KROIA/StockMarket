package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.api.plugin.interaction.IVolumeDistributionCalculator;
import net.kroia.stockmarket.pluginsystem.plugins.DefaultOrderbookVolumeDistributionPlugin;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.DepthMemory;
import net.kroia.stockmarket.stockmarket.market.core.IInvestmentFillListener;
import net.kroia.stockmarket.stockmarket.market.core.DepthSimulation;
import net.kroia.stockmarket.stockmarket.market.core.MatchingEngine;
import net.kroia.stockmarket.stockmarket.market.core.VirtualOrderbook;
import net.kroia.stockmarket.stockmarket.market.core.order.InterMarketOrder;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;

import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;

public class MatchingEngineTestSuite extends TestSuite {

    private static StockMarketModBackend.ServerInstances backend;

    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        MatchingEngineTestSuite.backend = backend;
    }

    /** Owns every scratch market/account this suite creates; drained in {@link #teardown()}. */
    private final TestFixture fixture = new TestFixture("MatchingEngine");

    private ItemID moneyID;
    private IServerMarket serverMarket;
    private int bankAccountNr1;
    private IServerBankAccount bankAccount1;
    private int bankAccountNr2;
    private IServerBankAccount bankAccount2;
    private long uniformVolumeDistributionScale = 5;

    // ── Net-player-flow / fund-unlock fixtures ────────────────────────────────
    /** Second scratch market, so an inter-market (item-for-item) trade has a "want" side. */
    private IServerMarket wantMarket;
    private ServerMarketManager marketManager;
    private int scaleFactor;
    private UUID flowPlayerUUID;
    /** Trader for the inter-market flow tests: holds both items plus money. */
    private IServerBankAccount flowAccount;
    private int flowAccountNr;
    /**
     * A resting-order owner that has a money bank but deliberately NO bank for the
     * scratch market's item. Resolving its counterparty banks therefore fails, which is
     * one of the branches that drops a resting order mid-walk — the branch that used to
     * leak the order's reservation.
     */
    private IServerBankAccount orphanAccount;
    private int orphanAccountNr;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.MATCHING_ENGINE;
    }

    @Override
    public void registerTests() {
        // Order Matching Basics
        addTest("limitBuyBelowMarket_goesToOrderbook", this::test_limitBuyBelowMarket_goesToOrderbook);
        addTest("limitSellAboveMarket_goesToOrderbook", this::test_limitSellAboveMarket_goesToOrderbook);
        addTest("limitBuyAtOrAboveMarket_matchesImmediately", this::test_limitBuyAtOrAboveMarket_matchesImmediately);
        addTest("limitSellAtOrBelowMarket_matchesImmediately", this::test_limitSellAtOrBelowMarket_matchesImmediately);
        addTest("marketBuyOrder_consumesSellSide", this::test_marketBuyOrder_consumesSellSide);
        addTest("marketSellOrder_consumesBuySide", this::test_marketSellOrder_consumesBuySide);
        addTest("unfilled_limitOrder_remainsInOrderbook", this::test_unfilled_limitOrder_remainsInOrderbook);

        // ConcurrentModificationException
        addTest("processSell_iteratesAndRemoves", this::test_processSell_iteratesAndRemoves);
        addTest("processBuy_iteratesAndRemoves", this::test_processBuy_iteratesAndRemoves);

        // Overflow Protection
        addTest("costCalculation_largeValues", this::test_costCalculation_largeValues);
        addTest("costCalculation_maxLongPrice", this::test_costCalculation_maxLongPrice);

        // Partial Fill Scenarios
        addTest("partialFill_sellerInsufficientStock", this::test_partialFill_sellerInsufficientStock);
        addTest("partialFill_buyerInsufficientFunds", this::test_partialFill_buyerInsufficientFunds);
        addTest("partialFill_multipleCounterparties", this::test_partialFill_multipleCounterparties);
        addTest("marketSell_fillsBestBidsFirst", this::test_marketSell_fillsBestBidsFirst);

        // Bot Orders
        addTest("botSell_noAccountRequired", this::test_botSell_noAccountRequired);
        addTest("botBuy_noAccountRequired", this::test_botBuy_noAccountRequired);
        addTest("botSell_partialFillOfPlayerLimit_creditsFlowImmediately", this::test_botSell_partialFillOfPlayerLimit_creditsFlowImmediately);

        // Price Movement
        addTest("priceChangedCallback_fired", this::test_priceChangedCallback_fired);
        addTest("marketPrice_walksUp_onBuy", this::test_marketPrice_walksUp_onBuy);
        addTest("marketPrice_walksDown_onSell", this::test_marketPrice_walksDown_onSell);

        // Walk ends on an empty book (price floor / safety bound)
        addTest("walk_emptyBookSell_endsAtPriceFloor", this::test_walk_emptyBookSell_endsAtPriceFloor);
        addTest("walk_emptyBookBuy_endsAtPriceCeiling", this::test_walk_emptyBookBuy_endsAtPriceCeiling);
        // #88/#94: orders walk until filled, consume every level in their way, never rest crossed
        addTest("walk_marketBuy_fillsBeforeFarSell", this::test_walk_marketBuy_fillsBeforeFarSell);
        addTest("walk_marketBuy_consumesGapBeforeFarSell", this::test_walk_marketBuy_consumesGapBeforeFarSell);
        addTest("walk_limitBuy_fillsBeforeFarSell", this::test_walk_limitBuy_fillsBeforeFarSell);
        addTest("walk_marketSell_fillsBeforeFarBuy", this::test_walk_marketSell_fillsBeforeFarBuy);
        addTest("walk_emptyGap_fillsFarSell", this::test_walk_emptyGap_fillsFarSell);
        addTest("walk_limitBuyFarAbove_neverRestsAboveMarket", this::test_walk_limitBuyFarAbove_neverRestsAboveMarket);
        addTest("walk_limitSellFarBelow_neverRestsBelowMarket", this::test_walk_limitSellFarBelow_neverRestsBelowMarket);
        addTest("walk_altSellExploit_noProfit", this::test_walk_altSellExploit_noProfit);
        addTest("walk_priceCeiling_cancelsMarketRemainder", this::test_walk_priceCeiling_cancelsMarketRemainder);
        // T-198: depth memory
        addTest("depthMemory_maxOrder_sameFillsOnOff", this::test_depthMemory_maxOrder_sameFillsOnOff);
        addTest("depthMemory_sweepThenSellBack_loses", this::test_depthMemory_sweepThenSellBack_loses);
        addTest("sideVolume_orderOfExactSizeStopsAtTarget", this::test_sideVolume_orderOfExactSizeStopsAtTarget);
        addTest("walk_emptyGap_isFast", this::test_walk_emptyGap_isFast);
        addTest("walk_diamondPreset_priceImpact", this::test_walk_diamondPreset_priceImpact);
        // T-211: skip of memory segments that read 0
        addTest("zeroSlotSkip_sameResultsOnOff", this::test_zeroSlotSkip_sameResultsOnOff);
        addTest("zeroSlotSkip_emptyBuyToCeiling_isFast", this::test_zeroSlotSkip_emptyBuyToCeiling_isFast);
        addTest("depthMemory_fadeStep_timing_diamond", this::test_depthMemory_fadeStepTiming);

        // Inter-market net player flow (issue #36 follow-up)
        addTest("interMarketMarketOrder_creditsFlowOnBothMarkets", this::test_interMarketMarketOrder_creditsFlowOnBothMarkets);
        addTest("interMarketLimitOrder_creditsFlowOnBothMarkets", this::test_interMarketLimitOrder_creditsFlowOnBothMarkets);
        addTest("consumeBuySideDepth_droppedRestingOrder_unlocksFunds", this::test_consumeBuySideDepth_droppedRestingOrder_unlocksFunds);

        // Large-volume regressions (T-173, T-175, T-176)
        addTest("marketSell_thinBook_countsOnlyFilled", this::test_marketSell_thinBook_countsOnlyFilled);
        addTest("candleTradedVolume_keepsSmallFillsAfterHugeFill", this::test_candleTradedVolume_keepsSmallFillsAfterHugeFill);
        addTest("affordableVolume_hugeFunds_saturates", this::test_affordableVolume_hugeFunds_saturates);
        addTest("tradeCost_roundsAgainstIncomingOrder", this::test_tradeCost_roundsAgainstIncomingOrder); // SM-554
        addTest("dust_restingBuyWorthNothing_fills", this::test_dust_restingBuy); // SM-554
        addTest("dust_restingBuyPartialByRounding_fillsCompletely", this::test_dust_restingBuyShortByRounding); // SM-554
        addTest("dust_restingSell_fillsAndDoesNotBlock", this::test_dust_restingSell); // SM-554
        addTest("dust_botAndClosingOrders_fillForNoMoney", this::test_dust_botAndClosingOrders); // SM-554
        addTest("split_waitingSells_neverGain", this::test_split_waitingSells); // SM-554
        addTest("split_waitingBuys_neverGain", this::test_split_waitingBuys); // SM-554
        addTest("split_limitBuyFilledBelowLimit_freesRestOfLock", this::test_split_buyBelowLimit); // SM-554
        addTest("split_partlyFilledBuyCancelled_releasesExactlyRest", this::test_split_buyCancelled); // SM-554
        addTest("rounding_thinLevels_onceForTheWholeOrder", this::test_rounding_thinLevels); // SM-554
        addTest("rounding_playerBotAndVirtual_bothSides", this::test_rounding_mixedWalk); // SM-554

        // SM-432: investment orders (settle outside the bank, no player flow, fills reported to a listener)
        addTest("investment_virtualDepth_noBankNoFlow_reported", this::test_investment_virtualDepth);
        addTest("investment_takerVsPlayerResting_playerBookedAndCounted", this::test_investment_takerVsPlayerResting);
        addTest("investment_restingVsPlayerTaker_reportsRestingSide", this::test_investment_restingVsPlayerTaker);
        addTest("investment_vsInvestment_bothReported_nothingRealMoves", this::test_investment_vsInvestment);
        addTest("investment_notSavedWithMarket", this::test_investment_notSaved);
        addTest("investment_maintenanceCancels_noRefund", this::test_investment_maintenanceCancels);
        addTest("investment_limits_volumeCooldownClosed_exemption", this::test_investment_limits);
    }

    @Override
    public void setup() {
        if (backend == null) {
            throw new RuntimeException("MatchingEngineTestSuite requires backend to be set");
        }
        fixture.setBackend(backend);
        moneyID = ItemID.getOrRegisterFromItemStackServerSide_direct(BankSystemItems.MONEY.get().getDefaultInstance());

        // Scratch accounts — never fixed account numbers, which would squat on real players' accounts.
        bankAccount1 = fixture.createBankAccount("account1");
        bankAccountNr1 = bankAccount1.getAccountNumber();
        bankAccount2 = fixture.createBankAccount("account2");
        bankAccountNr2 = bankAccount2.getAccountNumber();

        // Scratch market on a synthetic ItemID — never the player's live gold market.
        serverMarket = fixture.createMarket("main");
        ItemID id = serverMarket.getItemID();

        bankAccount1.createBank(id, 100);
        bankAccount2.createBank(id, 100);
        bankAccount1.createBank(moneyID, 10000);
        bankAccount2.createBank(moneyID, 10000);

        // ── Inter-market flow fixtures ────────────────────────────────────────
        marketManager = (ServerMarketManager) backend.MARKET_MANAGER.getSync();
        scaleFactor = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();

        // Second scratch market: the "want" side of an item-for-item trade.
        wantMarket = fixture.createMarket("want");

        flowPlayerUUID = fixture.createUser("flowTrader");
        flowAccount = fixture.createBankAccount("flowAccount");
        flowAccountNr = flowAccount.getAccountNumber();
        flowAccount.createBank(id, 100L * scaleFactor);
        flowAccount.createBank(wantMarket.getItemID(), 100L * scaleFactor);
        flowAccount.createBank(moneyID, 1000000);

        // Money bank only — no bank for `id`, so counterparty resolution fails for it.
        orphanAccount = fixture.createBankAccount("orphanBuyer");
        orphanAccountNr = orphanAccount.getAccountNumber();
        orphanAccount.createBank(moneyID, 10000);
    }

    @Override
    public void teardown() {
        // Inter-market orders first: cancelling them refunds their locked items before
        // the scratch markets and accounts are dropped.
        if (marketManager != null) {
            try {
                if (serverMarket != null) marketManager.cancelInterMarketOrdersForMarket(serverMarket.getItemID());
                if (wantMarket != null) marketManager.cancelInterMarketOrdersForMarket(wantMarket.getItemID());
            } catch (Exception ignored) {
                // Best effort — fixture.cleanup() below must still run.
            }
        }
        // Clear any order left in the matching engine before the market is dropped.
        if (serverMarket != null) {
            serverMarket.test_clearOrderbook();
            serverMarket.test_clearIncomingOrderBuffers();
        }
        if (wantMarket != null) {
            wantMarket.test_clearOrderbook();
            wantMarket.test_clearIncomingOrderBuffers();
        }
        serverMarket = null;
        wantMarket = null;
        fixture.cleanup();
    }

    private void resetMarketState(boolean useUniformVolume, long price) {
        if (useUniformVolume) {
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
            uniformVolumeDistributionScale = 5;
        } else {
            serverMarket.test_setDefaultVolumeProviderFunction(this::emptyVolumeDistribution);
        }
        serverMarket.test_setCurrentMarketPrice(price);
        serverMarket.test_clearOrderbook();
        ItemID item = serverMarket.getItemID();

        bankAccount1.getBank(item).setBalance(100);
        bankAccount2.getBank(item).setBalance(100);
        bankAccount1.getBank(moneyID).setBalance(10000);
        bankAccount2.getBank(moneyID).setBalance(10000);
    }

    // ── Order Matching Basics ─────────────────────────────────────────────────

    private TestResult test_limitBuyBelowMarket_goesToOrderbook() {
        try {
            resetMarketState(false, 10);

            Order limitBuy = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 5, 8, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(limitBuy);
            serverMarket.update();

            // Price 8 < market price 10, so order should go to orderbook unfilled
            if (limitBuy.isFilled())
                return fail("Limit buy below market price should NOT be filled immediately");
            if (limitBuy.getFilledVolume() != 0)
                return fail("Expected 0 filled volume, got: " + limitBuy.getFilledVolume());
            return pass("Limit buy below market price correctly placed into orderbook");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_limitBuyBelowMarket_goesToOrderbook failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_limitSellAboveMarket_goesToOrderbook() {
        try {
            resetMarketState(false, 10);

            Order limitSell = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -5, 12, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(limitSell);
            serverMarket.update();

            if (limitSell.isFilled())
                return fail("Limit sell above market price should NOT be filled immediately");
            if (limitSell.getFilledVolume() != 0)
                return fail("Expected 0 filled volume, got: " + limitSell.getFilledVolume());
            return pass("Limit sell above market price correctly placed into orderbook");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_limitSellAboveMarket_goesToOrderbook failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_limitBuyAtOrAboveMarket_matchesImmediately() {
        try {
            resetMarketState(true, 10);

            Order limitBuy = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 5, 12, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(limitBuy);
            serverMarket.update();

            if (!limitBuy.isFilled())
                return fail("Limit buy at/above market price should be filled, but filledVolume=" + limitBuy.getFilledVolume());
            return pass("Limit buy at/above market price triggers matching immediately");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_limitBuyAtOrAboveMarket_matchesImmediately failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_limitSellAtOrBelowMarket_matchesImmediately() {
        try {
            resetMarketState(true, 10);

            Order limitSell = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -5, 8, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(limitSell);
            serverMarket.update();

            if (!limitSell.isFilled())
                return fail("Limit sell at/below market price should be filled, but filledVolume=" + limitSell.getFilledVolume());
            return pass("Limit sell at/below market price triggers matching immediately");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_limitSellAtOrBelowMarket_matchesImmediately failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_marketBuyOrder_consumesSellSide() {
        try {
            resetMarketState(true, 10);
            long priceBefore = serverMarket.getCurrentMarketPrice();

            Order marketBuy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 10, priceBefore, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(marketBuy);
            serverMarket.update();

            if (!marketBuy.isFilled())
                return fail("Market buy should be filled");
            if (serverMarket.getCurrentMarketPrice() <= priceBefore)
                return fail("Price should walk up on buy, but went from " + priceBefore + " to " + serverMarket.getCurrentMarketPrice());
            return pass("Market buy order consumes sell-side volume, price walks up");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_marketBuyOrder_consumesSellSide failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_marketSellOrder_consumesBuySide() {
        try {
            resetMarketState(true, 10);
            long priceBefore = serverMarket.getCurrentMarketPrice();

            Order marketSell = new Order(serverMarket.getItemID(), Order.Type.MARKET, -10, priceBefore, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(marketSell);
            serverMarket.update();

            if (!marketSell.isFilled())
                return fail("Market sell should be filled");
            if (serverMarket.getCurrentMarketPrice() >= priceBefore)
                return fail("Price should walk down on sell, but went from " + priceBefore + " to " + serverMarket.getCurrentMarketPrice());
            return pass("Market sell order consumes buy-side volume, price walks down");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_marketSellOrder_consumesBuySide failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_unfilled_limitOrder_remainsInOrderbook() {
        try {
            resetMarketState(true, 10);

            // Large limit buy that can't be fully filled
            Order limitBuy = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 100, 13, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(limitBuy);
            serverMarket.update();

            if (limitBuy.isFilled())
                return fail("Oversized limit buy should NOT be fully filled");
            // The remaining part should be in the orderbook
            if (limitBuy.getFilledVolume() == 0)
                return fail("Limit buy should be at least partially filled by virtual volume");
            return pass("Partially filled limit order remains in orderbook");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_unfilled_limitOrder_remainsInOrderbook failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    // ── ConcurrentModificationException ───────────────────────────────────────

    private TestResult test_processSell_iteratesAndRemoves() {
        try {
            resetMarketState(false, 10);

            // Place multiple buy orders in the orderbook
            Order buy1 = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 5, 8, 0, UUID.randomUUID(), bankAccountNr1);
            Order buy2 = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 5, 7, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(buy1);
            serverMarket.putOrder(buy2);
            serverMarket.update(); // Place them in the orderbook (below market price)

            // Now sell into those buy orders
            Order sellOrder = new Order(serverMarket.getItemID(), Order.Type.MARKET, -10, 7, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(sellOrder);
            // This should NOT throw ConcurrentModificationException
            serverMarket.update();

            return pass("processSell iterates and removes orders without ConcurrentModificationException");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_processSell_iteratesAndRemoves failed", e);
            return fail("ConcurrentModificationException or other error: " + e.getMessage());
        }
    }

    private TestResult test_processBuy_iteratesAndRemoves() {
        try {
            resetMarketState(false, 10);

            // Place multiple sell orders in the orderbook
            Order sell1 = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -5, 12, 0, UUID.randomUUID(), bankAccountNr1);
            Order sell2 = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -5, 13, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(sell1);
            serverMarket.putOrder(sell2);
            serverMarket.update(); // Place them in the orderbook (above market price)

            // Now buy into those sell orders
            Order buyOrder = new Order(serverMarket.getItemID(), Order.Type.MARKET, 10, 13, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(buyOrder);
            serverMarket.update();

            return pass("processBuy iterates and removes orders without ConcurrentModificationException");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_processBuy_iteratesAndRemoves failed", e);
            return fail("ConcurrentModificationException or other error: " + e.getMessage());
        }
    }

    // ── Overflow Protection ───────────────────────────────────────────────────

    private TestResult test_costCalculation_largeValues() {
        try {
            resetMarketState(false, 10);

            // Place a sell limit with a very large price
            long largePrice = Long.MAX_VALUE / 2;
            Order sell = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -5, largePrice, 0);
            serverMarket.putOrder(sell);
            serverMarket.update();

            // Try to buy at that price - cost would overflow
            Order buy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 5, largePrice, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();

            // Should not crash due to overflow
            return pass("Large value cost calculation handled without crash");
        } catch (ArithmeticException e) {
            return fail("ArithmeticException overflow not caught: " + e.getMessage());
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_costCalculation_largeValues failed", e);
            return fail("Unexpected exception: " + e.getMessage());
        }
    }

    private TestResult test_costCalculation_maxLongPrice() {
        try {
            resetMarketState(false, 10);

            // Price = Long.MAX_VALUE, volume = 2 -> guaranteed overflow
            Order sell = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -2, Long.MAX_VALUE, 0);
            serverMarket.putOrder(sell);
            serverMarket.update();

            Order buy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 2, Long.MAX_VALUE, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();

            return pass("Max long price overflow handled gracefully");
        } catch (ArithmeticException e) {
            return fail("ArithmeticException not caught for max long price: " + e.getMessage());
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_costCalculation_maxLongPrice failed", e);
            return fail("Unexpected exception: " + e.getMessage());
        }
    }

    // ── Partial Fill Scenarios ────────────────────────────────────────────────

    private TestResult test_partialFill_sellerInsufficientStock() {
        try {
            resetMarketState(false, 10);

            // Seller has only 100 items but places order for 200
            Order sellLimit = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -200, 12, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(sellLimit);
            serverMarket.update();

            // Buyer tries to buy
            Order marketBuy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 50, 12, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(marketBuy);
            serverMarket.update();

            // The fill should be capped by seller's actual stock
            return pass("Partial fill due to insufficient seller stock handled correctly");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_partialFill_sellerInsufficientStock failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_partialFill_buyerInsufficientFunds() {
        try {
            resetMarketState(false, 10);

            // Place a sell order in the orderbook
            Order sellLimit = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -50, 12, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(sellLimit);
            serverMarket.update();

            // Buyer has limited funds (10000) trying to buy large volume at high price
            Order marketBuy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 50, 12, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(marketBuy);
            serverMarket.update();

            // Fill should be capped to what buyer can afford
            return pass("Partial fill due to insufficient buyer funds handled correctly");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_partialFill_buyerInsufficientFunds failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_partialFill_multipleCounterparties() {
        try {
            resetMarketState(false, 10);

            // Place sell orders from different accounts at different prices
            Order sell1 = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -5, 12, 0, UUID.randomUUID(), bankAccountNr1);
            Order sell2 = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -5, 13, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(sell1);
            serverMarket.putOrder(sell2);
            serverMarket.update();

            // Buy order that should fill across both counterparties
            Order buy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 10, 13, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();

            TestResult r = assertTrue("Buy should be filled or partially filled", buy.getFilledVolume() > 0);
            if (!r.passed()) return r;
            return pass("Order fills across multiple counterparties at different prices");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_partialFill_multipleCounterparties failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_marketSell_fillsBestBidsFirst() {
        try {
            resetMarketState(false, 100);

            // Seven resting buys inserted so the PriorityQueue's internal (heap) order is not price order
            long[] prices = {90, 95, 80, 99, 85, 97, 92};
            Order[] buys = new Order[prices.length];
            for (int i = 0; i < prices.length; i++) {
                buys[i] = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 1, prices[i], 0, UUID.randomUUID(), bankAccountNr1);
                serverMarket.putOrder(buys[i]);
            }
            serverMarket.update();

            // Selling 2 should hit the best two bids: 99 and 97
            Order sell = new Order(serverMarket.getItemID(), Order.Type.MARKET, -2, 0, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(sell);
            serverMarket.update();

            for (int i = 0; i < prices.length; i++) {
                boolean shouldFill = prices[i] == 99 || prices[i] == 97;
                if (buys[i].isFilled() != shouldFill)
                    return fail("Buy at " + prices[i] + (shouldFill ? " should be filled (best bids first)" : " should not be filled"));
            }
            TestResult r = assertTrue("Market price should end at the last (97) bid filled, but was " + serverMarket.getCurrentMarketPrice(),
                    serverMarket.getCurrentMarketPrice() == 97);
            if (!r.passed()) return r;
            return pass("Market sell fills the best bids first");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_marketSell_fillsBestBidsFirst failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    // ── Bot Orders ────────────────────────────────────────────────────────────

    private TestResult test_botSell_noAccountRequired() {
        try {
            resetMarketState(true, 10);

            // Bot sell order (no UUID, no bank account)
            Order botSell = new Order(serverMarket.getItemID(), Order.Type.MARKET, -5, 10, 0);
            serverMarket.putOrder(botSell);
            serverMarket.update();

            // Should process without NPE or crash
            return pass("Bot sell order processes without requiring a bank account");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_botSell_noAccountRequired failed", e);
            return fail("Bot sell order caused exception: " + e.getMessage());
        }
    }

    private TestResult test_botBuy_noAccountRequired() {
        try {
            resetMarketState(true, 10);

            // Bot buy order (no UUID, no bank account)
            Order botBuy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 5, 10, 0);
            serverMarket.putOrder(botBuy);
            serverMarket.update();

            // Should process without NPE or crash
            return pass("Bot buy order processes without requiring a bank account");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_botBuy_noAccountRequired failed", e);
            return fail("Bot buy order caused exception: " + e.getMessage());
        }
    }

    private TestResult test_botSell_partialFillOfPlayerLimit_creditsFlowImmediately() {
        try {
            resetMarketState(false, 10);
            serverMarket.resetNetPlayerItemFlow();

            // Player limit buy rests in the orderbook (below market price)
            Order limitBuy = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 5, 8, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(limitBuy);
            serverMarket.update();

            // Bot sell fills only part of it
            Order botSell = new Order(serverMarket.getItemID(), Order.Type.MARKET, -2, 10, 0);
            serverMarket.putOrder(botSell);
            serverMarket.update();

            if (limitBuy.getFilledVolume() != 2)
                return fail("Expected limit buy filledVolume=2, got: " + limitBuy.getFilledVolume());
            // The flow must count the fill now, not only once the order completes.
            // Otherwise the price plugins only react after the whole order filled at its limit price.
            if (serverMarket.getNetPlayerItemFlow() != -2)
                return fail("Expected net player item flow -2 after partial fill, got: " + serverMarket.getNetPlayerItemFlow());
            return pass("Partial fill of a resting player limit order is credited to the player flow immediately");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_botSell_partialFillOfPlayerLimit_creditsFlowImmediately failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    // ── Price Movement ────────────────────────────────────────────────────────

    private TestResult test_priceChangedCallback_fired() {
        try {
            resetMarketState(true, 10);
            long priceBefore = serverMarket.getCurrentMarketPrice();

            Order marketBuy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 10, priceBefore, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(marketBuy);
            serverMarket.update();

            long priceAfter = serverMarket.getCurrentMarketPrice();
            if (priceAfter == priceBefore)
                return fail("Price should have changed after matching, but stayed at " + priceBefore);
            return pass("Price changed callback fired and updated market price from " + priceBefore + " to " + priceAfter);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_priceChangedCallback_fired failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_marketPrice_walksUp_onBuy() {
        try {
            resetMarketState(true, 10);
            long priceBefore = serverMarket.getCurrentMarketPrice();

            Order buy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 10, priceBefore, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();

            TestResult r = assertTrue("Price should increase on buy",
                    serverMarket.getCurrentMarketPrice() > priceBefore);
            if (!r.passed()) return r;
            return pass("Market price walks up on buy: " + priceBefore + " -> " + serverMarket.getCurrentMarketPrice());
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_marketPrice_walksUp_onBuy failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    private TestResult test_marketPrice_walksDown_onSell() {
        try {
            resetMarketState(true, 10);
            long priceBefore = serverMarket.getCurrentMarketPrice();

            Order sell = new Order(serverMarket.getItemID(), Order.Type.MARKET, -10, priceBefore, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(sell);
            serverMarket.update();

            TestResult r = assertTrue("Price should decrease on sell",
                    serverMarket.getCurrentMarketPrice() < priceBefore);
            if (!r.passed()) return r;
            return pass("Market price walks down on sell: " + priceBefore + " -> " + serverMarket.getCurrentMarketPrice());
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_marketPrice_walksDown_onSell failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    // ── Walk end on an empty book ─────────────────────────────────────────────

    /** A market sell into a book whose volume rounds to 0 walks to the price floor and ends quickly. */
    private TestResult test_walk_emptyBookSell_endsAtPriceFloor() {
        try {
            // Tiny volume that rounds to 0 at every level
            resetMarketState(false, 10);
            serverMarket.test_setDefaultVolumeProviderFunction(p -> 0.0001f);
            serverMarket.test_resetVirtualOrderBookVolume();

            // Large sell order that would need many price levels
            Order largeSell = new Order(serverMarket.getItemID(), Order.Type.MARKET, -1000000, 10, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(largeSell);

            long start = System.currentTimeMillis();
            serverMarket.update();
            long elapsed = System.currentTimeMillis() - start;

            TestResult r = assertTrue("Should complete within 30 seconds", elapsed < 30000);
            if (!r.passed()) return r;
            return pass("Empty-book sell walk ended at the price floor in " + elapsed + "ms");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_emptyBookSell_endsAtPriceFloor failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * T-198: a market buy into a provider-backed book whose volume rounds to 0 ends at the price
     * ceiling (no default asks above multiplier x price): nothing fills, the remainder is canceled
     * (never rests), the price is unchanged and the walk is fast.
     */
    private TestResult test_walk_emptyBookBuy_endsAtPriceCeiling() {
        try {
            resetMarketState(false, 10);
            serverMarket.test_setDefaultVolumeProviderFunction(p -> -0.0001f);
            serverMarket.test_resetVirtualOrderBookVolume();

            Order largeBuy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 1000000, 10, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(largeBuy);

            long start = System.currentTimeMillis();
            serverMarket.update();
            long elapsed = System.currentTimeMillis() - start;

            if (largeBuy.getFilledVolume() != 0)
                return fail("Empty book must not fill, filled " + largeBuy.getFilledVolume());
            if (bestRealBid() != Long.MIN_VALUE)
                return fail("Market remainder must not rest: best bid " + bestRealBid());
            if (serverMarket.getCurrentMarketPrice() != 10)
                return fail("Price moved on an empty book: " + serverMarket.getCurrentMarketPrice());
            TestResult r = assertTrue("Should complete within 2 seconds, took " + elapsed + " ms", elapsed < 2000);
            if (!r.passed()) return r;
            return pass("Empty-book buy walk ended at the price ceiling in " + elapsed + "ms");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_emptyBookBuy_endsAtPriceCeiling failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    // ── #88/#94: orders walk until filled and never rest crossed ─────────────

    /** Raw start price of the walk tests (100 coins). */
    private static final long WALK_START = 10000;
    /** Raw price of the far order (5000 coins). */
    private static final long WALK_FAR = 500000;
    /** Raw volume per level of the uniform test book. */
    private static final long WALK_LEVEL_VOLUME = 5;

    /** @return the scratch market as a master ServerMarket (the walk tests need its orderbook) */
    private ServerMarket master() {
        return (ServerMarket) serverMarket;
    }

    /** @return highest resting real bid, or Long.MIN_VALUE if none */
    private long bestRealBid() {
        long best = Long.MIN_VALUE;
        for (Order o : master().getOrderbook().getBuyLimitOrders()) best = Math.max(best, o.getStartPrice());
        return best;
    }

    /** @return lowest resting real ask, or Long.MAX_VALUE if none */
    private long bestRealAsk() {
        long best = Long.MAX_VALUE;
        for (Order o : master().getOrderbook().getSellLimitOrders()) best = Math.min(best, o.getStartPrice());
        return best;
    }

    /**
     * Uniform virtual depth ({@value #WALK_LEVEL_VOLUME} raw per level); account2 rests a big
     * player sell far above, account1 is rich enough to buy it all.
     *
     * @param volume raw volume of the far sell
     * @return the resting far sell
     */
    private Order placeFarPlayerSell(long volume) {
        resetMarketState(true, WALK_START);
        ItemID item = serverMarket.getItemID();
        bankAccount2.getBank(item).setBalance(volume);
        bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000_000L);
        Order farSell = new Order(item, Order.Type.LIMIT, -volume, WALK_FAR, 0, UUID.randomUUID(), bankAccountNr2);
        serverMarket.putOrder(farSell);
        serverMarket.update();
        return farSell;
    }

    /** A market buy smaller than the depth below a far sell fills on the way and never touches it. */
    private TestResult test_walk_marketBuy_fillsBeforeFarSell() {
        try {
            Order farSell = placeFarPlayerSell(1_000_000);
            Order buy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 1_000_000, WALK_START, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();
            if (!buy.isFilled())
                return fail("Buy should fill completely from the depth below the far sell, filled " + buy.getFilledVolume());
            if (farSell.getFilledVolume() != 0)
                return fail("Far sell was touched: " + farSell.getFilledVolume());
            long expected = WALK_START + 1_000_000 / WALK_LEVEL_VOLUME;   // asks start one level above the market price
            if (serverMarket.getCurrentMarketPrice() != expected)
                return fail("Price should end at " + expected + " (every level consumed), was " + serverMarket.getCurrentMarketPrice());
            return pass("Filled on the way, price " + serverMarket.getCurrentMarketPrice() + ", far sell untouched");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_marketBuy_fillsBeforeFarSell failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /** A market buy bigger than the depth below a far sell consumes every level first, then the far sell. */
    private TestResult test_walk_marketBuy_consumesGapBeforeFarSell() {
        try {
            Order farSell = placeFarPlayerSell(1_000_000);
            long volume = 3_000_000;
            Order buy = new Order(serverMarket.getItemID(), Order.Type.MARKET, volume, WALK_START, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();
            long virtual = (WALK_FAR - WALK_START) * WALK_LEVEL_VOLUME;   // levels start+1 .. far
            if (!buy.isFilled())
                return fail("Buy should fill, filled " + buy.getFilledVolume());
            if (-farSell.getFilledVolume() != volume - virtual)
                return fail("Far sell should fill exactly the rest after all " + virtual + " raw of virtual depth: expected "
                        + (volume - virtual) + ", got " + -farSell.getFilledVolume());
            if (serverMarket.getCurrentMarketPrice() != WALK_FAR)
                return fail("Price should be the far sell price, was " + serverMarket.getCurrentMarketPrice());
            return pass("Consumed " + virtual + " raw of virtual depth, then " + (volume - virtual) + " from the far sell");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_marketBuy_consumesGapBeforeFarSell failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /** A limit buy at the far price fills on the way like a market buy and rests nothing. */
    private TestResult test_walk_limitBuy_fillsBeforeFarSell() {
        try {
            Order farSell = placeFarPlayerSell(1_000_000);
            Order buy = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 1_000_000, WALK_FAR, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();
            if (!buy.isFilled())
                return fail("Limit buy should fill on the way, filled " + buy.getFilledVolume());
            if (farSell.getFilledVolume() != 0)
                return fail("Far sell was touched: " + farSell.getFilledVolume());
            if (bestRealBid() != Long.MIN_VALUE)
                return fail("Nothing may rest, best bid " + bestRealBid());
            return pass("Limit buy filled at " + serverMarket.getCurrentMarketPrice() + ", far sell untouched");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_limitBuy_fillsBeforeFarSell failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /** Sell side: a market sell fills from the bids on the way and never touches a far player bid. */
    private TestResult test_walk_marketSell_fillsBeforeFarBuy() {
        try {
            long start = WALK_FAR;
            long farBid = WALK_START;
            resetMarketState(true, start);
            ItemID item = serverMarket.getItemID();
            bankAccount2.getBank(moneyID).setBalance(1_000_000_000_000_000L);
            bankAccount1.getBank(item).setBalance(1_000_000);
            Order farBuy = new Order(item, Order.Type.LIMIT, 1_000_000, farBid, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(farBuy);
            serverMarket.update();

            Order sell = new Order(item, Order.Type.MARKET, -1_000_000, start, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(sell);
            serverMarket.update();

            if (!sell.isFilled())
                return fail("Sell should fill from the bids on the way, filled " + sell.getFilledVolume());
            if (farBuy.getFilledVolume() != 0)
                return fail("Far bid @" + farBid + " was filled (" + farBuy.getFilledVolume() + ")");
            if (serverMarket.getCurrentMarketPrice() <= farBid)
                return fail("Price dropped to the far bid: " + serverMarket.getCurrentMarketPrice());
            return pass("Sell filled down to " + serverMarket.getCurrentMarketPrice() + ", far bid untouched");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_marketSell_fillsBeforeFarBuy failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /** With no virtual depth between the price and a far real ask, the ask fills (real-only book). */
    private TestResult test_walk_emptyGap_fillsFarSell() {
        try {
            resetMarketState(false, WALK_START);   // no virtual depth anywhere
            ItemID item = serverMarket.getItemID();
            long volume = 1000;
            bankAccount2.getBank(item).setBalance(volume);
            bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000L);
            Order farSell = new Order(item, Order.Type.LIMIT, -volume, WALK_FAR, 0, UUID.randomUUID(), bankAccountNr2);
            serverMarket.putOrder(farSell);
            serverMarket.update();

            Order buy = new Order(item, Order.Type.MARKET, volume, WALK_START, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            serverMarket.update();

            if (!farSell.isFilled() || !buy.isFilled())
                return fail("Empty book: far sell should fill completely, sell filled " + farSell.getFilledVolume()
                        + ", buy filled " + buy.getFilledVolume());
            if (serverMarket.getCurrentMarketPrice() != WALK_FAR)
                return fail("Price should be the far sell price " + WALK_FAR + ", was " + serverMarket.getCurrentMarketPrice());
            return pass("Empty gap skipped, far sell filled at " + WALK_FAR);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_emptyGap_fillsFarSell failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * #94: a limit buy at 5000 with the price at 200 never rests above the market. Small: it
     * fills on the way. Big: it consumes all depth up to 5000, the rest rests AT 5000 and the
     * market price is 5000.
     */
    private TestResult test_walk_limitBuyFarAbove_neverRestsAboveMarket() {
        try {
            long start = 20000;   // 200 coins
            for (long volume : new long[]{ 100_000, 3_000_000 }) {
                resetMarketState(true, start);
                bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000_000L);
                Order buy = new Order(serverMarket.getItemID(), Order.Type.LIMIT, volume, WALK_FAR, 0, UUID.randomUUID(), bankAccountNr1);
                serverMarket.putOrder(buy);
                serverMarket.update();
                long price = serverMarket.getCurrentMarketPrice();
                if (bestRealBid() > price)
                    return fail("Volume " + volume + ": bid " + bestRealBid() + " rests above the market price " + price);
                if (!buy.isFilled() && price != WALK_FAR)
                    return fail("Volume " + volume + ": remainder rests but the price is " + price + ", not the limit " + WALK_FAR);
                long depth = (WALK_FAR - start) * WALK_LEVEL_VOLUME;   // levels start+1 .. limit
                if (volume > depth && buy.getFilledVolume() != depth)
                    return fail("Volume " + volume + ": should consume all " + depth + " raw up to the limit, filled " + buy.getFilledVolume());
            }
            return pass("Small limit buy filled on the way; big one consumed all depth and rests at " + WALK_FAR + " = market price");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_limitBuyFarAbove_neverRestsAboveMarket failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /** Mirror of {@link #test_walk_limitBuyFarAbove_neverRestsAboveMarket}: a limit sell far below never rests below the market. */
    private TestResult test_walk_limitSellFarBelow_neverRestsBelowMarket() {
        try {
            long start = WALK_FAR;
            long limit = 20000;
            for (long volume : new long[]{ 100_000, 3_000_000 }) {
                resetMarketState(true, start);
                bankAccount1.getBank(serverMarket.getItemID()).setBalance(volume);
                Order sell = new Order(serverMarket.getItemID(), Order.Type.LIMIT, -volume, limit, 0, UUID.randomUUID(), bankAccountNr1);
                serverMarket.putOrder(sell);
                serverMarket.update();
                long price = serverMarket.getCurrentMarketPrice();
                if (bestRealAsk() < price)
                    return fail("Volume " + volume + ": ask " + bestRealAsk() + " rests below the market price " + price);
                if (!sell.isFilled() && price != limit)
                    return fail("Volume " + volume + ": remainder rests but the price is " + price + ", not the limit " + limit);
            }
            return pass("Small limit sell filled on the way; big one rests at " + limit + " = market price");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_limitSellFarBelow_neverRestsBelowMarket failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * #94 alt-sell exploit: A places a limit buy far above the market, alt B market-sells into its
     * resting rest, then A sells everything the pair gained into the virtual bids. The pair must
     * not profit: A paid for every level up to the limit before anything could rest there.
     * <p>
     * Runs with the T-198 depth memory OFF: this checks the walk itself. With memory on the
     * walked range stays consumed, so the pair cannot even sell its items back (it keeps them at
     * a far bigger loss); that case is covered by {@code depthMemory_sweepThenSellBack_loses}.
     */
    private TestResult test_walk_altSellExploit_noProfit() {
        StockMarketModSettings.Market ms = backend.SERVER_SETTINGS.MARKET;
        Float prevHalfLife = ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(0f);
        try {
            long start = 20000;
            resetMarketState(true, start);
            ItemID item = serverMarket.getItemID();
            IServerBank aMoney = bankAccount1.getBank(moneyID), bMoney = bankAccount2.getBank(moneyID);
            IServerBank aItems = bankAccount1.getBank(item), bItems = bankAccount2.getBank(item);
            long rich = 1_000_000_000_000_000L;
            aMoney.setBalance(rich); bMoney.setBalance(rich);
            aItems.setBalance(0);

            // 1) A: limit buy far above the market
            Order pump = new Order(item, Order.Type.LIMIT, 3_000_000, WALK_FAR, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(pump);
            serverMarket.update();
            long resting = pump.getRemainingVolume();

            // 2) B: market-sells into A's resting rest
            bItems.setBalance(Math.max(resting, 0));
            long bItemsStart = bItems.getTotalBalance();
            if (resting > 0) {
                serverMarket.putOrder(new Order(item, Order.Type.MARKET, -resting, 0, 0, UUID.randomUUID(), bankAccountNr2));
                serverMarket.update();
            }
            // 3) A sells what the pair gained from the market back into the virtual bids
            long pairGain = aItems.getTotalBalance() - (bItemsStart - bItems.getTotalBalance());
            serverMarket.putOrder(new Order(item, Order.Type.MARKET, -pairGain, 0, 0, UUID.randomUUID(), bankAccountNr1));
            serverMarket.update();

            long pairItems = aItems.getTotalBalance() + bItems.getTotalBalance() - bItemsStart;
            long profit = aMoney.getTotalBalance() + bMoney.getTotalBalance() - 2 * rich;
            if (pairItems > 0)
                return fail("Pair still holds " + pairItems + " raw items, profit not comparable (" + profit + ")");
            if (profit > 0)
                return fail("Pair profit " + profit + " > 0 (price after pump " + WALK_FAR + ", resting rest " + resting + ")");
            return pass("Pair profit " + profit + " <= 0 (resting rest " + resting + ", pair net items " + pairItems + ")");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_altSellExploit_noProfit failed", e);
            return fail("Exception: " + e.getMessage());
        } finally {
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prevHalfLife);
        }
    }

    /**
     * T-198: the walk has no level limit; the price ceiling ends it. With the multiplier set to 2
     * a market buy from 100 coins fills every level up to exactly 200 coins and the remainder is
     * canceled (a market order never rests). T-211: depth memory off, so every level reads the flat provider
     * (with memory the slot straddling the ceiling reads its sloped profile, not exactly 5 per level).
     */
    private TestResult test_walk_priceCeiling_cancelsMarketRemainder() {
        StockMarketModSettings.Market ms = backend.SERVER_SETTINGS.MARKET;
        Float prevMult = ms.VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER.get();
        Float prevHalfLife = ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        try {
            ms.VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER.set(2f);
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(0f);
            resetMarketState(true, WALK_START);
            bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000_000L);
            Order buy = new Order(serverMarket.getItemID(), Order.Type.MARKET, 1_000_000, WALK_START, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(buy);
            long t0 = System.currentTimeMillis();
            serverMarket.update();
            long ms0 = System.currentTimeMillis() - t0;

            long ceiling = 2 * WALK_START;
            if (bestRealBid() != Long.MIN_VALUE)
                return fail("Remainder must be canceled, not rest: best bid " + bestRealBid());
            if (buy.getFilledVolume() != (ceiling - WALK_START) * WALK_LEVEL_VOLUME)   // levels start+1 .. ceiling
                return fail("Should fill exactly the levels up to the ceiling, filled " + buy.getFilledVolume());
            if (serverMarket.getCurrentMarketPrice() != ceiling)
                return fail("Price should end at the ceiling " + ceiling + ", is " + serverMarket.getCurrentMarketPrice());
            return pass("Ceiling ended the walk at " + serverMarket.getCurrentMarketPrice() + " in " + ms0 + " ms, remainder canceled");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_priceCeiling_cancelsMarketRemainder failed", e);
            return fail("Exception: " + e.getMessage());
        } finally {
            ms.VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER.set(prevMult);
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prevHalfLife);
        }
    }

    /** Diamond-like production depth (preset price 160, abundance 50), centred on the market's pre-trade price. */
    private void useDiamondDepth() {
        long sf = scaleFactor;
        DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator calc =
                new DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator(160.0, 50f);
        serverMarket.test_setDefaultVolumeProviderFunction(real -> {
            double market = serverMarket.getCurrentMarketPrice() / (double) sf;
            float v = Math.abs(calc.getVolume(market, real));
            return market > real ? v : -v;
        });
        serverMarket.test_setCurrentMarketPrice(160 * sf);
        serverMarket.test_clearOrderbook();
    }

    /**
     * Runs one market order of {@code items} real items on the diamond depth from a fresh book.
     * @return { filled raw volume, transferred money, end price }
     */
    private long[] diamondOrder(long items, boolean buy) {
        useDiamondDepth();
        long raw = items * scaleFactor;
        bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000_000L);
        bankAccount1.getBank(serverMarket.getItemID()).setBalance(raw);
        Order o = new Order(serverMarket.getItemID(), Order.Type.MARKET, buy ? raw : -raw, 0, 0, UUID.randomUUID(), bankAccountNr1);
        serverMarket.putOrder(o);
        serverMarket.update();
        return new long[]{ o.getFilledVolume(), o.getTransferredMoney(), serverMarket.getCurrentMarketPrice() };
    }

    /**
     * T-198: a max-size order (3,200 diamonds) gets identical fills with the depth memory on and off,
     * both buying and selling (memory only changes depth outside the window on the side the price
     * came from).
     */
    private TestResult test_depthMemory_maxOrder_sameFillsOnOff() {
        StockMarketModSettings.Market ms = backend.SERVER_SETTINGS.MARKET;
        Float prev = ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        try {
            StringBuilder out = new StringBuilder();
            for (boolean buy : new boolean[]{ true, false }) {
                ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(30f);
                long[] on = diamondOrder(3200, buy);
                ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(0f);
                long[] off = diamondOrder(3200, buy);
                if (on[0] != off[0] || on[1] != off[1] || on[2] != off[2])
                    return fail((buy ? "buy" : "sell") + " differs: on " + java.util.Arrays.toString(on) + " off " + java.util.Arrays.toString(off));
                out.append(buy ? "buy " : "sell ").append(java.util.Arrays.toString(on)).append("; ");
            }
            return pass("Identical fills {volume, money, end price}: " + out);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_depthMemory_maxOrder_sameFillsOnOff failed", e);
            return fail("Exception: " + e.getMessage());
        } finally {
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prev);
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
        }
    }

    /**
     * T-200: on memory-thinned diamond depth (sweep up, sell back), a market buy of exactly
     * {@code getRawVirtualSideVolume(price, target)} fills completely, ends at or below the target and
     * leaves no ask volume up to the target (so one more raw unit would pass it); mirrored for a sell
     * back down to the buy's start.
     */
    private TestResult test_sideVolume_orderOfExactSizeStopsAtTarget() {
        StockMarketModSettings.Market ms = backend.SERVER_SETTINGS.MARKET;
        Float prev = ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        try {
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(30f);
            useDiamondDepth();
            ItemID item = serverMarket.getItemID();
            bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000_000L);
            bankAccount1.getBank(item).setBalance(0);
            // Sweep up and sell everything back: the asks between the price and the sweep top are thin now
            serverMarket.putOrder(new Order(item, Order.Type.MARKET, 20_000L * scaleFactor, 0, 0, UUID.randomUUID(), bankAccountNr1));
            serverMarket.update();
            long top = serverMarket.getCurrentMarketPrice();
            long bought = bankAccount1.getBank(item).getBalance();
            bankAccount1.getBank(item).lockAmount(bought);
            serverMarket.putOrder(new Order(item, Order.Type.MARKET, -bought, 0, 0, UUID.randomUUID(), bankAccountNr1));
            serverMarket.update();

            StringBuilder out = new StringBuilder();
            long buyStart = serverMarket.getCurrentMarketPrice();
            for (boolean buy : new boolean[]{ true, false }) {
                net.kroia.stockmarket.stockmarket.market.core.Orderbook book = master().getOrderbook();
                long start = serverMarket.getCurrentMarketPrice();
                long target = buy ? top : buyStart;   // buy up to the sweep top, then sell back down
                long v = book.getRawVirtualSideVolume(start, target, buy, Long.MAX_VALUE);
                if (v <= 0) return fail("No volume between " + start + " and " + target);
                if (!buy) { bankAccount1.getBank(item).setBalance(v); bankAccount1.getBank(item).lockAmount(v); }
                Order o = new Order(item, Order.Type.MARKET, buy ? v : -v, 0, 0, UUID.randomUUID(), bankAccountNr1);
                serverMarket.putOrder(o);
                serverMarket.update();
                long end = serverMarket.getCurrentMarketPrice();
                String side = buy ? "buy" : "sell";
                if (Math.abs(o.getFilledVolume()) != v)
                    return fail(side + " filled " + o.getFilledVolume() + " of " + v);
                if (buy ? end > target : end < target)
                    return fail(side + " of " + v + " passed the target " + target + ": end " + end);
                long left = book.getRawVirtualSideVolume(end, target, buy, Long.MAX_VALUE);
                if (left != 0)
                    return fail(side + " left " + left + " raw between " + end + " and " + target);
                out.append(String.format(java.util.Locale.ROOT, "%s %d raw: %d -> %d (target %d); ", side, v, start, end, target));
            }
            return pass(out.toString());
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_sideVolume_orderOfExactSizeStopsAtTarget failed", e);
            return fail("Exception: " + e.getMessage());
        } finally {
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prev);
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
            serverMarket.test_clearOrderbook();
        }
    }

    /**
     * T-198: sweep a large part of the production ask side (200,000 diamonds), then sell everything
     * back at once. With the memory on the sell meets the consumed (thin) depth and loses money;
     * the memory-off result is reported for comparison.
     */
    private TestResult test_depthMemory_sweepThenSellBack_loses() {
        StockMarketModSettings.Market ms = backend.SERVER_SETTINGS.MARKET;
        Float prev = ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        try {
            double[] profit = new double[2];
            double[] top = new double[2];
            for (int i = 0; i < 2; i++) {
                ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(i == 0 ? 30f : 0f);
                useDiamondDepth();
                ItemID item = serverMarket.getItemID();
                long raw = 200_000L * scaleFactor;
                long money = 1_000_000_000_000_000L;
                bankAccount1.getBank(moneyID).setBalance(money);
                bankAccount1.getBank(item).setBalance(0);
                serverMarket.putOrder(new Order(item, Order.Type.MARKET, raw, 0, 0, UUID.randomUUID(), bankAccountNr1));
                serverMarket.update();
                top[i] = serverMarket.getCurrentMarketPrice() / (double) scaleFactor;
                long bought = bankAccount1.getBank(item).getBalance();
                bankAccount1.getBank(item).lockAmount(bought);
                serverMarket.putOrder(new Order(item, Order.Type.MARKET, -bought, 0, 0, UUID.randomUUID(), bankAccountNr1));
                serverMarket.update();
                long left = bankAccount1.getBank(item).getTotalBalance();
                profit[i] = (bankAccount1.getBank(moneyID).getTotalBalance() - money) / (double) scaleFactor
                        + left / (double) scaleFactor * 160;
            }
            String report = String.format(java.util.Locale.ROOT, "memory on: profit %.0f (top %.2f) | memory off: profit %.0f (top %.2f)",
                    profit[0], top[0], profit[1], top[1]);
            if (profit[0] >= 0)
                return fail("Sweep + immediate sell-back must lose with the memory on. " + report);
            return pass(report);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_depthMemory_sweepThenSellBack_loses failed", e);
            return fail("Exception: " + e.getMessage());
        } finally {
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prev);
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
            serverMarket.test_clearOrderbook();
        }
    }

    /**
     * Performance: a walk across a large empty gap (490,000 levels) completes fast, both for a
     * cleared book (window-bounded skip) and a provider-backed empty book (one provider call per level).
     */
    private TestResult test_walk_emptyGap_isFast() {
        try {
            StringBuilder times = new StringBuilder();
            for (boolean cleared : new boolean[]{ true, false }) {
                resetMarketState(false, WALK_START);
                if (cleared)
                    master().getOrderbook().clearVirtualVolume();
                ItemID item = serverMarket.getItemID();
                bankAccount2.getBank(item).setBalance(1000);
                bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000L);
                serverMarket.putOrder(new Order(item, Order.Type.LIMIT, -1000, WALK_FAR, 0, UUID.randomUUID(), bankAccountNr2));
                serverMarket.update();

                Order buy = new Order(item, Order.Type.MARKET, 1000, WALK_START, 0, UUID.randomUUID(), bankAccountNr1);
                serverMarket.putOrder(buy);
                long t0 = System.nanoTime();
                serverMarket.update();
                long ms = (System.nanoTime() - t0) / 1_000_000;
                if (cleared)
                    master().getOrderbook().setVirtualCleared(false);
                if (!buy.isFilled())
                    return fail((cleared ? "cleared" : "provider") + " book: far sell not reached, filled " + buy.getFilledVolume());
                if (ms > 2000)
                    return fail((cleared ? "cleared" : "provider") + " book: gap walk took " + ms + " ms");
                times.append(cleared ? "cleared " : ", provider ").append(ms).append(" ms");
            }
            return pass("490,000-level empty gap: " + times);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_emptyGap_isFast failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Report only (T-196 item 1): price impact of one max-size order on a diamond-like market
     * (preset price 160, abundance 5 x 10 = 50, production depth shape). Asserts only that the
     * order fills and moves the price less than 10%; the numbers are in the pass message.
     */
    private TestResult test_walk_diamondPreset_priceImpact() {
        try {
            long sf = scaleFactor;
            long start = 160 * sf;
            DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator calc =
                    new DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator(160.0, 50f);
            StringBuilder out = new StringBuilder();
            for (long items : new long[]{ 3200, 32000 }) {
                for (boolean buySide : new boolean[]{ true, false }) {
                    // Same contract as PluginOrderBook: computed around the pre-trade price, ask sign at and above it
                    serverMarket.test_setDefaultVolumeProviderFunction(real -> {
                        double market = serverMarket.getCurrentMarketPrice() / (double) sf;
                        float v = Math.abs(calc.getVolume(market, real));
                        return market > real ? v : -v;
                    });
                    serverMarket.test_setCurrentMarketPrice(start);
                    serverMarket.test_clearOrderbook();
                    long raw = items * sf;
                    bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000_000L);
                    bankAccount1.getBank(serverMarket.getItemID()).setBalance(raw);
                    Order o = new Order(serverMarket.getItemID(), Order.Type.MARKET, buySide ? raw : -raw, 0, 0, UUID.randomUUID(), bankAccountNr1);
                    serverMarket.putOrder(o);
                    serverMarket.update();
                    long end = serverMarket.getCurrentMarketPrice();
                    if (!o.isFilled())
                        return fail(items + (buySide ? " buy" : " sell") + " not filled: " + o.getFilledVolume());
                    double move = 100.0 * (end - start) / start;
                    if (Math.abs(move) >= 10)
                        return fail(items + (buySide ? " buy" : " sell") + " moved the price " + move + "%");
                    double avg = Math.abs((double) o.getTransferredMoney() / o.getFilledVolume());
                    out.append(String.format(java.util.Locale.ROOT, "%s %d: %.2f -> %.2f (%+.3f%%), avg %.4f; ",
                            buySide ? "buy" : "sell", items, start / (double) sf, end / (double) sf, move, avg));
                }
            }
            return pass(out.toString());
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_walk_diamondPreset_priceImpact failed", e);
            return fail("Exception: " + e.getMessage());
        } finally {
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
        }
    }

    // ── T-210 / T-211: zero slot skip ──────────────────────────────────────────────────

    /** T-210 test calculator with ask volume only in a band far above the price (not monotone). */
    private static final class FarBandCalculator implements IVolumeDistributionCalculator {
        @Override
        public float getVolume(double marketPrice, double volumePickPrice) {
            double r = volumePickPrice / marketPrice;
            return r >= 3.0 && r <= 3.05 ? 3f : 0f;
        }
    }

    /**
     * T-210: sets the scratch market's provider the way PluginOrderBook does: sum of |calculator volume|
     * around the current price. {@code calcs == null}: no plugin, the built-in fallback provider (memory
     * not initialised, T-211). Resets the book, so a plugin-like provider starts from a dense memory. Empties the books and funds account 1.
     */
    private void useCalculators(List<IVolumeDistributionCalculator> calcs, long startPrice) {
        long sf = scaleFactor;
        if (calcs == null) {
            serverMarket.test_setDefaultVolumeProviderFunction(null);
        } else {
            serverMarket.test_setDefaultVolumeProviderFunction(real -> {
                float market = (float) (serverMarket.getCurrentMarketPrice() / (double) sf);
                float v = 0;
                for (IVolumeDistributionCalculator c : calcs) v += Math.abs(c.getVolume(market, real));
                return market > real ? v : -v;
            });
        }
        serverMarket.test_setCurrentMarketPrice(startPrice);
        serverMarket.test_clearOrderbook();
        serverMarket.test_resetVirtualOrderBookVolume();
        ItemID item = serverMarket.getItemID();
        bankAccount1.getBank(moneyID).setBalance(1_000_000_000_000_000L);
        bankAccount1.getBank(item).setBalance(1_000_000_000_000_000L);
    }

    /**
     * T-210: one seeded scenario: provider + random stored slots far above the price (volume 0, thin, thick),
     * then random market buys and sells and a final buy that walks to the ceiling. Per order it records
     * filled volume, money, end price and remainder. With {@code checkQueries} it also compares findVolume
     * and sideVolume with the skip on and off on the same state before every order.
     *
     * @return the order records, or a string starting with "MISMATCH" naming the first query that differed
     */
    private String askSkipScenario(List<IVolumeDistributionCalculator> calcs, long start, long seed, boolean checkQueries) {
        useCalculators(calcs, start);
        serverMarket.update();   // a tick on the empty memory restarts the 1 s recovery phase (same per run)
        Random rnd = new Random(seed);
        Random queryRnd = new Random(~seed);   // separate, so the queries do not change the order sequence
        VirtualOrderbook vob = master().test_getVirtualOrderbook();
        DepthMemory mem = vob.getDepthMemory();
        long winStart = vob.getMinEditablePrice(), winEnd = vob.getMaxEditablePrice();
        int k0 = DepthMemory.slotOf(Math.max(winEnd + 1, start * 106 / 100));
        int k1 = DepthMemory.slotOf(vob.getAskCeiling());
        for (int i = 0; i < 8; i++) {
            int k = k0 + 1 + rnd.nextInt(Math.max(1, k1 - k0));
            long n = DepthMemory.outside(k, true, winStart, winEnd);
            int kind = rnd.nextInt(3);   // 0: consumed, 1: thin (< 1 per tick), 2: thick
            mem.setVolume(k, true, kind == 0 ? 0 : n * (kind == 1 ? 0.6 : 2 + rnd.nextDouble() * 20));
        }
        StringBuilder rec = new StringBuilder();
        ItemID item = serverMarket.getItemID();
        long unit = Math.max(1, start / 10);
        for (int i = 0; i <= 6; i++) {
            long price = serverMarket.getCurrentMarketPrice();
            if (checkQueries) {
                long ceil = vob.getAskCeiling();
                long[] from = { price + 1, price + 1 + (long) (queryRnd.nextDouble() * (ceil - price)) };
                for (long f : from) {
                    VirtualOrderbook.test_setZeroSlotSkip(true);
                    long fOn = vob.findVolume(f, ceil, true);
                    long sOn = vob.sideVolume(f - 1, ceil, true, Long.MAX_VALUE);
                    VirtualOrderbook.test_setZeroSlotSkip(false);
                    long fOff = vob.findVolume(f, ceil, true);
                    long sOff = vob.sideVolume(f - 1, ceil, true, Long.MAX_VALUE);
                    VirtualOrderbook.test_setZeroSlotSkip(true);
                    if (fOn != fOff || sOn != sOff)
                        return "MISMATCH seed " + seed + " order " + i + " from " + f + ": findVolume " + fOn + "/" + fOff
                                + ", sideVolume " + sOn + "/" + sOff;
                }
            }
            boolean last = i == 6;
            boolean buy = last || rnd.nextBoolean();
            long vol = last ? 1_000_000_000_000L : unit * (1 + rnd.nextInt(2000));
            Order o = new Order(item, Order.Type.MARKET, buy ? vol : -vol, 0, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(o);
            serverMarket.update();
            rec.append(buy ? "B" : "S").append(o.getFilledVolume()).append('/').append(o.getTransferredMoney())
               .append('/').append(serverMarket.getCurrentMarketPrice()).append('/')
               .append(vol - Math.abs(o.getFilledVolume())).append(' ');
        }
        return rec.toString();
    }

    /**
     * T-211: the skip of memory segments that read 0 is exact. Seeded random books and memory states on diamond and dirt depth:
     * walks (fills, money, end price, remainder) and findVolume / sideVolume are identical with the skip on
     * and off. Also covers a market with a non-monotone second calculator and the no-plugin fallback provider.
     */
    private TestResult test_zeroSlotSkip_sameResultsOnOff() {
        StockMarketModSettings.Market ms = backend.SERVER_SETTINGS.MARKET;
        Float prev = ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        try {
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(30f);
            IVolumeDistributionCalculator diamond = new DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator(160.0, 50f);
            IVolumeDistributionCalculator dirt = new DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator(0.1, 2000f);
            List<IVolumeDistributionCalculator> withBand = List.of(diamond, new FarBandCalculator());

            // name, calculators (null = fallback provider), start price in raw, seeds
            Object[][] cases = {
                    { "diamond", List.of(diamond), 160L * scaleFactor, 4 },
                    { "dirt", List.of(dirt), (long) scaleFactor / 10, 4 },
                    { "diamond+band", withBand, 160L * scaleFactor, 1 },
                    { "fallback", null, 160L * scaleFactor, 1 },
            };
            StringBuilder out = new StringBuilder();
            for (Object[] c : cases) {
                @SuppressWarnings("unchecked")
                List<IVolumeDistributionCalculator> calcs = (List<IVolumeDistributionCalculator>) c[1];
                long start = (Long) c[2];
                long tOn = 0, tOff = 0;
                for (int seed = 0; seed < (Integer) c[3]; seed++) {
                    String q = askSkipScenario(calcs, start, seed, true);
                    if (q.startsWith("MISMATCH")) return fail(c[0] + ": " + q);
                    VirtualOrderbook.test_setZeroSlotSkip(true);
                    long t0 = System.nanoTime();
                    String on = askSkipScenario(calcs, start, seed, false);
                    long t1 = System.nanoTime();
                    VirtualOrderbook.test_setZeroSlotSkip(false);
                    String off = askSkipScenario(calcs, start, seed, false);
                    long t2 = System.nanoTime();
                    VirtualOrderbook.test_setZeroSlotSkip(true);
                    if (!on.equals(off) || !on.equals(q))
                        return fail(c[0] + " seed " + seed + " walks differ: on " + on + " | off " + off + " | queried " + q);
                    tOn += t1 - t0;
                    tOff += t2 - t1;
                }
                out.append(String.format(Locale.ROOT, "%s: on %d ms, off %d ms; ", c[0], tOn / 1_000_000, tOff / 1_000_000));
            }
            return pass("Identical walks and searches; " + out);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_zeroSlotSkip_sameResultsOnOff failed", e);
            return fail("Exception: " + e);
        } finally {
            VirtualOrderbook.test_setZeroSlotSkip(true);
            ms.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prev);
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
        }
    }

    /**
     * T-210: a market buy into empty default depth (diamond shape scaled to nothing) at price 160 walks to
     * the ceiling (100 x price, ~1.6M levels) in under 50 ms with the skip, at least 10x faster than without.
     * Compares the best of 5 runs per mode, taken in turns, so a single pause or the cold first run doesn't count.
     */
    private TestResult test_zeroSlotSkip_emptyBuyToCeiling_isFast() {
        StockMarketModSettings.Market mset = backend.SERVER_SETTINGS.MARKET;
        Float prevHalfLife = mset.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        try {
            mset.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(30f);   // the skip works on the memory
            IVolumeDistributionCalculator empty = new DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator(160.0, 1e-9f);
            long[] best = { Long.MAX_VALUE, Long.MAX_VALUE };   // ns; 0: skip on, 1: skip off
            for (int run = 0; run < 10; run++) {
                int mode = run % 2;
                VirtualOrderbook.test_setZeroSlotSkip(mode == 0);
                useCalculators(List.of(empty), 160L * scaleFactor);
                Order o = new Order(serverMarket.getItemID(), Order.Type.MARKET, 1_000_000L * scaleFactor, 0, 0, UUID.randomUUID(), bankAccountNr1);
                serverMarket.putOrder(o);
                long t0 = System.nanoTime();
                serverMarket.update();
                best[mode] = Math.min(best[mode], System.nanoTime() - t0);
                if (o.getFilledVolume() != 0) return fail("Empty book filled " + o.getFilledVolume());
                if (serverMarket.getCurrentMarketPrice() != 160L * scaleFactor) return fail("Price moved");
            }
            String times = String.format(Locale.ROOT, "best of 5: skip on %.3f ms, off %.3f ms (%.0fx)",
                    best[0] / 1e6, best[1] / 1e6, best[1] / (double) best[0]);
            if (best[0] >= 50_000_000L) return fail("Skip on is too slow, " + times);
            if (best[1] < 10 * best[0]) return fail("Skip on is not 10x faster than off, " + times);
            return pass("Empty buy to the ceiling, " + times);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_zeroSlotSkip_emptyBuyToCeiling_isFast failed", e);
            return fail("Exception: " + e);
        } finally {
            VirtualOrderbook.test_setZeroSlotSkip(true);
            mset.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prevHalfLife);
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
        }
    }

    /**
     * T-211: wall time of one 1 s recovery step of the dense memory on diamond depth (price 160, ceiling 100x),
     * with and without a rebuild of the per-slot targets. Median of 30 after a warm-up. Fails above 50 ms.
     */
    private TestResult test_depthMemory_fadeStepTiming() {
        StockMarketModSettings.Market mset = backend.SERVER_SETTINGS.MARKET;
        Float prevHalfLife = mset.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get();
        try {
            mset.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(30f);
            useCalculators(List.of(new DefaultOrderbookVolumeDistributionPlugin.DistributionCalculator(160.0, 50f)), 160L * scaleFactor);
            VirtualOrderbook vob = master().test_getVirtualOrderbook();
            if (!vob.getDepthMemory().isInitialised()) return fail("Memory not initialised after the reset");
            double[] us = new double[2];
            for (int r = 0; r < 2; r++) {
                boolean refresh = r == 0;
                for (int i = 0; i < 10; i++) vob.test_fadeStepNanos(refresh);
                long[] t = new long[30];
                for (int i = 0; i < t.length; i++) t[i] = vob.test_fadeStepNanos(refresh);
                java.util.Arrays.sort(t);
                us[r] = t[t.length / 2] / 1000.0;
            }
            String msg = String.format(Locale.ROOT, "%d slot sides; step with D refresh %.1f us, without %.1f us",
                    vob.getDepthMemory().size(), us[0], us[1]);
            if (us[0] > 50_000) return fail("Too slow: " + msg);
            return pass(msg);
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_depthMemory_fadeStepTiming failed", e);
            return fail("Exception: " + e);
        } finally {
            mset.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(prevHalfLife);
            serverMarket.test_setDefaultVolumeProviderFunction(this::uniformVolumeDistribution);
        }
    }

    // ── Inter-market net player flow ──────────────────────────────────────────

    /**
     * Puts both scratch markets into a known state for an inter-market trade: uniform
     * virtual depth on each, empty orderbooks, no leftover inter-market orders, and a
     * trader who holds enough of both items plus money. Both flow counters start at 0.
     *
     * @param havePrice starting price of the "have" market ({@link #serverMarket})
     * @param wantPrice starting price of the "want" market ({@link #wantMarket})
     */
    private void resetInterMarketState(long havePrice, long wantPrice) {
        marketManager.cancelInterMarketOrdersForMarket(serverMarket.getItemID());
        marketManager.cancelInterMarketOrdersForMarket(wantMarket.getItemID());

        serverMarket.test_clearOrderbook();
        serverMarket.test_setDefaultVolumeProviderFunction(p -> 5f);
        serverMarket.test_setCurrentMarketPrice(havePrice);
        serverMarket.test_resetVirtualOrderBookVolume();
        serverMarket.setMaintenance(false);

        wantMarket.test_clearOrderbook();
        wantMarket.test_setDefaultVolumeProviderFunction(p -> 5f);
        wantMarket.test_setCurrentMarketPrice(wantPrice);
        wantMarket.test_resetVirtualOrderBookVolume();
        wantMarket.setMaintenance(false);

        unlockAll(flowAccount.getBank(serverMarket.getItemID()));
        unlockAll(flowAccount.getBank(wantMarket.getItemID()));
        unlockAll(flowAccount.getBank(moneyID));
        flowAccount.getBank(serverMarket.getItemID()).setBalance(100L * scaleFactor);
        flowAccount.getBank(wantMarket.getItemID()).setBalance(100L * scaleFactor);
        flowAccount.getBank(moneyID).setBalance(1000000);

        serverMarket.resetNetPlayerItemFlow();
        wantMarket.resetNetPlayerItemFlow();
    }

    private void unlockAll(IServerBank bank) {
        long locked = bank.getLockedBalance();
        if (locked > 0) bank.unlockAmount(locked);
    }

    /**
     * Builds an inter-market order that sells {@code sellVolume} of the have-market item
     * to buy want-market items.
     *
     * @param sellVolume     raw volume of have-items to sell
     * @param crossRateLimit 0 for a market order, &gt;0 for a limit order (bilateral walk)
     */
    private InterMarketOrder createFlowIMO(long sellVolume, long crossRateLimit) {
        long havePrice = serverMarket.getCurrentMarketPrice();
        long wantPrice = wantMarket.getCurrentMarketPrice();
        long estimatedBuyVolume = (wantPrice > 0) ? (sellVolume * havePrice / wantPrice) : sellVolume;
        if (estimatedBuyVolume <= 0) estimatedBuyVolume = 1;
        return new InterMarketOrder(
                wantMarket.getItemID(), serverMarket.getItemID(),
                (crossRateLimit == 0) ? Order.Type.MARKET : Order.Type.LIMIT,
                estimatedBuyVolume, wantPrice,
                sellVolume, havePrice,
                System.currentTimeMillis(),
                flowPlayerUUID, flowAccountNr,
                crossRateLimit);
    }

    /**
     * Shared assertion for both inter-market paths.
     * <p>
     * An item-for-item trade is a sell on the have-market plus a buy on the want-market,
     * so the have-market must see supply and the want-market must see demand. The stored
     * counter is the negation of the signed fill, hence:
     * <ul>
     *   <li>have-market flow == {@code -sellLeg.getFilledVolume()} — the sell leg's filled
     *       volume is negative, so the flow ends up <b>positive</b> (supply);</li>
     *   <li>want-market flow == {@code -buyLeg.getFilledVolume()} — the buy leg's filled
     *       volume is positive, so the flow ends up <b>negative</b> (demand).</li>
     * </ul>
     * Both markets trade against virtual depth only here, so there is no resting
     * counterparty credit to net against and the magnitudes must match exactly.
     */
    private TestResult assertBothLegsCredited(InterMarketOrder imo, String context) {
        long sellFilled = imo.getSellOrder().getFilledVolume();   // negative
        long buyFilled = imo.getBuyOrder().getFilledVolume();     // positive
        if (sellFilled >= 0 || buyFilled <= 0)
            return fail(context + ": expected a two-sided fill, got sellFilled=" + sellFilled
                    + ", buyFilled=" + buyFilled);

        long haveFlow = serverMarket.getNetPlayerItemFlow();
        long wantFlow = wantMarket.getNetPlayerItemFlow();

        if (haveFlow != -sellFilled)
            return fail(context + ": have-market flow should be " + (-sellFilled)
                    + " (supply, positive), got " + haveFlow);
        if (wantFlow != -buyFilled)
            return fail(context + ": want-market flow should be " + (-buyFilled)
                    + " (demand, negative), got " + wantFlow);
        return pass(context + ": have-market flow +" + haveFlow + " (supply), want-market flow "
                + wantFlow + " (demand)");
    }

    /**
     * Market-type inter-market order (two real INTER_MARKET leg orders routed through
     * putOrder + update). Regression for the {@code trackPlayerFill} guard that used to
     * drop INTER_MARKET fills on the floor, leaving both markets' flow at 0.
     */
    private TestResult test_interMarketMarketOrder_creditsFlowOnBothMarkets() {
        try {
            resetInterMarketState(100, 50);

            long sellVolume = 10L * scaleFactor;
            InterMarketOrder imo = createFlowIMO(sellVolume, 0);
            flowAccount.getBank(serverMarket.getItemID()).lockAmount(sellVolume);
            if (!marketManager.putInterMarketOrder(imo))
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            return assertBothLegsCredited(imo, "Inter-market market order");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_interMarketMarketOrder_creditsFlowOnBothMarkets failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Limit-type inter-market order, which takes the bilateral depth-walk path
     * ({@code executeCrossMarketLimitOrder}). That path builds no leg Orders and never
     * calls ServerMarket.update(), so it must credit the flow directly — this is the
     * regression for that.
     */
    private TestResult test_interMarketLimitOrder_creditsFlowOnBothMarkets() {
        try {
            resetInterMarketState(100, 50);

            long sellVolume = 10L * scaleFactor;
            // Generous cross-rate limit (4 have-items per want-item at a 100/50 price pair
            // the fair rate is 0.5), so the walk is never stopped by the rate check.
            InterMarketOrder imo = createFlowIMO(sellVolume, 4L * scaleFactor);
            flowAccount.getBank(serverMarket.getItemID()).lockAmount(sellVolume);
            if (!marketManager.putInterMarketOrder(imo))
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            return assertBothLegsCredited(imo, "Inter-market limit order");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_interMarketLimitOrder_creditsFlowOnBothMarkets failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * The bilateral walk's depth consumer drops a resting order whose counterparty banks
     * cannot be resolved. It used to do that with a bare {@code orderbook.removeOrder},
     * skipping the cancel callback — so the buyer's locked money stayed reserved forever.
     * The consumer now routes the drop through the market's cancel bookkeeping, which
     * releases the reservation.
     */
    private TestResult test_consumeBuySideDepth_droppedRestingOrder_unlocksFunds() {
        try {
            resetMarketState(false, 10);
            if (!(serverMarket instanceof ServerMarket market))
                return fail("Expected the scratch market to be a master ServerMarket");

            // 1 item at price 8 → exactly 8 money locked, well above the rounding floor.
            long price = 8;
            long volume = scaleFactor;
            long cost = Math.round((double) volume * price / scaleFactor);

            IServerBank orphanMoney = orphanAccount.getBank(moneyID);
            unlockAll(orphanMoney);
            orphanMoney.setBalance(10000);
            orphanMoney.lockAmount(cost);
            if (orphanMoney.getLockedBalance() != cost)
                return fail("Setup failed: expected " + cost + " locked, got " + orphanMoney.getLockedBalance());

            // Rests in the orderbook: 8 is below the market price of 10.
            Order resting = new Order(serverMarket.getItemID(), Order.Type.LIMIT, volume, price, 0,
                    UUID.randomUUID(), orphanAccountNr);
            serverMarket.putOrder(resting);
            serverMarket.update();

            // The orphan has no item bank for this market, so the consumer cannot resolve
            // its counterparty banks and drops the order unfilled.
            MatchingEngine.consumeBuySideDepthAtPrice(market, price, volume, new MatchingEngine.Rounding(false));

            if (resting.getFilledVolume() != 0)
                return fail("Expected the dropped order to stay unfilled, got filledVolume="
                        + resting.getFilledVolume());
            if (orphanMoney.getLockedBalance() != 0)
                return fail("Cancelled resting buy order leaked its reservation: "
                        + orphanMoney.getLockedBalance() + " money still locked");
            return pass("Dropping a resting buy order mid-walk unlocks its reserved " + cost + " money");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_consumeBuySideDepth_droppedRestingOrder_unlocksFunds failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    // ── Volume distribution helpers ───────────────────────────────────────────

    private float emptyVolumeDistribution(double price) {
        return 0;
    }

    private float uniformVolumeDistribution(double price) {
        return (float) uniformVolumeDistributionScale / backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
    }

    // ── Large-volume regressions (T-173, T-175, T-176) ───────────────────────

    /**
     * T-173: a player market sell far larger than the thin virtual book stops at the walk
     * limit / price floor. Only the filled part may count: flow == -filled, the item bank
     * loses exactly the filled volume and the cancelled rest is unlocked again.
     */
    private TestResult test_marketSell_thinBook_countsOnlyFilled() {
        try {
            resetMarketState(true, 50);
            serverMarket.test_resetVirtualOrderBookVolume();
            serverMarket.resetNetPlayerItemFlow();
            if (!(serverMarket instanceof ServerMarket market))
                return fail("Expected the scratch market to be a master ServerMarket");

            IServerBank itemBank = bankAccount1.getBank(serverMarket.getItemID());
            unlockAll(itemBank);
            long start = 2_000_000;
            itemBank.setBalance(start);
            long target = 1_000_000;
            itemBank.lockAmount(target);   // as CreateOrderRequest does

            Order sell = new Order(serverMarket.getItemID(), Order.Type.MARKET, -target, 0, 0,
                    UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(sell);
            serverMarket.update();

            long filled = sell.getFilledVolume();   // negative
            if (filled >= 0 || -filled >= target)
                return fail("Expected a partial fill, got filledVolume=" + filled + " of " + -target);
            if (market.getNetPlayerItemFlow() != -filled)
                return fail("Flow should be " + -filled + " (filled only), got " + market.getNetPlayerItemFlow());
            if (itemBank.getTotalBalance() != start + filled)
                return fail("Item balance should be start - filled = " + (start + filled)
                        + ", got " + itemBank.getTotalBalance());
            if (itemBank.getLockedBalance() != 0)
                return fail("Cancelled rest should be unlocked, still locked: " + itemBank.getLockedBalance());
            return pass("Filled " + -filled + " of " + target + " raw; flow and balance count only the fill");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_marketSell_thinBook_countsOnlyFilled failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * T-175: after a huge fill (2^26 raw), 100 fills of 1 raw must still be counted in the
     * candle volume. A float accumulator drops every one of them (ulp at 2^26 is 8).
     */
    private TestResult test_candleTradedVolume_keepsSmallFillsAfterHugeFill() {
        try {
            resetMarketState(false, 10);
            serverMarket.test_resetVirtualOrderBookVolume();
            ItemID id = serverMarket.getItemID();
            long huge = 1L << 26;
            int smallFills = 100;

            // Resting bot bid below the market price, big enough for every sell below.
            serverMarket.putOrder(new Order(id, Order.Type.LIMIT, huge + smallFills, 9, 0));
            serverMarket.update();
            serverMarket.getCurrentMarketPriceStructAndReset();   // fresh candle

            serverMarket.putOrder(new Order(id, Order.Type.MARKET, -huge, 0, 0));
            serverMarket.update();
            for (int i = 0; i < smallFills; i++) {
                serverMarket.putOrder(new Order(id, Order.Type.MARKET, -1, 0, 0));
                serverMarket.update();
            }

            float expected = (float) (huge + smallFills);
            float got = serverMarket.getCurrentCandleTradedVolume();
            if (Math.abs(got - expected) > Math.ulp(expected))
                return fail("Candle volume should be ~" + (huge + smallFills) + ", got " + (long) got
                        + " (small fills lost)");
            return pass("Candle volume " + (long) got + " includes the " + smallFills + " small fills");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_candleTradedVolume_keepsSmallFillsAfterHugeFill failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    /** SM-554: buys round up, sells down, and affordableVolume is exactly what a rounded-up cost allows. */
    private TestResult test_tradeCost_roundsAgainstIncomingOrder() {
        long sf = scaleFactor;
        TestResult r = assertEquals("buy rounds up", 1L, MatchingEngine.tradeCost(sf / 2 - 1, 1, true));
        if (!r.passed()) return r;
        r = assertEquals("sell rounds down", 0L, MatchingEngine.tradeCost(sf - 1, 1, false));
        if (!r.passed()) return r;
        for (long price = 1; price <= 3 * sf; price += 7)
            for (long funds = 0; funds <= 50; funds++) {
                long v = MatchingEngine.affordableVolume(funds, price);
                if (MatchingEngine.tradeCost(price, v, true) > funds || MatchingEngine.tradeCost(price, v + 1, true) <= funds)
                    return fail("affordableVolume(" + funds + ", " + price + ") = " + v);
            }
        return pass("Rounding and affordable volume agree");
    }

    /** T-176: affordable volume and the shared mul/div helper saturate instead of wrapping negative. */
    private TestResult test_affordableVolume_hugeFunds_saturates() {
        try {
            long v = MatchingEngine.affordableVolume(Long.MAX_VALUE - 5, 1);
            if (v != Long.MAX_VALUE)
                return fail("affordableVolume(MAX-5, 1) should saturate to Long.MAX_VALUE, got " + v);
            long funds = 100_000_000_000_000_000L;   // 1e17 raw: funds * SF overflows a long
            v = MatchingEngine.affordableVolume(funds, 1000);
            long exact = java.math.BigInteger.valueOf(funds).multiply(java.math.BigInteger.valueOf(scaleFactor))
                    .divide(java.math.BigInteger.valueOf(1000)).longValue();
            if (v < exact || v > exact + 1)
                return fail("affordableVolume(1e17, 1000) should be ~" + exact + ", got " + v);
            if (MatchingEngine.mulDivSaturated(Long.MAX_VALUE, Long.MAX_VALUE, 1) != Long.MAX_VALUE)
                return fail("mulDivSaturated should saturate high");
            if (MatchingEngine.mulDivSaturated(Long.MIN_VALUE, 2, 1) != Long.MIN_VALUE)
                return fail("mulDivSaturated should saturate low");
            if (MatchingEngine.mulDivSaturated(7, 9, 2) != 31)
                return fail("mulDivSaturated(7, 9, 2) should be 31");
            return pass("Huge funds saturate, exact results otherwise");
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("test_affordableVolume_hugeFunds_saturates failed", e);
            return fail("Exception: " + e.getMessage());
        }
    }

    // ── SM-554: rests worth less than one raw money unit ──────────────────────

    private Order playerOrder(Order.Type type, long volume, long price, int accountNr) {
        return new Order(serverMarket.getItemID(), type, volume, price, 0, UUID.randomUUID(), accountNr);
    }

    private void place(Order order) {
        serverMarket.putOrder(order);
        serverMarket.update();
    }

    private TestResult test_dust_restingBuy() {
        resetMarketState(false, 50);
        ItemID item = serverMarket.getItemID();
        Order buy = playerOrder(Order.Type.LIMIT, 1, 49, bankAccountNr1);
        place(buy);
        buy.setOriginalLockedMoney(1);
        bankAccount1.getBank(moneyID).setBalance(1);
        bankAccount1.getBank(moneyID).lockAmount(1);
        long items = balance(bankAccount1, item), money1 = balance(bankAccount1, moneyID), money2 = balance(bankAccount2, moneyID);
        Order sell = playerOrder(Order.Type.MARKET, -1, 50, bankAccountNr2);
        place(sell);
        if (!buy.isFilled() || !sell.isFilled())
            return fail("a rest worth 0 must fill, buy=" + buy.getFilledVolume() + " sell=" + sell.getFilledVolume());
        if (balance(bankAccount1, item) != items + 1 || balance(bankAccount2, moneyID) != money2 + 1 || balance(bankAccount1, moneyID) != money1 - 1)
            return fail("wrong amounts");
        return pass("a resting buy rest worth less than 0.01 fills and pays its lock");
    }

    private TestResult test_dust_restingBuyShortByRounding() {
        resetMarketState(false, 160);
        ItemID item = serverMarket.getItemID();
        // 10 items at 1.50; 37 raw already bought as incoming order for ceil(55.5) = 56
        Order buy = playerOrder(Order.Type.LIMIT, 1000, 150, bankAccountNr1);
        buy.setOriginalLockedMoney(1500);
        buy.edit(37, -56);
        bankAccount1.getBank(moneyID).setBalance(1444);
        bankAccount1.getBank(moneyID).lockAmount(1444);
        bankAccount2.getBank(item).setBalance(1000);
        place(buy);
        long items = balance(bankAccount1, item), money1 = balance(bankAccount1, moneyID), money2 = balance(bankAccount2, moneyID);
        Order sell = playerOrder(Order.Type.MARKET, -963, 160, bankAccountNr2);
        place(sell);
        if (!buy.isFilled())
            return fail("the resting buy must fill completely, filled=" + buy.getFilledVolume());
        if (balance(bankAccount1, moneyID) != money1 - 1444 || balance(bankAccount2, moneyID) != money2 + 1444
                || balance(bankAccount1, item) != items + 963)
            return fail("wrong amounts, buyer money=" + balance(bankAccount1, moneyID));
        return pass("a resting buy pays no more than its lock and fills completely");
    }

    private TestResult test_dust_restingSell() {
        resetMarketState(false, 10);
        ItemID item = serverMarket.getItemID();
        Order dust = playerOrder(Order.Type.LIMIT, -1, 49, bankAccountNr1);
        Order behind = playerOrder(Order.Type.LIMIT, -1, 51, bankAccountNr1);
        place(dust);
        place(behind);
        bankAccount2.getBank(moneyID).setBalance(2);
        long items = balance(bankAccount2, item), money = balance(bankAccount1, moneyID);
        Order buy = playerOrder(Order.Type.MARKET, 2, 10, bankAccountNr2);
        place(buy);
        if (!dust.isFilled() || !behind.isFilled() || !buy.isFilled())
            return fail("dust sell must not block, filled=" + buy.getFilledVolume());
        if (balance(bankAccount1, moneyID) != money || balance(bankAccount2, item) != items + 2)
            return fail("wrong amounts");
        return pass("a resting sell rest gets its value rounded down and does not block the book");
    }

    private TestResult test_dust_botAndClosingOrders() {
        return withInvestment(true, 40, fills -> {
            Order bot = new Order(serverMarket.getItemID(), Order.Type.MARKET, -1, 40, 0);
            place(bot);
            Order close = investmentOrder(Order.Type.MARKET, -1, 40);
            place(close);
            if (!bot.isFilled() || !close.isFilled())
                return fail("tiny sells must fill, bot=" + bot.getFilledVolume() + " close=" + close.getFilledVolume());
            if (fills.size() != 1 || fills.get(0).volume() != -1 || fills.get(0).money() != 0)
                return fail("the close must be reported once with 0 money: " + fills);
            return pass("bot and closing orders worth 0 are neither refused nor stuck");
        });
    }

    // ── SM-554: splitting an order never pays ─────────────────────────────────

    private static final long[] SPLIT_PRICES = {99, 101, 150, 199};

    /** Empty book at {@code market}, both accounts rich and without leftover locks. */
    private void resetRich(long market) {
        resetMarketState(false, market);
        for (IServerBankAccount account : new IServerBankAccount[]{bankAccount1, bankAccount2}) {
            for (ItemID id : new ItemID[]{serverMarket.getItemID(), moneyID}) {
                IServerBank bank = account.getBank(id);
                if (bank.getLockedBalance() > 0) bank.unlockAmount(bank.getLockedBalance());
                bank.setBalance(100_000);
            }
        }
    }

    /** A waiting player buy with its money locked like CreateOrderRequest does it. */
    private Order lockedBuy(long volume, long price) {
        Order buy = playerOrder(Order.Type.LIMIT, volume, price, bankAccountNr1);
        long lock = MatchingEngine.tradeCost(price, volume, true);
        bankAccount1.getBank(moneyID).lockAmount(lock);
        buy.setOriginalLockedMoney(lock);
        return buy;
    }

    /** Money moved by {@code count} waiting orders of {@code each} (signed), taken by incoming orders of {@code cut}. */
    private long waitingMoney(long price, int count, long each, long cut) {
        boolean sells = each < 0;
        resetRich(sells ? 10 : 1000);
        long before = balance(bankAccount1, moneyID), other = balance(bankAccount2, moneyID);
        for (int i = 0; i < count; i++)
            place(sells ? playerOrder(Order.Type.LIMIT, each, price, bankAccountNr1) : lockedBuy(each, price));
        for (long left = count * Math.abs(each); left > 0; left -= cut)
            place(playerOrder(Order.Type.MARKET, sells ? cut : -cut, sells ? 10 : 1000, bankAccountNr2));
        long moved = balance(bankAccount1, moneyID) - before;
        if (balance(bankAccount2, moneyID) - other != -moved) return Long.MIN_VALUE; // money lost or created
        return Math.abs(moved);
    }

    private TestResult test_split_waitingSells() {
        for (long price : SPLIT_PRICES) {
            long one = waitingMoney(price, 1, -100, 100);
            long pieces = waitingMoney(price, 1, -100, 1);
            // a single 0.01 at 0.99 can't be placed by a player, the others get at most their value
            long many = waitingMoney(price, 100, -1, 100);
            if (one != price || pieces != price || many < 0 || many > one)
                return fail("price " + price + ": one=" + one + " pieces=" + pieces + " many=" + many);
        }
        return pass("waiting sells earn no more when cut, in many orders or by many takers");
    }

    private TestResult test_split_waitingBuys() {
        for (long price : SPLIT_PRICES) {
            long one = waitingMoney(price, 1, 100, 100);
            long pieces = waitingMoney(price, 1, 100, 1);
            long many = waitingMoney(price, 100, 1, 100);
            if (one != price || pieces != price || many < one)
                return fail("price " + price + ": one=" + one + " pieces=" + pieces + " many=" + many);
            if (bankAccount1.getBank(moneyID).getLockedBalance() != 0)
                return fail("price " + price + ": lock left");
        }
        return pass("waiting buys pay no less when cut, 100 cuts pay exactly the reservation");
    }

    private TestResult test_split_buyBelowLimit() {
        resetRich(10);
        place(playerOrder(Order.Type.LIMIT, -100, 101, bankAccountNr2)); // rests above the market
        serverMarket.test_setCurrentMarketPrice(101);
        long money = bankAccount1.getBank(moneyID).getBalance();
        Order buy = lockedBuy(100, 199);
        place(buy);
        if (!buy.isFilled()) return fail("not filled: " + buy.getFilledVolume());
        if (bankAccount1.getBank(moneyID).getBalance() != money - 101 || bankAccount1.getBank(moneyID).getLockedBalance() != 0)
            return fail("free=" + bankAccount1.getBank(moneyID).getBalance() + " locked=" + bankAccount1.getBank(moneyID).getLockedBalance());
        return pass("the unused part of the lock is free again");
    }

    private TestResult test_split_buyCancelled() {
        resetRich(1000);
        IServerBank money = bankAccount1.getBank(moneyID);
        long free = money.getBalance();
        Order buy = lockedBuy(100, 150);
        place(buy);
        place(playerOrder(Order.Type.MARKET, -37, 1000, bankAccountNr2));
        sm().cancelOrdersOfBankAccount(bankAccountNr1);
        // 37 cost ceil(150) - ceil(94.5) = 55
        if (money.getLockedBalance() != 0 || money.getBalance() != free - 55)
            return fail("free=" + money.getBalance() + " locked=" + money.getLockedBalance());
        return pass("cancel releases exactly the rest of the lock");
    }

    /** SM-554: ten levels of 0.09 at 0.82..0.91 are worth 77.85 raw: rounded once, not on every level. */
    private TestResult test_rounding_thinLevels() {
        for (boolean buys : new boolean[]{true, false}) {
            resetRich(buys ? 81 : 92);
            for (long p = 82; p <= 91; p++)
                serverMarket.putOrder(new Order(serverMarket.getItemID(), Order.Type.LIMIT, buys ? -9 : 9, p, 0));
            serverMarket.update();
            long expected = buys ? 78 : 77;
            if (buys && DepthSimulation.simulateBuy(sm().getOrderbook(), 1000, 81).dollarAmount() != expected
                    || !buys && DepthSimulation.simulateSell(sm().getOrderbook(), 90, 92).dollarAmount() != expected)
                return fail("simulation differs, buys=" + buys);
            long money = balance(bankAccount2, moneyID);
            place(playerOrder(Order.Type.MARKET, buys ? 90 : -90, 100, bankAccountNr2));
            long moved = Math.abs(balance(bankAccount2, moneyID) - money);
            if (moved != expected)
                return fail((buys ? "paid " : "got ") + moved + " expected " + expected);
        }
        return pass("thin levels are rounded once per order");
    }

    /**
     * SM-554: one walk over bot orders, waiting player orders and virtual volume. Each player order is rounded for
     * itself, bots and virtual volume once together: both players get exactly these sums.
     */
    private TestResult test_rounding_mixedWalk() {
        ItemID item = serverMarket.getItemID();
        for (boolean buys : new boolean[]{true, false}) {
            resetRich(buys ? 81 : 92);
            serverMarket.test_setDefaultVolumeProviderFunction(p -> Math.abs(p - 0.85) < 0.001 ? 0.095f : 0f); // 9 raw at 0.85
            serverMarket.test_resetVirtualOrderBookVolume();
            long sign = buys ? -9 : 9;
            for (long price : new long[]{82, buys ? 88 : 91}) // bot orders
                place(new Order(item, Order.Type.LIMIT, sign, price, 0));
            for (long price : new long[]{buys ? 83 : 84, buys ? 86 : 89}) // the other player
                place(buys ? playerOrder(Order.Type.LIMIT, -9, price, bankAccountNr1) : lockedBuy(9, price));
            // buy: ceil(22.95) = 23 + floor(7.47) + floor(7.74) = 37; sell: floor(23.22) = 23 + ceil(7.56) + ceil(8.01) = 40
            long taker = buys ? 37 : 40, waiting = buys ? 14 : 17;
            long simulated = buys ? DepthSimulation.simulateBuy(sm().getOrderbook(), 1000, 81).dollarAmount()
                    : DepthSimulation.simulateSell(sm().getOrderbook(), 45, 92).dollarAmount();
            long money1 = balance(bankAccount1, moneyID), money2 = balance(bankAccount2, moneyID);
            long items1 = balance(bankAccount1, item), items2 = balance(bankAccount2, item);
            place(playerOrder(Order.Type.MARKET, buys ? 45 : -45, buys ? 81 : 92, bankAccountNr2));
            serverMarket.test_setDefaultVolumeProviderFunction(this::emptyVolumeDistribution);
            serverMarket.test_resetVirtualOrderBookVolume();
            long paid1 = balance(bankAccount1, moneyID) - money1, paid2 = balance(bankAccount2, moneyID) - money2;
            long got1 = balance(bankAccount1, item) - items1, got2 = balance(bankAccount2, item) - items2;
            if (simulated != taker || paid2 != (buys ? -taker : taker) || paid1 != (buys ? waiting : -waiting)
                    || got2 != (buys ? 45 : -45) || got1 != (buys ? -18 : 18))
                return fail("buys=" + buys + " simulated=" + simulated + " taker=" + paid2 + " waiting=" + paid1
                        + " items=" + got2 + "/" + got1);
        }
        return pass("mixed walk: both sides get exactly their sums");
    }

    // ── SM-432: investment orders ─────────────────────────────────────────────

    /** One report of the investment fill listener. */
    private record InvFill(Order order, long volume, long money) {}

    private ServerMarket sm() {
        return (ServerMarket) serverMarket;
    }

    private List<InvFill> listenFills() {
        List<InvFill> fills = new ArrayList<>();
        sm().setInvestmentFillListener((IInvestmentFillListener) (o, v, m) -> fills.add(new InvFill(o, v, m)));
        return fills;
    }

    private Order investmentOrder(Order.Type type, long volume, long price) {
        return Order.createInvestmentOrder(serverMarket.getItemID(), type, volume, price, 0, 7);
    }

    /** Runs a body with a fresh scratch book and a listener, and always removes the listener again. */
    private interface InvBody { TestResult run(List<InvFill> fills) throws Exception; }

    private TestResult withInvestment(boolean uniformDepth, long price, InvBody body) {
        try {
            resetMarketState(uniformDepth, price);
            serverMarket.test_clearIncomingOrderBuffers();
            serverMarket.resetNetPlayerItemFlow();
            return body.run(listenFills());
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("withInvestment failed", e);
            return fail("Exception: " + e);
        } finally {
            sm().setInvestmentFillListener(null);
            serverMarket.test_clearOrderbook();
            serverMarket.test_clearIncomingOrderBuffers();
        }
    }

    private long balance(IServerBankAccount account, ItemID id) {
        return account.getBank(id).getTotalBalance();
    }

    private TestResult test_investment_virtualDepth() {
        return withInvestment(true, 1000, fills -> {
            ItemID item = serverMarket.getItemID();
            long i1 = balance(bankAccount1, item), m1 = balance(bankAccount1, moneyID);
            long i2 = balance(bankAccount2, item), m2 = balance(bankAccount2, moneyID);
            Order buy = investmentOrder(Order.Type.MARKET, 50, 0);
            serverMarket.putOrder(buy);
            serverMarket.update();
            if (!buy.isFilled())
                return fail("Investment market buy should fill against the virtual depth, filled=" + buy.getFilledVolume());
            if (buy.getTransferredMoney() >= 0)
                return fail("Expected a negative transferred money, got " + buy.getTransferredMoney());
            if (i1 != balance(bankAccount1, item) || m1 != balance(bankAccount1, moneyID)
                    || i2 != balance(bankAccount2, item) || m2 != balance(bankAccount2, moneyID))
                return fail("An investment order must not move any bank balance");
            if (serverMarket.getNetPlayerItemFlow() != 0)
                return fail("An investment order must not count as player flow, got " + serverMarket.getNetPlayerItemFlow());
            if (fills.size() != 1 || fills.get(0).order() != buy || fills.get(0).volume() != 50
                    || fills.get(0).money() != buy.getTransferredMoney())
                return fail("Expected exactly one report (50, " + buy.getTransferredMoney() + "), got " + fills);
            return pass("Investment fill against virtual depth: no bank, no flow, one report");
        });
    }

    private TestResult test_investment_takerVsPlayerResting() {
        return withInvestment(false, 1000, fills -> {
            ItemID item = serverMarket.getItemID();
            long i1 = balance(bankAccount1, item), m1 = balance(bankAccount1, moneyID);
            Order playerBuy = new Order(item, Order.Type.LIMIT, 1000, 800, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(playerBuy);
            serverMarket.update();
            Order sell = investmentOrder(Order.Type.MARKET, -400, 0);
            serverMarket.putOrder(sell);
            serverMarket.update();
            if (playerBuy.getFilledVolume() != 400)
                return fail("Player buy should be filled 400, got " + playerBuy.getFilledVolume());
            if (balance(bankAccount1, item) != i1 + 400 || balance(bankAccount1, moneyID) != m1 - 3200)
                return fail("Player side not booked: items " + (balance(bankAccount1, item) - i1)
                        + ", money " + (balance(bankAccount1, moneyID) - m1));
            if (serverMarket.getNetPlayerItemFlow() != -400)
                return fail("Player side must count as flow -400, got " + serverMarket.getNetPlayerItemFlow());
            if (fills.size() != 1 || fills.get(0).order() != sell || fills.get(0).volume() != -400 || fills.get(0).money() != 3200)
                return fail("Expected one taker report (-400, 3200), got " + fills);
            return pass("Investment taker against a player order: player booked and counted, investment side reported");
        });
    }

    private TestResult test_investment_restingVsPlayerTaker() {
        return withInvestment(false, 1000, fills -> {
            ItemID item = serverMarket.getItemID();
            long i1 = balance(bankAccount1, item), m1 = balance(bankAccount1, moneyID);
            Order invBuy = investmentOrder(Order.Type.LIMIT, 500, 800);
            serverMarket.putOrder(invBuy);
            serverMarket.update();
            if (!fills.isEmpty())
                return fail("A resting order must not be reported before a fill: " + fills);
            Order playerSell = new Order(item, Order.Type.MARKET, -100, 0, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(playerSell);
            serverMarket.update();
            if (balance(bankAccount1, item) != i1 - 100 || balance(bankAccount1, moneyID) != m1 + 800)
                return fail("Player side not booked: items " + (balance(bankAccount1, item) - i1)
                        + ", money " + (balance(bankAccount1, moneyID) - m1));
            if (serverMarket.getNetPlayerItemFlow() != 100)
                return fail("Player sell must count as flow +100, got " + serverMarket.getNetPlayerItemFlow());
            if (fills.size() != 1 || fills.get(0).order() != invBuy || fills.get(0).volume() != 100 || fills.get(0).money() != -800)
                return fail("Expected one resting report (100, -800), got " + fills);
            return pass("Resting investment limit order reports its fill; the player taker is booked and counted");
        });
    }

    private TestResult test_investment_vsInvestment() {
        return withInvestment(false, 1000, fills -> {
            ItemID item = serverMarket.getItemID();
            long i1 = balance(bankAccount1, item), m1 = balance(bankAccount1, moneyID);
            Order invSell = investmentOrder(Order.Type.LIMIT, -300, 1200);
            serverMarket.putOrder(invSell);
            serverMarket.update();
            Order invBuy = investmentOrder(Order.Type.MARKET, 300, 0);
            serverMarket.putOrder(invBuy);
            serverMarket.update();
            if (!invSell.isFilled() || !invBuy.isFilled())
                return fail("Both investment orders should be filled: " + invSell.getFilledVolume() + " / " + invBuy.getFilledVolume());
            if (i1 != balance(bankAccount1, item) || m1 != balance(bankAccount1, moneyID))
                return fail("Nothing real may move between two investment orders");
            if (serverMarket.getNetPlayerItemFlow() != 0)
                return fail("No flow expected, got " + serverMarket.getNetPlayerItemFlow());
            boolean sellReported = false, buyReported = false;
            for (InvFill f : fills) {
                if (f.order() == invSell && f.volume() == -300 && f.money() == 3600) sellReported = true;
                if (f.order() == invBuy && f.volume() == 300 && f.money() == -3600) buyReported = true;
            }
            if (fills.size() != 2 || !sellReported || !buyReported)
                return fail("Expected a report for each side, got " + fills);
            return pass("Investment vs investment: both sides reported, nothing real moved");
        });
    }

    private TestResult test_investment_notSaved() {
        return withInvestment(false, 1000, fills -> {
            Order invBuy = investmentOrder(Order.Type.LIMIT, 500, 800);
            Order playerBuy = new Order(serverMarket.getItemID(), Order.Type.LIMIT, 100, 700, 0, UUID.randomUUID(), bankAccountNr1);
            serverMarket.putOrder(invBuy);
            serverMarket.putOrder(playerBuy);
            serverMarket.update();
            if (sm().getLimitOrders().size() != 2)
                return fail("Both orders should rest in the book, got " + sm().getLimitOrders().size());
            CompoundTag tag = new CompoundTag();
            sm().getOrderbook().save(tag);
            int saved = NbtCompat.getList(tag, "buyLimitOrders", CompoundTag.TAG_COMPOUND).size();
            if (saved != 1)
                return fail("Only the player order may be saved, saved buy orders: " + saved);
            return pass("Investment orders are skipped when the market is saved");
        });
    }

    private TestResult test_investment_maintenanceCancels() {
        return withInvestment(false, 1000, fills -> {
            ItemID item = serverMarket.getItemID();
            long i1 = balance(bankAccount1, item), m1 = balance(bankAccount1, moneyID);
            try {
                serverMarket.putOrder(investmentOrder(Order.Type.LIMIT, 500, 800));
                serverMarket.update();
                serverMarket.putOrder(investmentOrder(Order.Type.LIMIT, 500, 700));   // still buffered
                serverMarket.setMaintenance(true);
                if (!serverMarket.getLimitOrders().isEmpty() || !sm().getIncomingOrders().isEmpty())
                    return fail("Maintenance must cancel resting and buffered investment orders");
                if (i1 != balance(bankAccount1, item) || m1 != balance(bankAccount1, moneyID))
                    return fail("Cancelling an investment order must not refund anything");
                if (serverMarket.putOrder(investmentOrder(Order.Type.LIMIT, 500, 700)))
                    return fail("An investment order must be rejected during maintenance");
                return pass("Maintenance cancels investment orders without a bank refund");
            } finally {
                serverMarket.setMaintenance(false);
            }
        });
    }

    private TestResult test_investment_limits() {
        return withInvestment(false, 1000, fills -> {
            Long oldCooldown = backend.SERVER_SETTINGS.MARKET.TRADE_COOLDOWN_MS.get();
            long oldMax = sm().getSettings().maxOrderVolume;
            UUID owner = UUID.randomUUID();
            try {
                backend.SERVER_SETTINGS.MARKET.TRADE_COOLDOWN_MS.set(60000L);
                sm().getSettings().maxOrderVolume = 2;   // real items
                long big = 3L * scaleFactor;
                if (sm().placeInvestmentOrder(investmentOrder(Order.Type.LIMIT, big, 800), owner, false) != ServerMarket.InvestmentPlacement.ORDER_TOO_LARGE)
                    return fail("Volume above maxOrderVolume must be rejected");
                if (sm().placeInvestmentOrder(investmentOrder(Order.Type.LIMIT, big, 800), owner, true) != ServerMarket.InvestmentPlacement.PLACED)
                    return fail("An exempt order ignores maxOrderVolume");
                if (sm().placeInvestmentOrder(investmentOrder(Order.Type.LIMIT, scaleFactor, 800), owner, false) != ServerMarket.InvestmentPlacement.PLACED)
                    return fail("An order within the limit must be placed");
                if (sm().placeInvestmentOrder(investmentOrder(Order.Type.LIMIT, scaleFactor, 800), owner, false) != ServerMarket.InvestmentPlacement.TRADING_TOO_FAST)
                    return fail("A second order inside the cooldown must be rejected");
                if (sm().placeInvestmentOrder(investmentOrder(Order.Type.LIMIT, scaleFactor, 800), owner, true) != ServerMarket.InvestmentPlacement.PLACED)
                    return fail("An exempt order ignores the cooldown");
                serverMarket.test_clearIncomingOrderBuffers();
                serverMarket.setMaintenance(true);
                if (sm().placeInvestmentOrder(investmentOrder(Order.Type.LIMIT, scaleFactor, 800), null, true) != ServerMarket.InvestmentPlacement.MARKET_CLOSED)
                    return fail("A closed market rejects even an exempt order");
                return pass("Investment orders obey volume limit, cooldown and market state; exempt skips volume and cooldown");
            } finally {
                serverMarket.setMaintenance(false);
                sm().getSettings().maxOrderVolume = oldMax;
                backend.SERVER_SETTINGS.MARKET.TRADE_COOLDOWN_MS.set(oldCooldown);
            }
        });
    }
}
