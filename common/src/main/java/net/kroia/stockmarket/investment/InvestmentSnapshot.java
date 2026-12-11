package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.List;

/**
 * SM-433: what a screen needs of one investment account, valued at the last traded prices. Sent by
 * {@code InvestmentSnapshotRequest} and {@code InvestmentAccountStream}. Money, prices and volumes are raw.
 *
 * @param accountNr          bank / investment account number
 * @param revision           the account's revision number
 * @param enabled            the investment feature is on (and no currency change is pending)
 * @param mainBalance        main balance (= cross pool balance)
 * @param paidIn             deposits − withdrawals
 * @param locked             investment account admin lock
 * @param bankLocked         the bank account is locked (blocks the investment account too)
 * @param crossUnrealized    unrealized profit of all cross positions
 * @param crossRequired      required margin of all cross positions
 * @param crossAvailable     money of the main balance that may be withdrawn or back new cross orders
 * @param crossLossFraction  loss of the cross pool as a fraction (−1 = equity 0)
 * @param marginCallFraction margin call threshold as a negative fraction
 * @param liquidationFraction liquidation threshold as a negative fraction
 * @param leverages          the allowed leverages
 * @param items              one entry per item with a position, balance or order
 * @param unreadEvents       SM-435: unread entries of the account's event list (the Events tab counter)
 * @param markets            SM-436: the investment rules of every market (tradable or close-only, its leverages)
 * @param payoutFailed       SM-436: a settlement payout failed; the money waits in the main balance for the admin
 * @param indexPositions     SM-462: the account's positions in indices (separate from the item positions)
 */
