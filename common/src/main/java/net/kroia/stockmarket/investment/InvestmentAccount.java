package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SM-433: the investment account of one bank account (same number, design section 3.1). Plain state, changed only by
 * {@link InvestmentManager} on the master's server thread.
 * <p>
 * The main balance is also the cross margin pool. Each item has one {@link ItemState}: its margin mode, leverage,
 * isolated balance and the position.
 */
public final class InvestmentAccount
{
    /**
     * SM-434: a resting limit order of an item, a limit entry or a take profit (design sections 2.3, 4.1). This list
     * is the source of truth; the order in the book is only a copy, never saved with the market, and placed again by
     * the manager after a restart or maintenance.
     */
    public static final class RestingOrder
    {
        /** Number within the account, stable across re-placements (requests refer to it). */
        public final long id;
        /** True = take profit (reduce-only), false = limit entry (reserves margin). */
        public final boolean takeProfit;
        /** Raw limit price. */
        public long price;
        /** Signed raw volume still open (+ buy, − sell). */
        public long volume;
        /** The copy in the book or its input buffer; null until placed. */
        @Nullable public transient Order book;

        public RestingOrder(long id, boolean takeProfit, long price, long volume)
        {
            this.id = id;
            this.takeProfit = takeProfit;
            this.price = price;
            this.volume = volume;
        }

        CompoundTag save()
        {
            CompoundTag tag = new CompoundTag();
            tag.putLong("id", id);
            tag.putBoolean("takeProfit", takeProfit);
            tag.putLong("price", price);
            tag.putLong("volume", volume);
            return tag;
        }

        static RestingOrder load(CompoundTag tag)
        {
            return new RestingOrder(NbtCompat.getLong(tag, "id"), NbtCompat.getBoolean(tag, "takeProfit"),
                    NbtCompat.getLong(tag, "price"), NbtCompat.getLong(tag, "volume"));
        }
    }

    /** Per-item state: margin settings, isolated pool and position. */
    public static final class ItemState
    {
        /** True = isolated pool, false = cross (covered by the main balance). */
        public boolean isolated = true;
        public int leverage = 1;
        /** Money in the item's isolated pool (only meaningful while {@link #isolated}). */
        public long isolatedBalance;
        /** Signed raw position size (+ long, − short). */
        public long size;
        /** Positive money the position's fills cost / brought in (see {@link InvestmentMath}). */
        public long entryValue;
        /** Profit realized on this item so far (sum of all reductions and closes). */
        public long realizedProfit;
        /** Set while the engine closes the position; the player can't act on it meanwhile. */
        public boolean liquidating;
        /** Margin call sent for this isolated pool and not yet cleared (once per crossing). */
        public boolean marginCalled;
        /** Admin lock of this item (set by the admin tools of SM-441). */
        public boolean locked;
        /** The market order that is under way, not saved (investment orders are not saved with the book). */
        @Nullable public transient Order pendingOrder;
        /** SM-434: resting limit entries and take profits, in placing order. */
        public final List<RestingOrder> orders = new ArrayList<>();
        /** SM-434: raw stop-loss trigger price; 0 = off. */
        public long stopLoss;
        /**
         * SM-498: stop loss and take profit (price, amount; 0 = none) entered with a pending limit entry of a flat item.
         * Saved with the entry, placed when it fills, dropped when no entry is left.
         */
        public long entrySl, entryTp, entryTpAmount;
        /**
         * SM-435: the open trade (position from opening to flat), for its closed-position row: start time, largest
         * signed size, volume and money of the opening and closing fills, profit realized so far, shortfall.
         */
        public long tradeOpenedMs, tradeLargestSize, tradeEntryVolume, tradeEntryMoney, tradeExitVolume, tradeExitMoney,
                tradeProfit, tradeShortfall;
        /** SM-435: what placed {@link #pendingOrder} (player, stop loss or liquidation); not saved. */
        public transient InvestmentHistory.Cause pendingCause = InvestmentHistory.Cause.PLAYER;
        /** SM-454: the player who placed {@link #pendingOrder} (cause PLAYER); null = system; not saved. */
        @Nullable public transient java.util.UUID pendingActor;

        /** @return true when the state holds nothing worth keeping */
        public boolean isEmpty()
        {
            return size == 0 && isolatedBalance == 0 && pendingOrder == null && !locked && realizedProfit == 0
                    && orders.isEmpty() && stopLoss == 0;
        }

        CompoundTag save()
        {
            CompoundTag tag = new CompoundTag();
            tag.putBoolean("isolated", isolated);
            tag.putInt("leverage", leverage);
            tag.putLong("isolatedBalance", isolatedBalance);
            tag.putLong("size", size);
            tag.putLong("entryValue", entryValue);
            tag.putLong("realizedProfit", realizedProfit);
            tag.putBoolean("liquidating", liquidating);
            tag.putBoolean("marginCalled", marginCalled);
            tag.putBoolean("locked", locked);
            tag.putLong("stopLoss", stopLoss);
            tag.putLong("entrySl", entrySl);
            tag.putLong("entryTp", entryTp);
            tag.putLong("entryTpAmount", entryTpAmount);
            tag.putLongArray("trade", new long[]{tradeOpenedMs, tradeLargestSize, tradeEntryVolume, tradeEntryMoney,
                    tradeExitVolume, tradeExitMoney, tradeProfit, tradeShortfall});
            ListTag list = new ListTag();
            for (RestingOrder r : orders) list.add(r.save());
            tag.put("orders", list);
            return tag;
        }

