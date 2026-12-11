package net.kroia.stockmarket.networking;

import net.kroia.banksystem.BankSystemMod;
import net.kroia.modutilities.networking.NetworkPacketManager;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.modutilities.networking.client_server.streaming.StreamSystem;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.networking.entity.UpdateDisplayViewportPacket;
import net.kroia.stockmarket.networking.entity.UpdateStockMarketDisplayConfigPacket;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.stockmarket.networking.packet.NewsPublishedPacket;
import net.kroia.stockmarket.networking.packet.OpenTradeScreenPacket;
import net.kroia.stockmarket.networking.packet.OpenUIPacket;
import net.kroia.stockmarket.networking.packet.ClientSettingsSyncPacket;
import net.kroia.stockmarket.networking.packet.PlayerJoinSyncPacket;
import net.kroia.stockmarket.networking.packet.SlaveTrustSyncPacket;
import net.kroia.stockmarket.networking.packet.TrustFlagUpdatePacket;
import net.kroia.stockmarket.networking.packet.VillagerTradePriceTablePacket;
import net.kroia.stockmarket.networking.request.*;
import net.kroia.stockmarket.networking.stream.ActiveOrdersStream;
import net.kroia.stockmarket.networking.stream.MarketPriceStream;
import net.kroia.stockmarket.networking.stream.PluginPerformanceStream;
import net.kroia.stockmarket.networking.stream.PluginRuntimeDataStream;
import net.kroia.stockmarket.minecraft.command.AsyncStockMarketCommandHandler;
import net.kroia.stockmarket.stockmarket.market.AsyncMarket;
import net.kroia.stockmarket.stockmarket.market.preset.AsyncPresetManager;
import net.kroia.stockmarket.stockmarket.marketmanager.AsyncMarketManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.kroia.stockmarket.util.StockMarketGenericStream;
import net.kroia.stockmarket.util.StockMarketNetworkPacket;

