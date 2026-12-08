package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.data.DatabaseManager;
import net.kroia.stockmarket.investment.InvestmentHistory.ClosedPosition;
import net.kroia.stockmarket.investment.InvestmentHistory.Event;
import net.kroia.stockmarket.investment.InvestmentHistory.Fill;
import net.kroia.stockmarket.investment.InvestmentMath.ProfitPoint;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * SM-435: the investment history rows in the main database {@code stockdata.db} (design section 12), tables
 * {@code InvestmentFill}, {@code InvestmentClosedPosition}, {@code InvestmentEvent} and {@code InvestmentProfit}
 * ({@code resources/sql/Investment.sql}). Master only.
 * <p>
 * All SQL runs on StockMarket's {@code db-worker} thread, never on the server thread. Writes are collected on the
 * server thread and {@link #flush() flushed} once per tick as one job with one commit (like the order-record batches,
 * T-226). Reads flush first, so a page always holds every row written before it was requested (the worker is FIFO).
 */
final class InvestmentHistoryStore
{
    /** One write, run on the db-worker. */
    private interface Op { void run(Connection c) throws SQLException; }

    /** Reads one result on the db-worker. */
    private interface Query<T> { T run(Connection c) throws SQLException; }

    private static final long DAY_MS = 86_400_000L;

    private final DatabaseManager db;
    /** Writes not yet handed to the db-worker. Server thread only. */
    private List<Op> pending = new ArrayList<>();

    InvestmentHistoryStore(DatabaseManager db)
    {
        this.db = db;
    }

    // ── writes (server thread) ───────────────────────────────────────────────

    void insertFill(int accountNr, Fill f)
    {
        pending.add(c -> update(c, "INSERT INTO InvestmentFill (accountid, itemid, time, volume, price, realized, cause) VALUES (?, ?, ?, ?, ?, ?, ?)",
                accountNr, (int) f.item().getShort(), f.time(), f.volume(), f.price(), f.realized(), f.cause().ordinal()));
    }

    void insertClosed(int accountNr, ClosedPosition p)
    {
        pending.add(c -> update(c, "INSERT INTO InvestmentClosedPosition (accountid, itemid, opened_time, closed_time, largest_size, entry_price, exit_price, profit, fraction, ended_by, shortfall) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                accountNr, (int) p.item().getShort(), p.openedMs(), p.closedMs(), p.largestSize(), p.entryPrice(), p.exitPrice(),
                p.profit(), p.fraction(), p.endedBy().ordinal(), p.shortfall()));
    }

    void insertEvent(int accountNr, Event e)
    {
        pending.add(c -> update(c, "INSERT INTO InvestmentEvent (accountid, event_id, time, kind, itemid, volume, price, amount, fraction, extra, text) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                accountNr, e.id(), e.time(), e.kind().ordinal(), (int) e.item().getShort(), e.volume(), e.price(), e.amount(),
                e.fraction(), e.extra(), e.text()));
    }

    void insertProfit(int accountNr, ItemID item, ProfitPoint p)
    {
        pending.add(c -> update(c, "INSERT INTO InvestmentProfit (accountid, itemid, time, realized, unrealized) VALUES (?, ?, ?, ?, ?)",
                accountNr, (int) item.getShort(), p.time(), p.realized(), p.unrealized()));
    }

    /** Deletes every row of an account (test scratch accounts). */
    void deleteAccount(int accountNr)
    {
        pending.add(c -> {
            for (String table : new String[]{"InvestmentFill", "InvestmentClosedPosition", "InvestmentEvent", "InvestmentProfit"})
                update(c, "DELETE FROM " + table + " WHERE accountid = ?", accountNr);
        });
    }

