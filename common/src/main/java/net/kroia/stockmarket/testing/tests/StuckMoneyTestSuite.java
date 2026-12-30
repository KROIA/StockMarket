package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.event.TransactionLoggedEvent;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.bankaccount.ServerBankAccount;
import net.kroia.banksystem.banking.payment.PaymentResult;
import net.kroia.banksystem.banking.payment.PaymentService;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.data.DataManager;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.InterMarketOrder;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.stockmarket.stuckmoney.StuckMoney;
import net.kroia.stockmarket.stockmarket.stuckmoney.StuckMoneyRelease;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.players.FakePlayers;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** SM-542: {@code /stockmarket stuckmoney} on synthetic markets and accounts. */
public class StuckMoneyTestSuite extends TestSuite {
    private static final String KEY = "commands.stockmarket.stuckmoney.";
    /** Ticks of one full watch. */
    private static final int WATCH_TICKS = StuckMoneyRelease.WATCH_SECONDS * 20;
    private static final long FUNDS = 1_000_000;

    private static StockMarketModBackend.ServerInstances backend;
    public static void setBackend(StockMarketModBackend.ServerInstances b) { backend = b; }

    private TestFixture fixture;
    private ServerMarketManager manager;
    private StuckMoneyRelease check;
    private final List<Component> messages = new ArrayList<>();
    private final Consumer<Component> reply = messages::add;
    /** Fake time of the watch, advanced by {@link #tick}. */
    private long now;
    private final StuckMoneyRelease.Admin admin = newAdmin("SM542");

