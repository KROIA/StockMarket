package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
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

        /** @return true when the state holds nothing worth keeping */
        public boolean isEmpty()
        {
            return size == 0 && isolatedBalance == 0 && pendingOrder == null && !locked && realizedProfit == 0;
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
    public final Map<ItemID, ItemState> items = new LinkedHashMap<>();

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
            if (s.size != 0 || s.isolatedBalance != 0 || s.pendingOrder != null) return true;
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
        ListTag list = new ListTag();
        for (Map.Entry<ItemID, ItemState> e : items.entrySet())
        {
            CompoundTag item = e.getValue().save();
            item.putShort("ItemID", e.getKey().getShort());
            list.add(item);
        }
        tag.put("items", list);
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
        ListTag list = NbtCompat.getList(tag, "items", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++)
        {
            CompoundTag item = NbtCompat.getCompound(list, i);
            a.items.put(new ItemID(NbtCompat.getShort(item, "ItemID")), ItemState.load(item));
        }
        return a;
    }
}
