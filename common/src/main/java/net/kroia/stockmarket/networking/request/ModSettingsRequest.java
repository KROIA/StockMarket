package net.kroia.stockmarket.networking.request;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.modutilities.setting.SettingsStore;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.minecraft.compat.StockMarketWebInterface;
import net.kroia.stockmarket.minecraft.compat.WebMarketCategory;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.kroia.stockmarket.util.StockMarketPermissions;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * ARRS request used by the master-only "Mod Settings" admin screen
 * ({@code net.kroia.stockmarket.screen.ModSettingsScreen}) to read and edit the
 * server's {@code settings.json} in-game.
 * <p>
 * <b>Actions:</b>
 * <ul>
 *   <li>{@link Action#GET} — returns the current values of all editable settings groups.</li>
 *   <li>{@link Action#SET} — applies the values from the payload, sanitizes them
 *       (see {@link #sanitize}), persists them to {@code settings.json} and returns
 *       the confirmed (post-sanitize) state.</li>
 *   <li>{@link Action#APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS} — (T-179) recomputes the max order
 *       size of every market from its abundance and the SAVED {@code MAX_ORDER_VOLUME_FACTOR};
 *       the payload is ignored, {@code OutputData.message} carries the updated market count.</li>
 * </ul>
 * <p>
 * <b>Wire format:</b> the payload is the {@link SettingsStore} JSON string of
 * {@link StockMarketModSettings#getEditableGroups()} — the exact same generic
 * serialization (including the ItemStack custom parser for the CURRENCY setting)
 * that is used for the settings.json file itself. This avoids duplicating a
 * structured codec for every setting and automatically covers settings added later.
 * <p>
 * <b>Security:</b> the handler enforces ALL of these conditions server-side, for every
 * action, regardless of any client-side UI gating (SM-300):
 * <ul>
 *   <li>the sending player must have the StockMarket-admin flag (the same flag
 *       {@code /stockmarket manage} requires),</li>
 *   <li>the sending player must be online on THIS server and have vanilla operator
 *       level 2 ({@link StockMarketPermissions#FALLBACK_LEVEL}); a player connected
 *       through a slave is therefore rejected — the screen is master-only, and</li>
 *   <li>this server must be the MASTER server — only the master loads and owns
 *       settings.json; slaves keep compile-time defaults by design.</li>
 * </ul>
 */
public class ModSettingsRequest extends StockMarketGenericRequest<ModSettingsRequest.InputData, ModSettingsRequest.OutputData> {

    // ------------------------------------------------------------------
    // Validation bounds applied by sanitize(). Documented here so UI and
    // server agree on a single source of truth.
    // ------------------------------------------------------------------

    /** Minimum autosave interval in minutes (avoid save-spam every tick). */
    public static final long MIN_SAVE_INTERVAL_MINUTES = 1L;
    /** Maximum autosave interval in minutes (1 day). */
    public static final long MAX_SAVE_INTERVAL_MINUTES = 1440L;

    /** Minimum virtual orderbook array size (values below break price resolution). */
    public static final int MIN_ORDERBOOK_ARRAY_SIZE = 100;
    /** Maximum virtual orderbook array size (memory guard). */
    public static final int MAX_ORDERBOOK_ARRAY_SIZE = 1_000_000;

    /** Minimum candle time in milliseconds (1 second). */
    public static final long MIN_CANDLE_TIME_MS = 1_000L;
    /** Maximum candle time in milliseconds (1 day). */
    public static final long MAX_CANDLE_TIME_MS = 86_400_000L;

    /** Maximum per-player trade cooldown in milliseconds (1 minute); minimum is 0 = off. */
    public static final long MAX_TRADE_COOLDOWN_MS = 60_000L;

    /** Minimum max-order-volume factor (T-179): at least one item per abundance unit. */
    public static final long MIN_MAX_ORDER_VOLUME_FACTOR = 1L;

    /** Maximum net flow half-life (#89) in minutes (1 week); minimum is 0 = no fading. */
    public static final float MAX_NET_FLOW_HALF_LIFE_MINUTES = 10_080f;
    /** Maximum virtual depth recovery half-life (T-198) in minutes (1 week); minimum is 0 = memory off. */
    public static final float MAX_VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES = 10_080f;
    /** Minimum virtual depth price ceiling multiplier (T-198). */
    public static final float MIN_VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER = 2f;
    /** Maximum virtual depth price ceiling multiplier (T-198). */
    public static final float MAX_VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER = 10_000f;
    /** Minimum profit alert window (#89) in minutes. */
    public static final long MIN_PROFIT_ALERT_WINDOW_MINUTES = 1L;
    /** Maximum profit alert window (#89) in minutes (1 week). */
    public static final long MAX_PROFIT_ALERT_WINDOW_MINUTES = 10_080L;
    /** Minimum pump-and-dump cycle window (T-192) in minutes. */
    public static final long MIN_PUMP_DUMP_CYCLE_MINUTES = 1L;
    /** Maximum pump-and-dump cycle window (T-192) in minutes (1 week). */
    public static final long MAX_PUMP_DUMP_CYCLE_MINUTES = 10_080L;

    /** Minimum villager price refresh interval in minutes. */
    public static final long MIN_PRICE_REFRESH_INTERVAL_MINUTES = 1L;
    /** Maximum villager price refresh interval in minutes (1 week). */
    public static final long MAX_PRICE_REFRESH_INTERVAL_MINUTES = 10_080L;

    /** Minimum villager buy/sell margin (must be > 0; 0 would make trades free/worthless). */
    public static final float MIN_VILLAGER_MARGIN = 0.01f;
    /** Maximum villager buy/sell margin. */
    public static final float MAX_VILLAGER_MARGIN = 100.f;

    /** Minimum price-history response cap (must leave room for a useful window). */
    public static final int MIN_PRICE_HISTORY_MAX_CANDLES = 16;
    /** Maximum price-history response cap (memory / bandwidth guard). */
    public static final int MAX_PRICE_HISTORY_MAX_CANDLES = 65_536;

    /** Minimum client-side initial chart window size. */
    public static final int MIN_PRICE_HISTORY_INITIAL_LOAD = 16;
    /** Maximum client-side initial chart window size. */
    public static final int MAX_PRICE_HISTORY_INITIAL_LOAD = 8_192;

    /**
     * The two request actions.
     */
    public enum Action {
        /** Fetch the current settings state (input JSON is ignored/empty). */
        GET,
        /** Apply + persist the settings contained in the input JSON. */
        SET,
        /**
         * T-179: recompute {@code maxOrderVolume} of EVERY market from its natural abundance and the
         * currently SAVED {@code MAX_ORDER_VOLUME_FACTOR} (unsaved screen edits are not used — the
         * client says so in its confirm popup). Input JSON is ignored. On success
         * {@link OutputData#message} holds the number of updated markets. Appended (ordinal = wire format).
         */
        APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS;

        /** Wire codec: encoded as a single byte (the ordinal). */
        public static final StreamCodec<RegistryFriendlyByteBuf, Action> STREAM_CODEC =
                ByteBufCodecs.BYTE.map(b -> Action.values()[b], a -> (byte) a.ordinal())
                        .cast();
    }

    /**
     * Input payload sent from the client to the server.
     *
     * @param action       GET to fetch, SET to apply + persist
     * @param settingsJson SettingsStore JSON of the editable groups (empty string for GET)
     */
    public record InputData(Action action, String settingsJson) {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                Action.STREAM_CODEC, InputData::action,
                ByteBufCodecs.STRING_UTF8, InputData::settingsJson,
                InputData::new
        );
    }

    /**
     * Output payload returned from the server to the client.
     *
     * @param success      true if the action succeeded (for SET: values applied AND persisted)
     * @param message      short human-readable failure reason, empty on success (APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS: the updated market count)
     * @param settingsJson the CONFIRMED current server state (post-sanitize) as
     *                     SettingsStore JSON; empty string when the request was rejected
     *                     before touching the settings (no permission / not master)
     */
    public record OutputData(boolean success, String message, String settingsJson) {
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, OutputData::success,
                ByteBufCodecs.STRING_UTF8, OutputData::message,
                ByteBufCodecs.STRING_UTF8, OutputData::settingsJson,
                OutputData::new
        );
    }

    @Override
    public String getRequestTypeID() {
        return ModSettingsRequest.class.getName();
    }

    /**
     * Lang key prefix of the failure reasons in {@link OutputData#message()}: the screen shows them in the admin's
     * language. Several reasons are separated by a line break, the arguments of one by {@link #ARGUMENT}.
     */
    public static final String REASON = "gui.stockmarket.mod_settings_screen.server.";
    public static final char ARGUMENT = '\u001F';

    private static String reason(String key, Object... args) {
        StringBuilder text = new StringBuilder(REASON).append(key);
        for (Object arg : args)
            text.append(ARGUMENT).append(String.valueOf(arg).replace('\n', ' '));
        return text.toString();
    }

    private static String add(@Nullable String reasons, String reason) {
        return reasons == null ? reason : reasons + "\n" + reason;
    }

    @Override
    protected OutputData getDefaultResponse() {
        return new OutputData(false, reason("request_failed"), "");
    }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender) {
        // --- Permission check (SM-300): require BOTH the StockMarket-admin flag (the
        // same flag /stockmarket manage requires) AND vanilla operator level 2. The op
        // level can only be checked for a player online on THIS server, so a sender
        // connected through a slave fails here — the screen is master-only anyway.
        // Enforced regardless of the client-side button gating. Every action shares
        // this gate (the branches below only add the T-129 slave-trust checks).
        MinecraftServer server = UtilitiesPlatform.getServer();
        ServerPlayer player = playerSender == null || server == null ? null : server.getPlayerList().getPlayer(playerSender);
        if (player == null || !PermissionCompat.hasPermission(player, StockMarketPermissions.FALLBACK_LEVEL)
                || !playerIsAdmin(playerSender)) {
            warn("Rejected mod settings " + input.action() + " from " + getPlayerName(playerSender) + ": no permission");
            return CompletableFuture.completedFuture(new OutputData(false, reason("no_permission"), ""));
        }

        // --- Master check: only the master server loads/owns settings.json.
        // Requests are normally auto-routed to the master, but enforce it anyway
        // (defense in depth against misconfigured multi-server setups).
        if (!getServerBankManager().isMaster()) {
            warn("Rejected mod settings " + input.action() + " from " + getPlayerName(playerSender) + ": this server is not the master");
            return CompletableFuture.completedFuture(new OutputData(false, reason("not_master"), ""));
        }

        StockMarketModSettings settings = BACKEND_INSTANCES.SERVER_SETTINGS;
        if (settings == null || BACKEND_INSTANCES.DATA_MANAGER == null) {
            return CompletableFuture.completedFuture(new OutputData(false, reason("unavailable"), ""));
        }

        SettingsStore store = new SettingsStore();

        if (input.action() == Action.GET) {
            // T-129: GET returns the server's full mod-settings JSON — management
            // data that must not reach a client behind an untrusted slave. Gate it
            // as a management read (master-local + trusted slaves pass; untrusted /
            // exception fail closed with an empty settings payload).
            if (!NetworkGate.isManagementReadAllowed(slaveID, "ModSettingsRequest#GET")) {
                return CompletableFuture.completedFuture(new OutputData(false,
                        reason("untrusted_slave"), ""));
            }
            return CompletableFuture.completedFuture(
                    new OutputData(true, "", store.toJsonString(settings.getEditableGroups())));
        }

        // T-123 (untrusted slave gate): SET is mutating — a forwarded SET from
        // an untrusted slave is refused before it touches settings.json.
        // Master-local ModSettings edits (single-server, or admin on the master)
        // pass with slaveID="" and always proceed here.
        if (!NetworkGate.isMutatingCallAllowed(slaveID, "ModSettingsRequest")) {
            return CompletableFuture.completedFuture(new OutputData(false,
                    reason("untrusted_slave"),
                    store.toJsonString(settings.getEditableGroups())));
        }

        // ------------- APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS (T-179) -------------
        // Same admin + op + master + trusted-slave gates as SET (checked above). Markets only exist on
        // the master (slaves have no ServerMarketManager), so no slave propagation is needed —
        // order checks run on the master and the new limits reach clients via MarketPriceStream.
        if (input.action() == Action.APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS) {
            if (!(getServerMarketManager() instanceof ServerMarketManager marketManager)) {
                return CompletableFuture.completedFuture(new OutputData(false, reason("unavailable"),
                        store.toJsonString(settings.getEditableGroups())));
            }
            long factor = net.kroia.stockmarket.StockMarketModBackend.getMaxOrderVolumeFactor(); // saved value, >= 1
            int count = marketManager.applyDefaultMaxOrderVolumeToAllMarkets(factor);
            action(getPlayerName(playerSender) + " recomputed max order volume of " + count + " markets (factor " + factor + ")");
            return CompletableFuture.completedFuture(new OutputData(true, String.valueOf(count),
                    store.toJsonString(settings.getEditableGroups())));
        }

        // ------------------------------ SET ------------------------------
        JsonObject root;
        try {
            root = JsonParser.parseString(input.settingsJson()).getAsJsonObject();
        } catch (Exception e) {
            error("Malformed mod settings payload from " + getPlayerName(playerSender), e);
            return CompletableFuture.completedFuture(new OutputData(false, reason("malformed"),
                    store.toJsonString(settings.getEditableGroups())));
        }

        // Snapshots taken BEFORE applying: used to restore an invalid currency and
        // to detect whether the VillagerTrading group changed (slave propagation).
        ItemStack currencyBefore = settings.MARKET.CURRENCY.get();
        // SM-430: cache the old currency ID in the market manager BEFORE the new value is applied, so the
        // order cancel below (and everything until the restart) still uses the currency the locks are in.
        if (getServerMarketManager() instanceof ServerMarketManager mm) mm.getTradingCurrencyID();
        String villagerBefore = store.toJsonString(settings.VILLAGER_TRADING);
        int initialLoadBefore = settings.MARKET.getPriceHistoryInitialLoadCandles(); // T-140 client re-push
        boolean webEnabledBefore = Boolean.TRUE.equals(settings.INTEGRATIONS.WEB_INTERFACE_ENABLED.get()); // SM-347
        Integer webPortBefore = settings.INTEGRATIONS.WEB_INTERFACE_PORT.get();
        boolean investmentBefore = Boolean.TRUE.equals(settings.INVESTMENT.ENABLED.get()); // SM-433

        String applyError = null;
        try {
            // Generic apply: settings/groups missing from the payload keep their
            // current values (SettingsStore skips them).
            store.fromJson(settings.getEditableGroups(), root);
        } catch (Exception e) {
            // Partial application is possible (groups are applied in order) —
            // sanitize below and return the ACTUAL server state so the client re-syncs.
            error("Failed to apply mod settings from " + getPlayerName(playerSender), e);
            applyError = reason("apply_failed", e.getMessage());
        }

        // Clamp all numeric values into their documented bounds and restore the
        // previous currency if the new one is empty/unresolvable.
        sanitize(settings, currencyBefore);

        // SM-347: validate a new or newly enabled web interface port before saving. On rejection both web
        // settings go back to their previous values; the other settings of this SET still save.
        boolean webEnabled = Boolean.TRUE.equals(settings.INTEGRATIONS.WEB_INTERFACE_ENABLED.get());
        int webPort = settings.INTEGRATIONS.WEB_INTERFACE_PORT.get();
        if (webEnabled && (!webEnabledBefore || !java.util.Objects.equals(webPortBefore, webPort))) {
            String reason = StockMarketWebInterface.checkPort(webPort);
            if (reason != null) {
                settings.INTEGRATIONS.WEB_INTERFACE_ENABLED.set(webEnabledBefore);
                settings.INTEGRATIONS.WEB_INTERFACE_PORT.set(webPortBefore);
                applyError = add(applyError, reason("web_port_rejected", webPort, reason));
            }
        }

        // BS-378: open orders and positions that are not loaded cannot be cancelled or closed: keep both settings
        if (BACKEND_INSTANCES.DATA_MANAGER.isTradingDataBlocked()
                && (!ItemStack.isSameItemSameComponents(currencyBefore, settings.MARKET.CURRENCY.get())
                || investmentBefore != Boolean.TRUE.equals(settings.INVESTMENT.ENABLED.get()))) {
            settings.MARKET.CURRENCY.set(currencyBefore);
            settings.INVESTMENT.ENABLED.set(investmentBefore);
            applyError = reason("trading_data_blocked");
        }

        // SM-430: the currency is restart-required, but open orders locked their money in the OLD currency's
        // bank. Cancel and refund every open player order now (old currency still cached), not after the restart.
        // The settings are already applied and sanitized here, so a rejected/invalid currency is not a change.
        if (!ItemStack.isSameItemSameComponents(currencyBefore, settings.MARKET.CURRENCY.get())
                && getServerMarketManager() instanceof ServerMarketManager mm) {
            mm.cancelAllPlayerOrders(); // logs the count
            // SM-433: positions are valued in the old currency: close them all and pay the accounts back now.
            if (BACKEND_INSTANCES.INVESTMENT_MANAGER != null)
                BACKEND_INSTANCES.INVESTMENT_MANAGER.closeAllAccounts("currency change");
        }
        // SM-433: feature switched off: close every position at the last price, pay every account back.
        else if (investmentBefore && !Boolean.TRUE.equals(settings.INVESTMENT.ENABLED.get())
                && BACKEND_INSTANCES.INVESTMENT_MANAGER != null) {
            BACKEND_INSTANCES.INVESTMENT_MANAGER.closeAllAccounts("feature off");
        }

        // Persist ONLY settings.json (targeted save — no full market/plugin NBT save).
        boolean saved = BACKEND_INSTANCES.DATA_MANAGER.saveSettingsToFile(UtilitiesPlatform.getServer());
        if (!saved && applyError == null) {
            applyError = reason("not_written");
        }

        // --- Per-group slave propagation decision ---
        // * VillagerTrading: slaves render villager prices from the price table the
        //   master broadcasts. Recompute + broadcast immediately (same path as the
        //   periodic refresh in VillagerTradeManager.tickMaster()) so slaves pick
        //   up ENABLED/margin changes without waiting for the next interval.
        //   REPLACE_EMERALDS_FOR_UNLISTED (T-167) rides inside the table as
        //   replaceEmeraldsForUnlisted (slaves rewrite their own villagers and
        //   never read settings.json); the emerald price is the emerald's entry
        //   in the table's price map. Toggling it bumps the table version, so
        //   every server re-evaluates (converts or restores) its villagers on
        //   the next interaction — no extra propagation needed.
        //   USE_PRESET_PRICES_FOR_VILLAGERS (T-243) is handled the same way: it
        //   rides inside the table as usePresetPrices, together with the preset
        //   default prices the master resolved (presetPricesRawByItemIdShort) —
        //   slaves have no preset files of their own. The immediate
        //   recompute + broadcast below covers it; no extra propagation needed.
        // * Utilities (autosave, logging) and ServerMarket (orderbook size, currency,
        //   candle time) are consumed ONLY on the master (slaves have no DataManager,
        //   no ServerMarketManager and no master-side logger settings) — no
        //   propagation needed.
        // * ServerMarket.PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE (T-137):
        //   server-authoritative response cap. Consumed only inside
        //   MarketPriceHistoryRequest.handleOnMasterServer, which always runs on
        //   the master (slave requests are auto-routed). No slave-broadcast is
        //   required — the value is authoritative simply because only the master
        //   reads it. No client-side value is ever trusted.
        // * ServerMarket.PRICE_HISTORY_INITIAL_LOAD_CANDLES (T-137 / T-140):
        //   client-side initial chart window size. Slaves never read it. Clients get
        //   the master's value at join through ServerTimeRequest (routed to the
        //   master, also from a slave). When a SET changes it, the master pushes the
        //   new value to every online player via ClientSettingsSyncPacket (own players
        //   + relay to every slave, which forwards it to its players) — see below.
        // * ServerMarket.TRADING_HOURS_USE_REAL_TIME (T-158): trading hours are
        //   evaluated only on the master (ServerMarketManager.update reads the
        //   setting live every tick). Slaves/clients receive the resulting market
        //   state + clock via the market price stream — no propagation needed.
        // * ServerMarket.CANDLE_USE_GAME_TIME (T-218): restart-required, read once by the master's
        //   ServerMarketManager (candle rotation + history aggregation). Slaves never rotate or
        //   serve candles; their players get the flag from the master via ServerTimeRequest on
        //   join — no propagation needed.
        // * ServerMarket.TRADE_COOLDOWN_MS (T-166): read live only in the master-side
        //   order handlers (CreateOrderRequest / PlaceInterMarketOrderRequest
        //   .handleOnMasterServer); slave players' orders are routed to the master,
        //   so the master's value applies everywhere — no propagation needed.
        //   Clients learn the value through MarketPriceStream.TradingStatus (T-179, <= ~100 ms).
        // * ServerMarket.MAX_ORDER_VOLUME_FACTOR (T-179): read only on the master when a
        //   max order size is derived (new markets/presets, saves without a value, the
        //   APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS action). Markets/presets live only on the
        //   master — no propagation needed. Changing it does NOT touch existing markets.
        // * ServerMarket.NET_FLOW_HALF_LIFE_MINUTES (#89, default 360 since T-208): read live every
        //   tick in ServerMarket.update() on the master; markets only live there — no propagation
        //   needed. The one-shot 10 -> 360 change of older settings.json files is part of save-data
        //   step 1 (StockMarketDataMigration, SM-325).
        // * ServerMarket.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES / VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER
        //   (T-198): read live by the master's VirtualOrderbook (every tick / window move / depth
        //   read); markets only live on the master — no propagation needed.
        // * ServerMarket.PROFIT_ALERT_THRESHOLD / PROFIT_ALERT_WINDOW_MINUTES (#89): read live when
        //   a player order completes, which only happens on the master — no propagation needed.
        //   (Admins online on a slave are not alerted; see ProfitAlerts.)
        // * ServerMarket.PUMP_DUMP_ENABLED / PUMP_DUMP_PRICE_MOVE_PERCENT / PUMP_DUMP_CYCLE_MINUTES /
        //   PUMP_DUMP_CYCLE_PROFIT (T-192): read live by PumpDumpDetector when a player order finishes,
        //   which only happens on the master — no propagation needed.
        // * Utilities.ALERTS_DEFAULT_ON (T-192): read live by TradeAlerts when an alert is sent; alerts
        //   are only raised and sent on the master — no propagation needed. The per-admin toggle
        //   (/stockmarket alerts on|off) is stored in the master's StockMarket user data.
        // * Integrations (T-217): slaves never load settings.json and keep the defaults, so every
        //   Integrations gate is decided on the master. No propagation needed for any of them:
        //   - PLACEHOLDERS_ENABLED: checked once at server start (restart-required). Off on the
        //     master = no placeholder values; slaves keep polling PlaceholderSnapshotRequest and get
        //     empty values. A slave's own value is never read.
        //   - SYNC_ADMIN_FLAG_WITH_PERMISSION (moved from Utilities): the master's LuckPerms listener
        //     is registered at server start only while it is on (restart-required); op/deop and the
        //     master-side check of forwarded slave changes read it live (AsyncMarketManager
        //     SyncAdminFlagFromPermission). Slaves always listen and forward when trusted. Turning it
        //     on here may trigger the one-time LuckPerms migration (below).
        //   - COMPUTERCRAFT_ENABLED (Market Interface block): read live on every Lua call by the server HOSTING the
        //     block. A slave keeps the default (on), so the toggle only switches off blocks on the master / a single
        //     server; on a slave the master still enforces every order rule. Not propagated (decision SM-375).
        //   - DISCORD_ENABLED: read live on every post (StockMarketDiscord); only the master posts
        //     (slaves never register the feed), so a slave's value is never read.
        //   - WEB_INTERFACE_ENABLED / WEB_INTERFACE_PORT (SM-347): applied right below on the master
        //     (StockMarketWebInterface.apply). Slaves keep the defaults and apply() refuses to start there
        //     (not the master), so no propagation needed.
        //   - WEB_INTERFACE_DOWNLOAD_TEXTURES (SM-363, on by default since SM-404): read by the same apply() (starts
        //     the client jar download on a dedicated master); slaves never run the web interface, so no
        //     propagation needed.
        //   - WEB_INTERFACE_CATEGORY_ORDER (SM-407): read on every /api/markets request of the master's web
        //     interface; slaves never run it, so no propagation needed.
        // * Investment (SM-433): ENABLED, LEVERAGE_LIST, MARGIN_CALL_LOSS_PERCENT, LIQUIDATION_LOSS_PERCENT are read
        //   live by the master's InvestmentManager (requests and engine step). Slaves forward every investment
        //   request to the master and never read them — no propagation needed. Turning ENABLED off (or a currency
        //   change) closes every account above.
        //   MAX_OPEN_INTEREST_FACTOR (SM-436) is read live by the master's InvestmentManager when an opening order is
        //   placed; not restart-required, no propagation needed. The per-market overrides (investment allowed,
        //   leverages, max open interest) live in the master's market data and are edited through
        //   InvestmentSettingsRequest, which follows the same rules (master only, read live, not propagated; clients
        //   learn the effective rules from InvestmentSnapshot.markets).
        StockMarketWebInterface.apply(BACKEND_INSTANCES);
        if (Boolean.TRUE.equals(settings.INTEGRATIONS.WEB_INTERFACE_ENABLED.get()) && StockMarketWebInterface.getRunningPort() == -1) {
            applyError = add(applyError, reason("web_not_started"));
        }
        String villagerAfter = store.toJsonString(settings.VILLAGER_TRADING);
        if (!villagerAfter.equals(villagerBefore) && BACKEND_INSTANCES.VILLAGER_TRADE_MANAGER != null) {
            BACKEND_INSTANCES.VILLAGER_TRADE_MANAGER.recomputeTable();
            BACKEND_INSTANCES.VILLAGER_TRADE_MANAGER.broadcastTable();
            info("VillagerTrading settings changed — price table recomputed and broadcast to slaves");
        }

        // T-140: re-push the initial chart window to every online player (master + slaves).
        if (net.kroia.stockmarket.networking.packet.ClientSettingsSyncPacket.broadcastIfChanged(
                initialLoadBefore, settings.MARKET.getPriceHistoryInitialLoadCandles()))
            info("Initial chart window changed — pushed to all online players");

        // Notify other online admins about the change.
        broadcastToAdmins(playerSender, Component.translatable("message.stockmarket.admin_broadcast.mod_settings_updated", getPlayerName(playerSender)));
        if (saved) action(getPlayerName(playerSender) + " updated mod settings");
        else warn("Mod settings updated by " + getPlayerName(playerSender) + " (PERSIST FAILED)");

        boolean success = saved && applyError == null;
        net.kroia.stockmarket.util.AdminFlagSync.migrateIfNeeded(); // setting may have just been turned on
        return CompletableFuture.completedFuture(new OutputData(success,
                applyError == null ? "" : applyError,
                store.toJsonString(settings.getEditableGroups())));
    }

    /**
     * Clamps all numeric settings into their documented bounds and restores the
     * previous currency item if the (newly applied) currency is empty or null.
     * <p>
     * Bounds (see the constants above):
     * <ul>
     *   <li>{@code Utilities.SAVE_INTERVAL_MINUTES} ∈ [1, 1440]</li>
     *   <li>{@code ServerMarket.VIRTUAL_ORDERBOOK_DEFAULT_ARRAY_SIZE} ∈ [100, 1,000,000]</li>
     *   <li>{@code ServerMarket.CANDLE_TIME} ∈ [1,000 ms, 86,400,000 ms]</li>
     *   <li>{@code ServerMarket.CURRENCY}: must be a non-empty ItemStack, else previous value</li>
     *   <li>{@code ServerMarket.PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE} ∈ [16, 65,536]</li>
     *   <li>{@code ServerMarket.PRICE_HISTORY_INITIAL_LOAD_CANDLES} ∈ [16, 8,192]</li>
     *   <li>{@code ServerMarket.TRADE_COOLDOWN_MS} ∈ [0, 60,000 ms]</li>
     *   <li>{@code ServerMarket.MAX_ORDER_VOLUME_FACTOR} &ge; 1</li>
     *   <li>{@code ServerMarket.NET_FLOW_HALF_LIFE_MINUTES} ∈ [0, 10,080]; NaN = default</li>
     *   <li>{@code ServerMarket.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES} ∈ [0, 10,080]; NaN = default</li>
     *   <li>{@code ServerMarket.VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER} ∈ [2, 10,000]; NaN = default</li>
     *   <li>{@code ServerMarket.PROFIT_ALERT_THRESHOLD} &ge; 0; NaN/Infinite = default</li>
     *   <li>{@code ServerMarket.PROFIT_ALERT_WINDOW_MINUTES} ∈ [1, 10,080]</li>
     *   <li>{@code ServerMarket.PUMP_DUMP_PRICE_MOVE_PERCENT} &ge; 0; NaN/Infinite = default</li>
     *   <li>{@code ServerMarket.PUMP_DUMP_CYCLE_MINUTES} ∈ [1, 10,080]</li>
     *   <li>{@code ServerMarket.PUMP_DUMP_CYCLE_PROFIT} &ge; 0; NaN/Infinite = default</li>
     *   <li>{@code VillagerTrading.PRICE_REFRESH_INTERVAL_MINUTES} ∈ [1, 10,080]</li>
     *   <li>{@code VillagerTrading.VILLAGER_BUY_MARGIN / VILLAGER_SELL_MARGIN} ∈ [0.01, 100];
     *       NaN/Infinite values fall back to the setting's default</li>
     *   <li>{@code Integrations.WEB_INTERFACE_PORT}: null = default (range and conflicts are checked in the SET
     *       path by {@code StockMarketWebInterface.checkPort})</li>
     *   <li>{@code Integrations.WEB_INTERFACE_CATEGORY_ORDER}: normalized to every category ID once
     *       ({@code WebMarketCategory.parseOrder}); null = default order</li>
     *   <li>{@code Investment.LEVERAGE_LIST}: whole numbers 1..100, sorted, no duplicates; empty = "1"</li>
     *   <li>{@code Investment.LIQUIDATION_LOSS_PERCENT} ∈ [10, 100]; {@code MARGIN_CALL_LOSS_PERCENT} ∈ [1, liquidation - 1]</li>
     *   <li>{@code Investment.MAX_OPEN_INTEREST_FACTOR} &ge; 0 (0 = unlimited); null = default</li>
     * </ul>
     * Static and side-effect free apart from the settings object itself, so the
     * in-game test suite can verify the bounds without a running request.
     *
     * @param settings         the live (or test) settings object to sanitize
     * @param previousCurrency the currency value before the edit, restored when the
     *                         new currency is empty; may be null
     */
    public static void sanitize(StockMarketModSettings settings, @Nullable ItemStack previousCurrency) {
        // Utilities
        settings.UTILITIES.SAVE_INTERVAL_MINUTES.set(
                clamp(settings.UTILITIES.SAVE_INTERVAL_MINUTES.get(), MIN_SAVE_INTERVAL_MINUTES, MAX_SAVE_INTERVAL_MINUTES));

        // ServerMarket
        settings.MARKET.VIRTUAL_ORDERBOOK_DEFAULT_ARRAY_SIZE.set(
                Math.max(MIN_ORDERBOOK_ARRAY_SIZE, Math.min(MAX_ORDERBOOK_ARRAY_SIZE,
                        settings.MARKET.VIRTUAL_ORDERBOOK_DEFAULT_ARRAY_SIZE.get())));
        settings.MARKET.CANDLE_TIME.set(
                clamp(settings.MARKET.CANDLE_TIME.get(), MIN_CANDLE_TIME_MS, MAX_CANDLE_TIME_MS));
        // Price-history caps: server-authoritative response cap + client-side
        // initial window size. See MarketPriceHistoryRequest for the consumer.
        settings.MARKET.PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE.set(
                clampInt(settings.MARKET.PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE.get(),
                        MIN_PRICE_HISTORY_MAX_CANDLES, MAX_PRICE_HISTORY_MAX_CANDLES,
                        settings.MARKET.PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE.getDefaultValue()));
        settings.MARKET.PRICE_HISTORY_INITIAL_LOAD_CANDLES.set(
                clampInt(settings.MARKET.PRICE_HISTORY_INITIAL_LOAD_CANDLES.get(),
                        MIN_PRICE_HISTORY_INITIAL_LOAD, MAX_PRICE_HISTORY_INITIAL_LOAD,
                        settings.MARKET.PRICE_HISTORY_INITIAL_LOAD_CANDLES.getDefaultValue()));
        settings.MARKET.TRADE_COOLDOWN_MS.set(
                clamp(settings.MARKET.TRADE_COOLDOWN_MS.get(), 0L, MAX_TRADE_COOLDOWN_MS));
        settings.MARKET.MAX_ORDER_VOLUME_FACTOR.set(
                clamp(settings.MARKET.MAX_ORDER_VOLUME_FACTOR.get(), MIN_MAX_ORDER_VOLUME_FACTOR, Long.MAX_VALUE));
        settings.MARKET.NET_FLOW_HALF_LIFE_MINUTES.set(clampFloat(settings.MARKET.NET_FLOW_HALF_LIFE_MINUTES.get(),
                0f, MAX_NET_FLOW_HALF_LIFE_MINUTES, settings.MARKET.NET_FLOW_HALF_LIFE_MINUTES.getDefaultValue()));
        settings.MARKET.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.set(clampFloat(settings.MARKET.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.get(),
                0f, MAX_VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES, settings.MARKET.VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES.getDefaultValue()));
        settings.MARKET.VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER.set(clampFloat(settings.MARKET.VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER.get(),
                MIN_VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER, MAX_VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER, settings.MARKET.VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER.getDefaultValue()));
        settings.MARKET.PROFIT_ALERT_THRESHOLD.set(clampFloat(settings.MARKET.PROFIT_ALERT_THRESHOLD.get(),
                0f, Float.MAX_VALUE, settings.MARKET.PROFIT_ALERT_THRESHOLD.getDefaultValue()));
        settings.MARKET.PROFIT_ALERT_WINDOW_MINUTES.set(clamp(settings.MARKET.PROFIT_ALERT_WINDOW_MINUTES.get(),
                MIN_PROFIT_ALERT_WINDOW_MINUTES, MAX_PROFIT_ALERT_WINDOW_MINUTES));
        settings.MARKET.PUMP_DUMP_PRICE_MOVE_PERCENT.set(clampFloat(settings.MARKET.PUMP_DUMP_PRICE_MOVE_PERCENT.get(),
                0f, Float.MAX_VALUE, settings.MARKET.PUMP_DUMP_PRICE_MOVE_PERCENT.getDefaultValue()));
        settings.MARKET.PUMP_DUMP_CYCLE_MINUTES.set(clamp(settings.MARKET.PUMP_DUMP_CYCLE_MINUTES.get(),
                MIN_PUMP_DUMP_CYCLE_MINUTES, MAX_PUMP_DUMP_CYCLE_MINUTES));
        settings.MARKET.PUMP_DUMP_CYCLE_PROFIT.set(clampFloat(settings.MARKET.PUMP_DUMP_CYCLE_PROFIT.get(),
                0f, Float.MAX_VALUE, settings.MARKET.PUMP_DUMP_CYCLE_PROFIT.getDefaultValue()));
        ItemStack currency = settings.MARKET.CURRENCY.get();
        if (currency == null || currency.isEmpty()) {
            // Never allow an empty trading currency — keep the previous one.
            settings.MARKET.CURRENCY.set(previousCurrency != null ? previousCurrency
                    : settings.MARKET.CURRENCY.getDefaultValue());
        }

        // VillagerTrading
        settings.VILLAGER_TRADING.PRICE_REFRESH_INTERVAL_MINUTES.set(
                clamp(settings.VILLAGER_TRADING.PRICE_REFRESH_INTERVAL_MINUTES.get(),
                        MIN_PRICE_REFRESH_INTERVAL_MINUTES, MAX_PRICE_REFRESH_INTERVAL_MINUTES));
        settings.VILLAGER_TRADING.VILLAGER_BUY_MARGIN.set(
                clampMargin(settings.VILLAGER_TRADING.VILLAGER_BUY_MARGIN.get(),
                        settings.VILLAGER_TRADING.VILLAGER_BUY_MARGIN.getDefaultValue()));
        settings.VILLAGER_TRADING.VILLAGER_SELL_MARGIN.set(
                clampMargin(settings.VILLAGER_TRADING.VILLAGER_SELL_MARGIN.get(),
                        settings.VILLAGER_TRADING.VILLAGER_SELL_MARGIN.getDefaultValue()));

        // Integrations
        if (settings.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get() == null)
            settings.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        if (settings.INTEGRATIONS.WEB_INTERFACE_PORT.get() == null)
            settings.INTEGRATIONS.WEB_INTERFACE_PORT.set(settings.INTEGRATIONS.WEB_INTERFACE_PORT.getDefaultValue());
        if (settings.INTEGRATIONS.WEB_INTERFACE_ENABLED.get() == null)
            settings.INTEGRATIONS.WEB_INTERFACE_ENABLED.set(false);
        if (settings.INTEGRATIONS.WEB_INTERFACE_DOWNLOAD_TEXTURES.get() == null)
            settings.INTEGRATIONS.WEB_INTERFACE_DOWNLOAD_TEXTURES.set(settings.INTEGRATIONS.WEB_INTERFACE_DOWNLOAD_TEXTURES.getDefaultValue());
        settings.INTEGRATIONS.WEB_INTERFACE_CATEGORY_ORDER.set(WebMarketCategory.toSetting(
                WebMarketCategory.parseOrder(settings.INTEGRATIONS.WEB_INTERFACE_CATEGORY_ORDER.get())));

        // Investment (SM-433)
        if (settings.INVESTMENT.ENABLED.get() == null)
            settings.INVESTMENT.ENABLED.set(true);
        int[] leverages = settings.INVESTMENT.getLeverages();
        settings.INVESTMENT.LEVERAGE_LIST.set(java.util.Arrays.stream(leverages)
                .mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining(",")));
        float liquidation = clampFloat(settings.INVESTMENT.LIQUIDATION_LOSS_PERCENT.get(), 10f, 100f,
                settings.INVESTMENT.LIQUIDATION_LOSS_PERCENT.getDefaultValue());
        settings.INVESTMENT.LIQUIDATION_LOSS_PERCENT.set(liquidation);
        settings.INVESTMENT.MARGIN_CALL_LOSS_PERCENT.set(clampFloat(settings.INVESTMENT.MARGIN_CALL_LOSS_PERCENT.get(),
                1f, liquidation - 1f, Math.min(settings.INVESTMENT.MARGIN_CALL_LOSS_PERCENT.getDefaultValue(), liquidation - 1f)));
        Long oiFactor = settings.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.get(); // SM-436
        settings.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(oiFactor == null ? settings.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.getDefaultValue()
                : Math.max(0L, oiFactor));
    }

    /** Clamps a Float setting value into [min, max]; null, NaN and Infinite fall back to {@code fallback}. */
    private static float clampFloat(@Nullable Float value, float min, float max, float fallback) {
        if (value == null || value.isNaN() || value.isInfinite()) return fallback;
        return Math.max(min, Math.min(max, value));
    }

    /** Clamps a Long setting value into [min, max]; null falls back to min. */
    private static long clamp(@Nullable Long value, long min, long max) {
        if (value == null) return min;
        return Math.max(min, Math.min(max, value));
    }

    /**
     * Clamps an Integer setting value into {@code [min, max]}; {@code null} falls
     * back to the provided default value (which itself is clamped for safety).
     *
     * @param value        the value to clamp
     * @param min          lower bound inclusive
     * @param max          upper bound inclusive
     * @param defaultValue fallback when {@code value} is {@code null}
     * @return the clamped value
     */
    private static int clampInt(@Nullable Integer value, int min, int max, int defaultValue) {
        int base = (value != null) ? value : defaultValue;
        return Math.max(min, Math.min(max, base));
    }

    /** Clamps a margin into [{@link #MIN_VILLAGER_MARGIN}, {@link #MAX_VILLAGER_MARGIN}]; NaN/Infinite/null → default. */
    private static float clampMargin(@Nullable Float value, float defaultValue) {
        if (value == null || value.isNaN() || value.isInfinite()) return defaultValue;
        return Math.max(MIN_VILLAGER_MARGIN, Math.min(MAX_VILLAGER_MARGIN, value));
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) {
        InputData.STREAM_CODEC.encode(buf, input);
    }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, OutputData output) {
        OutputData.STREAM_CODEC.encode(buf, output);
    }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) {
        return InputData.STREAM_CODEC.decode(buf);
    }

    @Override
    public OutputData decodeOutput(RegistryFriendlyByteBuf buf) {
        return OutputData.STREAM_CODEC.decode(buf);
    }
}
