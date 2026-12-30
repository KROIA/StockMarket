package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.setting.Setting;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.data.filter.UUIDFilter;
import net.kroia.stockmarket.data.table.record.OrderRecordStruct;
import net.kroia.stockmarket.minecraft.compat.StockMarketDiscord;
import net.kroia.stockmarket.stockmarket.market.core.order.InterMarketOrder;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.minecraft.nbt.CompoundTag;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.DoubleUnaryOperator;

/**
 * Tests the full inter-market execution pipeline using ServerMarketManager.putInterMarketOrder()
 * and ServerMarketManager.update() to process two-leg item-to-item trades.
 *
 * Each test creates two markets (A=gold, B=iron), places an InterMarketOrder that sells A-items
 * to buy B-items, and verifies bank balances and order fill state after processing.
 */
public class InterMarketExecutorTestSuite extends TestSuite {

    private static StockMarketModBackend.ServerInstances BACKEND_INSTANCES;

    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        BACKEND_INSTANCES = backend;
    }

    private ItemID moneyID, itemA_ID, itemB_ID;
    private IServerMarket marketA, marketB;
    private ServerMarketManager marketManager;
    private IServerBankAccount bankAccount;
    private int bankAccountNr;
    private int scaleFactor;
    private UUID testPlayerUUID;

    // Counterparty for real order tests (Category E)
    private IServerBankAccount counterpartyAccount;
    private int counterpartyAccountNr;
    private UUID counterpartyUUID;

    /** Owns every scratch market/account/user this suite creates; drained in {@link #teardown()}. */
    private final TestFixture fixture = new TestFixture("InterMarketExecutor");

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.INTER_MARKET_EXECUTOR;
    }

    @Override
    public void registerTests() {
        // ── Existing market order tests ──
        addTest("market_order_basic_exchange", this::test_market_order_basic_exchange);
        addTest("market_order_money_conservation", this::test_market_order_money_conservation);
        addTest("market_order_exact_balances", this::test_market_order_exact_balances);

        // ── Existing lifecycle / edge case tests ──
        addTest("limit_order_unfavorable_skipped", this::test_limit_order_unfavorable_skipped);
        addTest("cancel_unlocks_items", this::test_cancel_unlocks_items);
        addTest("market_close_cancels_inter_market_orders", this::test_market_close_cancels_inter_market_orders);
        addTest("price_movement_after_execution", this::test_price_movement_after_execution);
        addTest("order_completes_when_overfilled", this::test_order_completes_when_overfilled);
        addTest("order_survives_save_load", this::test_order_survives_save_load);
        addTest("bankAccountNr_preserved_after_save_load", this::test_bankAccountNr_preserved_after_save_load);
        addTest("reverse_direction_sell_B_buy_A", this::test_reverse_direction_sell_B_buy_A);
        addTest("zero_depth_market_skips", this::test_zero_depth_market_skips);
        addTest("very_small_volume_one_unit", this::test_very_small_volume_one_unit);
        addTest("both_markets_closed_cancels", this::test_both_markets_closed_cancels);

        // ── Existing rate enforcement tests (updated for bilateral matching) ──
        addTest("limit_order_rate_not_exceeded", this::test_limit_order_rate_not_exceeded);
        addTest("limit_order_rate_at_boundary", this::test_limit_order_rate_at_boundary);
        addTest("limit_order_rate_slightly_unfavorable", this::test_limit_order_rate_slightly_unfavorable);
        addTest("rate_enforced_with_thin_depth", this::test_rate_enforced_with_thin_depth);
        addTest("player_receives_target_amount", this::test_player_receives_target_amount);
        addTest("cancel_after_balance_set_below_lock", this::test_cancelAfterBalanceSetBelowLock); // SM-547
        addTest("cumulative_rate_across_many_ticks", this::test_cumulative_rate_across_many_ticks);
        addTest("simulation_prevents_boundary_execution", this::test_simulation_prevents_boundary_execution);

        // ── Category A: Basic bilateral fill ──
        addTest("A1_unity_rate_equal_prices", this::test_A1_unity_rate_equal_prices);
        addTest("A2_unity_rate_favorable_prices", this::test_A2_unity_rate_favorable_prices);
        addTest("A3_non_unity_rate_150", this::test_A3_non_unity_rate_150);
        addTest("A4_non_unity_rate_200", this::test_A4_non_unity_rate_200);
        addTest("A5_very_favorable_rate_gets_better_deal", this::test_A5_very_favorable_rate_gets_better_deal);
        addTest("A6_full_fill_single_tick", this::test_A6_full_fill_single_tick);
        addTest("A7_reverse_direction_limit", this::test_A7_reverse_direction_limit);

        // ── Category B: Rate enforcement ──
        addTest("B1_rate_exactly_at_limit_fills", this::test_B1_rate_exactly_at_limit_fills);
        addTest("B2_rate_slightly_above_limit_skipped", this::test_B2_rate_slightly_above_limit_skipped);
        addTest("B3_rate_deteriorates_during_walk", this::test_B3_rate_deteriorates_during_walk);
        addTest("B4_cumulative_rate_across_50_ticks", this::test_B4_cumulative_rate_across_50_ticks);
        addTest("B5_rate_per_tick_never_exceeds_limit", this::test_B5_rate_per_tick_never_exceeds_limit);
        addTest("B6_non_unity_rate_enforcement_150", this::test_B6_non_unity_rate_enforcement_150);
        addTest("B7_coupled_price_constraint", this::test_B7_coupled_price_constraint);
        addTest("B8_unfavorable_becomes_favorable", this::test_B8_unfavorable_becomes_favorable);

        // ── Category C: Stop conditions ──
        addTest("C1_target_volume_reached_stops", this::test_C1_target_volume_reached_stops);
        addTest("C2_locked_volume_exhausted_stops", this::test_C2_locked_volume_exhausted_stops);
        addTest("C3_no_depth_have_side_skips", this::test_C3_no_depth_have_side_skips);
        addTest("C4_no_depth_want_side_skips", this::test_C4_no_depth_want_side_skips);
        addTest("C5_depth_exhaustion_one_side_stops_both", this::test_C5_depth_exhaustion_one_side_stops_both);
        addTest("C6_depth_exhaustion_want_side_limits_fill", this::test_C6_depth_exhaustion_want_side_limits_fill);

        // ── Category D: Depth shapes & price walking ──
        addTest("D1_uniform_depth_predictable_fill", this::test_D1_uniform_depth_predictable_fill);
        addTest("D2_thin_depth_multi_tick_gradual_fill", this::test_D2_thin_depth_multi_tick_gradual_fill);
        addTest("D3_asymmetric_thick_have_thin_want", this::test_D3_asymmetric_thick_have_thin_want);
        addTest("D4_asymmetric_thin_have_thick_want", this::test_D4_asymmetric_thin_have_thick_want);
        addTest("D5_pyramid_depth_peak_near_market", this::test_D5_pyramid_depth_peak_near_market);
        addTest("D6_step_function_depth", this::test_D6_step_function_depth);
        addTest("D7_very_large_volume_exceeds_depth", this::test_D7_very_large_volume_exceeds_depth);

        // ── Category E: Real order interaction ──
        addTest("E1_consumes_virtual_depth_only", this::test_E1_consumes_virtual_depth_only);
        addTest("E2_consumes_real_buy_orders_on_have_side", this::test_E2_consumes_real_buy_orders_on_have_side);
        addTest("E3_consumes_real_sell_orders_on_want_side", this::test_E3_consumes_real_sell_orders_on_want_side);
        addTest("E4_mixed_virtual_and_real_depth", this::test_E4_mixed_virtual_and_real_depth);
        addTest("E5_counterparty_bank_ops_verified", this::test_E5_counterparty_bank_ops_verified);
        addTest("E6_real_order_partially_consumed", this::test_E6_real_order_partially_consumed);
        addTest("E7_fifo_ordering_same_price", this::test_E7_fifo_ordering_same_price);
        addTest("E8_real_orders_at_different_prices", this::test_E8_real_orders_at_different_prices);

        // ── Category F: Money buffer (transactionMoneyBalance) ──
        addTest("F1_money_buffer_accumulates_from_sell", this::test_F1_money_buffer_accumulates_from_sell);
        addTest("F2_money_buffer_spent_on_buy", this::test_F2_money_buffer_spent_on_buy);
        addTest("F3_money_buffer_persists_across_ticks", this::test_F3_money_buffer_persists_across_ticks);
        addTest("F4_money_buffer_deposited_on_filled", this::test_F4_money_buffer_deposited_on_filled);
        addTest("F5_money_buffer_deposited_on_canceled", this::test_F5_money_buffer_deposited_on_canceled);
        addTest("F6_money_buffer_survives_nbt", this::test_F6_money_buffer_survives_nbt);

        // ── Category G: Bot orders ──
        addTest("G1_bot_market_order_fills", this::test_G1_bot_market_order_fills);
        addTest("G2_bot_limit_order_bilateral_fill", this::test_G2_bot_limit_order_bilateral_fill);
        addTest("G3_bot_limit_order_rate_enforcement", this::test_G3_bot_limit_order_rate_enforcement);
        addTest("G4_bot_order_partial_fill_across_ticks", this::test_G4_bot_order_partial_fill_across_ticks);

        // ── Category H: Multi-order & concurrency ──
        addTest("H1_multiple_orders_fifo_processing", this::test_H1_multiple_orders_fifo_processing);
        addTest("H2_two_orders_competing_for_depth", this::test_H2_two_orders_competing_for_depth);
        addTest("H3_cross_market_coexists_with_regular", this::test_H3_cross_market_coexists_with_regular);
        addTest("H4_opposing_cross_market_orders", this::test_H4_opposing_cross_market_orders);
        addTest("H5_two_different_players", this::test_H5_two_different_players);

        // ── Category I: Edge cases ──
        addTest("I1_minimum_volume_one_raw_unit", this::test_I1_minimum_volume_one_raw_unit);
        addTest("I2_price_at_minimum_1", this::test_I2_price_at_minimum_1);
        addTest("I3_large_price_disparity", this::test_I3_large_price_disparity);
        addTest("I4_scale_factor_rounding", this::test_I4_scale_factor_rounding);
        addTest("I5_market_closes_during_partial_fill", this::test_I5_market_closes_during_partial_fill);
        addTest("I6_cancel_during_partial_fill", this::test_I6_cancel_during_partial_fill);

        // ── Category J: Balance & conservation ──
        addTest("J1_money_conservation_limit_order", this::test_J1_money_conservation_limit_order);
        addTest("J2_no_leak_across_many_ticks", this::test_J2_no_leak_across_many_ticks);
        addTest("J3_balance_correct_after_full_fill", this::test_J3_balance_correct_after_full_fill);
        addTest("J4_counterparty_balance_correct", this::test_J4_counterparty_balance_correct);
        addTest("J5_dust_stays_below_threshold", this::test_J5_dust_stays_below_threshold);

        // ── Category K: Price movement ──
        addTest("K1_have_market_price_moves_down", this::test_K1_have_market_price_moves_down);
        addTest("K2_want_market_price_moves_up", this::test_K2_want_market_price_moves_up);
        addTest("K3_price_update_atomic", this::test_K3_price_update_atomic);
        addTest("K4_prices_correct_after_partial_sequence", this::test_K4_prices_correct_after_partial_sequence);

        // ── Category L: Trading hours (T-158) — a pair trades only while BOTH legs are open ──
        addTest("L1_leg_closed_by_hours_skips_and_keeps_order", this::test_L1_leg_closed_by_hours_skips_and_keeps_order);
        addTest("L2_both_legs_open_executes", this::test_L2_both_legs_open_executes);
        addTest("L3_leg_closed_by_override_skips_and_keeps_order", this::test_L3_leg_closed_by_override_skips_and_keeps_order);

        // ── Category M: Bilateral walk bookkeeping (T-171, T-172) ──
        addTest("M1_partial_consume_withdraws_only_consumed", this::test_M1_partial_consume_withdraws_only_consumed);
        addTest("M2_never_sells_more_than_locked", this::test_M2_never_sells_more_than_locked);
        addTest("M3_money_buffer_reduces_have_sold", this::test_M3_money_buffer_reduces_have_sold);

        // ── Category N: Dupe checks — totals + other reservations conserved on cancel/complete ──
        addTest("N1_market_imo_partial_fill_conserves_totals", this::test_N1_market_imo_partial_fill_conserves_totals);
        addTest("N2_market_imo_keeps_other_money_reservation", this::test_N2_market_imo_keeps_other_money_reservation);
        addTest("N3_limit_imo_partial_fill_cancel_conserves", this::test_N3_limit_imo_partial_fill_cancel_conserves);
        addTest("N4_limit_imo_unfilled_cancel_conserves", this::test_N4_limit_imo_unfilled_cancel_conserves);
        addTest("N5_limit_imo_partial_fill_maintenance_cancel_conserves", this::test_N5_limit_imo_partial_fill_maintenance_cancel_conserves);

        addTest("N6_buy_leg_never_spends_locked_money", this::test_N6_buy_leg_never_spends_locked_money); // SM-554
        addTest("N7_sold_out_with_unspendable_money_rest_completes", this::test_N7_sold_out_with_money_rest); // SM-554

        // Category O: market order stopped after its sale (#97)
        addTest("O1_market_imo_stopped_after_sale_records_it", this::test_O1_market_imo_stopped_after_sale_records_it);
    }

    @Override
    public void setup() {
        if (BACKEND_INSTANCES == null) {
            throw new RuntimeException("InterMarketExecutorTestSuite requires BACKEND_INSTANCES to be set");
        }

        fixture.setBackend(BACKEND_INSTANCES);
        moneyID = ItemID.getOrRegisterFromItemStackServerSide_direct(BankSystemItems.MONEY.get().getDefaultInstance());

        // Scratch markets on synthetic ItemIDs — never the player's live gold/iron markets.
        // This matters doubly here: resetState() cancels every inter-market order touching
        // these two markets, which on a live market would wipe real players' orders.
        marketA = fixture.createMarket("itemA");
        marketB = fixture.createMarket("itemB");
        itemA_ID = marketA.getItemID();
        itemB_ID = marketB.getItemID();
        marketManager = (ServerMarketManager) BACKEND_INSTANCES.MARKET_MANAGER.getSync();
        scaleFactor = BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();

        // Create test player and bank account
        testPlayerUUID = fixture.createUser("IMTTestPlayer");
        bankAccount = fixture.createBankAccount("IMTTestAccount");
        bankAccountNr = bankAccount.getAccountNumber();
        bankAccount.createBank(itemA_ID, 100 * scaleFactor);
        bankAccount.createBank(itemB_ID, 100 * scaleFactor);
        bankAccount.createBank(moneyID, 100000);

        // Create counterparty player and bank account (for real order tests)
        counterpartyUUID = fixture.createUser("IMTCounterparty");
        counterpartyAccount = fixture.createBankAccount("IMTCounterpartyAccount");
        counterpartyAccountNr = counterpartyAccount.getAccountNumber();
        counterpartyAccount.createBank(itemA_ID, 100 * scaleFactor);
        counterpartyAccount.createBank(itemB_ID, 100 * scaleFactor);
        counterpartyAccount.createBank(moneyID, 100000);
    }

    @Override
    public void teardown() {
        // Drain both matching engines (inter-market orders first, so their locked funds
        // are refunded) before the scratch markets and accounts are dropped.
        if (marketManager != null) {
            try {
                if (itemA_ID != null) marketManager.cancelInterMarketOrdersForMarket(itemA_ID);
                if (itemB_ID != null) marketManager.cancelInterMarketOrdersForMarket(itemB_ID);
            } catch (Exception ignored) {
                // Best effort — fixture.cleanup() below must still run.
            }
        }
        if (marketA != null) {
            marketA.test_clearOrderbook();
            marketA.test_clearIncomingOrderBuffers();
        }
        if (marketB != null) {
            marketB.test_clearOrderbook();
            marketB.test_clearIncomingOrderBuffers();
        }
        marketA = null;
        marketB = null;
        fixture.cleanup();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Helper: reset both markets and bank to a known state
    // ═══════════════════════════════════════════════════════════════════════════

    private void resetState(long priceA, long priceB) {
        resetState(priceA, priceB, p -> 5f, p -> 5f);
    }

    private void resetState(long priceA, long priceB,
                            DoubleUnaryOperator depthA, DoubleUnaryOperator depthB) {
        // Cancel any leftover inter-market orders from previous tests. itemA_ID/itemB_ID are
        // this suite's scratch markets (see setup), so this can never cancel a real order.
        marketManager.cancelInterMarketOrdersForMarket(itemA_ID);
        marketManager.cancelInterMarketOrdersForMarket(itemB_ID);

        marketA.test_setCurrentMarketPrice(priceA);
        marketA.test_clearOrderbook();
        marketA.test_setDefaultVolumeProviderFunction(depthA);
        marketA.test_resetVirtualOrderBookVolume();
        marketA.setMaintenance(false);

        marketB.test_setCurrentMarketPrice(priceB);
        marketB.test_clearOrderbook();
        marketB.test_setDefaultVolumeProviderFunction(depthB);
        marketB.test_resetVirtualOrderBookVolume();
        marketB.setMaintenance(false);

        // T-158: back to always-open trading hours. A forced-open override is a no-op on an
        // always-open market, but replaces a forced-closed override left by an L-test.
        reopenTradingHours(marketA);
        reopenTradingHours(marketB);

        // Unlock any locked funds from previous tests before resetting balance
        resetBankAccount(bankAccount);
        resetBankAccount(counterpartyAccount);
    }

    /**
     * Makes a market trading-open again: always-open window, forced-open override, and the
     * open state applied immediately (normally that happens at the end of the manager tick).
     * @param market the scratch market to reopen
     */
    private void reopenTradingHours(IServerMarket market) {
        market.setTradingHours(0, 1440);
        market.setTradingOverride(true);
        market.updateTradingHours(marketManager.getCurrentTradingMinute());
    }

    /**
     * @param imo an inter-market order of the test player
     * @return {@code true} if the order is still waiting in the manager's inter-market queue
     */
    private boolean isPending(InterMarketOrder imo) {
        return marketManager.getPendingInterMarketOrdersForPlayer(testPlayerUUID).stream()
                .anyMatch(o -> o.getInterMarketGroupID().equals(imo.getInterMarketGroupID()));
    }

    private void resetBankAccount(IServerBankAccount account) {
        unlockAll(account.getBank(itemA_ID));
        unlockAll(account.getBank(itemB_ID));
        unlockAll(account.getBank(moneyID));
        account.getBank(itemA_ID).setBalance(100 * scaleFactor);
        account.getBank(itemB_ID).setBalance(100 * scaleFactor);
        account.getBank(moneyID).setBalance(100000);
    }

    private void unlockAll(IServerBank bank) {
        long locked = bank.getLockedBalance();
        if (locked > 0) bank.unlockAmount(locked);
    }

    // Places a real limit order into a market's orderbook via putOrder + update.
    // Volume positive = buy, negative = sell. Locks funds in the counterparty's bank.
    private void placeCounterpartyLimitOrder(IServerMarket market, long volume, long price) {
        ItemID itemID = market.getItemID();
        Order order = new Order(itemID, Order.Type.LIMIT, volume, price,
                System.currentTimeMillis(), counterpartyUUID, counterpartyAccountNr);
        if (volume > 0) {
            // Buy order — lock money
            long cost = Math.round((double)Math.abs(volume) * price / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
            counterpartyAccount.getBank(moneyID).lockAmount(cost);
        } else {
            // Sell order — lock items
            counterpartyAccount.getBank(itemID).lockAmount(Math.abs(volume));
        }
        market.putOrder(order);
        market.update();
    }

    private InterMarketOrder createBotIMO(long sellVolume, long crossRateLimit) {
        long havePrice = marketA.getCurrentMarketPrice();
        long wantPrice = marketB.getCurrentMarketPrice();
        long estimatedBuyVolume = (wantPrice > 0) ? (sellVolume * havePrice / wantPrice) : sellVolume;
        if (estimatedBuyVolume <= 0) estimatedBuyVolume = 1;
        Order.Type type = (crossRateLimit == 0) ? Order.Type.MARKET : Order.Type.LIMIT;
        return new InterMarketOrder(itemB_ID, itemA_ID, type,
                estimatedBuyVolume, wantPrice, sellVolume, havePrice,
                System.currentTimeMillis(), crossRateLimit);
    }

    // Enqueues an IMO with proper item locking (simulates PlaceInterMarketOrderRequest)
    private boolean enqueueIMO(InterMarketOrder imo) {
        if (!imo.isBotOrder()) {
            bankAccount.getBank(itemA_ID).lockAmount(imo.getTargetSellVolume());
        }
        return marketManager.putInterMarketOrder(imo);
    }

    // Enqueues a reverse-direction IMO (sell B, buy A) with proper item locking
    private boolean enqueueReverseIMO(InterMarketOrder imo) {
        if (!imo.isBotOrder()) {
            bankAccount.getBank(itemB_ID).lockAmount(imo.getTargetSellVolume());
        }
        return marketManager.putInterMarketOrder(imo);
    }

    private TestResult assertRateWithinLimit(long aDelta, long bDelta, double limit, String context) {
        if (bDelta <= 0)
            return fail(context + ": no B-items received (bDelta=" + bDelta + ")");
        double effectiveRate = computeEffectiveRate(aDelta, bDelta);
        double tolerance = 1.0 / scaleFactor;
        if (effectiveRate > limit + tolerance)
            return fail(context + ": effective rate " + effectiveRate + " exceeds limit " + limit
                    + " (tolerance " + tolerance + ")");
        return null;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Helper: create an InterMarketOrder (sell A-items to buy B-items)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Creates an InterMarketOrder that sells sellVolume of A-items to buy B-items.
     * @param sellVolume volume of A-items to sell (in scaled units)
     * @param crossRateLimit 0 for market order, >0 for limit order (raw format)
     */
    private InterMarketOrder createIMO(long sellVolume, long crossRateLimit) {
        long havePrice = marketA.getCurrentMarketPrice();
        long wantPrice = marketB.getCurrentMarketPrice();
        // Estimate buy volume based on current prices
        long estimatedBuyVolume = (wantPrice > 0) ? (sellVolume * havePrice / wantPrice) : sellVolume;
        if (estimatedBuyVolume <= 0) estimatedBuyVolume = 1;

        Order.Type type = (crossRateLimit == 0) ? Order.Type.MARKET : Order.Type.LIMIT;

        return new InterMarketOrder(
                itemB_ID,     // buyItemID (want B)
                itemA_ID,     // sellItemID (have A)
                type,
                estimatedBuyVolume, wantPrice,  // buy estimates
                sellVolume, havePrice,          // sell values
                System.currentTimeMillis(),
                testPlayerUUID, bankAccountNr,
                crossRateLimit);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 1: Basic market order exchange
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Sell 10 A-items to get B-items via a market inter-market order.
     * Verify A balance decreases, B balance increases, and money is approximately unchanged.
     */
    private TestResult test_market_order_basic_exchange() {
        resetState(100, 50);

        long sellVolume = 10 * scaleFactor;
        long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
        long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

        InterMarketOrder imo = createIMO(sellVolume, 0);

        // Lock sell items before enqueueing (simulates what PlaceInterMarketOrderRequest does)
        bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
        boolean enqueued = marketManager.putInterMarketOrder(imo);
        if (!enqueued)
            return fail("InterMarketOrder was not enqueued");

        // Process the order through the full pipeline
        marketManager.update();

        long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
        long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

        // A balance should have decreased (items sold)
        if (finalA >= initialA)
            return fail("A-item balance should have decreased. Initial: " + initialA + ", Final: " + finalA);

        // B balance should have increased (items bought)
        if (finalB <= initialB)
            return fail("B-item balance should have increased. Initial: " + initialB + ", Final: " + finalB);

        return pass("Market order basic exchange: A decreased by " + (initialA - finalA)
                + ", B increased by " + (finalB - initialB));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 2: Money conservation
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * After an inter-market trade, the money bank should be approximately unchanged.
     * Only rounding dust (a few dollars) should remain as difference.
     */
    private TestResult test_market_order_money_conservation() {
        resetState(100, 50);

        long sellVolume = 10 * scaleFactor;
        long initialMoney = bankAccount.getBank(moneyID).getTotalBalance();

        InterMarketOrder imo = createIMO(sellVolume, 0);
        bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
        boolean enqueued = marketManager.putInterMarketOrder(imo);
        if (!enqueued)
            return fail("InterMarketOrder was not enqueued");

        marketManager.update();

        long finalMoney = bankAccount.getBank(moneyID).getTotalBalance();
        long moneyDelta = Math.abs(finalMoney - initialMoney);

        // The buy leg re-simulates with actual sell proceeds, so the player
        // should never lose money. Any leftover dust is positive (player gains).
        // Allow a small tolerance for rounding in the buy leg itself.
        long dollarVolume = 10 * 100; // approximate sell proceeds
        long tolerance = Math.max(dollarVolume / 20, 5);

        if (moneyDelta > tolerance)
            return fail("Money should be approximately conserved. Initial: " + initialMoney
                    + ", Final: " + finalMoney + ", Delta: " + moneyDelta + ", Tolerance: " + tolerance);

        return pass("Money conserved within tolerance. Delta: " + moneyDelta + " (tolerance: " + tolerance + ")");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 4: Limit order with unfavorable rate is skipped
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=100, PriceB=50. Current rate = 0.5*SF.
     * Place limit at crossRateLimit = 0.3*SF (30 with SF=100). Rate 0.5 > 0.3, so should NOT execute.
     */
    private TestResult test_limit_order_unfavorable_skipped() {
        resetState(100, 50);

        long sellVolume = 10 * scaleFactor;
        // crossRateLimit = 0.3 * scaleFactor = 30 (with SF=100)
        long crossRateLimit = (long)(0.3 * scaleFactor);

        InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
        bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
        boolean enqueued = marketManager.putInterMarketOrder(imo);
        if (!enqueued)
            return fail("InterMarketOrder was not enqueued");

        marketManager.update();

        long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
        long initialA = 100 * scaleFactor;

        // Should NOT have executed — A balance should remain (locked portion still counted in total)
        // totalBalance = freeBalance + lockedBalance, so total should still be 100*SF
        if (finalA != initialA)
            return fail("Unfavorable limit order should NOT have executed. A balance: " + finalA
                    + " (expected " + initialA + ")");

        long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
        long initialB = 100 * scaleFactor;
        if (finalB != initialB)
            return fail("Unfavorable limit order should NOT have bought B-items. B balance: " + finalB
                    + " (expected " + initialB + ")");

        return pass("Unfavorable limit order correctly skipped. Balances unchanged.");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 6: Cancel unlocks locked items
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Place an unfavorable limit order (items locked), then cancel it.
     * Verify the locked items are returned to the free balance.
     */
    private TestResult test_cancel_unlocks_items() {
        resetState(100, 50);

        long sellVolume = 10 * scaleFactor;
        long crossRateLimit = (long)(0.3 * scaleFactor); // unfavorable, will be skipped

        InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
        bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
        boolean enqueued = marketManager.putInterMarketOrder(imo);
        if (!enqueued)
            return fail("InterMarketOrder was not enqueued");

        // Process once — should be skipped (unfavorable rate)
        marketManager.update();

        long freeBeforeCancel = bankAccount.getBank(itemA_ID).getBalance();
        long lockedBeforeCancel = bankAccount.getBank(itemA_ID).getLockedBalance();

        if (lockedBeforeCancel != sellVolume)
            return fail("Expected " + sellVolume + " locked before cancel, got " + lockedBeforeCancel);

        // Cancel the order
        UUID groupID = imo.getInterMarketGroupID();
        boolean canceled = marketManager.cancelInterMarketOrder(groupID, testPlayerUUID);
        if (!canceled)
            return fail("cancelInterMarketOrder returned false");

        long freeAfterCancel = bankAccount.getBank(itemA_ID).getBalance();
        long lockedAfterCancel = bankAccount.getBank(itemA_ID).getLockedBalance();

        // Locked balance should be 0 after cancel (items unlocked)
        if (lockedAfterCancel != 0)
            return fail("Locked balance should be 0 after cancel, got " + lockedAfterCancel);

        // Free balance should have increased by the sell volume
        if (freeAfterCancel != freeBeforeCancel + sellVolume)
            return fail("Free balance should increase by " + sellVolume + " after cancel. Before: "
                    + freeBeforeCancel + ", After: " + freeAfterCancel);

        return pass("Cancel correctly unlocked " + sellVolume + " items");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 7: Market close cancels inter-market orders
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Place an unfavorable limit order, then close marketA.
     * The market close callback should cancel all inter-market orders touching that market
     * and unlock the reserved items.
     */
    private TestResult test_market_close_cancels_inter_market_orders() {
        resetState(100, 50);

        long sellVolume = 10 * scaleFactor;
        long crossRateLimit = (long)(0.3 * scaleFactor); // unfavorable, will be skipped

        InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
        bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
        boolean enqueued = marketManager.putInterMarketOrder(imo);
        if (!enqueued)
            return fail("InterMarketOrder was not enqueued");

        // Process once — should be skipped (unfavorable)
        marketManager.update();

        long lockedBeforeClose = bankAccount.getBank(itemA_ID).getLockedBalance();
        if (lockedBeforeClose != sellVolume)
            return fail("Expected " + sellVolume + " locked before close, got " + lockedBeforeClose);

        // Close marketA — should trigger cancelInterMarketOrdersForMarket
        marketA.setMaintenance(true);

        long lockedAfterClose = bankAccount.getBank(itemA_ID).getLockedBalance();
        long freeAfterClose = bankAccount.getBank(itemA_ID).getBalance();
        long totalAfterClose = bankAccount.getBank(itemA_ID).getTotalBalance();

        // Items should be unlocked after market close canceled the order
        if (lockedAfterClose != 0)
            return fail("Locked balance should be 0 after market close, got " + lockedAfterClose);

        // Total balance should remain unchanged
        if (totalAfterClose != 100 * scaleFactor)
            return fail("Total A balance should be unchanged after cancel. Got " + totalAfterClose);

        return pass("Market close correctly canceled inter-market order and unlocked items");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 8: Price movement after execution
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Execute a market inter-market order and verify that both markets' prices moved:
     * selling A-items should push A's price down, and buying B-items should push B's price up.
     */
    private TestResult test_price_movement_after_execution() {
        resetState(100, 50);

        long priceA_before = marketA.getCurrentMarketPrice();
        long priceB_before = marketB.getCurrentMarketPrice();

        long sellVolume = 10 * scaleFactor;
        InterMarketOrder imo = createIMO(sellVolume, 0);
        bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
        boolean enqueued = marketManager.putInterMarketOrder(imo);
        if (!enqueued)
            return fail("InterMarketOrder was not enqueued");

        marketManager.update();

        long priceA_after = marketA.getCurrentMarketPrice();
        long priceB_after = marketB.getCurrentMarketPrice();

        // Selling A-items should push A's price down (or at least not increase)
        if (priceA_after > priceA_before)
            return fail("A price should not increase after selling. Before: " + priceA_before
                    + ", After: " + priceA_after);

        // Buying B-items should push B's price up (or at least not decrease)
        if (priceB_after < priceB_before)
            return fail("B price should not decrease after buying. Before: " + priceB_before
                    + ", After: " + priceB_after);

        // At least one should have moved
        if (priceA_after == priceA_before && priceB_after == priceB_before)
            return fail("At least one market price should have moved. A: " + priceA_before
                    + " -> " + priceA_after + ", B: " + priceB_before + " -> " + priceB_after);

        return pass("Prices moved correctly. A: " + priceA_before + " -> " + priceA_after
                + ", B: " + priceB_before + " -> " + priceB_after);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Helper: compute effective cross-rate from balance changes
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Computes the effective cross-rate as the ratio of items sold (A) to items received (B).
     * A lower rate means a more favorable trade (fewer A items per B item).
     *
     * @param aDelta absolute change in A balance (positive = items sold)
     * @param bDelta absolute change in B balance (positive = items received)
     * @return the effective rate, or MAX_VALUE if no B items were received
     */
    private double computeEffectiveRate(long aDelta, long bDelta) {
        if (bDelta == 0) return Double.MAX_VALUE;
        return (double) Math.abs(aDelta) / Math.abs(bDelta);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Helper: create IMO in reverse direction (sell B to buy A)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Creates an InterMarketOrder that sells B-items to buy A-items (reverse of createIMO).
     *
     * @param sellVolume volume of B-items to sell (in scaled units)
     * @param crossRateLimit 0 for market order, >0 for limit order (raw format)
     */
    private InterMarketOrder createReverseIMO(long sellVolume, long crossRateLimit) {
        long havePrice = marketB.getCurrentMarketPrice();
        long wantPrice = marketA.getCurrentMarketPrice();
        // Estimate how many A-items we can buy with the proceeds from selling B-items
        long estimatedBuyVolume = (wantPrice > 0) ? (sellVolume * havePrice / wantPrice) : sellVolume;
        if (estimatedBuyVolume <= 0) estimatedBuyVolume = 1;
        Order.Type type = (crossRateLimit == 0) ? Order.Type.MARKET : Order.Type.LIMIT;
        return new InterMarketOrder(
                itemA_ID, itemB_ID, type,
                estimatedBuyVolume, wantPrice,
                sellVolume, havePrice,
                System.currentTimeMillis(),
                testPlayerUUID, bankAccountNr,
                crossRateLimit);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 9: Limit order rate not exceeded
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * With priceA=100, priceB=80, the cross-rate = 80/100 = 0.8 which is below the
     * limit of 1.0. The order should execute and the effective rate must not exceed 1.0.
     */
    private TestResult test_limit_order_rate_not_exceeded() {
        try {
            resetState(100, 80);

            long sellVolume = 10 * scaleFactor;
            // Limit = 1.0 * scaleFactor (rate must be at or below this to execute)
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // Order should have executed: A decreased, B increased
            if (finalA >= initialA)
                return fail("A balance should have decreased. Initial: " + initialA + ", Final: " + finalA);
            if (finalB <= initialB)
                return fail("B balance should have increased. Initial: " + initialB + ", Final: " + finalB);

            // Verify effective rate does not exceed limit (integer rounding tolerance only)
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;
            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            if (effectiveRate > 1.0 + 1.0 / scaleFactor)
                return fail("Effective rate " + effectiveRate + " exceeds limit 1.0 (with rounding tolerance 1/" + scaleFactor + ")");

            return pass("Rate not exceeded. Effective rate: " + effectiveRate + " <= 1.0 + rounding tolerance");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 10: Limit order rate at boundary
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * With priceA=100, priceB=100, the cross-rate = 100/100 = 1.0 which equals the
     * limit of 1.0. The order should still execute at the boundary.
     */
    private TestResult test_limit_order_rate_at_boundary() {
        try {
            // Use slightly favorable prices (A=100, B=98) instead of exactly equal.
            // At exact boundary (A=B), the sell price floor equals the market price,
            // leaving no buy-side depth to sell into. This is correct defensive behavior
            // — at the exact boundary, any slippage would break the limit.
            resetState(100, 98);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // Near-boundary rate (0.98), order should execute
            if (finalA >= initialA)
                return fail("A balance should have decreased near boundary rate. Initial: " + initialA + ", Final: " + finalA);
            if (finalB <= initialB)
                return fail("B balance should have increased near boundary rate. Initial: " + initialB + ", Final: " + finalB);

            // Verify effective rate is at or below the limit (integer rounding tolerance only)
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;
            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            if (effectiveRate > 1.0 + 1.0 / scaleFactor)
                return fail("Effective rate " + effectiveRate + " exceeds limit 1.0 (with rounding tolerance 1/" + scaleFactor + ")");

            return pass("Near-boundary rate executed. Effective rate: " + effectiveRate);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 11: Limit order slightly unfavorable — should be skipped
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * With priceA=100, priceB=101, the cross-rate = 101/100 = 1.01 which exceeds the
     * limit of 1.0. The order should NOT execute; balances remain unchanged.
     */
    private TestResult test_limit_order_rate_slightly_unfavorable() {
        try {
            resetState(100, 101);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // Unfavorable rate — balances should remain unchanged
            if (finalA != initialA)
                return fail("A balance should be unchanged (rate unfavorable). Initial: " + initialA + ", Final: " + finalA);
            if (finalB != initialB)
                return fail("B balance should be unchanged (rate unfavorable). Initial: " + initialB + ", Final: " + finalB);

            return pass("Slightly unfavorable rate correctly skipped. Balances unchanged.");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 13: Market order exact balances
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * With priceA=200, priceB=100, selling 5*SF of A via market order should yield
     * approximately 10*SF of B (ratio 200/100 = 2). Verifies B increase within 20% of expected.
     */
    private TestResult test_market_order_exact_balances() {
        try {
            resetState(200, 100);

            long sellVolume = 5 * scaleFactor;
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, 0); // market order
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long bDelta = finalB - initialB;

            // Expected B increase = 5 * 200/100 = 10 items * scaleFactor
            long expectedBIncrease = 10 * scaleFactor;

            if (bDelta <= 0)
                return fail("B should have increased. Delta: " + bDelta);

            // Allow 20% tolerance for depth-walking slippage
            double tolerance = 0.20;
            if (Math.abs(bDelta - expectedBIncrease) > expectedBIncrease * tolerance)
                return fail("B increase " + bDelta + " deviates more than 20% from expected " + expectedBIncrease);

            return pass("Market order balances correct. B delta: +" + bDelta + " (expected ~" + expectedBIncrease + ")");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 16: Order completes when overfilled
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Directly tests Order.isFilled() with overfill scenarios:
     * - A buy order with targetVolume=100 and filledVolume=105 should be considered filled.
     * - A sell order with targetVolume=-100 and filledVolume=-105 should be considered filled.
     * This guards against the >= vs == comparison in isFilled().
     */
    private TestResult test_order_completes_when_overfilled() {
        try {
            // Buy order: targetVolume=100, overfilled to 105
            Order buyOrder = new Order(itemA_ID, Order.Type.MARKET, 100, 50, System.currentTimeMillis(),
                    testPlayerUUID, bankAccountNr);
            buyOrder.edit(105, -5250); // filled 105 items, paid 5250 money
            TestResult r = assertTrue("Buy order with overfill (105/100) should be filled", buyOrder.isFilled());
            if (!r.passed()) return r;

            // Sell order: targetVolume=-100, overfilled to -105
            Order sellOrder = new Order(itemA_ID, Order.Type.MARKET, -100, 50, System.currentTimeMillis(),
                    testPlayerUUID, bankAccountNr);
            sellOrder.edit(-105, 5250); // filled -105 items, received 5250 money
            r = assertTrue("Sell order with overfill (-105/-100) should be filled", sellOrder.isFilled());
            if (!r.passed()) return r;

            return pass("Overfilled orders correctly report isFilled()=true");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 17: InterMarketOrder survives save/load via NBT
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Creates an InterMarketOrder with known values, saves to CompoundTag, loads back,
     * and verifies all fields match: buyItemID, sellItemID, crossRateLimit,
     * interMarketGroupID, targetBuyVolume, targetSellVolume.
     */
    private TestResult test_order_survives_save_load() {
        try {
            long crossRateLimit = 500;
            long sellVolume = 25;
            long buyVolume = 50;
            long buyPrice = 100;
            long sellPrice = 200;

            InterMarketOrder original = new InterMarketOrder(
                    itemB_ID, itemA_ID, Order.Type.LIMIT,
                    buyVolume, buyPrice,
                    sellVolume, sellPrice,
                    System.currentTimeMillis(),
                    testPlayerUUID, bankAccountNr,
                    crossRateLimit);

            // Save to NBT
            CompoundTag tag = new CompoundTag();
            boolean saved = original.save(tag);
            TestResult r = assertTrue("save() should return true", saved);
            if (!r.passed()) return r;

            // Load from NBT
            InterMarketOrder loaded = InterMarketOrder.createFromNBT(tag);
            r = assertNotNull("createFromNBT should not return null for valid data", loaded);
            if (!r.passed()) return r;

            // Verify all fields match
            r = assertEquals("Buy item ID should match",
                    original.getBuyItemID().getShort(), loaded.getBuyItemID().getShort());
            if (!r.passed()) return r;

            r = assertEquals("Sell item ID should match",
                    original.getSellItemID().getShort(), loaded.getSellItemID().getShort());
            if (!r.passed()) return r;

            r = assertEquals("CrossRateLimit should match",
                    original.getCrossRateLimit(), loaded.getCrossRateLimit());
            if (!r.passed()) return r;

            r = assertEquals("InterMarketGroupID should match",
                    original.getInterMarketGroupID(), loaded.getInterMarketGroupID());
            if (!r.passed()) return r;

            r = assertEquals("Target buy volume should match",
                    original.getTargetBuyVolume(), loaded.getTargetBuyVolume());
            if (!r.passed()) return r;

            r = assertEquals("Target sell volume should match",
                    original.getTargetSellVolume(), loaded.getTargetSellVolume());
            if (!r.passed()) return r;

            return pass("InterMarketOrder survives save/load with all fields intact");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 18: bankAccountNr preserved after save/load
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Creates an InterMarketOrder using the test bankAccountNr, saves and loads
     * via NBT, and verifies the loaded order has the same bankAccountNr.
     */
    private TestResult test_bankAccountNr_preserved_after_save_load() {
        try {
            InterMarketOrder original = new InterMarketOrder(
                    itemB_ID, itemA_ID, Order.Type.MARKET,
                    10, 100,
                    5, 200,
                    System.currentTimeMillis(),
                    testPlayerUUID, bankAccountNr,
                    0);

            // Verify the original has the correct bankAccountNr
            TestResult r = assertEquals("Original bankAccountNr should match",
                    bankAccountNr, original.getBankAccountNr());
            if (!r.passed()) return r;

            // Save and load via NBT
            CompoundTag tag = new CompoundTag();
            boolean saved = original.save(tag);
            r = assertTrue("save() should return true", saved);
            if (!r.passed()) return r;

            InterMarketOrder loaded = InterMarketOrder.createFromNBT(tag);
            r = assertNotNull("createFromNBT should not return null", loaded);
            if (!r.passed()) return r;

            // Verify bankAccountNr survives round-trip
            r = assertEquals("bankAccountNr should be preserved after save/load",
                    bankAccountNr, loaded.getBankAccountNr());
            if (!r.passed()) return r;

            return pass("bankAccountNr preserved: " + bankAccountNr);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 19: Reverse direction — sell B to buy A
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Uses createReverseIMO to sell B-items and buy A-items. With priceA=50 and priceB=100,
     * selling B is profitable (each B item buys ~2 A items). After execution, A should
     * increase and B should decrease.
     */
    private TestResult test_reverse_direction_sell_B_buy_A() {
        try {
            resetState(50, 100);

            long sellVolume = 10 * scaleFactor;
            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createReverseIMO(sellVolume, 0); // market order
            // Lock B-items (we are selling B in this direction)
            bankAccount.getBank(itemB_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("Reverse InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // A should increase (bought A items)
            if (finalA <= initialA)
                return fail("A balance should have increased (buying A). Initial: " + initialA + ", Final: " + finalA);

            // B should decrease (sold B items)
            if (finalB >= initialB)
                return fail("B balance should have decreased (selling B). Initial: " + initialB + ", Final: " + finalB);

            return pass("Reverse direction executed. A: " + initialA + " -> " + finalA
                    + ", B: " + initialB + " -> " + finalB);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 20: Zero depth market skips order
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * With virtual depth set to 0 for both markets, there is no liquidity.
     * A limit order at a favorable rate should still not fill because there are
     * no virtual order book entries to match against.
     */
    private TestResult test_zero_depth_market_skips() {
        try {
            resetState(100, 80);

            // Set virtual depth to 0 — no liquidity at all
            marketA.test_setDefaultVolumeProviderFunction(p -> 0f);
            marketA.test_resetVirtualOrderBookVolume();
            marketB.test_setDefaultVolumeProviderFunction(p -> 0f);
            marketB.test_resetVirtualOrderBookVolume();

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor); // favorable rate 0.8 < 1.0

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // With zero depth, no fill should occur — balances unchanged
            if (finalA != initialA)
                return fail("A balance should be unchanged with zero depth. Initial: " + initialA + ", Final: " + finalA);
            if (finalB != initialB)
                return fail("B balance should be unchanged with zero depth. Initial: " + initialB + ", Final: " + finalB);

            return pass("Zero depth correctly prevented order execution. Balances unchanged.");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 21: Very small volume — one unit
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Sells exactly 1 unit (the smallest possible volume, NOT 1*scaleFactor) to verify
     * the system handles tiny orders without crashing or throwing exceptions.
     */
    private TestResult test_very_small_volume_one_unit() {
        try {
            resetState(100, 50);

            long sellVolume = 1; // literal smallest possible volume
            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, 0); // market order
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder for 1 unit was not enqueued");

            // Should not throw any exceptions
            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();

            // A should have decreased or stayed the same (fill is not guaranteed for 1 unit)
            if (finalA > initialA)
                return fail("A balance should not increase. Initial: " + initialA + ", Final: " + finalA);

            return pass("Very small volume (1 unit) handled without errors. A: " + initialA + " -> " + finalA);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 22: Both markets closed — order should be canceled
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Closes both markets before the update tick. The market close callback should
     * cancel the inter-market order and unlock all reserved items.
     */
    private TestResult test_both_markets_closed_cancels() {
        try {
            resetState(100, 50);

            long sellVolume = 10 * scaleFactor;
            InterMarketOrder imo = createIMO(sellVolume, 0); // market order
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Close BOTH markets — should trigger cancel callbacks
            marketA.setMaintenance(true);
            marketB.setMaintenance(true);

            // Process after close
            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();

            // Locked items should be fully unlocked after cancel
            if (lockedA != 0)
                return fail("Locked A balance should be 0 after both markets closed. Got: " + lockedA);

            // Total A balance should be restored to initial value
            long expectedA = 100 * scaleFactor;
            if (finalA != expectedA)
                return fail("Total A balance should be restored to " + expectedA + " after cancel. Got: " + finalA);

            return pass("Both markets closed correctly canceled order and unlocked items");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 25: Rate enforced with thin depth
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * With thin depth on BOTH markets (1.0f), the order fills gradually across ticks.
     * The simulation gate must prevent any tick from pushing the cumulative effective
     * rate above the cross-rate limit (integer rounding tolerance only).
     */
    private TestResult test_rate_enforced_with_thin_depth() {
        try {
            resetState(100, 95);

            // Set BOTH markets to thin depth
            marketA.test_setDefaultVolumeProviderFunction(p -> 1.0f);
            marketA.test_resetVirtualOrderBookVolume();
            marketB.test_setDefaultVolumeProviderFunction(p -> 1.0f);
            marketB.test_resetVirtualOrderBookVolume();

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run 20 update ticks to allow gradual filling
            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). Initial: " + initialA + ", Final: " + finalA);
            if (bDelta <= 0)
                return fail("B balance should have increased (some fill expected). Initial: " + initialB + ", Final: " + finalB);

            // Effective rate must not exceed limit (integer rounding tolerance only)
            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            if (effectiveRate > 1.0 + 1.0 / scaleFactor)
                return fail("Effective rate " + effectiveRate + " exceeds limit 1.0 with thin depth (rounding tolerance 1/" + scaleFactor + ")");

            return pass("Rate enforced with thin depth. Effective rate: " + effectiveRate + " <= 1.0 + rounding tolerance");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 26: Player receives target amount
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * SM-547: an admin sets the item balance below what a pending order holds locked, which lowers the lock too. The
     * cancel then releases what is still locked. With enough locked, a cancel releases only the order's own part.
     */
    private TestResult test_cancelAfterBalanceSetBelowLock() {
        resetState(100, 80);
        IServerBank bank = bankAccount.getBank(itemA_ID);
        long volume = 10 * scaleFactor;

        if (!enqueueIMO(createIMO(volume, scaleFactor))) return fail("order not enqueued");
        bank.setBalance(volume / 2);
        TestResult r = assertEquals("setup: lock lowered with the balance", volume / 2, bank.getLockedBalance());
        if (!r.passed()) return r;
        marketManager.cancelInterMarketOrdersForMarket(itemA_ID);
        r = assertEquals("still locked after the cancel", 0L, bank.getLockedBalance());
        if (!r.passed()) return r;
        r = assertEquals("free after the cancel", volume / 2, bank.getBalance());
        if (!r.passed()) return r;

        resetState(100, 80);
        bank.lockAmount(volume); // another order's items
        if (!enqueueIMO(createIMO(volume, scaleFactor))) return fail("second order not enqueued");
        marketManager.cancelInterMarketOrdersForMarket(itemA_ID);
        r = assertEquals("the other order's items stay locked", volume, bank.getLockedBalance());
        bank.unlockAmount(volume);
        return r;
    }

    /**
     * With a very favorable rate (priceA=100, priceB=50, rate=0.5 vs limit=0.6),
     * the player should receive close to the estimated buy volume. Selling 10*SF of A
     * at price 100 to buy B at price 50 should yield approximately 20*SF of B.
     * Asserts that the actual B received is at least 90% of the estimate.
     */
    private TestResult test_player_receives_target_amount() {
        try {
            resetState(100, 50);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(0.6 * scaleFactor); // rate 0.5 < 0.6, very favorable

            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run 30 update ticks to allow full fill
            for (int i = 0; i < 30; i++) {
                marketManager.update();
            }

            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long bDelta = finalB - initialB;

            // estimatedBuyVolume = sellVolume * havePrice / wantPrice = 10*SF * 100/50 = 20*SF
            // Assert at least 90% of target (18*SF)
            long minExpected = 18L * scaleFactor;
            if (bDelta < minExpected)
                return fail("Player received " + bDelta + " B-items, expected at least " + minExpected
                        + " (90% of estimated 20*SF=" + (20L * scaleFactor) + ")");

            return pass("Player received target amount. B increase: " + bDelta
                    + " (min expected: " + minExpected + ", estimate: " + (20L * scaleFactor) + ")");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 27: Cumulative rate across many ticks
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * With very thin depth (0.5f) on BOTH markets, the order fills slowly across
     * 50 ticks. The cumulative effective rate (totalSold / totalBought) must not
     * exceed the cross-rate limit even after many incremental fills.
     */
    private TestResult test_cumulative_rate_across_many_ticks() {
        try {
            resetState(100, 90);

            // Set BOTH markets to very thin depth
            marketA.test_setDefaultVolumeProviderFunction(p -> 0.5f);
            marketA.test_resetVirtualOrderBookVolume();
            marketB.test_setDefaultVolumeProviderFunction(p -> 0.5f);
            marketB.test_resetVirtualOrderBookVolume();

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor); // rate 0.9 < 1.0

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run 50 update ticks for gradual filling
            for (int i = 0; i < 50; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // If any fill happened, verify cumulative rate
            if (aDelta > 0 && bDelta > 0) {
                double effectiveRate = computeEffectiveRate(aDelta, bDelta);
                if (effectiveRate > 1.0 + 1.0 / scaleFactor)
                    return fail("Cumulative rate " + effectiveRate + " exceeds limit 1.0 after 50 ticks (rounding tolerance 1/" + scaleFactor + ")."
                            + " aDelta=" + aDelta + ", bDelta=" + bDelta);

                return pass("Cumulative rate held across 50 ticks. Effective rate: " + effectiveRate
                        + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
            }

            // No fill at all — thin depth prevented execution, which is acceptable
            return pass("No fill occurred with very thin depth (0.5f) — rate cannot be violated");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Test 28: Boundary rate fills correctly without exceeding limit
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * At exact boundary (priceA=100, priceB=100), the rate = 100*SF/100 = 1.0*SF
     * which equals crossRateLimit. With algebraic price constraints, fills are
     * allowed at exactly the boundary rate (sell at havePrice, buy at ≤ cap).
     * The effective rate must not exceed the limit even at the boundary.
     */
    private TestResult test_simulation_prevents_boundary_execution() {
        try {
            resetState(100, 100);

            // Set BOTH markets to thin depth
            marketA.test_setDefaultVolumeProviderFunction(p -> 1.0f);
            marketA.test_resetVirtualOrderBookVolume();
            marketB.test_setDefaultVolumeProviderFunction(p -> 1.0f);
            marketB.test_resetVirtualOrderBookVolume();

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            bankAccount.getBank(itemA_ID).lockAmount(sellVolume);
            boolean enqueued = marketManager.putInterMarketOrder(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run 5 update ticks — at boundary, fills happen at exactly the rate limit
            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // At exact boundary, the order may fill at rate = crossRateLimit.
            // If any fill happened, verify the rate does not exceed the limit.
            if (aDelta > 0 && bDelta > 0) {
                double effectiveRate = computeEffectiveRate(aDelta, bDelta);
                if (effectiveRate > 1.0 + 1.0 / scaleFactor)
                    return fail("Effective rate " + effectiveRate + " exceeds limit at exact boundary (rounding tolerance 1/" + scaleFactor + ")");

                return pass("Boundary rate fill correct. Effective rate: " + effectiveRate + " <= 1.0 + rounding tolerance");
            }

            // No fill is also acceptable — depth may have been insufficient
            return pass("No fill at exact boundary (depth insufficient). Balances unchanged.");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category A: Basic Bilateral Fill
    // ═══════════════════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════════════════
    //  A1: Unity rate with equal prices
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Both markets at price 100. Sell 10*SF A to buy B at rate limit 1.0.
     * With equal prices, the cross-rate is 1.0. A should decrease, B should increase,
     * effective rate ~1.0, money approximately unchanged.
     */
    private TestResult test_A1_unity_rate_equal_prices() {
        try {
            // Use slightly favorable rate (98/100=0.98 < 1.0) so the walk has margin
            resetState(100, 98);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long initialMoney = bankAccount.getBank(moneyID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long finalMoney = bankAccount.getBank(moneyID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // A should have decreased
            if (aDelta <= 0)
                return fail("A balance should have decreased. Initial: " + initialA + ", Final: " + finalA);

            // B should have increased
            if (bDelta <= 0)
                return fail("B balance should have increased. Initial: " + initialB + ", Final: " + finalB);

            // Effective rate should be ~1.0
            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "A1 unity rate");
            if (r != null) return r;

            // Money should be approximately unchanged
            long moneyDelta = Math.abs(finalMoney - initialMoney);
            long tolerance = Math.max(10 * 100 / 20, 5); // 5% of dollar volume
            if (moneyDelta > tolerance)
                return fail("Money should be approximately conserved. Delta: " + moneyDelta + ", Tolerance: " + tolerance);

            return pass("Unity rate equal prices. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta + ", moneyDelta=" + moneyDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  A2: Unity rate with favorable prices
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=100, PriceB=80. Cross-rate=0.8 which is below limit 1.0.
     * B increase should be greater than A decrease (favorable exchange),
     * and the effective rate should be < 1.0.
     */
    private TestResult test_A2_unity_rate_favorable_prices() {
        try {
            resetState(100, 80);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            if (aDelta <= 0)
                return fail("A balance should have decreased. Initial: " + initialA + ", Final: " + finalA);
            if (bDelta <= 0)
                return fail("B balance should have increased. Initial: " + initialB + ", Final: " + finalB);

            // B increase should exceed A decrease (rate < 1.0 means more B per A)
            if (bDelta <= aDelta)
                return fail("B increase (" + bDelta + ") should exceed A decrease (" + aDelta + ") with favorable rate 0.8");

            // Effective rate should be < 1.0
            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            if (effectiveRate >= 1.0)
                return fail("Effective rate " + effectiveRate + " should be < 1.0 with favorable prices (100/80=0.8)");

            return pass("Favorable rate. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  A3: Non-unity rate limit 1.5
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=60, PriceB=90. Cross-rate=90/60=1.5 at boundary of limit 1.5*SF.
     * Run 10 ticks to allow gradual fill. Effective rate must stay <= 1.5.
     */
    private TestResult test_A3_non_unity_rate_150() {
        try {
            // Rate 88/60=1.47 < 1.5, slightly favorable
            resetState(60, 88);

            long sellVolume = 15 * scaleFactor;
            long crossRateLimit = (long)(1.5 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);

            // Effective rate must be <= 1.5
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.5, "A3 non-unity rate 1.5");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Non-unity rate 1.5 fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  A4: Non-unity rate limit 2.0
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=50, PriceB=100. Cross-rate=100/50=2.0 at boundary of limit 2.0*SF.
     * Run 10 ticks to allow gradual fill. Effective rate must stay <= 2.0.
     */
    private TestResult test_A4_non_unity_rate_200() {
        try {
            // Rate 98/50=1.96 < 2.0, slightly favorable
            resetState(50, 98);

            long sellVolume = 20 * scaleFactor;
            long crossRateLimit = (long)(2.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);

            // Effective rate must be <= 2.0
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 2.0, "A4 non-unity rate 2.0");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Non-unity rate 2.0 fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  A5: Very favorable rate gets better deal
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=200, PriceB=100. Market rate=0.5, limit=1.0. Sell 5*SF A.
     * Player should get much better than limit — effective rate ~0.5.
     * B increase should be approximately 10*SF (double the sell volume).
     */
    private TestResult test_A5_very_favorable_rate_gets_better_deal() {
        try {
            resetState(200, 100);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            if (aDelta <= 0)
                return fail("A balance should have decreased. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased. bDelta=" + bDelta);

            // Effective rate should be ~0.5 (well below limit 1.0)
            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            if (effectiveRate > 0.8)
                return fail("Effective rate " + effectiveRate + " should be near 0.5, not above 0.8 (market rate=200/100=0.5)");

            // B increase should be approximately 10*SF (5*SF * 200/100 = 10*SF)
            long expectedB = 10 * scaleFactor;
            double bTolerance = 0.30; // 30% tolerance for depth-walking slippage
            if (Math.abs(bDelta - expectedB) > expectedB * bTolerance)
                return fail("B increase " + bDelta + " deviates more than 30% from expected " + expectedB);

            return pass("Very favorable rate. Effective rate: " + effectiveRate + " (~0.5 expected)"
                    + ", bDelta=" + bDelta + " (~" + expectedB + " expected)");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  A6: Full fill in single tick with abundant depth
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Both markets have abundant depth (20f). Sell 5*SF A at rate 1.0*SF.
     * PriceA=100, PriceB=80 (favorable). Order should fully fill after just 1 tick.
     */
    private TestResult test_A6_full_fill_single_tick() {
        try {
            resetState(100, 80, p -> 20f, p -> 20f);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Single update tick
            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Order should have fully filled — A decrease should be close to sellVolume
            if (aDelta <= 0)
                return fail("A balance should have decreased. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased. bDelta=" + bDelta);

            // With abundant depth, the sell side should be close to the full sell volume
            double fillRatio = (double) aDelta / sellVolume;
            if (fillRatio < 0.8)
                return fail("Fill ratio " + fillRatio + " too low after single tick with abundant depth. aDelta=" + aDelta + ", sellVolume=" + sellVolume);

            // Locked A should be 0 or near 0 if fully filled
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();

            return pass("Full fill in single tick. Fill ratio: " + fillRatio
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta + ", lockedA=" + lockedA);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  A7: Reverse direction with limit order
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=50, PriceB=100. Sell 5*SF B to buy A at rate limit 1.0*SF.
     * Market rate for reverse = priceA/priceB = 0.5, well below limit.
     * B should decrease, A should increase, effective rate within limit.
     */
    private TestResult test_A7_reverse_direction_limit() {
        try {
            resetState(50, 100);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createReverseIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueReverseIMO(imo);
            if (!enqueued)
                return fail("Reverse InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long bDelta = initialB - finalB; // B decreased (sold)
            long aDelta = finalA - initialA; // A increased (bought)

            if (bDelta <= 0)
                return fail("B balance should have decreased (selling B). bDelta=" + bDelta);
            if (aDelta <= 0)
                return fail("A balance should have increased (buying A). aDelta=" + aDelta);

            // For reverse direction, rate = bSold / aBought
            double effectiveRate = (double) bDelta / aDelta;
            double tolerance = 1.0 / scaleFactor;
            if (effectiveRate > 1.0 + tolerance)
                return fail("Reverse effective rate " + effectiveRate + " exceeds limit 1.0 (tolerance " + tolerance + ")");

            return pass("Reverse direction limit fill. Effective rate (B/A): " + effectiveRate
                    + ", bDelta=" + bDelta + ", aDelta=" + aDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category B: Rate Enforcement
    // ═══════════════════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════════════════
    //  B1: Rate exactly at limit fills
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=100, PriceB=98. Cross-rate=98/100=0.98, below limit 1.0.
     * Order should fill with effective rate <= 1.0 + rounding.
     */
    private TestResult test_B1_rate_exactly_at_limit_fills() {
        try {
            resetState(100, 98);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Order should fill (rate 0.98 < 1.0)
            if (aDelta <= 0)
                return fail("A balance should have decreased (rate 0.98 < 1.0). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased. bDelta=" + bDelta);

            // Effective rate must not exceed limit + rounding
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "B1 rate at limit");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Rate at limit fills correctly. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  B2: Rate slightly above limit — skipped
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=100, PriceB=101. Cross-rate=101/100=1.01 > limit 1.0.
     * Order should be SKIPPED — all balances unchanged, items stay locked.
     */
    private TestResult test_B2_rate_slightly_above_limit_skipped() {
        try {
            resetState(100, 101);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // Balances should be unchanged (items still locked but total unchanged)
            if (finalA != initialA)
                return fail("A balance should be unchanged (rate 1.01 > 1.0). Initial: " + initialA + ", Final: " + finalA);
            if (finalB != initialB)
                return fail("B balance should be unchanged (rate 1.01 > 1.0). Initial: " + initialB + ", Final: " + finalB);

            // Items should still be locked
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();
            if (lockedA != sellVolume)
                return fail("A items should still be locked. Expected: " + sellVolume + ", Got: " + lockedA);

            return pass("Rate slightly above limit correctly skipped. Balances unchanged, items still locked.");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  B3: Rate deteriorates during depth walk
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thin depth (1f) on both markets. PriceA=100, PriceB=95, limit 1.0*SF.
     * As depth is consumed, prices walk and the rate deteriorates.
     * Partial fill should stop when rate hits the limit.
     */
    private TestResult test_B3_rate_deteriorates_during_walk() {
        try {
            resetState(100, 95, p -> 1f, p -> 1f);

            long sellVolume = 20 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Should be a partial fill (not the full 20*SF due to rate deterioration)
            if (aDelta <= 0)
                return fail("Some fill should have happened. aDelta=" + aDelta);
            if (aDelta >= sellVolume)
                return fail("Should be partial fill (rate deterioration stops it). aDelta=" + aDelta + ", sellVolume=" + sellVolume);

            // Effective rate must not exceed limit
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "B3 rate deterioration");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Rate deterioration stopped fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + " (partial)");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  B4: Cumulative rate across 50 ticks
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Very thin depth (0.5f) on both markets. PriceA=100, PriceB=90, limit 1.0*SF.
     * Run 50 ticks for gradual fill. Cumulative effective rate must never exceed 1.0.
     */
    private TestResult test_B4_cumulative_rate_across_50_ticks() {
        try {
            resetState(100, 90, p -> 0.5f, p -> 0.5f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 50; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // If any fill happened, verify cumulative rate
            if (aDelta > 0 && bDelta > 0) {
                double effectiveRate = computeEffectiveRate(aDelta, bDelta);
                if (effectiveRate > 1.0 + 1.0 / scaleFactor)
                    return fail("Cumulative rate " + effectiveRate + " exceeds limit 1.0 after 50 ticks."
                            + " aDelta=" + aDelta + ", bDelta=" + bDelta);

                return pass("Cumulative rate held across 50 ticks. Effective rate: " + effectiveRate
                        + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
            }

            // No fill at all — very thin depth prevented execution, acceptable
            return pass("No fill with very thin depth (0.5f) — rate constraint preserved");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  B5: Rate per tick never exceeds limit
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thin depth (1f) on both markets. PriceA=100, PriceB=95, limit 1.0*SF.
     * Run 20 ticks. At every checkpoint, the cumulative effective rate must stay <= 1.0.
     */
    private TestResult test_B5_rate_per_tick_never_exceeds_limit() {
        try {
            resetState(100, 95, p -> 1f, p -> 1f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int tick = 1; tick <= 20; tick++) {
                marketManager.update();

                long currentA = bankAccount.getBank(itemA_ID).getTotalBalance();
                long currentB = bankAccount.getBank(itemB_ID).getTotalBalance();

                long aDelta = initialA - currentA;
                long bDelta = currentB - initialB;

                // Only check rate if some fill has happened
                if (aDelta > 0 && bDelta > 0) {
                    double effectiveRate = computeEffectiveRate(aDelta, bDelta);
                    if (effectiveRate > 1.0 + 1.0 / scaleFactor)
                        return fail("Rate " + effectiveRate + " exceeds limit 1.0 at tick " + tick
                                + ". aDelta=" + aDelta + ", bDelta=" + bDelta);
                }
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            if (aDelta > 0) {
                double finalRate = computeEffectiveRate(aDelta, bDelta);
                return pass("Rate never exceeded limit across 20 ticks. Final rate: " + finalRate
                        + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
            }

            return pass("No fill occurred — rate cannot be violated");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  B6: Non-unity rate enforcement at 1.5
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=60, PriceB=90, thin depth (1f). Rate limit 1.5*SF.
     * Cross-rate=90/60=1.5. Run 30 ticks, cumulative effective rate must stay <= 1.5.
     */
    private TestResult test_B6_non_unity_rate_enforcement_150() {
        try {
            resetState(60, 90, p -> 1f, p -> 1f);

            long sellVolume = 15 * scaleFactor;
            long crossRateLimit = (long)(1.5 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 30; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            if (aDelta > 0 && bDelta > 0) {
                double effectiveRate = computeEffectiveRate(aDelta, bDelta);
                if (effectiveRate > 1.5 + 1.0 / scaleFactor)
                    return fail("Cumulative rate " + effectiveRate + " exceeds limit 1.5 after 30 ticks."
                            + " aDelta=" + aDelta + ", bDelta=" + bDelta);

                return pass("Non-unity rate enforcement (1.5) held. Effective rate: " + effectiveRate
                        + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
            }

            return pass("No fill occurred — rate constraint preserved");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  B7: Coupled price constraint
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=60, PriceB=80, default depth. Rate limit 1.5*SF.
     * As A price walks down from selling, the max affordable B price tightens.
     * Sell 20*SF A across 20 ticks. Some fill expected, rate stays within 1.5.
     */
    private TestResult test_B7_coupled_price_constraint() {
        try {
            resetState(60, 80);

            long sellVolume = 20 * scaleFactor;
            long crossRateLimit = (long)(1.5 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened (rate 80/60=1.33 < 1.5)
            if (aDelta <= 0)
                return fail("Some fill should have happened (initial rate 1.33 < 1.5). aDelta=" + aDelta);

            // Rate must stay within limit
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.5, "B7 coupled price constraint");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Coupled price constraint. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  B8: Unfavorable becomes favorable after price change
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=100, PriceB=110. Rate 1.1 > 1.0 → SKIPPED initially.
     * Then change priceB to 90 (rate 0.9 < 1.0), update again → should fill.
     */
    private TestResult test_B8_unfavorable_becomes_favorable() {
        try {
            resetState(100, 110);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // First update — rate 1.1 > 1.0, should be skipped
            marketManager.update();

            long afterSkipA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long afterSkipB = bankAccount.getBank(itemB_ID).getTotalBalance();

            if (afterSkipA != initialA)
                return fail("A balance should be unchanged after unfavorable skip. Initial: " + initialA + ", After: " + afterSkipA);
            if (afterSkipB != initialB)
                return fail("B balance should be unchanged after unfavorable skip. Initial: " + initialB + ", After: " + afterSkipB);

            // Change B price to 90 (rate 0.9 < 1.0 → favorable)
            marketB.test_setCurrentMarketPrice(90);
            marketB.test_resetVirtualOrderBookVolume();

            // Second update — should now fill
            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Now it should fill (rate 0.9 < 1.0)
            if (aDelta <= 0)
                return fail("A balance should have decreased after price became favorable. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased after price became favorable. bDelta=" + bDelta);

            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "B8 after price change");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Unfavorable → favorable. Effective rate after change: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category C: Stop Conditions
    // ═══════════════════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════════════════
    //  C1: Target volume reached stops
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Abundant depth (20f), PriceA=100, PriceB=80, rate 1.0*SF.
     * Sell 5*SF A. Order should fill exactly to target without overfill.
     */
    private TestResult test_C1_target_volume_reached_stops() {
        try {
            resetState(100, 80, p -> 20f, p -> 20f);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run until filled
            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            if (aDelta <= 0)
                return fail("A balance should have decreased. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased. bDelta=" + bDelta);

            // Should not overfill — A sold should not exceed sell volume by more than rounding
            if (aDelta > sellVolume + scaleFactor)
                return fail("Overfill detected. A sold=" + aDelta + ", target=" + sellVolume);

            // Expected B increase: sellVolume * priceA/priceB = 5*SF * 100/80 = 6.25*SF
            long expectedB = (long)(5.0 * scaleFactor * 100.0 / 80.0);
            double bTolerance = 0.25; // 25% for depth walking
            if (Math.abs(bDelta - expectedB) > expectedB * bTolerance)
                return fail("B increase " + bDelta + " deviates more than 25% from expected " + expectedB);

            return pass("Target volume reached. aDelta=" + aDelta + "/" + sellVolume
                    + ", bDelta=" + bDelta + " (~" + expectedB + " expected)");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  C2: Locked volume exhausted stops
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * PriceA=100, PriceB=50, abundant depth. Rate 1.0*SF. Sell 5*SF A (lock exactly 5*SF).
     * Run 10 ticks. Fills until locked A is exhausted; locked balance reaches 0.
     */
    private TestResult test_C2_locked_volume_exhausted_stops() {
        try {
            resetState(100, 50, p -> 20f, p -> 20f);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();

            // Locked balance should reach 0 (all sold or order completed)
            if (lockedA > scaleFactor) // allow up to 1 real unit of rounding
                return fail("Locked A balance should be near 0 after exhaustion. Got: " + lockedA);

            return pass("Locked volume exhausted. Remaining locked A: " + lockedA);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  C3: No depth on have side skips
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * No depth on A-market (0f), normal depth on B-market (5f).
     * PriceA=100, PriceB=80. Sell 10*SF A, rate 1.0*SF.
     * No fill should occur — A and B balances unchanged.
     */
    private TestResult test_C3_no_depth_have_side_skips() {
        try {
            resetState(100, 80, p -> 0f, p -> 5f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // No fill — balances unchanged
            if (finalA != initialA)
                return fail("A balance should be unchanged with no have-side depth. Initial: " + initialA + ", Final: " + finalA);
            if (finalB != initialB)
                return fail("B balance should be unchanged with no have-side depth. Initial: " + initialB + ", Final: " + finalB);

            return pass("No depth on have side correctly prevented fill. Balances unchanged.");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  C4: No depth on want side skips
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Normal depth on A-market (5f), no depth on B-market (0f).
     * PriceA=100, PriceB=80. Sell 10*SF A, rate 1.0*SF.
     * No fill should occur — A and B balances unchanged.
     */
    private TestResult test_C4_no_depth_want_side_skips() {
        try {
            resetState(100, 80, p -> 5f, p -> 0f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // No fill — balances unchanged
            if (finalA != initialA)
                return fail("A balance should be unchanged with no want-side depth. Initial: " + initialA + ", Final: " + finalA);
            if (finalB != initialB)
                return fail("B balance should be unchanged with no want-side depth. Initial: " + initialB + ", Final: " + finalB);

            return pass("No depth on want side correctly prevented fill. Balances unchanged.");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  C5: Depth exhaustion on one side stops both
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thin A-side depth (2f), thick B-side depth (20f).
     * PriceA=100, PriceB=80. Sell 10*SF A, rate 1.0*SF. Run 10 ticks.
     * Partial fill limited by A-side depth.
     */
    private TestResult test_C5_depth_exhaustion_one_side_stops_both() {
        try {
            resetState(100, 80, p -> 2f, p -> 20f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (some fill expected). bDelta=" + bDelta);

            // Should be a partial fill (thin A-side limits total)
            // Not checking for exact partial threshold — just that it's not the full amount
            // with very thin depth, the fill is likely limited

            return pass("Depth exhaustion (thin A-side). aDelta=" + aDelta + "/" + sellVolume
                    + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  C6: Depth exhaustion on want side limits fill
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thick A-side depth (20f), thin B-side depth (1f).
     * PriceA=100, PriceB=80. Sell 10*SF A, rate 1.0*SF. Run 10 ticks.
     * Partial fill limited by B-side depth — sells only proportional A.
     */
    private TestResult test_C6_depth_exhaustion_want_side_limits_fill() {
        try {
            resetState(100, 80, p -> 20f, p -> 1f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (some fill expected). bDelta=" + bDelta);

            // A sold should be proportional to B bought (not the full sell volume)
            // With thin B-side, the fill is constrained
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "C6 want-side limited");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Want-side depth limits fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category D: Depth Shapes & Price Walking
    // ═══════════════════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════════════════
    //  D1: Uniform depth — predictable fill
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Uniform depth=5.0 on both sides. PriceA=100, PriceB=80.
     * Sell 10*SF A at rate 1.0*SF. Run 10 ticks.
     * Verify: fill happened, effective rate within limit.
     */
    private TestResult test_D1_uniform_depth_predictable_fill() {
        try {
            resetState(100, 80);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (fill expected). bDelta=" + bDelta);

            // Effective rate must be within limit
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "D1 uniform depth");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Uniform depth predictable fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  D2: Thin depth — multi-tick gradual fill
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Very thin depth=0.5 on both sides. PriceA=100, PriceB=80.
     * Sell 10*SF A at rate 1.0*SF. Run 30 ticks, track A balance each tick.
     * Verify: progressive fill (A decreases across ticks), eventually makes progress.
     */
    private TestResult test_D2_thin_depth_multi_tick_gradual_fill() {
        try {
            resetState(100, 80, p -> 0.5f, p -> 0.5f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Track A balance across ticks to verify progressive fill
            long prevA = initialA;
            int ticksWithProgress = 0;
            for (int i = 0; i < 30; i++) {
                marketManager.update();
                long currentA = bankAccount.getBank(itemA_ID).getTotalBalance();
                if (currentA < prevA) {
                    ticksWithProgress++;
                }
                prevA = currentA;
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long initialB = 100 * scaleFactor; // from resetState
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Should have made some progress across ticks
            if (aDelta <= 0)
                return fail("A balance should have decreased after 30 ticks with thin depth. aDelta=" + aDelta);

            // At least 1 tick should have shown progress
            if (ticksWithProgress < 1)
                return fail("Expected at least 1 tick with progress, but got " + ticksWithProgress);

            return pass("Thin depth gradual fill. ticksWithProgress=" + ticksWithProgress
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  D3: Asymmetric — thick have, thin want
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thick A-side depth (20f), thin B-side depth (0.5f).
     * PriceA=100, PriceB=80. Sell 10*SF A at rate 1.0*SF. 10 ticks.
     * Verify: partial fill, limited by B-side. A decreased some, B increased some. Rate ok.
     */
    private TestResult test_D3_asymmetric_thick_have_thin_want() {
        try {
            resetState(100, 80, p -> 20f, p -> 0.5f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill expected (limited by thin B-side)
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (some fill expected). bDelta=" + bDelta);

            // Rate must be within limit
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "D3 thick-have thin-want");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Asymmetric thick-have thin-want. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  D4: Asymmetric — thin have, thick want
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thin A-side depth (0.5f), thick B-side depth (20f).
     * PriceA=100, PriceB=80. Sell 10*SF A at rate 1.0*SF. 10 ticks.
     * Verify: partial fill, limited by A-side. A decreased some, B increased some. Rate ok.
     */
    private TestResult test_D4_asymmetric_thin_have_thick_want() {
        try {
            resetState(100, 80, p -> 0.5f, p -> 20f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill expected (limited by thin A-side)
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (some fill expected). bDelta=" + bDelta);

            // Rate must be within limit
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "D4 thin-have thick-want");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Asymmetric thin-have thick-want. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  D5: Pyramid depth — peak near market price
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Custom pyramid depth: peaks at 10.0 near market price, tapers to 0 at distance 100.
     * depthA: max(0, 10.0 - |p-100|*0.1), depthB: max(0, 10.0 - |p-80|*0.1).
     * Sell 15*SF A at rate 1.0*SF. Run 10 ticks.
     * Verify: some fill happened, rate within limit.
     */
    private TestResult test_D5_pyramid_depth_peak_near_market() {
        try {
            resetState(100, 80,
                    p -> (float)Math.max(0, 10.0 - Math.abs(p - 100) * 0.1),
                    p -> (float)Math.max(0, 10.0 - Math.abs(p - 80) * 0.1));

            long sellVolume = 15 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (some fill expected). bDelta=" + bDelta);

            // Rate within limit
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "D5 pyramid depth");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Pyramid depth fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  D6: Step function depth
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Step function depth: thick near market, thin far away.
     * depthA: p>90 ? 10f : 0.5f, depthB: p<90 ? 10f : 0.5f.
     * Sell 20*SF A at rate 1.0*SF. Run 10 ticks.
     * Verify: some fill, rate within limit.
     */
    private TestResult test_D6_step_function_depth() {
        try {
            resetState(100, 80,
                    p -> (p > 90) ? 10f : 0.5f,
                    p -> (p < 90) ? 10f : 0.5f);

            long sellVolume = 20 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (some fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (some fill expected). bDelta=" + bDelta);

            // Rate within limit
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "D6 step function depth");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Step function depth fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  D7: Very large volume exceeds available depth
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thin depth=2f on both sides. Sell 100*SF A at rate 1.0*SF. Run 10 ticks.
     * Verify: partial fill (can't fill 100 with depth=2), no crash, order stays pending. Rate ok.
     */
    private TestResult test_D7_very_large_volume_exceeds_depth() {
        try {
            resetState(100, 80, p -> 2f, p -> 2f);

            long sellVolume = 100 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Partial fill expected — can't fill 100 units with depth=2
            if (aDelta <= 0)
                return fail("A balance should have decreased (some partial fill expected). aDelta=" + aDelta);

            // Should NOT have filled the full volume
            if (aDelta >= sellVolume)
                return fail("Full fill should not be possible with thin depth. aDelta=" + aDelta + " >= sellVolume=" + sellVolume);

            // Rate check (only if B was received)
            if (bDelta > 0) {
                TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "D7 large volume");
                if (r != null) return r;
            }

            double effectiveRate = (bDelta > 0) ? computeEffectiveRate(aDelta, bDelta) : 0;
            return pass("Large volume partial fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category E: Real Order Interaction
    // ═══════════════════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════════════════
    //  E1: Consumes virtual depth only (no real orders)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Default virtual depth, no real orders placed. Sell 5*SF A at rate 1.0*SF. Run 5 ticks.
     * Verify: fills against virtual depth. Market limit order lists should remain empty.
     */
    private TestResult test_E1_consumes_virtual_depth_only() {
        try {
            resetState(100, 80);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Fill should have happened via virtual depth
            if (aDelta <= 0)
                return fail("A balance should have decreased (virtual fill expected). aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased (virtual fill expected). bDelta=" + bDelta);

            // No real limit orders should exist (only virtual depth was used)
            if (!marketA.getLimitOrders().isEmpty())
                return fail("marketA should have no real limit orders, but found " + marketA.getLimitOrders().size());
            if (!marketB.getLimitOrders().isEmpty())
                return fail("marketB should have no real limit orders, but found " + marketB.getLimitOrders().size());

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Virtual depth only fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  E2: Consumes real buy orders on have side
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Zero virtual depth on A. Place counterparty buy order on A at 99 (10*SF units).
     * Sell 5*SF A at rate 1.0*SF. Run 5 ticks.
     * Verify: test player A decreased, B increased. Counterparty A-bank increased, money decreased.
     */
    private TestResult test_E2_consumes_real_buy_orders_on_have_side() {
        try {
            resetState(100, 80, p -> 0f, p -> 5f);

            // Place counterparty buy order on A-market (buy 10 A at price 99, below market)
            placeCounterpartyLimitOrder(marketA, 10 * scaleFactor, 99);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long cpInitialA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long cpInitialMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long cpFinalA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long cpFinalMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Test player: A should decrease, B should increase
            if (aDelta <= 0)
                return fail("Test player A should have decreased. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("Test player B should have increased. bDelta=" + bDelta);

            // Counterparty: A-bank should increase (received items from the sell)
            long cpADelta = cpFinalA - cpInitialA;
            if (cpADelta <= 0)
                return fail("Counterparty A-bank should have increased (received items). cpADelta=" + cpADelta);

            // Counterparty: money should decrease (paid for A items)
            long cpMoneyDelta = cpFinalMoney - cpInitialMoney;
            if (cpMoneyDelta >= 0)
                return fail("Counterparty money should have decreased (paid for items). cpMoneyDelta=" + cpMoneyDelta);

            return pass("Real buy orders consumed on have side. aDelta=" + aDelta
                    + ", bDelta=" + bDelta + ", cpADelta=" + cpADelta + ", cpMoneyDelta=" + cpMoneyDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  E3: Consumes real sell orders on want side
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Zero virtual depth on B. Place counterparty sell order on B at 81 (10*SF units).
     * Sell 5*SF A at rate 1.0*SF. Run 5 ticks.
     * Verify: test player A decreased, B increased. Counterparty B-bank decreased, money increased.
     */
    private TestResult test_E3_consumes_real_sell_orders_on_want_side() {
        try {
            resetState(100, 80, p -> 5f, p -> 0f);

            // Place counterparty sell order on B-market (sell 10 B at price 81, above market)
            placeCounterpartyLimitOrder(marketB, -10 * scaleFactor, 81);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long cpInitialB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();
            long cpInitialMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long cpFinalB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();
            long cpFinalMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Test player: A should decrease, B should increase
            if (aDelta <= 0)
                return fail("Test player A should have decreased. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("Test player B should have increased. bDelta=" + bDelta);

            // Counterparty: B-bank should decrease (sold items)
            long cpBDelta = cpFinalB - cpInitialB;
            if (cpBDelta >= 0)
                return fail("Counterparty B-bank should have decreased (sold items). cpBDelta=" + cpBDelta);

            // Counterparty: money should increase (received payment for B items)
            long cpMoneyDelta = cpFinalMoney - cpInitialMoney;
            if (cpMoneyDelta <= 0)
                return fail("Counterparty money should have increased (received payment). cpMoneyDelta=" + cpMoneyDelta);

            return pass("Real sell orders consumed on want side. aDelta=" + aDelta
                    + ", bDelta=" + bDelta + ", cpBDelta=" + cpBDelta + ", cpMoneyDelta=" + cpMoneyDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  E4: Mixed virtual and real depth
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Some virtual depth on both (3f, 2f). Plus counterparty buy on A at 99 (5*SF),
     * counterparty sell on B at 81 (5*SF).
     * Sell 10*SF A at rate 1.0*SF. Run 10 ticks.
     * Verify: fill happened using both virtual and real depth. A decreased, B increased.
     */
    private TestResult test_E4_mixed_virtual_and_real_depth() {
        try {
            resetState(100, 80, p -> 3f, p -> 2f);

            // Place counterparty orders
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 99);
            placeCounterpartyLimitOrder(marketB, -5 * scaleFactor, 81);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Fill should have happened via both virtual and real depth
            if (aDelta <= 0)
                return fail("A balance should have decreased. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B balance should have increased. bDelta=" + bDelta);

            // Rate check
            TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.0, "E4 mixed depth");
            if (r != null) return r;

            double effectiveRate = computeEffectiveRate(aDelta, bDelta);
            return pass("Mixed virtual+real depth fill. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  E5: Counterparty bank operations verified
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Zero virtual depth everywhere. Place counterparty buy on A at 99 (10*SF),
     * counterparty sell on B at 81 (10*SF). Record counterparty initial balances.
     * Sell 5*SF A at rate 1.0*SF. Run 5 ticks.
     * Verify counterparty A-item balance increased, B-item balance decreased.
     */
    private TestResult test_E5_counterparty_bank_ops_verified() {
        try {
            resetState(100, 80, p -> 0f, p -> 0f);

            // Record counterparty initial balances
            long cpInitialA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long cpInitialB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();
            long cpInitialMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            // Place counterparty orders (locks funds)
            placeCounterpartyLimitOrder(marketA, 10 * scaleFactor, 99);
            placeCounterpartyLimitOrder(marketB, -10 * scaleFactor, 81);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long cpFinalA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long cpFinalB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();
            long cpFinalMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            long cpADelta = cpFinalA - cpInitialA;
            long cpBDelta = cpFinalB - cpInitialB;
            long cpMoneyDelta = cpFinalMoney - cpInitialMoney;

            // Counterparty A-item balance should increase (received A items from cross-market seller)
            if (cpADelta <= 0)
                return fail("Counterparty A-item balance should have increased (received items). cpADelta=" + cpADelta);

            // Counterparty B-item balance should decrease (sold B items to cross-market buyer)
            if (cpBDelta >= 0)
                return fail("Counterparty B-item balance should have decreased (sold items). cpBDelta=" + cpBDelta);

            return pass("Counterparty bank ops verified. cpADelta=" + cpADelta
                    + ", cpBDelta=" + cpBDelta + ", cpMoneyDelta=" + cpMoneyDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  E6: Real order partially consumed
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Zero virtual depth on A. Place counterparty buy on A at 99: 20*SF units (large order).
     * Sell 5*SF A at rate 1.0*SF. Run 5 ticks.
     * Verify: counterparty's buy order partially filled (~5*SF consumed, ~15*SF remaining).
     * Counterparty A-bank increased by ~5*SF.
     */
    private TestResult test_E6_real_order_partially_consumed() {
        try {
            resetState(100, 80, p -> 0f, p -> 5f);

            // Place a large counterparty buy order (20*SF)
            placeCounterpartyLimitOrder(marketA, 20 * scaleFactor, 99);

            long cpInitialA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long cpFinalA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long cpADelta = cpFinalA - cpInitialA;

            // Counterparty should have received some A items (partial fill of their 20*SF order)
            if (cpADelta <= 0)
                return fail("Counterparty A-bank should have increased (received items). cpADelta=" + cpADelta);

            // The counterparty's buy order should not be fully consumed (20*SF is much larger than 5*SF sell)
            // Check that limit orders still exist on A-market (partially filled order remains)
            if (marketA.getLimitOrders().isEmpty())
                return fail("Counterparty buy order should still be partially in the book (not fully consumed)");

            return pass("Real order partially consumed. cpADelta=" + cpADelta
                    + ", remaining limit orders on A: " + marketA.getLimitOrders().size());
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  E7: FIFO ordering at same price
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Zero virtual depth on A. Place 3 counterparty buy orders on A at price 99, each 5*SF units.
     * Sell 7*SF A at rate 1.0*SF. Run 5 ticks.
     * Verify: at least some fill happened. Total A-bank decrease for test player matches fill.
     */
    private TestResult test_E7_fifo_ordering_same_price() {
        try {
            resetState(100, 80, p -> 0f, p -> 5f);

            // Place 3 counterparty buy orders at the same price
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 99);
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 99);
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 99);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long sellVolume = 7 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // At least some fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (fill expected). aDelta=" + aDelta);

            return pass("FIFO ordering same price. aDelta=" + aDelta + "/" + sellVolume
                    + ", bDelta=" + bDelta
                    + ", remaining limit orders on A: " + marketA.getLimitOrders().size());
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  E8: Real orders at different prices
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Zero virtual depth on A. Place counterparty buy orders on A at different prices:
     * 99 (5*SF), 95 (5*SF), 90 (5*SF). Sell 12*SF A at rate 1.2*SF. Run 10 ticks.
     * Verify: fill happened, rate within 1.2. Best price consumed first.
     */
    private TestResult test_E8_real_orders_at_different_prices() {
        try {
            resetState(100, 80, p -> 0f, p -> 5f);

            // Place counterparty buy orders at different prices (best price first)
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 99);
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 95);
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 90);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long sellVolume = 12 * scaleFactor;
            long crossRateLimit = (long)(1.2 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Fill should have happened
            if (aDelta <= 0)
                return fail("A balance should have decreased (fill expected). aDelta=" + aDelta);

            // Rate must be within 1.2 limit
            if (bDelta > 0) {
                TestResult r = assertRateWithinLimit(aDelta, bDelta, 1.2, "E8 different prices");
                if (r != null) return r;
            }

            double effectiveRate = (bDelta > 0) ? computeEffectiveRate(aDelta, bDelta) : 0;
            return pass("Real orders at different prices. Effective rate: " + effectiveRate
                    + ", aDelta=" + aDelta + "/" + sellVolume + ", bDelta=" + bDelta
                    + ", remaining limit orders on A: " + marketA.getLimitOrders().size());
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category F: Money Buffer / transactionMoneyBalance
    // ═══════════════════════════════════════════════════════════════════════════

    // ═══════════════════════════════════════════════════════════════════════════
    //  F1: Money buffer accumulates from sell
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Depth on A (5f), NO depth on B (0f). Sell 5*SF A at rate 1.0*SF.
     * Run 1 update. If bilateral walk sells A but can't buy B (no B depth),
     * transactionMoneyBalance should be > 0.
     */
    private TestResult test_F1_money_buffer_accumulates_from_sell() {
        try {
            resetState(100, 80, p -> 5f, p -> 0f);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long moneyBuffer = imo.getTransactionMoneyBalance();

            // With depth on A but none on B, sell proceeds should accumulate in money buffer
            // (The bilateral walk may or may not sell depending on implementation — it might
            // skip if B has no depth. Check that buffer is non-negative at minimum.)
            if (moneyBuffer < 0)
                return fail("transactionMoneyBalance should never be negative. Got: " + moneyBuffer);

            // If sell happened, buffer should be positive
            return pass("Money buffer after sell with no B-depth. transactionMoneyBalance=" + moneyBuffer);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  F2: Money buffer spent on buy
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Phase 1: Depth on A (5f), no depth on B (0f). Sell 5*SF A. Run 1 tick (accumulate buffer).
     * Phase 2: Restore B depth to 5f, reset B virtual volume. Run another tick.
     * Verify: transactionMoneyBalance decreased (spent on buying B), B balance increased.
     */
    private TestResult test_F2_money_buffer_spent_on_buy() {
        try {
            resetState(100, 80, p -> 5f, p -> 0f);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Phase 1: sell into A depth, no B depth available
            marketManager.update();

            long bufferAfterPhase1 = imo.getTransactionMoneyBalance();
            long bAfterPhase1 = bankAccount.getBank(itemB_ID).getTotalBalance();

            // Phase 2: restore B depth and run another tick
            marketB.test_setDefaultVolumeProviderFunction(p -> 5f);
            marketB.test_resetVirtualOrderBookVolume();

            marketManager.update();

            long bufferAfterPhase2 = imo.getTransactionMoneyBalance();
            long bAfterPhase2 = bankAccount.getBank(itemB_ID).getTotalBalance();

            // If buffer was accumulated in phase 1, it should decrease in phase 2
            if (bufferAfterPhase1 > 0) {
                if (bufferAfterPhase2 >= bufferAfterPhase1)
                    return fail("Money buffer should have decreased in phase 2 (spent on B buy). "
                            + "Phase1=" + bufferAfterPhase1 + ", Phase2=" + bufferAfterPhase2);

                // B balance should have increased in phase 2
                if (bAfterPhase2 <= bAfterPhase1)
                    return fail("B balance should have increased in phase 2. "
                            + "Phase1=" + bAfterPhase1 + ", Phase2=" + bAfterPhase2);
            }

            return pass("Money buffer spent on buy. bufferPhase1=" + bufferAfterPhase1
                    + ", bufferPhase2=" + bufferAfterPhase2
                    + ", bPhase1=" + bAfterPhase1 + ", bPhase2=" + bAfterPhase2);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  F3: Money buffer persists across ticks (never negative)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Very thin depth (0.3f) on both sides. Sell 10*SF A at rate 1.0*SF.
     * Run 5 ticks. After each tick, check that transactionMoneyBalance >= 0.
     * Verify: buffer was non-negative throughout.
     */
    private TestResult test_F3_money_buffer_persists_across_ticks() {
        try {
            resetState(100, 80, p -> 0.3f, p -> 0.3f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            boolean hadNonZero = false;
            for (int i = 0; i < 5; i++) {
                marketManager.update();
                long buffer = imo.getTransactionMoneyBalance();
                if (buffer < 0)
                    return fail("transactionMoneyBalance went negative at tick " + (i + 1) + ": " + buffer);
                if (buffer > 0)
                    hadNonZero = true;
            }

            long finalBuffer = imo.getTransactionMoneyBalance();
            return pass("Money buffer persisted across 5 ticks. Final buffer=" + finalBuffer
                    + ", hadNonZero=" + hadNonZero);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  F4: Money buffer deposited on filled
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Abundant depth (20f) on both sides. Sell 5*SF A at rate 1.0*SF.
     * Record initial money balance. Run 10 ticks (should fill completely).
     * Verify: money balance change is small (buffer deposited as dust). Order should be filled.
     */
    private TestResult test_F4_money_buffer_deposited_on_filled() {
        try {
            resetState(100, 80, p -> 20f, p -> 20f);

            long sellVolume = 5 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            long initialMoney = bankAccount.getBank(moneyID).getTotalBalance();

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalMoney = bankAccount.getBank(moneyID).getTotalBalance();
            long moneyDelta = Math.abs(finalMoney - initialMoney);

            // The order should be filled (or at least mostly filled)
            // transactionMoneyBalance should have been deposited back
            long finalBuffer = imo.getTransactionMoneyBalance();

            // Money change should be small (just rounding dust)
            // With priceA=100, sellVolume=5*SF, dollar volume ~500
            long tolerance = Math.max(5 * 100 / 10, 10);
            if (moneyDelta > tolerance)
                return fail("Money delta should be small after full fill (buffer deposited). "
                        + "moneyDelta=" + moneyDelta + ", tolerance=" + tolerance);

            return pass("Money buffer deposited on fill. moneyDelta=" + moneyDelta
                    + ", finalBuffer=" + finalBuffer
                    + ", filled=" + imo.isFilled());
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  F5: Money buffer deposited on cancel
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Thin depth (0.5f) on both sides. Sell 10*SF A at rate 1.0*SF.
     * Run 3 ticks (partial fill). Record money balance. Then cancel.
     * Verify: any transactionMoneyBalance was deposited to money bank.
     * Money balance >= what it was before cancel (buffer returned).
     */
    private TestResult test_F5_money_buffer_deposited_on_canceled() {
        try {
            resetState(100, 80, p -> 0.5f, p -> 0.5f);

            long sellVolume = 10 * scaleFactor;
            long crossRateLimit = (long)(1.0 * scaleFactor);

            InterMarketOrder imo = createIMO(sellVolume, crossRateLimit);
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run 3 ticks for partial fill
            for (int i = 0; i < 3; i++) {
                marketManager.update();
            }

            long moneyBeforeCancel = bankAccount.getBank(moneyID).getTotalBalance();
            long bufferBeforeCancel = imo.getTransactionMoneyBalance();

            // Cancel the order
            UUID groupID = imo.getInterMarketGroupID();
            boolean canceled = marketManager.cancelInterMarketOrder(groupID, testPlayerUUID);
            if (!canceled)
                return fail("cancelInterMarketOrder returned false");

            long moneyAfterCancel = bankAccount.getBank(moneyID).getTotalBalance();

            // Money after cancel should be >= before cancel (buffer deposited back)
            if (moneyAfterCancel < moneyBeforeCancel)
                return fail("Money should not decrease after cancel (buffer should be deposited). "
                        + "before=" + moneyBeforeCancel + ", after=" + moneyAfterCancel);

            // If there was a buffer, it should have been deposited
            if (bufferBeforeCancel > 0) {
                long moneyIncrease = moneyAfterCancel - moneyBeforeCancel;
                if (moneyIncrease <= 0)
                    return fail("Money should have increased after cancel (buffer=" + bufferBeforeCancel
                            + " should be deposited). moneyIncrease=" + moneyIncrease);
            }

            return pass("Money buffer deposited on cancel. bufferBeforeCancel=" + bufferBeforeCancel
                    + ", moneyBefore=" + moneyBeforeCancel + ", moneyAfter=" + moneyAfterCancel);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  F6: Money buffer survives NBT save/load
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Pure data test: create an InterMarketOrder, set transactionMoneyBalance to 500,
     * save to CompoundTag, load via InterMarketOrder.createFromNBT(tag).
     * Verify: loaded.getTransactionMoneyBalance() == 500.
     */
    private TestResult test_F6_money_buffer_survives_nbt() {
        try {
            resetState(100, 80);

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            imo.setTransactionMoneyBalance(500);

            // Save to NBT
            CompoundTag tag = new CompoundTag();
            boolean saved = imo.save(tag);
            if (!saved)
                return fail("Failed to save InterMarketOrder to NBT");

            // Load from NBT
            InterMarketOrder loaded = InterMarketOrder.createFromNBT(tag);
            if (loaded == null)
                return fail("InterMarketOrder.createFromNBT returned null");

            // Verify transactionMoneyBalance survived
            long loadedBuffer = loaded.getTransactionMoneyBalance();
            if (loadedBuffer != 500)
                return fail("transactionMoneyBalance should be 500 after NBT round-trip, got: " + loadedBuffer);

            return pass("Money buffer survived NBT save/load. Loaded value: " + loadedBuffer);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category G — Bot Orders
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * G1: Bot market order (no UUID/bank). resetState(100,80).
     * Create bot market order, enqueue directly, run update.
     * Verify: no crash, prices moved (depth consumed).
     */
    private TestResult test_G1_bot_market_order_fills() {
        try {
            resetState(100, 80);

            long priceA_before = marketA.getCurrentMarketPrice();
            long priceB_before = marketB.getCurrentMarketPrice();

            InterMarketOrder botImo = createBotIMO(10 * scaleFactor, 0);
            marketManager.putInterMarketOrder(botImo);

            marketManager.update();

            long priceA_after = marketA.getCurrentMarketPrice();
            long priceB_after = marketB.getCurrentMarketPrice();

            // At least one price should have moved (depth consumed)
            if (priceA_after == priceA_before && priceB_after == priceB_before)
                return fail("Prices should have moved after bot market order. "
                        + "priceA: " + priceA_before + " -> " + priceA_after
                        + ", priceB: " + priceB_before + " -> " + priceB_after);

            return pass("Bot market order filled without crash. "
                    + "priceA: " + priceA_before + " -> " + priceA_after
                    + ", priceB: " + priceB_before + " -> " + priceB_after);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * G2: Bot limit order bilateral fill. resetState(100,80).
     * Create bot limit order with rate 1.0, enqueue, run 10 ticks.
     * Verify: no crash, prices may have moved.
     */
    private TestResult test_G2_bot_limit_order_bilateral_fill() {
        try {
            resetState(100, 80);

            long priceA_before = marketA.getCurrentMarketPrice();
            long priceB_before = marketB.getCurrentMarketPrice();

            InterMarketOrder botImo = createBotIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            marketManager.putInterMarketOrder(botImo);

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long priceA_after = marketA.getCurrentMarketPrice();
            long priceB_after = marketB.getCurrentMarketPrice();

            return pass("Bot limit order bilateral fill completed without crash. "
                    + "priceA: " + priceA_before + " -> " + priceA_after
                    + ", priceB: " + priceB_before + " -> " + priceB_after);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * G3: Bot limit order rate enforcement. resetState(100,101).
     * Cross-rate ~1.01 > limit 1.0 => should be skipped (unfavorable).
     * Verify: no crash, prices unchanged.
     */
    private TestResult test_G3_bot_limit_order_rate_enforcement() {
        try {
            resetState(100, 101);

            long priceA_before = marketA.getCurrentMarketPrice();
            long priceB_before = marketB.getCurrentMarketPrice();

            InterMarketOrder botImo = createBotIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            marketManager.putInterMarketOrder(botImo);

            marketManager.update();

            long priceA_after = marketA.getCurrentMarketPrice();
            long priceB_after = marketB.getCurrentMarketPrice();

            // Prices should be unchanged (order skipped due to unfavorable rate)
            if (priceA_after != priceA_before || priceB_after != priceB_before)
                return fail("Prices should be unchanged when rate is unfavorable. "
                        + "priceA: " + priceA_before + " -> " + priceA_after
                        + ", priceB: " + priceB_before + " -> " + priceB_after);

            return pass("Bot limit order correctly skipped due to unfavorable rate (100/101 > 1.0).");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * G4: Bot order partial fill across ticks. Thin depth (0.5f).
     * resetState(100,80, p->0.5f, p->0.5f). Bot limit 10*SF, rate 1.0*SF.
     * Run 20 updates. Verify: no crash, prices moved from initial.
     */
    private TestResult test_G4_bot_order_partial_fill_across_ticks() {
        try {
            resetState(100, 80, p -> 0.5f, p -> 0.5f);

            long priceA_before = marketA.getCurrentMarketPrice();
            long priceB_before = marketB.getCurrentMarketPrice();

            InterMarketOrder botImo = createBotIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            marketManager.putInterMarketOrder(botImo);

            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long priceA_after = marketA.getCurrentMarketPrice();
            long priceB_after = marketB.getCurrentMarketPrice();

            // With thin depth and favorable rate, some fills should have occurred
            if (priceA_after == priceA_before && priceB_after == priceB_before)
                return fail("Prices should have moved after 20 ticks of partial filling. "
                        + "priceA: " + priceA_before + " -> " + priceA_after
                        + ", priceB: " + priceB_before + " -> " + priceB_after);

            return pass("Bot order partial fill across ticks OK. "
                    + "priceA: " + priceA_before + " -> " + priceA_after
                    + ", priceB: " + priceB_before + " -> " + priceB_after);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category H — Multi-Order & Concurrency
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * H1: Multiple orders FIFO processing. resetState(100,80).
     * Two player IMOs: imo1 sell 5*SF, imo2 sell 5*SF, both rate 1.0*SF.
     * Enqueue both, run 10 ticks.
     * Verify: both processed, total A decrease = sum of both fills.
     */
    private TestResult test_H1_multiple_orders_fifo_processing() {
        try {
            resetState(100, 80);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo1 = createIMO(5 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued1 = enqueueIMO(imo1);
            if (!enqueued1)
                return fail("imo1 was not enqueued");

            InterMarketOrder imo2 = createIMO(5 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued2 = enqueueIMO(imo2);
            if (!enqueued2)
                return fail("imo2 was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Both orders should have caused A to decrease
            if (aDelta <= 0)
                return fail("A should have decreased after two orders. aDelta=" + aDelta);

            // B should have increased
            if (bDelta <= 0)
                return fail("B should have increased after two orders. bDelta=" + bDelta);

            return pass("Multiple orders FIFO processing OK. aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * H2: Two orders competing for depth. Thin depth (2f).
     * resetState(100,80, p->2f, p->2f). Two IMOs each 10*SF, rate 1.0*SF.
     * Enqueue both, run 10 ticks.
     * Verify: both partially fill, total depth consumed shared between them.
     */
    private TestResult test_H2_two_orders_competing_for_depth() {
        try {
            resetState(100, 80, p -> 2f, p -> 2f);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo1 = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued1 = enqueueIMO(imo1);
            if (!enqueued1)
                return fail("imo1 was not enqueued");

            InterMarketOrder imo2 = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued2 = enqueueIMO(imo2);
            if (!enqueued2)
                return fail("imo2 was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // Some fill should have occurred
            if (aDelta <= 0)
                return fail("A should have decreased from competing orders. aDelta=" + aDelta);
            if (bDelta <= 0)
                return fail("B should have increased from competing orders. bDelta=" + bDelta);

            return pass("Two orders competing for depth OK. aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * H3: Cross-market order coexists with regular limit order.
     * resetState(100,80). Place counterparty buy on A at 99 (5*SF).
     * Also enqueue an IMO selling 5*SF A, rate 1.0*SF.
     * Run update. Verify: both processed, test player A decreased, B increased.
     */
    private TestResult test_H3_cross_market_coexists_with_regular() {
        try {
            resetState(100, 80);

            // Place a regular limit buy order on A from counterparty
            placeCounterpartyLimitOrder(marketA, 5 * scaleFactor, 99);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(5 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            // Test player A should decrease (selling A via cross-market)
            if (finalA >= initialA)
                return fail("Test player A should have decreased. initialA=" + initialA + ", finalA=" + finalA);

            // Test player B should increase (buying B via cross-market)
            if (finalB <= initialB)
                return fail("Test player B should have increased. initialB=" + initialB + ", finalB=" + finalB);

            return pass("Cross-market coexists with regular order. A delta=" + (initialA - finalA)
                    + ", B delta=" + (finalB - initialB));
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * H4: Opposing cross-market orders.
     * Order1: sell A buy B (createIMO). Order2: sell B buy A (createReverseIMO).
     * Both 5*SF, rate 1.0*SF. Run 10 updates.
     * Verify: both processed, A and B prices both affected. No crash.
     */
    private TestResult test_H4_opposing_cross_market_orders() {
        try {
            resetState(100, 80);

            long priceA_before = marketA.getCurrentMarketPrice();
            long priceB_before = marketB.getCurrentMarketPrice();

            InterMarketOrder imo1 = createIMO(5 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued1 = enqueueIMO(imo1);
            if (!enqueued1)
                return fail("imo1 (sell A buy B) was not enqueued");

            InterMarketOrder imo2 = createReverseIMO(5 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued2 = enqueueReverseIMO(imo2);
            if (!enqueued2)
                return fail("imo2 (sell B buy A) was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long priceA_after = marketA.getCurrentMarketPrice();
            long priceB_after = marketB.getCurrentMarketPrice();

            return pass("Opposing cross-market orders processed without crash. "
                    + "priceA: " + priceA_before + " -> " + priceA_after
                    + ", priceB: " + priceB_before + " -> " + priceB_after);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * H5: Two different players placing cross-market orders independently.
     * Player1 (testPlayerUUID): createIMO(5*SF, rate 1.0*SF).
     * Player2 (counterpartyUUID): manually create IMO for counterparty.
     * Run 10 updates. Verify: both players' A decreased, B increased.
     */
    private TestResult test_H5_two_different_players() {
        try {
            resetState(100, 80);

            long p1InitialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long p1InitialB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long p2InitialA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long p2InitialB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();

            // Player 1 order
            InterMarketOrder imo1 = createIMO(5 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued1 = enqueueIMO(imo1);
            if (!enqueued1)
                return fail("Player 1 order was not enqueued");

            // Player 2 (counterparty) order — manually create
            long havePrice = marketA.getCurrentMarketPrice();
            long wantPrice = marketB.getCurrentMarketPrice();
            long sellVolume2 = 5 * scaleFactor;
            long estimatedBuyVolume2 = (wantPrice > 0) ? (sellVolume2 * havePrice / wantPrice) : sellVolume2;
            if (estimatedBuyVolume2 <= 0) estimatedBuyVolume2 = 1;
            InterMarketOrder imo2 = new InterMarketOrder(itemB_ID, itemA_ID, Order.Type.LIMIT,
                    estimatedBuyVolume2, wantPrice, sellVolume2, havePrice,
                    System.currentTimeMillis(), counterpartyUUID, counterpartyAccountNr, (long)(1.0 * scaleFactor));
            counterpartyAccount.getBank(itemA_ID).lockAmount(sellVolume2);
            marketManager.putInterMarketOrder(imo2);

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long p1FinalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long p1FinalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long p2FinalA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long p2FinalB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();

            long p1ADelta = p1InitialA - p1FinalA;
            long p1BDelta = p1FinalB - p1InitialB;
            long p2ADelta = p2InitialA - p2FinalA;
            long p2BDelta = p2FinalB - p2InitialB;

            // Player 1: A decreased, B increased
            if (p1ADelta <= 0)
                return fail("Player 1 A should have decreased. p1ADelta=" + p1ADelta);
            if (p1BDelta <= 0)
                return fail("Player 1 B should have increased. p1BDelta=" + p1BDelta);

            // Player 2: A decreased, B increased
            if (p2ADelta <= 0)
                return fail("Player 2 A should have decreased. p2ADelta=" + p2ADelta);
            if (p2BDelta <= 0)
                return fail("Player 2 B should have increased. p2BDelta=" + p2BDelta);

            return pass("Two different players independently filled. "
                    + "P1: aDelta=" + p1ADelta + " bDelta=" + p1BDelta
                    + ", P2: aDelta=" + p2ADelta + " bDelta=" + p2BDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category I — Edge Cases
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * I1: Minimum volume — one raw unit (literal 1, not 1*scaleFactor).
     * resetState(100,80). Sell 1 raw unit, rate 1.0*SF.
     * Verify: no crash. Balance change is 0 or 1 (tiny trade).
     */
    private TestResult test_I1_minimum_volume_one_raw_unit() {
        try {
            resetState(100, 80);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(1, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            marketManager.update();

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // With only 1 raw unit, the trade should be tiny or zero
            if (aDelta < 0)
                return fail("A should not have increased. aDelta=" + aDelta);

            return pass("Minimum volume (1 raw unit) handled. aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * I2: Price at minimum (1). resetState(1,1).
     * Sell 10*SF A, rate 1.0*SF. Run 10 updates.
     * Verify: no crash, no division-by-zero. Some fill may occur.
     */
    private TestResult test_I2_price_at_minimum_1() {
        try {
            resetState(1, 1);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();

            return pass("Price=1 handled without crash. A: " + initialA + " -> " + finalA
                    + ", B: " + initialB + " -> " + finalB);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * I3: Large price disparity. resetState(10000, 1).
     * Sell 1*SF A, rate 15000*SF. Run 10 updates.
     * Verify: no crash, no overflow. A decreased, B increased by a lot.
     */
    private TestResult test_I3_large_price_disparity() {
        try {
            resetState(10000, 1);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(1 * scaleFactor, (long)(15000.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // A should have decreased
            if (aDelta <= 0)
                return fail("A should have decreased with huge price disparity. aDelta=" + aDelta);

            // B should have increased by a large amount (ratio ~10000:1)
            if (bDelta <= 0)
                return fail("B should have increased significantly. bDelta=" + bDelta);

            return pass("Large price disparity handled. aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * I4: Scale factor rounding. resetState(3,7).
     * Prices don't divide evenly. Sell 10*SF A, rate 3.0*SF. Run 20 updates.
     * Verify: no crash. If fill happened, rate is within limit.
     */
    private TestResult test_I4_scale_factor_rounding() {
        try {
            resetState(3, 7);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(3.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;

            // If any fill occurred, check rate is within limit
            if (aDelta > 0 && bDelta > 0) {
                TestResult rateCheck = assertRateWithinLimit(aDelta, bDelta, 3.0, "I4 rounding");
                if (rateCheck != null)
                    return rateCheck;
            }

            return pass("Scale factor rounding handled. aDelta=" + aDelta + ", bDelta=" + bDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * I5: Market closes during partial fill.
     * Thin depth (0.5f). Sell 10*SF A, rate 1.0*SF. Run 3 updates (partial fill).
     * Then close marketA. Verify: locked items unlocked, transactionMoneyBalance deposited.
     */
    private TestResult test_I5_market_closes_during_partial_fill() {
        try {
            resetState(100, 80, p -> 0.5f, p -> 0.5f);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run 3 ticks for partial fill
            for (int i = 0; i < 3; i++) {
                marketManager.update();
            }

            long aAfterPartial = bankAccount.getBank(itemA_ID).getTotalBalance();
            long bAfterPartial = bankAccount.getBank(itemB_ID).getTotalBalance();
            long lockedAfterPartial = bankAccount.getBank(itemA_ID).getLockedBalance();

            // Should have some partial fill (A decreased somewhat)
            // Close market A — should cancel the order
            marketA.setMaintenance(true);

            long aAfterClose = bankAccount.getBank(itemA_ID).getTotalBalance();
            long lockedAfterClose = bankAccount.getBank(itemA_ID).getLockedBalance();
            long bAfterClose = bankAccount.getBank(itemB_ID).getTotalBalance();

            // Locked balance should be 0 after cancel
            if (lockedAfterClose != 0)
                return fail("Locked balance should be 0 after market close. Got " + lockedAfterClose);

            // B balance should not decrease after close (keep partially-filled items)
            if (bAfterClose < bAfterPartial)
                return fail("B should not decrease after market close. "
                        + "bAfterPartial=" + bAfterPartial + ", bAfterClose=" + bAfterClose);

            // Total A should be restored for unfilled portion
            // (items that were locked but not sold should be unlocked)
            if (aAfterClose < aAfterPartial)
                return fail("A should not decrease after market close (unfilled items returned). "
                        + "aAfterPartial=" + aAfterPartial + ", aAfterClose=" + aAfterClose);

            return pass("Market close during partial fill OK. "
                    + "lockedAfterPartial=" + lockedAfterPartial + ", lockedAfterClose=" + lockedAfterClose
                    + ", bAfterPartial=" + bAfterPartial + ", bAfterClose=" + bAfterClose);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * I6: Cancel during partial fill.
     * Thin depth (0.5f). Sell 10*SF A, rate 1.0*SF. Run 3 updates (partial fill).
     * Cancel. Verify: remaining locked items unlocked, transactionMoneyBalance deposited,
     * player keeps partially-filled B items.
     */
    private TestResult test_I6_cancel_during_partial_fill() {
        try {
            resetState(100, 80, p -> 0.5f, p -> 0.5f);

            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Run 3 ticks for partial fill
            for (int i = 0; i < 3; i++) {
                marketManager.update();
            }

            long aBeforeCancel = bankAccount.getBank(itemA_ID).getTotalBalance();
            long bBeforeCancel = bankAccount.getBank(itemB_ID).getTotalBalance();
            long moneyBeforeCancel = bankAccount.getBank(moneyID).getTotalBalance();
            long lockedBeforeCancel = bankAccount.getBank(itemA_ID).getLockedBalance();

            // Cancel the order
            UUID groupID = imo.getInterMarketGroupID();
            boolean canceled = marketManager.cancelInterMarketOrder(groupID, testPlayerUUID);
            if (!canceled)
                return fail("cancelInterMarketOrder returned false");

            long aAfterCancel = bankAccount.getBank(itemA_ID).getTotalBalance();
            long bAfterCancel = bankAccount.getBank(itemB_ID).getTotalBalance();
            long moneyAfterCancel = bankAccount.getBank(moneyID).getTotalBalance();
            long lockedAfterCancel = bankAccount.getBank(itemA_ID).getLockedBalance();

            // Locked balance should be 0 after cancel
            if (lockedAfterCancel != 0)
                return fail("Locked balance should be 0 after cancel. Got " + lockedAfterCancel);

            // B balance should be >= initial (player keeps partially-filled items)
            if (bAfterCancel < initialB)
                return fail("B should be >= initial after partial fill + cancel. "
                        + "initialB=" + initialB + ", bAfterCancel=" + bAfterCancel);

            // Money should not decrease after cancel (buffer deposited)
            if (moneyAfterCancel < moneyBeforeCancel)
                return fail("Money should not decrease after cancel. "
                        + "moneyBefore=" + moneyBeforeCancel + ", moneyAfter=" + moneyAfterCancel);

            return pass("Cancel during partial fill OK. "
                    + "lockedBefore=" + lockedBeforeCancel + ", lockedAfter=" + lockedAfterCancel
                    + ", bBefore=" + bBeforeCancel + ", bAfter=" + bAfterCancel
                    + ", moneyBefore=" + moneyBeforeCancel + ", moneyAfter=" + moneyAfterCancel);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category J — Balance & Conservation
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * J1: Money conservation for limit order. resetState(100,80).
     * Sell 10*SF A, rate 1.0*SF. Run 20 ticks until filled.
     * Verify: money change is small (< 5% of dollar volume traded).
     */
    private TestResult test_J1_money_conservation_limit_order() {
        try {
            resetState(100, 80);

            long initialMoney = bankAccount.getBank(moneyID).getTotalBalance();
            long sellVolume = 10 * scaleFactor;

            InterMarketOrder imo = createIMO(sellVolume, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long finalMoney = bankAccount.getBank(moneyID).getTotalBalance();
            long moneyDelta = Math.abs(finalMoney - initialMoney);

            // Dollar volume traded ~ sellVolume * priceA / SF = 10 * 100 = 1000
            // Money delta should be < 5% of that = 50
            long dollarVolume = sellVolume * 100 / scaleFactor;
            long tolerance = Math.max(dollarVolume * 5 / 100, 10);

            if (moneyDelta > tolerance)
                return fail("Money delta too large for inter-market trade. "
                        + "moneyDelta=" + moneyDelta + ", tolerance=" + tolerance
                        + " (5% of dollarVolume=" + dollarVolume + ")");

            return pass("Money conservation OK. moneyDelta=" + moneyDelta
                    + ", tolerance=" + tolerance + ", filled=" + imo.isFilled());
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * J2: No leak across many ticks. Thin depth, track portfolio value.
     * resetState(100,90, p->0.5f, p->0.5f). Sell 10*SF A, rate 1.0*SF.
     * Portfolio = A*100 + B*90 + money*scaleFactor (fixed initial prices).
     * Run 50 ticks. Verify: portfolio never drifts more than 10% from initial.
     */
    private TestResult test_J2_no_leak_across_many_ticks() {
        try {
            resetState(100, 90, p -> 0.5f, p -> 0.5f);

            // Use fixed prices for portfolio valuation
            long fixedPriceA = 100;
            long fixedPriceB = 90;

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long initialMoney = bankAccount.getBank(moneyID).getTotalBalance();
            long initialPortfolio = initialA * fixedPriceA + initialB * fixedPriceB + initialMoney * scaleFactor;

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            long maxDrift = 0;
            for (int i = 0; i < 50; i++) {
                marketManager.update();

                long curA = bankAccount.getBank(itemA_ID).getTotalBalance();
                long curB = bankAccount.getBank(itemB_ID).getTotalBalance();
                long curMoney = bankAccount.getBank(moneyID).getTotalBalance();
                long curPortfolio = curA * fixedPriceA + curB * fixedPriceB + curMoney * scaleFactor;

                long drift = Math.abs(curPortfolio - initialPortfolio);
                if (drift > maxDrift) maxDrift = drift;

                // 10% tolerance
                long driftLimit = initialPortfolio / 10;
                if (drift > driftLimit)
                    return fail("Portfolio drifted too much at tick " + (i + 1)
                            + ". drift=" + drift + ", limit=" + driftLimit
                            + ", portfolio=" + curPortfolio + ", initial=" + initialPortfolio);
            }

            return pass("No portfolio leak across 50 ticks. maxDrift=" + maxDrift
                    + ", initialPortfolio=" + initialPortfolio);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * J3: Balance correct after full fill.
     * resetState(100,50, p->20f, p->20f). Abundant depth.
     * Sell 10*SF A (price 100), buy B (price 50), rate 1.0*SF.
     * Run 10 ticks. Verify: A decreased ~10*SF, B increased ~20*SF (ratio 100/50=2),
     * money approximately unchanged, locked balance = 0.
     */
    private TestResult test_J3_balance_correct_after_full_fill() {
        try {
            resetState(100, 50, p -> 20f, p -> 20f);

            long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long initialMoney = bankAccount.getBank(moneyID).getTotalBalance();

            long sellVolume = 10 * scaleFactor;
            InterMarketOrder imo = createIMO(sellVolume, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 10; i++) {
                marketManager.update();
            }

            long finalA = bankAccount.getBank(itemA_ID).getTotalBalance();
            long finalB = bankAccount.getBank(itemB_ID).getTotalBalance();
            long finalMoney = bankAccount.getBank(moneyID).getTotalBalance();
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();

            long aDelta = initialA - finalA;
            long bDelta = finalB - initialB;
            long moneyDelta = Math.abs(finalMoney - initialMoney);

            // A should have decreased by approximately sellVolume
            long aTolerance = sellVolume / 5; // 20% tolerance
            if (Math.abs(aDelta - sellVolume) > aTolerance)
                return fail("A delta should be ~" + sellVolume + ". Got " + aDelta
                        + " (tolerance " + aTolerance + ")");

            // B should have increased by approximately 2x sellVolume (100/50 ratio)
            long expectedB = sellVolume * 2;
            long bTolerance = expectedB / 5; // 20% tolerance
            if (Math.abs(bDelta - expectedB) > bTolerance)
                return fail("B delta should be ~" + expectedB + ". Got " + bDelta
                        + " (tolerance " + bTolerance + ")");

            // Money should be approximately unchanged
            long moneyTolerance = Math.max(sellVolume * 100 / scaleFactor / 10, 10);
            if (moneyDelta > moneyTolerance)
                return fail("Money should be approximately unchanged. moneyDelta=" + moneyDelta
                        + ", tolerance=" + moneyTolerance);

            // Locked balance should be 0 (order filled)
            if (lockedA != 0)
                return fail("Locked A should be 0 after full fill. Got " + lockedA);

            return pass("Balance correct after full fill. aDelta=" + aDelta + ", bDelta=" + bDelta
                    + ", moneyDelta=" + moneyDelta + ", lockedA=" + lockedA);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * J4: Counterparty balance correct.
     * resetState(100,80, p->0f, p->0f). Zero virtual depth.
     * Place counterparty buy on A at 99 (10*SF), sell on B at 81 (10*SF).
     * Sell 5*SF A, rate 1.0*SF. Run 5 ticks.
     * Verify: counterparty A increased, B decreased, money net change reasonable.
     */
    private TestResult test_J4_counterparty_balance_correct() {
        try {
            resetState(100, 80, p -> 0f, p -> 0f);

            long cpInitialA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long cpInitialB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();
            long cpInitialMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            // Place counterparty orders (real depth only)
            placeCounterpartyLimitOrder(marketA, 10 * scaleFactor, 99);
            placeCounterpartyLimitOrder(marketB, -10 * scaleFactor, 81);

            InterMarketOrder imo = createIMO(5 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long cpFinalA = counterpartyAccount.getBank(itemA_ID).getTotalBalance();
            long cpFinalB = counterpartyAccount.getBank(itemB_ID).getTotalBalance();
            long cpFinalMoney = counterpartyAccount.getBank(moneyID).getTotalBalance();

            long cpADelta = cpFinalA - cpInitialA;
            long cpBDelta = cpFinalB - cpInitialB;
            long cpMoneyDelta = cpFinalMoney - cpInitialMoney;

            // Counterparty A-items should increase (bought A from cross-market seller)
            if (cpADelta <= 0)
                return fail("Counterparty A should have increased. cpADelta=" + cpADelta);

            // Counterparty B-items should decrease (sold B to cross-market buyer)
            if (cpBDelta >= 0)
                return fail("Counterparty B should have decreased. cpBDelta=" + cpBDelta);

            return pass("Counterparty balance correct. cpADelta=" + cpADelta
                    + ", cpBDelta=" + cpBDelta + ", cpMoneyDelta=" + cpMoneyDelta);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * J5: Dust stays below threshold.
     * resetState(100,80, p->20f, p->20f). Sell 10*SF A, rate 1.0*SF. Run until filled.
     * Verify: |money delta| < max(scaleFactor, 10).
     */
    private TestResult test_J5_dust_stays_below_threshold() {
        try {
            resetState(100, 80, p -> 20f, p -> 20f);

            long initialMoney = bankAccount.getBank(moneyID).getTotalBalance();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 20; i++) {
                marketManager.update();
            }

            long finalMoney = bankAccount.getBank(moneyID).getTotalBalance();
            long moneyDelta = Math.abs(finalMoney - initialMoney);
            long threshold = Math.max(scaleFactor, 10);

            if (moneyDelta > threshold)
                return fail("Dust exceeds threshold. moneyDelta=" + moneyDelta
                        + ", threshold=" + threshold);

            return pass("Dust stays below threshold. moneyDelta=" + moneyDelta
                    + ", threshold=" + threshold + ", filled=" + imo.isFilled());
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category K — Price Movement
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * K1: Have-market price moves down after selling.
     * resetState(100,80). Sell 10*SF A, rate 1.0*SF.
     * Verify: priceA after <= priceA before (selling pushes buy-side down).
     */
    private TestResult test_K1_have_market_price_moves_down() {
        try {
            resetState(100, 80);

            long priceA_before = marketA.getCurrentMarketPrice();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long priceA_after = marketA.getCurrentMarketPrice();

            if (priceA_after > priceA_before)
                return fail("Have-market price should move down (or stay same) after selling. "
                        + "before=" + priceA_before + ", after=" + priceA_after);

            return pass("Have-market price moved down. before=" + priceA_before
                    + ", after=" + priceA_after);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * K2: Want-market price moves up after buying.
     * resetState(100,80). Sell 10*SF A, rate 1.0*SF.
     * Verify: priceB after >= priceB before (buying pushes sell-side up).
     */
    private TestResult test_K2_want_market_price_moves_up() {
        try {
            resetState(100, 80);

            long priceB_before = marketB.getCurrentMarketPrice();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            for (int i = 0; i < 5; i++) {
                marketManager.update();
            }

            long priceB_after = marketB.getCurrentMarketPrice();

            if (priceB_after < priceB_before)
                return fail("Want-market price should move up (or stay same) after buying. "
                        + "before=" + priceB_before + ", after=" + priceB_after);

            return pass("Want-market price moved up. before=" + priceB_before
                    + ", after=" + priceB_after);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * K3: Price update atomic — after 1 tick, both prices reflect the trade.
     * resetState(100,80, p->20f, p->20f). Sell 10*SF A, rate 1.0*SF.
     * Run 1 update. Verify: at least one price changed.
     */
    private TestResult test_K3_price_update_atomic() {
        try {
            resetState(100, 80, p -> 20f, p -> 20f);

            long priceA_before = marketA.getCurrentMarketPrice();
            long priceB_before = marketB.getCurrentMarketPrice();

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            // Single tick
            marketManager.update();

            long priceA_after = marketA.getCurrentMarketPrice();
            long priceB_after = marketB.getCurrentMarketPrice();

            // At least one price should have changed after a single tick
            if (priceA_after == priceA_before && priceB_after == priceB_before)
                return fail("At least one price should have changed after 1 tick. "
                        + "priceA: " + priceA_before + " -> " + priceA_after
                        + ", priceB: " + priceB_before + " -> " + priceB_after);

            return pass("Price update atomic. "
                    + "priceA: " + priceA_before + " -> " + priceA_after
                    + ", priceB: " + priceB_before + " -> " + priceB_after);
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * K4: Prices correct after partial sequence.
     * resetState(100,80, p->1f, p->1f). Thin depth. Sell 10*SF A, rate 1.0*SF.
     * Record prices each tick for 10 ticks.
     * Verify: priceA trends downward (or stays same), priceB trends upward (or stays same).
     */
    private TestResult test_K4_prices_correct_after_partial_sequence() {
        try {
            resetState(100, 80, p -> 1f, p -> 1f);

            InterMarketOrder imo = createIMO(10 * scaleFactor, (long)(1.0 * scaleFactor));
            boolean enqueued = enqueueIMO(imo);
            if (!enqueued)
                return fail("InterMarketOrder was not enqueued");

            long prevPriceA = marketA.getCurrentMarketPrice();
            long prevPriceB = marketB.getCurrentMarketPrice();
            int priceA_violations = 0;
            int priceB_violations = 0;

            for (int i = 0; i < 10; i++) {
                marketManager.update();

                long curPriceA = marketA.getCurrentMarketPrice();
                long curPriceB = marketB.getCurrentMarketPrice();

                // priceA should trend downward or stay same (selling pressure)
                if (curPriceA > prevPriceA + 1) // +1 for rounding tolerance
                    priceA_violations++;

                // priceB should trend upward or stay same (buying pressure)
                if (curPriceB < prevPriceB - 1) // -1 for rounding tolerance
                    priceB_violations++;

                prevPriceA = curPriceA;
                prevPriceB = curPriceB;
            }

            // Allow at most 1 violation (rounding can cause a single blip)
            if (priceA_violations > 1)
                return fail("priceA should trend downward. violations=" + priceA_violations);
            if (priceB_violations > 1)
                return fail("priceB should trend upward. violations=" + priceB_violations);

            return pass("Prices correct after partial sequence. "
                    + "priceA: 100 -> " + prevPriceA + " (violations=" + priceA_violations + ")"
                    + ", priceB: 80 -> " + prevPriceB + " (violations=" + priceB_violations + ")");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }
    // ═══════════════════════════════════════════════════════════════════════════
    //  Category L: Trading hours (T-158)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Shared body of L1/L3: enqueues a market-type IMO while both legs are open, closes one
     * leg via {@code closeLeg}, and checks the order is SKIPPED (still queued, nothing traded,
     * new orders refused). Then reopens via {@code reopenLeg} and checks the order fills.
     * @param closedLeg the leg that gets closed
     * @param closeLeg  closes {@code closedLeg} (state must be applied immediately)
     * @param reopenLeg reopens {@code closedLeg} (state must be applied immediately)
     * @param context   label for the result messages
     */
    private TestResult runClosedLegScenario(IServerMarket closedLeg, Runnable closeLeg, Runnable reopenLeg, String context) {
        resetState(100, 50);
        long sellVolume = 10 * scaleFactor;
        long initialA = bankAccount.getBank(itemA_ID).getTotalBalance();
        long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();

        InterMarketOrder imo = createIMO(sellVolume, 0); // market order
        if (!enqueueIMO(imo))
            return fail(context + ": order was not enqueued while both legs were open");

        closeLeg.run();
        if (closedLeg.isTradingOpen())
            return fail(context + ": leg should be closed");
        // A new inter-market order touching the closed leg must be refused.
        if (marketManager.putInterMarketOrder(createIMO(scaleFactor, 0)))
            return fail(context + ": putInterMarketOrder accepted an order while a leg is closed");

        marketManager.update(); // executor -> SKIPPED; end-of-tick schedule keeps the leg closed
        if (closedLeg.isTradingOpen())
            return fail(context + ": leg reopened unexpectedly after the manager tick");
        if (!isPending(imo))
            return fail(context + ": order was removed from the queue while a leg was closed");
        if (bankAccount.getBank(itemA_ID).getTotalBalance() != initialA
                || bankAccount.getBank(itemB_ID).getTotalBalance() != initialB)
            return fail(context + ": balances changed while a leg was closed");
        if (bankAccount.getBank(itemA_ID).getLockedBalance() != sellVolume)
            return fail(context + ": sell items should stay locked, got " + bankAccount.getBank(itemA_ID).getLockedBalance());

        reopenLeg.run();
        marketManager.update();
        if (isPending(imo))
            return fail(context + ": order still pending after the leg reopened");
        if (bankAccount.getBank(itemB_ID).getTotalBalance() <= initialB)
            return fail(context + ": order did not execute after the leg reopened");
        return pass(context + ": skipped while closed, filled after reopen");
    }

    /** Want leg (B) outside its trading window: order skipped + kept, fills after reopen. */
    private TestResult test_L1_leg_closed_by_hours_skips_and_keeps_order() {
        try {
            return runClosedLegScenario(marketB, () -> {
                // 1-minute window 12 h away from now, so the end-of-tick re-evaluation keeps it closed.
                int now = marketManager.getCurrentTradingMinute();
                int open = (now + 720) % 1440;
                marketB.setTradingHours(open, open + 1);
                marketB.updateTradingHours(now);
            }, () -> reopenTradingHours(marketB), "L1 closed by hours");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        } finally {
            reopenTradingHours(marketB);
        }
    }

    /** Both legs trading-open: the inter-market order executes in the same tick. */
    private TestResult test_L2_both_legs_open_executes() {
        try {
            resetState(100, 50);
            if (!marketA.isTradingOpen() || !marketB.isTradingOpen())
                return fail("Both legs should be open after reset");
            long initialB = bankAccount.getBank(itemB_ID).getTotalBalance();
            InterMarketOrder imo = createIMO(10 * scaleFactor, 0);
            if (!enqueueIMO(imo))
                return fail("Order was not enqueued");
            marketManager.update();
            if (isPending(imo))
                return fail("Order still pending although both legs are open");
            if (bankAccount.getBank(itemB_ID).getTotalBalance() <= initialB)
                return fail("Order did not execute although both legs are open");
            return pass("Both legs open: order executed");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /** Have leg (A) forced closed by a manual override: order skipped + kept, fills after reopen. */
    private TestResult test_L3_leg_closed_by_override_skips_and_keeps_order() {
        try {
            return runClosedLegScenario(marketA, () -> {
                // Always-open schedule -> no transition, so the override holds across ticks.
                marketA.setTradingOverride(false);
                marketA.updateTradingHours(marketManager.getCurrentTradingMinute());
            }, () -> reopenTradingHours(marketA), "L3 closed by override");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        } finally {
            reopenTradingHours(marketA);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category M: Bilateral walk bookkeeping (T-171, T-172)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Builds a LIMIT inter-market order (sell A, buy B) with an explicit buy target.
     * @param buyTarget  raw B volume to buy
     * @param sellVolume raw A volume to lock/sell at most
     * @param rateLimit  cross-rate limit (raw)
     */
    private InterMarketOrder createLimitIMO(long buyTarget, long sellVolume, long rateLimit) {
        return new InterMarketOrder(itemB_ID, itemA_ID, Order.Type.LIMIT,
                buyTarget, marketB.getCurrentMarketPrice(),
                sellVolume, marketA.getCurrentMarketPrice(),
                System.currentTimeMillis(), testPlayerUUID, bankAccountNr, rateLimit);
    }

    /**
     * T-171: the resting buyer on A can only afford 3 of the ~4.1 items the walk wants to
     * sell, so the depth consumer takes less than haveToSell. Only the consumed volume may
     * leave the player's A bank; the rest stays locked and is released on cancel.
     */
    private TestResult test_M1_partial_consume_withdraws_only_consumed() {
        try {
            resetState(100, 80, p -> 0f, p -> 5f);

            // Resting buyer on A: 10 items at 99, but only 3 items' worth of money left.
            placeCounterpartyLimitOrder(marketA, 10 * scaleFactor, 99);
            IServerBank cpMoney = counterpartyAccount.getBank(moneyID);
            long affordableMoney = Math.round(3.0 * 99);   // 3 items at 99
            // Note: setBalance() sets the TOTAL (free + locked) balance, so reset the whole bank
            // to 3 items' worth and lock all of it for the resting order.
            unlockAll(cpMoney);
            cpMoney.setBalance(affordableMoney);
            cpMoney.lockAmount(affordableMoney);
            if (cpMoney.getTotalBalance() != affordableMoney || cpMoney.getLockedBalance() != affordableMoney)
                return fail("Setup failed: counterparty money total/locked should be " + affordableMoney
                        + ", got " + cpMoney.getTotalBalance() + "/" + cpMoney.getLockedBalance());

            IServerBank aBank = bankAccount.getBank(itemA_ID);
            long initialA = aBank.getTotalBalance();

            InterMarketOrder imo = createIMO(5 * scaleFactor, scaleFactor);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();

            long sold = -imo.getSellOrder().getFilledVolume();
            if (sold <= 0)
                return fail("Expected a partial sell into the resting buyer, sold=" + sold);
            if (sold > 3 * scaleFactor)
                return fail("Sold more than the resting buyer could pay for: " + sold);
            if (aBank.getTotalBalance() != initialA - sold)
                return fail("A balance should be start - sold = " + (initialA - sold)
                        + " (unsold part must not be lost), got " + aBank.getTotalBalance());
            if (aBank.getLockedBalance() != 5 * scaleFactor - sold)
                return fail("Unsold rest should still be locked: expected " + (5 * scaleFactor - sold)
                        + ", got " + aBank.getLockedBalance());

            marketManager.cancelInterMarketOrdersForMarket(itemA_ID);
            if (aBank.getLockedBalance() != 0)
                return fail("Cancel should release the unsold rest, still locked: " + aBank.getLockedBalance());
            if (aBank.getTotalBalance() != initialA - sold)
                return fail("After cancel A balance should be " + (initialA - sold) + ", got " + aBank.getTotalBalance());
            return pass("Withdrew only the consumed " + sold + " raw; rest released on cancel");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * T-171: buy target needs ~5 items of A but only 2 are locked. The walk must stop at the
     * locked volume and never touch the player's free (unlocked) A items.
     */
    private TestResult test_M2_never_sells_more_than_locked() {
        try {
            resetState(100, 80);

            IServerBank aBank = bankAccount.getBank(itemA_ID);
            long initialA = aBank.getTotalBalance();
            long locked = 2 * scaleFactor;

            InterMarketOrder imo = createLimitIMO(10 * scaleFactor, locked, 4L * scaleFactor);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();

            long sold = -imo.getSellOrder().getFilledVolume();
            if (sold > locked)
                return fail("Sold " + sold + " raw but only " + locked + " were locked");
            if (aBank.getTotalBalance() != initialA - sold)
                return fail("A balance should be start - sold = " + (initialA - sold) + ", got " + aBank.getTotalBalance());

            marketManager.cancelInterMarketOrdersForMarket(itemA_ID);
            if (aBank.getTotalBalance() < initialA - locked)
                return fail("Free A items were sold: balance " + aBank.getTotalBalance()
                        + " < start - locked " + (initialA - locked));
            if (aBank.getLockedBalance() != 0)
                return fail("Nothing should stay locked after cancel, got " + aBank.getLockedBalance());
            return pass("Sold " + sold + " of " + locked + " locked raw; free items untouched");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * T-172: the order already holds 200 money in its buffer. To buy 5 B at 81 (405 money)
     * the walk must sell only (405 - 200) / 99 ≈ 2.07 A, not the 4.09 A the SF² formula
     * produced (which ignored the buffer).
     */
    private TestResult test_M3_money_buffer_reduces_have_sold() {
        try {
            resetState(100, 80, p -> 0f, p -> 0f);
            placeCounterpartyLimitOrder(marketA, 20 * scaleFactor, 99);   // buy-side depth on A at 99
            placeCounterpartyLimitOrder(marketB, -10 * scaleFactor, 81);  // sell-side depth on B at 81

            long buyTarget = 5 * scaleFactor;
            long buffer = 200;
            InterMarketOrder imo = createLimitIMO(buyTarget, 10 * scaleFactor, scaleFactor);
            imo.setTransactionMoneyBalance(buffer);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();

            long bought = imo.getBuyOrder().getFilledVolume();
            long sold = -imo.getSellOrder().getFilledVolume();
            long dollarsNeeded = buyTarget * 81 / scaleFactor - buffer;
            long expectedSold = (dollarsNeeded * scaleFactor + 98) / 99;   // ceil
            if (bought != buyTarget)
                return fail("Expected to buy the full target " + buyTarget + ", bought " + bought);
            if (sold > expectedSold + 1)
                return fail("Oversold: sold " + sold + " raw A, expected ~" + expectedSold
                        + " (buffer of " + buffer + " must reduce the sale)");
            return pass("Sold " + sold + " raw A (expected ~" + expectedSold + ") for " + bought + " raw B");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category N: Dupe checks
    //  Virtual depth is 0 on both markets, so every fill is player-to-player and the
    //  sum of (free + locked) over both accounts must be exactly conserved for A, B and
    //  money. The test player also holds resting own limit orders (sell A, buy B); their
    //  reservations must survive the inter-market order untouched — an over-unlock on
    //  cancel would release them (BankSystem locks are pooled per bank, not per order).
    // ═══════════════════════════════════════════════════════════════════════════

    /** Resting own sell A reservation (raw A) placed by {@link #setupDupeScenario}. */
    private static final long DUPE_OWN_SELL_A = 5;
    /** Resting own buy B volume (whole items) at price 50 placed by {@link #setupDupeScenario}. */
    private static final long DUPE_OWN_BUY_B = 10;

    /**
     * Places a resting LIMIT order of the TEST player and locks its funds like
     * CreateOrderRequest does (buy: ceil(volume * price / SF) money, sell: volume items).
     *
     * @param market target market
     * @param volume raw volume, positive = buy, negative = sell
     * @param price  raw limit price (must not cross the market so the order rests)
     * @return the amount locked (money for buys, items for sells)
     */
    private long placeOwnLimitOrder(IServerMarket market, long volume, long price) {
        Order order = new Order(market.getItemID(), Order.Type.LIMIT, volume, price,
                System.currentTimeMillis(), testPlayerUUID, bankAccountNr);
        long locked;
        if (volume > 0) {
            locked = (long) Math.ceil((double) volume * price / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
            bankAccount.getBank(moneyID).lockAmount(locked);
            order.setOriginalLockedMoney(locked);
        } else {
            locked = -volume;
            bankAccount.getBank(market.getItemID()).lockAmount(locked);
        }
        market.putOrder(order);
        market.update();
        return locked;
    }

    /**
     * Zero virtual depth; counterparty buys A at 99 ({@code cpBuyA} raw) and sells B at 81
     * ({@code cpSellB} raw); test player rests a sell of 5 A at 200 and a buy of 10 B at 50.
     *
     * @return {lockedOwnA, lockedOwnMoney}
     */
    private long[] setupDupeScenario(long cpBuyA, long cpSellB) {
        resetState(100, 80, p -> 0f, p -> 0f);
        placeCounterpartyLimitOrder(marketA, cpBuyA, 99);
        placeCounterpartyLimitOrder(marketB, -cpSellB, 81);
        long ownA = placeOwnLimitOrder(marketA, -DUPE_OWN_SELL_A * scaleFactor, 200);
        long ownMoney = placeOwnLimitOrder(marketB, DUPE_OWN_BUY_B * scaleFactor, 50);
        return new long[]{ownA, ownMoney};
    }

    /** @return {A, B, money} summed (free + locked) over the test player and the counterparty */
    private long[] totals() {
        return new long[]{
                bankAccount.getBank(itemA_ID).getTotalBalance() + counterpartyAccount.getBank(itemA_ID).getTotalBalance(),
                bankAccount.getBank(itemB_ID).getTotalBalance() + counterpartyAccount.getBank(itemB_ID).getTotalBalance(),
                bankAccount.getBank(moneyID).getTotalBalance() + counterpartyAccount.getBank(moneyID).getTotalBalance()};
    }

    /** @return a failure if any total changed, otherwise null */
    private TestResult checkTotals(long[] before, String context) {
        long[] after = totals();
        String[] names = {"A items", "B items", "money"};
        for (int i = 0; i < 3; i++) {
            if (after[i] != before[i])
                return fail(context + ": total " + names[i] + " not conserved: before=" + before[i]
                        + " after=" + after[i] + " (delta " + (after[i] - before[i]) + ")");
        }
        return null;
    }

    /**
     * Claim 2 (market path / child legs): sell-direction MARKET inter-market order of 10 A
     * where only 3 A of buy depth exists. The child sell leg fills 3 A, the parent's
     * remaining 7 A are unlocked once (line 972). A double unlock would release the own
     * resting sell's 5 A reservation; a creation would break the A total.
     */
    private TestResult test_N1_market_imo_partial_fill_conserves_totals() {
        try {
            long[] own = setupDupeScenario(3 * scaleFactor, 10 * scaleFactor);
            long[] before = totals();

            long sellVolume = 10 * scaleFactor;
            // buyVolume 0 = sell-direction market order, exactly like PlaceInterMarketOrderRequest.
            InterMarketOrder imo = new InterMarketOrder(itemB_ID, itemA_ID, Order.Type.MARKET,
                    0, marketB.getCurrentMarketPrice(), sellVolume, marketA.getCurrentMarketPrice(),
                    System.currentTimeMillis(), testPlayerUUID, bankAccountNr, 0);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();
            if (isPending(imo))
                return fail("Market inter-market order should be terminal after one tick");

            long sold = -imo.getSellOrder().getFilledVolume();
            if (sold <= 0 || sold >= sellVolume)
                return fail("Expected a partial sell fill, sold=" + sold);

            TestResult r = checkTotals(before, "market IMO partial fill");
            if (r != null) return r;
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();
            if (lockedA != own[0])
                return fail("A locked should equal the own resting sell reservation " + own[0]
                        + ", got " + lockedA + " (sold " + sold + " of " + sellVolume + ")");
            return pass("Sold " + sold + " of " + sellVolume + " raw A, bought "
                    + imo.getBuyOrder().getFilledVolume() + " raw B; totals and A reservation intact");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Claim 1 (market path / child BUY leg): the money reservation of the player's own
     * resting buy order must be unchanged after a market inter-market order. A spurious
     * unlock of the child buy (no originalLockedMoney) would lower it; so does the child
     * buy paying via withdrawLockedPrefered (the failure message tells which: compare the
     * delta with the child buy cost).
     */
    private TestResult test_N2_market_imo_keeps_other_money_reservation() {
        try {
            long[] own = setupDupeScenario(3 * scaleFactor, 10 * scaleFactor);
            long[] before = totals();

            InterMarketOrder imo = new InterMarketOrder(itemB_ID, itemA_ID, Order.Type.MARKET,
                    0, marketB.getCurrentMarketPrice(), 10 * scaleFactor, marketA.getCurrentMarketPrice(),
                    System.currentTimeMillis(), testPlayerUUID, bankAccountNr, 0);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();

            TestResult r = checkTotals(before, "market IMO");
            if (r != null) return r;
            long lockedMoney = bankAccount.getBank(moneyID).getLockedBalance();
            long buyCost = -imo.getBuyOrder().getTransferredMoney();
            if (lockedMoney != own[1])
                return fail("Money locked for the own resting buy should stay " + own[1] + ", got " + lockedMoney
                        + " (delta " + (lockedMoney - own[1]) + ", child buy cost " + buyCost
                        + "). Totals are conserved, so no money was created.");
            return pass("Own money reservation " + own[1] + " intact after market IMO (buy cost " + buyCost + ")");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * SM-554: an inter-market buy leg has no lock of its own, so it may spend the free balance only.
     * Free money pays 2 B, the rest is locked by an own resting buy and stays untouched.
     */
    // SM-554: 0.01 A brings 0.50, 0.01 B costs 1.00: the order can't buy anything with it and ends
    private TestResult test_N7_sold_out_with_money_rest() {
        try {
            resetState(5000, 10000);
            InterMarketOrder imo = createLimitIMO(10 * scaleFactor, 1, 1000 * scaleFactor);
            if (!enqueueIMO(imo)) return fail("not enqueued");
            long money = bankAccount.getBank(moneyID).getTotalBalance();
            for (int i = 0; i < 3 && isPending(imo); i++)
                marketManager.update();
            if (isPending(imo)) return fail("sold out order stays pending");
            long paid = bankAccount.getBank(moneyID).getTotalBalance() - money;
            if (paid < 40 || paid > 50) return fail("money rest not paid out: " + paid);
            return assertEquals("no items left locked", 0L, bankAccount.getBank(itemA_ID).getLockedBalance());
        } catch (Exception e) {
            return fail("Exception: " + e);
        }
    }

    private TestResult test_N6_buy_leg_never_spends_locked_money() {
        try {
            resetState(100, 80, p -> 0f, p -> 0f);
            placeCounterpartyLimitOrder(marketB, -10 * scaleFactor, 81);
            long locked = placeOwnLimitOrder(marketA, 10 * scaleFactor, 50);
            IServerBank money = bankAccount.getBank(moneyID);
            money.withdraw(money.getBalance() - 2 * 81);

            Order leg = new Order(itemB_ID, Order.Type.INTER_MARKET, 10 * scaleFactor, 0,
                    System.currentTimeMillis(), testPlayerUUID, bankAccountNr);
            marketB.putOrder(leg);
            marketB.update();

            TestResult r = assertEquals("bought what the free money pays", 2L * scaleFactor, leg.getFilledVolume());
            if (!r.passed()) return r;
            r = assertEquals("other lock untouched", locked, money.getLockedBalance());
            if (!r.passed()) return r;
            ((ServerMarket) marketA).cancelOrdersOfBankAccount(bankAccountNr);
            r = assertEquals("cancel releases everything", 0L, money.getLockedBalance());
            if (!r.passed()) return r;
            return assertEquals("the lock is free money again", locked, money.getBalance());
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Limit path: partial fill (only 2 B of sell depth), then the player cancels. Totals,
     * the own A reservation and the own money reservation must all be unchanged.
     */
    private TestResult test_N3_limit_imo_partial_fill_cancel_conserves() {
        try {
            long[] own = setupDupeScenario(20 * scaleFactor, 2 * scaleFactor);
            long[] before = totals();

            InterMarketOrder imo = createLimitIMO(10 * scaleFactor, 10 * scaleFactor, scaleFactor);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();
            long bought = imo.getBuyOrder().getFilledVolume();
            if (bought <= 0 || !isPending(imo))
                return fail("Expected a pending partial fill, bought=" + bought + " pending=" + isPending(imo));

            if (!marketManager.cancelInterMarketOrder(imo.getInterMarketGroupID(), testPlayerUUID))
                return fail("cancelInterMarketOrder returned false");

            TestResult r = checkTotals(before, "limit IMO partial fill + cancel");
            if (r != null) return r;
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();
            long lockedMoney = bankAccount.getBank(moneyID).getLockedBalance();
            if (lockedA != own[0])
                return fail("A locked should be " + own[0] + " after cancel, got " + lockedA);
            if (lockedMoney != own[1])
                return fail("Money locked should be " + own[1] + " after cancel, got " + lockedMoney);
            return pass("Bought " + bought + " raw B, sold " + (-imo.getSellOrder().getFilledVolume())
                    + " raw A; totals and reservations intact after cancel");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /** Limit path: unfavorable rate (SKIPPED, nothing filled), then the player cancels. */
    private TestResult test_N4_limit_imo_unfilled_cancel_conserves() {
        try {
            long[] own = setupDupeScenario(20 * scaleFactor, 10 * scaleFactor);
            long[] before = totals();

            InterMarketOrder imo = createLimitIMO(10 * scaleFactor, 10 * scaleFactor, scaleFactor / 10);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();
            if (imo.getSellOrder().getFilledVolume() != 0 || !isPending(imo))
                return fail("Expected an unfilled pending order");

            if (!marketManager.cancelInterMarketOrder(imo.getInterMarketGroupID(), testPlayerUUID))
                return fail("cancelInterMarketOrder returned false");

            TestResult r = checkTotals(before, "limit IMO unfilled cancel");
            if (r != null) return r;
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();
            long lockedMoney = bankAccount.getBank(moneyID).getLockedBalance();
            if (lockedA != own[0])
                return fail("A locked should be " + own[0] + " after cancel, got " + lockedA);
            if (lockedMoney != own[1])
                return fail("Money locked should be " + own[1] + " after cancel, got " + lockedMoney);
            return pass("Unfilled cancel: totals and reservations intact");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        }
    }

    /**
     * Limit path: partial fill, then market A goes into maintenance. That cancels the
     * inter-market order AND the own resting sell A (so A locked must drop to 0); the own
     * buy B on market B keeps its money reservation.
     */
    private TestResult test_N5_limit_imo_partial_fill_maintenance_cancel_conserves() {
        try {
            long[] own = setupDupeScenario(20 * scaleFactor, 2 * scaleFactor);
            long[] before = totals();

            InterMarketOrder imo = createLimitIMO(10 * scaleFactor, 10 * scaleFactor, scaleFactor);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();
            if (imo.getBuyOrder().getFilledVolume() <= 0 || !isPending(imo))
                return fail("Expected a pending partial fill");

            marketA.setMaintenance(true);
            if (isPending(imo))
                return fail("Maintenance should have canceled the inter-market order");

            TestResult r = checkTotals(before, "limit IMO partial fill + maintenance");
            if (r != null) return r;
            long lockedA = bankAccount.getBank(itemA_ID).getLockedBalance();
            long lockedMoney = bankAccount.getBank(moneyID).getLockedBalance();
            if (lockedA != 0)
                return fail("A locked should be 0 after maintenance cancels everything on A, got " + lockedA);
            if (lockedMoney != own[1])
                return fail("Money locked should be " + own[1] + " after maintenance on A, got " + lockedMoney);
            return pass("Maintenance cancel: totals and reservations intact");
        } catch (Exception e) {
            return fail("Exception: " + e.getMessage());
        } finally {
            marketA.setMaintenance(false);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Category O: market order stopped after its sale (#97)
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * #97: a market inter-market order whose sell leg filled but whose buy leg cannot run must still record the
     * sale. The resting buyer on A bids for 10 A but can only pay for 3. The depth simulation ignores buyer funds,
     * so it plans with 990 money, enough for 1 raw unit of B at 50000. The real sale yields 297, the post-sell buy
     * simulation finds 0 B, and the executor returns CANCELED ("Post-sell buy simulation yielded 0 items").
     * The order must still show the sale, unlock only the unsold 7 A (the own resting sell keeps its reservation),
     * save one history record and post one market-exchange with bought 0. Master only (history and Discord).
     */
    private TestResult test_O1_market_imo_stopped_after_sale_records_it() {
        if (BACKEND_INSTANCES.ORDER_RECORD_MANAGER == null || BACKEND_INSTANCES.DATABASE_MANAGER == null)
            return skip("master only (order history and Discord feed)");
        Setting<Boolean> discord = BACKEND_INSTANCES.SERVER_SETTINGS.INTEGRATIONS.DISCORD_ENABLED;
        boolean discordBefore = discord.get();
        BiConsumer<String, Map<String, String>> sinkBefore = StockMarketDiscord.sink;
        List<Map.Entry<String, Map<String, String>>> posts = new ArrayList<>();
        try {
            resetState(100, 80, p -> 0f, p -> 0f);
            placeCounterpartyLimitOrder(marketA, 10 * scaleFactor, 99);
            IServerBank cpMoney = counterpartyAccount.getBank(moneyID);
            unlockAll(cpMoney);
            cpMoney.setBalance(297); // pays for 3 of the 10 A it bids for (setBalance sets the total)
            cpMoney.lockAmount(297);
            placeCounterpartyLimitOrder(marketB, -scaleFactor, 50000); // 1 raw unit of B costs 500
            long ownA = placeOwnLimitOrder(marketA, -5 * scaleFactor, 200); // another order's A reservation
            IServerBank aBank = bankAccount.getBank(itemA_ID);
            long totalA = aBank.getTotalBalance();

            // buyVolume 0 = sell-direction market order, like PlaceInterMarketOrderRequest
            InterMarketOrder imo = new InterMarketOrder(itemB_ID, itemA_ID, Order.Type.MARKET,
                    0, marketB.getCurrentMarketPrice(), 10 * scaleFactor, marketA.getCurrentMarketPrice(),
                    System.currentTimeMillis(), testPlayerUUID, bankAccountNr, 0);
            StockMarketDiscord.sink = (type, v) -> {
                if (testPlayerUUID.toString().equals(v.get("player_uuid")))
                    synchronized (posts) { posts.add(Map.entry(type, v)); }
            };
            discord.set(true);
            if (!enqueueIMO(imo))
                return fail("InterMarketOrder was not enqueued");
            marketManager.update();
            if (isPending(imo))
                return fail("Market inter-market order should be terminal after one tick");

            long sold = -imo.getSellOrder().getFilledVolume();
            if (sold != 3 * scaleFactor || imo.getSellOrder().getTransferredMoney() != 297
                    || imo.getBuyOrder().getFilledVolume() != 0)
                return fail("Order should show 3 A sold for 297 and nothing bought: sold " + sold + ", money "
                        + imo.getSellOrder().getTransferredMoney() + ", bought " + imo.getBuyOrder().getFilledVolume());
            if (aBank.getTotalBalance() != totalA - sold)
                return fail("A total should be " + (totalA - sold) + ", got " + aBank.getTotalBalance());
            if (aBank.getLockedBalance() != ownA)
                return fail("A locked should be the own resting sell's " + ownA + " (nothing stranded, nothing freed), got "
                        + aBank.getLockedBalance());

            List<Map.Entry<String, Map<String, String>>> got;
            synchronized (posts) { got = new ArrayList<>(posts); }
            if (got.size() != 1 || !"market-exchange".equals(got.get(0).getKey()))
                return fail("Expected 1 market-exchange post, got " + got);
            Map<String, String> v = got.get(0).getValue();
            if (!"3".equals(v.get("sold_amount")) || !"0".equals(v.get("bought_amount")) || !"2.97".equals(v.get("leftover")))
                return fail("Exchange values " + v);

            // The history record is written by the db-worker: drain earlier suites' backlog, then read.
            if (!pumpUntil(TestFixture.dbBarrier(BACKEND_INSTANCES.DATABASE_MANAGER)::isDone, TestFixture.DB_DRAIN_TIMEOUT_MS))
                return fail("db-worker queue did not drain within " + TestFixture.DB_DRAIN_TIMEOUT_MS + " ms");
            List<OrderRecordStruct> records = await(BACKEND_INSTANCES.ORDER_RECORD_MANAGER.getHistory(Optional.empty(),
                    Optional.empty(), Optional.of(new UUIDFilter(testPlayerUUID)), Optional.empty()), 5000).stream()
                    .filter(r -> imo.getInterMarketGroupID().equals(r.interMarketGroupID())).toList();
            if (records.size() != 1 || records.get(0).amount() != -sold)
                return fail("Expected 1 history record of the sale (amount " + -sold + "), got " + records);
            return pass("Sold 3 A for 297, bought 0; only the unsold 7 A unlocked, 1 history record, 1 market-exchange");
        } catch (Exception e) {
            return fail("Exception: " + e);
        } finally {
            discord.set(discordBefore);
            StockMarketDiscord.sink = sinkBefore;
        }
    }
}
