package net.kroia.stockmarket.screen;

import net.kroia.stockmarket.screen.uiElements.WrappedText;
import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.screen.custom.BankAccountSelectionScreen;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.ScreenNotice;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.networking.client_server.streaming.StreamSystem;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.api.integration.StockMarketClientIntegration;
import net.kroia.stockmarket.client.company.ShareVisualHelpers;
import net.kroia.stockmarket.screen.investment.InvestmentTab;
import net.kroia.stockmarket.screen.uiElements.FavoritesBar;
import net.kroia.stockmarket.screen.uiElements.OrderHistoryPanel;
import net.kroia.stockmarket.screen.uiElements.PairSelectorWidget;
import net.kroia.stockmarket.screen.uiElements.PendingOrdersPanel;
import net.kroia.stockmarket.screen.uiElements.TransactionHistoryPanel;
import net.kroia.stockmarket.screen.uiElements.trading_panel.InterMarketTradingPanel;
import net.kroia.stockmarket.screen.uiElements.trading_panel.TradingPanel;
import net.kroia.stockmarket.screen.widgets.OrderbookVolumeHistogram;
import net.kroia.stockmarket.screen.widgets.OrderMarkerOverlay;
import net.kroia.stockmarket.api.market.IPriceDataProvider;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.networking.stream.MarketPriceStream;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.networking.request.CancelOrderRequest;
import net.kroia.stockmarket.networking.request.CreateOrderRequest;
import net.kroia.stockmarket.networking.request.PlaceInterMarketOrderRequest;
import net.kroia.stockmarket.stockmarket.market.core.order.InterMarketOrder;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.stockmarket.marketmanager.PlayerPreferences;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;


public class TradeScreen extends StockMarketGuiScreen {

    private static class Texts{
        private static final String PREFIX = "gui."+ StockMarketMod.MOD_ID + ".trade_screen.";
        private static final Component TITLE = Component.translatable(PREFIX +"title");
        private static final Component MARKET_CLOSED = Component.translatable(PREFIX +"market_closed");
        private static final Component MAINTENANCE = Component.translatable(PREFIX +"maintenance");
        private static final Component ACCOUNT_FROZEN = Component.translatable(PREFIX +"account_frozen"); // SM-429
        // T-158: trading-hours / clock line ("Trading hours %s-%s" or "24h", then "%s (in-game|server)")
        private static final String TRADING_HOURS = PREFIX + "trading_hours";
        private static final String TRADING_HOURS_ALWAYS = PREFIX + "trading_hours_always";
        private static final String CLOCK_INGAME = PREFIX + "clock_ingame";
        private static final String CLOCK_SERVER = PREFIX + "clock_server";
        private static final Component MONEY_MODE = Component.translatable(PREFIX + "mode_money");
        private static final Component PAIR_MODE = Component.translatable(PREFIX + "mode_pair");
        private static final Component NEWS = Component.translatable(PREFIX + "news");
        // SM-439: root tabs
        private static final Component ROOT_TAB_TRADING = Component.translatable(PREFIX + "root_tab_trading");
        private static final Component ROOT_TAB_INVESTMENTS = Component.translatable(PREFIX + "root_tab_investments");
        // T-159: titles of the order tabs below the chart
        private static final Component TAB_PENDING_ORDERS = Component.translatable(PREFIX + "tab_pending_orders");
        private static final Component TAB_MY_HISTORY = Component.translatable(PREFIX + "tab_my_history");
        private static final Component TAB_MARKET_TRADES = Component.translatable(PREFIX + "tab_market_trades");
        // T-155: labels for the shared Commodities/Companies market-group segmented
        // control. Reuse the existing pair_selector tab lang keys (same wording).
        static final Component GROUP_COMMODITIES = Component.translatable("gui.stockmarket.pair_selector.tab.commodities");
        static final Component GROUP_COMPANIES = Component.translatable("gui.stockmarket.pair_selector.tab.companies");
        private static final Component NEWS_TOOLTIP = Component.translatable(PREFIX + "news.tooltip");
        // T-131: tooltip for the bank-account selector button in the top row.
        private static final Component SELECT_ACCOUNT_TOOLTIP = Component.translatable(PREFIX + "select_account.tooltip");
        // T-123 (untrusted slave gate) — shared with every other mutating screen.
        // T-125: the banner text is split into three lang keys so ModUtilities'
        // (single-line) Label widget can render the message across three stacked
        // rows and fit narrow trading-panel widths without overflow.
        static final Component UNTRUSTED_SLAVE_BANNER_LINE1 = Component.translatable("gui.stockmarket.untrusted_slave.banner_line1");
        static final Component UNTRUSTED_SLAVE_BANNER_LINE2 = Component.translatable("gui.stockmarket.untrusted_slave.banner_line2");
        static final Component UNTRUSTED_SLAVE_BANNER_LINE3 = Component.translatable("gui.stockmarket.untrusted_slave.banner_line3");
        static final Component UNTRUSTED_SLAVE_TOOLTIP = Component.translatable("gui.stockmarket.untrusted_slave.tooltip");
    }

    // Color for the active mode toggle button
    private static final int MODE_BUTTON_SELECTED_COLOR = net.kroia.modutilities.gui.GuiColors.SELECTED;
    // Color for the inactive mode toggle button (default button color)
    private static final int MODE_BUTTON_DEFAULT_COLOR = Button.DEFAULT_BACKGROUND_COLOR;



    private final FavoritesBar favoritesBar;
    private final CandlestickChart candlestickChart;
    private final OrderMarkerOverlay orderMarkerOverlay;
    private final OrderbookVolumeHistogram orderbookVolumeHistogram;
    private final TradingPanel tradingPanel;
    private final InterMarketTradingPanel interMarketTradingPanel;
    private final TabElement ordersTabElement;
    private final PendingOrdersPanel pendingOrdersPanel;
    private final OrderHistoryPanel orderHistoryPanel;
    private final TransactionHistoryPanel transactionHistoryPanel;
    private final Label marketClosedLabel;
    /**
     * T-158: always-visible line between the market selector and the trading panel showing
     * the displayed market's trading window and the master's trading clock, e.g.
     * "Trading hours 08:00-18:00 · 14:32 (in-game)" or "24h · 14:32 (server)".
     * Empty until the first market price stream update delivered the status.
     */
    private final Label tradingHoursLabel;
    /**
     * T-158: one-shot {@link ClientMarket#isUnderMaintenanceAsync()} results per market, used only while
     * the market's price stream has not delivered a {@link MarketPriceStream.TradingStatus} yet
     * (first ~100 ms after subscribing, or after the stream stopped). Keeps the "Under Maintenance"
     * banner exact on screen open. An entry is dropped as soon as stream data is available.
     */
    private final java.util.Map<ItemID, Boolean> maintenanceFallback = new java.util.HashMap<>();
    /** T-158: last trading state applied to the panels / banner; UI is only touched on change. */
    private @Nullable MarketSettings.TradingState appliedTradingState = null;
    /** SM-429: selected bank account is frozen (from BankAccountData.frozen, refreshed with the balances); blocks the buy/sell buttons. */
    private boolean selectedAccountFrozen = false;
    /** SM-429: frozen flag last applied to the panels / banner. */
    private boolean appliedAccountFrozen = false;
    /** SM-354: maintenance close reason (translation key, "" = none) last applied to the banner. */
    private String appliedMaintenanceReason = "";
    /**
     * T-123 / T-125 (untrusted slave gate): banner shown across the top of the
     * trading area when the client is connected to a slave that the master
     * does NOT currently trust. The banner text explains the situation and
     * points at {@code /banksystem trust <slaveID>}. Enabled iff
     * {@link StockMarketGuiScreen#isUntrustedSlave()} is true at construction —
     * the trust flag is only refreshed at player join, so no live update
     * needed (see {@code ClientSettings.slaveTrusted} Javadoc).
     * <p>
     * T-125: ModUtilities' {@link Label} widget renders a single line only.
     * The banner is therefore rendered as three stacked labels sharing the
     * width of the (hidden) {@code tradingPanel} so the long text fits inside
     * the narrow buy/sell button column without horizontal overflow.
     */
    private final WrappedText untrustedSlaveBanner1;
    private final WrappedText untrustedSlaveBanner2;
    private final WrappedText untrustedSlaveBanner3;
    private @Nullable UUID activeOrdersStreamID = null;
    /** SM-551: true once the active-orders stream answered. */
    private boolean ordersReceived = false;
    /** SM-550: whether a trade screen is open (a result then shows on it, else in the chat). */
    private static volatile boolean screenOpen = false;
    private @Nullable ItemID currentMarketID = null;
    private int selectedBankAccountNr = -1;

    /**
     * T-131 (Bug B fix): cache of the most recent order lists pushed by the
     * {@code ActiveOrdersStream}. That stream is scoped server-side ONLY by the
     * executor player's UUID, so it delivers every pending order the player owns
     * across ALL of their bank accounts. This screen must show only the orders that
     * belong to the currently selected trading account ({@link #selectedBankAccountNr}).
     * Caching the raw lists lets us re-apply the per-account filter immediately when
     * the selected account changes (see {@link #applySelectedBankAccount}) instead of
     * waiting for the next stream push (which only fires when the order set changes).
     */
    private List<Order> lastStreamedOrders = new java.util.ArrayList<>();
    private List<InterMarketOrder> lastStreamedInterMarketOrders = new java.util.ArrayList<>();

    // Mode toggle: Item/Money vs Item/Item
    private final Button moneyModeButton;
    private final Button pairModeButton;
    // Opens the newspaper screen (T-074)
    private final Button newsButton;
    /**
     * T-131: bank-account selector button on its own dedicated full-width row at
     * the top of the right panel. Reuses
     * BankSystem's {@link BankAccountSelectionScreen.AccountButton} widget (shows
     * the selected account's icon + name). Clicking opens the shared
     * {@link BankAccountSelectionScreen} popup so the player can choose which bank
     * account funds their orders (money spent on buys, items received/sold). The
     * chosen account drives both the order pipeline ({@link #selectedBankAccountNr})
     * and the balances shown in the trading panel. Disabled on untrusted slaves
     * (T-123) — no order can be placed there anyway.
     */
    private final BankAccountSelectionScreen.AccountButton selectAccountButton;
    private final PairSelectorWidget pairSelectorWidget;
    private boolean isPairMode = false;

    /**
     * T-155: shared Commodities/Companies market-group filter, rendered as a two-button
     * segmented control placed directly below the mode buttons and visible in BOTH
     * money and pair modes. Selecting a group filters the item list in both paths: the
     * {@link FavoritesBar} (money mode) and the {@link PairSelectorWidget} dropdown
     * (pair mode) both read the shared group state. A lightweight pair of
     * {@link Button}s is used rather than {@link TabElement} because this is a
     * filter-only control with no per-tab content panel — TabElement always renders a
     * content area, which would waste the selector's vertical space. The active group
     * is highlighted with {@link #MODE_BUTTON_SELECTED_COLOR}. Group state itself lives
     * in the session-static {@link PairSelectorWidget.Tab} so the choice persists across
     * mode switches and dropdown opens.
     */
    private final Button groupCommoditiesButton;
    private final Button groupCompaniesButton;
    /** T-155: the currently active shared market group. */
    private PairSelectorWidget.Tab activeMarketGroup = PairSelectorWidget.getActiveTab();

    // Pair mode state: tracks the "have" and "want" markets for cross-rate calculation
    private @Nullable ItemID pairHaveMarketID = null;
    private @Nullable ItemID pairWantMarketID = null;

    /**
     * SM-304: market count the market lists were last built from. tick() refreshes the lists when the
     * cache size differs, for adds this screen was not told about (e.g. while a popup covered it).
     */
    private int knownMarketCount = 0;

    /**
     * Issue #81: markets whose (ref-counted) price stream THIS screen currently holds one
     * subscription on. Never call subscribe/unsubscribe directly — use
     * {@link #syncPriceSubscriptions()} so each market is held at most once.
     */
    private final Set<ItemID> subscribedMarketIDs = new HashSet<>();

    /**
     * SM-439: root tabs of the screen. Tab 0 "Trading" holds all the trade widgets ({@link #tradingTab}); tab 1
     * "Investments" ({@link InvestmentTab}, SM-486) exists only while the investment feature is on. The TabElement
     * keeps only the selected tab attached, so the Trading tab's streams are paused by {@link #tradingActive}.
     */
    private final TabElement rootTabs = new TabElement();
    private final Frame tradingTab = new Frame();
    private final InvestmentTab investmentsTab = new InvestmentTab();
    private boolean investmentsTabShown = false;
    private int lastRootTab = 0;
    /** SM-497: the root tab the player last picked, kept while the client runs. Not set by {@link #selectInvestmentsTab()} (tests). */
    private static int rememberedRootTab = 0;
    private boolean programmaticSelect = false;
    private long lastInvestmentCheckMs = 0;
    private static final int ROOT_TAB_TITLE_HEIGHT = 16;
    /** SM-439: false while another root tab is selected: no active-orders stream, no price subscriptions, no tick work. */
    private boolean tradingActive = true;

