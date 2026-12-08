package net.kroia.stockmarket;

import net.kroia.modutilities.PermissionCompat;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.modutilities.setting.ModSettings;
import net.kroia.modutilities.setting.Setting;
import net.kroia.modutilities.setting.SettingsGroup;
import net.kroia.modutilities.setting.parser.ItemStackJsonParser;
import net.kroia.stockmarket.minecraft.compat.WebMarketCategory;
import net.kroia.stockmarket.util.ClientSettings;
import net.kroia.stockmarket.util.SlaveTrustCache;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * All server-side settings of the StockMarket mod, persisted to
 * {@code world/data/StockMarket/settings.json}. The file is loaded once at startup
 * on the MASTER server only; slave servers keep the compile-time defaults.
 * <p>
 * Admins can edit these settings in-game via the "Mod Settings" screen
 * ({@code net.kroia.stockmarket.screen.ModSettingsScreen}, reachable from the
 * ManagementScreen on the master server).
 * <p>
 * <b>DEVELOPER NOTE — when adding a new setting:</b>
 * <ol>
 *   <li>You MUST also add a matching editing field to the Mod Settings screen
 *       ({@code ModSettingsScreen}). The screen builds its fields generically from
 *       {@link #getEditableGroups()}, so a setting in a registered group with a
 *       supported type (Boolean/Integer/Long/Float/ItemStack) appears automatically —
 *       but you still must add its label/tooltip lang keys and verify the field works.</li>
 *   <li>If the new setting is only read ONCE at startup (cached for the server
 *       lifetime), mark the field as restart-required in
 *       {@code ModSettingsScreen.RESTART_REQUIRED_SETTINGS}.</li>
 *   <li>Consider whether the value must be propagated to slave servers after a
 *       change (see the per-group propagation decision in
 *       {@code ModSettingsRequest.handleOnMasterServer}).</li>
 * </ol>
 */
public class StockMarketModSettings extends ModSettings {

    private static StockMarketModBackend.ServerInstances BACKEND_INSTANCES;
    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        BACKEND_INSTANCES = backend;
    }

    public final Utilities UTILITIES = createGroup(new Utilities());
    public final Market MARKET = createGroup(new Market());
    public final VillagerTrading VILLAGER_TRADING = createGroup(new VillagerTrading());
    public final Integrations INTEGRATIONS = createGroup(new Integrations());
    public final Investment INVESTMENT = createGroup(new Investment());
    //public final Networking NETWORKING = createGroup(new Networking());

    public StockMarketModSettings() {
        super("StockMarketModSettings");
    }

    public static void init()
    {
      //  ServerMarket.init();
    }

    public static final class Utilities extends SettingsGroup
    {
        public final Setting<Long> SAVE_INTERVAL_MINUTES = registerSetting("SAVE_INTERVAL_MINUTES",5L, Long.class); // 5 minutes
        public final Setting<Boolean> LOGGING_ENABLE_INFO = registerSetting("LOGGING_ENABLE_INFO",true, Boolean.class);
        public final Setting<Boolean> LOGGING_ENABLE_WARNING = registerSetting("LOGGING_ENABLE_WARNING",true, Boolean.class);
        public final Setting<Boolean> LOGGING_ENABLE_ERROR = registerSetting("LOGGING_ENABLE_ERROR",true, Boolean.class);
        public final Setting<Boolean> LOGGING_ENABLE_DEBUG = registerSetting("LOGGING_ENABLE_DEBUG",false, Boolean.class);
        /**
         * T-192: default of the per-admin alert chat toggle ({@code /stockmarket alerts on|off}) for admins
         * that never used the command. Alerts are always written to the server log (and the Discord feed);
         * this only decides whether an admin gets the chat message. Mirrors BankSystem's
         * {@code Utilities.ALERTS_DEFAULT_ON}.
         * <p>
         * Read live on every alert — no restart required. Slave-propagation: NOT needed (alerts are raised
         * and sent on the master only).
         */
        public final Setting<Boolean> ALERTS_DEFAULT_ON = registerSetting("ALERTS_DEFAULT_ON", true, Boolean.class);
        // SYNC_ADMIN_FLAG_WITH_PERMISSION moved to Integrations (T-217, converted by StockMarketDataMigration).
       // public final Setting<Integer> ADMIN_PERMISSION_LEVEL = registerSetting("ADMIN_PERMISSION_LEVEL",2, Integer.class);

        public Utilities() { super("Utilities"); }

        /*public boolean playerIsAdmin(ServerPlayer player)
        {
            return PermissionCompat.hasPermission(player, ADMIN_PERMISSION_LEVEL.get());
        }*/
    }
    public static final class Player extends SettingsGroup
    {
        public final Setting<Float> STARTING_BALANCE = registerSetting("STARTING_BALANCE", 0.f, Float.class); // Starting balance for new players

        public Player() { super("Player"); }
    }


    public static final class Market extends SettingsGroup
    {
        public final Setting<Integer> VIRTUAL_ORDERBOOK_DEFAULT_ARRAY_SIZE = registerSetting("VIRTUAL_ORDERBOOK_DEFAULT_ARRAY_SIZE", 1000, Integer.class); // Starting balance for new players
        public final Setting<ItemStack> CURRENCY = registerSetting("CURRENCY", BankSystemItems.MONEY.get().getDefaultInstance(), ItemStack.class, new ItemStackJsonParser()); // Starting balance for new players
        public final Setting<Long> CANDLE_TIME = registerSetting("CANDLE_TIME", 60000L, Long.class); // Time interval of candle sticks in ms, real-time mode only

        /**
         * T-218: candle timebase. {@code false} (default) = one stored candle per
         * {@link #CANDLE_TIME} of wall-clock time. {@code true} = one stored candle per in-game
         * hour (1000 ticks) of the master overworld, rotating every 1000 ticks when the daylight
         * cycle is frozen; charts then offer 1h / 4h / 1D / 1W game buckets. Independent of
         * {@link #TRADING_HOURS_USE_REAL_TIME}. Both timestamps are stored on every candle, so
         * switching keeps all history.
         * <p>
         * Restart-required: read once by {@code ServerMarketManager.isCandleUseGameTime()} and
         * sent to clients on join (ServerTimeRequest).
         * <p>
         * Slave-propagation: NOT needed. Only the master rotates and serves candles; slave
         * players receive the flag from the master through ServerTimeRequest.
         */
        public final Setting<Boolean> CANDLE_USE_GAME_TIME = registerSetting("CANDLE_USE_GAME_TIME", false, Boolean.class);

        /**
         * Server-side hard cap on the number of candles returned by a single
         * {@code MarketPriceHistoryRequest} response when the client sends
         * {@code maxCandles = 0}. The master truncates the OLDEST side of the
         * aggregated result to this cap so the client can page for more.
         * <p>
         * Default matches {@code MarketPriceHistoryRequest.MAX_CANDLES_PER_RESPONSE_DEFAULT}.
         * The constant is kept as a fallback for the (early startup / test) case
         * where {@code BACKEND_INSTANCES.SERVER_SETTINGS} is not yet available.
         * <p>
         * Read live on every request — no restart required.
         * <p>
         * Server-authoritative: the value is only consumed inside
         * {@code MarketPriceHistoryRequest.handleOnMasterServer}, which always
         * runs on the master. Slaves never read it, so no explicit slave-broadcast
         * is required after a SET.
         */
        public final Setting<Integer> PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE = registerSetting("PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE", 4096, Integer.class);

        /**
         * Client-side initial window size (in candles) used when a chart first
         * opens for a market. Consumed by the client's chart / cache code
         * (see T-135). Not consulted server-side.
         * <p>
         * Read live on every chart open — no restart required.
         * <p>
         * Slave-propagation: slaves never read it (they don't render charts). Clients
         * get the master's value at join through {@code ServerTimeRequest} (routed to the
         * master, also from a slave) and, after an admin change, through
         * {@code ClientSettingsSyncPacket} (master players + relay to every slave's
         * players) — T-140. Without a synced value the client uses the setting of a
         * server in its own JVM (single-player) or 512.
         */
        public final Setting<Integer> PRICE_HISTORY_INITIAL_LOAD_CANDLES = registerSetting("PRICE_HISTORY_INITIAL_LOAD_CANDLES", 512, Integer.class);

        /**
         * Clock source for the per-market trading hours (T-158). {@code false} = in-game
         * overworld time (tick 0 = 06:00), {@code true} = the master server's local real time.
         * <p>
         * Read live every tick in {@code ServerMarketManager.update()} — no restart required.
         * Switching the source may flip a market's scheduled state; that counts as a scheduled
         * transition and clears any manual open/close override.
         * <p>
         * Slave-propagation: NOT needed. Trading hours are evaluated only on the master; clients
         * and slaves receive the resulting state and clock via the market price stream.
         */
        public final Setting<Boolean> TRADING_HOURS_USE_REAL_TIME = registerSetting("TRADING_HOURS_USE_REAL_TIME", false, Boolean.class);

        /**
         * Global per-player trade cooldown in ms (T-166, anti-autoclicker). After an ACCEPTED player
         * order, further orders of the same player are rejected until the cooldown has elapsed
         * (rejected orders do not restart it). Shared across all markets and both order paths
         * (normal and inter-market orders). Bots are not affected. 0 = off.
         * <p>
         * Read live on every order — no restart required.
         * <p>
         * Slave-propagation: NOT needed. Orders from slave players are routed to the master,
         * which is the only server that reads this value.
         */
        public final Setting<Long> TRADE_COOLDOWN_MS = registerSetting("TRADE_COOLDOWN_MS", 500L, Long.class);

        /**
         * Factor of the default max order size (T-179): a market's derived default is
         * {@code max(factor, round(factor * naturalAbundance))} real items
         * (see {@code MarketSettings.defaultMaxOrderVolume}). Clamped to &ge; 1.
         * <p>
         * Used whenever a default is DERIVED: new markets, new/default presets, preset files and
         * market saves without an explicit value, and the Mod Settings "Apply to all markets"
         * action. Existing markets and presets keep their explicit values until that action runs.
         * Read live — no restart required.
         * <p>
         * Slave-propagation: NOT needed. Markets and presets only live on the master.
         */
        public final Setting<Long> MAX_ORDER_VOLUME_FACTOR = registerSetting("MAX_ORDER_VOLUME_FACTOR", 64L, Long.class);

        /**
         * #89: half-life in minutes of the faded net player flow ({@code ServerMarket.fadedNetPlayerItemFlow}),
         * the flow value the price plugins (VolatilityPlugin equilibrium) read. The real net flow is not
         * affected. 0 = no fading (the faded value then equals the real flow).
         * <p>
         * Default 360 min (6 h, T-208; was 10 min): a one-off burst is at 50% after 6 h, so a player's
         * trade keeps its (bounded, see VolatilityPlugin {@code permanentImpact}) effect on the
         * equilibrium for hours instead of snapping back within minutes; steady demand still counts: a
         * constant net rate R holds the faded flow at R x 519 min (half-life / ln 2). Worlds that still
         * hold the old default 10 are moved to 360 once by save-data step 1 ({@code StockMarketDataMigration}, SM-325).
         * <p>
         * Read live every tick (decay in {@code ServerMarket.update()}) — no restart required.
         * <p>
         * Slave-propagation: NOT needed. Markets only live on the master.
         */
        public final Setting<Float> NET_FLOW_HALF_LIFE_MINUTES = registerSetting("NET_FLOW_HALF_LIFE_MINUTES", 360f, Float.class);

        /**
         * T-198: recovery half-life in minutes of the virtual depth memory. Virtual (default) volume
         * consumed outside the hi-res array window stays thin and recovers toward the full default:
         * the missing fraction halves every half-life. 0 = memory off (depth outside the window is
         * always the full default, the pre-T-198 behaviour).
         * <p>
         * Read live (every tick and on every window move) — no restart required.
         * <p>
         * Slave-propagation: NOT needed. Markets only live on the master.
         */
        public final Setting<Float> VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES = registerSetting("VIRTUAL_DEPTH_RECOVERY_HALF_LIFE_MINUTES", 30f, Float.class);

        /**
         * T-198: price ceiling of the virtual depth: no default ask volume exists above
         * {@code multiplier x current price}. This ends an order walk through the ask side (it
         * replaces the former walk level limit); the remainder of a market buy is canceled there.
         * <p>
         * Read live — no restart required. Slave-propagation: NOT needed (master only).
         */
        public final Setting<Float> VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER = registerSetting("VIRTUAL_DEPTH_MAX_PRICE_MULTIPLIER", 100f, Float.class);

        /**
         * #89: realized trading profit (real money, sum over all markets) a single player may make within
         * {@link #PROFIT_ALERT_WINDOW_MINUTES} before online admins get a chat alert and the event is
         * written to the server log. "Realized" = net money of the player's completed/cancelled orders
         * (sell proceeds minus buy costs) in the window. 0 = off.
         * <p>
         * Read live on every completed order — no restart required.
         * <p>
         * Slave-propagation: NOT needed. Orders settle only on the master.
         */
        public final Setting<Float> PROFIT_ALERT_THRESHOLD = registerSetting("PROFIT_ALERT_THRESHOLD", 1_000_000f, Float.class);

        /**
         * #89: length of the window (minutes) for {@link #PROFIT_ALERT_THRESHOLD}. Fixed windows per
         * player; a window starts with the player's first completed order after the previous one ended.
         * <p>
         * Read live — no restart required. Slave-propagation: NOT needed (master only).
         */
        public final Setting<Long> PROFIT_ALERT_WINDOW_MINUTES = registerSetting("PROFIT_ALERT_WINDOW_MINUTES", 60L, Long.class);

        /**
         * T-192: master switch of the pump-and-dump detector ({@link net.kroia.stockmarket.util.PumpDumpDetector}).
         * Off = neither the pump check nor the buy-sell cycle check runs. Detection only observes fills; it
         * never changes prices, orders or a player's net flow.
         * <p>
         * Read live on every finished player order — no restart required. Slave-propagation: NOT needed
         * (orders are matched on the master only).
         */
        public final Setting<Boolean> PUMP_DUMP_ENABLED = registerSetting("PUMP_DUMP_ENABLED", true, Boolean.class);

        /**
         * T-192: pump check. A player MARKET buy is flagged when the market price rose by more than this
         * percentage during the tick that executed it, while the same player has an own SELL limit order
         * resting above the price before that tick. 0 = pump check off.
         * <p>
         * Read live — no restart required. Slave-propagation: NOT needed (master only).
         */
        public final Setting<Float> PUMP_DUMP_PRICE_MOVE_PERCENT = registerSetting("PUMP_DUMP_PRICE_MOVE_PERCENT", 20f, Float.class);

        /**
         * T-192: cycle check window in minutes. Items a player bought on one market and sold again on the
         * same market within this time form a buy-sell cycle.
         * <p>
         * Read live — no restart required. Slave-propagation: NOT needed (master only).
         */
        public final Setting<Long> PUMP_DUMP_CYCLE_MINUTES = registerSetting("PUMP_DUMP_CYCLE_MINUTES", 30L, Long.class);

        /**
         * T-192: cycle check threshold (real money). A sell is flagged when its profit over the average
         * buy price of the same player's buys in the cycle window exceeds this. 0 = cycle check off.
         * <p>
         * Read live — no restart required. Slave-propagation: NOT needed (master only).
         */
        public final Setting<Float> PUMP_DUMP_CYCLE_PROFIT = registerSetting("PUMP_DUMP_CYCLE_PROFIT", 100_000f, Float.class);

        public Market() { super("ServerMarket"); }

        /**
         * Convenience accessor for the server-side price-history response cap.
         * Falls back to {@code MarketPriceHistoryRequest.MAX_CANDLES_PER_RESPONSE_DEFAULT}
         * (via the field's own default) when the value is null.
         *
         * @return the maximum number of candles the server will return in one response
         */
        public int getPriceHistoryMaxCandlesPerResponse()
        {
            Integer v = PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE.get();
            return v != null ? v : PRICE_HISTORY_MAX_CANDLES_PER_RESPONSE.getDefaultValue();
        }

        /**
         * Convenience accessor for the client-side initial chart window size.
         *
         * @return the number of candles to request when a chart first opens
         */
        public int getPriceHistoryInitialLoadCandles()
        {
            Integer v = PRICE_HISTORY_INITIAL_LOAD_CANDLES.get();
            return v != null ? v : PRICE_HISTORY_INITIAL_LOAD_CANDLES.getDefaultValue();
        }
    }


    /**
     * Settings for the stock-market-driven villager trade repricing feature.
     * <p>
     * When {@code ENABLED}, villager (and wandering trader) offers whose traded
     * item is listed on the stock market no longer use emeralds: both directions
     * of such a trade are converted to the configured trading currency
     * ({@link Market#CURRENCY}) and priced from the market. Offers for items
     * <b>without</b> a market keep their vanilla emerald form, unless
     * {@link #REPLACE_EMERALDS_FOR_UNLISTED} converts them via the emerald market
     * (or the preset prices, {@link #USE_PRESET_PRICES_FOR_VILLAGERS}).
     * <p>
     * These settings are only read on the <b>master</b> server (slave servers never
     * load {@code settings.json}); the master broadcasts the resulting price table
     * to all slaves, so enabling the feature here also enables it on slaves.
     */
    public static final class VillagerTrading extends SettingsGroup
    {
        /** Master switch for villager trade repricing. Enabled by default. */
        public final Setting<Boolean> ENABLED = registerSetting("ENABLED", true, Boolean.class);

        /**
         * Wall-clock interval (in minutes) between price-table refreshes/broadcasts.
         * Default 20 minutes = one Minecraft day.
         */
        public final Setting<Long> PRICE_REFRESH_INTERVAL_MINUTES = registerSetting("PRICE_REFRESH_INTERVAL_MINUTES", 20L, Long.class);

        /**
         * Margin applied when the villager BUYS items from the player (player sells):
         * the villager pays {@code market price × margin}. Below 1.0 means the
         * villager pays less than market value.
         */
        public final Setting<Float> VILLAGER_BUY_MARGIN = registerSetting("VILLAGER_BUY_MARGIN", 0.8f, Float.class);

        /**
         * Margin applied when the villager SELLS items to the player (player buys):
         * the villager charges {@code market price × margin}. Above 1.0 means the
         * villager charges more than market value.
         */
        public final Setting<Float> VILLAGER_SELL_MARGIN = registerSetting("VILLAGER_SELL_MARGIN", 1.2f, Float.class);

        /**
         * When {@code true}, emerald offers whose traded item has <b>no</b> market are
         * converted to the trading currency as well, valued at
         * {@code emerald count × emerald market price}, with the emerald price rounded to
         * two significant digits and no buy/sell margin. Only takes effect while an
         * emerald market exists (or {@link #USE_PRESET_PRICES_FOR_VILLAGERS} is on);
         * otherwise such offers keep their vanilla emerald form. Offers whose item is
         * listed always use the item's own market price. Read live on every table
         * recompute (not restart-required) and carried to slaves inside the price table.
         * Disabled by default.
         */
        public final Setting<Boolean> REPLACE_EMERALDS_FOR_UNLISTED = registerSetting("REPLACE_EMERALDS_FOR_UNLISTED", false, Boolean.class);

        /**
         * Only used while {@link #REPLACE_EMERALDS_FOR_UNLISTED} is on. When {@code true},
         * converted offers are priced from the traded item's default price in the market
         * presets (even when no market exists for it) instead of
         * {@code emerald count × emerald price}; same rounding, no margin. An item without
         * a preset price falls back to the emerald price (stays emerald without an emerald
         * market) and that offer gets no villager discount at all.
         * Read live on every table recompute (not restart-required); the master sends the
         * preset prices to slaves inside the price table. Disabled by default.
         */
        public final Setting<Boolean> USE_PRESET_PRICES_FOR_VILLAGERS = registerSetting("USE_PRESET_PRICES_FOR_VILLAGERS", false, Boolean.class);

        public VillagerTrading() { super("VillagerTrading"); }
    }


    /**
     * T-217: optional integrations with other mods / services, shown in the Mod Settings screen as
     * one collapsible on/off section each (same layout as BankSystem's Integrations group).
     * Takes {@code SYNC_ADMIN_FLAG_WITH_PERMISSION} from {@link Utilities}; older settings.json files
     * were converted by save-data step 1 ({@code StockMarketDataMigration}, SM-325).
     * <p>
     * Only the master loads these values; slaves keep the defaults, so every gate below is decided
     * on the master (see the propagation notes in {@code ModSettingsRequest}).
     */
    public static final class Integrations extends SettingsGroup
    {
        /**
         * TAB / Placeholder API placeholders ({@code StockMarketPlaceholders}). Off: the master skips
         * the placeholder registration and refresh tick at server start, so slaves receive empty values.
         * Restart-required (checked once in {@code StockMarketModBackend.onBankSystemSetupComplete}).
         */
        public final Setting<Boolean> PLACEHOLDERS_ENABLED = registerSetting("PLACEHOLDERS_ENABLED", true, Boolean.class);

        /**
         * Keep the StockMarket admin flag in sync with the permission node stockmarket.admin (see AdminFlagSync).
         * The LuckPerms listener and the one-time migration are set up at server start, so turning it on
         * needs a restart (restart-required); op/deop read it live. Master only.
         */
        public final Setting<Boolean> SYNC_ADMIN_FLAG_WITH_PERMISSION = registerSetting("SYNC_ADMIN_FLAG_WITH_PERMISSION", false, Boolean.class);

        /**
         * Market Interface block (CC: Tweaked): off makes every Lua call answer {@code nil, "disabled on this server"}.
         * Read live on every call (no restart), by the server hosting the block; never propagated (a slave keeps the default on). Default on.
         */
        public final Setting<Boolean> COMPUTERCRAFT_ENABLED = registerSetting("COMPUTERCRAFT_ENABLED", true, Boolean.class);

        /**
         * Discord webhook feed of trades and alerts ({@code StockMarketDiscord}): market-buy, market-sell,
         * market-exchange and market-alert, routed in {@code config/modutilities/discord/stockmarket.json}. Read live on every post,
         * master only. Default off.
         */
        public final Setting<Boolean> DISCORD_ENABLED = registerSetting("DISCORD_ENABLED", false, Boolean.class);

        /**
         * SM-347: read-only web page with charts, order book and recent trades ({@code StockMarketWebInterface}).
         * Applied live (a SET starts, stops or moves the HTTP server), master / singleplayer only, never
         * propagated to slaves. Binds to all interfaces on a dedicated server and to loopback only in
         * singleplayer. Default off.
         */
        public final Setting<Boolean> WEB_INTERFACE_ENABLED = registerSetting("WEB_INTERFACE_ENABLED", false, Boolean.class);

        /**
         * SM-347: TCP port of the web interface. Must be 1024-65535 and differ from the game port and the
         * multi-server link port; a SET to a port in use is rejected. Applied live, master only.
         */
        public final Setting<Integer> WEB_INTERFACE_PORT = registerSetting("WEB_INTERFACE_PORT", 8090, Integer.class);

        /**
         * SM-363: lets the master download the Minecraft client jar of the running version from Mojang (version
         * manifest on piston-meta, SHA-1 checked) into {@code config/StockMarket/web/}, so the web interface can show
         * vanilla item icons on a dedicated server ({@code WebIconTextures}). Read on every
         * {@code StockMarketWebInterface.apply} (server start, settings change), so not restart-required; only while
         * the web interface is on, and only on a dedicated server (singleplayer / LAN use the game's own textures).
         * Master only, never propagated. Default on (SM-404).
         */
        public final Setting<Boolean> WEB_INTERFACE_DOWNLOAD_TEXTURES = registerSetting("WEB_INTERFACE_DOWNLOAD_TEXTURES", true, Boolean.class);

        /**
         * SM-407: display order of the web interface's item categories, comma-separated category IDs
         * ({@code WebMarketCategory}, e.g. {@code ores,ingots,...}). Read leniently on every {@code /api/markets}
         * request ({@code WebMarketCategory.parseOrder}: unknown and repeated IDs are dropped, a missing one goes
         * right after the category before it in the default order), so not restart-required. Master only, never propagated. Edited with ▲/▼ in the Mod Settings
         * screen; the default is every category in its declaration order.
         */
        public final Setting<String> WEB_INTERFACE_CATEGORY_ORDER = registerSetting("WEB_INTERFACE_CATEGORY_ORDER", WebMarketCategory.DEFAULT_ORDER, String.class);

        public Integrations() { super("Integrations"); }
    }

    /**
     * SM-433: leveraged investment accounts ({@code InvestmentManager}). All read live by the master on every
     * request and engine step (not restart-required). Master only, never propagated: slaves forward every
     * investment request to the master.
     */
    public static final class Investment extends SettingsGroup
    {
        /**
         * Feature on/off. Turning it off closes every open position at the last price and pays every
         * investment account back into its bank account.
         */
        public final Setting<Boolean> ENABLED = registerSetting("ENABLED", true, Boolean.class);

        /** Selectable leverages, comma-separated whole numbers 1..100 (sanitized: sorted, duplicates dropped). */
        public final Setting<String> LEVERAGE_LIST = registerSetting("LEVERAGE_LIST", "1,2,3,5,10", String.class);

        /**
         * Margin call when the loss reaches this percentage of the covering balance (positive number,
         * 75 = a loss of -75 %). Sanitized to below {@link #LIQUIDATION_LOSS_PERCENT}.
         */
        public final Setting<Float> MARGIN_CALL_LOSS_PERCENT = registerSetting("MARGIN_CALL_LOSS_PERCENT", 75f, Float.class);

        /** Liquidation when the loss reaches this percentage of the covering balance (positive, 10..100). */
        public final Setting<Float> LIQUIDATION_LOSS_PERCENT = registerSetting("LIQUIDATION_LOSS_PERCENT", 95f, Float.class);

        /**
         * SM-436: default open-interest cap per market and side, as a multiple of the market's max order volume
         * (0 = unlimited). A market can override it with an absolute amount.
         */
        public final Setting<Long> MAX_OPEN_INTEREST_FACTOR = registerSetting("MAX_OPEN_INTEREST_FACTOR", 1000L, Long.class);

        public Investment() { super("Investment"); }

        /**
         * Parses {@link #LEVERAGE_LIST} leniently.
         *
         * @return the leverages, ascending, without duplicates; {@code [1]} when nothing valid is left
         */
        public int[] getLeverages()
        {
            return parseLeverages(LEVERAGE_LIST.get());
        }

        /**
         * SM-436: parses a comma-separated leverage list leniently (also the per-market lists).
         *
         * @param raw the text, may be null
         * @return the whole numbers 1..100, ascending, without duplicates; {@code [1]} when nothing valid is left
         */
        public static int[] parseLeverages(@org.jetbrains.annotations.Nullable String raw)
        {
            java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
            if (raw != null)
                for (String part : raw.split(","))
                {
                    try {
                        int v = Integer.parseInt(part.trim());
                        if (v >= 1 && v <= 100) set.add(v);
                    } catch (NumberFormatException ignored) {}
                }
            if (set.isEmpty()) set.add(1);
            return set.stream().mapToInt(Integer::intValue).toArray();
        }
    }



    /*public static final class Networking extends SettingsGroup
    {
        public final Setting<Boolean> ENABLE_SERVER_SERVER_COMMUNICATION = registerSetting("ENABLE_SERVER_SERVER_COMMUNICATION", false, Boolean.class);
        public final Setting<Boolean> IS_MASTER = registerSetting("IS_MASTER", false, Boolean.class);
        public final Setting<Integer> MASTER_TCP_PORT = registerSetting("MASTER_TCP_PORT", 25575, Integer.class);
        public final Setting<String> MASTER_IP = registerSetting("MASTER_IP", "127.0.0.1", String.class);
        public final Setting<String> SLAVE_ID = registerSetting("SLAVE_ID", "server_a", String.class);
        public final Setting<String> SHARED_SECRET =  registerSetting("SHARED_SECRET", "change-me-please", String.class);


        public Networking() { super("Networking"); }
    }*/


    /**
     * Returns the list of settings groups that are editable through the in-game
     * "Mod Settings" screen and the {@code ModSettingsRequest} GET/SET payloads.
     * <p>
     * This is exactly the set of groups registered via {@code createGroup(...)}
     * (Utilities, ServerMarket, VillagerTrading, Integrations, Investment). The {@link Player} group is
     * intentionally EXCLUDED: it is never registered, never serialized to
     * settings.json and therefore dead — do not expose it in the UI.
     *
     * @return the registered, editable settings groups in display order
     */
    public List<SettingsGroup> getEditableGroups()
    {
        return List.of(UTILITIES, MARKET, VILLAGER_TRADING, INTEGRATIONS, INVESTMENT);
    }

    /**
     * Builds the {@link ClientSettings} snapshot that is synced to a client at
     * player join (via {@code PlayerJoinSyncPacket}). Server-side only.
     *
     * @return the settings snapshot to send to the joining client
     */
    public ClientSettings getClientSettings()
    {
        ClientSettings settings = new ClientSettings();
        //settings.setCandleTimeMs(MARKET.CANDLE_TIME.get());

        // Tell the client whether this server is the master server. Used to gate
        // master-only UI (the "Mod Settings" button in the ManagementScreen).
        // Server-side enforcement happens separately in ModSettingsRequest.
        try {
            boolean isMaster = BankSystemMod.getAPI().getServerBankManager().isMaster();
            settings.setMasterServer(isMaster);

            // T-123 / T-125 / T-126 (untrusted slave gate): tell the client
            // whether the master trusts this slave.
            //
            // Trust storage lives ONLY on the master (BankSystem's
            // {@code ServerBankManager.trustedSlaveServers}); the slave-local
            // {@code ISyncServerBankManager} instance is null on a slave — see
            // {@code IBankManager.getSync()} contract "returns null on a slave".
            //
            // T-125 tried to forward the question inline via
            // {@code AsyncBankManager.isSlaveServerTrustedAsync(slaveID).get(2s)}.
            // That accessor short-circuits synchronously to {@code false} when
            // {@code MultiServerUtils.canInteractWithBankSystem()} is not yet
            // true — which is the normal state at server-startup / early player
            // join time (the slave→master TCP handshake has not yet completed).
            // So the future is already completed with {@code false}; the
            // {@code .get(2s)} never actually waits, and the trusted-slave case
            // silently reads inverted.
            //
            // T-126 fix: read from a slave-side cache instead. The cache is
            // populated by a listener on BankSystem's SLAVE_CONNECTION_ACCEPTED
            // signal (registered in {@code StockMarketModBackend.onServerStart}'s
            // slave branch), which fires AFTER the handshake completes — i.e.
            // AFTER the async forwarder becomes usable. The listener issues a
            // non-blocking {@code isSlaveServerTrustedAsync(...).thenAccept(...)},
            // stores the master's answer in {@link SlaveTrustCache}, and
            // broadcasts a {@code SlaveTrustSyncPacket} to every already-connected
            // client so any client that got the fail-closed default here
            // transitions to the correct state within a tick.
            //
            // Master case: unconditionally {@code true} — a master implicitly
            // trusts itself and never consults the cache.
            //
            // Client-joined-before-cache-fills case: this method returns
            // {@code false} (fail-closed via {@link SlaveTrustCache#getOrFalse()}),
            // the client renders the gated UI, and the {@code SlaveTrustSyncPacket}
            // that fires as soon as the handshake completes corrects them.
            //
            // Live master-side trust toggle ({@code /banksystem trust <slaveID>}
            // mid-session): still DEFERRED — BankSystem does not expose a
            // trust-changed event and the reconnect path picks it up.
            if (isMaster) {
                settings.setSlaveTrusted(true);
            } else {
                settings.setSlaveTrusted(SlaveTrustCache.getOrFalse());
            }
        } catch (Exception e) {
            // BankSystem not ready — leave the flags at their safe defaults
            // (isMasterServer=false, slaveTrusted=true so single-player is not
            // accidentally locked out; the fallthrough only happens if BankSystem
            // failed to initialize, which is a bigger problem than a UI gray-out).
        }

        return settings;
    }

    /**
     * ---------------------------------------------------------------------------------------
     *                Utilities for creating and managing settings groups
     * ---------------------------------------------------------------------------------------
     */

    @Override
    public boolean saveSettings(String filePath) {
        boolean success = super.saveSettings(filePath);
        if (success) {
            // todo: replace the below
            //BACKEND_INSTANCES.SERVER_EVENTS.SETTINGS_SAVED_TO_FILE.notifyListeners();
        }
        return success;
    }

    @Override
    public boolean loadSettings(String filePaht) {
        boolean success = super.loadSettings(filePaht);
        if (success) {
            // todo: replace the below
            //BACKEND_INSTANCES.SERVER_EVENTS.SETTINGS_LOADED_FROM_FILE.notifyListeners();
        }
        return success;
    }



   /* public static final class UI
    {
        public static final int PRICE_HISTORY_SIZE = 100;
        public static final int MAX_ORDERBOOK_TILES = 100;
    }

    public static final class ServerMarket
    {
        public static final long SHIFT_PRICE_CANDLE_INTERVAL_MS = 60000;
        public static HashMap<String, Integer> TRADABLE_ITEMS;
        public static ArrayList<String> NOT_TRADABLE_ITEMS;

        public static void init()
        {
            TRADABLE_ITEMS = new HashMap<>();
            TRADABLE_ITEMS.put("minecraft:diamond", 160);
            TRADABLE_ITEMS.put("minecraft:iron_ingot", 15);
            TRADABLE_ITEMS.put("minecraft:gold_ingot", 40);
            TRADABLE_ITEMS.put("minecraft:emerald", 100);
            TRADABLE_ITEMS.put("minecraft:coal", 8);
            TRADABLE_ITEMS.put("minecraft:oak_log", 10);
            TRADABLE_ITEMS.put("minecraft:netherite_scrap", 500);

            NOT_TRADABLE_ITEMS = new ArrayList<>();
            NOT_TRADABLE_ITEMS.add(BankSystemMod.MOD_ID+":"+MoneyItem.NAME);
        }
    }

    public static final class MarketBot
    {
        public static final boolean ENABLED = true;

        public static final String USER_NAME = "StockMarketBot";
        public static final long STARTING_BALANCE = 1000_000_000L*1000L; // Money balance

        public static final int MAX_ORDERS = 200;

        public static final double VOLUME_SCALE = 10;
        public static final double VOLUME_SPREAD = MAX_ORDERS/2.0;
        public static final double VOLUME_RANDOMNESS = 2;
        public static final long UPDATE_TIMER_INTERVAL_MS = 500;

        private static HashMap<String, ServerTradingBotFactory.BotBuilderContainer> botBuilder;
        public static HashMap<String, ServerTradingBotFactory.BotBuilderContainer> getBotBuilder()
        {
            botBuilder = new HashMap<>();

            double priceScale = 1;
            long updateMS = 500;
            double volatility = 0.2;
            botBuilder = new HashMap<>();

            Map<String, ServerTradingBotFactory.DefaultBotSettings> allSettigns = StockMarketDataHandler.loadDefaultBotSettings();
            if(allSettigns.isEmpty())
            {
                // Create defaults:
                Map<String, ServerTradingBotFactory.DefaultBotSettings> ores = new HashMap<>();
                ores.put("minecraft:coal", new ServerTradingBotFactory.DefaultBotSettings((int)(8*priceScale),0.05,volatility,updateMS));
                ores.put("minecraft:copper_ingot", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.1,volatility,updateMS));
                ores.put("minecraft:iron_ingot", new ServerTradingBotFactory.DefaultBotSettings((int)(15*priceScale),0.1,volatility,updateMS));
                ores.put("minecraft:gold_ingot", new ServerTradingBotFactory.DefaultBotSettings((int)(40*priceScale),0.3,volatility,updateMS));
                ores.put("minecraft:diamond", new ServerTradingBotFactory.DefaultBotSettings((int)(160*priceScale),0.4,volatility,updateMS));
                ores.put("minecraft:lapis_lazuli", new ServerTradingBotFactory.DefaultBotSettings((int)(8*priceScale),0.25,volatility,updateMS));
                ores.put("minecraft:emerald", new ServerTradingBotFactory.DefaultBotSettings((int)(100*priceScale),0.75,volatility,updateMS));
                ores.put("minecraft:quartz", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.2,volatility,updateMS));
                ores.put("minecraft:redstone", new ServerTradingBotFactory.DefaultBotSettings((int)(4*priceScale),0.2,volatility,updateMS));
                ores.put("minecraft:glowstone_dust", new ServerTradingBotFactory.DefaultBotSettings((int)(4*priceScale),0.3,volatility,updateMS));
                ores.put("minecraft:netherite_scrap", new ServerTradingBotFactory.DefaultBotSettings((int)(500*priceScale),0.9,volatility,updateMS));
                StockMarketDataHandler.saveDefaultBotSettings(ores, "Ores.json");

                // Building blocks
                Map<String, ServerTradingBotFactory.DefaultBotSettings> buildingBlocks = new HashMap<>();
                buildingBlocks.put("minecraft:oak_log", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:spruce_log", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:birch_log", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:jungle_log", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:acacia_log", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:dark_oak_log", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:sand", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:dirt", new ServerTradingBotFactory.DefaultBotSettings((int)(3*priceScale),0.01,0.05,updateMS));
                buildingBlocks.put("minecraft:gravel", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:clay_ball", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:stone", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:obsidian", new ServerTradingBotFactory.DefaultBotSettings((int)(20*priceScale),0.01,0.1,updateMS));
                buildingBlocks.put("minecraft:glass", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,0.1,updateMS));
                StockMarketDataHandler.saveDefaultBotSettings(buildingBlocks, "BuildingBlocks.json");

                // Foods
                Map<String, ServerTradingBotFactory.DefaultBotSettings> food = new HashMap<>();
                food.put("minecraft:apple", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:cooked_beef", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:cooked_porkchop", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:cooked_chicken", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:cooked_mutton", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:cooked_rabbit", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:bread", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:carrot", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:potato", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:beetroot", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:melon_slice", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:pumpkin_pie", new ServerTradingBotFactory.DefaultBotSettings((int)(10*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:cookie", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:sweet_berries", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:cake", new ServerTradingBotFactory.DefaultBotSettings((int)(20*priceScale),0.01,volatility,updateMS));
                food.put("minecraft:chorus_fruit", new ServerTradingBotFactory.DefaultBotSettings((int)(20*priceScale),0.01,volatility,updateMS));
                StockMarketDataHandler.saveDefaultBotSettings(food, "Food.json");

                // misc
                Map<String, ServerTradingBotFactory.DefaultBotSettings> misc = new HashMap<>();
                misc.put("minecraft:bone", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                misc.put("minecraft:gunpowder", new ServerTradingBotFactory.DefaultBotSettings((int)(5*priceScale),0.01,volatility,updateMS));
                misc.put("minecraft:ender_pearl", new ServerTradingBotFactory.DefaultBotSettings((int)(50*priceScale),0.01,volatility,updateMS));
                misc.put("minecraft:blaze_rod", new ServerTradingBotFactory.DefaultBotSettings((int)(20*priceScale),0.01,volatility,updateMS));
                misc.put("minecraft:ghast_tear", new ServerTradingBotFactory.DefaultBotSettings((int)(100*priceScale),0.01,volatility,updateMS));
                misc.put("minecraft:elytra", new ServerTradingBotFactory.DefaultBotSettings((int)(5000*priceScale),0.01,volatility,updateMS).setVolumeSpread(100).setPid_iBound(10));
                StockMarketDataHandler.saveDefaultBotSettings(misc, "Misc.json");

                allSettigns = StockMarketDataHandler.loadDefaultBotSettings();
            }
            for(Map.Entry<String, ServerTradingBotFactory.DefaultBotSettings> entry : allSettigns.entrySet())
            {
                ServerTradingBotFactory.botTableBuilder(botBuilder, entry.getKey(), entry.getValue());
            }
            return botBuilder;
        }
        public static ServerTradingBotFactory.BotBuilderContainer getBotBuilder(String item)
        {
            return getBotBuilder().get(item);
        }
    }*/

}
