package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.investment.InvestmentAccount;
import net.kroia.stockmarket.investment.InvestmentAdminAction;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentStatistics;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * SM-433: investment accounts on a fixture market: transfers (with ledger rows and the lock), market orders (cap, no
 * flip), liquidation in isolated and cross mode (with a shortfall and with an empty book), margin call once per
 * crossing, and {@code closeInvestmentAccount}. The engine is stepped by hand: {@code market.update()} then
 * {@link InvestmentManager#tick()}, as the server tick does.
 */
public class InvestmentTestSuite extends TestSuite
{
    private static StockMarketModBackend.ServerInstances backend;

    /** Called by DevBootstrap on the master. */
    public static void setBackend(StockMarketModBackend.ServerInstances b) { backend = b; }

    private static final long PRICE = 10000;     // raw, 100.00 per item
    private static final long BANK_MONEY = 10_000_000;

    private final TestFixture fixture = new TestFixture("investment");
    private IServerMarket market;
    private ItemID item;
    private InvestmentManager manager;
    private int scale;
    private Boolean enabledBefore;
    private String leveragesBefore;
    private Long oiFactorBefore;
    private Float profitThresholdBefore;

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INVESTMENT; }

    @Override
    public void registerTests()
    {
        addTest("transfer_bankAndMain_writesLedgerRows", () -> {
            try { return test_transferBank(); } catch (Exception e) { return fail("Exception: " + e); }
        });
        addTest("transfer_lockedBank_refused", this::test_transferLocked);
        addTest("transfer_isolated_onlyFreePart", this::test_transferIsolated);
        addTest("marketOrder_cappedByMarginTimesLeverage", this::test_orderCapped);
        addTest("marketOrder_reduce_noFlip", this::test_reduceNoFlip);
        addTest("marketOrder_settingsFixedWhileOpen", this::test_settingsLocked);
        addTest("liquidation_isolated_shortfall", this::test_liquidationIsolated);
        addTest("liquidation_cross_emptyBook_closedAtLastPrice", this::test_liquidationCrossEmptyBook);
        addTest("marginCall_oncePerCrossing", this::test_marginCall);
        addTest("closeInvestmentAccount_paysOut", this::test_closeAccount);
        // SM-434: resting orders
        addTest("limitEntry_reservesMargin_fills", () -> scratch(this::test_limitEntry));
        addTest("takeProfit_fills_trimmedAfterPartialClose", () -> scratch(this::test_takeProfit));
        addTest("takeProfit_refusedWhileCloseIsPending", () -> scratch(this::test_takeProfitWhilePending)); // SM-554
        addTest("stopLoss_rangeChecked_triggersClose", () -> scratch(this::test_stopLoss));
        addTest("pendingEntry_slAndTp_survivesSaveLoad_placedOnFill", () -> scratch(this::test_pendingAttachments)); // SM-498
        addTest("marketOrder_withSlAndTp_bothPlacedDespiteCooldown", () -> scratch(this::test_marketOrderSlTp)); // SM-513
        addTest("stopLoss_pastThePrice_closesAtOnce", () -> scratch(this::test_stopLossPastPrice)); // SM-498
        addTest("maintenance_stopLossAndLiquidationStillClose_tpAndEntryWait", () -> scratch(this::test_closedTriggers)); // SM-499
        addTest("closedMarket_reachedStopLossRefused", () -> scratch(this::test_closedReachedStop)); // SM-538
        addTest("closeOnly_onlyReducingOrders", () -> scratch(this::test_closeOnly));
        addTest("maintenance_restingOrdersPlacedAgain", () -> scratch(this::test_maintenance));
        addTest("restart_restingOrdersPlacedAgain_crashBeforeSave", () -> scratch(this::test_restart));
        // SM-435: history, statistics, profit snapshots, events
        addTest("history_closedByPlayer_rowAndPercent", () -> scratch(this::test_historyPlayer));
        addTest("history_closedByTakeProfit", () -> scratch(this::test_historyTakeProfit));
        addTest("history_closedByStopLoss_event", () -> scratch(this::test_historyStopLoss));
        addTest("history_liquidated_eventUnreadOffline", () -> scratch(this::test_historyLiquidation));
        addTest("history_settlement_keptAfterPayout", () -> {
            try { return test_historySettlement(); } catch (Exception e) { return fail("Exception: " + e); }
        });
        addTest("profitSnapshot_atCloseAndByTimer", () -> scratch(this::test_profitSnapshots));
        addTest("profitSnapshot_thinnedInTiers", () -> scratch(this::test_profitThinning));
        addTest("statistics_currentValueTime_sameForRepeatedRequests", () -> scratch(this::test_statisticsLiveTime));
        addTest("history_tables_saveLoadPaged", () -> scratch(this::test_historySaveLoad));
        // SM-436: settings, limits, settlement, market events, monitoring
        addTest("limit_maxOrderVolume_perOrder", () -> scratch(this::test_maxOrderVolume));
        addTest("limit_openInterestCap_cutAndRefused", () -> scratch(this::test_openInterestCap));
        addTest("limit_marketLeverages_useDefaultWhenMissing", () -> scratch(this::test_marketLeverages));
        addTest("limit_removedLeverage_keptButNotEnlarged", () -> scratch(this::test_removedLeverage));
        addTest("limit_investmentNotAllowed_closeOnly", () -> scratch(this::test_notAllowed));
        addTest("limit_companyShare_neverTradable", this::test_companyShare);
        addTest("marketClosed_ordersRejected_liquidationWaits", () -> scratch(this::test_marketClosed));
        addTest("marketSettings_saveLoad_missingIsDefault", this::test_marketSettingsSaveLoad);
        addTest("settlement_featureOff_affectedListAndPayout", () -> scratch(this::test_settlementFeatureOff));
        addTest("settlement_currencyChange_blockedUntilRestart", () -> scratch(this::test_settlementCurrency));
        addTest("settlement_payoutFailed_flaggedMoneyKept", () -> scratch(this::test_payoutFailed));
        addTest("wrongItem_positionFrozen_acceptPaysAtLastPrice", () -> scratch(this::test_wrongItemPosition)); // SM-256
        addTest("untrustedSlave_transferOrderClose_refusedMoneyUnchanged", () -> scratch(this::test_untrustedSlave));
        addTest("marketDeleted_closedAtLastPrice", () -> scratch(this::test_marketDeleted));
        addTest("itemIdMerged_positionFollows_orClosed", () -> scratch(this::test_itemIdMerged));
        addTest("itemIdMerged_pendingAtLoad_positionsKept", () -> scratch(this::test_itemIdMergedOnLoad)); // SM-449
        addTest("itemIdRemoved_closedAtLastPrice", () -> scratch(this::test_itemIdRemoved));
        addTest("virtualBank_realizedPlusShortfall_alerts", () -> scratch(this::test_virtualBank));
        // SM-443: admin actions
        addTest("admin_closePosition_atLastPrice_eventAndAudit", () -> scratch(this::test_adminClose));
        addTest("admin_cancelOrder_andStopLoss", () -> scratch(this::test_adminCancel));
        addTest("admin_locks_blockPlayer_liquidationRuns", () -> scratch(this::test_adminLocks));
        addTest("admin_editBalances_createsAndRemovesMoney", () -> scratch(this::test_adminEdit));
        addTest("admin_payOut_closesAndPaysBank_lockStays", () -> scratch(this::test_adminPayOut));
        addTest("admin_clear_deletesWithoutPayout", () -> scratch(this::test_adminClear));
        addTest("admin_save_rejectedAsAWhole", () -> scratch(this::test_adminRejected));
        // SM-454..457: audit data
        addTest("audit_actor_onEventsAndFills", () -> scratch(this::test_auditActor));
        addTest("audit_closedPosition_leverageAndMode", () -> scratch(this::test_auditClosedMode));
        addTest("audit_adminBalanceEdit_amountAndExtra", () -> scratch(this::test_auditAdminNumbers));
        addTest("audit_adminPayOut_ledgerNamesAdmin", () -> scratch(this::test_auditPayoutActor));
        addTest("admin_request_permissionAndAnswer", () -> scratch(this::test_adminRequest));
    }

    @Override
    public void setup()
    {
        if (backend == null || backend.INVESTMENT_MANAGER == null)
            throw new RuntimeException("InvestmentTestSuite requires the master backend");
        fixture.setBackend(backend);
        manager = backend.INVESTMENT_MANAGER;
        scale = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        enabledBefore = backend.SERVER_SETTINGS.INVESTMENT.ENABLED.get();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
        // SM-436: known global values for the limit tests, restored in teardown
        leveragesBefore = backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get();
        oiFactorBefore = backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.get();
        profitThresholdBefore = backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_THRESHOLD.get();
        backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set("1,2,3,5,10");
        backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(1000L);
        market = fixture.createMarket("inv");
        item = market.getItemID();
    }

    @Override
    public void teardown()
    {
        if (market != null)
        {
            market.test_clearOrderbook();
            market.test_clearIncomingOrderBuffers();
        }
        fixture.cleanup(); // deletes the accounts: BankSystem calls closeInvestmentAccount for each
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(enabledBefore);
        backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set(leveragesBefore);
        backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(oiFactorBefore);
        backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_THRESHOLD.set(profitThresholdBefore);
        market = null;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private void resetMarket(boolean depth, long price)
    {
        market.test_setDefaultVolumeProviderFunction(depth ? p -> 50f / scale : p -> 0f);
        market.test_setCurrentMarketPrice(price);
        market.test_clearOrderbook();
        market.test_clearIncomingOrderBuffers();
        market.test_resetVirtualOrderBookVolume();
    }

    /** A fresh bank account with money, and {@code main} moved into its main balance. */
    private int account(long main)
    {
        IServerBankAccount account = fixture.createBankAccount("trader");
        account.createBank(currency(), BANK_MONEY);
        int nr = account.getAccountNumber();
        if (main > 0 && manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, main, null) != Result.SUCCESS)
            throw new IllegalStateException("deposit failed");
        return nr;
    }

    private ItemID currency()
    {
        return backend.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID();
    }

    private long bank(int nr)
    {
        return backend.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(nr).getBank(currency()).getTotalBalance();
    }

    private InvestmentAccount.ItemState state(int nr)
    {
        InvestmentAccount a = manager.getAccount(nr);
        return a == null ? null : a.items.get(item);
    }

    /** One server tick of the parts that matter: market matching, then the engine step. */
    private void step(int times)
    {
        for (int i = 0; i < times; i++)
        {
            market.update();
            manager.tick();
        }
    }

    // SM-512: pump instead of blocking the server thread (client keepalive timeout in mp)
    private <T> T awaitPumped(CompletableFuture<T> f) throws Exception
    {
        if (!pumpUntil(f::isDone, 30_000))
            throw new TimeoutException("future not done after 30 s");
        return f.get();
    }

    private List<TransactionLogRecord> rows(int nr) throws Exception
    {
        return awaitPumped(BankSystemModBackend.getTransactionLogManager().getByAccount(nr, 0));
    }

    // ── tests ────────────────────────────────────────────────────────────────

    private TestResult test_transferBank() throws Exception
    {
        int nr = account(0);
        if (manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, 300_000, null) != Result.SUCCESS) return fail("deposit refused");
        if (bank(nr) != BANK_MONEY - 300_000 || manager.getAccount(nr).mainBalance != 300_000) return fail("deposit amounts wrong");
        if (manager.transfer(nr, TransferKind.MAIN_TO_BANK, null, 120_000, null) != Result.SUCCESS) return fail("withdraw refused");
        if (bank(nr) != BANK_MONEY - 180_000 || manager.getAccount(nr).mainBalance != 180_000) return fail("withdraw amounts wrong");
        if (manager.transfer(nr, TransferKind.MAIN_TO_BANK, null, 999_999, null) != Result.NOT_ENOUGH_MONEY) return fail("over-withdraw allowed");
        List<TransactionLogRecord> rows = rows(nr);
        boolean out = rows.stream().anyMatch(r -> r.type() == LedgerType.BANK_TO_INVESTMENT && r.amount() == 300_000);
        boolean in = rows.stream().anyMatch(r -> r.type() == LedgerType.INVESTMENT_TO_BANK && r.amount() == 120_000);
        if (!out || !in) return fail("ledger rows missing: out=" + out + " in=" + in + " rows=" + rows.size());
        return pass("bank <-> main balance moves the money and writes both ledger rows");
    }

    private TestResult test_transferLocked()
    {
        int nr = account(100_000);
        var banks = backend.BANK_SYSTEM_API.getServerBankManager().getSync();
        banks.setAccountFrozen(nr, true, LedgerActor.system());
        try {
            if (manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, 1000, null) != Result.BANK_LOCKED) return fail("deposit not refused");
            if (manager.transfer(nr, TransferKind.MAIN_TO_BANK, null, 1000, null) != Result.BANK_LOCKED) return fail("withdraw not refused");
            resetMarket(true, PRICE);
            if (manager.placeMarketOrder(nr, item, 100, false, 1, null) != Result.BANK_LOCKED) return fail("order not refused");
        } finally {
            banks.setAccountFrozen(nr, false, LedgerActor.system());
        }
        manager.getAccount(nr).locked = true;
        try {
            if (manager.transfer(nr, TransferKind.MAIN_TO_BANK, null, 1000, null) != Result.ACCOUNT_LOCKED) return fail("investment lock ignored");
        } finally {
            manager.getAccount(nr).locked = false;
        }
        return pass("a locked bank account or investment account refuses transfers and orders");
    }

    private TestResult test_transferIsolated()
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        if (manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 200_000, null) != Result.NOT_ENOUGH_MONEY) return fail("over-move allowed");
        if (manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 40_000, null) != Result.SUCCESS) return fail("move refused");
        if (manager.getAccount(nr).mainBalance != 60_000 || state(nr).isolatedBalance != 40_000) return fail("move amounts wrong");
        // Open 1x for (almost) the whole pool: only the free part can move back.
        if (manager.placeMarketOrder(nr, item, 10 * scale, true, 1, null) != Result.SUCCESS) return fail("order refused");
        step(2);
        long free = 40_000 - InvestmentMathTestHelper.required(state(nr));
        if (manager.transfer(nr, TransferKind.ISOLATED_TO_MAIN, item, free + 1000, null) != Result.NOT_ENOUGH_MONEY)
            return fail("moved more than the free part back");
        return pass("only the free part of an isolated pool moves back");
    }

    private TestResult test_orderCapped()
    {
        resetMarket(true, PRICE);
        int nr = account(0);
        manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, 50_000, null);
        if (manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null) != Result.SUCCESS) return fail("move refused");
        if (manager.placeMarketOrder(nr, item, 1000L * scale, true, 2, null) != Result.SUCCESS) return fail("order refused");
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position opened");
        if (s.pendingOrder != null) return fail("order still pending");
        if (s.entryValue > 20_000) return fail("opened " + s.entryValue + " > balance 10000 x leverage 2");
        if (s.entryValue < 15_000) return fail("cap too strict: " + s.entryValue);
        if (s.isolatedBalance != 10_000) return fail("opening changed the balance: " + s.isolatedBalance);
        // Short side: capped by volume at the current price.
        resetMarket(true, PRICE);
        int nr2 = account(20_000);
        if (manager.placeMarketOrder(nr2, item, -1000L * scale, false, 3, null) != Result.SUCCESS) return fail("short refused");
        step(2);
        long size = manager.getAccount(nr2).items.get(item).size;
        if (size >= 0 || Math.abs(size) > 60_000L * scale / PRICE) return fail("short size " + size + " not capped to 60000 / price");
        return pass("long capped by walking the book, short by volume; available x leverage");
    }

    private TestResult test_reduceNoFlip()
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        long size = state(nr).size;
        if (size <= 0) return fail("no long opened");
        if (manager.placeMarketOrder(nr, item, -10L * size, false, 1, null) != Result.SUCCESS) return fail("reduce refused");
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size != 0 || s.entryValue != 0) return fail("expected flat, size=" + s.size);
        return pass("an order larger than the position closes it and stops");
    }

    private TestResult test_settingsLocked()
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        if (manager.placeMarketOrder(nr, item, scale, false, 7, null) != Result.LEVERAGE_NOT_ALLOWED) return fail("leverage 7 allowed");
        manager.placeMarketOrder(nr, item, scale, false, 2, null);
        step(2);
        if (manager.placeMarketOrder(nr, item, scale, false, 3, null) != Result.SETTINGS_LOCKED) return fail("leverage changed while open");
        if (manager.placeMarketOrder(nr, item, scale, true, 2, null) != Result.SETTINGS_LOCKED) return fail("mode changed while open");
        return pass("mode and leverage are fixed while a position exists");
    }

    private TestResult test_liquidationIsolated()
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
        manager.placeMarketOrder(nr, item, 1000L * scale, true, 10, null);
        step(2);
        if (state(nr).size <= 0) return fail("no position opened");
        long shortfallBefore = manager.getShortfall(item);
        market.test_setCurrentMarketPrice(PRICE / 2); // -50 % at 10x: loss ~5x the balance
        manager.tick();
        if (!state(nr).liquidating) return fail("not liquidating at a loss of " + state(nr).size);
        step(10);
        InvestmentAccount.ItemState s = state(nr);
        if (s != null && s.size != 0) return fail("position not closed, size=" + s.size);
        if (s != null && (s.isolatedBalance != 0 || s.liquidating)) return fail("balance " + s.isolatedBalance + " liquidating " + s.liquidating);
        if (manager.getShortfall(item) <= shortfallBefore) return fail("no shortfall recorded");
        if (manager.getAccount(nr).mainBalance != 90_000) return fail("isolated liquidation touched the main balance");
        return pass("isolated liquidation closes the position, empties the pool and records the shortfall");
    }

    private TestResult test_liquidationCrossEmptyBook()
    {
        resetMarket(true, PRICE);
        int nr = account(20_000);
        manager.placeMarketOrder(nr, item, 1000L * scale, false, 5, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position opened");
        long size = s.size, entry = s.entryValue;
        resetMarket(false, PRICE * 75 / 100); // empty book, -25 % at 5x: loss beyond the liquidation level
        manager.tick();
        if (!s.liquidating) return fail("not liquidating");
        step(3);
        if (s.size != 0) return fail("cross position not closed on an empty book, size=" + s.size + " liquidating=" + s.liquidating);
        long expected = net.kroia.stockmarket.investment.InvestmentMath.unrealized(size, entry, market.getCurrentMarketPrice(), scale);
        InvestmentAccount a = manager.getAccount(nr);
        long main = a == null ? 0 : a.mainBalance;
        if (main != Math.max(0, 20_000 + expected)) return fail("expected main " + Math.max(0, 20_000 + expected) + ", got " + main);
        return pass("cross liquidation on an empty book closes at the last price");
    }

    private TestResult test_marginCall()
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
        manager.placeMarketOrder(nr, item, 1000L * scale, true, 5, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        long entryPrice = s.entryValue * scale / s.size;
        // A loss of ~80 % of the pool: margin call (75 %), no liquidation (95 %).
        market.test_setCurrentMarketPrice(entryPrice - (8_000L * scale / s.size));
        manager.tick();
        if (!s.marginCalled || s.liquidating) return fail("expected a margin call only, called=" + s.marginCalled + " liq=" + s.liquidating);
        market.test_setCurrentMarketPrice(entryPrice);
        manager.tick();
        if (s.marginCalled) return fail("flag not cleared above the level");
        return pass("margin call below the level, cleared above it");
    }

    private TestResult test_closeAccount()
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 30_000, null);
        manager.placeMarketOrder(nr, item, 1000L * scale, true, 2, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        long profit = InvestmentMathTestHelper.unrealizedAt(s, market.getCurrentMarketPrice(), scale);
        net.kroia.stockmarket.StockMarketMod.getAPI().getIntegration().closeInvestmentAccount(nr);
        if (manager.getAccount(nr) != null) return fail("account still there");
        long expected = BANK_MONEY + profit;
        if (bank(nr) != expected) return fail("bank " + bank(nr) + " expected " + expected);
        return pass("closeInvestmentAccount closes at the last price and pays everything into the bank");
    }

    // ── SM-434: resting orders ───────────────────────────────────────────────

    /** Test body on scratch accounts; the accounts it lists are dropped afterwards so their orders leave the book. */
    private interface Scratch { TestResult run(List<Integer> accounts) throws Exception; }

    private TestResult scratch(Scratch body)
    {
        List<Integer> accounts = new java.util.ArrayList<>();
        try {
            return body.run(accounts);
        } catch (Exception e) {
            return fail("Exception: " + e);
        } finally {
            for (int nr : accounts) manager.test_removeAccount(nr);
        }
    }

    /** Investment orders in the book or its input buffers. */
    private List<Order> bookCopies()
    {
        List<Order> list = new java.util.ArrayList<>(market.getLimitOrders());
        list.addAll(((ServerMarket) market).getIncomingOrders());
        return list.stream().filter(Order::isInvestmentOrder).toList();
    }

    /** A bot market order (the other side of a fill). */
    private void botOrder(long volume)
    {
        market.putOrder(new Order(item, Order.Type.MARKET, volume, 0, 0));
    }

    private InvestmentSnapshot.Item snap(int nr)
    {
        return manager.snapshot(nr).items().stream().filter(i -> i.itemID().equals(item)).findFirst().orElse(null);
    }

    private TestResult test_limitEntry(List<Integer> accounts)
    {
        resetMarket(false, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        long vol = 10L * scale;
        if (manager.placeLimitOrder(nr, item, vol, 9500, false, 2, null) != Result.SUCCESS) return fail("entry refused");
        long reserve = InvestmentMath.entryReserve(vol, 9500, 2, scale);
        if (manager.snapshot(nr).crossAvailable() != 100_000 - reserve) return fail("reserve not held: available " + manager.snapshot(nr).crossAvailable());
        if (manager.placeLimitOrder(nr, item, -scale, 10500, false, 2, null) != Result.WRONG_DIRECTION) return fail("entry against the pending entry allowed");
        if (manager.placeLimitOrder(nr, item, 20L * scale, 9000, false, 2, null) != Result.NOT_ENOUGH_MONEY) return fail("reserve beyond the free money allowed");
        if (manager.placeLimitOrder(nr, item, scale, 9000, true, 2, null) != Result.SETTINGS_LOCKED) return fail("mode changed while an entry rests");
        step(1);
        if (bookCopies().size() != 1) return fail("expected one copy in the book, got " + bookCopies().size());
        botOrder(-vol);
        step(1);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size != vol) return fail("entry not filled, size=" + s.size);
        if (s.entryValue != InvestmentMath.marketValue(vol, 9500, scale)) return fail("entry value " + s.entryValue);
        if (!s.orders.isEmpty() || !bookCopies().isEmpty()) return fail("filled entry still listed");
        InvestmentSnapshot snap = manager.snapshot(nr);
        long required = InvestmentMath.requiredMargin(s.entryValue, 2);
        if (snap.crossRequired() != required || snap.crossAvailable() != InvestmentMath.available(100_000, 100_000 + snap.crossUnrealized(), required))
            return fail("reserve not turned into the position's margin: required " + snap.crossRequired());
        return pass("a limit entry reserves its margin, refuses the other direction and opens the position when filled");
    }

    private TestResult test_takeProfit(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 6L * scale, false, 1, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size != 6L * scale) return fail("position not opened, size=" + s.size);
        resetMarket(false, PRICE);
        if (manager.placeTakeProfit(nr, item, 2L * scale, 10500, null) != Result.SUCCESS) return fail("take profit 1 refused");
        if (manager.placeTakeProfit(nr, item, 4L * scale, 11000, null) != Result.SUCCESS) return fail("take profit 2 refused");
        if (manager.placeTakeProfit(nr, item, 1, 12000, null) != Result.EXCEEDS_POSITION) return fail("take profits beyond the position allowed");
        if (manager.placeLimitOrder(nr, item, -scale, 10500, false, 1, null) != Result.WRONG_DIRECTION) return fail("entry against the position allowed");
        step(1);
        long realizedBefore = s.realizedProfit;
        botOrder(2L * scale); // lifts the lowest ask: take profit 1
        step(1);
        if (s.size != 4L * scale) return fail("take profit 1 not filled, size=" + s.size);
        if (s.realizedProfit <= realizedBefore) return fail("take profit realized no profit");
        if (s.orders.size() != 1 || s.orders.get(0).volume != -4L * scale) return fail("expected take profit 2 left");
        // Partial close by hand: the take profits shrink to what is left of the position.
        resetMarket(true, PRICE); // also drops the book copy: placed again by the engine step
        if (manager.placeMarketOrder(nr, item, -scale, false, 1, null) != Result.SUCCESS) return fail("partial close refused");
        if (s.orders.get(0).volume != -3L * scale) return fail("take profit not trimmed at once: " + s.orders.get(0).volume);
        step(2);
        if (s.size != 3L * scale) return fail("partial close not filled, size=" + s.size);
        List<Order> copies = bookCopies();
        if (copies.size() != 1 || copies.get(0).getRemainingVolume() != -3L * scale) return fail("book copy not the trimmed order: " + copies);
        if (manager.closePosition(nr, item, null) != Result.SUCCESS) return fail("close refused");
        step(2);
        if (s.size != 0) return fail("not flat, size=" + s.size);
        if (!s.orders.isEmpty() || !bookCopies().isEmpty()) return fail("flat position kept orders");
        return pass("take profits fill, never exceed the position, shrink with a partial close and vanish when flat");
    }

    /** SM-554: the close and a marketable take profit would both fill and open a position the other way. */
    private TestResult test_takeProfitWhilePending(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        long size = state(nr).size;
        if (size <= 0) return fail("no long opened");
        if (manager.placeMarketOrder(nr, item, -size, false, 1, null) != Result.SUCCESS) return fail("close refused");
        Result tp = manager.placeTakeProfit(nr, item, size, PRICE - 500, null);
        if (tp != Result.ORDER_PENDING) return fail("take profit while the close is pending: " + tp);
        step(2);
        if (state(nr).size != 0) return fail("expected flat, size=" + state(nr).size);
        return pass("no take profit while a market order is pending");
    }

    private TestResult test_stopLoss(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
        manager.placeMarketOrder(nr, item, scale, true, 2, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position opened");
        long price = market.getCurrentMarketPrice();
        long liq = snap(nr).liquidationPrice();
        if (liq <= 0 || liq >= price) return fail("liquidation price " + liq + " not below " + price);
        if (manager.setStopLoss(nr, item, liq) != Result.INVALID_PRICE) return fail("stop at the liquidation price allowed");
        if (manager.setStopLoss(nr, item, liq - 1) != Result.INVALID_PRICE) return fail("stop beyond the liquidation price allowed");
        if (manager.setStopLoss(nr, item, price - 500) != Result.SUCCESS) return fail("valid stop refused");
        if (manager.setStopLoss(nr, item, 0) != Result.SUCCESS || s.stopLoss != 0) return fail("stop not removed");
        manager.setStopLoss(nr, item, price - 500);
        market.test_setCurrentMarketPrice(price - 300);
        manager.tick();
        if (s.pendingOrder != null) return fail("triggered above the stop");
        market.test_setCurrentMarketPrice(price - 600);
        manager.tick();
        if (s.pendingOrder == null) return fail("stop not triggered at " + (price - 600));
        step(3);
        if (s.size != 0 || s.stopLoss != 0) return fail("stop did not close: size=" + s.size + " stop=" + s.stopLoss);
        return pass("a stop loss lies between liquidation and price and closes the position when reached");
    }

    /** SM-498: stop loss and take profit entered with a pending limit entry are saved with it and placed when it fills. */
    private TestResult test_pendingAttachments(List<Integer> accounts)
    {
        resetMarket(false, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        long vol = 2L * scale;
        if (manager.placeTakeProfit(nr, item, scale, 11000, null) != Result.NO_POSITION) return fail("take profit without entry or position allowed");
        if (manager.placeLimitOrder(nr, item, vol, 9500, false, 1, null) != Result.SUCCESS) return fail("entry refused");
        if (manager.setStopLoss(nr, item, 9600) != Result.INVALID_PRICE) return fail("stop above a long entry allowed");
        if (manager.setStopLoss(nr, item, 9000) != Result.SUCCESS) return fail("pending stop loss refused");
        if (manager.placeTakeProfit(nr, item, scale, 11000, null) != Result.SUCCESS) return fail("pending take profit refused");
        step(1);
        if (!manager.save() || !manager.test_reload()) return fail("save / load failed");
        InvestmentAccount.ItemState s = state(nr);
        if (s == null || s.entrySl != 9000 || s.entryTp != 11000 || s.entryTpAmount != scale) return fail("pending stop loss / take profit not saved");
        step(2);
        botOrder(-vol);
        step(2);
        s = state(nr);
        if (s.size != vol) return fail("entry not filled, size=" + s.size);
        if (s.stopLoss != 9000) return fail("stop loss not set on the fill: " + s.stopLoss);
        if (s.entrySl != 0 || s.entryTp != 0) return fail("pending values kept after the fill");
        InvestmentAccount.RestingOrder tp = s.orders.stream().filter(r -> r.takeProfit).findFirst().orElse(null);
        if (tp == null || tp.price != 11000 || tp.volume != -scale) return fail("take profit not placed on the fill");
        // cancelling the last entry drops the pending values
        int nr2 = account(100_000);
        accounts.add(nr2);
        manager.placeLimitOrder(nr2, item, vol, 9500, false, 1, null);
        manager.setStopLoss(nr2, item, 9000);
        manager.cancelOrder(nr2, item, state(nr2).orders.get(0).id);
        if (state(nr2) != null) return fail("cancelled entry left state behind: " + state(nr2).entrySl);
        return pass("a pending entry keeps its stop loss and take profit across a save/load and places both when it fills");
    }

    /**
     * SM-513: the screen places a take profit and a stop loss right after a market order opened the position. The
     * market order starts the player's trade cooldown, which used to refuse the take profit (TRADING_TOO_FAST).
     */
    private TestResult test_marketOrderSlTp(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        var cooldown = backend.SERVER_SETTINGS.MARKET.TRADE_COOLDOWN_MS;
        Long before = cooldown.get();
        cooldown.set(60_000L);
        try {
            java.util.UUID player = java.util.UUID.randomUUID();
            if (manager.placeMarketOrder(nr, item, 2L * scale, false, 1, player) != Result.SUCCESS) return fail("market order refused");
            step(2);
            InvestmentAccount.ItemState s = state(nr);
            if (s == null || s.size != 2L * scale) return fail("position not opened");
            Result tpResult = manager.placeTakeProfit(nr, item, scale, 11000, player);
            if (tpResult != Result.SUCCESS) return fail("take profit refused right after the market order: " + tpResult);
            if (manager.setStopLoss(nr, item, 9000) != Result.SUCCESS) return fail("stop loss refused");
            InvestmentAccount.RestingOrder tp = s.orders.stream().filter(r -> r.takeProfit).findFirst().orElse(null);
            if (tp == null || tp.price != 11000 || tp.volume != -scale) return fail("take profit not on the position");
            if (s.stopLoss != 9000) return fail("stop loss not on the position: " + s.stopLoss);
        } finally {
            cooldown.set(before);
        }
        return pass("a take profit placed right after a market order is not blocked by the trade cooldown, stop loss and take profit both exist");
    }

    /** SM-498: a stop loss set past the price (above for a long) closes the position at once. */
    private TestResult test_stopLossPastPrice(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position opened");
        resetMarket(true, market.getCurrentMarketPrice());
        if (manager.setStopLoss(nr, item, market.getCurrentMarketPrice() + 100) != Result.SUCCESS) return fail("stop above the price refused");
        step(3);
        if (s.size != 0 || s.stopLoss != 0) return fail("stop past the price did not close: size=" + s.size);
        return pass("a stop loss past the price triggers and closes the position");
    }

    /** SM-499: with the market closed, stop loss and liquidation close at the current price; take profit and entry wait. */
    private TestResult test_closedTriggers(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 4L * scale, false, 1, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position opened");
        resetMarket(false, PRICE);
        if (manager.placeTakeProfit(nr, item, scale, 10500, null) != Result.SUCCESS) return fail("take profit refused");
        if (manager.placeLimitOrder(nr, item, scale, 9000, false, 1, null) != Result.SUCCESS) return fail("entry refused");
        if (manager.setStopLoss(nr, item, 9500) != Result.SUCCESS) return fail("stop loss refused");
        step(1);
        ServerMarket sm = (ServerMarket) market;
        sm.setMaintenance(true);
        try {
            step(2);
            if (s.orders.size() != 2 || !bookCopies().isEmpty()) return fail("pending orders cancelled or kept in the book by the maintenance");
            // price up through the take profit: waits
            market.test_setCurrentMarketPrice(10600);
            step(2);
            if (s.size != 4L * scale || s.orders.size() != 2) return fail("take profit or entry acted while closed");
            // price down through the stop loss: closes at the current price, no order
            market.test_setCurrentMarketPrice(9400);
            step(2);
            if (s.size != 0 || s.pendingOrder != null) return fail("stop loss did not close while closed: size=" + s.size);
            if (!s.orders.isEmpty() || s.stopLoss != 0) return fail("orders / stop loss left after the close");
        } finally {
            sm.setMaintenance(false);
        }
        return pass("maintenance keeps pending orders; a stop loss closes at the current price, take profit and entries wait");
    }

    /** SM-538: on a closed market a reached stop loss is refused (it would close at the frozen price). */
    private TestResult test_closedReachedStop(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 4L * scale, false, 1, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position opened");
        resetMarket(true, PRICE);
        ServerMarket sm = (ServerMarket) market;
        sm.setMaintenance(true);
        try {
            if (manager.setStopLoss(nr, item, PRICE) != Result.MARKET_CLOSED) return fail("stop at the price accepted while closed");
            if (manager.setStopLoss(nr, item, PRICE + 100) != Result.MARKET_CLOSED) return fail("stop above the price accepted while closed");
            step(2);
            if (s.size != 4L * scale || s.stopLoss != 0) return fail("position changed: size=" + s.size + " stop=" + s.stopLoss);
            if (manager.setStopLoss(nr, item, PRICE - 500) != Result.SUCCESS) return fail("stop not yet reached refused while closed");
            if (manager.setStopLoss(nr, item, PRICE) != Result.MARKET_CLOSED || s.stopLoss != PRICE - 500) return fail("refusal changed the stop: " + s.stopLoss);
            if (manager.setStopLoss(nr, item, 0) != Result.SUCCESS || s.stopLoss != 0) return fail("stop not removed while closed");
        } finally {
            sm.setMaintenance(false);
        }
        if (manager.setStopLoss(nr, item, market.getCurrentMarketPrice() + 100) != Result.SUCCESS) return fail("reached stop refused on the open market");
        return pass("a reached stop loss is refused on a closed market and accepted on an open one");
    }

    private TestResult test_closeOnly(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size != 2L * scale) return fail("position not opened, size=" + s.size);
        if (manager.placeLimitOrder(nr, item, scale, 9000, false, 1, null) != Result.SUCCESS) return fail("entry refused");
        var settings = ((ServerMarket) market).getSettings();
        boolean before = settings.virtualOrderbookEnabled;
        settings.virtualOrderbookEnabled = false;
        try {
            if (manager.placeLimitOrder(nr, item, scale, 9000, false, 1, null) != Result.NOT_ALLOWED) return fail("entry on a close-only market");
            if (manager.placeMarketOrder(nr, item, scale, false, 1, null) != Result.NOT_ALLOWED) return fail("enlarging on a close-only market");
            manager.tick();
            if (s.orders.stream().anyMatch(r -> !r.takeProfit)) return fail("resting entry kept on a close-only market");
            if (manager.placeTakeProfit(nr, item, scale, 11000, null) != Result.SUCCESS) return fail("take profit refused");
            if (manager.placeMarketOrder(nr, item, -10L * scale, false, 1, null) != Result.SUCCESS) return fail("reducing refused");
        } finally {
            settings.virtualOrderbookEnabled = before;
        }
        return pass("a close-only market takes only reducing orders and drops resting entries");
    }

    private TestResult test_maintenance(List<Integer> accounts)
    {
        resetMarket(false, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        if (manager.placeLimitOrder(nr, item, 2L * scale, 9500, false, 1, null) != Result.SUCCESS) return fail("entry refused");
        step(1);
        if (bookCopies().size() != 1) return fail("copy not in the book");
        long available = manager.snapshot(nr).crossAvailable();
        try {
            market.setMaintenance(true);
            step(2);
            if (!bookCopies().isEmpty()) return fail("copy survived maintenance");
            InvestmentAccount.ItemState s = state(nr);
            if (s.orders.size() != 1 || s.orders.get(0).volume != 2L * scale) return fail("resting order lost in maintenance");
            if (manager.snapshot(nr).crossAvailable() != available) return fail("reserve released in maintenance");
            if (manager.placeLimitOrder(nr, item, scale, 9000, false, 1, null) != Result.MARKET_CLOSED) return fail("new order in maintenance");
        } finally {
            market.setMaintenance(false);
        }
        step(3);
        List<Order> copies = bookCopies();
        if (copies.size() != 1 || copies.get(0).getRemainingVolume() != 2L * scale || copies.get(0).getStartPrice() != 9500)
            return fail("expected the order back once, got " + copies);
        return pass("maintenance takes the copy out; the order is placed again when the market reopens");
    }

    private TestResult test_restart(List<Integer> accounts)
    {
        resetMarket(false, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        long vol = 4L * scale;
        if (manager.placeLimitOrder(nr, item, vol, 9500, false, 1, null) != Result.SUCCESS) return fail("entry refused");
        if (manager.placeLimitOrder(nr, item, scale, 9400, false, 1, null) != Result.SUCCESS) return fail("entry 2 refused");
        manager.cancelOrder(nr, item, state(nr).orders.get(1).id);
        step(1);
        if (!manager.save()) return fail("save failed");
        // Restart: the book forgets the copies, the manager places them again.
        if (!manager.test_reload()) return fail("load failed");
        if (state(nr).orders.size() != 1 || state(nr).orders.get(0).book != null) return fail("resting order not loaded");
        step(2);
        if (bookCopies().size() != 1 || bookCopies().get(0).getRemainingVolume() != vol) return fail("not placed again after the restart: " + bookCopies());
        // Crash between a fill and the save: the investment file is the truth, the lost fill never happened.
        botOrder(-scale);
        step(1);
        if (state(nr).size != scale || state(nr).orders.get(0).volume != vol - scale) return fail("partial fill not booked");
        if (!manager.test_reload()) return fail("load failed");
        InvestmentAccount.ItemState s = state(nr);
        if (s.size != 0 || s.orders.size() != 1 || s.orders.get(0).volume != vol) return fail("state not the saved one");
        step(2);
        List<Order> copies = bookCopies();
        if (copies.size() != 1 || copies.get(0).getRemainingVolume() != vol) return fail("expected one full copy after the crash, got " + copies);
        return pass("resting orders come back after a restart, from the saved state also after a crash");
    }

    // ── SM-435: history ──────────────────────────────────────────────────────

    /** A history page, waited for (the rows are read on the db-worker). */
    private InvestmentHistory.Page page(int nr, InvestmentHistory.PageKind kind, int offset, int limit, boolean markRead) throws Exception
    {
        return awaitPumped(manager.historyPage(nr, kind, offset, limit, markRead));
    }

    private InvestmentStatistics stats(int nr) throws Exception
    {
        return awaitPumped(manager.statistics(nr, 0, Long.MAX_VALUE));
    }

    private List<InvestmentHistory.ClosedPosition> closed(int nr) throws Exception
    {
        return page(nr, InvestmentHistory.PageKind.CLOSED, 0, 50, false).closed();
    }

    private List<InvestmentHistory.Event> events(int nr) throws Exception
    {
        return page(nr, InvestmentHistory.PageKind.EVENTS, 0, 50, false).events();
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-9; }

    private TestResult test_historyPlayer(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        long realizedBefore = state(nr).realizedProfit;
        resetMarket(true, PRICE * 11 / 10);
        if (manager.closePosition(nr, item, null) != Result.SUCCESS) return fail("close refused");
        step(2);
        if (state(nr).size != 0) return fail("not closed");
        List<InvestmentHistory.ClosedPosition> rows = closed(nr);
        if (rows.size() != 1) return fail("expected 1 closed row, got " + rows.size());
        InvestmentHistory.ClosedPosition c = rows.get(0);
        long profit = state(nr).realizedProfit - realizedBefore;
        if (c.endedBy() != InvestmentHistory.Cause.PLAYER) return fail("ended by " + c.endedBy());
        if (c.largestSize() != 2L * scale) return fail("largest size " + c.largestSize());
        if (c.profit() != profit || profit <= 0) return fail("profit " + c.profit() + " vs realized " + profit);
        if (c.entryPrice() <= 0 || c.exitPrice() <= c.entryPrice()) return fail("prices " + c.entryPrice() + " -> " + c.exitPrice());
        if (!near(c.fraction(), (double) profit / 100_000)) return fail("percent " + c.fraction() + " not profit / main balance");
        if (page(nr, InvestmentHistory.PageKind.FILLS, 0, 50, false).fills().size() < 2) return fail("fills missing");
        if (events(nr).stream().noneMatch(e -> e.kind() == InvestmentHistory.EventKind.ORDER_FILLED)) return fail("no order event");
        InvestmentStatistics st = stats(nr);
        if (st.closedPositions() != 1 || st.won() != 1 || st.lost() != 0) return fail("totals " + st.closedPositions() + "/" + st.won());
        if (st.realized() != profit || !near(st.realizedFraction(), (double) profit / 100_000)) return fail("realized " + st.realized());
        if (st.best() == null || st.best().profit() != profit) return fail("best not set");
        InvestmentStatistics.ItemRow row = st.items().get(0);
        if (row.trades() != 1 || !near(row.averageFraction(), c.fraction())) return fail("item row " + row);
        return pass("a closed position by the player: row with prices, profit and percent of the balance; statistics");
    }

    private TestResult test_historyTakeProfit(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        resetMarket(false, PRICE);
        if (manager.placeTakeProfit(nr, item, 2L * scale, 10500, null) != Result.SUCCESS) return fail("take profit refused");
        step(1);
        botOrder(2L * scale);
        step(1);
        if (state(nr).size != 0) return fail("take profit not filled");
        List<InvestmentHistory.ClosedPosition> rows = closed(nr);
        if (rows.size() != 1 || rows.get(0).endedBy() != InvestmentHistory.Cause.TAKE_PROFIT) return fail("rows " + rows);
        if (rows.get(0).exitPrice() != 10500) return fail("exit price " + rows.get(0).exitPrice());
        if (events(nr).stream().noneMatch(e -> e.kind() == InvestmentHistory.EventKind.TAKE_PROFIT_FILLED)) return fail("no take profit event");
        return pass("a take profit closes with its row and event");
    }

    private TestResult test_historyStopLoss(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
        manager.placeMarketOrder(nr, item, scale, true, 2, null);
        step(2);
        long price = market.getCurrentMarketPrice();
        if (manager.setStopLoss(nr, item, price - 500) != Result.SUCCESS) return fail("stop refused");
        market.test_setCurrentMarketPrice(price - 600);
        manager.tick();
        step(3);
        if (state(nr).size != 0) return fail("stop did not close");
        List<InvestmentHistory.ClosedPosition> rows = closed(nr);
        if (rows.size() != 1 || rows.get(0).endedBy() != InvestmentHistory.Cause.STOP_LOSS) return fail("rows " + rows);
        InvestmentHistory.ClosedPosition c = rows.get(0);
        if (c.profit() >= 0 || !near(c.fraction(), (double) c.profit() / 10_000)) return fail("percent " + c.fraction() + " not of the isolated balance");
        InvestmentHistory.Event e = events(nr).get(0);
        if (e.kind() != InvestmentHistory.EventKind.STOP_LOSS || e.amount() != c.profit()) return fail("newest event " + e);
        return pass("a stop loss writes its row (percent of the isolated balance) and its event");
    }

    private TestResult test_historyLiquidation(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
        manager.placeMarketOrder(nr, item, 1000L * scale, true, 10, null);
        step(2);
        page(nr, InvestmentHistory.PageKind.EVENTS, 0, 1, true); // all read
        if (manager.getHistory(nr).unreadCount() != 0) return fail("mark read failed");
        market.test_setCurrentMarketPrice(PRICE / 2);
        manager.tick();
        step(10);
        if (state(nr) != null && state(nr).size != 0) return fail("not liquidated");
        InvestmentHistory.ClosedPosition c = closed(nr).get(0);
        if (c.endedBy() != InvestmentHistory.Cause.LIQUIDATION || c.shortfall() <= 0) return fail("row " + c);
        // The owner is offline: the event waits unread in the list.
        int unread = manager.getHistory(nr).unreadCount();
        if (unread < 1 || manager.snapshot(nr).unreadEvents() != unread) return fail("unread " + unread + " snapshot " + manager.snapshot(nr).unreadEvents());
        InvestmentHistory.Page page = page(nr, InvestmentHistory.PageKind.EVENTS, 0, 50, true);
        InvestmentHistory.Event e = page.events().stream().filter(x -> x.kind() == InvestmentHistory.EventKind.LIQUIDATED).findFirst().orElse(null);
        if (e == null || !page.isUnread(e)) return fail("liquidation event missing or not unread: " + page.events());
        if (manager.getHistory(nr).unreadCount() != 0) return fail("still unread after mark read");
        if (stats(nr).liquidations() != 1) return fail("liquidation not counted");
        return pass("a liquidation writes its row with the shortfall and an unread event for the offline owner");
    }

    private TestResult test_historySettlement() throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        net.kroia.stockmarket.StockMarketMod.getAPI().getIntegration().closeInvestmentAccount(nr);
        if (manager.getAccount(nr) != null) return fail("account still there");
        List<InvestmentHistory.ClosedPosition> rows = closed(nr);
        if (rows.size() != 1 || rows.get(0).endedBy() != InvestmentHistory.Cause.SETTLEMENT) return fail("rows " + rows);
        if (events(nr).stream().noneMatch(e -> e.kind() == InvestmentHistory.EventKind.SETTLEMENT)) return fail("no settlement event");
        return pass("a payout closes as settlement; the history stays after the account is gone");
    }

    private TestResult test_profitSnapshots(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        long now = System.currentTimeMillis();
        manager.recordProfits(now);
        List<InvestmentMath.ProfitPoint> series = stats(nr).series().get(item);
        if (series == null || series.isEmpty()) return fail("timer wrote no point for the open position");
        int n = series.size();
        manager.recordProfits(now + 1);
        if (stats(nr).series().get(item).size() != n) return fail("unchanged row not skipped");
        manager.closePosition(nr, item, null);
        step(2);
        InvestmentStatistics st = stats(nr);
        InvestmentMath.ProfitPoint last = st.series().get(item).get(st.series().get(item).size() - 1);
        if (st.series().get(item).size() != n + 1) return fail("no point written at the close");
        if (last.unrealized() != 0 || last.realized() != st.realized()) return fail("close point " + last);
        if (st.totalSeries().isEmpty() || st.totalSeries().get(st.totalSeries().size() - 1).profit() != last.profit()) return fail("total line");
        return pass("the timer writes a point (unchanged ones skipped), a close writes one at once");
    }

    private TestResult test_profitThinning(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        long q = 15 * 60_000L, t0 = (System.currentTimeMillis() / q + 1) * q; // future, scratch account only
        for (int k = 0; k < 10; k++)
        {
            market.test_setCurrentMarketPrice(PRICE + 10L * (k + 1));
            manager.test_recordProfits(nr, t0 + k * 60_000L);
        }
        manager.test_recordProfits(nr, t0 + 10 * 60_000L); // unchanged: skipped
        long inBucket = stats(nr).series().get(item).stream().filter(p -> p.time() >= t0 && p.time() < t0 + q).count();
        if (inBucket != 10) return fail("expected 10 points before thinning, got " + inBucket);
        market.test_setCurrentMarketPrice(PRICE * 2);
        manager.test_recordProfits(nr, t0 + 2 * 86_400_000L);
        List<InvestmentMath.ProfitPoint> s = stats(nr).series().get(item);
        List<InvestmentMath.ProfitPoint> kept = s.stream().filter(p -> p.time() >= t0 && p.time() < t0 + q).toList();
        if (kept.size() != 1 || kept.get(0).time() != t0 + 9 * 60_000L) return fail("expected only the newest point of the 15 min bucket, got " + kept);
        if (s.get(s.size() - 1).time() != t0 + 2 * 86_400_000L) return fail("newest point dropped");
        return pass("points older than a day are thinned to one per 15 minutes");
    }

    private TestResult test_historySaveLoad(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        manager.closePosition(nr, item, null);
        step(2);
        int admin = 250; // more than one page; the tables have no row cap
        for (int i = 0; i < admin; i++) manager.addAdminEvent(nr, "test " + i);
        InvestmentHistory.Page first = page(nr, InvestmentHistory.PageKind.EVENTS, 0, 10, false);
        int total = first.total();
        if (total < admin + 1) return fail("events not all in the table: " + total);
        if (first.events().size() != 10 || !("test " + (admin - 1)).equals(first.events().get(0).text())) return fail("newest first: " + first.events());
        InvestmentHistory.Page second = page(nr, InvestmentHistory.PageKind.EVENTS, 10, 10, false);
        if (!("test " + (admin - 11)).equals(second.events().get(0).text())) return fail("offset: " + second.events().get(0));
        if (first.events().get(0).id() != second.events().get(0).id() + 10) return fail("event numbers not consecutive");
        InvestmentStatistics before = stats(nr);
        List<InvestmentHistory.ClosedPosition> closedBefore = closed(nr);
        List<InvestmentHistory.Fill> fillsBefore = page(nr, InvestmentHistory.PageKind.FILLS, 0, 50, false).fills();
        int unread = manager.getHistory(nr).unreadCount();
        if (unread != total) return fail("unread " + unread + " of " + total);
        if (!manager.save()) return fail("save failed");
        if (!manager.test_reload()) return fail("load failed");
        InvestmentStatistics after = stats(nr);
        if (after.closedPositions() != 1 || after.realized() != before.realized() || after.best() == null
                || !after.best().equals(before.best()) || !after.series().equals(before.series()))
            return fail("statistics differ after the reload");
        if (manager.getHistory(nr).unreadCount() != unread) return fail("unread state lost");
        if (!closed(nr).equals(closedBefore) || closedBefore.size() != 1 || !closedBefore.get(0).equals(before.best())) return fail("closed rows differ");
        if (!page(nr, InvestmentHistory.PageKind.FILLS, 0, 50, false).fills().equals(fillsBefore) || fillsBefore.size() < 2) return fail("fill rows differ");
        manager.addAdminEvent(nr, "after");
        InvestmentHistory.Page next = page(nr, InvestmentHistory.PageKind.EVENTS, 0, 1, true);
        if (next.total() != total + 1 || next.events().get(0).id() != first.events().get(0).id() + 1) return fail("numbering not continued after the reload");
        if (manager.getHistory(nr).unreadCount() != 0) return fail("mark read failed");
        return pass("history rows are in the database, paged newest first; statistics and read state survive save and load");
    }

    // ── SM-436: settings, limits, settlement, market events, monitoring ─────

    private net.kroia.stockmarket.stockmarket.market.MarketSettings ms(IServerMarket m)
    {
        return ((ServerMarket) m).getSettings();
    }

    /** Puts the fixture market's investment overrides back to "use the default". */
    private void clearOverrides(IServerMarket m)
    {
        var s = ms(m);
        s.investmentAllowed = null;
        s.investmentLeverages = null;
        s.investmentMaxOpenInterest = -1;
    }

    /** A further scratch market with depth at {@link #PRICE}. */
    private ServerMarket extraMarket(String name)
    {
        ServerMarket m = (ServerMarket) fixture.createMarket(name);
        m.test_setDefaultVolumeProviderFunction(p -> 50f / scale);
        m.test_setCurrentMarketPrice(PRICE);
        m.test_clearOrderbook();
        m.test_clearIncomingOrderBuffers();
        m.test_resetVirtualOrderBookVolume();
        return m;
    }

    private void step(ServerMarket m, int times)
    {
        for (int i = 0; i < times; i++)
        {
            m.update();
            manager.tick();
        }
    }

    private net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager mm()
    {
        return backend.MARKET_MANAGER.getServerMarketManager();
    }

    private TestResult test_maxOrderVolume(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        var s = ms(market);
        long before = s.maxOrderVolume;
        s.maxOrderVolume = 2;
        try {
            if (manager.placeMarketOrder(nr, item, 3L * scale, false, 1, java.util.UUID.randomUUID()) != Result.ORDER_TOO_LARGE)
                return fail("an order above the max order volume was placed");
            if (manager.placeMarketOrder(nr, item, 2L * scale, false, 1, java.util.UUID.randomUUID()) != Result.SUCCESS)
                return fail("an order at the max order volume was refused");
        } finally {
            s.maxOrderVolume = before;
        }
        return pass("the market's max order volume limits one player order");
    }

    private TestResult test_openInterestCap(List<Integer> accounts)
    {
        // Own market: the cap counts every account's open interest, and earlier tests leave positions on the fixture market
        ServerMarket m = extraMarket("inv_oi");
        ItemID id = m.getItemID();
        int a = account(100_000), b = account(100_000);
        accounts.add(a);
        accounts.add(b);
        try {
            ms(m).investmentMaxOpenInterest = 3; // 3 items per side
            if (manager.getOpenInterestCap(m) != 3L * scale) return fail("cap " + manager.getOpenInterestCap(m));
            Result first = manager.placeMarketOrder(a, id, 5L * scale, false, 1, null);
            if (first != Result.SUCCESS) return fail("first long refused: " + first);
            step(m, 2);
            long size = manager.getAccount(a).items.get(id).size;
            if (size != 3L * scale) return fail("long not cut to the cap: " + size);
            if (manager.placeMarketOrder(b, id, scale, false, 1, null) != Result.OPEN_INTEREST_LIMIT) return fail("long side above the cap");
            m.test_setDefaultVolumeProviderFunction(p -> 0f);
            m.test_clearOrderbook();
            m.test_resetVirtualOrderBookVolume();
            if (manager.placeLimitOrder(b, id, -2L * scale, 11000, false, 1, null) != Result.SUCCESS) return fail("short side refused");
            if (manager.placeLimitOrder(b, id, -2L * scale, 11000, false, 1, null) != Result.OPEN_INTEREST_LIMIT) return fail("short entries above the cap");
            if (manager.placeMarketOrder(a, id, -scale, false, 1, null) != Result.SUCCESS) return fail("reducing refused at the cap");
            // Default: factor x max order volume; 0 = unlimited
            ms(m).investmentMaxOpenInterest = -1;
            long expected = InvestmentMath.openInterestCap(-1, 1000, ms(m).maxOrderVolume, scale);
            if (manager.getOpenInterestCap(m) != expected) return fail("default cap " + manager.getOpenInterestCap(m));
            backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(0L);
            if (manager.getOpenInterestCap(m) != Long.MAX_VALUE) return fail("factor 0 not unlimited");
        } finally {
            clearOverrides(m);
            m.test_clearOrderbook();
            m.test_clearIncomingOrderBuffers();
            backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(1000L);
        }
        return pass("market orders are cut to the open-interest room, entries refused above it; per side; default from the factor");
    }

    private TestResult test_marketLeverages(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        try {
            if (!java.util.Arrays.equals(manager.getLeverages((ServerMarket) market), new int[]{1, 2, 3, 5, 10})) return fail("missing list did not use the global one");
            var mm = mm();
            InvestmentSettingsRequest.apply(new InvestmentSettingsRequest.InputData(true,
                    InvestmentSettingsRequest.Global.of(backend.SERVER_SETTINGS.INVESTMENT),
                    List.of(new InvestmentSettingsRequest.MarketOverride(item, null, List.of(4, 1, 4), -1))), manager, backend.SERVER_SETTINGS, mm);
            if (!java.util.Arrays.equals(ms(market).investmentLeverages, new int[]{1, 4})) return fail("list not cleaned: " + java.util.Arrays.toString(ms(market).investmentLeverages));
            if (manager.placeMarketOrder(nr, item, scale, false, 2, null) != Result.LEVERAGE_NOT_ALLOWED) return fail("global leverage used on a market with its own list");
            if (manager.placeMarketOrder(nr, item, scale, false, 4, null) != Result.SUCCESS) return fail("market leverage refused");
            InvestmentSnapshot.MarketRule rule = manager.snapshot(nr).market(item);
            if (rule == null || !rule.leverages().equals(List.of(1, 4)) || !rule.tradable()) return fail("snapshot rule " + rule);
            InvestmentSettingsRequest.OutputData out = InvestmentSettingsRequest.answer(true, "", manager, backend.SERVER_SETTINGS, mm);
            var row = out.markets().stream().filter(r -> r.override().itemID().equals(item)).findFirst().orElse(null);
            if (row == null || !row.override().leverages().equals(List.of(1, 4)) || row.override().maxOpenInterest() != -1) return fail("answer row " + row);
            InvestmentSettingsRequest.apply(new InvestmentSettingsRequest.InputData(true,
                    InvestmentSettingsRequest.Global.of(backend.SERVER_SETTINGS.INVESTMENT),
                    List.of(new InvestmentSettingsRequest.MarketOverride(item, null, List.of(), -1))), manager, backend.SERVER_SETTINGS, mm);
            if (ms(market).investmentLeverages != null) return fail("empty list did not go back to the default");
        } finally {
            clearOverrides(market);
        }
        return pass("a market's own leverages replace the global list; empty = use the default");
    }

    private TestResult test_removedLeverage(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        if (manager.placeMarketOrder(nr, item, 2L * scale, false, 5, null) != Result.SUCCESS) return fail("open refused");
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position");
        backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set("1,2");
        try {
            if (manager.placeMarketOrder(nr, item, scale, false, 5, null) != Result.LEVERAGE_NOT_ALLOWED) return fail("enlarged with a removed leverage");
            if (s.leverage != 5) return fail("position lost its leverage");
            if (manager.placeMarketOrder(nr, item, -scale, false, 5, null) != Result.SUCCESS) return fail("reducing refused");
        } finally {
            backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set("1,2,3,5,10");
        }
        return pass("a removed leverage stays on the open position, which cannot grow but can shrink");
    }

    private TestResult test_notAllowed(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        try {
            manager.setMarketSettings(item, false, null, -1);
            if (manager.isTradable((ServerMarket) market)) return fail("market still tradable");
            if (manager.placeMarketOrder(nr, item, scale, false, 1, null) != Result.NOT_ALLOWED) return fail("enlarged on a switched-off market");
            InvestmentSnapshot.MarketRule rule = manager.snapshot(nr).market(item);
            if (rule == null || rule.tradable()) return fail("snapshot shows the market tradable");
            if (manager.placeMarketOrder(nr, item, -scale, false, 1, null) != Result.SUCCESS) return fail("reducing refused");
            manager.setMarketSettings(item, true, null, -1);
            if (ms(market).investmentAllowed != null) return fail("allowed = true is not stored as the default");
        } finally {
            clearOverrides(market);
        }
        return pass("investment switched off for a market makes it close-only");
    }

    private TestResult test_companyShare()
    {
        ServerMarket share = (ServerMarket) fixture.createMarket("inv_share",
                new net.minecraft.world.item.ItemStack(net.kroia.banksystem.minecraft.item.BankSystemItems.STAMPED_SHARE.get()));
        if (manager.isTradable(share)) return fail("a company share market is tradable");
        int nr = account(100_000);
        Result r = manager.placeMarketOrder(nr, share.getItemID(), scale, false, 1, null);
        if (r != Result.NOT_ALLOWED) return fail("order on a company share: " + r);
        return pass("company shares are never open for investments");
    }

    private TestResult test_marketClosed(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
        manager.placeMarketOrder(nr, item, 1000L * scale, true, 10, null);
        step(2);
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position");
        ServerMarket sm = (ServerMarket) market;
        sm.setMaintenance(true);
        try {
            if (manager.placeMarketOrder(nr, item, -scale, true, 10, null) != Result.MARKET_CLOSED) return fail("order on a market in maintenance");
            if (manager.placeLimitOrder(nr, item, scale, 9000, true, 10, null) != Result.MARKET_CLOSED) return fail("entry on a market in maintenance");
            market.test_setCurrentMarketPrice(PRICE / 2);
            manager.tick();
            // SM-499: no order book, so the liquidation closes at the current price without an order
            if (s.size != 0 || s.liquidating || s.pendingOrder != null) return fail("liquidation did not close at the price while closed");
        } finally {
            sm.setMaintenance(false);
        }
        return pass("a closed market rejects orders; a liquidation closes at the current price without an order");
    }

    private TestResult test_marketSettingsSaveLoad()
    {
        ServerMarket sm = (ServerMarket) market;
        var s = sm.getSettings();
        try {
            net.minecraft.nbt.CompoundTag defaults = new net.minecraft.nbt.CompoundTag();
            sm.save(defaults);
            if (defaults.contains("investmentAllowed") || defaults.contains("investmentLeverages") || defaults.contains("investmentMaxOpenInterest"))
                return fail("defaults written into the market data");
            s.investmentAllowed = false;
            s.investmentLeverages = new int[]{1, 4};
            s.investmentMaxOpenInterest = 500;
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            sm.save(tag);
            // network codec round trip
            var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), TestFixture.registryAccess());
            net.kroia.stockmarket.stockmarket.market.MarketSettings.STREAM_CODEC.encode(buf, s);
            var copy = net.kroia.stockmarket.stockmarket.market.MarketSettings.STREAM_CODEC.decode(buf);
            if (!Boolean.FALSE.equals(copy.investmentAllowed) || !java.util.Arrays.equals(copy.investmentLeverages, new int[]{1, 4})
                    || copy.investmentMaxOpenInterest != 500) return fail("codec lost the overrides");
            clearOverrides(market);
            sm.load(tag);
            if (!Boolean.FALSE.equals(s(sm).investmentAllowed) || !java.util.Arrays.equals(s(sm).investmentLeverages, new int[]{1, 4})
                    || s(sm).investmentMaxOpenInterest != 500) return fail("overrides not loaded");
            sm.load(defaults);
            if (s(sm).investmentAllowed != null || s(sm).investmentLeverages != null || s(sm).investmentMaxOpenInterest != -1)
                return fail("missing keys did not load as the default");
        } finally {
            clearOverrides(market);
        }
        return pass("per-market overrides save and load; missing = use the default");
    }

    private static net.kroia.stockmarket.stockmarket.market.MarketSettings s(ServerMarket m) { return m.getSettings(); }

    private TestResult test_settlementFeatureOff(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int a = account(100_000), b = account(50_000);
        accounts.add(a);
        accounts.add(b);
        manager.transfer(a, TransferKind.MAIN_TO_ISOLATED, item, 30_000, null);
        manager.placeMarketOrder(a, item, 2L * scale, true, 2, null);
        step(2);
        long profit = InvestmentMathTestHelper.unrealizedAt(state(a), market.getCurrentMarketPrice(), scale);
        var affected = manager.getAffectedAccounts();
        var rowA = affected.stream().filter(r -> r.accountNr() == a).findFirst().orElse(null);
        var rowB = affected.stream().filter(r -> r.accountNr() == b).findFirst().orElse(null);
        if (rowA == null || rowA.positions() != 1 || rowA.balance() != 100_000) return fail("affected row A " + rowA);
        if (rowB == null || rowB.positions() != 0 || rowB.balance() != 50_000) return fail("affected row B " + rowB);
        var global = InvestmentSettingsRequest.Global.of(backend.SERVER_SETTINGS.INVESTMENT);
        try {
            InvestmentSettingsRequest.apply(new InvestmentSettingsRequest.InputData(true, new InvestmentSettingsRequest.Global(false,
                    global.leverageList(), global.marginCallPercent(), global.liquidationPercent(), global.maxOpenInterestFactor()), List.of()),
                    manager, backend.SERVER_SETTINGS, mm());
            if (manager.getAccount(a) != null || manager.getAccount(b) != null) return fail("accounts not settled");
            if (bank(a) != BANK_MONEY + profit) return fail("bank A " + bank(a) + " expected " + (BANK_MONEY + profit));
            if (bank(b) != BANK_MONEY) return fail("bank B " + bank(b));
            if (closed(a).stream().noneMatch(c -> c.endedBy() == InvestmentHistory.Cause.SETTLEMENT)) return fail("no settlement row");
            if (events(a).stream().noneMatch(e -> e.kind() == InvestmentHistory.EventKind.WITHDRAW)) return fail("no payout entry");
            if (rows(a).stream().noneMatch(r -> r.type() == LedgerType.INVESTMENT_TO_BANK)) return fail("no ledger row");
            if (manager.transfer(a, TransferKind.BANK_TO_MAIN, null, 1000, null) != Result.DISABLED) return fail("deposit while off");
        } finally {
            backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
        }
        return pass("switching off lists the affected accounts, closes everything and pays every account out with one entry");
    }

    private TestResult test_settlementCurrency(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        long profit = InvestmentMathTestHelper.unrealizedAt(state(nr), market.getCurrentMarketPrice(), scale);
        ItemID oldCurrency = currency();
        // What ModSettingsRequest does on a currency change (the setting itself is left alone here)
        mm().cancelAllPlayerOrders();
        try {
            manager.closeAllAccounts("currency change");
            if (manager.getAccount(nr) != null) return fail("account not settled");
            if (!currency().equals(oldCurrency) || bank(nr) != BANK_MONEY + profit) return fail("not paid in the old currency: " + bank(nr));
            if (manager.isEnabled() || manager.snapshot(nr).enabled()) return fail("investments not blocked until the restart");
            if (manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, 1000, null) != Result.DISABLED) return fail("deposit before the restart");
        } finally {
            mm().test_resetCurrencyChangePending();
        }
        return pass("a currency change settles every account in the old currency and blocks investments until the restart");
    }

    private TestResult test_payoutFailed(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, item, 2L * scale, false, 1, null);
        step(2);
        long profit = InvestmentMathTestHelper.unrealizedAt(state(nr), market.getCurrentMarketPrice(), scale);
        var banks = backend.BANK_SYSTEM_API.getServerBankManager().getSync();
        List<String> alerts = new java.util.ArrayList<>();
        net.kroia.stockmarket.util.TradeAlerts.alertCapture = alerts::add;
        banks.setAccountFrozen(nr, true, LedgerActor.system());
        try {
            if (manager.closeAccount(nr, "test")) return fail("payout into a locked bank account reported as done");
            InvestmentAccount a = manager.getAccount(nr);
            if (a == null || !a.payoutFailed || a.mainBalance != 100_000 + profit) return fail("money not kept: " + (a == null ? null : a.mainBalance));
            if (a.hasOpenItems()) return fail("positions not closed");
            if (!manager.getPayoutFailedAccounts().contains(nr) || !manager.snapshot(nr).payoutFailed()) return fail("not flagged");
            if (alerts.stream().noneMatch(t -> t.contains("payout"))) return fail("no admin alert: " + alerts);
        } finally {
            banks.setAccountFrozen(nr, false, LedgerActor.system());
            net.kroia.stockmarket.util.TradeAlerts.alertCapture = null;
        }
        if (!manager.closeAccount(nr, "test")) return fail("second payout failed");
        if (bank(nr) != BANK_MONEY + profit) return fail("bank " + bank(nr));
        if (manager.getPayoutFailedAccounts().contains(nr)) return fail("flag kept");
        return pass("a failed payout keeps the money in the account and flags it for the admin");
    }

    /** SM-256: while the market's number means another item nothing closes the position; accepting it pays out. */
    private TestResult test_wrongItemPosition(List<Integer> accounts)
    {
        int nr = accountWithPosition(accounts); // 2x isolated long
        InvestmentAccount.ItemState s = state(nr);
        if (s.size <= 0) return fail("no position opened");
        if (manager.setStopLoss(nr, item, PRICE - 500) != Result.SUCCESS) return fail("stop loss refused");
        long size = s.size, pool = s.isolatedBalance, main = manager.getAccount(nr).mainBalance, bankBefore = bank(nr);
        var smm = backend.MARKET_MANAGER.getServerMarketManager();
        var live = smm.test_getMarkets();
        try {
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            ((ServerMarket) market).save(tag);
            tag.put("item", net.kroia.banksystem.util.ItemStackNbt.save(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK),
                    TestFixture.registryAccess(), new net.minecraft.nbt.CompoundTag()));
            ServerMarket wrong = new ServerMarket(item);
            wrong.load(tag);
            if (!wrong.hasWrongItem()) return fail("setup: the market is not a wrong-item market");
            var swapped = new java.util.HashMap<>(live);
            swapped.put(item, wrong);
            smm.test_setMarkets(swapped);

            wrong.test_setCurrentMarketPrice(1); // far past stop loss and liquidation level
            for (int i = 0; i < 3; i++) manager.tick();
            s = state(nr);
            if (s == null || s.size != size || s.isolatedBalance != pool || s.liquidating || s.stopLoss != PRICE - 500)
                return fail("the position of a wrong-item market was touched: " + (s == null ? null : s.size + " / " + s.isolatedBalance));
            if (manager.closePosition(nr, item, null) != Result.MARKET_CLOSED) return fail("close not refused");
            if (manager.placeMarketOrder(nr, item, scale, true, 2, null) != Result.MARKET_CLOSED) return fail("order not refused");
            if (manager.getAccount(nr).mainBalance != main || bank(nr) != bankBefore) return fail("refused calls moved money");

            wrong.test_setCurrentMarketPrice(PRICE + 300);
            long profit = InvestmentMathTestHelper.unrealizedAt(s, PRICE + 300, scale);
            if (!wrong.setMaintenance(false)) return fail("accepting the current item refused");
            InvestmentAccount a = manager.getAccount(nr);
            if (a.items.containsKey(item)) return fail("position kept after the item was accepted");
            if (a.mainBalance != main + pool + profit) return fail("main " + a.mainBalance + " expected " + (main + pool + profit));
        } finally {
            smm.test_setMarkets(live);
        }
        return pass("a wrong-item market freezes positions; accepting the item pays pool and result at the last price");
    }

    /** A slave nobody trusts may forward a player's investment calls; none of them may move money. */
    private TestResult test_untrustedSlave(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        java.util.UUID player = fixture.createUser("slaveplayer");
        backend.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(nr).addUser(
                new net.kroia.banksystem.banking.User(player, "slaveplayer"), net.kroia.banksystem.banking.BankPermission.getAllPermissions());
        long size = state(nr).size, main = manager.getAccount(nr).mainBalance, bankBefore = bank(nr);
        var transfer = new net.kroia.stockmarket.networking.request.InvestmentTransferRequest();
        var order = new net.kroia.stockmarket.networking.request.InvestmentOrderRequest();
        String slave = "sm-test-untrusted-slave";
        var deposit = new net.kroia.stockmarket.networking.request.InvestmentTransferRequest.InputData(nr, TransferKind.BANK_TO_MAIN, item, 1000);
        var withdraw = new net.kroia.stockmarket.networking.request.InvestmentTransferRequest.InputData(nr, TransferKind.MAIN_TO_BANK, item, 1000);
        var close = new net.kroia.stockmarket.networking.request.InvestmentOrderRequest.InputData(nr, item, -size, true, 2, true);
        for (var in : List.of(deposit, withdraw))
            if (transfer.handleOnMasterServer(in, slave, player).get(10, TimeUnit.SECONDS) != Result.NO_PERMISSION)
                return fail("untrusted transfer not refused: " + in.kind());
        if (order.handleOnMasterServer(close, slave, player).get(10, TimeUnit.SECONDS) != Result.NO_PERMISSION)
            return fail("untrusted close not refused");
        step(2);
        if (state(nr).size != size || manager.getAccount(nr).mainBalance != main || bank(nr) != bankBefore)
            return fail("a refused slave call changed position or money");
        // control: the same call from the master itself works, so the refusal came from the slave gate
        if (transfer.handleOnMasterServer(deposit, "", player).get(10, TimeUnit.SECONDS) != Result.SUCCESS) return fail("control deposit refused");
        if (manager.getAccount(nr).mainBalance != main + 1000 || bank(nr) != bankBefore - 1000) return fail("control deposit amounts wrong");
        return pass("an untrusted slave can neither move money nor close a position");
    }

    private TestResult test_marketDeleted(List<Integer> accounts) throws Exception
    {
        ServerMarket m = extraMarket("inv_del");
        ItemID id = m.getItemID();
        int nr = account(100_000);
        accounts.add(nr);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, id, 20_000, null);
        manager.placeMarketOrder(nr, id, 2L * scale, true, 2, null);
        step(m, 2);
        InvestmentAccount.ItemState s = manager.getAccount(nr).items.get(id);
        if (s == null || s.size <= 0) return fail("no position");
        long profit = InvestmentMathTestHelper.unrealizedAt(s, m.getCurrentMarketPrice(), scale);
        mm().deleteMarket(id);
        InvestmentAccount a = manager.getAccount(nr);
        if (a.items.containsKey(id)) return fail("position kept");
        if (a.mainBalance != 100_000 + profit) return fail("main " + a.mainBalance + " expected " + (100_000 + profit));
        if (closed(nr).stream().noneMatch(c -> c.item().equals(id) && c.endedBy() == InvestmentHistory.Cause.SETTLEMENT)) return fail("no settlement row");
        return pass("a deleted market closes its positions at the last price; isolated money returns to the main balance");
    }

    private TestResult test_itemIdMerged(List<Integer> accounts) throws Exception
    {
        ServerMarket alias = extraMarket("inv_alias"), canon = extraMarket("inv_canon");
        ItemID aid = alias.getItemID(), cid = canon.getItemID();
        int a = account(100_000), b = account(100_000);
        accounts.add(a);
        accounts.add(b);
        manager.placeMarketOrder(a, aid, 2L * scale, false, 2, null);
        manager.placeMarketOrder(b, aid, 2L * scale, false, 1, null);
        manager.placeMarketOrder(b, cid, scale, false, 1, null);
        step(alias, 2);
        step(canon, 2);
        InvestmentAccount.ItemState sa = manager.getAccount(a).items.get(aid);
        if (sa == null || sa.size != 2L * scale) return fail("alias position not opened");
        long canonSizeB = manager.getAccount(b).items.get(cid).size;
        alias.test_setDefaultVolumeProviderFunction(p -> 0f);
        alias.test_clearOrderbook();
        if (manager.placeTakeProfit(a, aid, scale, 11000, null) != Result.SUCCESS) return fail("take profit refused");
        manager.onItemIDsMerged(java.util.Map.of(aid, cid));
        InvestmentAccount.ItemState moved = manager.getAccount(a).items.get(cid);
        if (manager.getAccount(a).items.containsKey(aid) || moved != sa) return fail("position did not follow the merge");
        if (moved.size != 2L * scale || moved.leverage != 2 || moved.orders.size() != 1) return fail("moved state changed: " + moved.size);
        canon.test_setDefaultVolumeProviderFunction(p -> 0f);
        canon.test_clearOrderbook();
        step(canon, 1);
        if (moved.orders.get(0).book == null || !moved.orders.get(0).book.getItemID().equals(cid)) return fail("take profit not placed again on the canonical market");
        InvestmentAccount bAcc = manager.getAccount(b);
        if (bAcc.items.containsKey(aid) || bAcc.items.get(cid).size != canonSizeB) return fail("both held: alias not closed or canonical changed");
        if (closed(b).stream().noneMatch(c -> c.item().equals(aid) && c.endedBy() == InvestmentHistory.Cause.SETTLEMENT)) return fail("no settlement row for the alias");
        // SM-436: history pages filtered by item (b has fills on both items)
        InvestmentHistory.Page all = manager.historyPage(b, InvestmentHistory.PageKind.FILLS, 0, 50, false, null).get(30, TimeUnit.SECONDS);
        InvestmentHistory.Page only = manager.historyPage(b, InvestmentHistory.PageKind.FILLS, 0, 50, false, cid).get(30, TimeUnit.SECONDS);
        if (only.fills().isEmpty() || only.fills().stream().anyMatch(f -> !f.item().equals(cid)) || only.total() != only.fills().size()
                || all.total() <= only.total()) return fail("item filter: all " + all.total() + ", only " + only.total());
        mm().consolidateMergedMarkets(java.util.Map.of(aid, cid));
        if (manager.getAccount(a).items.get(cid) != sa) return fail("consolidation dropped the moved position");
        return pass("an ItemID merge moves the position to the canonical market, or closes it when the account holds both");
    }

    /** SM-449: a restart with a merge BankSystem did at world load, through the real DataManager load. */
    private TestResult test_itemIdMergedOnLoad(List<Integer> accounts) throws Exception
    {
        ServerMarket alias = extraMarket("inv_lalias"), canon = extraMarket("inv_lcanon");
        ItemID aid = alias.getItemID(), cid = canon.getItemID();
        int a = account(100_000), b = account(100_000);
        accounts.add(a);
        accounts.add(b);
        manager.placeMarketOrder(a, aid, 2L * scale, false, 2, null);
        manager.placeMarketOrder(b, aid, 2L * scale, false, 1, null);
        manager.placeMarketOrder(b, cid, scale, false, 1, null);
        step(alias, 2);
        step(canon, 2);
        InvestmentAccount.ItemState sa = manager.getAccount(a).items.get(aid), sb = manager.getAccount(b).items.get(aid);
        if (sa == null || sb == null || sa.size != 2L * scale || sb.size != 2L * scale) return fail("alias positions not opened");
        alias.test_setCurrentMarketPrice(PRICE + 500);
        long profit = InvestmentMathTestHelper.unrealizedAt(sb, PRICE + 500, scale);
        long mainB = manager.getAccount(b).mainBalance;
        if (!backend.DATA_MANAGER.save(net.kroia.modutilities.UtilitiesPlatform.getServer())) return fail("save failed");

        Map<ItemID, net.minecraft.world.item.ItemStack> items = new HashMap<>(ItemIDManager.getItemIDMap());
        Map<ItemID, ItemID> aliases = ItemIDManager.getItemIDAliasMap();
        Map<ItemID, ItemID> quarantined = ItemIDManager.getQuarantinedAliases_forTesting();
        Map<ItemID, ServerMarket> live = mm().test_getMarkets(); // the load builds new instances, plugins hold these
        try {
            Map<ItemID, net.minecraft.world.item.ItemStack> mergedItems = new HashMap<>(items);
            mergedItems.remove(aid);
            Map<ItemID, ItemID> mergedAliases = new HashMap<>(aliases);
            mergedAliases.put(aid, cid);
            ItemIDManager.replaceState_forTesting(mergedItems, mergedAliases, ItemIDManager.getNextShortCounter_forTesting());
            if (!backend.DATA_MANAGER.loadTradingData()) return fail("load failed");
            if (mm().getServerMarket(aid) != null) return fail("alias market survived the load");
            InvestmentAccount accA = manager.getAccount(a), accB = manager.getAccount(b);
            if (accA.items.containsKey(aid) || accA.items.get(cid) == null || accA.items.get(cid).size != 2L * scale)
                return fail("position did not follow the merge");
            if (accB.items.containsKey(aid) || accB.items.get(cid).size != scale) return fail("both held: alias not closed or canonical changed");
            if (accB.mainBalance != mainB + profit) return fail("alias not closed at the last price: " + accB.mainBalance + " expected " + (mainB + profit));
        } finally {
            ItemIDManager.replaceState_forTesting(items, aliases, ItemIDManager.getNextShortCounter_forTesting());
            ItemIDManager.restoreQuarantinedAliases_forTesting(quarantined);
            mm().test_setMarkets(live);
        }
        return pass("a merge found at load moves the position, or closes it at the last price when the account holds both");
    }

    private TestResult test_itemIdRemoved(List<Integer> accounts) throws Exception
    {
        ServerMarket m = extraMarket("inv_rm");
        ItemID id = m.getItemID();
        int nr = account(100_000);
        accounts.add(nr);
        manager.placeMarketOrder(nr, id, 2L * scale, false, 1, null);
        step(m, 2);
        if (manager.getAccount(nr).items.get(id) == null) return fail("no position");
        StockMarketModBackend.onItemIDsRemoved(java.util.Set.of(id)).get(2, TimeUnit.MINUTES);
        if (manager.getAccount(nr).items.containsKey(id)) return fail("position kept");
        if (closed(nr).stream().noneMatch(c -> c.item().equals(id) && c.endedBy() == InvestmentHistory.Cause.SETTLEMENT)) return fail("no settlement row");
        return pass("a removed ItemID closes its positions at the last price");
    }

    private TestResult test_virtualBank(List<Integer> accounts) throws Exception
    {
        List<String> alerts = new java.util.ArrayList<>();
        net.kroia.stockmarket.util.TradeAlerts.alertCapture = alerts::add;
        try {
            resetMarket(true, PRICE);
            long realizedBefore = manager.getRealizedProfit(item), shortfallBefore = manager.getShortfall(item);
            long resultBefore = manager.getVirtualBankResult(item);
            int nr = account(100_000);
            accounts.add(nr);
            manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
            manager.placeMarketOrder(nr, item, 1000L * scale, true, 10, null);
            step(2);
            market.test_setCurrentMarketPrice(PRICE / 2);
            manager.tick();
            step(10);
            long realized = manager.getRealizedProfit(item) - realizedBefore, shortfall = manager.getShortfall(item) - shortfallBefore;
            if (realized >= 0 || shortfall <= 0) return fail("expected a loss with shortfall: realized " + realized + " shortfall " + shortfall);
            if (manager.getVirtualBankResult(item) - resultBefore != realized + shortfall) return fail("result is not realized + shortfall");
            // SM-528: shown positive = the bank gained what the players really paid (loss minus the unpaid part)
            long gain = InvestmentManager.bankGain(manager.getVirtualBankResult(item)) - InvestmentManager.bankGain(resultBefore);
            if (gain != -realized - shortfall || gain <= 0) return fail("bank gain " + gain + ", realized " + realized + " shortfall " + shortfall);
            if (alerts.stream().noneMatch(t -> t.contains("exceeded the pool"))) return fail("no shortfall alert: " + alerts);
            // Profit alert: threshold 1.00, a profitable close
            backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_THRESHOLD.set(1f);
            resetMarket(true, PRICE);
            int p = account(100_000);
            accounts.add(p);
            manager.placeMarketOrder(p, item, 5L * scale, false, 1, null);
            step(2);
            market.test_setCurrentMarketPrice(PRICE * 2);
            manager.closePosition(p, item, null);
            step(3);
            if (alerts.stream().noneMatch(t -> t.contains("Investment account " + p + " realized"))) return fail("no profit alert: " + alerts);
            if (!manager.save() || !manager.test_reload()) return fail("save/load failed");
            if (manager.getShortfall(item) - shortfallBefore != shortfall) return fail("shortfall lost on reload");
        } finally {
            net.kroia.stockmarket.util.TradeAlerts.alertCapture = null;
            backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_THRESHOLD.set(profitThresholdBefore);
        }
        return pass("the virtual bank result is realized profit plus shortfall; shortfalls and fast profits alert the admins");
    }

    // ── SM-443: admin actions ────────────────────────────────────────────────

    private static final java.util.UUID ADMIN = java.util.UUID.nameUUIDFromBytes("sm443-admin".getBytes());
    private static final String ADMIN_NAME = "TestAdmin443";

    private Manager_AdminResult adminSave(int nr, InvestmentAdminAction... actions)
    {
        return new Manager_AdminResult(manager.applyAdminActions(nr, manager.getAccount(nr) == null ? 0 : manager.getAccount(nr).revision,
                List.of(actions), ADMIN, ADMIN_NAME));
    }

    /** Wrapper so the tests read "adminSave(...).is(OK)". */
    private record Manager_AdminResult(InvestmentManager.AdminResult result)
    {
        boolean is(InvestmentManager.AdminResult r) { return result == r; }
    }

    private InvestmentAdminAction act(InvestmentAdminAction.Kind kind, long orderId, long amount, boolean flag)
    {
        return InvestmentAdminAction.of(kind, item, orderId, amount, flag);
    }

    /** An account with a 2x long position on an isolated pool of 10'000. */
    private int accountWithPosition(List<Integer> accounts)
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, null);
        manager.placeMarketOrder(nr, item, scale, true, 2, null);
        step(2);
        return nr;
    }

    private List<InvestmentHistory.Event> adminEvents(int nr) throws Exception
    {
        return manager.historyPage(nr, InvestmentHistory.PageKind.EVENTS, 0, 100, false).get(30, TimeUnit.SECONDS).events();
    }

    private TestResult test_adminClose(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        if (state(nr).size <= 0) return fail("no position opened");
        manager.placeLimitOrder(nr, item, scale, PRICE - 500, true, 2, null);
        manager.placeTakeProfit(nr, item, scale, PRICE + 500, null);
        long price = market.getCurrentMarketPrice();
        long orders = market.getLimitOrders().size();
        market.test_setCurrentMarketPrice(PRICE + 300); // an unrealized profit to realize
        long pool = state(nr).isolatedBalance;
        if (!adminSave(nr, act(InvestmentAdminAction.Kind.CLOSE_POSITION, 0, 0, false)).is(InvestmentManager.AdminResult.OK)) return fail("save refused");
        InvestmentAccount.ItemState s = state(nr);
        if (s != null && (s.size != 0 || !s.orders.isEmpty())) return fail("position or orders left: " + s.size + " / " + s.orders.size());
        if (market.getCurrentMarketPrice() != PRICE + 300) return fail("the close moved the market price");
        if (!bookCopies().isEmpty() || ((ServerMarket) market).getIncomingOrders().stream().anyMatch(Order::isInvestmentOrder)) return fail("order left in the book");
        if (s == null || s.isolatedBalance <= pool) return fail("the profit was not booked into the pool");
        boolean event = adminEvents(nr).stream().anyMatch(e -> e.kind() == InvestmentHistory.EventKind.ADMIN_CLOSE && e.text().contains(ADMIN_NAME));
        if (!event) return fail("no admin close event with the admin's name");
        java.nio.file.Path audit = net.kroia.banksystem.banking.ledger.AdminAudit.auditFile(java.time.LocalDate.now());
        if (audit != null && java.nio.file.Files.exists(audit))
        {
            String text = java.nio.file.Files.readString(audit);
            if (!text.contains("investment_close_position account " + nr) || !text.contains(ADMIN_NAME)) return fail("no audit line with the admin's name");
        }
        return pass("a close ends the position at the last price without an order, cancels its orders, writes the event and the audit line");
    }

    private TestResult test_adminCancel(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        manager.placeTakeProfit(nr, item, scale, PRICE + 800, null);
        manager.setStopLoss(nr, item, PRICE - 500);
        long orderId = state(nr).orders.get(0).id;
        if (!adminSave(nr, act(InvestmentAdminAction.Kind.CANCEL_ORDER, orderId, 0, false),
                act(InvestmentAdminAction.Kind.CANCEL_ORDER, -1, 0, false)).is(InvestmentManager.AdminResult.OK)) return fail("save refused");
        InvestmentAccount.ItemState s = state(nr);
        if (!s.orders.isEmpty() || s.stopLoss != 0) return fail("order or stop loss left");
        if (s.size <= 0) return fail("the position must stay");
        if (adminSave(nr, act(InvestmentAdminAction.Kind.CANCEL_ORDER, orderId, 0, false)).result() != InvestmentManager.AdminResult.INVALID)
            return fail("cancelling a missing order was accepted");
        return pass("an admin cancels a resting order and the stop loss, a missing order is refused");
    }

    private TestResult test_adminLocks(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        InvestmentAdminAction.Kind lockItem = InvestmentAdminAction.Kind.LOCK_ITEM;
        if (!adminSave(nr, act(lockItem, 0, 0, true)).is(InvestmentManager.AdminResult.OK)) return fail("item lock refused");
        if (manager.placeMarketOrder(nr, item, scale, true, 2, null) != Result.ITEM_LOCKED) return fail("item lock does not stop an order");
        if (manager.closePosition(nr, item, null) != Result.ITEM_LOCKED) return fail("item lock does not stop a close");
        if (manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 100, null) != Result.ITEM_LOCKED) return fail("item lock does not stop a margin move");
        if (!manager.snapshot(nr).items().get(0).locked()) return fail("snapshot does not show the item lock");
        if (!adminSave(nr, act(lockItem, 0, 0, false), InvestmentAdminAction.of(InvestmentAdminAction.Kind.LOCK_ACCOUNT, ItemID.INVALID_ID, 0, 0, true))
                .is(InvestmentManager.AdminResult.OK)) return fail("account lock refused");
        if (manager.placeMarketOrder(nr, item, scale, true, 2, null) != Result.ACCOUNT_LOCKED) return fail("account lock does not stop an order");
        if (manager.transfer(nr, TransferKind.MAIN_TO_BANK, null, 100, null) != Result.ACCOUNT_LOCKED) return fail("account lock does not stop a withdraw");
        if (manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, 100, null) != Result.ACCOUNT_LOCKED) return fail("account lock does not stop a deposit");
        InvestmentSnapshot snapshot = manager.snapshot(nr);
        if (!snapshot.locked() || snapshot.bankLocked()) return fail("the two locks are not separate in the snapshot");
        // a frozen bank account shows as the separate bank lock
        var banks = backend.BANK_SYSTEM_API.getServerBankManager().getSync();
        banks.setAccountFrozen(nr, true, LedgerActor.system());
        try {
            if (!manager.snapshot(nr).bankLocked() || manager.placeMarketOrder(nr, item, scale, true, 2, null) != Result.BANK_LOCKED) return fail("bank lock not read");
        } finally {
            banks.setAccountFrozen(nr, false, LedgerActor.system());
        }
        // the engine keeps running: a liquidation happens under both locks
        long shortfallBefore = manager.getShortfall(item);
        // 2x on an isolated pool: only a fall to ~zero reaches the liquidation level (a -50 % move is a -50 % loss of the pool)
        market.test_setCurrentMarketPrice(1);
        manager.tick();
        if (!state(nr).liquidating) return fail("a locked account is not liquidated");
        step(10);
        if (state(nr) != null && state(nr).size != 0) return fail("liquidation did not close the locked position");
        if (manager.getShortfall(item) < shortfallBefore) return fail("shortfall went down");
        return pass("item lock and account lock stop the player (orders, closes, transfers) and show separately from the bank lock; liquidation still runs");
    }

    private TestResult test_adminEdit(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        InvestmentAccount a = manager.getAccount(nr);
        long main = a.mainBalance, paidIn = a.paidIn, iso = state(nr).isolatedBalance;
        if (!adminSave(nr, InvestmentAdminAction.of(InvestmentAdminAction.Kind.SET_MAIN_BALANCE, ItemID.INVALID_ID, 0, main + 5000, false),
                act(InvestmentAdminAction.Kind.SET_ISOLATED_BALANCE, 0, iso - 1000, false)).is(InvestmentManager.AdminResult.OK)) return fail("save refused");
        if (a.mainBalance != main + 5000 || state(nr).isolatedBalance != iso - 1000) return fail("balances not set");
        if (a.paidIn != paidIn + 4000) return fail("paidIn not moved by the created money: " + (a.paidIn - paidIn));
        if (adminEvents(nr).stream().filter(e -> e.kind() == InvestmentHistory.EventKind.ADMIN).count() != 2) return fail("expected two admin events");
        if (adminSave(nr, InvestmentAdminAction.of(InvestmentAdminAction.Kind.SET_MAIN_BALANCE, ItemID.INVALID_ID, 0, -1, false)).result() != InvestmentManager.AdminResult.INVALID)
            return fail("a negative balance was accepted");
        return pass("the main and isolated balance can be set; created or removed money moves paidIn and is written to the events");
    }

    private TestResult test_adminPayOut(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        long bankBefore = bank(nr);
        long total = manager.getAccount(nr).mainBalance + state(nr).isolatedBalance;
        if (!adminSave(nr, InvestmentAdminAction.of(InvestmentAdminAction.Kind.LOCK_ACCOUNT, ItemID.INVALID_ID, 0, 0, true),
                InvestmentAdminAction.of(InvestmentAdminAction.Kind.PAY_OUT, ItemID.INVALID_ID, 0, 0, false)).is(InvestmentManager.AdminResult.OK))
            return fail("save refused");
        InvestmentAccount a = manager.getAccount(nr);
        if (a == null || !a.locked) return fail("the lock did not outlive the payout");
        if (a.mainBalance != 0 || a.hasOpenItems()) return fail("account not emptied");
        if (bank(nr) < bankBefore + total - 1) return fail("the bank was not paid: " + (bank(nr) - bankBefore) + " of " + total);
        boolean adminClose = manager.historyPage(nr, InvestmentHistory.PageKind.CLOSED, 0, 10, false).get(30, TimeUnit.SECONDS).closed().stream()
                .anyMatch(c -> c.endedBy() == InvestmentHistory.Cause.ADMIN);
        if (!adminClose) return fail("the closed position is not marked as ended by an admin");
        return pass("pay out closes at the last price (cause ADMIN), moves all money to the bank account and keeps the lock");
    }

    // ── SM-454..457: data for the offline audit tool ─────────────────────────

    private List<java.util.Map<String, Object>> dbRows(String table, int nr) throws Exception
    {
        return manager.test_rows(table, nr).get(30, TimeUnit.SECONDS);
    }

    private TestResult test_auditActor(List<Integer> accounts) throws Exception
    {
        resetMarket(true, PRICE);
        int nr = account(100_000);
        accounts.add(nr);
        java.util.UUID member = java.util.UUID.nameUUIDFromBytes("sm454-member".getBytes());
        manager.transfer(nr, TransferKind.MAIN_TO_ISOLATED, item, 10_000, member);
        manager.placeMarketOrder(nr, item, scale, true, 2, member);
        step(3);
        // the engine closes the position (settlement): no player acted
        manager.closeMarketPositions(item, "test");
        List<java.util.Map<String, Object>> events = dbRows("InvestmentEvent", nr), fills = dbRows("InvestmentFill", nr);
        String m = member.toString();
        boolean transfer = events.stream().anyMatch(e -> ((Number) e.get("kind")).intValue() == InvestmentHistory.EventKind.TO_ISOLATED.ordinal() && m.equals(e.get("actor")));
        if (!transfer) return fail("the isolated move does not carry the member: " + events);
        if (fills.size() < 2) return fail("expected the open and the close fill, got " + fills.size());
        if (!m.equals(fills.get(0).get("actor"))) return fail("the opening fill does not carry the member: " + fills.get(0));
        if (fills.get(fills.size() - 1).get("actor") != null) return fail("an engine close carries an actor");
        return pass("events and fills of a member's request carry his UUID; a settlement close has none");
    }

    private TestResult test_auditClosedMode(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts); // 2x, isolated
        manager.closePosition(nr, item, null);
        step(3);
        List<java.util.Map<String, Object>> rows = dbRows("InvestmentClosedPosition", nr);
        if (rows.size() != 1) return fail("expected one closed position, got " + rows.size());
        if (((Number) rows.get(0).get("leverage")).intValue() != 2 || ((Number) rows.get(0).get("isolated")).intValue() != 1)
            return fail("leverage or mode wrong: " + rows.get(0));
        return pass("a closed position stores the leverage and margin mode the trade ran with");
    }

    private TestResult test_auditAdminNumbers(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        long main = manager.getAccount(nr).mainBalance;
        if (!adminSave(nr, InvestmentAdminAction.of(InvestmentAdminAction.Kind.SET_MAIN_BALANCE, ItemID.INVALID_ID, 0, main + 5000, false))
                .is(InvestmentManager.AdminResult.OK)) return fail("save refused");
        List<java.util.Map<String, Object>> admin = dbRows("InvestmentEvent", nr).stream()
                .filter(e -> ((Number) e.get("kind")).intValue() == InvestmentHistory.EventKind.ADMIN.ordinal()).toList();
        if (admin.size() != 1) return fail("expected one admin event, got " + admin.size());
        java.util.Map<String, Object> e = admin.get(0);
        if (((Number) e.get("amount")).longValue() != 5000 || ((Number) e.get("extra")).longValue() != main + 5000)
            return fail("amount/extra wrong: " + e);
        if (!ADMIN.toString().equals(e.get("actor")) || !e.get("text").toString().contains(ADMIN_NAME)) return fail("actor or text wrong: " + e);
        return pass("a balance edit writes the signed change as amount, the new value as extra, the text and the admin");
    }

    private TestResult test_auditPayoutActor(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        if (!adminSave(nr, InvestmentAdminAction.of(InvestmentAdminAction.Kind.PAY_OUT)).is(InvestmentManager.AdminResult.OK)) return fail("save refused");
        List<TransactionLogRecord> rows = rows(nr).stream().filter(r -> r.type() == LedgerType.INVESTMENT_TO_BANK).toList();
        if (rows.isEmpty()) return fail("no payout ledger row");
        if (!ADMIN.equals(rows.get(0).actorUuid()) || rows.get(0).source() != LedgerActor.Source.ADMIN)
            return fail("the payout row does not name the admin: " + rows.get(0));
        return pass("an admin payout's ledger row names the admin");
    }

    private TestResult test_adminClear(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        manager.placeLimitOrder(nr, item, scale, PRICE - 500, true, 2, null);
        long bankBefore = bank(nr);
        if (!adminSave(nr, InvestmentAdminAction.of(InvestmentAdminAction.Kind.CLEAR_ACCOUNT)).is(InvestmentManager.AdminResult.OK)) return fail("save refused");
        if (manager.getAccount(nr) != null && (manager.getAccount(nr).mainBalance != 0 || manager.getAccount(nr).hasOpenItems()))
            return fail("account not cleared");
        if (bank(nr) != bankBefore) return fail("clear paid something out");
        if (!bookCopies().isEmpty()) return fail("an order stayed in the book");
        if (adminEvents(nr).stream().noneMatch(e -> e.kind() == InvestmentHistory.EventKind.ADMIN && e.text().contains(ADMIN_NAME))) return fail("no event");
        return pass("clear deletes positions, orders and money without a payout");
    }

    private TestResult test_adminRejected(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        long revision = manager.getAccount(nr).revision;
        // something happens on the account after the admin loaded it
        manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, 1000, null);
        List<InvestmentAdminAction> actions = List.of(act(InvestmentAdminAction.Kind.CLOSE_POSITION, 0, 0, false),
                InvestmentAdminAction.of(InvestmentAdminAction.Kind.LOCK_ACCOUNT, ItemID.INVALID_ID, 0, 0, true));
        if (manager.applyAdminActions(nr, revision, actions, ADMIN, ADMIN_NAME) != InvestmentManager.AdminResult.REVISION_CHANGED) return fail("a stale revision was accepted");
        if (state(nr).size <= 0 || manager.getAccount(nr).locked) return fail("a rejected save applied something");
        // an invalid last action rejects the valid first one too
        List<InvestmentAdminAction> bad = List.of(InvestmentAdminAction.of(InvestmentAdminAction.Kind.LOCK_ACCOUNT, ItemID.INVALID_ID, 0, 0, true),
                act(InvestmentAdminAction.Kind.CANCEL_ORDER, 999, 0, false));
        if (manager.applyAdminActions(nr, manager.getAccount(nr).revision, bad, ADMIN, ADMIN_NAME) != InvestmentManager.AdminResult.INVALID) return fail("invalid action accepted");
        if (manager.getAccount(nr).locked) return fail("the valid part of a rejected list was applied");
        if (manager.applyAdminActions(999_999_999, 0, actions, ADMIN, ADMIN_NAME) != InvestmentManager.AdminResult.NO_ACCOUNT) return fail("unknown account accepted");
        return pass("a stale revision or an invalid action rejects the whole list, nothing is applied");
    }

    /** SM-450: two statistics requests 2 s apart without a change give the newest point of every line the same time. */
    private TestResult test_statisticsLiveTime(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        long now = System.currentTimeMillis();
        manager.recordProfits(now); // the snapshot the current values take effect at
        var first = manager.statistics(nr, 0, now).get(30, TimeUnit.SECONDS);
        var second = manager.statistics(nr, 0, now + 2000).get(30, TimeUnit.SECONDS);
        if (first.currentSince() != now) return fail("currentSince " + first.currentSince() + " is not the snapshot time " + now);
        if (second.currentSince() != first.currentSince()) return fail("currentSince moved with the request: " + first.currentSince() + " -> " + second.currentSince());
        if (first.liveTime(first.totalSeries()) != second.liveTime(second.totalSeries())) return fail("the total line's newest point moved");
        for (var e : first.series().entrySet())
            if (first.liveTime(e.getValue()) != second.liveTime(second.series().get(e.getKey()))) return fail("the newest point of " + e.getKey() + " moved");
        // a stored point newer than the snapshot gets no live point
        if (first.liveTime(List.of(new InvestmentMath.ProfitPoint(now + 1, 0, 0))) != -1) return fail("a live point was added before the stored one");
        return pass("the current value takes effect at the last snapshot, so repeated requests draw the newest step at the same time");
    }

    private TestResult test_adminRequest(List<Integer> accounts) throws Exception
    {
        int nr = accountWithPosition(accounts);
        java.util.UUID player = fixture.createUser("adm443");
        var markets = backend.MARKET_MANAGER.getSync();
        var banks = backend.BANK_SYSTEM_API.getServerBankManager().getSync();
        var request = new net.kroia.stockmarket.networking.request.InvestmentAdminRequest();
        var save = new net.kroia.stockmarket.networking.request.InvestmentAdminRequest.InputData(nr, true, manager.getAccount(nr).revision,
                List.of(act(InvestmentAdminAction.Kind.CLOSE_POSITION, 0, 0, false)));
        // the SM user list is separate from the bank users: the flag can only be set on a joined SM user
        var serverMarkets = backend.MARKET_MANAGER.getServerMarketManager();
        serverMarkets.onPlayerJoin(player, "adm443");
        try {
            // no flag, one flag, the other flag: all refused
            for (int mode = 0; mode < 3; mode++)
            {
                markets.setStockmarketAdminMode(player, mode == 1);
                banks.setBanksystemAdminMode(player, mode == 2);
                var out = request.handleOnMasterServer(save, "", player).get(30, TimeUnit.SECONDS);
                if (out.status() != net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status.NO_PERMISSION) return fail("mode " + mode + " was not refused: " + out.status());
                if (state(nr).size == 0) return fail("a refused request applied an action");
            }
            var anon = request.handleOnMasterServer(save, "", null).get(30, TimeUnit.SECONDS);
            if (anon.status() != net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status.NO_PERMISSION) return fail("no sender was not refused");
            markets.setStockmarketAdminMode(player, true);
            banks.setBanksystemAdminMode(player, true);
            var get = request.handleOnMasterServer(net.kroia.stockmarket.networking.request.InvestmentAdminRequest.InputData.get(nr), "", player).get(30, TimeUnit.SECONDS);
            if (get.status() != net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status.OK || get.snapshot() == null) return fail("GET refused for an admin");
            var row = get.markets().stream().filter(m -> m.override().itemID().equals(item)).findFirst().orElse(null);
            if (row == null || row.openLong() <= 0 || row.accountsWithPosition() != 1) return fail("virtual bank row wrong: " + row);
            var out = request.handleOnMasterServer(save, "", player).get(30, TimeUnit.SECONDS);
            if (out.status() != net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status.OK) return fail("admin save refused: " + out.status());
            if (state(nr).size != 0) return fail("the admin save did not close the position");
            if (out.snapshot() == null || out.snapshot().items().stream().anyMatch(i -> i.size() != 0)) return fail("the answer is not the new state");
            var stale = request.handleOnMasterServer(save, "", player).get(30, TimeUnit.SECONDS);
            if (stale.status() != net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status.REVISION_CHANGED
                    && stale.status() != net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status.INVALID) return fail("a repeated save was accepted: " + stale.status());
        } finally {
            markets.setStockmarketAdminMode(player, false);
            banks.setBanksystemAdminMode(player, false);
            serverMarkets.removeUser(player);
        }
        return pass("the admin request needs BankSystem admin and StockMarket admin; GET carries the snapshot and the virtual bank, SAVE applies the list");
    }

    /** Small helpers over the pure math, so the tests read like the design. */
    private static final class InvestmentMathTestHelper
    {
        static long required(InvestmentAccount.ItemState s)
        {
            return net.kroia.stockmarket.investment.InvestmentMath.requiredMargin(s.entryValue, s.leverage);
        }

        static long unrealizedAt(InvestmentAccount.ItemState s, long price, long scale)
        {
            return net.kroia.stockmarket.investment.InvestmentMath.unrealized(s.size, s.entryValue, price, scale);
        }
    }
}