    // Trading currency ID cached for balance lookups
    private @Nullable ItemID tradingCurrencyID = null;

    // Timer for periodic balance and price refresh
    private long lastBalanceRefreshMs = 0;
    private static final long BALANCE_REFRESH_INTERVAL_MS = 2000;
    private long lastPriceRefreshMs = 0;
    private static final long PRICE_REFRESH_INTERVAL_MS = 500;

    /**
     * @param preselect market to open on (SM-313, e.g. from BankSystem's company screen), or null for the
     *                  last used market. Ignored if it is not in the market list.
     */
    public TradeScreen(@Nullable ItemID preselect)
    {
        super(Texts.TITLE);
        screenOpen = true;

        // Mode toggle buttons
        moneyModeButton = new Button(Texts.MONEY_MODE.getString(), () -> setMode(false));
        moneyModeButton.setTextFontScale(0.8f);
        moneyModeButton.setBackgroundColor(MODE_BUTTON_SELECTED_COLOR);

        pairModeButton = new Button(Texts.PAIR_MODE.getString(), () -> setMode(true));
        pairModeButton.setTextFontScale(0.8f);
        pairModeButton.setBackgroundColor(MODE_BUTTON_DEFAULT_COLOR);

        // News button: opens the newspaper screen (returns here on close)
        newsButton = new Button(Texts.NEWS.getString(), () -> setScreen(new NewsScreen(this)));
        newsButton.setTextFontScale(0.8f);
        newsButton.setHoverTooltipSupplier(Texts.NEWS_TOOLTIP::getString);

        // T-131: bank-account selector. Reuses BankSystem's AccountButton (icon +
        // account name). Clicking opens the shared BankAccountSelectionScreen popup.
        // FR-002 (wired 2026-07-19): the popup now uses BankSystem's 6-arg
        // "gray-out locked accounts" constructor. It lists EVERY account the player
        // owns, but accounts where the player lacks BOTH DEPOSIT and WITHDRAW are
        // rendered grayed-out and non-clickable with an "insufficient rights" tooltip
        // (BankSystem-side lang key), instead of the previous WITHDRAW-only list +
        // selection-time rejection. The DEPOSIT|WITHDRAW AND-filter is expressed with
        // requireAllPermissions=true, showLockedAccounts=true (see the setOnFallingEdge
        // call below). This depends on BankSystem's FR-002 API at the unchanged runtime
        // version 1.21.1-2.0.4; the Loom remap cache was cleared so the fresh jar
        // carrying that constructor is picked up at runtime.
        selectAccountButton = new BankAccountSelectionScreen.AccountButton();
        // Fix 1 (T-131 follow-up): the reused BankSystem AccountButton renders the
        // account name in an internal (private) Label child at the default 1.0 font
        // scale. ModUtilities exposes no auto-fit / truncate API, and
        // AccountButton.setTextFontScale() only retargets the button's own (empty,
        // orphaned) label — NOT the account-name label — so it has no visible effect.
        // Reach the account-name Label through the public getChilds() API and scale
        // its text. The selector now occupies its own dedicated full-width top row
        // (see updateLayout), so a modest 0.9 scale leaves plenty of room for typical
        // account names while keeping a small safety margin for longer ones. The icon
        // child is an ItemView (not a Label), so it is left untouched and stays
        // visible. The Label instance is stable across setAccountData() calls (which
        // only call setText), so scaling it once here is sufficient.
        for (GuiElement child : selectAccountButton.getChilds()) {
            if (child instanceof Label) {
                child.setTextFontScale(0.9f);
            }
        }
        selectAccountButton.setHoverTooltipSupplier(Texts.SELECT_ACCOUNT_TOOLTIP::getString);
        // FR-002 6-arg overload: gray-out mode with a DEPOSIT|WITHDRAW AND-filter.
        //  - permissionFilter      = DEPOSIT | WITHDRAW bit mask. Combining the two
        //                            enum bit values with OR is the idiomatic way to
        //                            build a multi-bit mask in BankSystem (mirrors how
        //                            the old call passed BankPermission.WITHDRAW.getValue()
        //                            and how BankPermission itself ORs bits, e.g.
        //                            getSelfOwnerPermissions()). No magic numbers.
        //  - requireAllPermissions = true  → AND semantics: an account is "tradeable"
        //                            only if the player holds BOTH bits.
        //  - showLockedAccounts    = true  → list every account, but grays out + makes
        //                            non-clickable the ones failing the AND-filter, with
        //                            an "insufficient rights" hover tooltip.
        // Because locked accounts are non-clickable, onBankAccountSelected now only ever
        // fires for tradeable accounts; its playerCanTrade re-check is retained as
        // defense-in-depth (see that method's Javadoc).
        selectAccountButton.setOnFallingEdge(() ->
                setScreen(new BankAccountSelectionScreen(this, getThisPlayerUUID(),
                        this::onBankAccountSelected,
                        BankPermission.DEPOSIT.getValue() | BankPermission.WITHDRAW.getValue(),
                        true,   // requireAllPermissions: AND (needs BOTH deposit+withdraw)
                        true))); // showLockedAccounts: gray out non-tradeable accounts

        // Pair selector widget (hidden by default in money mode)
        pairSelectorWidget = new PairSelectorWidget(this::onPairSelected);
        pairSelectorWidget.setEnabled(false);

        // T-155: shared Commodities/Companies group filter (segmented control).
        // Shown in both modes just below the mode buttons. Clicking a group updates
        // the shared session state and re-filters both the FavoritesBar (money mode)
        // and the PairSelectorWidget dropdown (pair mode). Labels are set (with counts)
        // by refreshMarketGroupButtons().
        groupCommoditiesButton = new Button(Texts.GROUP_COMMODITIES.getString(),
                () -> setMarketGroup(PairSelectorWidget.Tab.COMMODITIES));
        groupCommoditiesButton.setTextFontScale(0.8f);
        groupCompaniesButton = new Button(Texts.GROUP_COMPANIES.getString(),
                () -> setMarketGroup(PairSelectorWidget.Tab.COMPANIES));
        groupCompaniesButton.setTextFontScale(0.8f);

        favoritesBar = new FavoritesBar(this::switchMarket);
        candlestickChart = new CandlestickChart();
        candlestickChart.setMarket(null);

        // Order marker overlay for draggable limit order lines on the chart
        orderMarkerOverlay = new OrderMarkerOverlay();
        candlestickChart.addOverlay(orderMarkerOverlay);
        orderMarkerOverlay.setOnCancelOrder(this::onCancelOrderFromChart);
        orderMarkerOverlay.setOnMoveOrder(this::onMoveOrderFromChart);
        orderMarkerOverlay.setOnCancelInterMarketOrder(this::onCancelInterMarketOrderFromChart);
        orderMarkerOverlay.setOnMoveInterMarketOrder(this::onMoveInterMarketOrderFromChart);

        orderbookVolumeHistogram = new OrderbookVolumeHistogram(candlestickChart);
        tradingPanel = new TradingPanel(this::onBuyMarket, this::onSellMarket, this::onBuyLimit, this::onSellLimit);

        // Inter-market trading panel for pair mode (replaces regular trading panel)
        interMarketTradingPanel = new InterMarketTradingPanel(
                this::onInterMarketBuy, this::onInterMarketSell,
                this::onInterMarketBuyLimit, this::onInterMarketSellLimit);
        interMarketTradingPanel.setEnabled(false);

        // T-158: text is switched between "Market Closed" / "Under Maintenance" by updateTradingStatusUI().
        marketClosedLabel = new Label(Texts.MAINTENANCE.getString());
        marketClosedLabel.setAlignment(Label.Alignment.CENTER);
        marketClosedLabel.setTextColor(net.kroia.modutilities.gui.GuiColors.ERROR_TEXT);
        marketClosedLabel.setTextFontScale(1.5f);
        // SM-429: no ellipsis here. Label.setEllipsisEnabled(true) cuts the text to "..." and turns the auto-scroll off,
        // so a long banner text (maintenance reason, frozen account) would be cut instead of scrolling.
        marketClosedLabel.setEllipsisEnabled(false);
        marketClosedLabel.setEnabled(false);

        // T-158: trading hours + clock, always visible (same layout for every market).
        // Small font; if the text is still wider than the right panel the Label auto-scrolls.
        tradingHoursLabel = new Label("");
        tradingHoursLabel.setAlignment(Label.Alignment.CENTER);
        tradingHoursLabel.setTextFontScale(0.7f);
        tradingHoursLabel.setPadding(0);

        // T-123 / T-125 (untrusted slave gate): a red info banner shown across
        // the top of the trading area when the master does NOT trust this
        // slave. Renders in the same "market blocked" idiom as the market-closed
        // label (red, centered). T-125 splits the message into three stacked
        // labels because ModUtilities' Label is single-line only and the long
        // trust-explanation would otherwise overflow the narrow trading panel.
        untrustedSlaveBanner1 = new WrappedText(Texts.UNTRUSTED_SLAVE_BANNER_LINE1.getString());
        untrustedSlaveBanner1.setTextColor(net.kroia.modutilities.gui.GuiColors.ERROR_TEXT);
        untrustedSlaveBanner1.setTextFontScale(0.7f);
        untrustedSlaveBanner1.setEnabled(isUntrustedSlave());

        untrustedSlaveBanner2 = new WrappedText(Texts.UNTRUSTED_SLAVE_BANNER_LINE2.getString());
        untrustedSlaveBanner2.setTextColor(net.kroia.modutilities.gui.GuiColors.ERROR_TEXT);
        untrustedSlaveBanner2.setTextFontScale(0.7f);
        untrustedSlaveBanner2.setEnabled(isUntrustedSlave());

        untrustedSlaveBanner3 = new WrappedText(Texts.UNTRUSTED_SLAVE_BANNER_LINE3.getString());
        untrustedSlaveBanner3.setTextColor(net.kroia.modutilities.gui.GuiColors.ERROR_TEXT);
        untrustedSlaveBanner3.setTextFontScale(0.7f);
        untrustedSlaveBanner3.setEnabled(isUntrustedSlave());

        // Orders tab element with pending orders, order history, and market trades
        pendingOrdersPanel = new PendingOrdersPanel();
        pendingOrdersPanel.setOnMarketSwitch(this::switchMarket);
        orderHistoryPanel = new OrderHistoryPanel();
        transactionHistoryPanel = new TransactionHistoryPanel();
        ordersTabElement = new TabElement();
        ordersTabElement.addTab(Texts.TAB_PENDING_ORDERS.getString(), pendingOrdersPanel);
        ordersTabElement.addTab(Texts.TAB_MY_HISTORY.getString(), orderHistoryPanel);
        ordersTabElement.addTab(Texts.TAB_MARKET_TRADES.getString(), transactionHistoryPanel);

        tradingTab.addChild(moneyModeButton);
        tradingTab.addChild(pairModeButton);
        tradingTab.addChild(newsButton);
        tradingTab.addChild(selectAccountButton);
        tradingTab.addChild(groupCommoditiesButton);
        tradingTab.addChild(groupCompaniesButton);
        tradingTab.addChild(favoritesBar);
        tradingTab.addChild(pairSelectorWidget);
        tradingTab.addChild(candlestickChart);
        tradingTab.addChild(orderbookVolumeHistogram);
        tradingTab.addChild(tradingPanel);
        tradingTab.addChild(interMarketTradingPanel);
        tradingTab.addChild(marketClosedLabel);
        tradingTab.addChild(tradingHoursLabel);
        tradingTab.addChild(untrustedSlaveBanner1);
        tradingTab.addChild(untrustedSlaveBanner2);
        tradingTab.addChild(untrustedSlaveBanner3);
        tradingTab.addChild(ordersTabElement);

        // SM-439: root tabs; the Investments tab is added by tick() while the feature is on
        tradingTab.setEnableBackground(false);
        rootTabs.setTitleHeight(ROOT_TAB_TITLE_HEIGHT);
        rootTabs.setSelectedTitleHeight(ROOT_TAB_TITLE_HEIGHT);
        rootTabs.setUnselectedTitleHeight(ROOT_TAB_TITLE_HEIGHT - 3);
        rootTabs.addTab(Texts.ROOT_TAB_TRADING.getString(), tradingTab);
        addElement(rootTabs);

        // T-123 (untrusted slave gate): fully lock down every mutating input
        // path on this screen. The server also refuses these operations via
        // NetworkGate — this is the UX side of the same rule.
        if (isUntrustedSlave()) {
            // TradingPanel (money mode) and InterMarketTradingPanel (pair mode)
            // both use setEnabled(false) — ModUtilities hides + skips input
            // dispatch, so the buy/sell/limit buttons become inert.
            tradingPanel.setEnabled(false);
            interMarketTradingPanel.setEnabled(false);
            // Drop the drag/cancel callbacks on the chart overlay so a dragged
            // order line can't be moved and the on-chart cancel button no-ops.
            orderMarkerOverlay.setOnCancelOrder(null);
            orderMarkerOverlay.setOnMoveOrder(null);
            orderMarkerOverlay.setOnCancelInterMarketOrder(null);
            orderMarkerOverlay.setOnMoveInterMarketOrder(null);
            // T-131: no orders can be placed on an untrusted slave, so lock the
            // account selector too (same UX-side gate as the mutating panels).
            selectAccountButton.setEnabled(false);
        }

        // Determine initial market from preferences, fall back to first available
        List<ItemID> markets = getAvailableMarkets();
        PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();

        ItemID initialMarket = pickInitialMarket(preselect, prefs.getLastMarketID(), markets);
        // SM-313: a preselected market opens in its own group tab (applied to the selectors below),
        // so the favorites bar shows it. Set here, not by a switchMarket after init (double subscription).
        if (initialMarket != null && initialMarket.equals(preselect)) {
            activeMarketGroup = ShareVisualHelpers.isCompanyShare(initialMarket)
                    ? PairSelectorWidget.Tab.COMPANIES : PairSelectorWidget.Tab.COMMODITIES;
        }

        if (initialMarket != null) {
            currentMarketID = initialMarket;
            ClientMarket market = getMarket(currentMarketID);
            if (market != null) {
                syncPriceSubscriptions();
                candlestickChart.setMarket(market);
                orderMarkerOverlay.setCurrentMarket(currentMarketID);
                // prefer company displayName if this ItemID is a stamped share (T-147)
                tradingPanel.setItemName(ShareVisualHelpers.getDisplayName(currentMarketID, ClientMarketManager.marketStack(currentMarketID).getHoverName()).getString());
                tradingPanel.setLimitPrice(market.getCurrentMarketRealPrice());
                // T-158: open/closed/maintenance state is applied per tick by updateTradingStatusUI().
            }
            // Update last market in preferences
            prefs.setLastMarketID(currentMarketID);
            StockMarketGuiElement.updatePlayerPreferences(prefs);
        }

        // Restore pair selections from preferences; like the last market, only legs that are still
        // available (T-237: a slave lists no market for an item it cannot resolve)
        if (prefs.getLastPairHaveMarketID() != null && markets.contains(prefs.getLastPairHaveMarketID())) {
            pairHaveMarketID = prefs.getLastPairHaveMarketID();
            pairSelectorWidget.setHaveMarketID(pairHaveMarketID);
        }
        if (prefs.getLastPairWantMarketID() != null && markets.contains(prefs.getLastPairWantMarketID())) {
            pairWantMarketID = prefs.getLastPairWantMarketID();
            pairSelectorWidget.setWantMarketID(pairWantMarketID);
        }

        // SM-551: once the server answered, an empty market list means "No market found"
        getMarketManager().requestMarkets().whenComplete((list, error) -> {
            if (error == null)
                Minecraft.getInstance().execute(favoritesBar::setMarketsLoaded);
        });

        // Build favorites bar with all markets and current selection
        favoritesBar.rebuild(markets, prefs.getFavoriteMarketIDs(), currentMarketID);
        knownMarketCount = markets.size();

        // T-155: apply the shared market group to both selectors and highlight the
        // active segmented-control button (with per-group counts).
        favoritesBar.setActiveGroup(activeMarketGroup);
        pairSelectorWidget.setActiveTab(activeMarketGroup);
        refreshMarketGroupButtons();

        // Load initial history data
        orderHistoryPanel.setCurrentMarketID(currentMarketID);
        orderHistoryPanel.refresh();
        if (currentMarketID != null) {
            transactionHistoryPanel.refresh(currentMarketID);
        }

        getMarketManager().getTradingCurrencyIDAsync().thenAccept(currencyID -> {
            tradingCurrencyID = currencyID;
            if(currentMarketID == null)
                tradingPanel.setCurrencyName("?");
            else
                tradingPanel.setCurrencyName(ClientMarketManager.marketStack(currencyID).getHoverName().getString());
        });

        // Set initial market price on the trading panel
        if (currentMarketID != null) {
            ClientMarket initMarket = getMarket(currentMarketID);
            if (initMarket != null) {
                tradingPanel.setCurrentMarketPrice(initMarket.getCurrentMarketRealPrice());
            }
        }

        // T-131: initialize the selected trading account. Prefer the persisted
        // preference (if it still exists and the player can use it), otherwise fall
        // back to the personal account.
        initializeSelectedBankAccount();

        startActiveOrdersStream();

        // T-158: apply the initial trading state right away (uses the maintenance fallback until
        // the price stream delivers the status; tick() keeps it current afterwards).
        updateTradingStatusUI();
    }


