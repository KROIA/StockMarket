package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.BankSystemModBackend;
import net.kroia.banksystem.data.table.record.TransactionLogRecord;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.investment.InvestmentAccount;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.List;
import java.util.concurrent.TimeUnit;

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
        addTest("stopLoss_rangeChecked_triggersClose", () -> scratch(this::test_stopLoss));
        addTest("closeOnly_onlyReducingOrders", () -> scratch(this::test_closeOnly));
        addTest("maintenance_restingOrdersPlacedAgain", () -> scratch(this::test_maintenance));
        addTest("restart_restingOrdersPlacedAgain_crashBeforeSave", () -> scratch(this::test_restart));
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

    private List<TransactionLogRecord> rows(int nr) throws Exception
    {
        return BankSystemModBackend.getTransactionLogManager().getByAccount(nr, 0).get(30, TimeUnit.SECONDS);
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
        if (manager.setStopLoss(nr, item, price + 100) != Result.INVALID_PRICE) return fail("stop above the price allowed");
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
