package net.kroia.stockmarket.testing;

import net.kroia.testkit.TestCategory;

import static net.kroia.testkit.TestCategory.ServerType.BOTH;
import static net.kroia.testkit.TestCategory.ServerType.MASTER_ONLY;
import static net.kroia.testkit.TestCategory.ServerType.SLAVE_ONLY;

public class StockMarketTestCategories {

    // Common tests (ServerType.BOTH, needsMinecraftContext=false)
    public static final TestCategory ORDER = new TestCategory(
            "stockmarket", "sm_order", "Order class tests", BOTH, false);

    public static final TestCategory ARRAY = new TestCategory(
            "stockmarket", "sm_array", "DynamicIndexedArray tests", BOTH, false);

    public static final TestCategory PID = new TestCategory(
            "stockmarket", "sm_pid", "PID controller tests", BOTH, false);

    public static final TestCategory RANDOM = new TestCategory(
            "stockmarket", "sm_random", "Random walk and price generator tests", BOTH, false);

    public static final TestCategory PRICE = new TestCategory(
            "stockmarket", "sm_price", "Price history data tests", BOTH, false);

    public static final TestCategory FILTER = new TestCategory(
            "stockmarket", "sm_filter", "Data filter tests", BOTH, false);

    public static final TestCategory UTIL = new TestCategory(
            "stockmarket", "sm_util", "Utility tests", BOTH, false);

    public static final TestCategory INTER_MARKET_ORDER = new TestCategory(
            "stockmarket", "sm_inter_market_order", "InterMarketOrder tests", BOTH, false);

    public static final TestCategory TRADING_PAIR = new TestCategory(
            "stockmarket", "sm_trading_pair", "TradingPair record tests", BOTH, false);

    public static final TestCategory VIRTUAL_ORDERBOOK = new TestCategory(
            "stockmarket", "sm_virtual_orderbook", "VirtualOrderbook tests", BOTH, false);

    public static final TestCategory PRICE_HISTORY = new TestCategory(
            "stockmarket", "sm_price_history", "Price history data tests", BOTH, false);

    // Client pagination cache (T-135): pure per-market/per-delta merge, backward
    // extension dedupe, live-candle race guard, promotion-on-tick, and server-start
    // floor logic. No MC context needed.
    public static final TestCategory PRICE_HISTORY_CACHE = new TestCategory(
            "stockmarket", "sm_price_history_cache", "PriceHistoryCache client pagination cache: initial load, backward-extension dedupe, live-candle drop, promoteOnTick and server-start floor tests", BOTH, false);

    public static final TestCategory STUCK_MONEY = new TestCategory("stockmarket", "sm_stuck_money", "SM-542: listing and releasing money locked without an order", net.kroia.testkit.TestCategory.ServerType.BOTH, true);
    public static final TestCategory USER = new TestCategory(
            "stockmarket", "sm_user", "User class tests", BOTH, false);

    public static final TestCategory PLAYER_PREFERENCES = new TestCategory(
            "stockmarket", "sm_player_preferences", "PlayerPreferences tests", BOTH, false);

    public static final TestCategory MARKET_SETTINGS = new TestCategory(
            "stockmarket", "sm_market_settings", "MarketSettings tests", BOTH, false);

    public static final TestCategory CLIENT_MARKET = new TestCategory(
            "stockmarket", "sm_client_market", "ClientMarket tests", BOTH, false);

    public static final TestCategory PLACEHOLDERS = new TestCategory(
            "stockmarket", "sm_placeholders", "Placeholder pair naming tests", BOTH, false);

    public static final TestCategory MARKET_PRESET = new TestCategory(
            "stockmarket", "sm_market_preset", "Market preset system tests", BOTH, false);

    public static final TestCategory VILLAGER_PRICING = new TestCategory(
            "stockmarket", "sm_villager_pricing", "Villager trade pricing / currency fitting tests", BOTH, false);

    public static final TestCategory VILLAGER_MONEY_PAYMENT = new TestCategory(
            "stockmarket", "sm_villager_money_payment", "Value-based merchant money payment tests", BOTH, false);