    /**
     * Subscribes to the active orders stream for real-time updates of pending orders. Called on open and when the
     * Trading root tab becomes active again (SM-439).
     */
    private void startActiveOrdersStream()
    {
        activeOrdersStreamID = StreamSystem.startServerToClientStream(
                BACKEND_INSTANCES.NETWORKING.ACTIVE_ORDERS_STREAM,
                (byte) 0,
                data -> {
                    // T-131 (Bug B fix): the stream is scoped only by player UUID, so it
                    // carries orders from EVERY account the player owns. Cache the raw
                    // lists and push them through the per-account filter so the panel /
                    // chart markers only show the currently selected account's orders.
                    ordersReceived = true;
                    lastStreamedOrders = (data.orders != null) ? data.orders : new java.util.ArrayList<>();
                    lastStreamedInterMarketOrders = (data.interMarketOrders != null) ? data.interMarketOrders : new java.util.ArrayList<>();
                    applyOrdersToPanels();
                    orderHistoryPanel.refresh();
                    if (currentMarketID != null)
                        transactionHistoryPanel.refresh(currentMarketID);
                },
                () -> {
                    activeOrdersStreamID = null;
                }
        );
    }

    /** @return the content of the Investments root tab (SM-486; GUI tests) */
    public InvestmentTab getInvestmentTab() { return investmentsTab; }

    /** @return true while the Investments root tab exists (SM-486; GUI tests) */
    public boolean isInvestmentsTabShown() { return investmentsTabShown; }

    /** SM-486: selects the Investments root tab if it exists (GUI tests; call on the client thread). */
    public void selectInvestmentsTab() { if (investmentsTabShown) { programmaticSelect = true; rootTabs.selectTab(1); } }

    public static void openScreen()
    {
        openScreen(null);
    }

    /**
     * Opens the trade screen on a market (SM-313).
     *
     * @param preselect the market to show, or null (or an unlisted market) for the last used one
     */
    public static void openScreen(@Nullable ItemID preselect)
    {
        TradeScreen screen = new TradeScreen(preselect);
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
    }

    /**
     * Picks the market the screen opens on (SM-313).
     *
     * @param preselect  the requested market, or null
     * @param lastMarket the player's last used market, or null
     * @param markets    the markets the screen lists
     * @return {@code preselect} if listed, else {@code lastMarket} if listed, else the first market, else null
     */
    public static @Nullable ItemID pickInitialMarket(@Nullable ItemID preselect, @Nullable ItemID lastMarket, List<ItemID> markets)
    {
        if (preselect != null && markets.contains(preselect)) return preselect;
        if (lastMarket != null && markets.contains(lastMarket)) return lastMarket;
        return markets.isEmpty() ? null : markets.getFirst();
    }

    @Override
    public void tick() {
        super.tick();
        long now = System.currentTimeMillis();
        updateRootTabs(now);
        if (!tradingActive) return; // SM-439: another root tab is open

        // Periodically update the market price on the trading panel (~500ms)
        if (now - lastPriceRefreshMs > PRICE_REFRESH_INTERVAL_MS) {
            lastPriceRefreshMs = now;
            if (currentMarketID != null) {
                ClientMarket market = getMarket(currentMarketID);
                if (market != null) {
                    tradingPanel.setCurrentMarketPrice(market.getCurrentMarketRealPrice());
                } else {
                    // Safety net: the market vanished from the client cache (deleted on
                    // the server) but this screen was not notified directly — e.g. the
                    // MarketChangedPacket REMOVED arrived while a popup covered this screen.
                    // Re-validate and fall back gracefully.
                    handleMarketRemoved(currentMarketID);
                }
            }
            // Same validation for the pair-mode legs
            if (pairHaveMarketID != null && getMarket(pairHaveMarketID) == null) {
                handleMarketRemoved(pairHaveMarketID);
            }
            if (pairWantMarketID != null && getMarket(pairWantMarketID) == null) {
                handleMarketRemoved(pairWantMarketID);
            }
            // SM-304 safety net: markets added while this screen was not notified directly
            if (getAvailableMarkets().size() != knownMarketCount) {
                refreshMarketLists();
            }
        }

        updateOrderTabTitles(); // SM-551
        // T-158: trading state + hours/clock line (cheap; only touches widgets on change)
        updateTradingStatusUI();
        // T-179: amount-box limits + trade cooldown on the buy/sell buttons
        updateOrderLimitsUI();

        // Periodically refresh balances for the trading panel (~2s)
        if (now - lastBalanceRefreshMs > BALANCE_REFRESH_INTERVAL_MS) {
            lastBalanceRefreshMs = now;
            refreshTradingPanelBalances();
        }

        if (!isPairMode) orderbookVolumeHistogram.setPair(null, null); // SM-460
        // Update cross-rate and inter-market trading panel when in pair mode
        if (isPairMode && pairHaveMarketID != null && pairWantMarketID != null) {
            // SM-368: the selector's rate is read in the same tick as the panel's, so both match
            pairSelectorWidget.updateRate();
            ClientMarket haveM = getMarket(pairHaveMarketID);
            ClientMarket wantM = getMarket(pairWantMarketID);
            orderbookVolumeHistogram.setPair(haveM, wantM); // SM-460
            if (haveM != null && wantM != null) {
                double havePrice = haveM.getCurrentMarketRealPrice();
                double wantPrice = wantM.getCurrentMarketRealPrice();
                if (havePrice > 0) {
                    interMarketTradingPanel.setCurrentRate(wantPrice / havePrice);
                }
            }
        }
    }

    /** SM-551: appends the row count to the titles of the order tabs, once a list has its first answer. */
    private void updateOrderTabTitles() {
        setTabTitle(0, Texts.TAB_PENDING_ORDERS.getString(), pendingOrdersPanel.getRowCount());
        setTabTitle(1, Texts.TAB_MY_HISTORY.getString(), orderHistoryPanel.getRowCount());
        setTabTitle(2, Texts.TAB_MARKET_TRADES.getString(), transactionHistoryPanel.getRowCount());
    }

    private void setTabTitle(int tab, String title, int rows) {
        String text = rows < 0 ? title : title + " (" + rows + ")";
        if (ordersTabElement.getTabTitleElement(tab) instanceof Label label && !text.equals(label.getText())) {
            label.setText(text);
            label.setWidth(label.getTextWidth(text) + 6);
            ordersTabElement.setBounds(ordersTabElement.getLeft(), ordersTabElement.getTop(),
                    ordersTabElement.getWidth(), ordersTabElement.getHeight());
        }
    }

    /**
     * SM-439: adds/removes the Investments root tab with the investment feature flag and pauses/resumes the
     * Trading tab when the selected root tab changes (TabElement has no change callback).
     *
     * @param now current time in ms
     */
    private void updateRootTabs(long now)
    {
        if (now - lastInvestmentCheckMs > 1000) {
            lastInvestmentCheckMs = now;
            boolean enabled = StockMarketClientIntegration.isInvestmentEnabled();
            if (enabled && !investmentsTabShown) {
                rootTabs.addTab(Texts.ROOT_TAB_INVESTMENTS.getString(), investmentsTab);
                investmentsTabShown = true;
                if (rememberedRootTab == 1 && rootTabs.getSelectedTab() == 0) rootTabs.selectTab(1);
            } else if (!enabled && investmentsTabShown) {
                rootTabs.removeTab(1);
                investmentsTabShown = false;
                rootTabs.selectTab(0);
            }
        }
        int selected = rootTabs.getSelectedTab();
        if (selected < 0) { rootTabs.selectTab(0); selected = 0; }
        if (selected == lastRootTab) return;
        lastRootTab = selected;
        if (!programmaticSelect) rememberedRootTab = selected;
        programmaticSelect = false;
        setTradingActive(selected == 0);
        // SM-486: the Investments tab streams only while it is the selected root tab
        if (selected == 1) investmentsTab.activate(currentMarketID, selectedBankAccountNr);
        else investmentsTab.deactivate();
    }

    /**
     * SM-439: pauses (stops the active orders stream, releases all price subscriptions) or resumes the Trading tab.
     *
     * @param active true to resume
     */
    private void setTradingActive(boolean active)
    {
        if (tradingActive == active) return;
        tradingActive = active;
        if (active) {
            if (activeOrdersStreamID == null) startActiveOrdersStream();
            syncPriceSubscriptions();
            updateLayout(null);
        } else {
            if (activeOrdersStreamID != null) {
                StreamSystem.stopStream(activeOrdersStreamID);
                activeOrdersStreamID = null;
            }
            syncPriceSubscriptions();
        }
    }

