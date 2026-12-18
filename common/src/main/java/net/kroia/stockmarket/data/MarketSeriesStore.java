package net.kroia.stockmarket.data;

import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.investment.InvestmentMath;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.ToLongFunction;

/**
 * SM-450: values per market over time, in the main database ({@code MarketSeries}, {@code resources/sql/MarketSeries.sql}).
 * A series is a key (e.g. {@code oi_long}) with a {@link #register source} that reads its current value of a market;
 * adding a series is one registration line. Master only.
 * <p>
 * Rules of every series:
 * <ul>
 *   <li>The first point of a market is written when it is first sampled, also with the value 0.</li>
 *   <li>After that a point is written only when the value changed.</li>
 *   <li>At most one point per period (the smallest candle period): a later change inside the period overwrites the
 *       period's point, so the last value wins.</li>
 *   <li>After a restart the last stored point of a (series, market) is read once (lazily), so no duplicate is written.</li>
 *   <li>Old points are thinned ({@link InvestmentMath#keepTiered}: newest per 15 minutes after a day, per hour after a
 *       week, per day after 30 days) and never dropped by age.</li>
 * </ul>
 * All SQL runs on StockMarket's db-worker thread; writes are collected on the server thread and {@link #flush() flushed}
 * as one job. Reads flush first, so they see every earlier write (the worker is FIFO).
 */
public final class MarketSeriesStore
{
    /** One point of a series. */
    public record Point(long time, long value) {}

    private interface Op { void run(Connection c) throws SQLException; }

    private static final long DAY_MS = 86_400_000L;

    private final DatabaseManager db;
    private final Map<String, ToLongFunction<ItemID>> sources = new LinkedHashMap<>();
    /** Last written row per "series|item": {time, value}. Server thread only. */
    private final Map<String, long[]> rows = new HashMap<>();
    /** The lazy read of the last stored row per "series|item" (once after startup). Server thread only. */
    private final Map<String, CompletableFuture<long[]>> loads = new HashMap<>();
    private List<Op> pending = new ArrayList<>();

    public MarketSeriesStore(DatabaseManager db)
    {
        this.db = db;
    }

    /**
     * Registers a series.
     *
     * @param key    the series key stored in the table
     * @param source reads the current value of a market (server thread, raw units)
     */
    public void register(String key, ToLongFunction<ItemID> source)
    {
        sources.put(key, source);
    }

    /** @return the registered series keys */
    public Set<String> keys() { return Collections.unmodifiableSet(sources.keySet()); }

    private static String key(String series, ItemID id) { return series + "|" + (int) id.getShort(); }

    // ── writes (server thread) ───────────────────────────────────────────────

    /** Records the current value of every registered series for every market. */
    public void sample(Collection<ItemID> markets, long now, long periodMs)
    {
        for (Map.Entry<String, ToLongFunction<ItemID>> e : sources.entrySet())
            for (ItemID id : markets)
                record(e.getKey(), id, e.getValue().applyAsLong(id), now, periodMs);
    }

    /**
     * Records one value (rules in the class description).
     *
     * @param periodMs the smallest candle period
     */
    public void record(String series, ItemID id, long value, long now, long periodMs)
    {
        String k = key(series, id);
        long[] last = rows.get(k);
        if (last == null)
        {
            CompletableFuture<long[]> load = loads.computeIfAbsent(k, x -> lastRow(series, id));
            if (!load.isDone()) return; // the next sample asks again
            last = load.getNow(null);
            if (last != null) rows.put(k, last);
        }
        if (last != null && last[1] == value) return;
        if (last != null && Math.floorDiv(last[0], periodMs) == Math.floorDiv(now, periodMs))
        {
            long time = last[0];
            pending.add(c -> update(c, "UPDATE MarketSeries SET value = ? WHERE series = ? AND itemid = ? AND time = ?",
                    value, series, (int) id.getShort(), time));
            last[1] = value;
        }
        else
        {
            pending.add(c -> update(c, "INSERT INTO MarketSeries (series, itemid, time, value) VALUES (?, ?, ?, ?)",
                    series, (int) id.getShort(), now, value));
            rows.put(k, new long[]{now, value});
        }
    }

    /** Forgets what is known in memory about a market, as after a restart (the rows stay). For the tests. */
    public void forgetState(ItemID id)
    {
        for (String s : sources.keySet())
        {
            rows.remove(key(s, id));
            loads.remove(key(s, id));
        }
    }

    /** Deletes the rows of a market (deleted or test market); its next sample writes a first point again. */
    public void remove(ItemID id)
    {
        for (String s : sources.keySet())
        {
            rows.remove(key(s, id));
            loads.put(key(s, id), CompletableFuture.completedFuture(null));
        }
        pending.add(c -> update(c, "DELETE FROM MarketSeries WHERE itemid = ?", (int) id.getShort()));
    }

