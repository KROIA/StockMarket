package net.kroia.stockmarket.pluginsystem.pluginmanager;

import net.kroia.modutilities.NbtCompat;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.persistence.ServerSaveableChunked;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.api.pluginmanager.IServerPluginManager;
import net.kroia.stockmarket.networking.stream.PluginPerformanceSnapshot;
import net.kroia.stockmarket.news.ServerNewsPublisher;
import net.kroia.stockmarket.pluginsystem.Plugins;
import net.kroia.stockmarket.pluginsystem.interaction.PluginOrderBook;
import net.kroia.stockmarket.pluginsystem.plugin.ServerPlugin;
import net.kroia.stockmarket.pluginsystem.plugin.core.GenericPluginData;
import net.kroia.stockmarket.pluginsystem.plugins.NetFlowPlugin;
import net.kroia.stockmarket.pluginsystem.plugins.NewsPlugin;
import net.kroia.stockmarket.pluginsystem.plugins.VolatilityPlugin;
import net.kroia.stockmarket.pluginsystem.plugin.core.cache.MarketCache;
import net.kroia.stockmarket.pluginsystem.registry.PluginRegistry;
import net.kroia.stockmarket.pluginsystem.registry.PluginRegistryObject;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * ServerPluginManager runs on the master server and holds the instances of the plugins.
 * It updates the plugins
 *
 */
public class ServerPluginManager implements ServerSaveableChunked, IServerPluginManager{