    /**
     * T-158: effective trading state of one market. Uses the live
     * {@link ClientMarket#getTradingStatus()} from the market price stream; while that is
     * {@code null} it falls back to a one-shot {@link ClientMarket#isUnderMaintenanceAsync()} result
     * (MAINTENANCE or OPEN - CLOSED is only known once the stream delivers).
     * @param marketID market to query, may be {@code null}
     * @return the trading state; OPEN if unknown so controls never get stuck disabled
     *         (the server rejects orders on closed/under-maintenance markets anyway)
     */
    private MarketSettings.TradingState getEffectiveTradingState(@Nullable ItemID marketID) {
        if (marketID == null) return MarketSettings.TradingState.OPEN;
        ClientMarket market = getMarket(marketID);
        if (market == null) return MarketSettings.TradingState.OPEN;
        MarketPriceStream.TradingStatus status = market.getTradingStatus();
        if (status != null) {
            // Live data available: drop the fallback so it is re-fetched if the stream stops.
            maintenanceFallback.remove(marketID);
            return status.getTradingState();
        }
        if (!maintenanceFallback.containsKey(marketID)) {
            maintenanceFallback.put(marketID, false); // mark as requested
            market.isUnderMaintenanceAsync().thenAccept(maintenance -> Minecraft.getInstance().execute(() -> {
                // Ignore late answers once stream data replaced the fallback.
                if (maintenanceFallback.containsKey(marketID))
                    maintenanceFallback.put(marketID, maintenance);
            }));
        }
        return maintenanceFallback.get(marketID) ? MarketSettings.TradingState.MAINTENANCE : MarketSettings.TradingState.OPEN;
    }

    /**
     * T-158: applies the trading state of the displayed market(s) to the trading panels and
     * the closed/maintenance banner (only when it changed), and refreshes the trading-hours/clock line.
     * <p>
     * Money mode uses {@link #currentMarketID}. Pair mode needs BOTH legs open (the server
     * rejects inter-market orders otherwise), so the more restrictive leg wins
     * (MAINTENANCE &gt; CLOSED &gt; OPEN) and its hours/clock are shown. Called every tick, so
     * market and mode switches are picked up automatically.
     */
    private void updateTradingStatusUI() {
        ItemID displayID;
        MarketSettings.TradingState state;
        if (isPairMode) {
            displayID = pairHaveMarketID;
            state = getEffectiveTradingState(pairHaveMarketID);
            MarketSettings.TradingState wantState = getEffectiveTradingState(pairWantMarketID);
            // Enum order is OPEN, CLOSED, MAINTENANCE -> higher ordinal = more restrictive.
            if (pairWantMarketID != null && (displayID == null || wantState.ordinal() > state.ordinal())) {
                state = wantState;
                displayID = pairWantMarketID;
            }
        } else {
            displayID = currentMarketID;
            state = getEffectiveTradingState(currentMarketID);
        }

        ClientMarket displayMarket = displayID != null ? getMarket(displayID) : null;
        MarketPriceStream.TradingStatus status = displayMarket != null ? displayMarket.getTradingStatus() : null;
        // SM-354: a maintenance close reason (translation key) replaces the plain maintenance text.
        String reason = state == MarketSettings.TradingState.MAINTENANCE && status != null ? status.maintenanceReason() : "";

        if (state != appliedTradingState || !reason.equals(appliedMaintenanceReason) || selectedAccountFrozen != appliedAccountFrozen) {
            appliedTradingState = state;
            appliedAccountFrozen = selectedAccountFrozen;
            appliedMaintenanceReason = reason;
            // SM-429: a frozen account gates the buttons like a closed market and shows its own banner text.
            boolean open = state == MarketSettings.TradingState.OPEN && !selectedAccountFrozen;
            Component bannerText = selectedAccountFrozen ? Texts.ACCOUNT_FROZEN : !reason.isEmpty() ? Component.translatable(reason)
                    : state == MarketSettings.TradingState.MAINTENANCE ? Texts.MAINTENANCE : Texts.MARKET_CLOSED;
            tradingPanel.setClosedReason(bannerText.getString()); // SM-551: tooltip of the greyed buttons
            interMarketTradingPanel.setClosedReason(bannerText.getString());
            // Only gates the buy/sell buttons; cancelling pending orders (orders panel / chart) stays usable.
            tradingPanel.setMarketOpen(open);
            interMarketTradingPanel.setMarketOpen(open);
            marketClosedLabel.setText(bannerText.getString());
            if (marketClosedLabel.isEnabled() == open) {
                marketClosedLabel.setEnabled(!open);
                // SM-367: the label has its own row while it shows; before init() there is no layout yet
                if (getWidth() > 0)
                    updateLayout(null);
            }
        }

        String hoursText = "";
        if (status != null) {
            String hours = status.isAlwaysOpen()
                    ? Component.translatable(Texts.TRADING_HOURS_ALWAYS).getString()
                    : Component.translatable(Texts.TRADING_HOURS,
                            MarketSettings.formatMinute(status.openMinute()),
                            MarketSettings.formatMinute(status.closeMinute())).getString();
            String clock = Component.translatable(status.clockRealTime() ? Texts.CLOCK_SERVER : Texts.CLOCK_INGAME,
                    MarketSettings.formatMinute(status.clockMinute())).getString();
            hoursText = hours + " \u00B7 " + clock;
        }
        // setText re-runs the label layout, so only call it when the text actually changed.
        if (!hoursText.equals(tradingHoursLabel.getText()))
            tradingHoursLabel.setText(hoursText);
    }

    /**
     * T-179: client-side end time ({@link System#currentTimeMillis()}) of the player's global trade
     * cooldown. Static so it survives market switches and re-opening the screen (the server rule is
     * global per player). Set from response callbacks (any thread), read every tick.
     */
    private static volatile long tradeCooldownUntilMs = 0;

    /**
     * T-179: pushes the order limits to both trading panels every tick.
     * <ul>
     *   <li>Max order size from the market price stream ({@link MarketPriceStream.TradingStatus#maxOrderVolume()},
     *       updated within ~100 ms of an admin change); unknown (no stream data yet) = unlimited, the server still checks.
     *       Pair mode: the want-item amount is limited by the want market and, via the current rate,
     *       by the have market (the server checks both legs).</li>
     *   <li>Remaining cooldown from {@link #tradeCooldownUntilMs}.</li>
     * </ul>
     * Widgets are only touched when a value changes.
     */
    private void updateOrderLimitsUI() {
        long remaining = tradeCooldownUntilMs - System.currentTimeMillis();
        tradingPanel.setTradeCooldown(remaining);
        interMarketTradingPanel.setTradeCooldown(remaining);
        tradingPanel.setMaxQuantity(getMaxOrderVolume(currentMarketID));

        double pairLimit = getMaxOrderVolume(pairWantMarketID);
        long haveLimit = getMaxOrderVolume(pairHaveMarketID);
        ClientMarket haveM = pairHaveMarketID != null ? getMarket(pairHaveMarketID) : null;
        ClientMarket wantM = pairWantMarketID != null ? getMarket(pairWantMarketID) : null;
        if (haveLimit > 0 && haveM != null && wantM != null && haveM.getCurrentMarketRealPrice() > 0) {
            double rate = wantM.getCurrentMarketRealPrice() / haveM.getCurrentMarketRealPrice(); // have items per want item
            if (rate > 0) {
                // Whole items so the box does not jitter with every small rate change.
                double haveSideLimit = Math.max(1, Math.floor(haveLimit / rate));
                pairLimit = pairLimit > 0 ? Math.min(pairLimit, haveSideLimit) : haveSideLimit;
            }
        }
        interMarketTradingPanel.setMaxQuantity(pairLimit);
    }

    /**
     * T-179: max order volume of a market as last pushed by its price stream.
     * @param marketID the market, may be null
     * @return the limit in real items; 0 = unlimited or unknown
     */
    private long getMaxOrderVolume(@Nullable ItemID marketID) {
        ClientMarket market = marketID != null ? getMarket(marketID) : null;
        MarketPriceStream.TradingStatus status = market != null ? market.getTradingStatus() : null;
        return status != null ? status.maxOrderVolume() : 0;
    }

    /**
     * T-179: starts the local cooldown display after an ACCEPTED order placed with the buy/sell
     * buttons. Not called for chart moves/restores — the server exempts them via the move credit.
     * Starts when the response arrives, i.e. slightly after the server's timestamp, so the buttons
     * are never re-enabled before the server would accept the next order.
     *
     * @param marketID a market of the order (its price stream carries the global cooldown ms)
     */
    private void startTradeCooldown(@Nullable ItemID marketID) {
        long startMs = System.currentTimeMillis();
        Minecraft.getInstance().execute(() -> {
            ClientMarket market = marketID != null ? getMarket(marketID) : null;
            MarketPriceStream.TradingStatus status = market != null ? market.getTradingStatus() : null;
            if (status != null && status.tradeCooldownMs() > 0)
                tradeCooldownUntilMs = Math.max(tradeCooldownUntilMs, startMs + status.tradeCooldownMs());
        });
    }

    /**
     * T-179: logs the result of a button-placed order and starts the trade cooldown if it was accepted.
     * T-227: if the request failed (no answer in time, connection lost) the order may still have been
     * placed, so the player is told to check their orders. Nothing is resent.
     * @param marketID the order's market
     * @param result   the server response, null if there is none
     * @param error    the request failure, null on an answer
     */
    private void onButtonOrderResult(ItemID marketID, @Nullable CreateOrderRequest.OutputData result, @Nullable Throwable error) {
        if (error != null || result == null) {
            showOrderOutcomeUnknown();
            return;
        }
        logOrderResult(result);
        if (result.status == CreateOrderRequest.Status.CREATED)
            startTradeCooldown(marketID);
    }

    /**
     * Fetches current bank balances and updates the trading panel with money and item balances.
     */
    private void refreshTradingPanelBalances() {
        if (currentMarketID == null) return;
        UUID playerUUID = getThisPlayerUUID();
        if (playerUUID == null) return;

        // T-131: show the balances of the SELECTED account (not always the personal
        // one). Fall back to the personal account only while no account has been
        // resolved yet (selectedBankAccountNr == -1).
        CompletableFuture<BankAccountData> accountFuture = (selectedBankAccountNr == -1)
                ? getBankManager().getPersonalBankAccountDataAsync(playerUUID)
                : getBankManager().getBankAccountDataAsync(selectedBankAccountNr);
        accountFuture.thenAccept(bankAccountData -> {
            if (bankAccountData == null) return;
            selectedAccountFrozen = bankAccountData.frozen; // SM-429: picked up by updateTradingStatusUI() next tick

            // Money balance (trading currency)
            if (tradingCurrencyID != null) {
                BankData currencyBalance = bankAccountData.bankData.get(tradingCurrencyID);
                double moneyBal = currencyBalance != null ? currencyBalance.getRealBalance() : 0.0;
                tradingPanel.setMoneyBalance(moneyBal);
            }

            // Item balance (current market item)
            if (currentMarketID != null) {
                BankData itemBalance = bankAccountData.bankData.get(currentMarketID);
                double itemBal = itemBalance != null ? itemBalance.getRealBalance() : 0.0;
                tradingPanel.setItemBalance(itemBal);
            }

            // "Have" item balance for inter-market trading panel
            if (isPairMode && pairHaveMarketID != null) {
                BankData haveBalance = bankAccountData.bankData.get(pairHaveMarketID);
                double haveBal = haveBalance != null ? haveBalance.getRealBalance() : 0.0;
                interMarketTradingPanel.setHaveBalance(haveBal);
            }
            if (isPairMode && pairWantMarketID != null) { // SM-551: the sell side of Max
                BankData wantBalance = bankAccountData.bankData.get(pairWantMarketID);
                interMarketTradingPanel.setWantBalance(wantBalance != null ? wantBalance.getRealBalance() : 0.0);
            }
        });
    }

    /**
     * Determines the initially selected trading bank account (T-131).
     * <p>
     * First tries the persisted {@link PlayerPreferences#getLastTradingBankAccountNr()}
     * preference: if that account still exists and the player holds both the
     * {@link BankPermission#DEPOSIT} and {@link BankPermission#WITHDRAW} permissions
     * on it (validated via {@link #playerCanTrade(BankAccountData, UUID)}, which uses
     * only pre-existing runtime API), it is used. Otherwise (never set, deleted, or
     * permissions revoked) the player's personal account is used as a fallback.
     * Results are applied on the main render thread via
     * {@link #applySelectedBankAccount(BankAccountData)}, which sets both
     * {@link #selectedBankAccountNr} and the selector button's account data — so the
     * button reflects the resolved default account immediately on screen open, not
     * only after a manual selection.
     */
    private void initializeSelectedBankAccount() {
        UUID playerUUID = getThisPlayerUUID();
        if (playerUUID == null) return;
        int preferred = StockMarketGuiElement.getPlayerPreferences().getLastTradingBankAccountNr();
        if (preferred == -1) {
            fallBackToPersonalBankAccount(playerUUID);
            return;
        }
        getBankManager().getBankAccountDataAsync(preferred).thenAccept(accountData -> {
            // Validate the persisted account still exists and is still usable
            // (owned / permitted). Permissions may have changed since the choice was
            // saved last session, so re-check that the player still holds BOTH
            // DEPOSIT and WITHDRAW via playerCanTrade. This validation is independent
            // of the FR-002 gray-out popup (which only gates interactive selection),
            // so it must stay here to keep a stale/revoked persisted preference from
            // silently loading a non-tradeable account on open.
            // Fall back to the personal account when the preference is no longer valid.
            if (accountData != null && playerCanTrade(accountData, playerUUID)) {
                Minecraft.getInstance().execute(() -> applySelectedBankAccount(accountData));
            } else {
                fallBackToPersonalBankAccount(playerUUID);
            }
        });
    }