    public static final TestCategory VOLATILITY_PLUGIN = new TestCategory(
            "stockmarket", "sm_volatility_plugin", "VolatilityPlugin random-walk tests", BOTH, false);

    /** T-213: NetFlowPlugin flow-equilibrium price model tests. */
    public static final TestCategory NET_FLOW_PLUGIN = new TestCategory(
            "stockmarket", "sm_net_flow_plugin", "NetFlowPlugin flow-equilibrium price tests", BOTH, false);

    public static final TestCategory NEWS = new TestCategory(
            "stockmarket", "sm_news", "News event system data model tests (envelope, definitions, library, records)", BOTH, false);

    public static final TestCategory NEWS_PLUGIN = new TestCategory(
            "stockmarket", "sm_news_plugin", "NewsPlugin scheduler, announce-delay, price-influence and persistence tests", BOTH, false);

    public static final TestCategory NEWS_HISTORY = new TestCategory(
            "stockmarket", "sm_news_history", "NewsHistory capped buffer, pagination and NBT persistence tests", BOTH, false);

    // Chunked history storage (T-110): chunk rotation at 100, cap-driven oldest-chunk
    // drop, sidecar equivalence for picture GC, pre-T-110 single-file migration and
    // lazy older-chunk loading across pagination boundaries. Pure filesystem + NBT
    // logic — no MC context needed.
    public static final TestCategory NEWS_HISTORY_CHUNKS = new TestCategory(
            "stockmarket", "sm_news_history_chunks", "NewsHistoryChunkStore chunk rotation, cap-drop, sidecar equivalence, single-file migration and lazy-load pagination tests", BOTH, false);

    public static final TestCategory NEWS_CLIENT_CACHE = new TestCategory(
            "stockmarket", "sm_news_client_cache", "ClientNewsCache append/cap/newest-first/dedupe/clear/seed and join-time toast catch-up tests", BOTH, false);

    public static final TestCategory NEWS_ADMIN = new TestCategory(
            "stockmarket", "sm_news_admin", "News admin enable/disable gating, cooldown reset, persistence, INFO rendering and EventDetails payload tests", BOTH, false);

    public static final TestCategory NEWS_SCHEDULER = new TestCategory(
            "stockmarket", "sm_news_scheduler", "News scheduler override precedence/validation and pre-scheduled queue (timeline) tests", BOTH, false);

    public static final TestCategory NEWS_PICTURES = new TestCategory(
            "stockmarket", "sm_news_pictures", "News picture library: PNG header parsing, SHA-1 hashing, folder scan validation, picture schema field and defaults extraction tests", BOTH, false);

    public static final TestCategory NEWS_PICTURE_STORE = new TestCategory(
            "stockmarket", "sm_news_picture_store", "Published news-picture store: put/get idempotency, hash verification, retainOnly GC, NewsRecord hash NBT/codec round-trips and publish-time snapshot tests", BOTH, false);

    // World-event registry (T-096): pure in-memory store + NBT round-trips, no MC
    // context needed (the DataManager file wiring is exercised in-game).
    public static final TestCategory NEWS_REGISTRY = new TestCategory(
            "stockmarket", "sm_news_registry", "News world-event registry: fire-record create/update, custom key/value caps, clear ops, unmodifiable views and NBT round-trip tests", BOTH, false);

    // Trigger requirements (T-097): pure predicate engine against an in-memory
    // registry + requires[]/records{} JSON parsing, no MC context needed (same
    // designation as sm_news_registry).
    public static final TestCategory NEWS_REQUIREMENTS = new TestCategory(
            "stockmarket", "sm_news_requirements", "News trigger requirements: fired/count/key predicate semantics, allMet/unmet composition, describe() rendering and requires[]/records{} parse validation tests", BOTH, false);

    // Client picture cache (T-090): pure state-machine/queue/backoff/LRU logic driven
    // through injected fake fetcher+sink (no GL, no networking) plus the newsprint
    // pixel-conversion math — safe to run on BOTH server types without MC context.
    public static final TestCategory NEWS_PICTURE_CLIENT = new TestCategory(
            "stockmarket", "sm_news_picture_client", "Client news-picture cache: fetch state machine, two-priority batching, single in-flight rule, backoff/give-up, LRU texture eviction, releaseAll and newsprint conversion tests", BOTH, false);

