package net.kroia.stockmarket.util;

import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.StockMarketMod;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SM-414: progress of the price/order history deletes that
 * {@link net.kroia.stockmarket.StockMarketModBackend#onItemIDsRemoved} queues on the db-worker (two jobs per removed
 * ItemID). With 1000+ removed IDs they run for minutes after the server start, so the progress is reported:
 * <ul>
 *   <li>server log (INFO): a start line, one line per 10% step and a finish line with count and duration;</li>
 *   <li>chat to online StockMarket admins (same check as
 *       {@link StockMarketGenericRequest#broadcastToAdmins(java.util.UUID, Component)}): the same lines, but only
 *       for a cleanup of at least {@link #MIN_JOBS_FOR_CHAT} jobs;</li>
 *   <li>an admin who joins while it runs gets one line with the current progress ({@link #onPlayerJoin});</li>
 *   <li>a server stop before the end logs how far it got ({@link #onServerStop}).</li>
 * </ul>
 * Jobs complete on the db-worker; the counter is atomic and chat hops to the server thread.
 */
public final class MarketHistoryCleanupProgress {

    /** SM-414: cleanups with fewer history-delete jobs than this are logged to the console only, no chat. */
    public static final int MIN_JOBS_FOR_CHAT = 20;

    private static final String KEY = "message.stockmarket.admin_broadcast.history_cleanup_";

    /** The running cleanup (master only), or null. Cleared when it finishes or the server stops. */
    private static volatile @Nullable MarketHistoryCleanupProgress current;

    private final int total;
    private final AtomicInteger done = new AtomicInteger();
    private final long startMillis = System.currentTimeMillis();

    /**
     * SM-414: a progress counter for {@code totalJobs} jobs. Normally created by {@link #start}; public for tests.
     *
     * @param totalJobs number of queued history-delete jobs (&gt; 0)
     */
    public MarketHistoryCleanupProgress(int totalJobs) {
        this.total = totalJobs;
    }

    /**
     * SM-414: starts tracking one cleanup: logs (and, if large enough, chats) the start line and counts every job
     * as it completes (normally or exceptionally). Does not change the jobs. Server thread.
     *
     * @param removedMarkets number of removed ItemIDs whose history is deleted
     * @param jobs           the queued history-delete futures; nothing happens when empty
     */
    public static void start(int removedMarkets, List<CompletableFuture<Void>> jobs) {
        if (jobs.isEmpty()) return;
        MarketHistoryCleanupProgress p = new MarketHistoryCleanupProgress(jobs.size());
        current = p;
        StockMarketMod.LOGGER.info("[StockMarket] Cleaning up price/order history of {} removed markets ({} database jobs)...",
                removedMarkets, p.total);
        p.chat(Component.translatable(KEY + "start", removedMarkets, p.total));
        for (CompletableFuture<Void> job : jobs)
            job.whenComplete((v, e) -> p.onJobDone());
    }

    /**
     * SM-414: counts one finished job and reports a reached 10% step or the end. Any thread (db-worker).
     *
     * @return the 10% step reached by this job (10..90), 100 when this was the last job, else -1
     */
    public int onJobDone() {
        int d = done.incrementAndGet();
        if (d == total) {
            long ms = System.currentTimeMillis() - startMillis;
            String seconds = String.format(Locale.ROOT, "%.1f", ms / 1000.0);
            StockMarketMod.LOGGER.info("[StockMarket] Market history cleanup finished: {} jobs in {} s", total, seconds);
            chat(Component.translatable(KEY + "done", total, seconds));
            if (current == this) current = null;
            return 100;
        }
        int step = stepReached(d - 1, d, total);
        if (step > 0) {
            StockMarketMod.LOGGER.info("[StockMarket] Market history cleanup: {}% ({}/{} jobs)", step, d, total);
            chat(Component.translatable(KEY + "progress", step, d, total));
        }
        return step;
    }

    /**
     * SM-414: the 10% step crossed when the completed count goes from {@code before} to {@code after}.
     *
     * @param before completed jobs before
     * @param after  completed jobs after
     * @param total  all jobs
     * @return the highest crossed step in percent (10, 20, ...), or -1 when no step was crossed
     */
    public static int stepReached(int before, int after, int total) {
        if (total <= 0) return -1;
        long stepAfter = after * 10L / total;
        return stepAfter > before * 10L / total ? (int) stepAfter * 10 : -1;
    }

    /** @return completed jobs */
    public int done() { return done.get(); }

    /** @return all queued jobs */
    public int total() { return total; }

    /** @return completed share in whole percent (rounded down) */
    public int percent() { return (int) (done.get() * 100L / total); }

    /**
     * SM-414: a StockMarket admin who joins while a large cleanup runs gets one line with its progress.
     * Server thread.
     *
     * @param player the joining player
     */
    public static void onPlayerJoin(ServerPlayer player) {
        MarketHistoryCleanupProgress p = current;
        if (p == null || p.total < MIN_JOBS_FOR_CHAT) return;
        if (!PermissionCompat.hasPermission(player, StockMarketPermissions.NOTIFY, StockMarketPermissions.FALLBACK_LEVEL)) return;
        player.sendSystemMessage(Component.literal("[StockMarket] ")
                .append(Component.translatable(KEY + "running", p.percent(), p.done(), p.total))
                .withStyle(ChatFormatting.GOLD));
    }

    /**
     * SM-414: call after the database is closed (queued jobs drained or dropped). Logs how far an unfinished
     * cleanup got; the rows it did not reach stay in the database (SM-415).
     */
    public static void onServerStop() {
        MarketHistoryCleanupProgress p = current;
        current = null;
        if (p == null || p.done() >= p.total) return;
        StockMarketMod.LOGGER.warn("[StockMarket] Server stopped before the market history cleanup finished: {}% ({}/{} jobs); the remaining history rows stay in the database",
                p.percent(), p.done(), p.total);
    }

    /** Chat to online StockMarket admins on the server thread, only for a large cleanup and while the server runs. */
    private void chat(Component message) {
        if (total < MIN_JOBS_FOR_CHAT) return;
        MinecraftServer server = UtilitiesPlatform.getServer();
        if (server == null) return;
        server.execute(() -> {
            if (server.isRunning()) StockMarketGenericRequest.broadcastToAdmins(null, message);
        });
    }
}
