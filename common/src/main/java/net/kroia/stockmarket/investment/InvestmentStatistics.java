package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentHistory.ClosedPosition;
import net.kroia.stockmarket.investment.InvestmentMath.ProfitPoint;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SM-435: statistics of one investment account (design section 10): the totals, one row per item and the profit
 * series of the profit chart. Built on the master by {@link InvestmentManager#statistics}, sent by
 * {@code InvestmentStatisticsRequest}. Money is raw; fractions are 0.25 = +25 %, NaN = no percentage.
 *
 * @param accountNr   bank / investment account number
 * @param paidIn      money paid in, net (deposits − withdrawals); the base of the account percentages
 * @param best        closed position with the largest profit, or null
 * @param worst       closed position with the smallest profit, or null
 * @param items       one row per item with a closed position, realized profit or open position
 * @param totalSeries the Total line: sum of the item series (each holds its last value between points)
 * @param series      one profit series per item, ascending; the first point may lie before the requested range
 * @param currentSince when the current values take effect: the time of the last profit snapshot (a candle-period
 *                    boundary of the stored series), never the time of the request; see {@link #liveTime}
 */
public record InvestmentStatistics(int accountNr, long paidIn, @Nullable ClosedPosition best, @Nullable ClosedPosition worst,
                                   List<ItemRow> items, List<ProfitPoint> totalSeries, Map<ItemID, List<ProfitPoint>> series,
                                   long currentSince)
{
    /**
     * Statistics of one item.
     *
     * @param item         the market item
     * @param trades       closed positions
     * @param won          closed with a profit
     * @param lost         closed with a loss
     * @param liquidations closed by liquidation
     * @param realized     profit realized so far (closed positions and partial closes)
     * @param open         unrealized profit of the open position at the market price
     * @param fractionSum  sum of the closed positions' percentages (as fractions)
     */
    public record ItemRow(ItemID item, int trades, int won, int lost, int liquidations, long realized, long open, double fractionSum)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, ItemRow> STREAM_CODEC = StreamCodec.of(
                (buf, r) -> {
                    ItemID.STREAM_CODEC.encode(buf, r.item);
                    buf.writeVarInt(r.trades);
                    buf.writeVarInt(r.won);
                    buf.writeVarInt(r.lost);
                    buf.writeVarInt(r.liquidations);
                    buf.writeLong(r.realized);
                    buf.writeLong(r.open);
                    buf.writeDouble(r.fractionSum);
                },
                buf -> new ItemRow(ItemID.STREAM_CODEC.decode(buf), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                        buf.readVarInt(), buf.readLong(), buf.readLong(), buf.readDouble()));

        /** @return realized + open: where the item's line of the profit chart stands now */
        public long profit() { return realized + open; }

        /** @return average result per closed position as a fraction; NaN without one */
        public double averageFraction() { return trades == 0 ? Double.NaN : fractionSum / trades; }
    }

    private static final StreamCodec<RegistryFriendlyByteBuf, ProfitPoint> POINT_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeLong(p.time());
                buf.writeLong(p.realized());
                buf.writeLong(p.unrealized());
            },
            buf -> new ProfitPoint(buf.readLong(), buf.readLong(), buf.readLong()));
    private static final StreamCodec<RegistryFriendlyByteBuf, List<ProfitPoint>> SERIES_CODEC = ExtraCodecUtils.listStreamCodec(POINT_CODEC);
    private static final StreamCodec<RegistryFriendlyByteBuf, ClosedPosition> NULLABLE_CLOSED = ExtraCodecUtils.nullable(ClosedPosition.STREAM_CODEC);

    public static final StreamCodec<RegistryFriendlyByteBuf, InvestmentStatistics> STREAM_CODEC = StreamCodec.of(
            (buf, s) -> {
                buf.writeVarInt(s.accountNr);
                buf.writeLong(s.paidIn);
                NULLABLE_CLOSED.encode(buf, s.best);
                NULLABLE_CLOSED.encode(buf, s.worst);
                ExtraCodecUtils.listStreamCodec(ItemRow.STREAM_CODEC).encode(buf, s.items);
                SERIES_CODEC.encode(buf, s.totalSeries);
                buf.writeVarInt(s.series.size());
                for (Map.Entry<ItemID, List<ProfitPoint>> e : s.series.entrySet())
                {
                    ItemID.STREAM_CODEC.encode(buf, e.getKey());
                    SERIES_CODEC.encode(buf, e.getValue());
                }
                buf.writeLong(s.currentSince);
            },
            buf -> {
                int accountNr = buf.readVarInt();
                long paidIn = buf.readLong();
                ClosedPosition best = NULLABLE_CLOSED.decode(buf), worst = NULLABLE_CLOSED.decode(buf);
                List<ItemRow> items = ExtraCodecUtils.listStreamCodec(ItemRow.STREAM_CODEC).decode(buf);
                List<ProfitPoint> total = SERIES_CODEC.decode(buf);
                int n = buf.readVarInt();
                Map<ItemID, List<ProfitPoint>> series = new LinkedHashMap<>();
                for (int k = 0; k < n; k++) series.put(ItemID.STREAM_CODEC.decode(buf), SERIES_CODEC.decode(buf));
                return new InvestmentStatistics(accountNr, paidIn, best, worst, items, total, series, buf.readLong());
            });

    /**
     * The time of the point that carries the current value of a line: {@link #currentSince} when it is newer than the
     * line's last stored point, else -1 (no extra point: the chart carries the stored last point forward). Two
     * requests without a change in between therefore draw the newest step at the same time.
     *
     * @param points the stored points of the line, ascending (may be null or empty)
     */
    public long liveTime(@Nullable List<ProfitPoint> points)
    {
        long last = points == null || points.isEmpty() ? Long.MIN_VALUE : points.get(points.size() - 1).time();
        return currentSince > last ? currentSince : -1;
    }

    /** @return closed positions of all items */
    public int closedPositions() { return items.stream().mapToInt(ItemRow::trades).sum(); }

    /** @return closed positions with a profit */
    public int won() { return items.stream().mapToInt(ItemRow::won).sum(); }

    /** @return closed positions with a loss */
    public int lost() { return items.stream().mapToInt(ItemRow::lost).sum(); }

    /** @return closed positions that ended by liquidation */
    public int liquidations() { return items.stream().mapToInt(ItemRow::liquidations).sum(); }

    /** @return realized profit of all items */
    public long realized() { return items.stream().mapToLong(ItemRow::realized).sum(); }

    /** @return unrealized profit of all open positions */
    public long unrealized() { return items.stream().mapToLong(ItemRow::open).sum(); }

    /** @return realized + unrealized */
    public long totalProfit() { return realized() + unrealized(); }

    /** @return average result per closed position of all items (the Total row); NaN without one */
    public double averageFraction()
    {
        int n = closedPositions();
        return n == 0 ? Double.NaN : items.stream().mapToDouble(ItemRow::fractionSum).sum() / n;
    }

    /** @return realized profit relative to the money paid in; NaN when that is ≤ 0 */
    public double realizedFraction() { return InvestmentMath.fractionOf(realized(), paidIn); }

    /** @return unrealized profit relative to the money paid in; NaN when that is ≤ 0 */
    public double unrealizedFraction() { return InvestmentMath.fractionOf(unrealized(), paidIn); }

    /** @return total profit relative to the money paid in; NaN when that is ≤ 0 */
    public double totalFraction() { return InvestmentMath.fractionOf(totalProfit(), paidIn); }
}