    /**
     * Thins the profit rows older than a day in tiers ({@link InvestmentMath#keepTiered}); rows older than a year go.
     *
     * @param accountNr only this account, or null for all
     */
    void thinProfits(@org.jetbrains.annotations.Nullable Integer accountNr, long now)
    {
        pending.add(c -> {
            String sql = "SELECT id, accountid, itemid, time FROM InvestmentProfit WHERE time < ?"
                    + (accountNr == null ? "" : " AND accountid = ?") + " ORDER BY accountid, itemid, time";
            List<Long> drop = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(sql))
            {
                ps.setLong(1, now - DAY_MS);
                if (accountNr != null) ps.setInt(2, accountNr);
                try (ResultSet rs = ps.executeQuery())
                {
                    List<long[]> series = new ArrayList<>(); // {id, time} of one account and item
                    long key = Long.MIN_VALUE;
                    while (rs.next())
                    {
                        long k = ((long) rs.getInt(2) << 16) | (rs.getShort(3) & 0xFFFFL);
                        if (k != key) { thinSeries(series, now, drop, true); key = k; }
                        series.add(new long[]{rs.getLong(1), rs.getLong(4)});
                    }
                    thinSeries(series, now, drop, true);
                }
            }
            if (drop.isEmpty()) return;
            try (PreparedStatement del = c.prepareStatement("DELETE FROM InvestmentProfit WHERE id = ?"))
            {
                for (long id : drop) { del.setLong(1, id); del.addBatch(); }
                del.executeBatch();
            }
        });
    }

    /** SM-450: a new open-interest row of a market. */
    void insertOpenInterest(ItemID item, long time, long openLong, long openShort)
    {
        pending.add(c -> update(c, "INSERT INTO InvestmentOpenInterest (itemid, time, open_long, open_short) VALUES (?, ?, ?, ?)",
                (int) item.getShort(), time, openLong, openShort));
    }

    /** SM-450: a later value in the period of the row at {@code time} replaces its values (the last value wins). */
    void updateOpenInterest(ItemID item, long time, long openLong, long openShort)
    {
        pending.add(c -> update(c, "UPDATE InvestmentOpenInterest SET open_long = ?, open_short = ? WHERE itemid = ? AND time = ?",
                openLong, openShort, (int) item.getShort(), time));
    }

    /** SM-450: deletes the open-interest rows of a market (test markets). */
    void deleteOpenInterest(ItemID item)
    {
        pending.add(c -> update(c, "DELETE FROM InvestmentOpenInterest WHERE itemid = ?", (int) item.getShort()));
    }

    /**
     * SM-450: thins the open-interest rows older than a day with the same tiers as the profit rows
     * ({@link InvestmentMath#keepTiered}), but nothing is dropped by age: rows older than a year stay as the newest per day.
     *
     * @param item only this market, or null for all
     */
    void thinOpenInterest(@org.jetbrains.annotations.Nullable ItemID item, long now)
    {
        pending.add(c -> {
            String sql = "SELECT id, itemid, time FROM InvestmentOpenInterest WHERE time < ?"
                    + (item == null ? "" : " AND itemid = ?") + " ORDER BY itemid, time";
            List<Long> drop = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(sql))
            {
                ps.setLong(1, now - DAY_MS);
                if (item != null) ps.setInt(2, item.getShort());
                try (ResultSet rs = ps.executeQuery())
                {
                    List<long[]> series = new ArrayList<>(); // {id, time} of one market
                    int key = Integer.MIN_VALUE;
                    while (rs.next())
                    {
                        int k = rs.getShort(2);
                        if (k != key) { thinSeries(series, now, drop, false); key = k; }
                        series.add(new long[]{rs.getLong(1), rs.getLong(3)});
                    }
                    thinSeries(series, now, drop, false);
                }
            }
            if (drop.isEmpty()) return;
            try (PreparedStatement del = c.prepareStatement("DELETE FROM InvestmentOpenInterest WHERE id = ?"))
            {
                for (long id : drop) { del.setLong(1, id); del.addBatch(); }
                del.executeBatch();
            }
        });
    }

    private static void thinSeries(List<long[]> series, long now, List<Long> drop, boolean dropOld)
    {
        long[] times = new long[series.size()];
        for (int i = 0; i < times.length; i++) times[i] = series.get(i)[1];
        boolean[] keep = InvestmentMath.keepTiered(times, now, dropOld);
        for (int i = 0; i < keep.length; i++) if (!keep[i]) drop.add(series.get(i)[0]);
        series.clear();
    }

    /** Hands the collected writes to the db-worker as one job with one commit. */
    void flush()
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
                    StockMarketMod.LOGGER.error("[Investment] writing {} history rows failed", ops.size(), e);
                    try { db.getConnection().rollback(); } catch (SQLException | RuntimeException ignored) {}
                }
            });
        } catch (RuntimeException e) { // the database is closed: logged by DatabaseManager
            StockMarketMod.LOGGER.error("[Investment] {} history rows lost: the database is closed", ops.size());
        }
    }

    // ── reads (any thread; the result completes on the db-worker) ────────────

    /**
     * One page of a list, newest first.
     *
     * @param readUpTo the account's read mark when the request came (copied into the page)
     * @param unread   unread events at that moment
     * @param filter   SM-436: only rows of this item; null = all
     */
    CompletableFuture<InvestmentHistory.Page> page(int accountNr, InvestmentHistory.PageKind kind, int offset, int limit,
                                                   long readUpTo, int unread, @org.jetbrains.annotations.Nullable ItemID filter)
    {
        String where = filter == null ? " WHERE accountid = ?" : " WHERE accountid = ? AND itemid = ?";
        int off = Math.max(0, offset), max = Math.max(0, Math.min(limit, InvestmentHistory.MAX_PAGE));
        String table = switch (kind) { case CLOSED -> "InvestmentClosedPosition"; case FILLS -> "InvestmentFill"; case EVENTS -> "InvestmentEvent"; };
        String columns = switch (kind)
        {
            case CLOSED -> "itemid, opened_time, closed_time, largest_size, entry_price, exit_price, profit, fraction, ended_by, shortfall";
            case FILLS -> "itemid, time, volume, price, realized, cause";
            case EVENTS -> "itemid, event_id, time, kind, volume, price, amount, fraction, extra, text";
        };
        InvestmentHistory.Page empty = new InvestmentHistory.Page(kind, 0, off, readUpTo, unread, List.of(), List.of(), List.of());
        return read(empty, c -> {
            int total;
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + table + where))
            {
                ps.setInt(1, accountNr);
                if (filter != null) ps.setInt(2, filter.getShort());
                try (ResultSet rs = ps.executeQuery()) { total = rs.next() ? rs.getInt(1) : 0; }
            }
            List<ClosedPosition> closed = new ArrayList<>();
            List<Fill> fills = new ArrayList<>();
            List<Event> events = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT " + columns + " FROM " + table
                    + where + " ORDER BY id DESC LIMIT ? OFFSET ?"))
            {
                int p = 1;
                ps.setInt(p++, accountNr);
                if (filter != null) ps.setInt(p++, filter.getShort());
                ps.setInt(p++, max);
                ps.setInt(p, off);
                try (ResultSet rs = ps.executeQuery())
                {
                    while (rs.next())
                    {
                        ItemID item = new ItemID(rs.getShort(1));
                        switch (kind)
                        {
                            case CLOSED -> closed.add(new ClosedPosition(rs.getLong(2), rs.getLong(3), item, rs.getLong(4),
                                    rs.getLong(5), rs.getLong(6), rs.getLong(7), fraction(rs, 8),
                                    InvestmentHistory.causeOf(rs.getInt(9)), rs.getLong(10)));
                            case FILLS -> fills.add(new Fill(rs.getLong(2), item, rs.getLong(3), rs.getLong(4), rs.getLong(5),
                                    InvestmentHistory.causeOf(rs.getInt(6))));
                            case EVENTS -> events.add(new Event(rs.getLong(2), rs.getLong(3), InvestmentHistory.kindOf(rs.getInt(4)),
                                    item, rs.getLong(5), rs.getLong(6), rs.getLong(7), fraction(rs, 8), rs.getLong(9),
                                    rs.getString(10)));
                        }
                    }
                }
            }
            return new InvestmentHistory.Page(kind, total, off, readUpTo, unread, closed, fills, events);
        });
    }

    /**
     * The profit series of an account in a time range, per item ascending; the last row before {@code fromMs} of each
     * item is included, so the lines start at the left edge.
     */
    CompletableFuture<Map<ItemID, List<ProfitPoint>>> series(int accountNr, long fromMs, long toMs)
    {
        return read(Map.of(), c -> {
            Map<ItemID, List<ProfitPoint>> out = new LinkedHashMap<>();
            // SQLite: a bare column next to MAX() comes from the row with the maximum
            try (PreparedStatement ps = c.prepareStatement("SELECT itemid, MAX(time), realized, unrealized FROM InvestmentProfit"
                    + " WHERE accountid = ? AND time < ? GROUP BY itemid"))
            {
                ps.setInt(1, accountNr);
                ps.setLong(2, fromMs);
                addPoints(ps, out);
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT itemid, time, realized, unrealized FROM InvestmentProfit"
                    + " WHERE accountid = ? AND time >= ? AND time <= ? ORDER BY itemid, time"))
            {
                ps.setInt(1, accountNr);
                ps.setLong(2, fromMs);
                ps.setLong(3, toMs);
                addPoints(ps, out);
            }
            return out;
        });
    }

    /** SM-450: the newest open-interest row {@code {time, long, short}} of a market, or null when it has none. */
    CompletableFuture<long[]> lastOpenInterest(ItemID item)
    {
        return read(null, c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT time, open_long, open_short FROM InvestmentOpenInterest"
                    + " WHERE itemid = ? ORDER BY time DESC LIMIT 1"))
            {
                ps.setInt(1, item.getShort());
                try (ResultSet rs = ps.executeQuery())
                {
                    return rs.next() ? new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)} : null;
                }
            }
        });
    }

    /**
     * SM-450: the open-interest rows of a market in a time range, ascending; the last row before {@code fromMs} is
     * included, so the lines start at the left edge.
     *
     * @return rows {@code {time, long, short}}
     */
    CompletableFuture<List<long[]>> openInterestSeries(ItemID item, long fromMs, long toMs)
    {
        return read(List.of(), c -> {
            List<long[]> out = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT time, open_long, open_short FROM InvestmentOpenInterest"
                    + " WHERE itemid = ? AND time < ? ORDER BY time DESC LIMIT 1"))
            {
                ps.setInt(1, item.getShort());
                ps.setLong(2, fromMs);
                try (ResultSet rs = ps.executeQuery()) { if (rs.next()) out.add(new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)}); }
            }
            try (PreparedStatement ps = c.prepareStatement("SELECT time, open_long, open_short FROM InvestmentOpenInterest"
                    + " WHERE itemid = ? AND time >= ? AND time <= ? ORDER BY time"))
            {
                ps.setInt(1, item.getShort());
                ps.setLong(2, fromMs);
                ps.setLong(3, toMs);
                try (ResultSet rs = ps.executeQuery())
                {
                    while (rs.next()) out.add(new long[]{rs.getLong(1), rs.getLong(2), rs.getLong(3)});
                }
            }
            return out;
        });
    }

    private static void addPoints(PreparedStatement ps, Map<ItemID, List<ProfitPoint>> out) throws SQLException
    {
        try (ResultSet rs = ps.executeQuery())
        {
            while (rs.next())
                out.computeIfAbsent(new ItemID(rs.getShort(1)), k -> new ArrayList<>())
                        .add(new ProfitPoint(rs.getLong(2), rs.getLong(3), rs.getLong(4)));
        }
    }

    private <T> CompletableFuture<T> read(T fallback, Query<T> query)
    {
        flush();
        if (db == null) return CompletableFuture.completedFuture(fallback);
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return query.run(db.getConnection()); // read-only: no commit (see OrderRecordManager.query)
                } catch (SQLException | RuntimeException e) {
                    StockMarketMod.LOGGER.warn("[Investment] reading the history failed: {}", e.getMessage());
                    return fallback;
                }
            }, db.getDatabaseThread());
        } catch (RuntimeException e) { // the database is closed
            return CompletableFuture.completedFuture(fallback);
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** Runs one statement; NaN doubles are stored as NULL. */
    private static void update(Connection c, String sql, Object... args) throws SQLException
    {
        try (PreparedStatement ps = c.prepareStatement(sql))
        {
            for (int i = 0; i < args.length; i++)
            {
                Object a = args[i];
                if (a instanceof Double d && d.isNaN()) ps.setNull(i + 1, java.sql.Types.REAL);
                else ps.setObject(i + 1, a);
            }
            ps.executeUpdate();
        }
    }

    /** NULL (stored for NaN) reads back as NaN. */
    private static double fraction(ResultSet rs, int column) throws SQLException
    {
        double v = rs.getDouble(column);
        return rs.wasNull() ? Double.NaN : v;
    }
}
