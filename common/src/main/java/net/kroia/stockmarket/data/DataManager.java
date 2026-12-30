package net.kroia.stockmarket.data;

import dev.architectury.platform.Platform;
import net.kroia.banksystem.api.audit.AuditExport;
import net.kroia.banksystem.data.DiagnosticsDatabase;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.modutilities.persistence.DataPersistence;
import net.kroia.modutilities.persistence.ServerSaveableChunked;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.api.marketmanager.IServerMarketManager;
import net.kroia.stockmarket.data.table.MarketPriceManager;
import net.kroia.stockmarket.data.table.record.MarketPriceStruct;
import net.kroia.stockmarket.news.NewsHistory;
import net.kroia.stockmarket.news.NewsPictureLibrary;
import net.kroia.stockmarket.news.NewsPictureStore;
import net.kroia.stockmarket.news.NewsWorldRegistry;
import net.kroia.stockmarket.news.ValidationReport;
import net.kroia.stockmarket.villagertrading.VillagerTradeManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

public class DataManager extends DataPersistence {

    protected static StockMarketModBackend.ServerInstances BACKEND_INSTANCES;
    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        BACKEND_INSTANCES = backend;
        StockMarketModSettings.setBackend(backend);
    }
    private static final boolean ENABLE_DEBUG_PERFORMANCE = StockMarketMod.ENABLE_DEV_FEATURES;


    public static final Path BASE_PATH = Path.of("data", "StockMarket");
    public static final Path SQL_DATABASE = BASE_PATH.resolve("Database");

    private static final String MARKET_MANAGER_FOLDER = "MarketManager";
    private static final String PLUGIN_MANAGER_FOLDER = "PluginManager";
    static final String NEWS_FOLDER = "News";
    /**
     * Pre-T-110 single-file news history location, converted to chunks by save-data
     * step 1 ({@link StockMarketDataMigration}). New installs never (re-)create this file.
     */
    static final String NEWS_HISTORY_LEGACY_FILE = "history.nbt";
    /** T-110 chunked history subfolder ({@code News/history/NNN.nbt} + sidecars). */
    static final String NEWS_HISTORY_FOLDER = "history";
    private static final String NEWS_REGISTRY_FILE = "registry.nbt";
    private static final String NEWS_PICTURES_FOLDER = "pictures";
    static final String SETTINGS_FILE = "settings.json";
    private static final String PRESET_DIR = "StockMarket/market_presets";

    public static Path getPresetPath() {
        return Platform.getConfigFolder().resolve(PRESET_DIR);
    }


    /**
     * Master-side news history (T-072). The DataManager only exists on the master
     * (see StockMarketModBackend), so the history is master-only state by construction.
     * Appended to by the {@link net.kroia.stockmarket.news.ServerNewsPublisher} that
     * ServerPluginManager installs on every NewsPlugin instance.
     */
    private final NewsHistory newsHistory = new NewsHistory();

    /**
     * Master-side published-picture store (T-088, picture plan §2 layer 2), living
     * beside the news history: content-addressed snapshots of every published record's
     * picture under {@code world/data/StockMarket/News/pictures/<sha1hex>.png}.
     * Master-only by construction (same argument as {@link #newsHistory}); its
     * directory is wired in {@link #saveNews()}/{@link #loadNews()} once the world
     * save path is known, and it is garbage-collected against the history's
     * referenced hashes after every load (the {@code ServerNewsPublisher} GCs it
     * after every publish/prune).
     */
    private final NewsPictureStore newsPictureStore = new NewsPictureStore();

    /**
     * Master-side news world-event registry (T-096, sequences plan §3), living beside
     * {@link #newsHistory}/{@link #newsPictureStore}: per-event fire records (auto-recorded
     * on publish, T-098) plus the capped custom key/value store written by event
     * {@code "records"} declarations. Master-only by construction (same argument as
     * {@link #newsHistory}); persisted to {@code world/data/StockMarket/News/registry.nbt}
     * in {@link #saveNews()}/{@link #loadNews()}. Read by the T-097 requirement
     * predicates and the T-099 registry admin ops.
     */
    private final NewsWorldRegistry newsWorldRegistry = new NewsWorldRegistry();
    private final AtomicBoolean candleDataSQL_saveLock = new AtomicBoolean(false);

    /** BS-378: saved parts that could not be read. They are not saved, so the files stay as they are. */
    private final Set<String> blocked = new LinkedHashSet<>();
    private static final String INVESTMENTS_PART = "Investments";
    private static final String NEWS_REGISTRY_PART = NEWS_FOLDER + "/" + NEWS_REGISTRY_FILE;

    private void block(String part, String why)
    {
        blocked.add(part);
        error("Could not read " + part + " (" + why + "). Saving it is switched off for this session, the files stay "
                + "as they are. Restore a backup or fix the file, then restart the server. Folder: "
                + getAbsoluteSavePath().toAbsolutePath().normalize());
    }

    /** @return true if this saved part ("MarketManager", "PluginManager", "settings.json", ...) is not saved */
    public boolean isBlocked(String part) { return blocked.contains(part); }

    /** @return true while no market may be loaded or created (markets or settings unreadable) */
    public boolean isMarketsBlocked()
    {
        return blocked.contains(MARKET_MANAGER_FOLDER) || blocked.contains(SETTINGS_FILE);
    }

    /** @return true while the markets or the investments are not loaded */
    public boolean isTradingDataBlocked()
    {
        return isMarketsBlocked() || blocked.contains(INVESTMENTS_PART);
    }

    /** @return the chat line for admins about unreadable save files, or null if all were read */
    public @Nullable Component loadFailureNotice()
    {
        List<String> parts = new ArrayList<>(blocked);
        if(BACKEND_INSTANCES != null && BACKEND_INSTANCES.VILLAGER_TRADE_MANAGER != null
                && BACKEND_INSTANCES.VILLAGER_TRADE_MANAGER.isLoadFailed())
            parts.add(VillagerTradeManager.DATA_FILE);
        if(BACKEND_INSTANCES != null && BACKEND_INSTANCES.PRESET_MANAGER != null)
            for(String file : BACKEND_INSTANCES.PRESET_MANAGER.getUnreadableFiles())
                parts.add("market_presets/" + file);
        if(newsHistory.isDamaged())
            parts.add(NEWS_FOLDER + "/" + NEWS_HISTORY_FOLDER);
        return parts.isEmpty() ? null
                : Component.translatable("message.stockmarket.data_load_failed", String.join(", ", parts));
    }

    public DataManager() {
        super(JsonFormat.PRETTY, NbtFormat.COMPRESSED, BASE_PATH);
        setLogger(this::error, this::error, this::info, this::warn);
    }

    /** @return the master-side news history store (see {@link #newsHistory}) */
    public NewsHistory getNewsHistory() {
        return newsHistory;
    }

    /**
     * @return the master-side published-picture store (see {@link #newsPictureStore});
     *         serves the picture bytes for every hash carried by a history record
     *         (used by the {@code ServerNewsPublisher} snapshot and the T-089
     *         {@code NewsPictureRequest} handler)
     */
    public NewsPictureStore getNewsPictureStore() {
        return newsPictureStore;
    }

    /**
     * @return the master-side news world-event registry (see {@link #newsWorldRegistry});
     *         written by the {@code ServerNewsPublisher} fire hook (T-098), read by the
     *         news requirement predicates (T-097) and the registry admin ops (T-099)
     */
    public NewsWorldRegistry getNewsWorldRegistry() {
        return newsWorldRegistry;
    }
    public boolean save(MinecraftServer server)
    {
        setLevelSavePath(server.getWorldPath(LevelResource.ROOT));
        createSaveFolder();

        boolean success = true;
        success &= savePart("settings", this::saveSettings);
        success &= savePart("markets", this::saveMarketManager);
        success &= savePart("plugins", this::savePluginManager);
        success &= savePart("presets", this::savePresets);
        success &= savePart("news", this::saveNews);
        if(BACKEND_INSTANCES != null && BACKEND_INSTANCES.INVESTMENT_MANAGER != null) // SM-433: own file group, also saved on its own timer
            success &= savePart("investments", BACKEND_INSTANCES.INVESTMENT_MANAGER::save);

        if(!success)
        {
            error("Failed to save data");
        }
        return success;
    }
    /** SM-541: one part that throws must not stop the other parts. */
    private boolean savePart(String name, BooleanSupplier part)
    {
        try {
            return part.getAsBoolean();
        } catch (RuntimeException e) {
            error("Failed to save " + name, e);
            return false;
        }
    }

    public boolean load(MinecraftServer server)
    {
        setLevelSavePath(server.getWorldPath(LevelResource.ROOT));

        boolean success = true;
        success &= loadSettings(); // older settings.json files were converted by save-data step 1 (SM-325)
        success &= loadTradingData();
        success &= loadPluginManager();
        success &= loadPresets();
        success &= loadNews();

        if(!success)
        {
            error("Failed to load data");
        }
        return success;
    }

    /**
     * Loads the markets and the investments, then applies the BankSystem ItemID merges to both (SM-449). This catches
     * merges that fired before StockMarket registered its listener (e.g. during BankSystem's own world load). The
     * investments must be loaded and the alias markets still exist when their positions follow the merge (see
     * {@code InvestmentManager.onItemIDsMerged}), only then are the alias markets deleted. Idempotent. Master only;
     * public for the tests (restart simulation, needs a prior {@link #save}).
     *
     * @return false when loading the markets or the investments failed (the merges are not applied then)
     */
    public boolean loadTradingData()
    {
        // BS-378: without readable settings the currency is unknown, so the orders' locked money must not be touched
        boolean success = !isBlocked(SETTINGS_FILE) && loadMarketManager();
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.MARKET_MANAGER == null)
            return success;
        if(success)
            blocked.remove(MARKET_MANAGER_FOLDER);
        else {
            block(MARKET_MANAGER_FOLDER, "no market is loaded, trading and investments are off");
            var manager = BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManager();
            if(manager != null)
                manager.unloadMarkets(); // a partly loaded book would change money without ever being saved
        }
        var investments = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        if(investments != null) {
            if(success)
                success = investments.load(); // SM-433
            else
                investments.block(); // without the markets the positions would be changed
            if(investments.isLoadBlocked())
                block(INVESTMENTS_PART, "investments are off");
            else
                blocked.remove(INVESTMENTS_PART);
        }
        // without the markets every position on an alias would be closed at its entry price: leave the merges to the next start
        if(!success)
            return false;
        Map<ItemID, ItemID> aliases = ItemIDManager.getItemIDAliasMap();
        if(BACKEND_INSTANCES.INVESTMENT_MANAGER != null)
            BACKEND_INSTANCES.INVESTMENT_MANAGER.onItemIDsMerged(aliases);
        var serverMarketManager = BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManager();
        if(serverMarketManager != null)
            serverMarketManager.consolidateMergedMarkets(aliases);
        return success;
    }

    private boolean saveMarketManager()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.MARKET_MANAGER == null) {
            error("saveMarketManager(): Backend is not set up to call this method.");
            return false;
        }
        if(isBlocked(MARKET_MANAGER_FOLDER))
            return true;
        Map<String, ListTag> dataListMap = new HashMap<>();
        ServerSaveableChunked marketManager = BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManagerPersistenceInterface();
        if(marketManager == null) {
            error("saveMarketManager(): No MarketManager found!");
            return false;
        }
        if(!marketManager.save(dataListMap))
        {
            error("saveMarketManager(): Failed to save MarketManager! Can't save Markets to NBT data");
            return false;
        }
        Path absPath = getAbsoluteSavePath(MARKET_MANAGER_FOLDER);
        if(!saveDataCompoundListMap(absPath, dataListMap))
        {
            error("saveMarketManager(): Failed to save Markets to NBT files");
            return false;
        }
        return true;
    }
    private boolean loadMarketManager()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.MARKET_MANAGER == null) {
            error("loadMarketManager(): Backend is not set up to call this method.");
            return false;
        }
        ServerSaveableChunked marketManager = BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManagerPersistenceInterface();
        if(marketManager == null) {
            error("loadMarketManager(): No MarketManager found!");
            return false;
        }
        Path absPath = getAbsoluteSavePath(MARKET_MANAGER_FOLDER);
        // SM-332: a new world has no save folder yet; that is not an error, start with no markets
        if(!folderExists(absPath)) {
            info("No saved StockMarket data yet, starting fresh.");
            return true;
        }
        // BS-378: a server killed during its very first save leaves the folder without any entry
        Map<String, ListTag> saved = readDataCompoundListMap(absPath);
        if(saved != null && saved.isEmpty())
            return true;
        return Boolean.TRUE.equals(loadListMap(marketManager, absPath));
    }

    /** @return the manager's answer, or null if a file is unreadable or the load failed with an exception */
    private @Nullable Boolean loadListMap(ServerSaveableChunked manager, Path folder)
    {
        try {
            Map<String, ListTag> dataListMap = readDataCompoundListMap(folder);
            return dataListMap == null ? null : (Boolean) manager.load(dataListMap);
        } catch (RuntimeException e) {
            error("Failed to load " + folder, e);
            return null;
        }
    }

    private boolean savePluginManager()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.PLUGIN_MANAGER == null) {
            error("savePluginManager(): Backend is not set up to call this method.");
            return false;
        }
        if(isBlocked(PLUGIN_MANAGER_FOLDER))
            return true;
        Map<String, ListTag> dataListMap = new HashMap<>();
        ServerSaveableChunked pluginManager = BACKEND_INSTANCES.PLUGIN_MANAGER.getServerPluginManagerPersistenceInterface();
        if(pluginManager == null) {
            error("savePluginManager(): No PluginManager found!");
            return false;
        }
        if(!pluginManager.save(dataListMap))
        {
            error("savePluginManager(): Failed to save PluginManager! Can't save Plugins to NBT data");
            return false;
        }
        Path absPath = getAbsoluteSavePath(PLUGIN_MANAGER_FOLDER);
        if(!saveDataCompoundListMap(absPath, dataListMap))
        {
            error("savePluginManager(): Failed to save Plugins to NBT files");
            return false;
        }
        return true;
    }
    /** Loads the plugins. Public for the tests. */
    public boolean loadPluginManager()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.PLUGIN_MANAGER == null) {
            error("loadPluginManager(): Backend is not set up to call this method.");
            return false;
        }
        ServerSaveableChunked pluginManager = BACKEND_INSTANCES.PLUGIN_MANAGER.getServerPluginManagerPersistenceInterface();
        if(pluginManager == null) {
            error("loadPluginManager(): No PluginManager found!");
            return false;
        }
        Path absPath = getAbsoluteSavePath(PLUGIN_MANAGER_FOLDER);
        // BS-378: without the markets the plugins would lose their market subscriptions
        if(isMarketsBlocked()) {
            block(PLUGIN_MANAGER_FOLDER, "not loaded because the markets are not");
            return false;
        }
        // SM-332: no save folder yet -> skip the read (it would log a false ERROR), but still call
        // load with an empty map, because that is what creates the default plugins (loadDefaults)
        Boolean loaded = folderExists(absPath) ? loadListMap(pluginManager, absPath) : (Boolean) pluginManager.load(new HashMap<>());
        // false = single plugins were skipped, e.g. a type whose mod was removed: no reason to stop saving the others
        if(loaded != null)
            blocked.remove(PLUGIN_MANAGER_FOLDER);
        else
            block(PLUGIN_MANAGER_FOLDER, "unreadable plugin data");
        return Boolean.TRUE.equals(loaded);
    }


    /**
     * Saves ONLY the settings.json file (no market/plugin/preset NBT data).
     * <p>
     * Used by {@code ModSettingsRequest} to persist in-game settings edits:
     * a targeted settings-only write avoids the (potentially large) full
     * market/plugin save on every "Apply" click. The periodic autosave and
     * server-stop save still perform the full {@link #save(MinecraftServer)}.
     *
     * @param server the running server (used to resolve the world save path)
     * @return true if settings.json was written successfully
     */
    public boolean saveSettingsToFile(MinecraftServer server)
    {
        setLevelSavePath(server.getWorldPath(LevelResource.ROOT));
        createSaveFolder();
        return !isBlocked(SETTINGS_FILE) && saveSettings();
    }

    private boolean saveSettings()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.SERVER_SETTINGS == null) {
            error("saveSettings(): Backend is not set up to call this method.");
            return false;
        }

        if(isBlocked(SETTINGS_FILE))
            return true;
        Path path = getAbsoluteSavePath(SETTINGS_FILE);
        if(!BACKEND_INSTANCES.SERVER_SETTINGS.saveSettings(path.toAbsolutePath().toString()))
        {
            error("saveSettings(): Failed to save settings to Json file");
            return false;
        }
        return true;
    }
    /** Loads settings.json. Public for the tests. */
    public boolean loadSettings()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.SERVER_SETTINGS == null) {
            error("loadSettings(): Backend is not set up to call this method.");
            return false;
        }

        Path path = getAbsoluteSavePath(SETTINGS_FILE);
        if(!BACKEND_INSTANCES.SERVER_SETTINGS.loadSettings(path.toAbsolutePath().toString()))
        {
            block(SETTINGS_FILE, "default settings are used");
            return false;
        }
        blocked.remove(SETTINGS_FILE);
        return true;
    }


    public boolean savePresets()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.PRESET_MANAGER == null) {
            error("savePresets(): Backend is not set up to call this method.");
            return false;
        }
        return BACKEND_INSTANCES.PRESET_MANAGER.saveAll(getPresetPath());
    }
    private boolean loadPresets()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.PRESET_MANAGER == null) {
            error("loadPresets(): Backend is not set up to call this method.");
            return false;
        }
        net.minecraft.server.MinecraftServer server = UtilitiesPlatform.getServer();
        BACKEND_INSTANCES.PRESET_MANAGER.loadOrGenerate(getPresetPath(), server != null ? server.registryAccess() : null);
        return true;
    }

    /**
     * News persistence (T-072/T-096/T-110).
     * Writes the world-event registry to
     * {@code world/data/StockMarket/News/registry.nbt}. Since T-110 the history is
     * stored as append-persisted chunk files under
     * {@code world/data/StockMarket/News/history/} (see
     * {@link net.kroia.stockmarket.news.NewsHistoryChunkStore}), so no explicit
     * "save history" step is needed here — each append already flushed the chunk +
     * sidecar to disk.
     * Master-only by construction — the DataManager is only created on the master.
     *
     * @return true if the registry file was written successfully
     */
    public boolean saveNews()
    {
        Path folderPath = getAbsoluteSavePath(NEWS_FOLDER);
        if(!createFolder(folderPath))
        {
            error("saveNews(): Failed to create news save folder");
            return false;
        }
        // Keep the picture store pointed at the current world save (idempotent; the
        // store persists its snapshots immediately on put, so saving the history is
        // all this method has left to do for pictures).
        newsPictureStore.setDirectory(folderPath.resolve(NEWS_PICTURES_FOLDER));
        // History (T-110): chunks are persisted on every append; nothing to flush
        // here. We still (re)wire the directory to keep the chunk store aligned
        // with the current world save in case the save path shifted.
        newsHistory.setDirectory(folderPath.resolve(NEWS_HISTORY_FOLDER), null);
        boolean success = true;
        if(isBlocked(NEWS_REGISTRY_PART))
            return success;
        CompoundTag registryTag = new CompoundTag();
        newsWorldRegistry.save(registryTag);
        if(!saveDataCompound(folderPath.resolve(NEWS_REGISTRY_FILE), registryTag))
        {
            error("saveNews(): Failed to save news world registry to NBT file");
            success = false;
        }
        return success;
    }

    /**
     * Restores the news history from {@code world/data/StockMarket/News/history/}
     * (T-110). The pre-T-110 single-file {@code history.nbt} was converted into chunks
     * by save-data step 1 ({@link StockMarketDataMigration}).
     * An empty directory is not an error (first run / pre-news world) — the empty
     * history is kept. The entry cap is applied lazily on the next append (see
     * {@link NewsHistory#setMaxEntries}).
     *
     * @return true (loading is failure-tolerant by design — corrupt chunks are
     *         logged and skipped, the world load continues either way)
     */
    public boolean loadNews()
    {
        // Wire the picture store to this world's save before anything can publish
        // (T-088): publishes snapshot picture bytes into this directory.
        Path newsFolder = getAbsoluteSavePath(NEWS_FOLDER);
        newsPictureStore.setDirectory(newsFolder.resolve(NEWS_PICTURES_FOLDER));

        // Restore the world-event registry first (T-096). Deliberately failure-tolerant:
        // a missing or corrupt registry file never blocks the news load — the registry
        // simply starts empty (requirements re-evaluate against a blank memory).
        loadNewsRegistry(newsFolder);

        // Chunked history load (T-110). The chunk store handles fresh worlds (empty
        // history/) and per-chunk sidecar rebuild on corruption. The pre-T-110
        // history.nbt was converted by save-data step 1 (SM-325), so no legacy file here.
        newsHistory.setDirectory(newsFolder.resolve(NEWS_HISTORY_FOLDER), null);
        newsHistory.reloadIfDamaged(); // a repaired chunk lifts the read-only state

        // T-112 self-heal: before the load-time GC drops "orphan" store files,
        // rebuild any hash the history references but the store no longer holds
        // from the config-layer picture library. The library folder persists
        // across sessions (config/StockMarket/news/pictures/) and is self-
        // populating with procedural defaults on first-run, so it is the
        // resilient source of truth for the derived store — this makes the
        // pipeline self-healing against any prior loss of picture bytes
        // (manual store cleanup, aborted write, a mis-driven GC before this
        // safety net landed, corrupt sidecar under-reporting references).
        // Records whose picture is not in the library keep rendering the
        // placeholder — same behaviour as before this hook.
        java.util.List<byte[]> referencedHashes = newsHistory.referencedPictureHashes();
        try {
            NewsPictureLibrary library = new NewsPictureLibrary();
            library.rescan(NewsPictureLibrary.getPicturesPath(), new ValidationReport());
            newsPictureStore.selfHealFromLibrary(library, referencedHashes);
        } catch (Exception e) {
            error("loadNews(): self-heal from picture library failed — continuing", e);
        }

        // GC after the load: drop every stored picture no history record references
        // anymore (records pruned/removed while the store was offline). Sidecar-based
        // union — no chunk data loaded (T-110).
        if(!newsHistory.isDamaged()) // BS-378: the pictures of unreadable records are still needed
            newsPictureStore.retainOnly(referencedHashes);
        return true;
    }

    /**
     * Restores the news world-event registry from
     * {@code world/data/StockMarket/News/registry.nbt} (T-096). Failure-tolerant by
     * design: a missing file (first run / pre-registry world) or an unreadable file
     * only logs — the registry is left empty and the surrounding news load continues
     * unaffected, which is why this method returns nothing.
     *
     * @param newsFolder the resolved {@code News} world-data folder
     */
    private void loadNewsRegistry(Path newsFolder)
    {
        // Start from a clean slate so a re-load never keeps stale entries around.
        newsWorldRegistry.clearAll();
        Path path = newsFolder.resolve(NEWS_REGISTRY_FILE);
        if(!Files.exists(path))
        {
            // First run — nothing recorded yet, keep the empty registry.
            blocked.remove(NEWS_REGISTRY_PART);
            return;
        }
        CompoundTag tag = readDataCompound(path);
        try {
            if(tag != null) {
                newsWorldRegistry.load(tag);
                blocked.remove(NEWS_REGISTRY_PART);
                return;
            }
        } catch (RuntimeException e) {
            error("loadNewsRegistry(): bad news world registry", e);
            newsWorldRegistry.clearAll();
        }
        block(NEWS_REGISTRY_PART, "the registry starts empty");
    }

    public CompletableFuture<Boolean> savePriceCandlesToSQL()
    {
        if(BACKEND_INSTANCES == null || BACKEND_INSTANCES.MARKET_MANAGER == null) {
            error("savePriceCandlesToSQL(): Backend is not set up to call this method.");
            return CompletableFuture.completedFuture(false);
        }

        IServerMarketManager marketManager = BACKEND_INSTANCES.MARKET_MANAGER.getSync();
        if(marketManager == null) {
            error("savePriceCandlesToSQL(): No marketmanager found!");
            return CompletableFuture.completedFuture(false);
        }
        MarketPriceManager priceHistoryManager = BACKEND_INSTANCES.MARKET_PRICE_HISTORY_MANAGER;

        // T-141 pause interaction: candleDataSQL_saveLock stays held for the
        // whole duration of the pending save. During a backup pause, that
        // pending save is parked in the db-worker executor's FIFO queue
        // behind the pause latch — so every subsequent periodic tick used to
        // hit this guard, bail without calling getCurrentMarketPricesAndStartNewCandle(),
        // and thereby fail to rotate the in-memory candle buffers. Result:
        // all price ticks during the pause smeared into a single candle
        // instead of one candle per interval, and individual candle records
        // that should have existed at their expected timestamps were lost.
        //
        // Fix: when the lock is held we still MUST rotate the buffers each
        // tick. Gather the candles and submit them directly to the
        // MarketPriceManager — the db-worker's single-thread executor uses
        // an unbounded LinkedBlockingQueue (see DatabaseManager.executor),
        // so the extra save simply queues FIFO behind the pending one and
        // both drain in order after resume. We deliberately do NOT try to
        // acquire the lock here (the pending primary save owns it), and we
        // skip the SQL round-trip only when there's genuinely nothing to
        // save.
        if(!candleDataSQL_saveLock.compareAndSet(false, true))
        {
            List<MarketPriceStruct> extraCandles = marketManager.getCurrentMarketPricesAndStartNewCandle();
            if(extraCandles != null && !extraCandles.isEmpty()) {
                warn("savePriceCandlesToSQL(): prior save still pending — queueing "
                        + extraCandles.size() + " additional candles behind it");
                priceHistoryManager.save(extraCandles);
            }
            return CompletableFuture.completedFuture(false);
        }

        long saveStartTime = System.nanoTime();
        List<MarketPriceStruct> candles = marketManager.getCurrentMarketPricesAndStartNewCandle();
        long gatheringCandlesTime = System.nanoTime() - saveStartTime;
        if(ENABLE_DEBUG_PERFORMANCE)
            debug("savePriceCandlesToSQL(): Gathering time: "+gatheringCandlesTime/1000000.0 + "ms");
        long finalSaveStartTime = System.nanoTime();

        CompletableFuture<Boolean> result = new CompletableFuture<>();
        priceHistoryManager.save(candles).whenComplete((unused, throwable) -> {
            if(throwable != null) {
                error("savePriceCandlesToSQL(): Async save failed", throwable);
                candleDataSQL_saveLock.set(false);
                result.complete(false);
                return;
            }
            if(ENABLE_DEBUG_PERFORMANCE) {
                long finalSaveEndTime = System.nanoTime();
                long writeTime = finalSaveEndTime - finalSaveStartTime;
                debug("savePriceCandlesToSQL async(): Database write for " + candles.size() + " records took " + writeTime / 1000000.0 + " ms\n"+
                        "saveCandlesToSQL: took " + (double) (finalSaveEndTime - saveStartTime) / 1000000.0 + " ms");
            }
            candleDataSQL_saveLock.set(false);
            result.complete(true);
        });
        return result;
    }


    /**
     * SM-315: StockMarket's part of BankSystem's audit export ({@code /banksystem backup export [name]}), registered
     * at mod init on master and slave ({@link AuditExport#register}). Runs on the server thread. Saves the StockMarket
     * files first, so they match memory, then adds them at the same paths as in the world folder
     * ({@code data/StockMarket/...}):
     * <ul>
     *   <li>{@code Database/stockdata.db} and {@code Database/stockmarket_diagnostics.db}: consistent copies,
     *       {@code VACUUM INTO} on the db-worker and on the diagnostics writer thread ({@code stockmarket-diag-db}).
     *       A diagnostics file with no open writer is copied as a plain file.</li>
     *   <li>the {@code MarketManager}, {@code News} and {@code PluginManager} folders</li>
     *   <li>{@code settings.json}, {@code villager_trades.nbt} and every {@code *.marker} file</li>
     * </ul>
     * On a slave (no databases, no market folders) only what exists is added; on the master a missing file is
     * listed as missing in the manifest.
     *
     * @param ctx the export context, valid only during this call
     */
    public static void contributeAuditExport(AuditExport.Context ctx) {
        MinecraftServer server = UtilitiesPlatform.getServer();
        if (BACKEND_INSTANCES == null || server == null)
            return;
        StockMarketModBackend.saveDataToFiles(server);
        Path world = server.getWorldPath(LevelResource.ROOT);
        Path base = world.resolve(BASE_PATH);

        DatabaseManager db = BACKEND_INSTANCES.DATABASE_MANAGER;
        if (db != null)
            ctx.addDatabase(relPath(DatabaseManager.DATABASE_PATH.resolve(DatabaseManager.FILE_NAME)), db::snapshotTo);
        Path diagRel = SQL_DATABASE.resolve(OrderOriginLog.FILE_NAME);
        DiagnosticsDatabase diag = OrderOriginLog.live();
        if (diag != null && !diag.isDisabled())
            ctx.addDatabase(relPath(diagRel), diag::snapshotTo);
        else
            auditCopy(ctx, world, diagRel, false); // no writer: a plain copy cannot race one

        auditCopy(ctx, world, BASE_PATH.resolve(MARKET_MANAGER_FOLDER), true);
        auditCopy(ctx, world, BASE_PATH.resolve(NEWS_FOLDER), true);
        auditCopy(ctx, world, BASE_PATH.resolve(PLUGIN_MANAGER_FOLDER), true);
        if (Files.isDirectory(world.resolve(BASE_PATH.resolve("Investments")))) // SM-433: only once an account exists
            auditCopy(ctx, world, BASE_PATH.resolve("Investments"), true);
        auditCopy(ctx, world, BASE_PATH.resolve(SETTINGS_FILE), false);
        auditCopy(ctx, world, BASE_PATH.resolve(VillagerTradeManager.DATA_FILE), false);
        if (Files.isDirectory(base)) {
            try (DirectoryStream<Path> markers = Files.newDirectoryStream(base, "*.marker")) {
                for (Path marker : markers)
                    auditCopy(ctx, world, BASE_PATH.resolve(marker.getFileName().toString()), false);
            } catch (IOException e) {
                BACKEND_INSTANCES.LOGGER.warn("[DataManager] audit export: listing the marker files failed: " + e);
            }
        }
    }

    /**
     * Adds one file or folder of the world to the audit export at the same relative path. On a slave a missing
     * source is left out instead of being listed as missing.
     *
     * @param ctx   the export context
     * @param world the world folder
     * @param rel   path relative to the world folder, also the path in the package
     * @param dir   true for a folder (copied recursively)
     */
    private static void auditCopy(AuditExport.Context ctx, Path world, Path rel, boolean dir) {
        Path src = world.resolve(rel);
        if (ctx.isSlave() && !Files.exists(src))
            return;
        if (dir)
            ctx.copyDir(src, relPath(rel));
        else
            ctx.copyFile(src, relPath(rel));
    }

    /** @return {@code rel} with {@code /} separators, as the audit package paths are written */
    private static String relPath(Path rel) {
        return rel.toString().replace('\\', '/');
    }


    protected void info(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[DataManager] " + msg);
    }
    protected void error(String msg)
    {
        BACKEND_INSTANCES.LOGGER.error("[DataManager] " + msg);
    }
    protected void error(String msg, Throwable e)
    {
        BACKEND_INSTANCES.LOGGER.error("[DataManager] " + msg, e);
    }
    protected void warn(String msg)
    {
        BACKEND_INSTANCES.LOGGER.warn("[DataManager] " + msg);
    }
    protected void debug(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[DataManager] " + msg);
    }
}
