package net.kroia.stockmarket.investment;

import net.kroia.banksystem.api.MoneyFormat;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentMath.ProfitPoint;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Function;

/**
 * SM-435: the history of one investment account (design sections 8, 10 and 12) and its row types. The rows (fills,
 * closed positions, events, profit points) live in the main database ({@link InvestmentHistoryStore}); this object
 * holds what the engine needs at once: the running statistics per item, best and worst trade, the event numbering
 * with the read mark and the last profit point per item. Master only, changed by {@link InvestmentManager} on the
 * server thread, saved with the investment state file. Kept separately from {@link InvestmentAccount}, so the history
 * survives an account that was paid out and removed.
 */
public final class InvestmentHistory
{
    /** What caused a fill, or how a position ended. Saved by ordinal: append only. */
    public enum Cause { PLAYER, LIMIT, TAKE_PROFIT, STOP_LOSS, LIQUIDATION, ADMIN, SETTLEMENT }

    /** Kind of an event. Saved by ordinal: append only. */
    public enum EventKind
    {
        DEPOSIT, WITHDRAW, TO_ISOLATED, FROM_ISOLATED, ORDER_FILLED, LIMIT_FILLED, TAKE_PROFIT_FILLED, STOP_LOSS,
        LIQUIDATED, MARGIN_CALL, ADMIN_CLOSE, SETTLEMENT, ADMIN
    }

    private static final StreamCodec<RegistryFriendlyByteBuf, Cause> CAUSE_CODEC = ExtraCodecUtils.enumStreamCodec(Cause.class);
    private static final StreamCodec<RegistryFriendlyByteBuf, EventKind> KIND_CODEC = ExtraCodecUtils.enumStreamCodec(EventKind.class);