    private static StuckMoneyRelease.Admin newAdmin(String name) {
        return new StuckMoneyRelease.Admin(UUID.randomUUID(), name, () -> true);
    }

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.STUCK_MONEY;
    }

    @Override
    public void registerTests() {
        addTest("calculation_statuses", this::test_calculation);
        addTest("blockers", this::test_blockers);
        addTest("list_changes_nothing", onMaster(this::test_listChangesNothing));
        addTest("living_orders_are_never_released", onMaster(this::test_livingOrders));
        addTest("old_order_without_stored_lock_blocks_release", onMaster(this::test_oldOrder));
        addTest("inter_market_and_investment_orders", onMaster(this::test_interMarketAndInvestment));
        addTest("bank_payment_is_never_released", onMaster(this::test_payment));
        addTest("watch_release_ledger_and_second_run", onMaster(this::test_release));
        addTest("short_lock_is_not_released", onMaster(this::test_shortLock));
        addTest("order_between_list_and_confirm_stays_covered", onMaster(this::test_orderBeforeConfirm));
        addTest("confirm_expires_and_uncertain_reading_aborts", onMaster(this::test_expireAndAbort));
        addTest("no_answer_of_banksystem_releases_nothing", onMaster(this::test_noBankAnswer));
        addTest("offline_trusted_server_releases_nothing", onMaster(this::test_offlineServer));
        addTest("server_going_offline_stops_the_watch", onMaster(this::test_offlineDuringWatch));
        addTest("watch_needs_real_time_too", onMaster(this::test_sprint));
        addTest("other_entity_is_refused", onMaster(this::test_entitySource));
        addTest("completion_only_for_admins", onMaster(this::test_completion));
        addTest("one_watch_per_admin", onMaster(this::test_oneWatchPerAdmin));
        addTest("watch_ends_when_admin_leaves_or_loses_flag", onMaster(this::test_adminGone));
        addTest("console_may_release", onMaster(this::test_console));
        addTest("unreadable_data_does_nothing", onMaster(this::test_unreadable));
        addTest("command_refuses_non_admin", onMaster(this::test_nonAdmin));
        addTest("command_refused_on_slave", this::test_slave);
    }

    // ── pure ─────────────────────────────────────────────────────────────────

    private TestResult test_calculation() {
        Map<String, Long> locked = Map.of("stuck", 500L, "item", 9L, "short", 1L, "unknown", 7L, "covered", 30L);
        Map<String, Long> orders = Map.of("stuck", 100L, "short", 5L, "covered", 10L);
        var rows = StuckMoney.evaluate(locked, orders,
                slot -> slot.equals("unknown") ? OptionalLong.empty() : OptionalLong.of(slot.equals("covered") ? 20 : 0),
                slot -> !slot.equals("item"));
        Map<String, String> got = new java.util.TreeMap<>();
        rows.forEach(r -> got.put(r.slot(), r.status() + " " + r.excess()));
        return assertEquals("rows (covered is absent)", new java.util.TreeMap<>(Map.of("stuck", "STUCK 400",
                "item", "ITEM_ONLY 9", "short", "SHORT -4", "unknown", "UNKNOWN 7")), got);
    }

    private TestResult test_blockers() {
        TestResult r = assertEquals("data unreadable", "blocked_data", StuckMoney.dataBlocker(true, true));
        if (!r.passed()) return r;
        r = assertEquals("no bank data", "blocked_data", StuckMoney.dataBlocker(false, false));
        if (!r.passed()) return r;
        r = assertNull("readable", StuckMoney.dataBlocker(false, true));
        if (!r.passed()) return r;
        r = assertEquals("currency change", "blocked_currency", StuckMoney.releaseBlocker(true, false, false));
        if (!r.passed()) return r;
        r = assertEquals("backup", "blocked_backup", StuckMoney.releaseBlocker(false, true, false));
        if (!r.passed()) return r;
        r = assertEquals("server offline", "blocked_offline", StuckMoney.releaseBlocker(false, false, true));
        if (!r.passed()) return r;
        return assertNull("free", StuckMoney.releaseBlocker(false, false, false));
    }

    // ── in game ──────────────────────────────────────────────────────────────

    /** Runs a test on the master with its own fixture. */
    private Supplier<TestResult> onMaster(Supplier<TestResult> test) {
        return () -> {
            if (backend == null || backend.MARKET_MANAGER == null || backend.MARKET_MANAGER.getServerMarketManager() == null)
                return skip("master only");
            manager = backend.MARKET_MANAGER.getServerMarketManager();
            check = manager.getStuckMoneyRelease();
            fixture = new TestFixture("sm542");
            fixture.setBackend(backend);
            messages.clear();
            now = System.currentTimeMillis();
            check.test_clock = () -> now;
            check.test_trustedSlaves = java.util.Set.of(); // trust left over in the world must not decide the tests
            try {
                return test.get();
            } finally {
                check.test_bankCannotAnswer = false;
                check.test_trustedSlaves = null;
                check.test_reset();
                fixture.cleanup();
            }
        };
    }

    private record Trader(IServerBankAccount account, IServerBank money, StuckMoneyRelease.Slot slot) {
        long locked() { return money.getLockedBalance(); }
    }

    private Trader trader(String name) {
        IServerBankAccount account = fixture.createBankAccount(name);
        ItemID currency = manager.getTradingCurrencyID();
        IServerBank money = account.createBank(currency, 0);
        money.deposit(FUNDS);
        return new Trader(account, money, new StuckMoneyRelease.Slot(account.getAccountNumber(), currency));
    }

    private StuckMoney.Row<StuckMoneyRelease.Slot> row(Trader t) {
        var rows = check.read(t.slot());
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** A resting buy that reserves {@code money}, of which {@code spent} was already paid. */
    private void buyOrder(ServerMarket market, Trader t, long money, long spent) {
        Order order = new Order(market.getItemID(), Order.Type.LIMIT, money, 1, System.currentTimeMillis(),
                UUID.randomUUID(), t.account().getAccountNumber());
        order.setOriginalLockedMoney(money);
        if (spent > 0)
            order.edit(spent, -spent);
        t.money().lockAmount(money - spent);
        market.putOrder(order);
    }

    private void tick(int ticks) {
        for (int i = 0; i < ticks; i++) {
            now += 50;
            check.tick();
        }
    }

    private interface Unreadable {
        TestResult run();
    }

    /**
     * Runs {@code body} while the real {@link DataManager} has the markets blocked: a temporary save with a damaged
     * market file, as in {@code SaveSafetyTestSuite}. The live markets are put back afterwards.
     */
    private TestResult withUnreadableData(Unreadable body) {
        var server = UtilitiesPlatform.getServer();
        DataManager real = backend.DATA_MANAGER;
        if (!real.save(server)) return fail("live save failed");
        var live = manager.test_getMarkets();
        Path root = null;
        try {
            root = Files.createTempDirectory("sm_stuck_money");
            DataManager temp = new DataManager();
            temp.setRelativeSavePath(root); // absolute, so it replaces the world path
            temp.setLevelSavePath(server.getWorldPath(LevelResource.ROOT));
            backend.DATA_MANAGER = temp;
            if (!temp.save(server)) return fail("temp save failed");
            Path chunk = root.resolve("MarketManager/markets/chunk_0.nbt");
            byte[] good = Files.readAllBytes(chunk);
            Files.write(chunk, "garbage".getBytes());
            temp.loadTradingData();
            if (!temp.isMarketsBlocked()) return fail("markets not blocked");
            TestResult result = body.run();
            Files.write(chunk, good);
            temp.loadTradingData(); // brings back the pending inter-market orders
            return result;
        } catch (IOException e) {
            return fail("temp save: " + e);
        } finally {
            backend.DATA_MANAGER = real;
            manager.test_setMarkets(live);
            backend.INVESTMENT_MANAGER.test_reload();
            if (root != null)
                try (var files = Files.walk(root)) {
                    files.sorted(Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
                } catch (IOException e) {
                    backend.LOGGER.error("[StuckMoneyTestSuite] could not delete " + root, e);
                }
        }
    }

    private boolean said(String key) {
        return messages.stream().anyMatch(c -> hasKey(c, KEY + key));
    }

    private static boolean hasKey(Component c, String key) {
        if (c.getContents() instanceof TranslatableContents t) {
            if (t.getKey().equals(key))
                return true;
            for (Object arg : t.getArgs()) // the reason of "aborted" is an argument
                if (arg instanceof Component part && hasKey(part, key))
                    return true;
        }
        return c.getSiblings().stream().anyMatch(s -> hasKey(s, key));
    }

    private TestResult test_listChangesNothing() {
        Trader t = trader("list");
        t.money().lockAmount(500);
        check.list(reply);
        TestResult r = assertEquals("locked unchanged", 500L, t.locked());
        if (!r.passed()) return r;
        r = assertEquals("free unchanged", FUNDS - 500, t.money().getBalance());
        if (!r.passed()) return r;
        r = assertTrue("stuck row listed", said("row_stuck"));
        if (!r.passed()) return r;
        r = assertEquals("found exactly", 500L, row(t).excess());
        if (!r.passed()) return r;
        return assertEquals("status", StuckMoney.Status.STUCK, row(t).status());
    }

    private TestResult test_livingOrders() {
        ServerMarket market = (ServerMarket) fixture.createMarket("orders");
        Trader t = trader("orders");
        buyOrder(market, t, 1000, 0);
        market.update(); // resting far below the price
        buyOrder(market, t, 800, 300); // partly filled
        market.update();
        buyOrder(market, t, 200, 0); // still queued
        TestResult r = assertNull("every order covered", row(t));
        if (!r.passed()) return r;
        t.money().lockAmount(77);
        r = assertEquals("only the extra lock", 77L, row(t).excess());
        if (!r.passed()) return r;
        // a sell order: covered items are no row, extra items are only listed
        IServerBank items = t.account().createBank(market.getItemID(), 0);
        items.deposit(1000);
        items.lockAmount(400);
        market.putOrder(new Order(market.getItemID(), Order.Type.LIMIT, -400, 1_000_000_000L, System.currentTimeMillis(),
                UUID.randomUUID(), t.account().getAccountNumber()));
        var itemSlot = new StuckMoneyRelease.Slot(t.account().getAccountNumber(), market.getItemID());
        r = assertTrue("sell order covered", check.read(itemSlot).isEmpty());
        if (!r.passed()) return r;
        items.lockAmount(5);
        r = assertEquals("items only listed", StuckMoney.Status.ITEM_ONLY, check.read(itemSlot).get(0).status());
        if (!r.passed()) return r;
        check.release(admin, itemSlot, reply);
        tick(WATCH_TICKS);
        check.confirm(admin, itemSlot, reply);
        return assertEquals("items stay locked", 405L, items.getLockedBalance());
    }

    private TestResult test_oldOrder() {
        ServerMarket market = (ServerMarket) fixture.createMarket("oldorder");
        Trader t = trader("oldorder");
        t.money().lockAmount(500);
        // a market buy from an old save: no price, no stored lock, waiting in a market in maintenance
        TestResult r = assertTrue("queued", market.putOrder(new Order(market.getItemID(), Order.Type.MARKET, 100, 0,
                System.currentTimeMillis(), UUID.randomUUID(), t.account().getAccountNumber())));
        if (!r.passed()) return r;
        market.getSettings().maintenance = true;
        check.list(reply);
        r = assertTrue("listed as skipped", said("row_old_order"));
        if (!r.passed()) return r;
        messages.clear();
        check.release(admin, t.slot(), reply);
        r = assertTrue("release refused", said("row_old_order") && !said("watching"));
        if (!r.passed()) return r;
        return assertEquals("locked unchanged", 500L, t.locked());
    }

    private TestResult test_interMarketAndInvestment() {
        ServerMarket have = (ServerMarket) fixture.createMarket("have");
        ServerMarket want = (ServerMarket) fixture.createMarket("want");
        Trader t = trader("im");
        IServerBank items = t.account().createBank(have.getItemID(), 0);
        items.deposit(1000);
        items.lockAmount(300);
        InterMarketOrder order = new InterMarketOrder(want.getItemID(), have.getItemID(), Order.Type.LIMIT, 100, 100,
                300, 100, System.currentTimeMillis(), UUID.randomUUID(), t.account().getAccountNumber(), 1);
        TestResult r = assertTrue("queued", manager.putInterMarketOrder(order));
        if (!r.passed()) return r;
        var itemSlot = new StuckMoneyRelease.Slot(t.account().getAccountNumber(), have.getItemID());
        r = assertTrue("sell leg covered", check.read(itemSlot).isEmpty());
        if (!r.passed()) return r;
        var before = manager.openOrderReservations();
        r = assertTrue("investment order queued", want.putOrder(Order.createInvestmentOrder(want.getItemID(),
                Order.Type.LIMIT, 100, 1, System.currentTimeMillis(), 987_654_321)));
        if (!r.passed()) return r;
        return assertEquals("investment orders reserve nothing in the bank", before, manager.openOrderReservations());
    }

    private TestResult test_payment() {
        Trader from = trader("payer");
        Trader to = trader("payee");
        UUID payer = fixture.createUser("payer");
        var bankManager = backend.BANK_SYSTEM_API.getServerBankManager().getSync();
        from.account().addUser(bankManager.getUserByUUID(payer),
                net.kroia.banksystem.banking.BankPermission.WITHDRAW.getValue());
        ((ServerBankAccount) to.account()).setAutoAccept(false);
        TestResult r = assertEquals("queued", PaymentResult.QUEUED, PaymentService.send(payer,
                from.slot().account(), to.slot().account(), from.slot().item(), 300));
        if (!r.passed()) return r;
        r = assertNull("payment covered", row(from));
        if (!r.passed()) return r;
        from.money().lockAmount(500);
        check.release(admin, from.slot(), reply);
        tick(WATCH_TICKS);
        r = assertEquals("released", 500L, check.confirm(admin, from.slot(), reply));
        if (!r.passed()) return r;
        r = assertEquals("payment still reserved", 300L, from.locked());
        PaymentService.cancelOutgoing(from.slot().account(), from.slot().item());
        return r;
    }

    private TestResult test_release() {
        Trader t = trader("release");
        t.money().lockAmount(500);
        List<TransactionLoggedEvent> rows = new ArrayList<>();
        Consumer<TransactionLoggedEvent> listener = e -> {
            if (e.type() == LedgerType.ADMIN_UNLOCK && e.accountNumber() == t.slot().account()) rows.add(e);
        };
        backend.BANK_SYSTEM_API.getEvents().getTransactionLoggedEvent().addListener(listener);
        try {
            check.release(admin, t.slot(), reply);
            TestResult r = assertEquals("no confirmation during the watch", 0L, check.confirm(admin, t.slot(), reply));
            if (!r.passed()) return r;
            tick(WATCH_TICKS);
            r = assertTrue("confirm question", said("confirm_prompt"));
            if (!r.passed()) return r;
            r = assertEquals("another admin can't confirm it", 0L, check.confirm(newAdmin("other"), t.slot(), reply));
            if (!r.passed()) return r;
            r = assertEquals("released", 500L, check.confirm(admin, t.slot(), reply));
            if (!r.passed()) return r;
            r = assertEquals("balance free again", FUNDS, t.money().getBalance());
            if (!r.passed()) return r;
            r = assertEquals("one history row", 1, rows.size());
            if (!r.passed()) return r;
            r = assertEquals("second confirm", 0L, check.confirm(admin, t.slot(), reply));
            if (!r.passed()) return r;
            messages.clear();
            check.release(admin, t.slot(), reply);
            r = assertTrue("second run finds nothing", said("nothing"));
            if (!r.passed()) return r;
            return assertEquals("still one row", 1, rows.size());
        } finally {
            backend.BANK_SYSTEM_API.getEvents().getTransactionLoggedEvent().removeListener(listener);
        }
    }

    private TestResult test_shortLock() {
        Trader t = trader("short");
        t.money().lockAmount(900); // only a running withdrawal
        check.release(admin, t.slot(), reply);
        tick(40);
        t.money().unlockAmount(900);
        tick(WATCH_TICKS);
        TestResult r = assertTrue("watch stopped", said("aborted"));
        if (!r.passed()) return r;
        r = assertEquals("nothing to confirm", 0L, check.confirm(admin, t.slot(), reply));
        if (!r.passed()) return r;
        // stuck 500, plus a withdrawal lock at the start and another one at the confirmation
        t.money().lockAmount(500);
        t.money().lockAmount(300);
        check.release(admin, t.slot(), reply);
        tick(40);
        t.money().unlockAmount(300);
        tick(WATCH_TICKS);
        t.money().lockAmount(200);
        r = assertEquals("smallest reading released", 500L, check.confirm(admin, t.slot(), reply));
        if (!r.passed()) return r;
        return assertEquals("the running lock stays", 200L, t.locked());
    }

    private TestResult test_orderBeforeConfirm() {
        ServerMarket market = (ServerMarket) fixture.createMarket("late");
        Trader t = trader("late");
        t.money().lockAmount(500);
        check.release(admin, t.slot(), reply);
        tick(WATCH_TICKS);
        buyOrder(market, t, 1000, 0);
        t.money().unlockAmount(100); // the stuck amount shrank meanwhile
        TestResult r = assertEquals("released the smaller amount", 400L, check.confirm(admin, t.slot(), reply));
        if (!r.passed()) return r;
        return assertEquals("order stays covered", 1000L, t.locked());
    }

    private TestResult test_expireAndAbort() {
        fixture.createMarket("expire"); // the unreadable save needs a market file
        Trader t = trader("expire");
        t.money().lockAmount(500);
        check.release(admin, t.slot(), reply);
        tick(WATCH_TICKS);
        now += 60_001;
        TestResult r = assertEquals("expired", 0L, check.confirm(admin, t.slot(), reply));
        if (!r.passed()) return r;
        messages.clear();
        check.release(admin, t.slot(), reply);
        r = withUnreadableData(() -> {
            tick(20);
            return assertTrue("uncertain reading aborts", said("aborted") && said("blocked_data"));
        });
        if (!r.passed()) return r;
        tick(WATCH_TICKS);
        r = assertTrue("no confirm question", !said("confirm_prompt"));
        if (!r.passed()) return r;
        return assertEquals("locked unchanged", 500L, t.locked());
    }

    /** /tick sprint: the ticks of a minute pass at once, the watch still waits for the real time. */
    private TestResult test_sprint() {
        Trader t = trader("sprint");
        t.money().lockAmount(500);
        check.release(admin, t.slot(), reply);
        for (int i = 0; i < WATCH_TICKS * 2; i++)
            check.tick();
        TestResult r = assertTrue("still watching", !said("confirm_prompt"));
        if (!r.passed()) return r;
        now += StuckMoneyRelease.WATCH_SECONDS * 1000L;
        tick(20);
        return assertTrue("asks after the minute", said("confirm_prompt"));
    }

    private TestResult test_noBankAnswer() {
        Trader t = trader("noanswer");
        t.money().lockAmount(500);
        // at release
        check.test_bankCannotAnswer = true;
        check.release(admin, t.slot(), reply);
        TestResult r = assertTrue("release refused", said("row_unknown") && !said("watching"));
        if (!r.passed()) return r;
        // halfway through the watch
        check.test_bankCannotAnswer = false;
        check.release(admin, t.slot(), reply);
        tick(WATCH_TICKS / 2);
        check.test_bankCannotAnswer = true;
        messages.clear();
        tick(WATCH_TICKS);
        r = assertTrue("watch stopped", said("aborted") && !said("confirm_prompt"));
        if (!r.passed()) return r;
        r = assertEquals("nothing to confirm", 0L, check.confirm(admin, t.slot(), reply));
        if (!r.passed()) return r;
        // at confirm
        check.test_bankCannotAnswer = false;
        check.release(admin, t.slot(), reply);
        tick(WATCH_TICKS);
        check.test_bankCannotAnswer = true;
        r = assertEquals("confirm refused", 0L, check.confirm(admin, t.slot(), reply));
        if (!r.passed()) return r;
        return assertEquals("locked unchanged", 500L, t.locked());
    }

    private TestResult test_offlineServer() {
        Trader t = trader("offline");
        t.money().lockAmount(500);
        java.util.Set<String> offline = java.util.Set.of("sm542-offline");
        check.release(admin, t.slot(), reply);
        tick(WATCH_TICKS);
        check.test_trustedSlaves = offline;
        TestResult r = assertEquals("confirm refused", 0L, check.confirm(admin, t.slot(), reply));
        if (!r.passed()) return r;
        messages.clear();
        check.release(admin, t.slot(), reply);
        r = assertTrue("release refused", said("blocked_offline") && !said("watching"));
        if (!r.passed()) return r;
        messages.clear();
        check.list(reply);
        r = assertTrue("list still works and says why", said("row_stuck") && said("blocked_offline"));
        if (!r.passed()) return r;
        return assertEquals("locked unchanged", 500L, t.locked());
    }

    private TestResult test_offlineDuringWatch() {
        Trader t = trader("goingoffline");
        t.money().lockAmount(500);
        check.release(admin, t.slot(), reply);
        tick(WATCH_TICKS / 2);
        check.test_trustedSlaves = java.util.Set.of("sm542-offline");
        tick(WATCH_TICKS);
        TestResult r = assertTrue("watch stopped", said("aborted") && said("blocked_offline") && !said("confirm_prompt"));
        if (!r.passed()) return r;
        check.test_trustedSlaves = java.util.Set.of();
        return assertEquals("nothing to confirm", 0L, check.confirm(admin, t.slot(), reply));
    }

    private TestResult test_oneWatchPerAdmin() {
        Trader first = trader("first");
        Trader second = trader("second");
        first.money().lockAmount(500);
        second.money().lockAmount(600);
        check.release(admin, first.slot(), reply);
        check.release(newAdmin("other"), first.slot(), reply);
        TestResult r = assertTrue("a watched account is busy for others", said("busy"));
        if (!r.passed()) return r;
        check.release(admin, second.slot(), reply);
        r = assertTrue("the first watch is ended with a message", said("replaced"));
        if (!r.passed()) return r;
        tick(WATCH_TICKS);
        r = assertEquals("nothing to confirm for the first", 0L, check.confirm(admin, first.slot(), reply));
        if (!r.passed()) return r;
        return assertEquals("the second one works", 600L, check.confirm(admin, second.slot(), reply));
    }

    private TestResult test_adminGone() {
        Trader t = trader("gone");
        t.money().lockAmount(500);
        // left the server
        AtomicBoolean online = new AtomicBoolean(true);
        var leaving = new StuckMoneyRelease.Admin(UUID.randomUUID(), "leaving", online::get);
        check.release(leaving, t.slot(), reply);
        online.set(false);
        messages.clear();
        tick(WATCH_TICKS);
        TestResult r = assertTrue("ends silently", messages.isEmpty());
        if (!r.passed()) return r;
        r = assertEquals("nothing to confirm", 0L, check.confirm(leaving, t.slot(), reply));
        if (!r.passed()) return r;
        // lost the admin flag
        ServerPlayer player = FakePlayers.get(getServer(), "SM542Player");
        fixture.addUser(player.getUUID(), "SM542Player");
        fixture.setStockmarketAdmin(player.getUUID(), true);
        var flagged = check.adminOf(player.createCommandSourceStack());
        check.release(flagged, t.slot(), reply);
        tick(40);
        messages.clear();
        check.release(newAdmin("other"), t.slot(), reply);
        r = assertTrue("still watched while the flag is there", said("busy"));
        if (!r.passed()) return r;
        fixture.setStockmarketAdmin(player.getUUID(), false);
        messages.clear();
        tick(WATCH_TICKS);
        r = assertTrue("ends silently without the flag", messages.isEmpty());
        if (!r.passed()) return r;
        r = assertEquals("nothing to confirm without the flag", 0L, check.confirm(flagged, t.slot(), reply));
        if (!r.passed()) return r;
        return assertEquals("locked unchanged", 500L, t.locked());
    }

    private TestResult test_console() {
        Trader t = trader("console");
        t.money().lockAmount(500);
        CommandSourceStack source = getServer().createCommandSourceStack();
        var console = check.adminOf(source);
        check.release(console, t.slot(), reply);
        tick(WATCH_TICKS);
        TestResult r = assertTrue("confirm question", said("confirm_prompt"));
        if (!r.passed()) return r;
        return assertEquals("released", 500L, check.confirm(console, t.slot(), reply));
    }

    private TestResult test_unreadable() {
        fixture.createMarket("unreadable"); // the unreadable save needs a market file
        Trader t = trader("unreadable");
        t.money().lockAmount(500);
        check.release(admin, t.slot(), reply);
        tick(WATCH_TICKS);
        TestResult r = withUnreadableData(() -> {
            messages.clear();
            check.list(reply);
            TestResult list = assertTrue("says so and lists nothing", messages.size() == 1 && said("blocked_data"));
            if (!list.passed()) return list;
            return assertEquals("confirm does nothing", 0L, check.confirm(admin, t.slot(), reply));
        });
        if (!r.passed()) return r;
        return assertEquals("locked unchanged", 500L, t.locked());
    }

    // ── command ──────────────────────────────────────────────────────────────

    private void command(ServerPlayer player, String command) {
        CommandSource capture = new CommandSource() {
            @Override public void sendSystemMessage(Component component) { messages.add(component); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        int before = messages.size();
        getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack().withSource(capture), command);
        // tests run inside a server task, where the admin check answers only after a hop: wait for it
        pumpUntil(() -> messages.size() > before, 5_000);
    }

    /** "/execute as <armor stand>": op level of the console, but no player to check the admin flag of. */
    private TestResult test_entitySource() {
        Trader t = trader("entity");
        t.money().lockAmount(500);
        CommandSource capture = new CommandSource() {
            @Override public void sendSystemMessage(Component component) { messages.add(component); }
            @Override public boolean acceptsSuccess() { return true; }
            @Override public boolean acceptsFailure() { return true; }
            @Override public boolean shouldInformAdmins() { return false; }
        };
        CommandSourceStack source = getServer().createCommandSourceStack()
                .withEntity(new ArmorStand(getServer().overworld(), 0, 0, 0)).withSource(capture);
        String slot = t.slot().account() + " \"" + t.slot().item().getName() + "\"";
        for (String sub : List.of("list", "release " + slot, "confirm " + slot)) {
            messages.clear();
            getServer().getCommands().performPrefixedCommand(source, "stockmarket stuckmoney " + sub);
            TestResult r = assertTrue(sub + " refused",
                    refusedWith("message.stockmarket.command_admin_only") && messages.size() == 1);
            if (!r.passed()) return r;
        }
        return assertEquals("locked unchanged", 500L, t.locked());
    }

    private List<String> completions(ServerPlayer player, String command) {
        var dispatcher = getServer().getCommands().getDispatcher();
        var future = dispatcher.getCompletionSuggestions(dispatcher.parse(command, player.createCommandSourceStack()));
        pumpUntil(future::isDone, 5_000);
        return future.getNow(null) == null ? null
                : future.join().getList().stream().map(suggestion -> suggestion.getText()).toList();
    }

    private TestResult test_completion() {
        ServerPlayer player = FakePlayers.get(getServer(), "SM542Player");
        fixture.addUser(player.getUUID(), "SM542Player");
        Trader t = trader("completion");
        t.money().lockAmount(500);
        String account = String.valueOf(t.slot().account());
        fixture.setStockmarketAdmin(player.getUUID(), false);
        TestResult r = assertEquals("no accounts for a non-admin", List.of(),
                completions(player, "stockmarket stuckmoney release "));
        if (!r.passed()) return r;
        r = assertEquals("no item for a non-admin", List.of(),
                completions(player, "stockmarket stuckmoney release " + account + " "));
        if (!r.passed()) return r;
        fixture.setStockmarketAdmin(player.getUUID(), true);
        List<String> accounts = completions(player, "stockmarket stuckmoney release ");
        return assertTrue("the admin gets the account", accounts != null && accounts.contains(account));
    }

    private boolean refusedWith(String key) {
        return messages.stream().anyMatch(c -> hasKey(c, key));
    }

    private TestResult test_nonAdmin() {
        ServerPlayer player = FakePlayers.get(getServer(), "SM542Player");
        fixture.addUser(player.getUUID(), "SM542Player");
        fixture.setStockmarketAdmin(player.getUUID(), false);
        Trader t = trader("command");
        t.money().lockAmount(500);
        String slot = t.slot().account() + " \"" + t.slot().item().getName() + "\"";
        for (String sub : List.of("list", "release " + slot, "confirm " + slot)) {
            messages.clear();
            command(player, "stockmarket stuckmoney " + sub);
            TestResult r = assertTrue(sub + " refused", refusedWith("message.stockmarket.command_admin_only")
                    && messages.size() == 1);
            if (!r.passed()) return r;
        }
        fixture.setStockmarketAdmin(player.getUUID(), true);
        messages.clear();
        command(player, "stockmarket stuckmoney list");
        TestResult r = assertTrue("an admin gets the list", said("row_stuck"));
        if (!r.passed()) return r;
        messages.clear();
        command(player, "stockmarket stuckmoney release " + slot);
        r = assertTrue("the release command starts the watch", said("watching"));
        if (!r.passed()) return r;
        r = assertEquals("locked unchanged", 500L, t.locked());
        if (!r.passed()) return r;
        tick(WATCH_TICKS);
        r = assertTrue("confirm question", said("confirm_prompt"));
        if (!r.passed()) return r;
        command(player, "stockmarket stuckmoney confirm " + slot);
        r = assertTrue("released message", said("released"));
        if (!r.passed()) return r;
        return assertEquals("released through the command", 0L, t.locked());
    }

    /** Trusted and untrusted slaves: the command answers "master only" and sends nothing to the master. */
    private TestResult test_slave() {
        if (backend == null || backend.MARKET_MANAGER == null || !backend.MARKET_MANAGER.isSlave())
            return skip("slave only");
        ServerPlayer player = FakePlayers.get(getServer(), "SM542Player");
        for (String sub : List.of("list", "release 1 \"minecraft:diamond\"", "confirm 1 \"minecraft:diamond\"")) {
            messages.clear();
            command(player, "stockmarket stuckmoney " + sub);
            TestResult r = assertTrue(sub + " refused on a slave", refusedWith("message.stockmarket.command_master_only"));
            if (!r.passed()) return r;
        }
        return pass("ok");
    }
}
