package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * SM-462: the position of one index in an investment account (design I8). Keyed by the index number, with its own
 * margin mode, leverage and isolated pool; it does not merge with a direct position in one of the leg items. Inside
 * it holds one small position per leg ({@link #legSize}, {@link #legEntry}, same meaning as an item's size and entry
 * value), always in the exact proportion of the leg quantities: {@code legSize[i] = units × quantity[i]}.
 * <p>
 * Plain state, changed only by {@link IndexTrading} on the master's server thread.
 */
public final class IndexPosition
{
    /**
     * A market order of the index that is under way: one investment order per leg, placed in the same tick, and the
     * fills reported so far. Settled by {@link IndexTrading} once every leg order left its market's input buffers
     * (safety rule, design 17.1): only the smallest common number of units is booked, the excess of the other legs
     * is closed again with market orders of its own.
     */
    static final class PendingOrder
    {
        /** Legs' orders, in leg order; null for a leg without volume. */
        final Order[] legOrders;
        /** Signed raw volume reported filled per leg, and the raw money of it (negative = paid). */
        final long[] filled, money;
        /** Orders that undo the excess of legs that filled more than the rest; empty while the legs are open. */
        final List<Excess> excess = new ArrayList<>();
        /** True once the legs are settled and only the excess orders are outstanding. */
        boolean settled;
        /** SM-463: the queued order this market order fills (0 = none). */
        long restingId;
        /** SM-463: cancel the rest of that order afterwards (the free money did not cover it). */
        boolean cancelRest;
        final InvestmentHistory.Cause cause;
        @Nullable final UUID actor;

        PendingOrder(int legs, InvestmentHistory.Cause cause, @Nullable UUID actor)
        {
            legOrders = new Order[legs];
            filled = new long[legs];
            money = new long[legs];
            this.cause = cause;
            this.actor = actor;
        }
    }

    /**
     * The undoing order of a leg's excess.
     *
     * @param leg       the leg
     * @param order     the market order in the opposite direction of the excess
     * @param openMoney raw money (signed like a fill: negative = paid) of the excess when it was filled
     */
    record Excess(int leg, Order order, long openMoney) {}

    /**
     * SM-463: a queued limit entry or take profit of an index (design I6, I23). It is not in any leg's book: the
     * engine step runs the walk with {@link #price} each tick and places the legs when the walk fills.
     */
    public static final class Resting
    {
        /** Number within the account (shared with the item orders' counter). */
        public final long id;
        /** True = take profit (reduce-only), false = limit entry (reserves margin). */
        public final boolean takeProfit;
        /** Limit on the index price (signed). A buy fills at this price or lower, a sell at this price or higher. */
        public final long price;
        /** Signed raw index units still open (+ buy, - sell). */
        public long units;
        /** Margin reserved for the open rest of a limit entry (0 for a take profit). */
        public long reserve;

        public Resting(long id, boolean takeProfit, long price, long units, long reserve)
        {
            this.id = id;
            this.takeProfit = takeProfit;
            this.price = price;
            this.units = units;
            this.reserve = reserve;
        }
    }

    /** True = isolated pool, false = cross (covered by the main balance). */
    public boolean isolated = true;
    public int leverage = 1;
    /** Money in the index's isolated pool (only meaningful while {@link #isolated}). */
    public long isolatedBalance;
    /** Signed raw index units (+ long, − short). */
    public long units;
    /** Signed raw size of each leg's part of the position, in leg order. */
    public long[] legSize;
    /** Positive money each leg's fills cost (leg long) or brought in (leg short), in leg order. */
    public long[] legEntry;
    /** Profit realized on this index so far. */
    public long realizedProfit;
    /** Set while the engine closes the position; the player can't act on it meanwhile. */
    public boolean liquidating;
    /** Margin call sent for this isolated pool and not yet cleared. */
    public boolean marginCalled;
    /** Admin lock of this index position. */
    public boolean locked;
    /** Stop loss on the index price (signed: an index price can be negative), only valid while {@link #stopLossSet}. */
    public long stopLoss;
    public boolean stopLossSet;
    /**
     * SM-467: the open trade (position from opening to flat) for the closed-position row: start time, largest signed
     * units, units and index-price value (units × price ÷ scale, signed) of the opening and closing fills, profit
     * realized so far, shortfall.
     */
    public long tradeOpenedMs, tradeLargestUnits, tradeEntryUnits, tradeEntryValue, tradeExitUnits, tradeExitValue,
            tradeProfit, tradeShortfall;
    /** SM-463: queued limit entries and take profits, in placing order. */
    public final List<Resting> orders = new ArrayList<>();
    /** The market order that is under way, not saved. */
    @Nullable transient PendingOrder pending;

    public IndexPosition(int legs)
    {
        legSize = new long[legs];
        legEntry = new long[legs];
    }

    /** @return true while a market order of this position is under way */
    public boolean hasPending() { return pending != null; }

    /** @return true when the state holds nothing worth keeping */
    public boolean isEmpty()
    {
        return units == 0 && isolatedBalance == 0 && pending == null && !locked && realizedProfit == 0 && !stopLossSet && orders.isEmpty();
    }

    /** @return the sum of the legs' entry values: the gross money the position cost (margin base, design I4) */
    public long grossEntry()
    {
        long sum = 0;
        for (long e : legEntry) sum += e;
        return sum;
    }

    /** @return the leg item's signed size, or 0 when the item is not a leg */
    long sizeOf(IndexDefinition def, ItemID item)
    {
        int i = def.legOf(item);
        return i < 0 ? 0 : legSize[i];
    }

    CompoundTag save()
    {
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("isolated", isolated);
        tag.putInt("leverage", leverage);
        tag.putLong("isolatedBalance", isolatedBalance);
        tag.putLong("units", units);
        tag.putLongArray("legSize", legSize);
        tag.putLongArray("legEntry", legEntry);
        tag.putLong("realizedProfit", realizedProfit);
        tag.putBoolean("liquidating", liquidating);
        tag.putBoolean("marginCalled", marginCalled);
        tag.putBoolean("locked", locked);
        tag.putLong("stopLoss", stopLoss);
        tag.putBoolean("stopLossSet", stopLossSet);
        tag.putLongArray("trade", new long[]{tradeOpenedMs, tradeLargestUnits, tradeEntryUnits, tradeEntryValue,
                tradeExitUnits, tradeExitValue, tradeProfit, tradeShortfall});
        net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
        for (Resting r : orders)
        {
            CompoundTag t = new CompoundTag();
            t.putLong("id", r.id);
            t.putBoolean("takeProfit", r.takeProfit);
            t.putLong("price", r.price);
            t.putLong("units", r.units);
            t.putLong("reserve", r.reserve);
            list.add(t);
        }
        tag.put("orders", list);
        return tag;
    }

    static IndexPosition load(CompoundTag tag)
    {
        long[] size = NbtCompat.getLongArray(tag, "legSize"), entry = NbtCompat.getLongArray(tag, "legEntry");
        IndexPosition p = new IndexPosition(size.length);
        p.legSize = size;
        p.legEntry = entry.length == size.length ? entry : new long[size.length];
        p.isolated = NbtCompat.getBoolean(tag, "isolated");
        p.leverage = Math.max(1, NbtCompat.getInt(tag, "leverage"));
        p.isolatedBalance = NbtCompat.getLong(tag, "isolatedBalance");
        p.units = NbtCompat.getLong(tag, "units");
        p.realizedProfit = NbtCompat.getLong(tag, "realizedProfit");
        p.liquidating = NbtCompat.getBoolean(tag, "liquidating");
        p.marginCalled = NbtCompat.getBoolean(tag, "marginCalled");
        p.locked = NbtCompat.getBoolean(tag, "locked");
        p.stopLoss = NbtCompat.getLong(tag, "stopLoss");
        p.stopLossSet = NbtCompat.getBoolean(tag, "stopLossSet");
        long[] t = NbtCompat.getLongArray(tag, "trade");
        if (t.length == 8)
        {
            p.tradeOpenedMs = t[0]; p.tradeLargestUnits = t[1]; p.tradeEntryUnits = t[2]; p.tradeEntryValue = t[3];
            p.tradeExitUnits = t[4]; p.tradeExitValue = t[5]; p.tradeProfit = t[6]; p.tradeShortfall = t[7];
        }
        net.minecraft.nbt.ListTag list = NbtCompat.getList(tag, "orders", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++)
        {
            CompoundTag o = NbtCompat.getCompound(list, i);
            p.orders.add(new Resting(NbtCompat.getLong(o, "id"), NbtCompat.getBoolean(o, "takeProfit"),
                    NbtCompat.getLong(o, "price"), NbtCompat.getLong(o, "units"), NbtCompat.getLong(o, "reserve")));
        }
        return p;
    }
}