    /**
     * One execution of an investment order.
     *
     * @param time     epoch milliseconds
     * @param item     the market item
     * @param volume   signed raw volume (+ bought, − sold)
     * @param price    raw average price of this fill
     * @param realized profit realized by this fill (0 for an opening fill)
     * @param cause    which order: player market order, limit entry, take profit, stop loss, liquidation, or a close
     *                 without an order (admin, settlement)
     */
    public record Fill(long time, ItemID item, long volume, long price, long realized, Cause cause)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Fill> STREAM_CODEC = StreamCodec.of(
                (buf, f) -> {
                    buf.writeLong(f.time);
                    ItemID.STREAM_CODEC.encode(buf, f.item);
                    buf.writeLong(f.volume);
                    buf.writeLong(f.price);
                    buf.writeLong(f.realized);
                    CAUSE_CODEC.encode(buf, f.cause);
                },
                buf -> new Fill(buf.readLong(), ItemID.STREAM_CODEC.decode(buf), buf.readLong(), buf.readLong(),
                        buf.readLong(), CAUSE_CODEC.decode(buf)));

    }

    /**
     * One position from opening to flat: one "trade" of the statistics.
     *
     * @param openedMs    epoch milliseconds of the first fill
     * @param closedMs    epoch milliseconds of the fill that made it flat
     * @param item        the market item
     * @param largestSize largest size during its life, signed (+ long, − short)
     * @param entryPrice  raw average price of the opening fills
     * @param exitPrice   raw average price of the closing fills
     * @param profit      profit or loss of the whole position (raw money)
     * @param fraction    profit ÷ the covering balance (isolated balance or main balance) just before the closing fill;
     *                    NaN when that balance was 0
     * @param endedBy     player, take profit, stop loss, liquidation, admin or settlement
     * @param shortfall   part of the loss the pool could not cover (raw money, ≥ 0)
     */
    public record ClosedPosition(long openedMs, long closedMs, ItemID item, long largestSize, long entryPrice,
                                 long exitPrice, long profit, double fraction, Cause endedBy, long shortfall)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ClosedPosition> STREAM_CODEC = StreamCodec.of(
                (buf, c) -> {
                    buf.writeLong(c.openedMs);
                    buf.writeLong(c.closedMs);
                    ItemID.STREAM_CODEC.encode(buf, c.item);
                    buf.writeLong(c.largestSize);
                    buf.writeLong(c.entryPrice);
                    buf.writeLong(c.exitPrice);
                    buf.writeLong(c.profit);
                    buf.writeDouble(c.fraction);
                    CAUSE_CODEC.encode(buf, c.endedBy);
                    buf.writeLong(c.shortfall);
                },
                buf -> new ClosedPosition(buf.readLong(), buf.readLong(), ItemID.STREAM_CODEC.decode(buf), buf.readLong(),
                        buf.readLong(), buf.readLong(), buf.readLong(), buf.readDouble(), CAUSE_CODEC.decode(buf), buf.readLong()));

        /** @return closedMs − openedMs */
        public long durationMs() { return closedMs - openedMs; }

        CompoundTag save()
        {
            CompoundTag t = new CompoundTag();
            t.putLong("o", openedMs);
            t.putLong("c", closedMs);
            t.putShort("i", item.getShort());
            t.putLong("s", largestSize);
            t.putLong("en", entryPrice);
            t.putLong("ex", exitPrice);
            t.putLong("p", profit);
            t.putDouble("f", fraction);
            t.putByte("e", (byte) endedBy.ordinal());
            t.putLong("sf", shortfall);
            return t;
        }

        static ClosedPosition load(CompoundTag t)
        {
            return new ClosedPosition(NbtCompat.getLong(t, "o"), NbtCompat.getLong(t, "c"), new ItemID(NbtCompat.getShort(t, "i")),
                    NbtCompat.getLong(t, "s"), NbtCompat.getLong(t, "en"), NbtCompat.getLong(t, "ex"), NbtCompat.getLong(t, "p"),
                    NbtCompat.getDouble(t, "f"), causeOf(NbtCompat.getByte(t, "e")), NbtCompat.getLong(t, "sf"));
        }
    }

    /**
     * One entry of the account's event list. The fields mean different things per kind; {@link #describe()} turns
     * an event into the translated line the Events tab and the chat show.
     *
     * @param id       number within the account, ascending (unread = id &gt; the account's read mark)
     * @param time     epoch milliseconds
     * @param kind     what happened
     * @param item     the item, {@link ItemID#INVALID_ID} for none (transfers to the bank, a cross-pool margin call)
     * @param volume   signed raw volume (fills: the fill; closes: the size that was closed)
     * @param price    raw price (fills: average price; closes: exit price)
     * @param amount   raw money (transfers: the amount; fills and closes: the profit)
     * @param fraction percentage as a fraction (closes: of the covering balance; margin call: the pool's loss); NaN = none
     * @param extra    liquidation: what is left in the pool; otherwise 0
     * @param text     admin: the admin's name (ADMIN_CLOSE) or the action (ADMIN); settlement: the reason; else empty
     */
    public record Event(long id, long time, EventKind kind, ItemID item, long volume, long price, long amount,
                        double fraction, long extra, String text)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Event> STREAM_CODEC = StreamCodec.of(
                (buf, e) -> {
                    buf.writeVarLong(e.id);
                    buf.writeLong(e.time);
                    KIND_CODEC.encode(buf, e.kind);
                    ItemID.STREAM_CODEC.encode(buf, e.item);
                    buf.writeLong(e.volume);
                    buf.writeLong(e.price);
                    buf.writeLong(e.amount);
                    buf.writeDouble(e.fraction);
                    buf.writeLong(e.extra);
                    ByteBufCodecs.STRING_UTF8.encode(buf, e.text);
                },
                buf -> new Event(buf.readVarLong(), buf.readLong(), KIND_CODEC.decode(buf), ItemID.STREAM_CODEC.decode(buf),
                        buf.readLong(), buf.readLong(), buf.readLong(), buf.readDouble(), buf.readLong(),
                        ByteBufCodecs.STRING_UTF8.decode(buf)));

        /**
         * A new event; the number and time are set when it is added to a history.
         *
         * @see Event the meaning of the fields per kind
         */
        public static Event of(EventKind kind, @Nullable ItemID item, long volume, long price, long amount, double fraction,
                               long extra, @Nullable String text)
        {
            return new Event(0, 0, kind, item == null ? ItemID.INVALID_ID : item, volume, price, amount, fraction, extra,
                    text == null ? "" : text);
        }

        /** @return the event as one translated line (key {@code message.stockmarket.investment.event.<kind>}), for the server */
        public Component describe()
        {
            return describe(id -> {
                // SM-256: a wrong-item market is named after the item it was created for
                Component original = ServerMarket.originalItemNameOf(id);
                return original != null ? original : id.getStackTemplate().getHoverName();
            });
        }

        /**
         * @param itemName SM-256: names the event's item; client screens pass the market's icon name
         * @return {@link #describe()} with that item name
         */
        public Component describe(Function<ItemID, Component> itemName)
        {
            // SM-467: an index position has a negative key and its name in the text ("name" or "name|admin")
            boolean index = IndexTrading.isIndexKey(item);
            String[] parts = index ? text.split("\\|", 2) : new String[]{text};
            String adminText = index && parts.length > 1 ? parts[1] : text;
            Component name = index ? Component.literal(parts[0]) : item.isValid() ? itemName.apply(item)
                    : Component.translatable("message.stockmarket.investment.cross_pool");
            Component side = Component.translatable(volume >= 0 ? "message.stockmarket.investment.side.long"
                    : "message.stockmarket.investment.side.short");
            String key = "message.stockmarket.investment.event." + kind.name().toLowerCase(Locale.ROOT);
            return switch (kind)
            {
                case DEPOSIT, WITHDRAW -> Component.translatable(key, MoneyFormat.formatMoney(amount));
                case TO_ISOLATED, FROM_ISOLATED -> Component.translatable(key, MoneyFormat.formatMoney(amount), name);
                case ORDER_FILLED, LIMIT_FILLED -> Component.translatable(key, name, signedVolume(volume), plain(price));
                case TAKE_PROFIT_FILLED -> Component.translatable(key, name, plain(Math.abs(volume)), plain(price),
                        signedMoney(amount), percent(fraction));
                case STOP_LOSS, SETTLEMENT -> Component.translatable(key, name, side, plain(Math.abs(volume)), plain(price),
                        signedMoney(amount), percent(fraction));
                case LIQUIDATED -> Component.translatable(key, name, side, plain(Math.abs(volume)), plain(price),
                        signedMoney(amount), percent(fraction), MoneyFormat.formatMoney(extra));
                case ADMIN_CLOSE -> Component.translatable(key, name, side, plain(Math.abs(volume)), plain(price),
                        signedMoney(amount), percent(fraction), adminText);
                // existing key of SM-433: "%s %%" takes the number only
                case MARGIN_CALL -> Component.translatable("message.stockmarket.investment.margin_call", name,
                        String.format(Locale.ROOT, "%.1f", fraction * 100));
                case ADMIN -> Component.translatable(key, text);
            };
        }

    }

    /** Running statistics of one item (complete, also when old rows were dropped). */
    public static final class ItemTotals
    {
        /** Closed positions, won (profit &gt; 0), lost (profit &lt; 0), ended by liquidation. */
        public int trades, won, lost, liquidations;
        /** All profit realized on the item: closed positions and partial closes of the open one. */
        public long realized;
        /** Sum of the closed positions' fractions (for the average result per trade); NaN fractions count 0. */
        public double fractionSum;

        CompoundTag save()
        {
            CompoundTag t = new CompoundTag();
            t.putInt("n", trades);
            t.putInt("w", won);
            t.putInt("l", lost);
            t.putInt("q", liquidations);
            t.putLong("r", realized);
            t.putDouble("f", fractionSum);
            return t;
        }

        static ItemTotals load(CompoundTag t)
        {
            ItemTotals s = new ItemTotals();
            s.trades = NbtCompat.getInt(t, "n");
            s.won = NbtCompat.getInt(t, "w");
            s.lost = NbtCompat.getInt(t, "l");
            s.liquidations = NbtCompat.getInt(t, "q");
            s.realized = NbtCompat.getLong(t, "r");
            s.fractionSum = NbtCompat.getDouble(t, "f");
            return s;
        }
    }

    public final int accountNr;
    /** Number of the newest event (events are numbered 1, 2, … per account). */
    long lastEventId;
    /** Events up to this number are read. */
    long readUpTo;
    final Map<ItemID, ItemTotals> totals = new LinkedHashMap<>();
    /** Best and worst closed position by profit; null before the first. */
    @Nullable ClosedPosition best, worst;
    /** Last profit point written per item (to skip unchanged rows). */
    final Map<ItemID, ProfitPoint> lastProfit = new LinkedHashMap<>();

    InvestmentHistory(int accountNr)
    {
        this.accountNr = accountNr;
    }

    /** Which list a {@link Page} holds. */
    public enum PageKind { CLOSED, FILLS, EVENTS }

    /** Largest page {@link #page} returns. */
    public static final int MAX_PAGE = 200;

    /**
     * One page of a history list, newest first. Only the list of {@link #kind} is filled, the others are empty.
     *
     * @param kind     which list
     * @param total    rows the list holds in all (for paging)
     * @param offset   rows skipped from the newest
     * @param readUpTo events with a number up to this are read; newer ones are unread (shown orange)
     * @param unread   unread events of the account
     */
    public record Page(PageKind kind, int total, int offset, long readUpTo, int unread, List<ClosedPosition> closed,
                       List<Fill> fills, List<Event> events)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Page> STREAM_CODEC = StreamCodec.of(
                (buf, p) -> {
                    ExtraCodecUtils.enumStreamCodec(PageKind.class).encode(buf, p.kind);
                    buf.writeVarInt(p.total);
                    buf.writeVarInt(p.offset);
                    buf.writeVarLong(p.readUpTo);
                    buf.writeVarInt(p.unread);
                    ExtraCodecUtils.listStreamCodec(ClosedPosition.STREAM_CODEC).encode(buf, p.closed);
                    ExtraCodecUtils.listStreamCodec(Fill.STREAM_CODEC).encode(buf, p.fills);
                    ExtraCodecUtils.listStreamCodec(Event.STREAM_CODEC).encode(buf, p.events);
                },
                buf -> new Page(ExtraCodecUtils.enumStreamCodec(PageKind.class).decode(buf), buf.readVarInt(), buf.readVarInt(),
                        buf.readVarLong(), buf.readVarInt(), ExtraCodecUtils.listStreamCodec(ClosedPosition.STREAM_CODEC).decode(buf),
                        ExtraCodecUtils.listStreamCodec(Fill.STREAM_CODEC).decode(buf),
                        ExtraCodecUtils.listStreamCodec(Event.STREAM_CODEC).decode(buf)));

        /** @return true if the event was not read when the page was built */
        public boolean isUnread(Event e) { return e.id() > readUpTo; }
    }

    static Cause causeOf(int ordinal)
    {
        return Cause.values()[Math.max(0, Math.min(ordinal, Cause.values().length - 1))];
    }

    static EventKind kindOf(int ordinal)
    {
        return EventKind.values()[Math.max(0, Math.min(ordinal, EventKind.values().length - 1))];
    }

    ItemTotals totals(ItemID item)
    {
        return totals.computeIfAbsent(item, k -> new ItemTotals());
    }

    /** Counts a closed position in the statistics (the row itself goes to the database). */
    void addClosed(ClosedPosition c)
    {
        ItemTotals t = totals(c.item());
        t.trades++;
        if (c.profit() > 0) t.won++;
        if (c.profit() < 0) t.lost++;
        if (c.endedBy() == Cause.LIQUIDATION) t.liquidations++;
        if (!Double.isNaN(c.fraction())) t.fractionSum += c.fraction();
        if (best == null || c.profit() > best.profit()) best = c;
        if (worst == null || c.profit() < worst.profit()) worst = c;
    }

    /** @return the event with the next number and its time set */
    Event number(Event e, long now)
    {
        return new Event(++lastEventId, now, e.kind(), e.item(), e.volume(), e.price(), e.amount(), e.fraction(),
                e.extra(), e.text());
    }

    /** @return the number of unread events */
    public int unreadCount()
    {
        return (int) Math.max(0, lastEventId - readUpTo);
    }

    /**
     * Remembers a profit point unless the item's last one has the same values (rows that did not change are skipped).
     *
     * @return true if it is new and must be written
     */
    boolean takeProfitPoint(ItemID item, ProfitPoint p)
    {
        ProfitPoint last = lastProfit.get(item);
        if (last != null && last.realized() == p.realized() && last.unrealized() == p.unrealized()) return false;
        lastProfit.put(item, p);
        return true;
    }

    // ── Persistence (with the investment state) ──────────────────────────────

    CompoundTag save()
    {
        CompoundTag tag = new CompoundTag();
        tag.putInt("accountNr", accountNr);
        tag.putLong("lastEventId", lastEventId);
        tag.putLong("readUpTo", readUpTo);
        if (best != null) tag.put("best", best.save());
        if (worst != null) tag.put("worst", worst.save());
        ListTag t = new ListTag();
        for (Map.Entry<ItemID, ItemTotals> x : totals.entrySet())
        {
            CompoundTag item = x.getValue().save();
            item.putShort("ItemID", x.getKey().getShort());
            t.add(item);
        }
        tag.put("totals", t);
        ListTag p = new ListTag();
        for (Map.Entry<ItemID, ProfitPoint> x : lastProfit.entrySet())
        {
            CompoundTag item = new CompoundTag();
            item.putShort("ItemID", x.getKey().getShort());
            item.put("point", new LongArrayTag(new long[]{x.getValue().time(), x.getValue().realized(), x.getValue().unrealized()}));
            p.add(item);
        }
        tag.put("lastProfit", p);
        return tag;
    }

    static InvestmentHistory load(CompoundTag tag)
    {
        InvestmentHistory h = new InvestmentHistory(NbtCompat.getInt(tag, "accountNr"));
        h.lastEventId = NbtCompat.getLong(tag, "lastEventId");
        h.readUpTo = NbtCompat.getLong(tag, "readUpTo");
        if (NbtCompat.contains(tag, "best", Tag.TAG_COMPOUND)) h.best = ClosedPosition.load(NbtCompat.getCompound(tag, "best"));
        if (NbtCompat.contains(tag, "worst", Tag.TAG_COMPOUND)) h.worst = ClosedPosition.load(NbtCompat.getCompound(tag, "worst"));
        ListTag t = NbtCompat.getList(tag, "totals", Tag.TAG_COMPOUND);
        for (int i = 0; i < t.size(); i++)
        {
            CompoundTag item = NbtCompat.getCompound(t, i);
            h.totals.put(new ItemID(NbtCompat.getShort(item, "ItemID")), ItemTotals.load(item));
        }
        ListTag p = NbtCompat.getList(tag, "lastProfit", Tag.TAG_COMPOUND);
        for (int i = 0; i < p.size(); i++)
        {
            CompoundTag item = NbtCompat.getCompound(p, i);
            long[] d = NbtCompat.getLongArray(item, "point");
            if (d.length == 3) h.lastProfit.put(new ItemID(NbtCompat.getShort(item, "ItemID")), new ProfitPoint(d[0], d[1], d[2]));
        }
        return h;
    }

    // ── Formatting of the event lines ────────────────────────────────────────

    private static String plain(long raw)
    {
        return MoneyFormat.formatMoney(raw, "%s");
    }

    private static String signedVolume(long raw)
    {
        return (raw > 0 ? "+" : "") + plain(raw);
    }

    private static String signedMoney(long raw)
    {
        return (raw > 0 ? "+" : "") + MoneyFormat.formatMoney(raw);
    }

    private static String percent(double fraction)
    {
        return Double.isNaN(fraction) ? "–" : String.format(Locale.ROOT, "%+.1f %%", fraction * 100);
    }
}
