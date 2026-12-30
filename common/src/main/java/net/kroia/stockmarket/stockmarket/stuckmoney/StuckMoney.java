package net.kroia.stockmarket.stockmarket.stuckmoney;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * SM-542: the calculation of {@code /stockmarket stuckmoney}, without any server access: how much of a locked
 * bank balance no living order and no BankSystem payment holds.
 */
public final class StuckMoney {

    private StuckMoney() {}

    /** Order reservation of a slot whose real amount can't be known. Such a slot is never released. */
    public static final long UNKNOWN_AMOUNT = Long.MAX_VALUE;

    /** What can be said about one locked balance. Only {@link #STUCK} may ever be released. */
    public enum Status {
        /** Money locked beyond all known reservations. */
        STUCK,
        /** More items locked than reserved. The old bug only affected money, so this is only listed. */
        ITEM_ONLY,
        /** Less is locked than the reservations need. */
        SHORT,
        /** A waiting buy order doesn't store how much it locked ({@link #UNKNOWN_AMOUNT}). */
        UNKNOWN_ORDER,
        /**
         * BankSystem can't tell its own reservations: an unclear (broken off) withdrawal on the account, account or
         * slot missing, or external currency unavailable.
         */
        UNKNOWN
    }

    /**
     * @param slot     the account and item
     * @param locked   the locked balance (raw)
     * @param reserved what StockMarket orders and BankSystem payments hold (raw); only the orders for {@link Status#UNKNOWN}
     * @param status   see {@link Status}
     */
    public record Row<K>(K slot, long locked, long reserved, Status status) {
        /** @return the locked amount that nothing holds (raw); only meaningful for STUCK and ITEM_ONLY */
        public long excess() { return locked - reserved; }
    }

    /**
     * @param locked       locked balance per slot
     * @param orders       money or items reserved by StockMarket orders per slot
     * @param bankReserved what BankSystem itself reserves for a slot; empty = it can't tell
     * @param isMoney      true for slots of the trading currency
     * @return one row per slot whose locked balance differs from the reservations or can't be checked
     */
    public static <K> List<Row<K>> evaluate(Map<K, Long> locked, Map<K, Long> orders,
                                            Function<K, OptionalLong> bankReserved, Predicate<K> isMoney) {
        Set<K> slots = new LinkedHashSet<>(locked.keySet());
        slots.addAll(orders.keySet());
        List<Row<K>> rows = new ArrayList<>();
        for (K slot : slots) {
            long held = locked.getOrDefault(slot, 0L);
            long byOrders = orders.getOrDefault(slot, 0L);
            if (held == 0 && byOrders == 0) continue;
            if (byOrders == UNKNOWN_AMOUNT) {
                rows.add(new Row<>(slot, held, byOrders, Status.UNKNOWN_ORDER));
                continue;
            }
            OptionalLong bank = bankReserved.apply(slot);
            if (bank.isEmpty()) {
                rows.add(new Row<>(slot, held, byOrders, Status.UNKNOWN));
                continue;
            }
            long reserved = byOrders + bank.getAsLong();
            if (reserved < 0) reserved = Long.MAX_VALUE; // overflow: nothing is free
            if (held == reserved) continue;
            Status status = held < reserved ? Status.SHORT : isMoney.test(slot) ? Status.STUCK : Status.ITEM_ONLY;
            rows.add(new Row<>(slot, held, reserved, status));
        }
        return rows;
    }

    /**
     * @return why nothing may even be listed, as a lang key suffix, or null
     */
    public static @Nullable String dataBlocker(boolean tradingDataBlocked, boolean bankDataAvailable) {
        return tradingDataBlocked || !bankDataAvailable ? "blocked_data" : null;
    }

    /**
     * @return why nothing may be released (listing still works), as a lang key suffix, or null
     */
    public static @Nullable String releaseBlocker(boolean currencyChangePending, boolean databasePaused,
                                                  boolean trustedServerOffline) {
        if (currencyChangePending) return "blocked_currency";
        // a withdrawal broken off on a server without link isn't known on the master yet
        if (trustedServerOffline) return "blocked_offline";
        return databasePaused ? "blocked_backup" : null;
    }
}
