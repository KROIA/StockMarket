package net.kroia.stockmarket.stockmarket.stuckmoney;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.networking.multi_server.MultiServerManager;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * SM-542: finds and releases money left locked by the limit order bug fixed in SM-537. Master only (it belongs to
 * the {@link ServerMarketManager}, so it ends with the server), server thread only; no network request leads here.
 * <p>
 * Releasing takes two steps. {@link #release} watches one account for {@value #WATCH_SECONDS} seconds and keeps the
 * smallest excess, because a running withdrawal locks money for a moment without telling anyone. {@link #confirm}
 * reads again and releases at most that amount in the same tick. An admin has one watch at a time; it ends silently
 * when he leaves or loses the admin flag, and nothing is remembered over a restart.
 */
public final class StuckMoneyRelease {

    public static final int WATCH_SECONDS = 60;
    private static final int TICKS_PER_READING = 20;
    private static final long CONFIRM_MILLIS = 60_000;
    private static final String KEY = "commands.stockmarket.stuckmoney.";

    /** One locked balance: a bank account and an item. */
    public record Slot(int account, ItemID item) {}

    /**
     * The admin running the command.
     *
     * @param uuid       null = console or command block
     * @param name       for the ledger row and the server log
     * @param stillThere false once the admin left or lost the admin flag; ends the watch
     */
    public record Admin(@Nullable UUID uuid, String name, BooleanSupplier stillThere) {}

    /** @return the admin behind a command source that already passed the admin check */
    public Admin adminOf(CommandSourceStack source) {
        ServerPlayer player = source.getPlayer();
        if (player == null)
            return new Admin(null, source.getTextName(), () -> true);
        UUID uuid = player.getUUID();
        return new Admin(uuid, source.getTextName(),
                () -> !player.hasDisconnected() && markets.isStockmarketAdmin(uuid));
    }

    private static final class Watch {
        final Admin admin;
        final Consumer<Component> reply;
        final long startMillis;
        long smallest;
        int ticks;

        Watch(Admin admin, Consumer<Component> reply, long first, long startMillis) {
            this.startMillis = startMillis;
            this.admin = admin;
            this.reply = reply;
            this.smallest = first;
        }
    }

    private record PendingKey(@Nullable UUID admin, Slot slot) {}

    private record Pending(long amount, long expiresMillis) {}

    private final ServerMarketManager markets;
    private final StockMarketModBackend.ServerInstances backend;
    private final Map<Slot, Watch> watches = new LinkedHashMap<>();
    private final Map<PendingKey, Pending> pending = new HashMap<>();
    /** Test hook: the time source of the watch and of the confirmation. */
    public LongSupplier test_clock = System::currentTimeMillis;
    /** Test hook: behave as if BankSystem gave no answer for its own reservations. */
    public boolean test_bankCannotAnswer = false;
    /** Test hook: the trusted slave servers to expect instead of the real ones; null = real. */
    public @Nullable Set<String> test_trustedSlaves = null;

    public StuckMoneyRelease(ServerMarketManager markets, StockMarketModBackend.ServerInstances backend) {
        this.markets = markets;
        this.backend = backend;
    }

    // ── reading ──────────────────────────────────────────────────────────────

    private static @Nullable ISyncServerBankManager banks() {
        var manager = BankSystemMod.getAPI().getServerBankManager();
        return manager == null ? null : manager.getSync();
    }

    /** The one place that asks BankSystem what it reserves itself (queued payments). */
    OptionalLong reservedByBankSystem(Slot slot) {
        if (test_bankCannotAnswer) return OptionalLong.empty();
        return banks().getReservedByBankSystem(slot.account(), slot.item());
    }

    private @Nullable String dataBlocker() {
        return StuckMoney.dataBlocker(backend.DATA_MANAGER.isTradingDataBlocked(), banks() != null);
    }

    private @Nullable String releaseBlocker() {
        String blocker = dataBlocker();
        if (blocker != null) return blocker;
        return StuckMoney.releaseBlocker(markets.isCurrencyChangePendingRestart(),
                backend.DATABASE_MANAGER != null && backend.DATABASE_MANAGER.isPausedForBackup(), trustedSlaveOffline());
    }

    private boolean trustedSlaveOffline() {
        Set<String> trusted = test_trustedSlaves != null ? test_trustedSlaves : banks().getTrustedSlaveServers();
        return !MultiServerManager.getConnectedSlaveIDs().containsAll(trusted);
    }

    /**
     * One reading of all locked balances, or of one. Changes nothing.
     *
     * @param only the slot to check, or null for all
     * @return the balances that don't match their reservations; check {@link StuckMoney#dataBlocker} before
     */
    public List<StuckMoney.Row<Slot>> read(@Nullable Slot only) {
        Map<Slot, Long> locked = new LinkedHashMap<>();
        for (IServerBankAccount account : banks().getAllBankAccounts()) {
            if (only != null && account.getAccountNumber() != only.account()) continue;
            account.getAllBanks().forEach((item, bank) -> {
                Slot slot = new Slot(account.getAccountNumber(), ItemIDManager.resolveAlias(item));
                if (bank.getLockedBalance() != 0 && (only == null || only.equals(slot)))
                    locked.merge(slot, bank.getLockedBalance(), Long::sum);
            });
        }
        Map<Slot, Long> orders = markets.openOrderReservations();
        if (only != null) orders.keySet().retainAll(Set.of(only));
        ItemID currency = ItemIDManager.resolveAlias(markets.getTradingCurrencyID());
        return StuckMoney.evaluate(locked, orders, this::reservedByBankSystem, slot -> slot.item().equals(currency));
    }

    private @Nullable StuckMoney.Row<Slot> readOne(Slot slot) {
        List<StuckMoney.Row<Slot>> rows = read(slot);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ── step 1: list ─────────────────────────────────────────────────────────

    /** Writes every locked balance that doesn't match its reservations to {@code reply}. Changes nothing. */
    public void list(Consumer<Component> reply) {
        String blocker = dataBlocker();
        if (blocker != null) {
            reply.accept(Component.translatable(KEY + blocker));
            return;
        }
        List<StuckMoney.Row<Slot>> rows = read(null);
        if (rows.isEmpty()) {
            reply.accept(Component.translatable(KEY + "none"));
            return;
        }
        reply.accept(Component.translatable(KEY + "header"));
        boolean releasable = false;
        for (StuckMoney.Row<Slot> row : rows) {
            releasable |= row.status() == StuckMoney.Status.STUCK;
            reply.accept(describe(row));
        }
        String later = releaseBlocker();
        if (later != null)
            reply.accept(Component.translatable(KEY + later));
        else if (releasable)
            reply.accept(Component.translatable(KEY + "release_hint"));
    }

    private Component describe(StuckMoney.Row<Slot> row) {
        IServerBankAccount account = banks().getBankAccount(row.slot().account());
        String name = account == null ? "?" : account.getAccountName();
        Set<String> players = new LinkedHashSet<>();
        if (account != null) {
            if (account.getPersonalBankOwnerData() != null) players.add(account.getPersonalBankOwnerData().userName());
            account.getUserData().forEach(user -> players.add(user.userName));
        }
        Component item = row.slot().item().getStack().getHoverName();
        Object[] head = {row.slot().account(), name, players.isEmpty() ? "-" : String.join(", ", players), item};
        List<Object> args = new ArrayList<>(List.of(head));
        String key = switch (row.status()) {
            case STUCK -> { args.add(MoneyFormat.format(row.excess())); yield "row_stuck"; }
            case ITEM_ONLY -> { args.add(MoneyFormat.format(row.excess())); yield "row_item"; }
            case SHORT -> {
                args.add(MoneyFormat.format(row.locked()));
                args.add(MoneyFormat.format(row.reserved()));
                yield "row_short";
            }
            case UNKNOWN_ORDER -> { args.add(MoneyFormat.format(row.locked())); yield "row_old_order"; }
            case UNKNOWN -> { args.add(MoneyFormat.format(row.locked())); yield "row_unknown"; }
        };
        return Component.translatable(KEY + key, args.toArray());
    }

    // ── step 2: watch, then confirm ──────────────────────────────────────────

    /** Starts the watch of one account and item; {@code reply} gets the confirm question when it is over. */
    public void release(Admin admin, Slot slot, Consumer<Component> reply) {
        String blocker = releaseBlocker();
        if (blocker != null) {
            reply.accept(Component.translatable(KEY + blocker));
            return;
        }
        Watch running = watches.get(slot);
        if (running != null && !Objects.equals(running.admin.uuid(), admin.uuid())) {
            reply.accept(Component.translatable(KEY + "busy"));
            return;
        }
        StuckMoney.Row<Slot> row = readOne(slot);
        if (row == null || row.status() != StuckMoney.Status.STUCK) {
            reply.accept(refusal(row));
            return;
        }
        pending.remove(new PendingKey(admin.uuid(), slot));
        for (Iterator<Map.Entry<Slot, Watch>> it = watches.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Slot, Watch> old = it.next();
            if (!Objects.equals(old.getValue().admin.uuid(), admin.uuid())) continue;
            old.getValue().reply.accept(Component.translatable(KEY + "replaced", old.getKey().account()));
            it.remove();
        }
        watches.put(slot, new Watch(admin, reply, row.excess(), test_clock.getAsLong()));
        // an empty dedicated server can pause (1.21.2+) while the console waits, the watch waits with it
        reply.accept(Component.translatable(KEY + (admin.uuid() == null ? "watching_console" : "watching"),
                slot.account(), WATCH_SECONDS));
    }

    private Component refusal(@Nullable StuckMoney.Row<Slot> row) {
        return row == null ? Component.translatable(KEY + "nothing") : describe(row);
    }

    /** Server tick: one reading per second of every running watch. */
    public void tick() {
        for (Iterator<Map.Entry<Slot, Watch>> it = watches.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Slot, Watch> entry = it.next();
            Watch watch = entry.getValue();
            if (++watch.ticks % TICKS_PER_READING != 0) continue;
            if (!watch.admin.stillThere().getAsBoolean()) {
                it.remove();
                continue;
            }
            Slot slot = entry.getKey();
            String blocker = releaseBlocker();
            StuckMoney.Row<Slot> row = blocker == null ? readOne(slot) : null;
            if (row == null || row.status() != StuckMoney.Status.STUCK) {
                it.remove();
                watch.reply.accept(Component.translatable(KEY + "aborted", slot.account(),
                        blocker != null ? Component.translatable(KEY + blocker) : refusal(row)));
                continue;
            }
            watch.smallest = Math.min(watch.smallest, row.excess());
            // ticks alone are not enough: /tick sprint runs them much faster than a withdrawal finishes
            if (watch.ticks < WATCH_SECONDS * TICKS_PER_READING
                    || test_clock.getAsLong() - watch.startMillis < WATCH_SECONDS * 1000L) continue;
            it.remove();
            pending.put(new PendingKey(watch.admin.uuid(), slot),
                    new Pending(watch.smallest, test_clock.getAsLong() + CONFIRM_MILLIS));
            watch.reply.accept(Component.translatable(KEY + "confirm_prompt", MoneyFormat.format(watch.smallest),
                    slot.item().getStack().getHoverName(), slot.account(),
                    "/stockmarket stuckmoney confirm " + slot.account() + " \"" + slot.item().getName() + "\""));
        }
    }

    /**
     * Releases the smaller of the watched amount and what is stuck right now. One use per watch.
     *
     * @return the released raw amount, 0 if nothing was released
     */
    public long confirm(Admin admin, Slot slot, Consumer<Component> reply) {
        Pending confirmed = pending.remove(new PendingKey(admin.uuid(), slot));
        if (confirmed == null || test_clock.getAsLong() > confirmed.expiresMillis()) {
            reply.accept(Component.translatable(KEY + "no_pending"));
            return 0;
        }
        String blocker = releaseBlocker();
        if (blocker != null) {
            reply.accept(Component.translatable(KEY + blocker));
            return 0;
        }
        StuckMoney.Row<Slot> row = readOne(slot);
        if (row == null || row.status() != StuckMoney.Status.STUCK) {
            reply.accept(refusal(row));
            return 0;
        }
        long amount = Math.min(confirmed.amount(), row.excess());
        IServerBankAccount account = banks().getBankAccount(slot.account());
        IServerBank bank = account == null ? null : account.getBank(slot.item());
        BankStatus status = bank == null || amount > bank.getLockedBalance()
                ? BankStatus.FAILED_NOT_ENOUGH_FUNDS : bank.unlockAmount(amount);
        if (status != BankStatus.SUCCESS) {
            reply.accept(Component.translatable(KEY + "failed", status.name()));
            return 0;
        }
        // unlockAmount writes no row itself
        BankSystemMod.getAPI().getLedger().log(slot.account(), LedgerType.ADMIN_UNLOCK, slot.item(), amount,
                admin.uuid() == null ? LedgerActor.console() : LedgerActor.admin(admin.uuid(), admin.name()),
                "sm:stuckmoney", "StockMarket: stuck money released");
        // not backend.LOGGER: this line must not be switched off
        StockMarketMod.LOGGER.info("[StockMarket] {} released {} {} of stuck money on bank account {}",
                admin.name(), MoneyFormat.format(amount), slot.item().getName(), slot.account());
        reply.accept(Component.translatable(KEY + "released", MoneyFormat.format(amount),
                slot.item().getStack().getHoverName(), slot.account()));
        return amount;
    }

    /** Test hook: forgets every watch and confirmation, as a restart does. */
    public void test_reset() {
        watches.clear();
        pending.clear();
        test_clock = System::currentTimeMillis;
    }
}
