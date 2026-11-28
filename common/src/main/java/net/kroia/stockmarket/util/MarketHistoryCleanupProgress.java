package net.kroia.stockmarket.util;

import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.data.DatabaseManager;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * SM-414: deletes the price and order history of the ItemIDs that
 * {@link net.kroia.stockmarket.StockMarketModBackend#onItemIDsRemoved} removed, and reports its progress.
 * <p>
 * Everything runs as ONE db-worker job in one transaction with one commit at the end ({@link #run}). Per-market
 * commits made every delete rewrite a large part of the table in the WAL (a market's candles are spread over the
 * whole table) and took seconds each, blocking the single db-worker queue that chart reads use too.
 * <p>
 * The percentage is weighted by rows, not by deletes: the job first counts the rows of every removed market in
 * both tables, then adds each market's rows after its delete. It is reported to
 * <ul>
 *   <li>the server log (INFO): a start line, one line per 10% step and a finish line with rows and duration;</li>
 *   <li>chat to online StockMarket admins (same check as
 *       {@link StockMarketGenericRequest#broadcastToAdmins(java.util.UUID, Component)}): the same lines, but only
 *       for a cleanup of at least {@link #MIN_ROWS_FOR_CHAT} rows;</li>
 *   <li>an admin who joins while it runs gets one line with the current progress ({@link #onPlayerJoin});</li>
 *   <li>a server stop before the end logs how far it got ({@link #onServerStop}).</li>
 * </ul>
 * SM-415: the cleanup is resumable. {@link #run} first adds the IDs to a small pending file next to the database
 * ({@link #PENDING_FILE}) and the job removes them only after its commit; {@link #resume} runs the rest again on the
 * next start. A stop before the end (job dropped from the queue, or interrupted and partly committed by
 * {@link DatabaseManager#close()}) therefore only delays the cleanup: the deletes are idempotent, markets already
 * deleted simply count 0 rows.
 * The counter is advanced on the db-worker; chat hops to the server thread.
 */
public final class MarketHistoryCleanupProgress {

    /**
     * SM-414: cleanups with fewer history rows than this are logged to the console only, no chat. 10000 rows are
     * about one week of 1-minute candles of one market; below that the deletes finish within seconds, so a chat
     * line would only be noise.
     */
    public static final long MIN_ROWS_FOR_CHAT = 10_000;

    /** IDs per {@code IN (...)} of the row count; far below SQLite's bound-parameter limit (999 on old builds). */
    private static final int COUNT_CHUNK = 500;

    /** The history tables and their market column, deleted in this order per market. */
    private static final String[][] TABLES = {{"MarketPrice", "marketid"}, {"OrderHistory", "itemid"}};

    private static final String KEY = "message.stockmarket.admin_broadcast.history_cleanup_";

    /**
     * SM-415: file name of the pending list in {@link DatabaseManager#DATABASE_PATH}: the ItemID shorts whose history
     * still has to be deleted, one per line. Next to {@code stockdata.db} because it describes rows of that file
     * (a deleted database folder takes it along); master only. Deleted when the list becomes empty.
     */
    public static final String PENDING_FILE = "history_cleanup_pending.txt";

    /** The running cleanup (master only), or null. Cleared when it finishes or the server stops. */
    private static volatile @Nullable MarketHistoryCleanupProgress current;

    private final long total;
    private final AtomicLong done = new AtomicLong();
    private final long startMillis = System.currentTimeMillis();

    /**
     * SM-414: a progress counter over {@code totalRows} rows. Normally created by {@link #run}; public for tests.
     *
     * @param totalRows number of history rows to delete (&gt; 0)
     */
    public MarketHistoryCleanupProgress(long totalRows) {
        this.total = totalRows;
    }

    /**
     * SM-414: queues the history cleanup of the removed markets as one db-worker job: counts the rows per market
     * in {@code MarketPrice} and {@code OrderHistory}, deletes market by market (markets without rows are skipped)
     * and commits once at the end. On an error the transaction is rolled back and logged. Server thread.
     *
     * <p>
     * SM-415: before queuing, the IDs are added to {@code pendingFile}; the job removes them after its commit
     * succeeded (or when there was nothing to delete). On a rollback, a dropped job or a stop they stay pending
     * and {@link #resume} deletes the rest on the next start.
     *
     * @param db             the open StockMarket database
     * @param removedMarkets ItemID shorts of the removed markets
     * @param pendingFile    the pending list ({@link #pendingFile}), or null to not persist (no resume)
     * @return completes (never exceptionally) when the job has finished, failed or could not be queued
     */
    public static CompletableFuture<Void> run(DatabaseManager db, List<Short> removedMarkets, @Nullable Path pendingFile) {
        CompletableFuture<Void> finished = new CompletableFuture<>();
        if (removedMarkets.isEmpty()) {
            finished.complete(null);
            return finished;
        }
        if (pendingFile != null)
            addPending(pendingFile, removedMarkets);
        try {
            db.getDatabaseThread().execute((DatabaseManager.SelfTimedJob) () -> {
                try {
                    if (runJob(db, removedMarkets) && pendingFile != null)
                        removePending(pendingFile, removedMarkets);
                } finally {
                    finished.complete(null);
                }
            });
        } catch (RuntimeException e) { // db-worker already shut down (logged by its rejection handler)
            finished.complete(null);
        }
        return finished;
    }

    /**
     * SM-415: on server start (master, database open, markets loaded) queues the cleanup of the IDs a previous
     * start did not finish. An ID that is in use again ({@code inUse}: it has a market or resolves to an item) is
     * not touched, only dropped from the list with a WARN; BankSystem keeps removed shorts reserved
     * (monotonic {@code nextShortCounter}), so this should never happen. Server thread.
     *
     * @param db          the open StockMarket database
     * @param pendingFile the pending list ({@link #pendingFile})
     * @param inUse       true for an ItemID short that must keep its history
     * @return completes (never exceptionally) when the resumed job has finished; already complete when nothing is pending
     */
    public static CompletableFuture<Void> resume(DatabaseManager db, Path pendingFile, Predicate<Short> inUse) {
        List<Short> pending = loadPending(pendingFile);
        if (pending.isEmpty())
            return CompletableFuture.completedFuture(null);
        List<Short> skipped = pending.stream().filter(inUse).toList();
        if (!skipped.isEmpty()) {
            StockMarketMod.LOGGER.warn("[StockMarket] Market history cleanup: ItemID(s) {} are in use again, their history is kept and they leave the pending cleanup",
                    skipped);
            removePending(pendingFile, skipped);
        }
        List<Short> ids = pending.stream().filter(inUse.negate()).toList();
        if (!ids.isEmpty())
            StockMarketMod.LOGGER.info("[StockMarket] Resuming the unfinished price/order history cleanup of {} removed markets", ids.size());
        return run(db, ids, pendingFile);
    }

    /**
     * SM-415: the pending list of this world, next to the database.
     *
     * @param server the running server
     * @return {@code <world>/data/StockMarket/Database/}{@value #PENDING_FILE}
     */
    public static Path pendingFile(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(DatabaseManager.DATABASE_PATH).resolve(PENDING_FILE);
    }

    /**
     * SM-415: reads the pending list. A missing file is an empty list; unreadable lines are skipped with a WARN.
     *
     * @param file the pending list
     * @return the pending ItemID shorts, ascending, no duplicates
     */
    public static synchronized List<Short> loadPending(Path file) {
        if (!Files.isRegularFile(file))
            return List.of();
        TreeSet<Short> ids = new TreeSet<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                line = line.strip();
                if (line.isEmpty()) continue;
                try {
                    ids.add(Short.parseShort(line));
                } catch (NumberFormatException e) {
                    StockMarketMod.LOGGER.warn("[StockMarket] {}: skipping invalid line '{}'", file.getFileName(), line);
                }
            }
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("[StockMarket] Failed to read the pending history cleanup list {}", file, e);
        }
        return new ArrayList<>(ids);
    }

    /**
     * SM-415: adds IDs to the pending list (synced to disk before it returns). Server thread.
     *
     * @param file the pending list
     * @param ids  ItemID shorts to add
     */
    public static synchronized void addPending(Path file, List<Short> ids) {
        TreeSet<Short> all = new TreeSet<>(loadPending(file));
        if (all.addAll(ids)) writePending(file, all);
    }

    /**
     * SM-415: removes IDs from the pending list; deletes the file when the list becomes empty. Any thread (db-worker).
     *
     * @param file the pending list
     * @param ids  ItemID shorts whose cleanup is done
     */
    public static synchronized void removePending(Path file, List<Short> ids) {
        TreeSet<Short> all = new TreeSet<>(loadPending(file));
        if (all.removeAll(ids)) writePending(file, all);
    }

    /** SM-415: writes the list to a temp file with SYNC and moves it over the old one; deletes the file when empty. */
    private static void writePending(Path file, TreeSet<Short> ids) {
        try {
            if (ids.isEmpty()) {
                Files.deleteIfExists(file);
                return;
            }
            Files.createDirectories(file.getParent());
            StringBuilder sb = new StringBuilder();
            for (short id : ids) sb.append(id).append('\n');
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, sb, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("[StockMarket] Failed to write the pending history cleanup list {}", file, e);
        }
    }

    /**
     * The db-worker job of {@link #run}.
     *
     * @return true when the deletes are committed or there was nothing to delete (SM-415: the IDs leave the pending list)
     */
    private static boolean runJob(DatabaseManager db, List<Short> ids) {
        Connection c = db.getConnection();
        MarketHistoryCleanupProgress p = null;
        try {
            List<Map<Short, Long>> rowsPerTable = new ArrayList<>();
            long totalRows = 0;
            for (String[] table : TABLES) {
                Map<Short, Long> rows = countRows(c, table[0], table[1], ids);
                rowsPerTable.add(rows);
                for (long n : rows.values()) totalRows += n;
            }
            if (totalRows == 0) {
                StockMarketMod.LOGGER.info("[StockMarket] Market history cleanup: {} removed markets have no price/order history, nothing to delete",
                        ids.size());
                return true;
            }
            p = new MarketHistoryCleanupProgress(totalRows);
            current = p;
            StockMarketMod.LOGGER.info("[StockMarket] Cleaning up price/order history of {} removed markets ({} rows)...",
                    ids.size(), totalRows);
            p.chat(Component.translatable(KEY + "start", ids.size(), totalRows));

            for (short id : ids) {
                for (int t = 0; t < TABLES.length; t++) {
                    Long rows = rowsPerTable.get(t).get(id);
                    if (rows == null) continue; // no rows of this market in this table
                    try (PreparedStatement ps = c.prepareStatement(
                            "DELETE FROM " + TABLES[t][0] + " WHERE " + TABLES[t][1] + " = ?")) {
                        ps.setShort(1, id);
                        ps.executeUpdate();
                    }
                    p.onRowsDeleted(rows);
                }
            }
            if (!db.commitTransaction()) { // rolled back and logged by commitTransaction
                p.abort("the commit failed, all deletes were rolled back");
                return false;
            }
            p.finish();
            return true;
        } catch (SQLException | RuntimeException e) {
            try {
                c.rollback();
            } catch (SQLException re) {
                StockMarketMod.LOGGER.error("Failed to rollback transaction {}", re.getMessage());
            }
            StockMarketMod.LOGGER.error("[StockMarket] Market history cleanup failed, rolled back", e);
            if (p != null) p.abort("it failed, all deletes were rolled back");
            return false;
        }
    }

    /**
     * SM-414: rows per market in one history table, one grouped query per {@link #COUNT_CHUNK} IDs.
     *
     * @return market short to row count; markets without rows are absent
     */
    private static Map<Short, Long> countRows(Connection c, String table, String column, List<Short> ids) throws SQLException {
        Map<Short, Long> result = new HashMap<>();
        for (int from = 0; from < ids.size(); from += COUNT_CHUNK) {
            List<Short> chunk = ids.subList(from, Math.min(ids.size(), from + COUNT_CHUNK));
            String sql = "SELECT " + column + ", COUNT(*) FROM " + table + " WHERE " + column + " IN ("
                    + "?,".repeat(chunk.size() - 1) + "?) GROUP BY " + column;
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                for (int i = 0; i < chunk.size(); i++) ps.setShort(i + 1, chunk.get(i));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) result.put(rs.getShort(1), rs.getLong(2));
                }
            }
        }
        return result;
    }

    /**
     * SM-414: adds the rows of one finished per-market delete and reports a reached 10% step (10..90; 100 is
     * reported by the finish line instead). Any thread (db-worker).
     *
     * @param rows rows the delete removed
     * @return the highest 10% step crossed by this delete (10..100), else -1
     */
    public int onRowsDeleted(long rows) {
        long after = done.addAndGet(rows);
        int step = stepReached(after - rows, after, total);
        if (step > 0 && step < 100) {
            StockMarketMod.LOGGER.info("[StockMarket] Market history cleanup: {}% ({}/{} rows)", step, after, total);
            chat(Component.translatable(KEY + "progress", step, after, total));
        }
        return step;
    }

    /** SM-414: logs (and chats) the finish line with rows and duration and ends the tracking. */
    private void finish() {
        String seconds = String.format(Locale.ROOT, "%.1f", (System.currentTimeMillis() - startMillis) / 1000.0);
        StockMarketMod.LOGGER.info("[StockMarket] Market history cleanup finished: {} rows in {} s", total, seconds);
        chat(Component.translatable(KEY + "done", total, seconds));
        if (current == this) current = null;
    }

    /** SM-414: ends the tracking of a failed cleanup with one WARN line. */
    private void abort(String why) {
        StockMarketMod.LOGGER.warn("[StockMarket] Market history cleanup stopped at {}% ({}/{} rows): {}; the history rows stay pending and are deleted on the next start",
                percent(), done(), total, why);
        if (current == this) current = null;
    }

    /**
     * SM-414: the 10% step crossed when the deleted count goes from {@code before} to {@code after}.
     *
     * @param before deleted rows before
     * @param after  deleted rows after
     * @param total  all rows
     * @return the highest crossed step in percent (10, 20, ..., 100), or -1 when no step was crossed
     */
    public static int stepReached(long before, long after, long total) {
        if (total <= 0) return -1;
        long stepAfter = after * 10 / total;
        return stepAfter > before * 10 / total ? (int) stepAfter * 10 : -1;
    }

    /** @return deleted rows so far (not yet committed while the job runs) */
    public long done() { return done.get(); }

    /** @return all rows to delete */
    public long total() { return total; }

    /** @return deleted share in whole percent (rounded down) */
    public int percent() { return (int) (done.get() * 100 / total); }

    /**
     * SM-414: a StockMarket admin who joins while a large cleanup runs gets one line with its progress.
     * Server thread.
     *
     * @param player the joining player
     */
    public static void onPlayerJoin(ServerPlayer player) {
        MarketHistoryCleanupProgress p = current;
        if (p == null || p.total < MIN_ROWS_FOR_CHAT) return;
        if (!PermissionCompat.hasPermission(player, StockMarketPermissions.NOTIFY, StockMarketPermissions.FALLBACK_LEVEL)) return;
        player.sendSystemMessage(Component.literal("[StockMarket] ")
                .append(Component.translatable(KEY + "running", p.percent(), p.done(), p.total))
                .withStyle(ChatFormatting.GOLD));
    }

    /**
     * SM-414: call after the database is closed (queued jobs drained or dropped). Logs how far an unfinished
     * cleanup got. SM-415: the rest is deleted on the next start ({@link #resume}).
     */
    public static void onServerStop() {
        MarketHistoryCleanupProgress p = current;
        current = null;
        if (p == null) return;
        StockMarketMod.LOGGER.warn("[StockMarket] Server stopped before the market history cleanup finished: {}% ({}/{} rows); the cleanup continues on the next start",
                p.percent(), p.done(), p.total);
    }

    /** Chat to online StockMarket admins on the server thread, only for a large cleanup and while the server runs. */
    private void chat(Component message) {
        if (total < MIN_ROWS_FOR_CHAT) return;
        MinecraftServer server = UtilitiesPlatform.getServer();
        if (server == null) return;
        server.execute(() -> {
            if (server.isRunning()) StockMarketGenericRequest.broadcastToAdmins(null, message);
        });
    }
}