    private static StockMarketModBackend.ServerInstances BACKEND_INSTANCES;
    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        BACKEND_INSTANCES = backend;
        ServerPlugin.setBackend(backend);
        PluginOrderBook.setBackend(backend);
    }

    /**
     * SM-329: gates this manager's own log lines (info/warn/error/debug). Off by default; set from the checkbox at
     * the top of the Plugin management screen ({@code PluginManagerLoggerRequest}) and saved as "loggerEnabled" in
     * the manager data (missing in older saves = off).
     */
    private boolean loggerEnabled = false;
    private final Map<ItemID, MarketCache> marketCaches = new HashMap<>(); // Contains all caches, instance ownership belongs to this class
    /**
     * T-213: false while the one-time VolatilityPlugin -> NetFlowPlugin split still has to run (only after a load
     * whose migration failed, so the next load retries). Saved as "netFlowPluginMigrationDone".
     */
    private boolean netFlowMigrationDone = true;
    @SuppressWarnings("rawtypes")
    /** SM-545: saved plugins that could not be created (their mod is missing); written back unchanged at every save. */
    private final List<CompoundTag> missingPlugins = new ArrayList<>();
    private Map<UUID, ServerPlugin> plugins = new LinkedHashMap<>();    // Contains all plugin instances. UUID: plugin instanceID

    /**
     * Nanosecond timing storage for each plugin's two update-loop passes.
     * Populated by {@link #updatePlugins()} / {@link #finalizePlugins()} on every
     * server tick, consumed at the broadcast cadence by
     * {@link net.kroia.stockmarket.networking.stream.PluginPerformanceStream}
     * via {@link #buildPerformanceSnapshot()}. Master-only — never exists on
     * slave servers because the slave's plugin manager is never a
     * {@code ServerPluginManager}.
     */
    private final PluginPerformanceTracker performanceTracker = new PluginPerformanceTracker();

    /**
     * Sum of every plugin's update+finalize pass time (ns) inside the currently
     * running server tick. Reset to 0 at the top of {@link #update()},
     * accumulated as each plugin pass finishes, and copied into
     * {@link #lastTickPluginTotalNs} once the tick is done — so external
     * callers (the tick hook that measures total tick CPU work) can read a
     * stable value without racing with the accumulator. Master-only; single
     * thread — no synchronisation needed.
     */
    private long currentTickPluginNs = 0L;

    /**
     * Snapshot of {@link #currentTickPluginNs} at the end of the most recent
     * {@link #update()} call. Read by {@link #recordNonPluginTickNs(long)} to
     * subtract plugin time from the total tick work reported by the server
     * tick hook, yielding the non-plugin (vanilla) tick work sample that
     * feeds the tracker's rolling window.
     */
    private long lastTickPluginTotalNs = 0L;

    private enum State
    {
        NONE,
        EXEC_INIT,
        EXEC_DEINIT,
        EXEC_UPDATE,
        EXEC_FINALIZE,
    }
    private State state = State.NONE;



    /* ----------------------------------------------------------------------------------------------------------------
     *                     UPDATE LOOP
     * --------------------------------------------------------------------------------------------------------------*/
    @Override
    public void update()
    {
        // Reset the per-tick plugin-time accumulator BEFORE running any pass.
        // updatePlugins() and finalizePlugins() add to it as each plugin pass
        // finishes; the total is snapshotted into lastTickPluginTotalNs once
        // both passes are done, so the tick hook can later compute
        // (total tick work) − (plugin time) as the non-plugin tick sample.
        currentTickPluginNs = 0L;
        updatePlugins();
        finalizePlugins();
        lastTickPluginTotalNs = currentTickPluginNs;
    }
    private void updatePlugins()
    {
        state = State.EXEC_INIT;
        for(ServerPlugin plugin : plugins.values())
        {
            if(plugin.isEnabled())
            {
                // Per-plugin nanosecond timing of the normal update pass.
                // System.nanoTime() has negligible overhead on all supported
                // JVMs (≪ 100&nbsp;ns/call); the ring-buffer push is O(1).
                long t0 = System.nanoTime();
                plugin.update_internal();
                long deltaNs = System.nanoTime() - t0;
                performanceTracker.recordUpdate(plugin.getInstanceID(), deltaNs);
                // Reuse the same delta — do NOT call nanoTime twice — so the
                // per-tick plugin-time accumulator stays consistent with the
                // per-plugin ring the profiler UI reads (T-137).
                currentTickPluginNs += deltaNs;
            }
        }
        state = State.NONE;
    }
    private void finalizePlugins()
    {
        state = State.EXEC_FINALIZE;
        for(ServerPlugin plugin : plugins.values())
        {
            if(plugin.isEnabled())
            {
                // Per-plugin nanosecond timing of the finalisation pass — the
                // second half of the two-pass update loop. Timed separately
                // from the normal update pass so the profiler UI can show them
                // as two independent segments per plugin.
                long t0 = System.nanoTime();
                plugin.finalize_internal();
                long deltaNs = System.nanoTime() - t0;
                performanceTracker.recordFinalize(plugin.getInstanceID(), deltaNs);
                // Same delta reused for the per-tick accumulator (T-137).
                currentTickPluginNs += deltaNs;
            }
        }

        for(MarketCache marketCache : marketCaches.values())
        {
            marketCache.apply();
        }
        state = State.NONE;
    }

    /**
     * Returns the total plugin CPU time (update + finalize passes, summed
     * across every enabled plugin) recorded during the most recent
     * {@link #update()} call, in nanoseconds. Zero before the first tick.
     * <p>
     * Read by {@link net.kroia.stockmarket.StockMarketModBackend}'s tick hook
     * to derive the non-plugin tick-time sample.
     *
     * @return plugin CPU nanoseconds for the last completed tick
     */
    public long getLastTickPluginTotalNs() {
        return lastTickPluginTotalNs;
    }

    /**
     * Records one server tick's total non-plugin CPU work into the tracker's
     * rolling window.
     * <p>
     * The caller supplies the wall-clock nanoseconds between
     * {@code TickEvent.SERVER_PRE} and the end of {@code TickEvent.SERVER_POST}
     * for the same tick (this is CPU work per tick — NOT the wall-clock tick
     * period, which would include the vanilla inter-tick sleep). This method
     * subtracts the plugin time recorded by the most recent {@link #update()},
     * clamps to non-negative, and pushes the result to the tracker.
     * <p>
     * Consumed at broadcast cadence by {@link #buildPerformanceSnapshot()}
     * via {@link PluginPerformanceTracker#getNonPluginAvgNs()}.
     *
     * @param totalTickWorkNs total tick CPU work in nanoseconds
     *                        (SERVER_PRE → end of SERVER_POST for the same tick)
     */
    public void recordNonPluginTickNs(long totalTickWorkNs) {
        long nonPluginNs = Math.max(0L, totalTickWorkNs - lastTickPluginTotalNs);
        performanceTracker.recordNonPluginTickNs(nonPluginNs);
    }

    /**
     * Builds a fresh {@link PluginPerformanceSnapshot} for broadcast to trusted
     * admin clients. One row per plugin currently registered with this manager,
     * in the manager's iteration order (the same order plugins are executed in
     * every tick, so the client renders segments in execution order).
     * <p>
     * Rows include the plugin's display name, its enabled state, its subscribed
     * market count, and the latest/avg/peak nanoseconds for both the update and
     * finalize passes. Disabled plugins are included with a {@code false}
     * enabled flag and their last-known timings (or zero if they never ran),
     * so the client UI can choose whether to render them.
     *
     * @return a new snapshot instance — safe to hand off to the stream layer.
     */
    public PluginPerformanceSnapshot buildPerformanceSnapshot()
    {
        java.util.List<PluginPerformanceSnapshot.Entry> rows = new java.util.ArrayList<>(plugins.size());
        for (ServerPlugin plugin : plugins.values()) {
            UUID id = plugin.getInstanceID();
            rows.add(new PluginPerformanceSnapshot.Entry(
                    id,
                    plugin.getName() == null ? "" : plugin.getName(),
                    performanceTracker.getUpdateLatestNs(id),
                    performanceTracker.getUpdateAvgNs(id),
                    performanceTracker.getUpdatePeakNs(id),
                    performanceTracker.getFinalizeLatestNs(id),
                    performanceTracker.getFinalizeAvgNs(id),
                    performanceTracker.getFinalizePeakNs(id),
                    plugin.getSubscribedMarkets().size(),
                    plugin.isEnabled()
            ));
        }
        // Effective plugin budget (T-137): the fixed 50 ms tick budget minus a
        // rolling average of the non-plugin CPU work per tick, clamped to
        // [0, TICK_BUDGET_NS]. Computed once per snapshot (i.e. at broadcast
        // cadence, ~500 ms) rather than every tick — the tracker maintains the
        // rolling average continuously; this line just reads it.
        long avgNonPluginNs = performanceTracker.getNonPluginAvgNs();
        long effectiveBudgetNs = Math.max(0L, Math.min(
                PluginPerformanceSnapshot.TICK_BUDGET_NS,
                PluginPerformanceSnapshot.TICK_BUDGET_NS - avgNonPluginNs));
        return new PluginPerformanceSnapshot(
                PluginPerformanceSnapshot.TICK_BUDGET_NS,
                effectiveBudgetNs,
                rows);
    }


    /* ----------------------------------------------------------------------------------------------------------------
     *                     MANAGEMENT
     * --------------------------------------------------------------------------------------------------------------*/

    public @Nullable MarketCache createCache(ItemID marketID)
    {
        if(marketCaches.containsKey(marketID))
        {
            return marketCaches.get(marketID);
        }
        if(state != State.NONE)
        {
            // todo: create a temp cache to apply these changes after the update loop
            error("Cannot create market cache for trading pair " + marketID + " inside an update loop!");
            return null;
        }
        // Check if the trading pair is valid
        ServerMarket serverMarket = BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManager().getServerMarket(marketID);
        if(serverMarket == null)
        {
            error("Cannot create Market Cache for Trading Pair "+marketID + " since the market does not exist");
            return null;
        }
        MarketCache marketCache = new MarketCache(serverMarket);
        marketCaches.put(marketID, marketCache);
        return marketCache;
    }
    public MarketCache getCache(ItemID marketID)
    {
        return marketCaches.get(marketID);
    }
    public void removeCache(ItemID marketID)
    {
        if(state != State.NONE)
        {
            // todo: create a temp cache to apply these changes after the update loop
            error("Cannot remove market cache for trading pair " + marketID +  " inside an update loop!");
            return;
        }
        for(ServerPlugin plugin : plugins.values())
            plugin.unsubscribeFromMarket(marketID);
        marketCaches.remove(marketID);
        IServerMarket serverMarket = BACKEND_INSTANCES.MARKET_MANAGER.getSync().getMarket(marketID);
        if(serverMarket != null)
        {
            serverMarket.test_setDefaultVolumeProviderFunction(null);
        }
    }
    public void clearCache()
    {
        if(state != State.NONE)
        {
            // todo: create a temp cache to apply these changes after the update loop
            error("Cannot clear the cache inside an update loop!");
            return;
        }
        List<ItemID> keys = new ArrayList<>(marketCaches.keySet());
        for(ItemID marketID : keys)
            removeCache(marketID);
    }


    /**
     * Auto-subscribes a newly created market to all plugins that opt in,
     * in plugin list (execution) order.
     *
     * @param marketID the ID of the newly created market
     */
    @Override
    public void autoSubscribeNewMarket(ItemID marketID)
    {
        // Respect the per-market "ignore autosubscribe" opt-out: presets can flag markets
        // that should never be automatically added to plugins on creation. Admins can
        // still manually subscribe them later via the plugin management screen.
        if (BACKEND_INSTANCES != null && BACKEND_INSTANCES.MARKET_MANAGER != null)
        {
            var marketManager = BACKEND_INSTANCES.MARKET_MANAGER.getSync();
            if (marketManager != null)
            {
                var market = marketManager.getMarket(marketID);
                if (market != null && market.getSettings() != null
                        && market.getSettings().ignorePluginAutosubscribe)
                {
                    return;
                }
            }
        }

        for (ServerPlugin plugin : new ArrayList<>(plugins.values()))
        {
            if (plugin.getAutoSubscribeNewMarkets())
            {
                plugin.subscribeToMarket(marketID);
            }
        }
    }

    public ServerPlugin addPlugin(@NotNull PluginRegistryObject pluginRegistryObject)
    {
        ServerPlugin plugin = PluginRegistry.instantiateServerPlugin(pluginRegistryObject);
        if(state != State.NONE)
        {
            // todo: create a temp cache to apply these changes after the update loop
            error("Cannot add a plugin inside an update loop!");
            return null;
        }
        plugin.setManager(this);
        plugins.put(plugin.getInstanceID(), plugin);
        plugin.init_internal();
        installProductionSeams(plugin);
        return plugin;
    }

    public void removePlugin(@NotNull ServerPlugin plugin)
    {
        if(plugin.getManager() != this)
            return; // Does not belong to this manager or is not in a manager

        if(state != State.NONE)
        {
            // todo: create a temp cache to apply these changes after the update loop
            error("Cannot remove a plugin inside an update loop!");
            return;
        }
        plugin.setEnabled(false);
        plugin.deInit_internal();
        plugins.remove(plugin.getInstanceID());
        // Drop timing state so a re-added plugin (or a UUID collision after
        // long uptime) never carries stale samples.
        performanceTracker.remove(plugin.getInstanceID());
        plugin.setManager(null);
    }


    public Map<UUID, ServerPlugin> getPlugins()
    {
        return plugins;
    }

    /** SM-329: whether this manager's own log lines are written. */
    public boolean isLoggerEnabled()
    {
        return loggerEnabled;
    }

    /**
     * SM-329: turns this manager's own log lines on or off, effective at once; saved with the manager data.
     *
     * @param enabled true to write the plugin manager's log lines
     */
    public void setLoggerEnabled(boolean enabled)
    {
        loggerEnabled = enabled;
    }

    /**
     * Reorders a plugin in the execution order.
     * @param instanceID The UUID of the plugin to move
     * @param direction -1 = move up (earlier), +1 = move down (later)
     * @return true if reorder succeeded, false if already at boundary or plugin not found
     */
    public boolean reorderPlugin(UUID instanceID, int direction)
    {
        if(!plugins.containsKey(instanceID))
            return false;

        List<UUID> keys = new ArrayList<>(plugins.keySet());
        int index = keys.indexOf(instanceID);
        int newIndex = index + direction;
        if(newIndex < 0 || newIndex >= keys.size())
            return false;

        // Swap
        UUID temp = keys.get(newIndex);
        keys.set(newIndex, keys.get(index));
        keys.set(index, temp);

        // Rebuild the LinkedHashMap in new order
        Map<UUID, ServerPlugin> reordered = new LinkedHashMap<>();
        for(UUID key : keys)
            reordered.put(key, plugins.get(key));
        plugins = reordered;
        return true;
    }

    /* ----------------------------------------------------------------------------------------------------------------
     *                     DATA HANDLING
     * --------------------------------------------------------------------------------------------------------------*/



    @Override
    public boolean save(Map<String, ListTag> listTags) {
        ListTag pluginsTag = new ListTag();
        for (ServerPlugin<?, ?> plugin : plugins.values()) {
            CompoundTag pluginTag = new CompoundTag();

            // Generic data (pluginTypeID, instanceID, name, description, enabled, loggerEnabled)
            plugin.getGenericPluginData().save(pluginTag);

            // Subscribed markets
            ListTag marketsTag = new ListTag();
            for (ItemID marketID : plugin.getSubscribedMarkets()) {
                CompoundTag marketTag = new CompoundTag();
                marketID.save(marketTag);
                marketsTag.add(marketTag);
            }
            pluginTag.put("subscribedMarkets", marketsTag);

            // Per-market custom settings
            Map<ItemID, byte[]> customSettingsMap = plugin.encodeAllCustomSettings();
            if (customSettingsMap != null && !customSettingsMap.isEmpty()) {
                ListTag settingsListTag = new ListTag();
                for (Map.Entry<ItemID, byte[]> entry : customSettingsMap.entrySet()) {
                    CompoundTag entryTag = new CompoundTag();
                    entry.getKey().save(entryTag);
                    entryTag.putByteArray("settingsData", entry.getValue());
                    settingsListTag.add(entryTag);
                }
                pluginTag.put("customSettingsMap", settingsListTag);
            }

            // Plugin-specific NBT data
            CompoundTag pluginDataTag = new CompoundTag();
            plugin.save(pluginDataTag);
            if (!pluginDataTag.isEmpty()) {
                pluginTag.put("pluginData", pluginDataTag);
            }

            pluginsTag.add(pluginTag);
        }
        for (CompoundTag missing : missingPlugins)
            pluginsTag.add(missing.copy());
        listTags.put("plugins", pluginsTag);

        // Manager-level flags. "newsPluginAutoCreateDone" marks that this world has been
        // through the one-time NewsPlugin auto-create migration (or was created with the
        // plugin in loadDefaults). It is written unconditionally on every save, so once a
        // world has been saved by this version, the migration can never run again — an
        // admin who deliberately deletes the NewsPlugin will not get it re-created.
        ListTag managerDataTag = new ListTag();
        CompoundTag flagsTag = new CompoundTag();
        flagsTag.putBoolean("newsPluginAutoCreateDone", true);
        // T-213: same pattern; false only after a failed migration (retried on the next load)
        flagsTag.putBoolean("netFlowPluginMigrationDone", netFlowMigrationDone);
        flagsTag.putBoolean("loggerEnabled", loggerEnabled); // SM-329
        managerDataTag.add(flagsTag);
        listTags.put("managerData", managerDataTag);
        return true;
    }

    /** Test helper: forgets the kept entries of a test save, so they don't end up in the world's save. */
    public void test_clearMissingPlugins() { missingPlugins.clear(); }

    @Override
    public boolean load(Map<String, ListTag> listTags) {
        // SM-329: first, so the load's own log lines already follow the saved switch (missing = off)
        loggerEnabled = readManagerFlag(listTags, "loggerEnabled");
        missingPlugins.clear();
        ListTag pluginsTag = listTags.get("plugins");

        // First-run fallback: no save data exists, create default plugins
        if (pluginsTag == null || pluginsTag.isEmpty()) {
            return loadDefaults();
        }

        boolean success = true;
        for (int i = 0; i < pluginsTag.size(); i++) {
            CompoundTag pluginTag = NbtCompat.getCompound(pluginsTag, i);

            // Read plugin type ID to find the registry entry
            if (!pluginTag.contains("pluginTypeID")) {
                warn("load(): Plugin at index " + i + " missing pluginTypeID, skipping");
                success = false;
                continue;
            }
            String pluginTypeID = NbtCompat.getString(pluginTag, "pluginTypeID");
            PluginRegistryObject registryObject = PluginRegistry.findPlugin(pluginTypeID);
            if (registryObject == null) {
                // not a failed load: this is normal while the mod is missing. Logged even with the plugin logger off.
                StockMarketMod.LOGGER.warn("[StockMarket] Unknown market plugin type '{}' (is its mod missing?), its settings are kept", pluginTypeID);
                missingPlugins.add(pluginTag.copy());
                continue;
            }

            // Read saved instanceID
            UUID savedInstanceID = pluginTag.contains("instanceID") ? NbtCompat.getUUID(pluginTag, "instanceID") : null;

            // Instantiate and register the plugin
            ServerPlugin plugin = addPluginFromSave(registryObject, savedInstanceID);
            if (plugin == null) {
                StockMarketMod.LOGGER.warn("[StockMarket] Could not create market plugin '{}', its settings are kept", pluginTypeID);
                missingPlugins.add(pluginTag.copy());
                success = false;
                continue;
            }

            // Restore generic data fields (name, description, loggerEnabled, auto-subscribe — NOT enabled yet)
            GenericPluginData genericData = plugin.getGenericPluginData();
            if (pluginTag.contains("name")) plugin.setName(NbtCompat.getString(pluginTag, "name"));
            if (pluginTag.contains("description")) plugin.setDescription(NbtCompat.getString(pluginTag, "description"));
            if (pluginTag.contains("loggerEnabled")) plugin.setLoggerEnabled(NbtCompat.getBoolean(pluginTag, "loggerEnabled"));
            if (pluginTag.contains("autoSubscribeNewMarkets")) plugin.setAutoSubscribeNewMarkets(NbtCompat.getBoolean(pluginTag, "autoSubscribeNewMarkets"));

            // Restore subscribed markets
            if (pluginTag.contains("subscribedMarkets")) {
                ListTag marketsTag = NbtCompat.getList(pluginTag, "subscribedMarkets", 10); // 10 = CompoundTag type
                for (int j = 0; j < marketsTag.size(); j++) {
                    CompoundTag marketTag = NbtCompat.getCompound(marketsTag, j);
                    ItemID marketID = ItemID.createFromTag(marketTag);
                    if (marketID != null && marketID.isValid()) {
                        plugin.subscribeToMarket(marketID);
                    } else {
                        warn("load(): Invalid market at plugin '" + pluginTypeID + "' index " + j + ", skipping");
                    }
                }
            }

            // Restore per-market custom settings (with backwards compatibility for legacy single-settings format)
            if (pluginTag.contains("customSettingsMap")) {
                ListTag settingsListTag = NbtCompat.getList(pluginTag, "customSettingsMap", 10);
                for (int j = 0; j < settingsListTag.size(); j++) {
                    CompoundTag entryTag = NbtCompat.getCompound(settingsListTag, j);
                    ItemID marketID = ItemID.createFromTag(entryTag);
                    if (marketID != null && marketID.isValid() && entryTag.contains("settingsData")) {
                        byte[] settingsBytes = NbtCompat.getByteArray(entryTag, "settingsData");
                        plugin.decodeAndApplyCustomSettings(marketID, settingsBytes);
                    }
                }
            } else if (pluginTag.contains("customSettings")) {
                // Legacy: single settings applied to all subscribed markets
                byte[] legacySettings = NbtCompat.getByteArray(pluginTag, "customSettings");
                plugin.decodeAndApplyCustomSettingsLegacy(legacySettings);
            }

            // Restore plugin-specific NBT data
            if (pluginTag.contains("pluginData")) {
                CompoundTag pluginDataTag = NbtCompat.getCompound(pluginTag, "pluginData");
                plugin.load(pluginDataTag);
            }

            // Set enabled state LAST (triggers onEnable which may need markets subscribed)
            if (pluginTag.contains("enabled")) {
                plugin.setEnabled(NbtCompat.getBoolean(pluginTag, "enabled"));
            }
        }

        // SM-325: both migrations below belong to save-data step 1 (StockMarketDataMigration, pre-2.2.0 -> 2.2.0),
        // but need live plugin objects, so they run here at load, each guarded by its own NBT flag.
        // One-time NewsPlugin migration for worlds saved before the news system existed
        // (T-071, user decision: auto-create enabled). Only runs when the save carries no
        // "newsPluginAutoCreateDone" flag — i.e. the world was last saved by a pre-news
        // version. Every save() of this version writes the flag, so a deliberate deletion
        // of the plugin survives all future load cycles.
        if (!readNewsAutoCreateFlag(listTags)) {
            migrateCreateNewsPlugin();
        }
        // T-213: split the pre-T-213 VolatilityPlugins (flow model inside) into NetFlowPlugin + VolatilityPlugin.
        netFlowMigrationDone = readManagerFlag(listTags, "netFlowPluginMigrationDone") || migrateNetFlowPlugins(pluginsTag);
        // SM-327: the Volatility plugins keep the old flow data in their save only until the split has succeeded
        if (netFlowMigrationDone)
            for (ServerPlugin p : plugins.values()) if (p instanceof VolatilityPlugin v) v.dropLegacyFlowData();
        return success;
    }

    /** Reads a boolean manager-level flag from the save data (false if missing). */
    private static boolean readManagerFlag(Map<String, ListTag> listTags, String key) {
        ListTag managerDataTag = listTags.get("managerData");
        if (managerDataTag == null || managerDataTag.isEmpty()) return false;
        return NbtCompat.getBoolean(NbtCompat.getCompound(managerDataTag, 0), key);
    }

    /**
     * T-213: one-time split of the pre-T-213 VolatilityPlugin, which also ran the net-flow price model. For every
     * VolatilityPlugin instance in the save, a NetFlowPlugin is created right before it with the same subscribed
     * markets, auto-subscribe and enabled state. Its per-market settings are the instance's saved settings bytes
     * decoded with {@link NetFlowPlugin#LEGACY_VOLATILITY_CODEC} plus the instance's NBT overrides
     * ({@link NetFlowPlugin#applyLegacyVolatilityNbt}); the saturated flow state is copied. A world without a
     * VolatilityPlugin gets nothing.
     *
     * @param pluginsTag the loaded "plugins" list
     * @return true on success; false if an instance failed (every NetFlowPlugin created here is removed again,
     *         the flag stays unset and the next load retries)
     */
    boolean migrateNetFlowPlugins(ListTag pluginsTag) {
        List<ServerPlugin> created = new ArrayList<>();
        try {
            for (int i = 0; i < pluginsTag.size(); i++) {
                CompoundTag pluginTag = NbtCompat.getCompound(pluginsTag, i);
                if (!Plugins.VOLATILITY_PLUGIN.getPluginTypeID().equals(NbtCompat.getString(pluginTag, "pluginTypeID"))) continue;
                UUID volID = pluginTag.contains("instanceID") ? NbtCompat.getUUID(pluginTag, "instanceID") : null;
                if (volID == null || !(plugins.get(volID) instanceof VolatilityPlugin vol)) continue; // not loaded
                NetFlowPlugin flow = (NetFlowPlugin) addPlugin(Plugins.NET_FLOW_PLUGIN);
                if (flow == null) return rollbackNetFlowMigration(created, "failed to instantiate the NetFlowPlugin", null);
                created.add(flow);
                moveBefore(flow.getInstanceID(), volID);
                flow.setAutoSubscribeNewMarkets(vol.getAutoSubscribeNewMarkets());

                // per-market saved settings bytes (or the legacy single payload) and NBT overrides of the old plugin
                Map<ItemID, byte[]> bytes = new HashMap<>();
                if (pluginTag.contains("customSettingsMap")) {
                    ListTag list = NbtCompat.getList(pluginTag, "customSettingsMap", 10);
                    for (int j = 0; j < list.size(); j++) {
                        CompoundTag e = NbtCompat.getCompound(list, j);
                        ItemID id = ItemID.createFromTag(e);
                        if (id != null && id.isValid() && e.contains("settingsData")) bytes.put(id, NbtCompat.getByteArray(e, "settingsData"));
                    }
                }
                byte[] legacyAll = pluginTag.contains("customSettings") ? NbtCompat.getByteArray(pluginTag, "customSettings") : null;
                Map<ItemID, CompoundTag> nbt = new HashMap<>();
                CompoundTag data = pluginTag.contains("pluginData") ? NbtCompat.getCompound(pluginTag, "pluginData") : new CompoundTag();
                if (data.contains("marketData")) {
                    ListTag list = NbtCompat.getList(data, "marketData", 10);
                    for (int j = 0; j < list.size(); j++) {
                        CompoundTag e = NbtCompat.getCompound(list, j);
                        ItemID id = ItemID.createFromTag(e);
                        if (id != null && id.isValid()) nbt.put(id, e);
                    }
                }

                for (ItemID marketID : new ArrayList<ItemID>(vol.getSubscribedMarkets())) {
                    flow.subscribeToMarket(marketID);
                    byte[] b = bytes.getOrDefault(marketID, legacyAll);
                    NetFlowPlugin.Settings s = b != null ? decodeLegacyVolatility(b) : NetFlowPlugin.Settings.createDefault();
                    CompoundTag marketTag = nbt.get(marketID);
                    if (marketTag != null) {
                        s = NetFlowPlugin.applyLegacyVolatilityNbt(s, marketTag);
                        if (marketTag.contains("satFlow") && marketTag.contains("lastFaded"))
                            flow.restoreFlowState(marketID, NbtCompat.getDouble(marketTag, "satFlow"), NbtCompat.getDouble(marketTag, "lastFaded"));
                    }
                    flow.replaceCustomSettings(marketID, NetFlowPlugin.moveOldDefaults(s)); // SM-327
                }
                flow.setEnabled(vol.isEnabled());
            }
        } catch (Exception e) {
            return rollbackNetFlowMigration(created, "failed", e);
        }
        // SM-327: StockMarketMod.LOGGER, not info(): a one-time migration line must appear even with the logger switch off
        if (!created.isEmpty())
            StockMarketMod.LOGGER.info("T-213: split " + created.size() + " VolatilityPlugin(s): the"
                    + " net-flow price model now runs in a NetFlowPlugin placed before each, with the same markets and"
                    + " settings (unchanged 2.1.2 defaults moved to the new ones).");
        return true;
    }

    /** Decodes one pre-T-213 VolatilityPlugin settings payload with {@link NetFlowPlugin#LEGACY_VOLATILITY_CODEC}. */
    private static NetFlowPlugin.Settings decodeLegacyVolatility(byte[] bytes) {
        io.netty.buffer.ByteBuf buf = io.netty.buffer.Unpooled.wrappedBuffer(bytes);
        try {
            return NetFlowPlugin.LEGACY_VOLATILITY_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    /** Removes the NetFlowPlugins a failed migration created, logs why (always, see SM-327), returns false. */
    private boolean rollbackNetFlowMigration(List<ServerPlugin> created, String why, @Nullable Throwable cause) {
        for (ServerPlugin p : created) removePlugin(p);
        StockMarketMod.LOGGER.error(getLogPrefix() + "migrateNetFlowPlugins(): " + why
                + "; no NetFlowPlugin created, the old flow settings are kept and the next load retries", cause);
        return false;
    }

    /** Moves plugin {@code moved} right before plugin {@code anchor} in the execution order. */
    private void moveBefore(UUID moved, UUID anchor) {
        Map<UUID, ServerPlugin> reordered = new LinkedHashMap<>();
        for (Map.Entry<UUID, ServerPlugin> e : plugins.entrySet()) {
            if (e.getKey().equals(moved)) continue;
            if (e.getKey().equals(anchor)) reordered.put(moved, plugins.get(moved));
            reordered.put(e.getKey(), e.getValue());
        }
        plugins = reordered;
    }

    /** Reads the manager-level "newsPluginAutoCreateDone" flag from the save data. */
    private static boolean readNewsAutoCreateFlag(Map<String, ListTag> listTags) {
        ListTag managerDataTag = listTags.get("managerData");
        if (managerDataTag == null || managerDataTag.isEmpty()) return false;
        CompoundTag flagsTag = NbtCompat.getCompound(managerDataTag, 0);
        return NbtCompat.getBoolean(flagsTag, "newsPluginAutoCreateDone");
    }

    /**
     * Creates the NewsPlugin instance on an existing (pre-news) world: enabled by default
     * and subscribed to all current markets, mirroring what auto-subscription would have
     * done had the plugin existed when the markets were created. Skipped if an instance
     * of the plugin type already exists (defensive — the flag should already prevent that).
     */
    private void migrateCreateNewsPlugin() {
        for (ServerPlugin plugin : plugins.values()) {
            if (plugin instanceof net.kroia.stockmarket.pluginsystem.plugins.NewsPlugin) {
                return; // already present, nothing to migrate
            }
        }
        ServerPlugin newsPlugin = addPlugin(Plugins.NEWS_PLUGIN);
        if (newsPlugin == null) {
            warn("migrateCreateNewsPlugin(): failed to instantiate the NewsPlugin");
            return;
        }
        List<ItemID> marketIDs = BACKEND_INSTANCES.MARKET_MANAGER.getSync().getAvailableMarketIDs();
        for (ItemID marketID : marketIDs) {
            newsPlugin.subscribeToMarket(marketID);
        }
        newsPlugin.setEnabled(true);
        StockMarketMod.LOGGER.info("Existing world without a NewsPlugin detected — created one (enabled, "
                + marketIDs.size() + " market(s) subscribed). Delete it via the plugin"
                + " management UI if unwanted; it will not be re-created.");
    }

    /**
     * Instantiates a plugin from save data, setting the instanceID before map insertion.
     */
    @Nullable ServerPlugin addPluginFromSave(@NotNull PluginRegistryObject registryObject, @Nullable UUID savedInstanceID) {
        ServerPlugin plugin = PluginRegistry.instantiateServerPlugin(registryObject);
        if (plugin == null) return null;
        if (savedInstanceID != null) {
            plugin.setInstanceID(savedInstanceID);
        }
        plugin.setManager(this);
        plugins.put(plugin.getInstanceID(), plugin);
        plugin.init_internal();
        installProductionSeams(plugin);
        return plugin;
    }

    /**
     * Wires master-only production seams into a freshly instantiated plugin. Runs for
     * every creation path (loadDefaults, save-load, NewsPlugin migration and runtime
     * creation via the plugin management UI), so no instance is ever left with a stub.
     * <p>
     * Currently: installs the production {@link ServerNewsPublisher} on NewsPlugin
     * instances (T-072 history append; T-073 adds the broadcast inside the publisher;
     * T-088 adds the publish-time picture snapshot into the DataManager's
     * published-picture store). The history and picture store live in the master's
     * DataManager; the history cap and the news library (definition/picture lookup)
     * are supplied lazily from the plugin. If the DataManager is not available
     * (unit-test contexts), the plugin keeps its default logging publisher.
     */
    private void installProductionSeams(@Nullable ServerPlugin plugin) {
        if (!(plugin instanceof NewsPlugin newsPlugin)) return;
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.DATA_MANAGER == null) return;
        // T-098: wire the registry supplier for requirement checks and chain logic.
        newsPlugin.setRegistrySupplier(
                () -> BACKEND_INSTANCES.DATA_MANAGER.getNewsWorldRegistry());
        newsPlugin.setPublisher(new ServerNewsPublisher(
                BACKEND_INSTANCES.DATA_MANAGER.getNewsHistory(),
                () -> newsPlugin.getLibrary().getSchedulerConfig().getHistoryMaxEntries(),
                BACKEND_INSTANCES.DATA_MANAGER.getNewsPictureStore(),
                newsPlugin::getLibrary,
                () -> BACKEND_INSTANCES.DATA_MANAGER.getNewsWorldRegistry()));
    }

    /**
     * Creates the default set of plugins for a fresh world (no save data).
     */
    private boolean loadDefaults() {
        List<ItemID> marketIDs = BACKEND_INSTANCES.MARKET_MANAGER.getSync().getAvailableMarketIDs();

        // T-213: NetFlow first, so the VolatilityPlugin reads this tick's equilibrium.
        List<ServerPlugin> defaults = List.of(
                addPlugin(Plugins.NET_FLOW_PLUGIN),
                addPlugin(Plugins.VOLATILITY_PLUGIN),
                addPlugin(Plugins.DEFAULT_ORDERBOOK_VOLUME_DISTRIBUTION_PLUGIN),
                addPlugin(Plugins.TARGET_PRICE_BOT_PLUGIN),
                addPlugin(Plugins.NEWS_PLUGIN));

        if (!marketIDs.isEmpty()) {
            ItemID pair = marketIDs.getFirst();
            for (ServerPlugin plugin : defaults) plugin.subscribeToMarket(pair);
        }

        for (ServerPlugin plugin : defaults) plugin.setEnabled(true);
        return true;
    }

    /* ----------------------------------------------------------------------------------------------------------------
     *                     INTERNAL  METHODS
     * --------------------------------------------------------------------------------------------------------------*/




    protected final void info(String msg)
    {
        if(loggerEnabled)
            BACKEND_INSTANCES.LOGGER.debug(getLogPrefix() + msg);
    }
    protected final void error(String msg)
    {
        if(loggerEnabled)
            BACKEND_INSTANCES.LOGGER.error(getLogPrefix() + msg);
    }
    protected final void error(String msg, Throwable e)
    {
        if(loggerEnabled)
            BACKEND_INSTANCES.LOGGER.error(getLogPrefix() + msg, e);
    }
    protected final void warn(String msg)
    {
        if(loggerEnabled)
            BACKEND_INSTANCES.LOGGER.warn(getLogPrefix() + msg);
    }
    protected final void debug(String msg)
    {
        if(loggerEnabled)
            BACKEND_INSTANCES.LOGGER.debug(getLogPrefix() + msg);
    }
    private String getLogPrefix() {
        return "[PluginManager] ";
    }
}