public record InvestmentSnapshot(int accountNr, long revision, boolean enabled, long mainBalance, long paidIn,
                                 boolean locked, boolean bankLocked, long crossUnrealized, long crossRequired,
                                 long crossAvailable, double crossLossFraction, double marginCallFraction,
                                 double liquidationFraction, List<Integer> leverages, List<Item> items, int unreadEvents,
                                 List<MarketRule> markets, boolean payoutFailed, List<IndexTrading.Position> indexPositions)
{
    /**
     * SM-436: the investment rules of one market, as the server applies them.
     *
     * @param itemID    the market item
     * @param tradable  new or larger positions may be opened; false = close-only (investments switched off for the
     *                  market, no virtual order book, a company share or the currency): only reducing orders work
     * @param leverages the leverages a new position on this market may use (the market's own list or the global one)
     */
    public record MarketRule(ItemID itemID, boolean tradable, List<Integer> leverages)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, MarketRule> STREAM_CODEC = StreamCodec.of(
                (buf, r) -> {
                    ItemID.STREAM_CODEC.encode(buf, r.itemID);
                    buf.writeBoolean(r.tradable);
                    buf.writeVarInt(r.leverages.size());
                    for (int l : r.leverages) buf.writeVarInt(l);
                },
                buf -> {
                    ItemID id = ItemID.STREAM_CODEC.decode(buf);
                    boolean tradable = buf.readBoolean();
                    int n = buf.readVarInt();
                    List<Integer> leverages = new ArrayList<>(n);
                    for (int k = 0; k < n; k++) leverages.add(buf.readVarInt());
                    return new MarketRule(id, tradable, leverages);
                });
    }

    /** @return the rule of a market, or null when the snapshot has none for it */
    public @org.jetbrains.annotations.Nullable MarketRule market(ItemID itemID)
    {
        for (MarketRule r : markets)
            if (r.itemID.equals(itemID)) return r;
        return null;
    }

    /**
     * One item of the account.
     *
     * @param itemID           the market item
     * @param isolated         isolated (true) or cross margin
     * @param leverage         the item's leverage
     * @param isolatedBalance  isolated pool balance
     * @param size             signed position size
     * @param entryValue       entry value (entry price = entryValue × scale ÷ |size|)
     * @param price            last traded price used for the valuation
     * @param unrealized       unrealized profit
     * @param requiredMargin   required margin of the position
     * @param available        isolated: money that may leave the pool or back a new order; cross: same as the account's
     * @param lossFraction     isolated: loss of the pool; cross: the cross pool's
     * @param liquidationPrice liquidation price; for a cross position at the current prices of the other positions
     * @param realizedProfit   profit realized on the item so far
     * @param liquidating      the engine is closing the position
     * @param orderPending     a market order is under way
     * @param locked           admin item lock
     * @param stopLoss         SM-434: stop-loss trigger price, 0 = off
     * @param orders           SM-434: resting limit entries and take profits
     */
    public record Item(ItemID itemID, boolean isolated, int leverage, long isolatedBalance, long size, long entryValue,
                       long price, long unrealized, long requiredMargin, long available, double lossFraction,
                       long liquidationPrice, long realizedProfit, boolean liquidating, boolean orderPending,
                       boolean locked, long stopLoss, List<Resting> orders)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Item> STREAM_CODEC = StreamCodec.of(
                (buf, i) -> {
                    ItemID.STREAM_CODEC.encode(buf, i.itemID);
                    buf.writeBoolean(i.isolated);
                    buf.writeVarInt(i.leverage);
                    buf.writeLong(i.isolatedBalance);
                    buf.writeLong(i.size);
                    buf.writeLong(i.entryValue);
                    buf.writeLong(i.price);
                    buf.writeLong(i.unrealized);
                    buf.writeLong(i.requiredMargin);
                    buf.writeLong(i.available);
                    buf.writeDouble(i.lossFraction);
                    buf.writeLong(i.liquidationPrice);
                    buf.writeLong(i.realizedProfit);
                    buf.writeBoolean(i.liquidating);
                    buf.writeBoolean(i.orderPending);
                    buf.writeBoolean(i.locked);
                    buf.writeLong(i.stopLoss);
                    buf.writeVarInt(i.orders.size());
                    for (Resting r : i.orders) Resting.STREAM_CODEC.encode(buf, r);
                },
                buf -> {
                    Item i = new Item(ItemID.STREAM_CODEC.decode(buf), buf.readBoolean(), buf.readVarInt(), buf.readLong(),
                            buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(),
                            buf.readDouble(), buf.readLong(), buf.readLong(), buf.readBoolean(), buf.readBoolean(),
                            buf.readBoolean(), buf.readLong(), new ArrayList<>());
                    int n = buf.readVarInt();
                    for (int k = 0; k < n; k++) i.orders.add(Resting.STREAM_CODEC.decode(buf));
                    return i;
                });
    }

    /**
     * SM-434: one resting order of an item.
     *
     * @param id         the order's number (for change and cancel)
     * @param takeProfit take profit (true) or limit entry (false)
     * @param price      raw limit price
     * @param volume     signed raw volume still open
     */
    public record Resting(long id, boolean takeProfit, long price, long volume)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Resting> STREAM_CODEC = StreamCodec.of(
                (buf, r) -> {
                    buf.writeVarLong(r.id);
                    buf.writeBoolean(r.takeProfit);
                    buf.writeLong(r.price);
                    buf.writeLong(r.volume);
                },
                buf -> new Resting(buf.readVarLong(), buf.readBoolean(), buf.readLong(), buf.readLong()));
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, InvestmentSnapshot> STREAM_CODEC = StreamCodec.of(
            (buf, s) -> {
                buf.writeVarInt(s.accountNr);
                buf.writeLong(s.revision);
                buf.writeBoolean(s.enabled);
                buf.writeLong(s.mainBalance);
                buf.writeLong(s.paidIn);
                buf.writeBoolean(s.locked);
                buf.writeBoolean(s.bankLocked);
                buf.writeLong(s.crossUnrealized);
                buf.writeLong(s.crossRequired);
                buf.writeLong(s.crossAvailable);
                buf.writeDouble(s.crossLossFraction);
                buf.writeDouble(s.marginCallFraction);
                buf.writeDouble(s.liquidationFraction);
                buf.writeVarInt(s.leverages.size());
                for (int l : s.leverages) buf.writeVarInt(l);
                buf.writeVarInt(s.items.size());
                for (Item i : s.items) Item.STREAM_CODEC.encode(buf, i);
                buf.writeVarInt(s.unreadEvents);
                buf.writeVarInt(s.markets.size());
                for (MarketRule r : s.markets) MarketRule.STREAM_CODEC.encode(buf, r);
                buf.writeBoolean(s.payoutFailed);
                buf.writeVarInt(s.indexPositions.size());
                for (IndexTrading.Position p : s.indexPositions) IndexTrading.Position.STREAM_CODEC.encode(buf, p);
            },
            buf -> {
                int accountNr = buf.readVarInt();
                long revision = buf.readLong();
                boolean enabled = buf.readBoolean();
                long main = buf.readLong(), paidIn = buf.readLong();
                boolean locked = buf.readBoolean(), bankLocked = buf.readBoolean();
                long cu = buf.readLong(), cr = buf.readLong(), ca = buf.readLong();
                double cl = buf.readDouble(), mc = buf.readDouble(), lq = buf.readDouble();
                int n = buf.readVarInt();
                List<Integer> leverages = new ArrayList<>(n);
                for (int k = 0; k < n; k++) leverages.add(buf.readVarInt());
                int m = buf.readVarInt();
                List<Item> items = new ArrayList<>(m);
                for (int k = 0; k < m; k++) items.add(Item.STREAM_CODEC.decode(buf));
                int unread = buf.readVarInt();
                int r = buf.readVarInt();
                List<MarketRule> markets = new ArrayList<>(r);
                for (int k = 0; k < r; k++) markets.add(MarketRule.STREAM_CODEC.decode(buf));
                boolean payoutFailed = buf.readBoolean();
                int ip = buf.readVarInt();
                List<IndexTrading.Position> positions = new ArrayList<>(ip);
                for (int k = 0; k < ip; k++) positions.add(IndexTrading.Position.STREAM_CODEC.decode(buf));
                return new InvestmentSnapshot(accountNr, revision, enabled, main, paidIn, locked, bankLocked, cu, cr, ca,
                        cl, mc, lq, leverages, items, unread, markets, payoutFailed, positions);
            });
}