    // Master-only tests (ServerType.MASTER_ONLY, needsMinecraftContext=true)
    public static final TestCategory MARKET = new TestCategory(
            "stockmarket", "sm_market", "Server market tests", MASTER_ONLY, true);

    public static final TestCategory MATCHING_ENGINE = new TestCategory(
            "stockmarket", "sm_matching_engine", "Matching engine tests", MASTER_ONLY, true);

    /** SM-433: investment accounts on fixture markets (transfers, market orders, liquidation, closeInvestmentAccount). */
    public static final TestCategory INVESTMENT = new TestCategory(
            "stockmarket", "sm_investment", "Investment account tests", MASTER_ONLY, true);

    /** SM-440/SM-441: the investment trade view and portfolio on the game client (sp only: needs the integrated server to fund the account). */
    public static final TestCategory INVESTMENT_GUI = new TestCategory("stockmarket", "sm_investment_gui",
            "SM-440: the investment trade view opens on a fixture market with its key widgets; an isolated order without isolated balance highlights Add; a cross short market order placed through the panel reaches the server and fixes margin mode and leverage; SM-441: the portfolio opens with its key widgets, its History/Events tabs and the trade view's Fills tab fill from the server after a closed trade, a header click sorts the pending orders, the statistics match the server's",
            BOTH, true);

    /** SM-550/551: the settings and plugin screens on the game client (sp only). */
    public static final TestCategory SETTINGS_GUI = new TestCategory("stockmarket", "sm_settings_gui",
            "SM-550/551: the Mod Settings search hides rows without dropping their values, unsaved edits are asked about, deleting a plugin and stopping all news ask first",
            BOTH, true);

    /** SM-433: pure margin math of the investment accounts; offline-capable. */
    public static final TestCategory INVESTMENT_MATH = new TestCategory(
            "stockmarket", "sm_investment_math", "Investment margin math tests", BOTH, false);

    /** SM-462: pure index walk and index definition rules; offline-capable. */
    public static final TestCategory INDEX_WALK = new TestCategory(
            "stockmarket", "sm_index_walk", "Index walk and definition tests", BOTH, false);

    /** SM-462: indices on fixture markets: definitions, market orders, safety rule, positions, liquidation, retire, merge. */
    public static final TestCategory INDEX = new TestCategory(
            "stockmarket", "sm_index", "Index core tests", MASTER_ONLY, true);

    /** SM-462: the index requests as a slave (and a trusted slave) sees them. */
    public static final TestCategory INDEX_SLAVE = new TestCategory(
            "stockmarket", "sm_index_slave", "Index requests on a slave", SLAVE_ONLY, true);

    /** SM-437: cascade depth from the open interest on fixture markets (plugin values, layer shape, book measure). */
    public static final TestCategory CASCADE_DEPTH = new TestCategory(
            "stockmarket", "sm_cascade_depth", "Cascade depth from open interest tests", MASTER_ONLY, true);

    /** SM-460: pure pair depth walk; offline-capable. */
    public static final TestCategory DEPTH_WALK = new TestCategory(
            "stockmarket", "sm_depth_walk", "Pair depth walk tests", BOTH, false);

    /** SM-437: pure shape math of the cascade depth; offline-capable. */
    public static final TestCategory CASCADE_DEPTH_MATH = new TestCategory(
            "stockmarket", "sm_cascade_depth_math", "Cascade depth shape math tests", BOTH, false);

    public static final TestCategory ORDERBOOK_TEST = new TestCategory(
            "stockmarket", "sm_orderbook", "Orderbook tests", MASTER_ONLY, true);

    public static final TestCategory CREATE_ORDER_REQUEST = new TestCategory(
            "stockmarket", "sm_create_order_request", "CreateOrderRequest tests", MASTER_ONLY, true);

    public static final TestCategory MARKET_INTERFACE = new TestCategory(
            "stockmarket", "sm_market_interface", "Market Interface (CC: Tweaked) logic tests", MASTER_ONLY, true);

