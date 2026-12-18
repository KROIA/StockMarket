package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * SM-462: the definition of an index (design section 17, I1, I10): an asset made of several items, traded only through
 * the investment accounts. Legs and the leverage list are fixed once created (only an ItemID merge changes the legs,
 * see {@link IndexTrading#onItemIDsMerged}); the name and the icon can be edited later. Positions refer to the
 * stable {@link #id}, never to the name.
 */
public final class IndexDefinition
{
    /** At most this many legs (I1). */
    public static final int MAX_LEGS = 10;
    /** A leg's quantity is a whole number in {@code -MAX_QUANTITY..MAX_QUANTITY}, not 0 (I1). */
    public static final int MAX_QUANTITY = 64;
    /** Longest name in characters (I1). */
    public static final int MAX_NAME = 32;
    /** Longest icon data text; the icon is opaque to this class (the layered icon editor writes it). */
    public static final int MAX_ICON = 2048;

    /**
     * One leg of an index.
     *
     * @param item     the leg's item (its market is traded in)
     * @param quantity whole number, negative = the leg is shorted when the index is bought; never 0
     */
    public record Leg(ItemID item, int quantity)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Leg> STREAM_CODEC = StreamCodec.of(
                (buf, l) -> { ItemID.STREAM_CODEC.encode(buf, l.item); buf.writeVarInt(l.quantity); },
                buf -> new Leg(ItemID.STREAM_CODEC.decode(buf), buf.readVarInt()));
    }

    /** What is wrong with a definition (checked by {@link #checkShape}); {@code OK} when nothing. */
    public enum Problem
    {
        OK, NAME_EMPTY, NAME_TOO_LONG, NAME_TAKEN, ICON_TOO_LONG, NO_LEGS, TOO_MANY_LEGS, QUANTITY_RANGE,
        DUPLICATE_ITEM, NO_POSITIVE_LEG, LEVERAGE_LIST,
        /** A leg has no market, or its market does not allow investments (switched off, no virtual order book, share, currency). */
        LEG_NOT_TRADABLE,
        /** The legs have no common trading hours (I22). */
        NO_COMMON_HOURS
    }

    /** Stable number, never reused while the file exists. */
    public final int id;
    /** Unique (ignoring case), 1 to {@value #MAX_NAME} characters. */
    public String name;
    /** Opaque icon data, empty = none. */
    public String icon;
    /** The index's own leverage list: ascending, 1..100, no duplicates (I10). Fixed. */
    public final int[] leverages;
    /** The legs, at most {@value #MAX_LEGS}; fixed except for an ItemID merge. */
    List<Leg> legs;
    /** Investment allowed; false = close-only (own switch, I11). */
    public boolean allowed = true;
    /** Own maintenance: no investment change possible (I11). */
    public boolean maintenance;
    /** Creation time, epoch ms (the chart history starts there, I16). */
    public final long createdMs;

    public IndexDefinition(int id, String name, String icon, int[] leverages, List<Leg> legs, long createdMs)
    {
        this.id = id;
        this.name = name;
        this.icon = icon;
        this.leverages = leverages.clone();
        this.legs = List.copyOf(legs);
        this.createdMs = createdMs;
    }

    /** @return the legs (read only) */
    public List<Leg> legs() { return legs; }

    /** @return the signed quantities of the legs, in leg order */
    public int[] quantities()
    {
        int[] q = new int[legs.size()];
        for (int i = 0; i < q.length; i++) q[i] = legs.get(i).quantity;
        return q;
    }

    /** @return the leg index of an item, or -1 */
    public int legOf(ItemID item)
    {
        for (int i = 0; i < legs.size(); i++)
            if (legs.get(i).item.equals(item)) return i;
        return -1;
    }

    /**
     * Pure shape check of a definition (I1): name, icon, legs and leverage list. Market conditions and the unique
     * name are checked by {@link IndexTrading#create}.
     *
     * @param name      the name
     * @param icon      the icon data
     * @param legs      the legs
     * @param leverages the leverage list
     * @return the first problem found, {@link Problem#OK} when the shape is valid
     */
    public static Problem checkShape(@Nullable String name, @Nullable String icon, List<Leg> legs, int[] leverages)
    {
        if (name == null || name.isBlank()) return Problem.NAME_EMPTY;
        if (name.length() > MAX_NAME) return Problem.NAME_TOO_LONG;
        if (icon != null && icon.length() > MAX_ICON) return Problem.ICON_TOO_LONG;
        if (legs.isEmpty()) return Problem.NO_LEGS;
        if (legs.size() > MAX_LEGS) return Problem.TOO_MANY_LEGS;
        Set<ItemID> seen = new HashSet<>();
        boolean positive = false;
        for (Leg l : legs)
        {
            if (l.quantity == 0 || Math.abs(l.quantity) > MAX_QUANTITY) return Problem.QUANTITY_RANGE;
            if (l.item.getShort() == 0 || !seen.add(l.item)) return Problem.DUPLICATE_ITEM; // 0 = no item
            positive |= l.quantity > 0;
        }
        if (!positive) return Problem.NO_POSITIVE_LEG;
        if (leverages.length == 0) return Problem.LEVERAGE_LIST;
        int last = 0;
        for (int l : leverages)
        {
            if (l < 1 || l > 100 || l <= last) return Problem.LEVERAGE_LIST; // ascending, unique
            last = l;
        }
        return Problem.OK;
    }

    /** @return whether two names are the same index name (ignoring case and surrounding spaces) */
    public static boolean sameName(String a, String b)
    {
        return a.trim().toLowerCase(Locale.ROOT).equals(b.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Common trading window of several markets (I22). Each window is {@code {open, close}} in minutes of the day
     * with the semantics of {@code MarketSettings}: always open when open == close or (open ≤ 0 and close ≥ 1440),
     * a window with open &gt; close wraps over midnight.
     *
     * @param windows the legs' windows
     * @return true when at least one minute of the day lies inside every window
     */
    public static boolean haveCommonHours(List<int[]> windows)
    {
        for (int minute = 0; minute < 1440; minute++)
        {
            boolean all = true;
            for (int[] w : windows)
                if (!inWindow(w[0], w[1], minute)) { all = false; break; }
            if (all) return true;
        }
        return false;
    }

    /** @return whether a minute of the day lies in the window (same rules as {@code MarketSettings.isWithinTradingHours}) */
    public static boolean inWindow(int open, int close, int minute)
    {
        if (open == close || (open <= 0 && close >= 1440)) return true;
        return open < close ? minute >= open && minute < close : minute >= open || minute < close;
    }

    // ── Wire and file ────────────────────────────────────────────────────────

    /** Wire form (definition only; the effective state is {@link IndexTrading.Info}). */
    public static final StreamCodec<RegistryFriendlyByteBuf, IndexDefinition> STREAM_CODEC = StreamCodec.of(
            (buf, d) -> {
                buf.writeVarInt(d.id);
                buf.writeUtf(d.name);
                buf.writeUtf(d.icon, MAX_ICON);
                buf.writeVarInt(d.leverages.length);
                for (int l : d.leverages) buf.writeVarInt(l);
                buf.writeVarInt(d.legs.size());
                for (Leg l : d.legs) Leg.STREAM_CODEC.encode(buf, l);
                buf.writeBoolean(d.allowed);
                buf.writeBoolean(d.maintenance);
                buf.writeLong(d.createdMs);
            },
            buf -> {
                int id = buf.readVarInt();
                String name = buf.readUtf();
                String icon = buf.readUtf(MAX_ICON);
                int[] lev = new int[buf.readVarInt()];
                for (int i = 0; i < lev.length; i++) lev[i] = buf.readVarInt();
                int n = buf.readVarInt();
                List<Leg> legs = new ArrayList<>(n);
                for (int i = 0; i < n; i++) legs.add(Leg.STREAM_CODEC.decode(buf));
                boolean allowed = buf.readBoolean(), maintenance = buf.readBoolean();
                IndexDefinition d = new IndexDefinition(id, name, icon, lev, legs, buf.readLong());
                d.allowed = allowed;
                d.maintenance = maintenance;
                return d;
            });

    CompoundTag save()
    {
        CompoundTag tag = new CompoundTag();
        tag.putInt("id", id);
        tag.putString("name", name);
        tag.putString("icon", icon);
        tag.putIntArray("leverages", leverages);
        tag.putBoolean("allowed", allowed);
        tag.putBoolean("maintenance", maintenance);
        tag.putLong("created", createdMs);
        ListTag list = new ListTag();
        for (Leg l : legs)
        {
            CompoundTag t = new CompoundTag();
            t.putShort("ItemID", l.item.getShort());
            t.putInt("quantity", l.quantity);
            list.add(t);
        }
        tag.put("legs", list);
        return tag;
    }

    static IndexDefinition load(CompoundTag tag)
    {
        ListTag list = NbtCompat.getList(tag, "legs", Tag.TAG_COMPOUND);
        List<Leg> legs = new ArrayList<>();
        for (int i = 0; i < list.size(); i++)
        {
            CompoundTag t = NbtCompat.getCompound(list, i);
            legs.add(new Leg(new ItemID(NbtCompat.getShort(t, "ItemID")), NbtCompat.getInt(t, "quantity")));
        }
        IndexDefinition d = new IndexDefinition(NbtCompat.getInt(tag, "id"), NbtCompat.getString(tag, "name"),
                NbtCompat.getString(tag, "icon"), NbtCompat.getIntArray(tag, "leverages"), legs, NbtCompat.getLong(tag, "created"));
        d.allowed = NbtCompat.getBoolean(tag, "allowed");
        d.maintenance = NbtCompat.getBoolean(tag, "maintenance");
        return d;
    }
}