public class StockMarketNetworking extends NetworkPacketManager {
    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        StockMarketGenericStream.setBackend(backend);
        StockMarketGenericRequest.setBackend(backend);
        StockMarketNetworkPacket.setBackend(backend);
    }
    public static void setBackend(StockMarketModBackend.CommonInstances common) {
        StockMarketNetworkPacket.setBackend(common);
    }
    public static void setBackend(StockMarketModBackend.ClientInstances common) {
        StockMarketNetworkPacket.setBackend(common);
    }

    public final MarketPriceStream MARKET_PRICE_STREAM = (MarketPriceStream) StreamSystem.register(new MarketPriceStream());
    public final PluginRuntimeDataStream PLUGIN_RUNTIME_DATA_STREAM = (PluginRuntimeDataStream) StreamSystem.register(new PluginRuntimeDataStream());
    /**
     * Master-wide plugin timing feed for the Plugin Management screen's
     * profiler bar (T-137). Trust- and admin-gated in the same manner as
     * {@link #PLUGIN_RUNTIME_DATA_STREAM}; broadcasts one full snapshot every
     * 500&nbsp;ms.
     */
    public final PluginPerformanceStream PLUGIN_PERFORMANCE_STREAM = (PluginPerformanceStream) StreamSystem.register(new PluginPerformanceStream());
    public final ActiveOrdersStream ACTIVE_ORDERS_STREAM = (ActiveOrdersStream) StreamSystem.register(new ActiveOrdersStream());
    public final net.kroia.stockmarket.networking.stream.InvestmentAccountStream INVESTMENT_ACCOUNT_STREAM = (net.kroia.stockmarket.networking.stream.InvestmentAccountStream) StreamSystem.register(new net.kroia.stockmarket.networking.stream.InvestmentAccountStream()); // SM-433

    public final MarketPriceHistoryRequest MARKET_PRICE_HISTORY_REQUEST = (MarketPriceHistoryRequest) AsynchronousRequestResponseSystem.register(new MarketPriceHistoryRequest());
    public final MarketsRequest MARKETS_REQUEST = (MarketsRequest) AsynchronousRequestResponseSystem.register(new MarketsRequest());
    public final CreateOrderRequest CREATE_ORDER_REQUEST = (CreateOrderRequest) AsynchronousRequestResponseSystem.register(new CreateOrderRequest());
    public final ActiveOrdersRequest ACTIVE_ORDERS_REQUEST = (ActiveOrdersRequest) AsynchronousRequestResponseSystem.register(new ActiveOrdersRequest());
    public final ServerTimeRequest SERVER_TIME_REQUEST = (ServerTimeRequest) AsynchronousRequestResponseSystem.register(new ServerTimeRequest());
    public final OrderbookVolumeRequest ORDERBOOK_VOLUME_REQUEST = (OrderbookVolumeRequest) AsynchronousRequestResponseSystem.register(new OrderbookVolumeRequest());
    public final PluginListRequest PLUGIN_LIST_REQUEST = (PluginListRequest) AsynchronousRequestResponseSystem.register(new PluginListRequest());
    public final PluginSettingsRequest PLUGIN_SETTINGS_REQUEST = (PluginSettingsRequest) AsynchronousRequestResponseSystem.register(new PluginSettingsRequest());
    public final PluginReorderRequest PLUGIN_REORDER_REQUEST = (PluginReorderRequest) AsynchronousRequestResponseSystem.register(new PluginReorderRequest());
    public final PluginCustomSettingsRequest PLUGIN_CUSTOM_SETTINGS_REQUEST = (PluginCustomSettingsRequest) AsynchronousRequestResponseSystem.register(new PluginCustomSettingsRequest());
    public final PluginSubscriptionRequest PLUGIN_SUBSCRIPTION_REQUEST = (PluginSubscriptionRequest) AsynchronousRequestResponseSystem.register(new PluginSubscriptionRequest());
    public final PlayerPreferencesGetRequest PLAYER_PREFERENCES_GET_REQUEST = (PlayerPreferencesGetRequest) AsynchronousRequestResponseSystem.register(new PlayerPreferencesGetRequest());
    public final PlayerPreferencesUpdateRequest PLAYER_PREFERENCES_UPDATE_REQUEST = (PlayerPreferencesUpdateRequest) AsynchronousRequestResponseSystem.register(new PlayerPreferencesUpdateRequest());
    public final CancelOrderRequest CANCEL_ORDER_REQUEST = (CancelOrderRequest) AsynchronousRequestResponseSystem.register(new CancelOrderRequest());
    // SM-433: investment accounts
    public final InvestmentTransferRequest INVESTMENT_TRANSFER_REQUEST = (InvestmentTransferRequest) AsynchronousRequestResponseSystem.register(new InvestmentTransferRequest());
    public final InvestmentOrderRequest INVESTMENT_ORDER_REQUEST = (InvestmentOrderRequest) AsynchronousRequestResponseSystem.register(new InvestmentOrderRequest());
    public final InvestmentSnapshotRequest INVESTMENT_SNAPSHOT_REQUEST = (InvestmentSnapshotRequest) AsynchronousRequestResponseSystem.register(new InvestmentSnapshotRequest());
    public final net.kroia.stockmarket.networking.request.InvestmentLimitOrderRequest INVESTMENT_LIMIT_ORDER_REQUEST = (net.kroia.stockmarket.networking.request.InvestmentLimitOrderRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.InvestmentLimitOrderRequest()); // SM-434
    public final net.kroia.stockmarket.networking.request.InvestmentHistoryRequest INVESTMENT_HISTORY_REQUEST = (net.kroia.stockmarket.networking.request.InvestmentHistoryRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.InvestmentHistoryRequest()); // SM-435
    public final net.kroia.stockmarket.networking.request.InvestmentStatisticsRequest INVESTMENT_STATISTICS_REQUEST = (net.kroia.stockmarket.networking.request.InvestmentStatisticsRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.InvestmentStatisticsRequest()); // SM-435
    public final net.kroia.stockmarket.networking.request.InvestmentSettingsRequest INVESTMENT_SETTINGS_REQUEST = (net.kroia.stockmarket.networking.request.InvestmentSettingsRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.InvestmentSettingsRequest()); // SM-436
    public final net.kroia.stockmarket.networking.request.InvestmentAdminRequest INVESTMENT_ADMIN_REQUEST = (net.kroia.stockmarket.networking.request.InvestmentAdminRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.InvestmentAdminRequest()); // SM-443
    // SM-462: indices
    public final net.kroia.stockmarket.networking.request.IndexListRequest INDEX_LIST_REQUEST = (net.kroia.stockmarket.networking.request.IndexListRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.IndexListRequest());
    public final net.kroia.stockmarket.networking.request.IndexAdminRequest INDEX_ADMIN_REQUEST = (net.kroia.stockmarket.networking.request.IndexAdminRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.IndexAdminRequest());
    public final net.kroia.stockmarket.networking.request.IndexTradeRequest INDEX_TRADE_REQUEST = (net.kroia.stockmarket.networking.request.IndexTradeRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.IndexTradeRequest());
    public final net.kroia.stockmarket.networking.request.MarketSeriesRequest MARKET_SERIES_REQUEST = (net.kroia.stockmarket.networking.request.MarketSeriesRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.MarketSeriesRequest()); // SM-450
    public final OrderHistoryRequest ORDER_HISTORY_REQUEST = (OrderHistoryRequest) AsynchronousRequestResponseSystem.register(new OrderHistoryRequest());
    public final TransactionHistoryRequest TRANSACTION_HISTORY_REQUEST = (TransactionHistoryRequest) AsynchronousRequestResponseSystem.register(new TransactionHistoryRequest());
    public final PresetUpdateRequest PRESET_UPDATE_REQUEST = (PresetUpdateRequest) AsynchronousRequestResponseSystem.register(new PresetUpdateRequest());
    /** SM-470: counts and open interest of the indices (admin screens). */
    public final net.kroia.stockmarket.networking.request.IndexStatsRequest INDEX_STATS_REQUEST = (net.kroia.stockmarket.networking.request.IndexStatsRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.IndexStatsRequest());
    /** SM-465: preset indices (templates of the Create Index tab). */
    public final net.kroia.stockmarket.networking.request.IndexPresetRequest INDEX_PRESET_REQUEST = (net.kroia.stockmarket.networking.request.IndexPresetRequest) AsynchronousRequestResponseSystem.register(new net.kroia.stockmarket.networking.request.IndexPresetRequest());
    public final PluginCreateRequest PLUGIN_CREATE_REQUEST = (PluginCreateRequest) AsynchronousRequestResponseSystem.register(new PluginCreateRequest());
    public final PluginDeleteRequest PLUGIN_DELETE_REQUEST = (PluginDeleteRequest) AsynchronousRequestResponseSystem.register(new PluginDeleteRequest());
    /** SM-329: reads/sets the master's plugin manager logger switch (checkbox on the Plugin management screen). */
    public final PluginManagerLoggerRequest PLUGIN_MANAGER_LOGGER_REQUEST = (PluginManagerLoggerRequest) AsynchronousRequestResponseSystem.register(new PluginManagerLoggerRequest());
    public final PlaceInterMarketOrderRequest PLACE_INTER_MARKET_ORDER_REQUEST = (PlaceInterMarketOrderRequest) AsynchronousRequestResponseSystem.register(new PlaceInterMarketOrderRequest());
    public final CancelInterMarketOrderRequest CANCEL_INTER_MARKET_ORDER_REQUEST = (CancelInterMarketOrderRequest) AsynchronousRequestResponseSystem.register(new CancelInterMarketOrderRequest());
    public final GetAvailablePairsRequest GET_AVAILABLE_PAIRS_REQUEST = (GetAvailablePairsRequest) AsynchronousRequestResponseSystem.register(new GetAvailablePairsRequest());
    /** GET/SET of the server's settings.json for the master-only "Mod Settings" admin screen. */
    public final ModSettingsRequest MOD_SETTINGS_REQUEST = (ModSettingsRequest) AsynchronousRequestResponseSystem.register(new ModSettingsRequest());
    /** Paginated newest-first news history pages for the newspaper screen (T-073, not admin-gated). */
    public final NewsHistoryRequest NEWS_HISTORY_REQUEST = (NewsHistoryRequest) AsynchronousRequestResponseSystem.register(new NewsHistoryRequest());
    /** Admin-gated news operations (RELOAD/TRIGGER/LIST/STOP) for commands + plugin GUI (T-076). */
    public final NewsAdminRequest NEWS_ADMIN_REQUEST = (NewsAdminRequest) AsynchronousRequestResponseSystem.register(new NewsAdminRequest());
    /** Hash-batched published news-picture fetch for the client picture cache (T-089, not admin-gated, rate-limited). */
    public final NewsPictureRequest NEWS_PICTURE_REQUEST = (NewsPictureRequest) AsynchronousRequestResponseSystem.register(new NewsPictureRequest());
    /** Slave → master pull of cached placeholder values (market + trusted-slave player values); not client-callable. */
    public final PlaceholderSnapshotRequest PLACEHOLDER_SNAPSHOT_REQUEST = (PlaceholderSnapshotRequest) AsynchronousRequestResponseSystem.register(new PlaceholderSnapshotRequest());

    //public final MarketSettingsGetRequest MARKET_SETTINGS_GET_REQUEST = (MarketSettingsGetRequest) AsynchronousRequestResponseSystem.register(new MarketSettingsGetRequest());


    public StockMarketNetworking()
    {
        super(BankSystemMod.MOD_ID, "stockmarket_channel");

        setupClientReceiverPackets();
        setupServerReceiverPackets();
        setupServerServerPackets();

        AsyncMarket.setupNetworkPacket();
        AsyncMarketManager.setupNetworkPacket();
        AsyncPresetManager.setupNetworkPacket();
        AsyncStockMarketCommandHandler.setupNetworkPacket();

        this.setupARRS(); // Setup the Asynchronous Request Response System (ARRS)
        this.setupStreamSystem();
    }

    @Override
    public void setupClientReceiverPackets() {
        registerS2C(PlayerJoinSyncPacket.TYPE, PlayerJoinSyncPacket.STREAM_CODEC);
        registerS2C(OpenUIPacket.TYPE, OpenUIPacket.STREAM_CODEC);
        // SM-310: market-changed broadcast (added/removed/opened/closed/maintenance). The default
        // registerS2C overload also registers the packet with the MultiServerPacketRegistry,
        // enabling the master→slave relay used to reach players connected to slave servers.
        registerS2C(MarketChangedPacket.TYPE, MarketChangedPacket.STREAM_CODEC);
        // News-published broadcast (T-073). Same registration shape as
        // MarketChangedPacket: registerS2C also registers the packet with the
        // MultiServerPacketRegistry, enabling the master→slave relay used to
        // reach players connected to slave servers.
        registerS2C(NewsPublishedPacket.TYPE, NewsPublishedPacket.STREAM_CODEC);
        // Live slave-trust update (T-126). Broadcast from the slave to every
        // connected client once the slave→master handshake completes and the
        // trust cache is filled with the master's authoritative answer. Purely
        // slave→client on this JVM — no master↔slave relay is required, but
        // the standard 2-arg registerS2C still registers a no-op forward
        // handler which is harmless.
        registerS2C(SlaveTrustSyncPacket.TYPE, SlaveTrustSyncPacket.STREAM_CODEC);
        // T-140: master-owned client settings pushed after an admin SET. The default
        // registerS2C also registers the master→slave relay, so slave players get it too.
        registerS2C(ClientSettingsSyncPacket.TYPE, ClientSettingsSyncPacket.STREAM_CODEC);
        // SM-435: investment chat lines; registerS2C also registers the master->slave relay (never sent to a client)
        registerS2C(net.kroia.stockmarket.investment.InvestmentMessagePacket.TYPE, net.kroia.stockmarket.investment.InvestmentMessagePacket.STREAM_CODEC);
    }

    @Override
    public void setupServerReceiverPackets() {
        registerC2S(UpdateStockMarketDisplayConfigPacket.TYPE, UpdateStockMarketDisplayConfigPacket.STREAM_CODEC);
        registerC2S(UpdateDisplayViewportPacket.TYPE, UpdateDisplayViewportPacket.STREAM_CODEC);
        // SM-313: open the trade screen on a market (StockMarketClientIntegration), handled by the player's own server
        registerC2S(OpenTradeScreenPacket.TYPE, OpenTradeScreenPacket.STREAM_CODEC);
    }

    @Override
    public void setupServerServerPackets() {
        // Master→slave villager-trade price table broadcast (pure S2S packet:
        // registered only with the MultiServerPacketRegistry, never with a
        // client/server receiver).
        registerS2S(VillagerTradePriceTablePacket.TYPE, VillagerTradePriceTablePacket.STREAM_CODEC);
        // Master→slave runtime trust-toggle push (T-128). Fired from the
        // master's subscriber to BankSystem's TRUST_CHANGED event; the slave
        // handler refreshes SlaveTrustCache and — if the value flipped —
        // re-broadcasts SlaveTrustSyncPacket to every connected client so their
        // gated UI transitions to the correct state within a tick, without a
        // reconnect.
        registerS2S(TrustFlagUpdatePacket.TYPE, TrustFlagUpdatePacket.STREAM_CODEC);
    }
}