    public static final TestCategory MARKET_INTERFACE_SLAVE = new TestCategory(
            "stockmarket", "sm_market_interface_slave", "Market Interface list() on a slave: open comes from the master's trading state", SLAVE_ONLY, true);

    public static final TestCategory UX_TEXTS = new TestCategory(
            "stockmarket", "sm_ux", "Preset editor unsaved changes, newspaper empty line, time spans (SM-550..552)", BOTH, true);

    public static final TestCategory DISPLAY_VIEW = new TestCategory(
            "stockmarket", "sm_display_view", "StockMarket display CC view control logic tests (SM-447)", MASTER_ONLY, true);

    public static final TestCategory ACTIVE_ORDERS_REQUEST = new TestCategory(
            "stockmarket", "sm_active_orders_request", "ActiveOrdersRequest tests", MASTER_ONLY, true);

    public static final TestCategory DATABASE_TEST = new TestCategory(
            "stockmarket", "sm_database", "Database tests", MASTER_ONLY, true);

    public static final TestCategory MARKET_PRICE_MANAGER = new TestCategory(
            "stockmarket", "sm_market_price_manager", "MarketPriceManager tests", MASTER_ONLY, true);

    public static final TestCategory ORDER_RECORD_MANAGER = new TestCategory(
            "stockmarket", "sm_order_record_manager", "OrderRecordManager tests", MASTER_ONLY, true);

    public static final TestCategory SERVER_MARKET = new TestCategory(
            "stockmarket", "sm_server_market", "ServerMarket tests", MASTER_ONLY, true);

    /** BS-378 / SM-541: unreadable save files are kept, preset category names. */
    public static final TestCategory SAVE_SAFETY = new TestCategory(
            "stockmarket", "sm_save_safety", "Save safety: unreadable save files are never overwritten; preset category names", MASTER_ONLY, true);

    public static final TestCategory PLUGIN_TEST = new TestCategory(
            "stockmarket", "sm_plugin", "Plugin system tests", MASTER_ONLY, true);

    /** T-225: PluginTestSuite's long market simulation gates, one topic each (off in normal autotest runs). */
    public static final TestCategory MARKET_GATES = new TestCategory(
            "stockmarket", "sm_market_gates", "Long market simulation gates: T-207 probes, T-208 Stage B, T-213 anchor gates", MASTER_ONLY, true);

    public static final TestCategory INTEGRATION = new TestCategory(
            "stockmarket", "sm_integration", "Integration tests", MASTER_ONLY, true);

    public static final TestCategory DEPTH_SIMULATION = new TestCategory(
            "stockmarket", "sm_depth_simulation", "DepthSimulation read-only walk tests", MASTER_ONLY, true);

    public static final TestCategory INTER_MARKET_EXECUTOR = new TestCategory(
            "stockmarket", "sm_inter_market_executor", "InterMarketExecutor two-leg execution tests", MASTER_ONLY, true);

    public static final TestCategory MERGE_CONSOLIDATION = new TestCategory(
            "stockmarket", "sm_merge_consolidation", "BankSystem ItemID-merge market consolidation tests", MASTER_ONLY, true);

    public static final TestCategory VILLAGER_REWRITE = new TestCategory(
            "stockmarket", "sm_villager_rewrite", "Villager trade offer rewrite tests", MASTER_ONLY, true);

    public static final TestCategory DATA_MIGRATION = new TestCategory(
            "stockmarket", "sm_data_migration", "SM-325: save-data version, step 1 (pre-2.2.0 -> 2.2.0) on a temp world: conversion, re-run safety, fresh world, newer save refused", BOTH, false);

    public static final TestCategory MOD_SETTINGS = new TestCategory(
            "stockmarket", "sm_mod_settings", "Mod settings JSON round-trip and sanitize-bounds tests", BOTH, false);

    public static final TestCategory NEWS_HISTORY_REQUEST = new TestCategory(
            "stockmarket", "sm_news_history_request", "NewsHistoryRequest server-side page answering tests", MASTER_ONLY, true);

