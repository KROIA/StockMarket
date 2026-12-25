package net.kroia.stockmarket.data;

import net.kroia.stockmarket.StockMarketMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;


public class DatabaseManager {
    private Connection connection;

    /**
     * The current {@code db-worker} thread. Used by {@link #close()} to detect being called
     * from inside a db-worker job, where awaiting the executor would wait on itself.
     */
    private volatile Thread workerThread;

    /**
     * Single-thread executor that owns every SQL write on the SQLite connection.
     * <p>
     * MUST remain backed by an <i>unbounded</i> queue ({@link LinkedBlockingQueue}):
     * {@link #pauseForBackup(long)} relies on the FIFO queue holding every write
     * submitted during the pause window so they replay in order after
     * {@link #resumeFromBackup()}. A bounded queue would reject writes submitted
     * while the worker is parked on the pause latch.
     * <p>
     * The rejection handler therefore only fires after {@link #close()} has shut the
     * executor down. It logs the rejected job at ERROR (with the submitter's stack
     * trace) and throws {@link RejectedExecutionException} so a late write fails
     * loudly instead of running against a closed connection.
     */
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(),
            r -> {
                Thread t = new Thread(r, "db-worker");
                t.setDaemon(true);
                workerThread = t;
                return t;
            },
            (job, pool) -> {
                RejectedExecutionException e = new RejectedExecutionException(
                        "db-worker is shut down, rejected job " + job);
                StockMarketMod.LOGGER.error("[StockMarket] Database job submitted after close() was rejected: {}", job, e);
                throw e;
            }) {
        /** SM-307: every job enters here (submit, CompletableFuture.*Async, execute), so it is timed once. */
        @Override
        public void execute(Runnable job) {
            super.execute(new TimedJob(job, SUBMITTER.walk(frames -> frames.skip(1)
                    .filter(f -> !f.getClassName().startsWith("java."))
                    .findFirst().orElse(null))));
        }
    };

    /** Captures the first non-JDK frame that submitted a db-worker job (the job's origin for the slow-job WARN). */
    private static final StackWalker SUBMITTER = StackWalker.getInstance();

    /** db-worker jobs running at least this long log one WARN line. */
    public static final long SLOW_JOB_NANOS = TimeUnit.SECONDS.toNanos(1);

    /**
     * SM-307: wraps a db-worker job, times it with {@link System#nanoTime()} and logs one WARN line when it runs
     * longer than {@link #SLOW_JOB_NANOS}. Always on; costs one stack walk per submit and one clock read per run.
     *
     * @param job    the queued job (a FutureTask, CompletableFuture task or plain lambda)
     * @param origin the frame that submitted it, or {@code null} if none was found
     */
    /** SM-307: a db-worker job that logs its own, more detailed slow-run WARN, so {@link TimedJob} skips its generic one. */
    public interface SelfTimedJob extends Runnable {}

    private record TimedJob(Runnable job, StackWalker.StackFrame origin) implements Runnable {
        @Override
        public void run() {
            long start = System.nanoTime();
            try {
                job.run();
            } finally {
                long took = System.nanoTime() - start;
                // The backup pause parks the worker on purpose (BS backup tests hit it in every cell): not a slow job.
                if (took > SLOW_JOB_NANOS && !isBackupPause() && !(job instanceof SelfTimedJob))
                    StockMarketMod.LOGGER.warn("[StockMarket] slow db-worker job: {} ms, submitted at {}",
                            TimeUnit.NANOSECONDS.toMillis(took), origin != null ? origin : job);
            }
        }

        /** @return true if this job was submitted by {@link DatabaseManager#pauseForBackup(long)} */
        private boolean isBackupPause() {
            return origin != null && origin.getMethodName().equals("pauseForBackup")
                    && origin.getClassName().equals(DatabaseManager.class.getName());
        }

        @Override
        public String toString() {
            return job + " submitted at " + origin;
        }
    }

    /**
     * How long {@link #close()} waits for queued db-worker jobs to finish before forcing
     * the executor down. SM-323: generous, because a slow disk or antivirus can make each
     * commit take seconds and every queued job is a write that would be lost.
     */
    private static final long CLOSE_DRAIN_TIMEOUT_SECONDS = 60;

    /**
     * SM-307: how long a statement waits for a lock held by another connection (an external
     * SQLite browser or backup tool) before failing with SQLITE_BUSY.
     */
    private static final int BUSY_TIMEOUT_MS = 5_000;


    public static final Path DATABASE_PATH = DataManager.SQL_DATABASE;
    /** File name of the market database in {@link #DATABASE_PATH}. */
    public static final String FILE_NAME = "stockdata.db";

    /**
     * Default safety timeout for {@link #pauseForBackup(long)} — 120 seconds.
     * If a pause has been active longer than this, the parked db-worker job
     * auto-resumes with a WARN log so that a forgotten
     * {@code /stockmarket backup resume} does not softlock every future
     * price-history / order-record write.
     * <p>
     * Public so command handlers and tests can reference the exact timeout
     * without duplicating the magic number.
     */
    public static final long PAUSE_TIMEOUT_MS = 120_000L;

    /**
     * True while a backup pause job is queued or actively parked on the db-worker.
     * Flipped false in the worker's {@code finally} block (either after
     * {@link #resumeFromBackup()} or after the safety-timeout auto-resume).
     */
    private final AtomicBoolean paused = new AtomicBoolean(false);

    /**
     * Latch the parked db-worker job blocks on while paused for backup.
     * Recreated on every {@link #pauseForBackup(long)} call and cleared in the
     * worker's {@code finally} block. Volatile because the command handler
     * threads and the worker thread both touch it.
     */
    private volatile CountDownLatch resumeLatch = null;

    /**
     * Wall-clock time (ms since epoch) when the current pause was requested,
     * or 0 while not paused. Read by {@link #getPauseElapsedMs()} for the
     * {@code /stockmarket backup status} feedback message.
     */
    private volatile long pauseStartedAtMs = 0L;


    /**
     * Should be called only when the database does not currently exist in a world save.
     * Databases need to be saved on a per-world basis so that we don't have to worry
     * about cross-world data.
     *
     * @return true if all tables were created successfully, false if any table creation failed.
     */
    public boolean createDatabase(MinecraftServer server) {
        try {
            executeSqlFile("/sql/MarketPrice.sql");
            executeSqlFile("/sql/OrderHistory.sql");
            executeSqlFile("/sql/Investment.sql"); // SM-435: new tables, created when missing (no migration step)
            executeSqlFile("/sql/MarketSeries.sql"); // SM-450: values per market over time
            connection.commit(); // SM-325: the SQL files hold every column; older databases are migrated by data step 1
            return true;
        }
        catch(SQLException | IOException e){
            StockMarketMod.LOGGER.error("Failed to create database table {}", e.getMessage());
            return false;
        }
    }

    /**
     * SM-325: adds the columns that older releases' databases lack. Part of save-data step 1
     * ({@link StockMarketDataMigration}), no longer run on every open: a database created by
     * {@link #createDatabase} already has every column (resources/sql/*.sql). Idempotent: each column
     * is added only when {@code PRAGMA table_info} does not list it, and a missing table is skipped
     * (the next open creates it with the full schema).
     * <p>
     * Public and static so tests can migrate an isolated (in-memory) legacy database.
     *
     * @param connection an open connection with auto-commit disabled; committed at the end
     * @throws SQLException if a column cannot be added
     */
    public static void migrateSchema(Connection connection) throws SQLException {
        addColumnIfMissing(connection, "MarketPrice", "traded_volume", "REAL NOT NULL DEFAULT 0");
        // T-218: in-game time (overworld day time) at candle start; existing rows get -1 (no game time)
        addColumnIfMissing(connection, "MarketPrice", "game_time", "INTEGER NOT NULL DEFAULT -1");
        // inter-market group UUID columns for linking cross-market trade records
        addColumnIfMissing(connection, "OrderHistory", "intermarket_group_one", "INTEGER NOT NULL DEFAULT 0");
        addColumnIfMissing(connection, "OrderHistory", "intermarket_group_two", "INTEGER NOT NULL DEFAULT 0");
        // T-191: persisted order ID (ledger ref sm:order:<id>); NULL for older rows and inter-market legs
        addColumnIfMissing(connection, "OrderHistory", "order_id", "INTEGER");
        // SM-317: finish time, limit price, wanted volume and final status of the order; NULL for older rows
        for (String column : new String[]{"finish_time", "limit_price", "target_volume", "final_status"})
            addColumnIfMissing(connection, "OrderHistory", column, "INTEGER");
        connection.commit();
    }

    /**
     * SM-325: {@code ALTER TABLE <table> ADD COLUMN <column> <type>} unless the column exists or the table is missing.
     *
     * @param connection the open connection
     * @param table      the table name
     * @param column     the column name
     * @param type       the column type and constraints
     * @throws SQLException if the table cannot be read or the column cannot be added
     */
    private static void addColumnIfMissing(Connection connection, String table, String column, String type) throws SQLException {
        try (Statement stmt = connection.createStatement()) {
            boolean tableExists = false;
            try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
                while (rs.next()) {
                    tableExists = true;
                    if (column.equalsIgnoreCase(rs.getString("name")))
                        return;
                }
            }
            if (tableExists)
                stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        }
    }

    /**
     * SM-325: runs {@link #migrateSchema(Connection)} on a database file that is not open, for save-data step 1.
     * Does nothing when the file does not exist.
     *
     * @param dbFile the database file, e.g. {@code <world>/data/StockMarket/Database/stockdata.db}
     * @throws SQLException if the driver is missing or the migration fails
     */
    public static void migrateSchema(Path dbFile) throws SQLException {
        if (!Files.isRegularFile(dbFile))
            return;
        if (!registerDriver())
            throw new SQLException("SQLite JDBC driver not available");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath())) {
            connection.setAutoCommit(false);
            migrateSchema(connection);
        }
    }

    /** True once the SQLite driver is registered with {@link DriverManager} (once per JVM). */
    private static boolean driverRegistered = false;

    /**
     * Registers the SQLite JDBC driver with {@link DriverManager} through a {@link DriverShim}, once per JVM.
     * Mod class loaders are not visible to DriverManager, hence the shim.
     *
     * @return true if the driver is registered
     */
    public static synchronized boolean registerDriver() {
        if (driverRegistered)
            return true;
        Class<?> driverClass;
        try {
            driverClass = ClassLoader.getSystemClassLoader().loadClass("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            try {
                driverClass = DatabaseManager.class.getClassLoader().loadClass("org.sqlite.JDBC");
            } catch (ClassNotFoundException e2) {
                StockMarketMod.LOGGER.error("Failed to register JDBC driver", e2);
                return false;
            }
        }
        try {
            Driver driver = (Driver) driverClass.getDeclaredConstructor().newInstance();
            DriverManager.registerDriver(new DriverShim(driver));
        } catch (Exception e) {
            StockMarketMod.LOGGER.error("Failed to register JDBC driver", e);
            return false;
        }
        driverRegistered = true;
        return true;
    }



    /**
     * SM-448: splits an SQL file into its statements. {@code --} comments are removed first, so a ';' in a comment
     * does not split; a {@code --} inside a '...' string literal is kept.
     *
     * @param sql the file content
     * @return the non-empty statements, trimmed, without the ';'
     */
    public static List<String> splitSqlStatements(String sql) {
        String code = sql.replaceAll("('[^']*')|--[^\\r\\n]*", "$1");
        return Arrays.stream(code.split(";")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public void executeSqlFile(String resourcePath) throws IOException, SQLException {
        try (InputStream is = DatabaseManager.class.getResourceAsStream(resourcePath)) {
            if (is == null) throw new IOException("SQL file not found: " + resourcePath);

            String sql = new String(is.readAllBytes(), StandardCharsets.UTF_8);

            try (Statement stmt = connection.createStatement()) {
                for (String statement : splitSqlStatements(sql)) {
                    stmt.execute(statement);
                }
            }
        }
    }

    /**
     * Opens {@value #FILE_NAME} in the world's database folder and creates missing tables (older databases
     * get their new columns from save-data step 1, SM-325).
     * <p>
     * SM-307: the connection uses WAL journal mode, {@code synchronous=NORMAL} and a
     * {@link #BUSY_TIMEOUT_MS} busy timeout (same settings as BankSystem's DiagnosticsDatabase).
     * The SQLite default (rollback journal DELETE + synchronous FULL) creates and deletes
     * {@code stockdata.db-journal} and fsyncs several times on every commit, which made commits
     * take seconds on machines whose antivirus scans each new file. WAL appends to one
     * long-lived {@code -wal} file instead. The database is then three files on disk
     * ({@code .db}, {@code -wal}, {@code -shm}); {@link #close()} and
     * {@link #pauseForBackup(long)} checkpoint the WAL so the {@code .db} alone is complete.
     * The PRAGMAs are passed as connection properties, which sqlite-jdbc applies at open,
     * before {@code setAutoCommit(false)} starts a transaction (journal_mode cannot change
     * inside one). The resulting journal mode is logged once at INFO.
     *
     * @param server the running server, used to resolve the world folder
     */
    public void connectToDatabase(MinecraftServer server){

        Path worldPath = server.getWorldPath(LevelResource.ROOT);
        Path dbPath = worldPath.resolve(DATABASE_PATH);
        String url = "jdbc:sqlite:" + Path.of(String.valueOf(dbPath.toAbsolutePath()), FILE_NAME);
        if (!registerDriver())
            return;
        try {

            StockMarketMod.LOGGER.debug("Database path: {}", dbPath.toAbsolutePath());
            StockMarketMod.LOGGER.debug("Database URL: {}", url);
            if(!Files.exists(dbPath.toAbsolutePath())){
                Files.createDirectories(dbPath.toAbsolutePath());
            }
            java.util.Properties props = new java.util.Properties(); // sqlite-jdbc SQLiteConfig keys, applied at open
            props.setProperty("journal_mode", "WAL");
            props.setProperty("synchronous", "NORMAL");
            props.setProperty("busy_timeout", Integer.toString(BUSY_TIMEOUT_MS));
            connection = DriverManager.getConnection(url, props);
            // Still in auto-commit here: read back the mode SQLite actually uses (it keeps the old
            // one, e.g. on a file system without shared-memory support).
            try (Statement st = connection.createStatement(); ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                StockMarketMod.LOGGER.debug("[StockMarket] {} journal_mode={}", FILE_NAME, rs.next() ? rs.getString(1) : "unknown");
            }
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            StockMarketMod.LOGGER.error("Failed to connect to database {}", e.getMessage());
            return;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        if(createDatabase(server)) {
            StockMarketMod.LOGGER.info("Successfully connected to database {}", url);
        } else {
            StockMarketMod.LOGGER.error("Database connected but table creation failed for: {}", url);
        }
    }


    /** Opens {@code file} with the WAL settings described at {@link #connectToDatabase}. */
    private static Connection open(Path file) throws SQLException {
        java.util.Properties props = new java.util.Properties(); // sqlite-jdbc SQLiteConfig keys, applied at open
        props.setProperty("journal_mode", "WAL");
        props.setProperty("synchronous", "NORMAL");
        props.setProperty("busy_timeout", Integer.toString(BUSY_TIMEOUT_MS));
        return DriverManager.getConnection("jdbc:sqlite:" + file, props);
    }

    /** @return true for SQLITE_CORRUPT (11) and SQLITE_NOTADB (26); BUSY, LOCKED, CANTOPEN etc. are not corruption. */
    private static boolean isCorrupt(SQLException e) {
        int code = e.getErrorCode() & 0xff;
        return code == 11 || code == 26;
    }

    /**
     * @return null if {@code PRAGMA quick_check} says "ok", otherwise what it reported (or the message of a corruption error)
     * @throws SQLException any error that is not corruption
     */
    private static String quickCheck(Connection c) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("PRAGMA quick_check")) {
            String r = rs.next() ? rs.getString(1) : "no result";
            return "ok".equals(r) ? null : r;
        } catch (SQLException e) {
            if (isCorrupt(e))
                return e.getMessage();
            throw e;
        }
    }

    private static void closeQuietly(Connection c) {
        try {
            if (c != null) c.close();
        } catch (SQLException ignored) {
        }
    }

    /**
     * SM-501: opens {@value #FILE_NAME} in {@code dir} and runs {@code PRAGMA quick_check}. A world restore that
     * replaces the {@code .db} while a foreign {@code -wal} stays makes SQLite replay it into a malformed file.
     * If the check fails, the three files move to {@code corrupt-<timestamp>/}; the old {@code .db} alone is
     * tried again (loses only what was not checkpointed), else an empty database is started. One ERROR block logs it.
     * Public so the test suite can run it on a temp folder.
     *
     * @return an open connection (auto-commit still on) to a database that passes quick_check
     */
    public static Connection openVerified(Path dir) throws SQLException, IOException {
        Path db = dir.resolve(FILE_NAME);
        String[] suffixes = {"", "-wal", "-shm"};
        // Closing the last connection of a WAL db checkpoints the -wal into the .db and deletes it, so after an
        // unclean stop (non-empty -wal) the untouched originals are copied away before the first open.
        boolean hadWal = Files.exists(dir.resolve(FILE_NAME + "-wal")) && Files.size(dir.resolve(FILE_NAME + "-wal")) > 0;
        Path pre = dir.resolve("precheck");
        if (hadWal) {
            Files.createDirectories(pre);
            for (String suffix : suffixes)
                if (Files.exists(dir.resolve(FILE_NAME + suffix)))
                    Files.copy(dir.resolve(FILE_NAME + suffix), pre.resolve(FILE_NAME + suffix), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        Connection c = null;
        String problem;
        try {
            c = open(db);
            problem = quickCheck(c);
        } catch (SQLException e) {
            closeQuietly(c);
            if (!isCorrupt(e))
                throw e; // not corruption: connectToDatabase logs it, no file is touched
            problem = e.getMessage();
            c = null;
        }
        if (problem == null) {
            if (hadWal)
                for (String suffix : suffixes)
                    Files.deleteIfExists(pre.resolve(FILE_NAME + suffix));
            if (hadWal)
                Files.deleteIfExists(pre);
            return c;
        }
        closeQuietly(c);

        Path corrupt = dir.resolve("corrupt-" + java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
        if (hadWal) {
            Files.move(pre, corrupt); // holds the original .db + -wal
            for (String suffix : suffixes)
                Files.deleteIfExists(dir.resolve(FILE_NAME + suffix));
        } else {
            Files.createDirectories(corrupt);
            for (String suffix : suffixes)
                if (Files.exists(dir.resolve(FILE_NAME + suffix)))
                    Files.move(dir.resolve(FILE_NAME + suffix), corrupt.resolve(FILE_NAME + suffix));
        }

        String recovery;
        c = null;
        if (hadWal && Files.exists(corrupt.resolve(FILE_NAME))) { // without a -wal the main file cannot be better
            Files.copy(corrupt.resolve(FILE_NAME), db);
            try {
                c = open(db);
                if (quickCheck(c) != null) {
                    closeQuietly(c);
                    c = null;
                }
            } catch (SQLException e) {
                closeQuietly(c);
                if (!isCorrupt(e))
                    throw e;
                c = null;
            }
        }
        if (c != null) {
            recovery = "kept the main file " + FILE_NAME + " without its -wal/-shm (writes that were not checkpointed are lost)";
        } else {
            for (String suffix : suffixes)
                Files.deleteIfExists(dir.resolve(FILE_NAME + suffix));
            c = open(db);
            recovery = "the main file was unusable too, started with an EMPTY database";
        }
        StockMarketMod.LOGGER.error("""
                [StockMarket] ==========================================================
                [StockMarket] DATABASE CORRUPT: {} failed PRAGMA quick_check: {}
                [StockMarket] Typical cause: a world restore replaced the .db while an old -wal stayed.
                [StockMarket] The broken files were moved to: {}
                [StockMarket] Recovery: {}
                [StockMarket] =========================================================="""
                , FILE_NAME, problem, corrupt, recovery);
        return c;
    }

    /**
     * Shuts down the db-worker executor and then commits and closes the connection.
     * Should be called when the server stops or this instance is no longer needed.
     * <p>
     * Ordering matters: the executor is drained <b>first</b> so queued/running jobs
     * (e.g. the final price candle save from the stop path) finish on an open
     * connection, and only then is the connection committed and closed.
     * <ol>
     *   <li>A parked {@link #pauseForBackup(long) backup pause} is released, otherwise
     *       the drain would hang until the pause safety timeout.</li>
     *   <li>{@code shutdown()} stops accepting new jobs; later submits are rejected.</li>
     *   <li>SM-323: the queue is drained until it is empty, capped at
     *       {@link #CLOSE_DRAIN_TIMEOUT_SECONDS}. Only if that cap is hit is the executor
     *       forced down, with a WARN naming how many queued jobs were dropped. When called
     *       from the db-worker itself, awaiting would wait on our own thread, so the
     *       remaining queue is run inline instead.</li>
     *   <li>The connection is committed, the WAL is checkpointed into {@value #FILE_NAME}
     *       with {@code TRUNCATE} (so the {@code .db} alone is complete for anyone copying
     *       the world after the stop), and the connection is closed. The checkpoint runs only
     *       once no db-worker job can still be running.</li>
     * </ol>
     */
    public void close(){
        resumeFromBackup();
        executor.shutdown();

        boolean workerDone; // true once no db-worker job can run concurrently with the checkpoint below
        if (Thread.currentThread() == workerThread) {
            // Called from inside a db-worker job: run what is still queued inline so it
            // executes before the connection closes, without waiting on ourselves.
            List<Runnable> remaining = new ArrayList<>();
            executor.getQueue().drainTo(remaining);
            remaining.forEach(Runnable::run);
            workerDone = true; // we are the worker
        } else {
            try {
                if (!executor.awaitTermination(CLOSE_DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    List<Runnable> dropped = executor.shutdownNow();
                    StockMarketMod.LOGGER.warn("[StockMarket] db-worker did not finish its queued jobs within {}s, forcing shutdown; {} queued database job(s) dropped, the running one interrupted",
                            CLOSE_DRAIN_TIMEOUT_SECONDS, dropped.size());
                    executor.awaitTermination(1, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                List<Runnable> dropped = executor.shutdownNow();
                StockMarketMod.LOGGER.warn("[StockMarket] close() interrupted while draining the db-worker; {} queued database job(s) dropped",
                        dropped.size());
                Thread.currentThread().interrupt();
            }
            workerDone = executor.isTerminated();
        }

        try{
            if(connection != null && !connection.isClosed()) {
                try {
                    connection.commit();
                } catch (SQLException e) { // SM-501: e.g. "no transaction is active"; still checkpoint and close below
                    StockMarketMod.LOGGER.error("[StockMarket] Commit at close failed, rolling back: {}", e.getMessage());
                    try {
                        connection.rollback();
                    } catch (SQLException ignored) {
                    }
                }
                try {
                    if (workerDone)
                        checkpointWal("at close");
                } finally {
                    connection.close();
                }
                StockMarketMod.LOGGER.debug("Successfully closed database connection");
            }
        }
        catch (SQLException e) {
            StockMarketMod.LOGGER.error("Failed to close database connection {}",  e.getMessage());
        }
    }

    /**
     * SM-307: copies every committed page from {@code stockdata.db-wal} back into
     * {@value #FILE_NAME} and truncates the {@code -wal} file to 0 bytes, so the {@code .db}
     * file alone is a complete database (file-level backups, copies of a stopped world).
     * <p>
     * Must run on the db-worker or after it has terminated, never concurrently with it.
     * The checkpoint must run outside a transaction, so pending work is committed and
     * auto-commit is switched on for it, then off again (same as BankSystem's
     * DiagnosticsDatabase close). Failures and an incomplete checkpoint (another connection,
     * e.g. an SQLite browser, still reading) are logged at WARN, never thrown.
     *
     * @param when short context for the log line, e.g. "at close"
     */
    private void checkpointWal(String when) {
        Connection c = connection;
        try {
            if (c == null || c.isClosed())
                return;
            boolean wasInTransaction = !c.getAutoCommit();
            if (wasInTransaction) {
                c.commit();
                c.setAutoCommit(true);
            }
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
                // Columns: busy (1 = could not finish), WAL frames, frames checkpointed.
                if (rs.next() && rs.getInt(1) != 0)
                    StockMarketMod.LOGGER.warn("[StockMarket] WAL checkpoint of {} {} incomplete: another connection still uses the file",
                            FILE_NAME, when);
            } finally {
                if (wasInTransaction)
                    c.setAutoCommit(false);
            }
        } catch (SQLException e) {
            StockMarketMod.LOGGER.warn("[StockMarket] WAL checkpoint of {} {} failed: {}", FILE_NAME, when, e.getMessage());
        }
    }


    /**
     * SM-315: writes a consistent copy of {@value #FILE_NAME} to {@code target} with {@code VACUUM INTO}, as a job on
     * the {@code db-worker}, so it is serialized against every write. Jobs queued before it (an open order-record
     * batch already has its job queued) run first, and their pending transaction is committed before the copy.
     * During a {@link #pauseForBackup(long) backup pause} the job waits until the worker resumes.
     *
     * @param target the copy to write; must not exist yet
     * @return completes when the file is written; fails on an SQL error or when the database is not open
     * @throws java.util.concurrent.RejectedExecutionException if the db-worker is already shut down
     */
    public CompletableFuture<Void> snapshotTo(Path target) {
        return CompletableFuture.runAsync(() -> {
            if (connection == null)
                throw new IllegalStateException(FILE_NAME + " is not open");
            try {
                // BankSystem's helper: commits pending work, leaves transaction mode for the VACUUM, then restores it.
                net.kroia.banksystem.data.DatabaseManager.vacuumInto(connection, target);
            } catch (SQLException e) {
                throw new CompletionException(e);
            }
        }, executor);
    }

    public ExecutorService getDatabaseThread(){
        return executor;
    }

    public Connection getConnection(){
        return connection;
    }

    /**
     * Submits a "commit + checkpoint + park" job to the single-thread {@code db-worker} executor so an
     * external filesystem backup (e.g. {@code tar} of the world directory) can capture a
     * consistent snapshot of the SQLite files without racing an in-flight commit.
     * SM-307: before the ack the job runs a {@code TRUNCATE} WAL checkpoint, so during the
     * pause {@value #FILE_NAME} alone holds every committed write and the {@code -wal} file is empty.
     * <p>
     * Because the worker is single-threaded, any writes queued before this call complete
     * first — the worker drains them. Only once the pause job becomes the currently-running
     * task does it emit the distinctive
     * {@code [StockMarket] db-worker paused for backup} log line — that log line is the ack
     * a backup script waits for (e.g. via {@code tail -F ... | grep -q ...}); the command
     * handler itself must not block on the worker.
     * <p>
     * After parking, the job blocks on a {@link CountDownLatch} for at most {@code timeoutMs}
     * milliseconds. If {@link #resumeFromBackup()} is called before then, the worker resumes
     * cleanly. If the timeout expires, the worker WARN-logs an auto-resume message and
     * continues on its own — this safety timeout prevents softlock when the operator forgets
     * the paired {@code resume} call.
     * <p>
     * Not stackable: calling {@code pauseForBackup} while already paused returns {@code false}
     * and does not queue a second latch.
     *
     * @param timeoutMs safety timeout in milliseconds; the parked worker auto-resumes after
     *                  this many ms if no {@link #resumeFromBackup()} call arrives. Typically
     *                  {@link #PAUSE_TIMEOUT_MS}.
     * @return {@code true} if the pause job was submitted; {@code false} if already paused
     */
    public boolean pauseForBackup(long timeoutMs) {
        if (!paused.compareAndSet(false, true)) {
            return false;
        }
        pauseStartedAtMs = System.currentTimeMillis();
        final CountDownLatch latch = new CountDownLatch(1);
        resumeLatch = latch;
        final long safetyTimeoutMs = timeoutMs;
        executor.submit(() -> {
            try {
                // Defensive commit — the write path uses setAutoCommit(false), so an open
                // transaction from the last queued write may still be pending.
                try {
                    if (connection != null && !connection.isClosed() && !connection.getAutoCommit()) {
                        connection.commit();
                    }
                } catch (SQLException e) {
                    StockMarketMod.LOGGER.error("[StockMarket] db-worker pause commit failed: {}", e.getMessage());
                }
                // SM-307: in WAL mode committed pages may still sit in stockdata.db-wal; move them
                // into the .db before the ack, so a backup that copies only stockdata.db is complete.
                checkpointWal("before backup pause");
                // Distinctive ack line — backup scripts grep for this exact string.
                StockMarketMod.LOGGER.debug("[StockMarket] db-worker paused for backup");
                boolean released;
                try {
                    released = latch.await(safetyTimeoutMs, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    released = false;
                }
                if (!released) {
                    StockMarketMod.LOGGER.warn(
                            "[StockMarket] db-worker auto-resumed after {}ms safety timeout — operator forgot 'resume'?",
                            safetyTimeoutMs);
                }
                StockMarketMod.LOGGER.debug("[StockMarket] db-worker resumed");
            } finally {
                paused.set(false);
                resumeLatch = null;
                pauseStartedAtMs = 0L;
            }
        });
        return true;
    }

    /**
     * Releases the currently parked db-worker backup job, if any.
     * <p>
     * The paired {@code [StockMarket] db-worker resumed} log line is emitted from the
     * worker itself (not from this method) so the console transcript reflects the actual
     * state transition on the worker thread.
     *
     * @return {@code true} if a pause was active and has been signalled to resume;
     *         {@code false} if the worker was not paused
     */
    public boolean resumeFromBackup() {
        final CountDownLatch latch = resumeLatch;
        if (!paused.get() || latch == null) {
            return false;
        }
        latch.countDown();
        return true;
    }

    /**
     * @return {@code true} while a {@link #pauseForBackup(long)} job is queued or actively
     *         parked on the db-worker; {@code false} otherwise
     */
    public boolean isPausedForBackup() {
        return paused.get();
    }

    /**
     * @return elapsed milliseconds since the current pause was requested, or 0 if not paused
     */
    public long getPauseElapsedMs() {
        if (!paused.get()) return 0L;
        long started = pauseStartedAtMs;
        if (started == 0L) return 0L;
        return System.currentTimeMillis() - started;
    }

    public boolean commitTransaction() {
        try{
            connection.commit();
            return true;
        }
        catch (SQLException e){
            try {
                connection.rollback();
            } catch (SQLException re) {
                StockMarketMod.LOGGER.error("Failed to rollback transaction {}", re.getMessage());
            }
            StockMarketMod.LOGGER.error("Failed to commit transaction, rolled back {}", e.getMessage());
            return false;
        }
    }



}