    /**
     * Thins the rows older than a day with the tiers of {@link InvestmentMath#keepTiered}; nothing is dropped by age
     * (rows older than a year stay as the newest per day).
     *
     * @param item only this market, or null for all
     */
    public void thin(ItemID item, long now)
    {
        pending.add(c -> {
            String sql = "SELECT id, series, itemid, time FROM MarketSeries WHERE time < ?"
                    + (item == null ? "" : " AND itemid = ?") + " ORDER BY series, itemid, time";
            List<Long> drop = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(sql))
            {
                ps.setLong(1, now - DAY_MS);
                if (item != null) ps.setInt(2, item.getShort());
                try (ResultSet rs = ps.executeQuery())
                {
                    List<long[]> series = new ArrayList<>(); // {id, time} of one (series, market)
                    String key = null;
                    while (rs.next())
                    {
                        String k = rs.getString(2) + "|" + rs.getShort(3);
                        if (!k.equals(key)) { thinSeries(series, now, drop); key = k; }
                        series.add(new long[]{rs.getLong(1), rs.getLong(4)});
                    }
                    thinSeries(series, now, drop);
                }
            }
            if (drop.isEmpty()) return;
            try (PreparedStatement del = c.prepareStatement("DELETE FROM MarketSeries WHERE id = ?"))
            {
                for (long id : drop) { del.setLong(1, id); del.addBatch(); }
                del.executeBatch();
            }
        });
    }

    private static void thinSeries(List<long[]> series, long now, List<Long> drop)
    {
        long[] times = new long[series.size()];
        for (int i = 0; i < times.length; i++) times[i] = series.get(i)[1];
        boolean[] keep = InvestmentMath.keepTiered(times, now, false);
        for (int i = 0; i < keep.length; i++) if (!keep[i]) drop.add(series.get(i)[0]);
        series.clear();
    }

    /** Hands the collected writes to the db-worker as one job with one commit. */
    public void flush()
    {
        if (pending.isEmpty() || db == null) return;
        List<Op> ops = pending;
        pending = new ArrayList<>();
        try {
            db.getDatabaseThread().execute(() -> {
                try {
                    for (Op op : ops) op.run(db.getConnection());
                    db.commitTransaction();
                } catch (SQLException | RuntimeException e) {
                    StockMarketMod.LOGGER.error("[MarketSeries] writing {} rows failed", ops.size(), e);
                    try { db.getConnection().rollback(); } catch (SQLException | RuntimeException ignored) {}
                }
            });
        } catch (RuntimeException e) { // the database is closed
            StockMarketMod.LOGGER.error("[MarketSeries] {} rows lost: the database is closed", ops.size());
        }
    }

    // ── reads (any thread; the result completes on the db-worker) ────────────

    /**
     * The points of several series of a market in a time range, ascending per series; the last point before
     * {@code fromMs} of each series is included, so the lines start at the left edge.
     */
    public CompletableFuture<Map<String, List<Point>>> history(Collection<String> series, ItemID id, long fromMs, long toMs)
    {
        return read(Map.of(), c -> {
            Map<String, List<Point>> out = new LinkedHashMap<>();
            for (String s : series)
            {
                List<Point> list = new ArrayList<>();
                try (PreparedStatement ps = c.prepareStatement("SELECT time, value FROM MarketSeries"
                        + " WHERE series = ? AND itemid = ? AND time < ? ORDER BY time DESC LIMIT 1"))
                {
                    ps.setString(1, s);
                    ps.setInt(2, id.getShort());
                    ps.setLong(3, fromMs);
                    try (ResultSet rs = ps.executeQuery()) { if (rs.next()) list.add(new Point(rs.getLong(1), rs.getLong(2))); }
                }
                try (PreparedStatement ps = c.prepareStatement("SELECT time, value FROM MarketSeries"
                        + " WHERE series = ? AND itemid = ? AND time >= ? AND time <= ? ORDER BY time"))
                {
                    ps.setString(1, s);
                    ps.setInt(2, id.getShort());
                    ps.setLong(3, fromMs);
                    ps.setLong(4, toMs);
                    try (ResultSet rs = ps.executeQuery()) { while (rs.next()) list.add(new Point(rs.getLong(1), rs.getLong(2))); }
                }
                out.put(s, list);
            }
            return out;
        });
    }

    private CompletableFuture<long[]> lastRow(String series, ItemID id)
    {
        return read(null, c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT time, value FROM MarketSeries"
                    + " WHERE series = ? AND itemid = ? ORDER BY time DESC LIMIT 1"))
            {
                ps.setString(1, series);
                ps.setInt(2, id.getShort());
                try (ResultSet rs = ps.executeQuery())
                {
                    return rs.next() ? new long[]{rs.getLong(1), rs.getLong(2)} : null;
                }
            }
        });
    }

    private interface Query<T> { T run(Connection c) throws SQLException; }

    private <T> CompletableFuture<T> read(T fallback, Query<T> query)
    {
        flush();
        if (db == null) return CompletableFuture.completedFuture(fallback);
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return query.run(db.getConnection()); // read-only: no commit
                } catch (SQLException | RuntimeException e) {
                    StockMarketMod.LOGGER.warn("[MarketSeries] reading failed: {}", e.getMessage());
                    return fallback;
                }
            }, db.getDatabaseThread());
        } catch (RuntimeException e) { // the database is closed
            return CompletableFuture.completedFuture(fallback);
        }
    }

    private static void update(Connection c, String sql, Object... args) throws SQLException
    {
        try (PreparedStatement ps = c.prepareStatement(sql))
        {
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            ps.executeUpdate();
        }
    }
}