    public static final TestCategory NEWS_PICTURE_REQUEST = new TestCategory(
            "stockmarket", "sm_news_picture_request", "NewsPictureRequest hash-batch serving: budget truncation, malformed-hash skipping, wire caps and per-player sliding-window rate limiting tests", MASTER_ONLY, true);

    // Chain runtime (T-098): eligibility filter, publish records, chain parse+validation,
    // chance roll, delay+maturity, caps bypass, depth guard, ancestry cycle, NBT round-trip,
    // admin stop discard, step-start chains.
    public static final TestCategory NEWS_CHAINS = new TestCategory(
            "stockmarket", "sm_news_chains", "News event chain runtime: requirement filter, publish records, chain parse/validation, chance/delay/maturity, caps bypass, depth/ancestry guards, NBT round-trip, admin stop discard and step-start moment tests", BOTH, false);

    // T-237: markets for items a slave cannot resolve are hidden there; runs on both sides
    // (some tests skip by side), needs the live ItemID registry.
    public static final TestCategory MARKET_VISIBILITY = new TestCategory(
            "stockmarket", "sm_market_visibility", "Markets for items a slave cannot resolve: hidden from lists, pairs, order placement and the portfolio placeholder on the slave, still listed by the master", BOTH, true);

    // T-192: pump-and-dump detector (pump + buy-sell cycle checks) and the per-admin alert toggle.
    public static final TestCategory PUMP_DUMP = new TestCategory(
            "stockmarket", "sm_pump_dump", "Pump-and-dump detector: pump and buy-sell cycle flags, window expiry, detector switch, and the persisted per-admin alert toggle (off = no chat, flag still recorded)", MASTER_ONLY, true);

    // T-140: master-owned client settings (initial chart window) at join, after a SET, and on a slave.
    public static final TestCategory CLIENT_SETTINGS_SYNC = new TestCategory(
            "stockmarket", "sm_client_settings_sync", "Initial chart window sync: server-instances accessor, ServerTimeRequest join value, client fallback order, SET re-push and the slave getting the master's value", BOTH, true);

    // T-246: the slave-masterdown autotest cell (run_matrix --configs slave-masterdown); skips in every other cell.
    public static final TestCategory MASTER_DOWN = new TestCategory(
            "stockmarket", "sm_master_down", "Slave with its master down: StockMarket screens and the StockMarket block refuse with the StockMarket message (slave-masterdown cell only)", SLAVE_ONLY, true);

    // SM-288: port smoke checks, every cell (master and slave).
    public static final TestCategory PORT_SMOKE = new TestCategory(
            "stockmarket", "sm_port_smoke", "Port smoke checks: recipes loaded, NeoForge mod-bus setup fired, villager sidecar save/reload, display block merge/split/break and block entity save/load; SM-364: a display's market change drops its stored chart view (server and client side); SM-360: a market change merges the display with a same-market neighbour; SM-379: loading drops only the untouched default chart view", BOTH, true);

    // SM-313: client integration API for BankSystem (embedded chart, open trade screen); chart tests need a client (sp cells).
    public static final TestCategory CLIENT_INTEGRATION = new TestCategory(
            "stockmarket", "sm_client_integration", "Client integration API: embedded price chart subscription balance, unknown markets, trade screen initial market and OpenUIPacket market round trip", BOTH, true);
    public static final TestCategory PICKER_REGISTRATION = new TestCategory("stockmarket", "sm_picker_registration", "SM-273: a not-yet-registered plain item gets an ItemID through the picker's server path and its market is created (master, trusted slave); an untrusted slave stays lookup-only", BOTH, true);
    // SM-347: read-only web interface; port checks offline, HTTP tests on the master, never on a slave.
    public static final TestCategory WEB = new TestCategory("stockmarket", "sm_web", "Web interface tests", BOTH, false);
    public static final TestCategory DOCUMENTATION = new TestCategory("stockmarket", "sm_docs", "SM-276: relative links, images and anchors in README.md and documentation/ resolve; plugin SVGs are well-formed with a size (offline)", BOTH, false);
    // BS-269: the master-side fixture hooks (FixtureTestRequest), driven from a trusted slave.
    public static final TestCategory FIXTURE_HOOKS = new TestCategory("stockmarket", "sm_fixture_hooks", "BS-269: a trusted slave makes the master change a market setting and restore it, place a bot order, detach plugins, backfill candles and read back a filled order", SLAVE_ONLY, true);