    /**
     * Resolves the player's personal bank account and applies it as the active
     * trading account (T-131). Used when no valid preference is available.
     * @param playerUUID the local player's UUID
     */
    private void fallBackToPersonalBankAccount(UUID playerUUID) {
        getBankManager().getPersonalBankAccountDataAsync(playerUUID).thenAccept(accountData -> {
            if (accountData != null) {
                Minecraft.getInstance().execute(() -> applySelectedBankAccount(accountData));
            }
        });
    }

    /**
     * Applies a resolved bank account as the active trading account (T-131):
     * updates {@link #selectedBankAccountNr}, reflects the account icon/name on the
     * {@link #selectAccountButton}, and refreshes the displayed balances so money /
     * item balances match the newly selected account. Must run on the main thread.
     * @param accountData the account to activate (non-null)
     */
    private void applySelectedBankAccount(BankAccountData accountData) {
        selectedBankAccountNr = accountData.accountNumber;
        selectAccountButton.setAccountData(accountData);
        refreshTradingPanelBalances();
        // T-131 (balance-display fix): the FavoritesBar "Bank Balance" frame (money
        // mode) and the PairSelectorWidget "Balance:" labels (pair mode) have their OWN
        // balance-fetch paths that previously always read the personal account. Mirror
        // the selected account into them so EVERY balance shown in the trade screen
        // follows the chosen account, then their labels refresh immediately.
        favoritesBar.setSelectedBankAccountNr(selectedBankAccountNr);
        pairSelectorWidget.setSelectedBankAccountNr(selectedBankAccountNr);
        // T-131 (Bug B fix): re-filter the cached pending orders / chart markers for the
        // newly selected account so the list reflects the switch immediately, without
        // waiting for the next ActiveOrdersStream push (which only fires when the order
        // set actually changes).
        applyOrdersToPanels();
    }

    /**
     * T-131 (Bug B fix): pushes the cached pending orders to the orders panel and the
     * chart overlay, filtered to the currently selected trading account
     * ({@link #selectedBankAccountNr}).
     * <p>
     * The {@code ActiveOrdersStream} is scoped only by the player's UUID server-side, so
     * it delivers orders from every account the player owns. Without this filter the
     * panel would keep displaying the previously active account's orders after the
     * player switches accounts. Called both when fresh stream data arrives and when the
     * selected account changes.
     */
    private void applyOrdersToPanels() {
        if (!ordersReceived) return; // SM-551: the panel keeps "Loading..." until the stream's first answer
        List<Order> orders = filterOrdersBySelectedAccount(lastStreamedOrders);
        List<InterMarketOrder> interMarketOrders =
                filterInterMarketOrdersBySelectedAccount(lastStreamedInterMarketOrders);
        // T-237: a slave hides the player's orders on markets for items it cannot resolve (items only the master has)
        orders.removeIf(order -> !StockMarketGuiElement.isMarketVisible(order.getItemID()));
        interMarketOrders.removeIf(order -> !StockMarketGuiElement.isMarketVisible(order.getBuyItemID())
                || !StockMarketGuiElement.isMarketVisible(order.getSellItemID()));
        pendingOrdersPanel.updateOrders(orders);
        pendingOrdersPanel.updateInterMarketOrders(interMarketOrders);
        orderMarkerOverlay.updateOrders(orders);
        orderMarkerOverlay.updateInterMarketOrders(interMarketOrders);
    }

    /**
     * Filters the given orders down to those placed on the currently selected trading
     * account. While no account has been resolved yet ({@link #selectedBankAccountNr}
     * == -1, a transient startup window) the full list is returned unchanged, matching
     * the personal-account fallback semantics used by the balance paths.
     * @param source the unfiltered order list from the stream
     * @return a new list containing only the selected account's orders
     */
    private List<Order> filterOrdersBySelectedAccount(List<Order> source) {
        if (selectedBankAccountNr == -1) return new java.util.ArrayList<>(source);
        List<Order> filtered = new java.util.ArrayList<>();
        for (Order order : source) {
            if (order.getBankAccountNr() == selectedBankAccountNr) {
                filtered.add(order);
            }
        }
        return filtered;
    }

    /**
     * Inter-market variant of {@link #filterOrdersBySelectedAccount(List)}. An
     * inter-market order's account is taken from its buy leg
     * ({@link InterMarketOrder#getBankAccountNr()}), which equals the account the whole
     * order was placed on.
     * @param source the unfiltered inter-market order list from the stream
     * @return a new list containing only the selected account's inter-market orders
     */
    private List<InterMarketOrder> filterInterMarketOrdersBySelectedAccount(List<InterMarketOrder> source) {
        if (selectedBankAccountNr == -1) return new java.util.ArrayList<>(source);
        List<InterMarketOrder> filtered = new java.util.ArrayList<>();
        for (InterMarketOrder order : source) {
            if (order.getBankAccountNr() == selectedBankAccountNr) {
                filtered.add(order);
            }
        }
        return filtered;
    }

    /**
     * Callback fired when the player picks an account in the
     * {@link BankAccountSelectionScreen} popup (T-131).
     * <p>
     * FR-002: the popup now opens in gray-out mode with a DEPOSIT|WITHDRAW AND-filter
     * (requireAllPermissions=true, showLockedAccounts=true), so non-tradeable accounts
     * are rendered grayed-out and non-clickable — this callback can therefore only fire
     * for accounts the player is allowed to trade on. The
     * {@link #playerCanTrade(BankAccountData, UUID)} re-check below is kept as
     * defense-in-depth (belt-and-suspenders): a rejected account is neither applied nor
     * persisted. A valid account is applied, persisted to the player's preferences, and
     * mirrored on the selector button.
     * @param accountNr the account number selected in the popup
     */
    private void onBankAccountSelected(int accountNr) {
        UUID playerUUID = getThisPlayerUUID();
        if (playerUUID == null) return;
        getBankManager().getBankAccountDataAsync(accountNr).thenAccept(accountData -> {
            if (accountData == null) return;
            Minecraft.getInstance().execute(() -> {
                // Defense-in-depth (FR-002): the popup already grays out and blocks
                // clicks on accounts missing DEPOSIT or WITHDRAW, so this should always
                // pass. Kept as a belt-and-suspenders guard so the trading account is
                // guaranteed to support both buying (WITHDRAW) and selling (DEPOSIT).
                // Do not apply or persist a rejected choice.
                if (!playerCanTrade(accountData, playerUUID)) {
                    warn("Selected account lacks the required deposit/withdraw permissions for trading");
                    return;
                }
                applySelectedBankAccount(accountData);
                // Persist so the choice is restored the next time the screen opens.
                PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
                prefs.setLastTradingBankAccountNr(accountNr);
                StockMarketGuiElement.updatePlayerPreferences(prefs);
            });
        });
    }

    /**
     * Permission guard for a trading account: returns true only when
     * {@code playerUUID} holds BOTH {@link BankPermission#DEPOSIT} and
     * {@link BankPermission#WITHDRAW} on {@code accountData}, so the account can fund
     * buys (WITHDRAW currency) and receive sells (DEPOSIT items).
     * <p>
     * Two use sites: (1) {@link #initializeSelectedBankAccount()} validates the
     * persisted {@code lastTradingBankAccountNr} on screen open (permissions may have
     * changed since it was saved), falling back to the personal account when it is no
     * longer tradeable; (2) {@link #onBankAccountSelected(int)} re-checks the picked
     * account as FR-002 defense-in-depth (the gray-out popup already blocks
     * non-tradeable picks). Implemented with two single-bit
     * {@link BankAccountData#hasAnyPermission(UUID, int)} checks (for a single bit,
     * "any" equals "has that bit").
     *
     * @param accountData the account to validate (non-null)
     * @param playerUUID  the local player's UUID
     * @return true iff the player holds both DEPOSIT and WITHDRAW on the account
     */
    private boolean playerCanTrade(BankAccountData accountData, UUID playerUUID) {
        return accountData.hasAnyPermission(playerUUID, BankPermission.DEPOSIT.getValue())
                && accountData.hasAnyPermission(playerUUID, BankPermission.WITHDRAW.getValue());
    }

    /**
     * Switches the displayed market: unsubscribes old, subscribes new, updates all widgets.
     */
    private void switchMarket(ItemID newMarketID) {
        currentMarketID = newMarketID;
        // Subscribe the new market / release the old one (subscribe before setMarket so
        // the chart sees a live stream).
        syncPriceSubscriptions();
        ClientMarket market = getMarket(newMarketID);
        if (market != null) {
            candlestickChart.setMarket(market);
            orderMarkerOverlay.setCurrentMarket(newMarketID);
            // prefer company displayName if this ItemID is a stamped share (T-147)
            tradingPanel.setItemName(ShareVisualHelpers.getDisplayName(newMarketID, ClientMarketManager.marketStack(newMarketID).getHoverName()).getString());
            tradingPanel.setLimitPrice(market.getCurrentMarketRealPrice());
            tradingPanel.setCurrentMarketPrice(market.getCurrentMarketRealPrice());
            // T-158: open/closed/maintenance state follows on the next tick (updateTradingStatusUI()).
        }

        // Refresh balances for the new market
        refreshTradingPanelBalances();

        // Update history panels for the new market
        orderHistoryPanel.setCurrentMarketID(newMarketID);
        transactionHistoryPanel.refresh(newMarketID);

        // Update preferences
        PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
        prefs.setLastMarketID(newMarketID);
        StockMarketGuiElement.updatePlayerPreferences(prefs);

        // Deferred rebuild — switchMarket is called from click handlers while the
        // GUI framework is still iterating the children list.
        favoritesBar.scheduleRebuild(getAvailableMarkets(), prefs.getFavoriteMarketIDs(), currentMarketID);
    }

    /**
     * {@inheritDoc}
     * Server broadcast: a market was deleted. The client caches are already purged
     * (getMarket returns null for it), so this only has to fix up the screen state.
     */
    @Override
    public void onMarketRemoved(ItemID marketID) {
        investmentsTab.onMarketsChanged(); // SM-486
        handleMarketRemoved(marketID);
    }

    /**
     * {@inheritDoc}
     * SM-304: a market was created on the server, or this screen's constructor-started
     * {@code requestMarkets()} answered with markets the cache did not have yet: rebuild the lists.
     * SM-310: open/closed/maintenance changes need nothing here; the displayed markets' price
     * streams carry their trading state and {@link #tick()} applies it.
     */
    @Override
    public void onMarketsChanged(MarketChangedPacket.Kind kind, @Nullable ItemID marketID) {
        investmentsTab.onMarketsChanged(); // SM-486
        if (kind == MarketChangedPacket.Kind.ADDED)
            refreshMarketLists();
    }

    /**
     * SM-304: rebuilds the market lists from the current client cache without touching the
     * selection, pair legs or favorites. If nothing is selected in money mode (the cache was
     * empty when the screen opened), selects the last used market or the first one, like the
     * constructor. An open pair-selector dropdown is re-filled too (SM-310); a closed one reads the
     * cache when it opens.
     */
    private void refreshMarketLists() {
        List<ItemID> markets = getAvailableMarkets();
        knownMarketCount = markets.size();
        PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
        if (currentMarketID == null && !isPairMode && !markets.isEmpty()) {
            ItemID last = prefs.getLastMarketID();
            switchMarket(last != null && markets.contains(last) ? last : markets.getFirst()); // also rebuilds the favorites bar
        } else {
            favoritesBar.scheduleRebuild(markets, prefs.getFavoriteMarketIDs(), currentMarketID);
        }
        refreshMarketGroupButtons();
        pairSelectorWidget.refreshDropdown();
    }