        static ItemState load(CompoundTag tag)
        {
            ItemState s = new ItemState();
            s.isolated = NbtCompat.getBoolean(tag, "isolated");
            s.leverage = Math.max(1, NbtCompat.getInt(tag, "leverage"));
            s.isolatedBalance = NbtCompat.getLong(tag, "isolatedBalance");
            s.size = NbtCompat.getLong(tag, "size");
            s.entryValue = NbtCompat.getLong(tag, "entryValue");
            s.realizedProfit = NbtCompat.getLong(tag, "realizedProfit");
            s.liquidating = NbtCompat.getBoolean(tag, "liquidating");
            s.marginCalled = NbtCompat.getBoolean(tag, "marginCalled");
            s.locked = NbtCompat.getBoolean(tag, "locked");
            s.stopLoss = NbtCompat.getLong(tag, "stopLoss");
            s.entrySl = NbtCompat.getLong(tag, "entrySl");
            s.entryTp = NbtCompat.getLong(tag, "entryTp");
            s.entryTpAmount = NbtCompat.getLong(tag, "entryTpAmount");
            long[] t = NbtCompat.getLongArray(tag, "trade");
            if (t.length == 8)
            {
                s.tradeOpenedMs = t[0]; s.tradeLargestSize = t[1]; s.tradeEntryVolume = t[2]; s.tradeEntryMoney = t[3];
                s.tradeExitVolume = t[4]; s.tradeExitMoney = t[5]; s.tradeProfit = t[6]; s.tradeShortfall = t[7];
            }
            ListTag list = NbtCompat.getList(tag, "orders", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) s.orders.add(RestingOrder.load(NbtCompat.getCompound(list, i)));
            return s;
        }
    }

    public final int accountNr;
    /** Main balance = cross margin pool. */
    public long mainBalance;
    /** Deposits minus withdrawals between bank and main balance (base of the account's total profit percentage). */
    public long paidIn;
    /** Admin lock of the whole account (independent of the bank account's lock). */
    public boolean locked;
    /** Margin call sent for the cross pool and not yet cleared. */
    public boolean crossMarginCalled;
    /** Counts every change; admin actions carry it to detect a moving target (design section 11). */
    public long revision;
    /** SM-434: last number given to a resting order of this account. */
    public long lastOrderId;
    /**
     * SM-436: a settlement payout to the bank account failed (bank slot missing, overflow, locked). The money stays
     * in the main balance; the flag marks the account for the admin until a payout succeeds.
     */
    public boolean payoutFailed;
    public final Map<ItemID, ItemState> items = new LinkedHashMap<>();
    /** SM-462: the positions in indices, by index number (design I8). Separate from {@link #items}. */
    public final Map<Integer, IndexPosition> indices = new LinkedHashMap<>();

    public InvestmentAccount(int accountNr)
    {
        this.accountNr = accountNr;
    }

    /** @return the item's state, created with the defaults (isolated, the given leverage) when missing */
    public ItemState getOrCreate(ItemID itemID, int defaultLeverage)
    {
        return items.computeIfAbsent(itemID, id -> {
            ItemState s = new ItemState();
            s.leverage = defaultLeverage;
            return s;
        });
    }

    /** @return true while any item has a position, an isolated balance or an order under way */
    public boolean hasOpenItems()
    {
        for (ItemState s : items.values())
            if (s.size != 0 || s.isolatedBalance != 0 || s.pendingOrder != null || !s.orders.isEmpty()) return true;
        for (IndexPosition p : indices.values())
            if (p.units != 0 || p.isolatedBalance != 0 || p.pending != null) return true;
        return false;
    }

    CompoundTag save()
    {
        CompoundTag tag = new CompoundTag();
        tag.putInt("accountNr", accountNr);
        tag.putLong("mainBalance", mainBalance);
        tag.putLong("paidIn", paidIn);
        tag.putBoolean("locked", locked);
        tag.putBoolean("crossMarginCalled", crossMarginCalled);
        tag.putLong("revision", revision);
        tag.putLong("lastOrderId", lastOrderId);
        tag.putBoolean("payoutFailed", payoutFailed);
        ListTag list = new ListTag();
        for (Map.Entry<ItemID, ItemState> e : items.entrySet())
        {
            CompoundTag item = e.getValue().save();
            item.putShort("ItemID", e.getKey().getShort());
            list.add(item);
        }
        tag.put("items", list);
        ListTag idx = new ListTag();
        for (Map.Entry<Integer, IndexPosition> e : indices.entrySet())
        {
            CompoundTag p = e.getValue().save();
            p.putInt("indexId", e.getKey());
            idx.add(p);
        }
        tag.put("indices", idx);
        return tag;
    }

    static InvestmentAccount load(CompoundTag tag)
    {
        InvestmentAccount a = new InvestmentAccount(NbtCompat.getInt(tag, "accountNr"));
        a.mainBalance = NbtCompat.getLong(tag, "mainBalance");
        a.paidIn = NbtCompat.getLong(tag, "paidIn");
        a.locked = NbtCompat.getBoolean(tag, "locked");
        a.crossMarginCalled = NbtCompat.getBoolean(tag, "crossMarginCalled");
        a.revision = NbtCompat.getLong(tag, "revision");
        a.lastOrderId = NbtCompat.getLong(tag, "lastOrderId");
        a.payoutFailed = NbtCompat.getBoolean(tag, "payoutFailed");
        ListTag list = NbtCompat.getList(tag, "items", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++)
        {
            CompoundTag item = NbtCompat.getCompound(list, i);
            a.items.put(new ItemID(NbtCompat.getShort(item, "ItemID")), ItemState.load(item));
        }
        ListTag idx = NbtCompat.getList(tag, "indices", Tag.TAG_COMPOUND);
        for (int i = 0; i < idx.size(); i++)
        {
            CompoundTag p = NbtCompat.getCompound(idx, i);
            a.indices.put(NbtCompat.getInt(p, "indexId"), IndexPosition.load(p));
        }
        return a;
    }
}