    // BS-269: opt-in driver of the generated audit fixture (slave-trusted cell, run only with --only).
    public static final TestCategory AUDIT_FIXTURE = new TestCategory("stockmarket", "sm_audit_fixture", "BS-269 (opt-in): drives the whole audit-fixture story from a trusted slave and adds the StockMarket market cases B1-B8 and the market part of story E to the answer key", SLAVE_ONLY, true);

    // SM-328: opt-in check of the save-data upgrade on a real 2.1.2 world (run with --only and --world).
    public static final TestCategory UPGRADE_212 = new TestCategory("stockmarket", "sm_upgrade_212", "SM-328 (opt-in): a world saved by 2.1.2 after the upgrade: data version marker, one backup zip, markets kept, a NetFlowPlugin before each old VolatilityPlugin with the old flow settings (moved defaults), split flag saved", MASTER_ONLY, true);
    // TK-3: client GUI suite (TestKit Gui driver): the trade screen's layout and one interaction, the management screen's market grid; runs on the game client.
    public static final TestCategory GUI = new TestCategory("stockmarket", "sm_gui", "TK-3: trade and management screens on the game client: layout at 1920x1080 @2 and @3, the +10 button raises the amount; SM-362: the management grid lists each market once after overlapping refreshes; SM-360: the display chart's Configure Display button and sneak + right-click open the display setup with the market preselected; SM-376: a large display is configured from its far end, beyond 8 blocks of the controller, through right-click and the setup screen; SM-360/SM-364: a display re-pointed through its chart and setup screens shows the new market's prices; SM-387: a display placed after its market's trade chart was zoomed still follows the price; SM-362: presets created on the Create Markets tab are listed once in the Overview; SM-386: a new market's trade chart has no candle at price 0", BOTH, true);
    // SM-358 / SM-361: opt-in documentation screenshots (client suites, sp cell, run only with --only stockmarket/sm_docs_shots).
    public static final TestCategory DOCS_SHOTS = new TestCategory("stockmarket", "sm_docs_shots", "SM-358/SM-361 (opt-in): builds an invented market world and takes the documentation screenshots (trade, management, plugin and news screens)", BOTH, true);

    // SM-359: opt-in, posts the example Discord feed of the docs to a real webhook (run only with --only stockmarket/sm_docs_discord).
    public static final TestCategory DOCS_DISCORD = new TestCategory("stockmarket", "sm_docs_discord", "SM-359 (opt-in): posts three example Discord feed messages (market buy, market sell, profit alert) to the webhook named by MC_DISCORD_TEST_WEBHOOK_FILE, for the docs picture", BOTH, true);
    // SM-361: opt-in, the example plugin picture of the developer docs (run only with --only stockmarket/sm_docs_plugin; needs the example plugin jar).
    public static final TestCategory DOCS_PLUGIN = new TestCategory("stockmarket", "sm_docs_plugin", "SM-361 (opt-in): the example plugin picture of the developer docs (PriceFloorPlugin added, enabled, diamond subscribed, Min Price applied); skips without the example plugin", BOTH, true);

    // SM-335: profit-taking round trips over three markets with inter-market swaps (pump, swap before the bot reacts, split orders).
    public static final TestCategory EXPLOIT = new TestCategory("stockmarket", "sm_exploit", "SM-335: round trips over three markets with inter-market swaps (pump then swap, swap before the bot reacts, A-B-A and triangle cycles, split orders); net profit must stay <= 5% of the capital at risk", MASTER_ONLY, true);

    // TK-6: cross-server scenario (TestKit Scenario): runs on every server of a master + slaveA + slaveB setup, skips elsewhere.
    public static final TestCategory SCENARIO = new TestCategory("stockmarket", "sm_scenario", "TK-6: a seller on slaveA and a buyer on slaveB trade; the master checks the fill and both players' balances; SM-352: two game clients trade through the trade screen", BOTH, true);
}