    /**
     * Removes every reference this screen holds to a market that no longer exists.
     * Idempotent — safe to call again for an already-handled market.
     * <ul>
     *   <li>Pair mode: clears the deleted "have"/"want" leg and the (now dead)
     *       cross-rate chart so the user can pick a new pair.</li>
     *   <li>Money mode: if the deleted market was selected, switches to the first
     *       remaining market, or clears the chart when no markets are left.</li>
     *   <li>Always rebuilds the favorites bar so the deleted entry disappears.</li>
     * </ul>
     *
     * @param deletedMarketID the market that was deleted on the server
     */
    private void handleMarketRemoved(ItemID deletedMarketID) {
        // ── Pair-mode legs ──
        boolean pairBroken = false;
        if (deletedMarketID.equals(pairHaveMarketID)) {
            pairHaveMarketID = null;
            pairSelectorWidget.setHaveMarketID(null);
            pairBroken = true;
        }
        if (deletedMarketID.equals(pairWantMarketID)) {
            pairWantMarketID = null;
            pairSelectorWidget.setWantMarketID(null);
            pairBroken = true;
        }
        if (pairBroken) {
            // The cross-rate provider was built on the deleted market and is dead.
            orderMarkerOverlay.setPairDirection(pairHaveMarketID, pairWantMarketID);
            pendingOrdersPanel.setPairDirection(isPairMode ? pairHaveMarketID : null);
            if (isPairMode) {
                // Clear the dead cross-rate chart; a new one is set once the user
                // selects a replacement pair via the pair selector.
                candlestickChart.setPriceDataProvider(null);
            }
        }

        // ── Money-mode selection ──
        if (deletedMarketID.equals(currentMarketID)) {
            List<ItemID> markets = getAvailableMarkets();
            ItemID fallback = markets.isEmpty() ? null : markets.getFirst();
            if (!isPairMode && fallback != null) {
                // Graceful fallback: show the first remaining market
                // (also rebuilds the favorites bar).
                switchMarket(fallback);
                return;
            }
            // No market left (or pair mode active): clear the dead selection.
            currentMarketID = null;
            orderHistoryPanel.setCurrentMarketID(null);
            if (!isPairMode) {
                candlestickChart.setMarket(null);
                orderMarkerOverlay.setCurrentMarket(null);
            }
        }

        // Drop the deleted market from this screen's subscription set (Issue #81).
        syncPriceSubscriptions();

        // Rebuild the market list so the deleted entry disappears immediately.
        favoritesBar.scheduleRebuild(getAvailableMarkets(),
                StockMarketGuiElement.getPlayerPreferences().getFavoriteMarketIDs(), currentMarketID);
    }

    @Override
    public void onClose()
    {
        screenOpen = false;
        investmentsTab.deactivate(); // SM-486
        // Unsubscribe from active orders stream
        if (activeOrdersStreamID != null) {
            StreamSystem.stopStream(activeOrdersStreamID);
            activeOrdersStreamID = null;
        }

        if(currentMarketID != null)
        {
            candlestickChart.setMarket(null);
            currentMarketID = null;
        }
        pairWantMarketID = null;
        pairHaveMarketID = null;
        // Issue #81: nothing is in view any more -> releases every subscription this screen holds.
        syncPriceSubscriptions();

        super.onClose();
    }


    @Override
    protected void updateLayout(Gui gui) {
        int padding = StockMarketGuiElement.padding;
        int spacing = StockMarketGuiElement.spacing;
        // SM-439: the trade widgets live in tradingTab, below the root tab row
        rootTabs.setBounds(0, 0, getWidth(), getHeight());
        tradingTab.setBounds(0, ROOT_TAB_TITLE_HEIGHT, getWidth(), getHeight() - ROOT_TAB_TITLE_HEIGHT);
        investmentsTab.setBounds(0, ROOT_TAB_TITLE_HEIGHT, getWidth(), getHeight() - ROOT_TAB_TITLE_HEIGHT); // SM-486
        int width = getWidth() - padding * 2;
        int height = getHeight() - ROOT_TAB_TITLE_HEIGHT - padding * 2;

        int orderbookVolumeWidth = width / 10;
        int modeButtonHeight = 14;
        int modeButtonWidth = 60;

        // Right panel area (where favorites bar / pair selector / trading panel live)
        int rightPanelX = padding + (width * 3) / 4 + spacing;
        int rightPanelWidth = width - ((width * 3) / 4 + spacing);

        // T-131 (follow-up): the bank-account selector gets its own dedicated,
        // full-width row at the very top of the right panel. The account name is
        // variable-length and needs the maximum available width, so it no longer
        // shares the crowded mode-button row. Everything below is shifted down by
        // one button row to make room.
        int accountRowY = padding;
        selectAccountButton.setBounds(rightPanelX, accountRowY, rightPanelWidth, modeButtonHeight);

        // Mode toggle buttons in the SECOND row of the right panel (shifted down
        // by one row to sit below the full-width account selector).
        int modeRowY = accountRowY + modeButtonHeight + spacing;
        int newsWanted = Math.max(40, newsButton.getTextWidth(newsButton.getText()) + 8);
        int pairModeWidth = modeButtonWidth;
        if (2 * (modeButtonWidth + spacing) + newsWanted > rightPanelWidth) // short of room: only what the words need
        {
            modeButtonWidth = moneyModeButton.getTextWidth(moneyModeButton.getText()) + 6;
            pairModeWidth = pairModeButton.getTextWidth(pairModeButton.getText()) + 6;
        }
        moneyModeButton.setBounds(rightPanelX, modeRowY, modeButtonWidth, modeButtonHeight);
        pairModeButton.setBounds(rightPanelX + modeButtonWidth + spacing, modeRowY, pairModeWidth, modeButtonHeight);
        // News button right-aligned in the same (mode-button) row
        // as wide as the translated word, but never into the mode buttons
        int newsButtonWidth = Math.min(rightPanelWidth - modeButtonWidth - pairModeWidth - 2 * spacing, newsWanted);
        newsButton.setBounds(rightPanelX + rightPanelWidth - newsButtonWidth, modeRowY, newsButtonWidth, modeButtonHeight);
        newsButton.setTextFontScale(0.8f);
        int newsText = newsButton.getTextWidth(newsButton.getText());
        if (newsText > newsButtonWidth - 4)
            newsButton.setTextFontScale(0.8f * Math.max(1, newsButtonWidth - 4) / newsText);

        // T-155: shared Commodities/Companies group row, directly below the mode
        // buttons and above the selector (favorites bar / pair selector). Visible in
        // both modes. Split the right panel width evenly between the two group buttons.
        int groupRowY = modeRowY + modeButtonHeight + spacing;
        int groupButtonWidth = (rightPanelWidth - spacing) / 2;
        groupCommoditiesButton.setBounds(rightPanelX, groupRowY, groupButtonWidth, modeButtonHeight);
        groupCompaniesButton.setBounds(rightPanelX + groupButtonWidth + spacing, groupRowY,
                rightPanelWidth - groupButtonWidth - spacing, modeButtonHeight);

        // Selector region now sits one row lower to make room for the group row.
        int selectorTop = groupRowY + modeButtonHeight + spacing;

        // Top-left: candlestick chart (orderbook histogram always visible next to it)
        int chartWidth = (width * 3) / 4 - orderbookVolumeWidth;
        candlestickChart.setBounds(padding, padding, chartWidth, (height * 2) / 3);
        // Right of chart: orderbook volume histogram (pair mode: estimated pair depth, SM-460)
        orderbookVolumeHistogram.setBounds(candlestickChart.getRight(), candlestickChart.getTop(), orderbookVolumeWidth, candlestickChart.getHeight());

        // Market selector area height (favorites bar or pair selector). Three button
        // rows now sit above it (the account selector row + the mode-button row +
        // T-155 the shared group row), so reserve vertical space for all three.
        // T-158: also reserve one small row for the trading-hours/clock line below the selector.
        int hoursRowHeight = 8;
        int selectorHeight = (height - spacing) / 2 - 3 * (modeButtonHeight + spacing) - (hoursRowHeight + spacing);

        // Top-right: favorites bar or pair selector (below mode buttons)
        favoritesBar.setBounds(rightPanelX, selectorTop, rightPanelWidth, selectorHeight);
        pairSelectorWidget.setBounds(rightPanelX, selectorTop, rightPanelWidth, selectorHeight);

        // Bottom-right: trading panel (below the selector area). The account
        // selector now lives in its own dedicated full-width top row (placed above),
        // so no extra vertical reservation is needed here.
        // T-158: trading-hours/clock line sits between the selector and the trading panel.
        int hoursRowY = selectorTop + selectorHeight + spacing;
        tradingHoursLabel.setBounds(rightPanelX, hoursRowY, rightPanelWidth, hoursRowHeight);
        int tradingPanelTop = hoursRowY + hoursRowHeight + spacing;
        // SM-367: while it shows, the market-closed/maintenance label gets its own row above the trading
        // panel (it used to cover the panel's tab row); updateTradingStatusUI re-runs this layout when it
        // appears or goes.
        int closedRowHeight = marketClosedLabel.isEnabled() ? marketClosedLabel.getTextHeight() + 2 * marketClosedLabel.getPadding() : 0;
        marketClosedLabel.setBounds(rightPanelX, tradingPanelTop, rightPanelWidth, closedRowHeight);
        if (closedRowHeight > 0)
            tradingPanelTop += closedRowHeight + spacing;
        tradingPanel.setBounds(rightPanelX, tradingPanelTop, rightPanelWidth, height - (tradingPanelTop - padding));
        // Inter-market trading panel same bounds as regular trading panel
        interMarketTradingPanel.setBounds(tradingPanel.getLeft(), tradingPanel.getTop(),
                tradingPanel.getWidth(), tradingPanel.getHeight());
        // T-123 / T-125 banner: three stacked labels centered horizontally
        // across the (now-hidden) trading panel. Split into three rows because
        // ModUtilities' Label is single-line only and the full trust-explanation
        // text overflows the narrow trading-panel width otherwise. Only visible
        // when isUntrustedSlave() was true at construction (enable flag is set
        // once and never toggled at runtime).
        int bannerX = tradingPanel.getLeft();
        int bannerW = tradingPanel.getWidth();
        // MU-167: start below the market-closed/maintenance label so the two never overlap
        // (that label can show in any state; the banner still ends well inside the panel).
        int bannerY = marketClosedLabel.getBottom() + spacing;
        // word-wrapped, so each sentence takes as many rows as the narrow panel needs
        bannerY += untrustedSlaveBanner1.place(bannerX, bannerY, bannerW);
        bannerY += untrustedSlaveBanner2.place(bannerX, bannerY, bannerW);
        untrustedSlaveBanner3.place(bannerX, bannerY, bannerW);
        // Bottom-left: pending orders tab element (below chart + OB volume)
        ordersTabElement.setBounds(padding, candlestickChart.getBottom() + spacing,
                tradingPanel.getLeft() - spacing - padding,
                height - (candlestickChart.getBottom() - padding + spacing));
    }

    /**
     * T-155: switches the shared Commodities/Companies market group and propagates it
     * to both selectors so the item list is filtered consistently in whichever mode is
     * active. Persists the choice in the session-static {@link PairSelectorWidget.Tab}
     * (via {@link PairSelectorWidget#setActiveTab}) so it survives a mode switch.
     * @param group the market group to activate
     */
    private void setMarketGroup(PairSelectorWidget.Tab group) {
        if (activeMarketGroup == group) return;
        activeMarketGroup = group;
        // Money mode: re-filter the favorites/market grid.
        favoritesBar.setActiveGroup(group);
        // Pair mode: drive the (now-shared) dropdown split; also updates the static.
        pairSelectorWidget.setActiveTab(group);
        refreshMarketGroupButtons();
    }

    /**
     * T-155: refreshes the segmented-control button labels (with per-group market
     * counts) and highlights the active group. Counts are cheap — a single pass over
     * {@link #getAvailableMarkets()} using {@link ShareVisualHelpers#isCompanyShare}.
     */
    private void refreshMarketGroupButtons() {
        int commodityCount = 0;
        int companyCount = 0;
        for (ItemID id : getAvailableMarkets()) {
            if (ShareVisualHelpers.isCompanyShare(id)) companyCount++;
            else commodityCount++;
        }
        groupCommoditiesButton.setText(Texts.GROUP_COMMODITIES.getString() + " (" + commodityCount + ")");
        groupCompaniesButton.setText(Texts.GROUP_COMPANIES.getString() + " (" + companyCount + ")");
        boolean companies = activeMarketGroup == PairSelectorWidget.Tab.COMPANIES;
        groupCommoditiesButton.setBackgroundColor(companies ? MODE_BUTTON_DEFAULT_COLOR : MODE_BUTTON_SELECTED_COLOR);
        groupCompaniesButton.setBackgroundColor(companies ? MODE_BUTTON_SELECTED_COLOR : MODE_BUTTON_DEFAULT_COLOR);
    }

    /**
     * Toggles between Item/Money mode and Item/Item (pair) mode.
     * Shows/hides the FavoritesBar and PairSelectorWidget accordingly.
     * In pair mode the CandlestickChart switches to cross-rate mode (synthetic OHLC candles),
     * and the orderbook histogram shows the depth estimated from both markets' books
     * (SM-460, {@link OrderbookVolumeHistogram#setPair}): red = B asks paid by A bids above the rate,
     * green = B bids against A asks below it, cumulative per rate bin.
     */
    private void setMode(boolean pairMode) {
        isPairMode = pairMode;
        favoritesBar.setEnabled(!pairMode);
        pairSelectorWidget.setEnabled(pairMode);
        orderMarkerOverlay.setPairMode(pairMode);
        moneyModeButton.setBackgroundColor(pairMode ? MODE_BUTTON_DEFAULT_COLOR : MODE_BUTTON_SELECTED_COLOR);
        pairModeButton.setBackgroundColor(pairMode ? MODE_BUTTON_SELECTED_COLOR : MODE_BUTTON_DEFAULT_COLOR);

        // CandlestickChart and orderbook histogram stay visible in both modes
        tradingPanel.setEnabled(!pairMode);
        interMarketTradingPanel.setEnabled(pairMode);
        // T-123 (untrusted slave gate): override the enable — the user can
        // still switch tabs to view the pair chart, but the mutating panels
        // stay hidden behind the info banner.
        if (isUntrustedSlave()) {
            tradingPanel.setEnabled(false);
            interMarketTradingPanel.setEnabled(false);
        }

        if (pairMode) {
            // Clear the overlay's market association — regular money-market limit orders
            // must not be drawn on the cross-rate chart (wrong price scale), so no stale
            // market ID may leak into pair mode.
            orderMarkerOverlay.setCurrentMarket(null);

            // Restore pair selections from preferences, or initialize from current market
            PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
            if (pairWantMarketID == null && prefs.getLastPairWantMarketID() != null) {
                pairWantMarketID = prefs.getLastPairWantMarketID();
                pairSelectorWidget.setWantMarketID(pairWantMarketID);
            }
            if (pairHaveMarketID == null && prefs.getLastPairHaveMarketID() != null) {
                pairHaveMarketID = prefs.getLastPairHaveMarketID();
                pairSelectorWidget.setHaveMarketID(pairHaveMarketID);
            }
            if (currentMarketID != null && pairWantMarketID == null) {
                pairWantMarketID = currentMarketID;
                pairSelectorWidget.setWantMarketID(pairWantMarketID);
            }

            // If both pair sides are already selected, configure cross-rate mode on the chart
            if (pairHaveMarketID != null && pairWantMarketID != null) {
                IPriceDataProvider crossRate = getMarketManager().getCrossRateMarket(pairHaveMarketID, pairWantMarketID);
                if (crossRate != null) {
                    candlestickChart.setPriceDataProvider(crossRate);
                }
                // Set pair direction on the overlay so order markers display at the correct rate
                orderMarkerOverlay.setPairDirection(pairHaveMarketID, pairWantMarketID);
                pendingOrdersPanel.setPairDirection(pairHaveMarketID);
                // SM-368: a pair restored from the preferences never went through onPairSelected
                applyPairItemNames();
            }
        } else {
            pendingOrdersPanel.setPairDirection(null);
            // When returning to money mode, switch back to the "want" market (primary slot)
            if (pairWantMarketID != null && !pairWantMarketID.equals(currentMarketID)) {
                switchMarket(pairWantMarketID);
            } else if (currentMarketID != null) {
                // Restore the current market on the chart and the order marker overlay
                // (the overlay's market was cleared when pair mode was entered)
                ClientMarket market = getMarket(currentMarketID);
                if (market != null) {
                    candlestickChart.setMarket(market);
                }
                orderMarkerOverlay.setCurrentMarket(currentMarketID);
            }
        }

        // Issue #81: pair mode holds both legs; money mode releases legs no longer shown.
        syncPriceSubscriptions();

        // Trigger re-layout so chart/histogram bounds update for the new mode
        updateLayout(null);
    }

    /**
     * Issue #81: reconciles this screen's price-stream subscriptions with what is in view.
     * Wanted = the current market, plus both pair legs while pair mode is active (the
     * cross-rate chart and the T-158 trading-status UI read both). Subscribes newly wanted
     * markets once and releases markets that left view, so the ref-count in
     * {@link ClientMarket} stays balanced. Call after any change of {@link #currentMarketID},
     * {@link #pairHaveMarketID}, {@link #pairWantMarketID} or {@link #isPairMode}.
     */
    private void syncPriceSubscriptions() {
        Set<ItemID> wanted = new HashSet<>();
        if (currentMarketID != null && tradingActive) wanted.add(currentMarketID); // SM-439: paused = nothing in view
        if (isPairMode && tradingActive) {
            if (pairHaveMarketID != null) wanted.add(pairHaveMarketID);
            if (pairWantMarketID != null) wanted.add(pairWantMarketID);
        }
        // Release markets that left view (a deleted market is already gone -> just drop it)
        subscribedMarketIDs.removeIf(id -> {
            if (wanted.contains(id)) return false;
            ClientMarket m = getMarket(id);
            if (m != null) m.unsubscribeFromMarketPriceUpdate();
            return true;
        });
        // Subscribe markets newly in view (only once per screen)
        for (ItemID id : wanted) {
            if (subscribedMarketIDs.contains(id)) continue;
            ClientMarket m = getMarket(id);
            if (m != null) {
                m.subscribeToMarketPriceUpdate();
                subscribedMarketIDs.add(id);
            }
        }
    }

    /**
     * Called when the pair selector widget fires a pair change event.
     * Subscribes to both market price streams and updates the chart to show
     * the "have" market as a fallback (pair-specific chart is IMT-15).
     */
    private void onPairSelected(PairSelectorWidget.PairSelection selection) {
        pairHaveMarketID = selection.haveMarketID;
        pairWantMarketID = selection.wantMarketID;

        // Persist pair selections to player preferences
        PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
        prefs.setLastPairHaveMarketID(pairHaveMarketID);
        prefs.setLastPairWantMarketID(pairWantMarketID);
        StockMarketGuiElement.updatePlayerPreferences(prefs);

        // Update the overlay's pair direction so limit order markers display at the correct rate
        orderMarkerOverlay.setPairDirection(pairHaveMarketID, pairWantMarketID);

        // In pair mode, switch the chart/trading panel to show the "have" market as fallback
        if (pairHaveMarketID != null && !pairHaveMarketID.equals(currentMarketID)) {
            switchMarketInternal(pairHaveMarketID);
        }

        // Hold both legs, release the previous pair's legs (Issue #81)
        syncPriceSubscriptions();

        // Configure candlestick chart for cross-rate mode via the market manager
        if (pairHaveMarketID != null && pairWantMarketID != null) {
            IPriceDataProvider crossRate = getMarketManager().getCrossRateMarket(pairHaveMarketID, pairWantMarketID);
            if (crossRate != null) {
                candlestickChart.setPriceDataProvider(crossRate);
            }
        }

        applyPairItemNames();
    }

    /**
     * Gives the inter-market trading panel the names of the pair's items (its rate and estimated-cost
     * texts end in them). SM-368: also called when pair mode opens with a pair restored from the
     * preferences, which used to leave the names empty ("Rate: 9.50 /").
     */
    private void applyPairItemNames() {
        // prefer company displayName if this ItemID is a stamped share (T-147)
        if (pairHaveMarketID != null) {
            interMarketTradingPanel.setHaveItemName(ShareVisualHelpers.getDisplayName(pairHaveMarketID, ClientMarketManager.marketStack(pairHaveMarketID).getHoverName()).getString());
        }
        if (pairWantMarketID != null) {
            interMarketTradingPanel.setWantItemName(ShareVisualHelpers.getDisplayName(pairWantMarketID, ClientMarketManager.marketStack(pairWantMarketID).getHoverName()).getString());
        }
    }

    /**
     * Internal market switch that updates chart and trading panel without triggering
     * a FavoritesBar rebuild. Used by pair mode to switch the fallback display market.
     */
    private void switchMarketInternal(ItemID newMarketID) {
        currentMarketID = newMarketID;
        syncPriceSubscriptions();
        ClientMarket market = getMarket(newMarketID);
        if (market != null) {
            candlestickChart.setMarket(market);
            // Only bind the overlay to the market in money mode — in pair mode the overlay
            // must stay unbound so money-market limit orders are never drawn on the
            // cross-rate chart (their prices are money-denominated, not cross rates).
            if (!isPairMode) {
                orderMarkerOverlay.setCurrentMarket(newMarketID);
            }
            // prefer company displayName if this ItemID is a stamped share (T-147)
            tradingPanel.setItemName(ShareVisualHelpers.getDisplayName(newMarketID, ClientMarketManager.marketStack(newMarketID).getHoverName()).getString());
            tradingPanel.setLimitPrice(market.getCurrentMarketRealPrice());
            tradingPanel.setCurrentMarketPrice(market.getCurrentMarketRealPrice());
            // T-158: open/closed/maintenance state follows on the next tick (updateTradingStatusUI()).
        }

        refreshTradingPanelBalances();
        orderHistoryPanel.setCurrentMarketID(newMarketID);
        transactionHistoryPanel.refresh(newMarketID);
    }

    private @Nullable ClientMarket getValidMarketForOrder()
    {
        if(currentMarketID == null)
        {
            warn("No market selected");
            return null;
        }
        if(selectedBankAccountNr == -1)
        {
            warn("No bank account selected yet");
            showNotice(orderRefusal("NO_BANK_ACCOUNT", 0)); // SM-550
            return null;
        }
        ClientMarket market = getMarket(currentMarketID);
        if(market == null)
        {
            warn("Market is no longer available: " + currentMarketID);
            showNotice(orderRefusal("NO_SUCH_MARKET", 0));
            return null;
        }
        return market;
    }
    /**
     * T-131 (Bug A diagnostics): reports the outcome of a create-order request: every refusal is logged and shown
     * to the player (SM-550).
     * @param result the server response for the create-order request
     */
    private void logOrderResult(CreateOrderRequest.OutputData result) {
        if (result.status != CreateOrderRequest.Status.CREATED) {
            warn("Order rejected: " + result.status);
            showNotice(orderRefusal(result.status.name(), result.detail));
        }
    }

    /**
     * SM-550: the text for a refused order.
     *
     * @param code   a {@link CreateOrderRequest.Status} name or an error code of
     *               {@link PlaceInterMarketOrderRequest.OutputData#errorMessage} (without its number)
     * @param detail the max order size for ORDER_TOO_LARGE, the remaining ms for TRADING_TOO_FAST, else unused
     * @return the translated reason; a general "refused" text for an unknown code
     */
    public static Component orderRefusal(String code, long detail) {
        String key = code.replaceFirst("_(HAVE|WANT)$", "").replaceFirst("_ITEMS$", "_ITEM").toLowerCase(java.util.Locale.ROOT);
        String full = "message.stockmarket.order_status." + key;
        if (!net.minecraft.locale.Language.getInstance().has(full))
            return Component.translatable("message.stockmarket.order_status.refused", code);
        if (key.equals("order_too_large"))
            return Component.translatable(full, detail);
        if (key.equals("trading_too_fast")) // seconds with one decimal, e.g. "0.3"
            return Component.translatable(full, String.format(java.util.Locale.ROOT, "%.1f", Math.max(0.1, detail / 1000.0)));
        return Component.translatable(full);
    }

    /** Shows why an inter-market order was refused; codes may carry a number after a colon (T-166). */
    private static void showInterMarketError(@Nullable String errorMessage) {
        if (errorMessage == null) errorMessage = "UNKNOWN";
        int colon = errorMessage.indexOf(':');
        long value = 0;
        if (colon >= 0) {
            try {
                value = Long.parseLong(errorMessage.substring(colon + 1));
            } catch (NumberFormatException ignored) {
                // the text then shows 0
            }
            errorMessage = errorMessage.substring(0, colon);
        }
        showNotice(orderRefusal(errorMessage, value));
    }

    /** SM-550: a result on the open screen ({@link ScreenNotice}), in the chat if it was closed. Any thread. */
    private static void showNotice(Component message) {
        Minecraft.getInstance().execute(() -> {
            if (screenOpen)
                ScreenNotice.show(message);
            else if (Minecraft.getInstance().player != null)
                net.kroia.modutilities.PlayerCompat.sendMessage(Minecraft.getInstance().player, message, false);
        });
    }

    /**
     * T-227: an order request that got no answer: it may have been placed, so the player should check their orders
     * before trying again. Safe to call from any thread.
     */
    private static void showOrderOutcomeUnknown() {
        showNotice(Component.translatable("message.stockmarket.order_status.outcome_unknown"));
    }

    /** T-158: tells the player the market is closed. */
    private void showMarketClosedMessage() {
        showNotice(orderRefusal("MARKET_CLOSED", 0));
    }

    /**
     * SM-550: shows a refused or unanswered cancel request.
     *
     * @param cancel the answer of a cancel request
     */
    public static void reportCancel(CompletableFuture<Boolean> cancel) {
        cancel.whenComplete((cancelled, error) -> {
            if (error != null || cancelled == null)
                showNotice(Component.translatable("message.stockmarket.order_status.cancel_unknown"));
            else if (!cancelled)
                showNotice(Component.translatable("message.stockmarket.order_status.cancel_failed"));
        });
    }

    private void onBuyMarket(double quantity)
    {
        ClientMarket market = getValidMarketForOrder();
        if(market == null) return;
        market.createMarketOrder(selectedBankAccountNr, quantity).whenComplete((result, error) -> onButtonOrderResult(market.getItemID(), result, error));
    }
    private void onSellMarket(double quantity)
    {
        ClientMarket market = getValidMarketForOrder();
        if(market == null) return;
        market.createMarketOrder(selectedBankAccountNr, -quantity).whenComplete((result, error) -> onButtonOrderResult(market.getItemID(), result, error));
    }
    private void onBuyLimit(double quantity, double price)
    {
        ClientMarket market = getValidMarketForOrder();
        if(market == null) return;
        market.createLimitOrder(selectedBankAccountNr, quantity, price).whenComplete((result, error) -> onButtonOrderResult(market.getItemID(), result, error));
    }
    private void onSellLimit(double quantity, double price)
    {
        ClientMarket market = getValidMarketForOrder();
        if(market == null) return;
        market.createLimitOrder(selectedBankAccountNr, -quantity, price).whenComplete((result, error) -> onButtonOrderResult(market.getItemID(), result, error));
    }

    /**
     * BUY want-items at market rate: spend have-items to acquire want-items.
     * Converts want-quantity to have-volume using current market prices, since
     * PlaceInterMarketOrderRequest takes the have-item volume.
     */
    private void onInterMarketBuy(double wantQuantity) {
        if (pairHaveMarketID == null || pairWantMarketID == null || selectedBankAccountNr == -1) return;
        ClientMarket haveM = getMarket(pairHaveMarketID);
        ClientMarket wantM = getMarket(pairWantMarketID);
        if (haveM == null || wantM == null) return;
        double havePrice = haveM.getCurrentMarketRealPrice();
        double wantPrice = wantM.getCurrentMarketRealPrice();
        double haveVolume = (havePrice > 0) ? wantQuantity * wantPrice / havePrice : 0;
        if (haveVolume <= 0) return;
        long targetBuyRaw = Math.round(wantQuantity * getItemFractionScaleFactor());
        PlaceInterMarketOrderRequest.InputData input = new PlaceInterMarketOrderRequest.InputData(
                pairHaveMarketID, pairWantMarketID, selectedBankAccountNr, haveVolume, 0L, targetBuyRaw);
        BACKEND_INSTANCES.NETWORKING.PLACE_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(input)
                .whenComplete((result, error) -> {
                    if (error != null || result == null) { showOrderOutcomeUnknown(); return; } // T-227, not resent
                    if (!result.success) showInterMarketError(result.errorMessage);
                    else startTradeCooldown(input.haveItemID()); // T-179
                });
    }

    /**
     * SELL want-items at market rate: sell want-items to receive have-items.
     * Reverses the direction so haveItemID=WANT (selling want-items) and
     * wantItemID=HAVE (receiving have-items).
     */
    private void onInterMarketSell(double wantQuantity) {
        if (pairHaveMarketID == null || pairWantMarketID == null || selectedBankAccountNr == -1) return;
        // Reverse direction: selling want-items to receive have-items
        PlaceInterMarketOrderRequest.InputData input = new PlaceInterMarketOrderRequest.InputData(
                pairWantMarketID, pairHaveMarketID, selectedBankAccountNr, wantQuantity, 0L, 0L);
        BACKEND_INSTANCES.NETWORKING.PLACE_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(input)
                .whenComplete((result, error) -> {
                    if (error != null || result == null) { showOrderOutcomeUnknown(); return; } // T-227, not resent
                    if (!result.success) showInterMarketError(result.errorMessage);
                    else startTradeCooldown(input.haveItemID()); // T-179
                });
    }

    /**
     * BUY LIMIT want-items: buy want-items with a rate limit.
     * Converts want-quantity to have-volume using the rate limit, since
     * PlaceInterMarketOrderRequest takes the have-item volume.
     */
    private void onInterMarketBuyLimit(double wantQuantity, double rateLimit) {
        if (pairHaveMarketID == null || pairWantMarketID == null || selectedBankAccountNr == -1) return;
        // haveVolume = wantQuantity * rateLimit (rate is have-per-want)
        double haveVolume = wantQuantity * rateLimit;
        if (haveVolume <= 0) return;
        long rawRateLimit = Math.round(rateLimit * getItemFractionScaleFactor());
        long targetBuyRaw = Math.round(wantQuantity * getItemFractionScaleFactor());
        PlaceInterMarketOrderRequest.InputData input = new PlaceInterMarketOrderRequest.InputData(
                pairHaveMarketID, pairWantMarketID, selectedBankAccountNr, haveVolume, rawRateLimit, targetBuyRaw);
        BACKEND_INSTANCES.NETWORKING.PLACE_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(input)
                .whenComplete((result, error) -> {
                    if (error != null || result == null) { showOrderOutcomeUnknown(); return; } // T-227, not resent
                    if (!result.success) showInterMarketError(result.errorMessage);
                    else startTradeCooldown(input.haveItemID()); // T-179
                });
    }

    /**
     * SELL LIMIT want-items: sell want-items with a rate limit.
     * Reverses the direction so haveItemID=WANT and wantItemID=HAVE.
     * The rate limit is inverted (1/rateLimit) since the direction is reversed.
     */
    private void onInterMarketSellLimit(double wantQuantity, double rateLimit) {
        if (pairHaveMarketID == null || pairWantMarketID == null || selectedBankAccountNr == -1) return;
        // Reverse direction: selling want-items to receive have-items
        // Invert rate: original rateLimit is have-per-want, reversed is want-per-have = 1/rateLimit
        long rawRateLimit = (rateLimit > 0) ? Math.round((1.0 / rateLimit) * getItemFractionScaleFactor()) : 0L;
        PlaceInterMarketOrderRequest.InputData input = new PlaceInterMarketOrderRequest.InputData(
                pairWantMarketID, pairHaveMarketID, selectedBankAccountNr, wantQuantity, rawRateLimit, 0L);
        BACKEND_INSTANCES.NETWORKING.PLACE_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(input)
                .whenComplete((result, error) -> {
                    if (error != null || result == null) { showOrderOutcomeUnknown(); return; } // T-227, not resent
                    if (!result.success) showInterMarketError(result.errorMessage);
                    else startTradeCooldown(input.haveItemID()); // T-179
                });
    }

    private long getItemFractionScaleFactor() {
        return net.kroia.banksystem.BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
    }

    /**
     * Cancels an order directly from the chart overlay cancel button.
     */
    private void onCancelOrderFromChart(Order order) {
        CancelOrderRequest.InputData input = new CancelOrderRequest.InputData(
                order.getItemID(),
                order.getTime(),
                order.getType().ordinal(),
                order.getStartPrice(),
                order.getTargetVolume()
        );
        reportCancel(BACKEND_INSTANCES.NETWORKING.CANCEL_ORDER_REQUEST.sendRequestToServer(input));
    }

    /**
     * Cancels an inter-market order directly from the chart overlay cancel button.
     */
    private void onCancelInterMarketOrderFromChart(InterMarketOrder order) {
        reportCancel(BACKEND_INSTANCES.NETWORKING.CANCEL_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(order.getInterMarketGroupID()));
    }

    /**
     * Moves an inter-market order by cancelling the old one and placing a new limit order
     * at the new rate with the same volume. The newRate is in the pair view's direction
     * (have-per-want).
     */
    private void onMoveInterMarketOrderFromChart(InterMarketOrder order, double newRate) {
        if (pairHaveMarketID == null || pairWantMarketID == null || selectedBankAccountNr == -1) return;
        if (newRate <= 0) return;
        // T-158: same as onMoveOrderFromChart - the re-placement needs both legs open.
        if (getEffectiveTradingState(order.getSellItemID()) != MarketSettings.TradingState.OPEN
                || getEffectiveTradingState(order.getBuyItemID()) != MarketSettings.TradingState.OPEN) {
            showMarketClosedMessage();
            return;
        }

        boolean orderMatchesPairDirection = order.getSellItemID().equals(pairHaveMarketID);
        // Capture original parameters for rollback if the new order placement fails
        double fallbackHaveVolume = MarketManager.convertToRealAmountStatic(-order.getSellOrder().getRemainingVolume());
        long fallbackRateLimit = order.getCrossRateLimit();
        long fallbackTargetBuy = order.getTargetBuyVolume();

        BACKEND_INSTANCES.NETWORKING.CANCEL_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(order.getInterMarketGroupID())
                .thenAccept(success -> {
                    Minecraft.getInstance().execute(() -> {
                        if (!success) {
                            warn("Failed to cancel inter-market order for move");
                            showNotice(Component.translatable("message.stockmarket.order_status.cancel_failed"));
                            return;
                        }

                        PlaceInterMarketOrderRequest.InputData input;
                        if (orderMatchesPairDirection) {
                            // Order sells have-items → buys want-items (buy direction in pair view)
                            // Compute haveVolume in integer space to match the server's formula exactly:
                            // server: buyVol = rawHaveVol * SF / rawRate → must equal rawBuyVol
                            long rawBuyVolume = order.getTargetBuyVolume();
                            long SF = getItemFractionScaleFactor();
                            long rawRateLimit = Math.round(newRate * SF);
                            long rawHaveVolume = rawBuyVolume * rawRateLimit / SF;
                            double haveVolume = MarketManager.convertToRealAmountStatic(rawHaveVolume);
                            input = new PlaceInterMarketOrderRequest.InputData(
                                    pairHaveMarketID, pairWantMarketID, selectedBankAccountNr, haveVolume, rawRateLimit, rawBuyVolume);
                        } else {
                            // Order sells want-items → buys have-items (sell direction in pair view)
                            double wantVolume = MarketManager.convertToRealAmountStatic(order.getTargetSellVolume());
                            double invertedRate = 1.0 / newRate;
                            long rawRateLimit = Math.round(invertedRate * getItemFractionScaleFactor());
                            input = new PlaceInterMarketOrderRequest.InputData(
                                    pairWantMarketID, pairHaveMarketID, selectedBankAccountNr, wantVolume, rawRateLimit, 0L);
                        }

                        BACKEND_INSTANCES.NETWORKING.PLACE_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(input)
                                .thenAccept(result -> {
                                    if (!result.success) {
                                        warn("Move inter-market order failed (" + result.errorMessage + "), restoring original");
                                        showInterMarketError(result.errorMessage);
                                        PlaceInterMarketOrderRequest.InputData fallback = new PlaceInterMarketOrderRequest.InputData(
                                                order.getSellItemID(), order.getBuyItemID(), selectedBankAccountNr,
                                                fallbackHaveVolume, fallbackRateLimit, fallbackTargetBuy);
                                        // T-166: the restore is covered by the server-side move credit from the
                                        // cancel above, so max order size / cooldown cannot reject it.
                                        BACKEND_INSTANCES.NETWORKING.PLACE_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(fallback)
                                                .thenAccept(fb -> {
                                                    if (!fb.success) {
                                                        error("Failed to restore original inter-market order: " + fb.errorMessage);
                                                        showNotice(Component.translatable("message.stockmarket.order_status.restore_failed"));
                                                    }
                                                });
                                    }
                                });
                    });
                });
    }

    /**
     * Moves an order by cancelling the old one and creating a new limit order
     * at the new price with the remaining volume.
     */
    private void onMoveOrderFromChart(Order order, double newPrice) {
        // T-158: a move is cancel + re-create. On a closed/under-maintenance market the re-create (and the
        // restore) would be rejected and the order lost, so refuse the move; the marker snaps back.
        if (getEffectiveTradingState(order.getItemID()) != MarketSettings.TradingState.OPEN) {
            showMarketClosedMessage();
            return;
        }
        CancelOrderRequest.InputData cancelInput = new CancelOrderRequest.InputData(
                order.getItemID(),
                order.getTime(),
                order.getType().ordinal(),
                order.getStartPrice(),
                order.getTargetVolume()
        );
        double originalPrice = MarketManager.convertToRealAmountStatic(order.getStartPrice());
        BACKEND_INSTANCES.NETWORKING.CANCEL_ORDER_REQUEST.sendRequestToServer(cancelInput)
                .thenAccept(success -> {
                    if (!success) {
                        warn("Failed to cancel order for move operation");
                        showNotice(Component.translatable("message.stockmarket.order_status.cancel_failed"));
                        return;
                    }
                    double remainingVolume = MarketManager.convertToRealAmountStatic(order.getRemainingVolume());
                    ClientMarket market = getMarket(order.getItemID());
                    if (market == null || selectedBankAccountNr == -1) {
                        warn("Cannot place moved order: market or bank account unavailable");
                        return;
                    }
                    market.createLimitOrder(selectedBankAccountNr, remainingVolume, newPrice)
                            .thenAccept(result -> {
                                if (result.status != CreateOrderRequest.Status.CREATED) {
                                    warn("Move order failed (" + result.status + "), restoring at original price");
                                    logOrderResult(result);
                                    // T-166: the move and this restore are covered by the server-side move
                                    // credit from the cancel above, so max order size / cooldown cannot reject them.
                                    market.createLimitOrder(selectedBankAccountNr, remainingVolume, originalPrice)
                                            .thenAccept(fallback -> {
                                                if (fallback.status != CreateOrderRequest.Status.CREATED) {
                                                    error("Failed to restore original order: " + fallback.status);
                                                    showNotice(Component.translatable("message.stockmarket.order_status.restore_failed"));
                                                }
                                            });
                                }
                            });
                });
    }

}
