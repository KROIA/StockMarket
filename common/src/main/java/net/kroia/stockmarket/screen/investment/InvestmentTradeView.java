package net.kroia.stockmarket.screen.investment;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.screen.custom.BankAccountSelectionScreen;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.networking.client_server.streaming.StreamSystem;
import net.kroia.stockmarket.client.company.ShareVisualHelpers;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.networking.request.IndexTradeRequest;
import net.kroia.stockmarket.networking.request.InvestmentLimitOrderRequest;
import net.kroia.stockmarket.networking.request.InvestmentOrderRequest;
import net.kroia.stockmarket.networking.request.InvestmentTransferRequest;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.screen.widgets.OrderMarkerOverlay;
import net.kroia.stockmarket.screen.widgets.OrderbookVolumeHistogram;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-440: the "Trade" view of the investment screens, self-contained so the root tabs (SM-439) can host it: account
 * header, the reused candlestick chart with the order-book histogram, the market list, the order panel and the
 * position panel. Lives on the account stream while it is shown ({@link #start} / {@link #stop}).
 * <p>
 * Holds the state the panels share: the selected account and market, the last {@link InvestmentSnapshot} and the
 * markets learned to be close-only. All requests of the panels go through it ({@link #order}, {@link #limit},
 * {@link #transfer}).
 */
public class InvestmentTradeView extends StockMarketGuiElement
{
    private static final int HEADER_H = 18, BANNER_H = 13;
    private static final long SUMMARY_REFRESH_MS = 500;

    private final Label titleLabel = InvestmentUi.label(InvestmentUi.tr("trade_title"));
    /** SM-503: the market (or index key) last shown, kept while the client runs and shown again when the tab opens. */
    private static ItemID lastMarket = null;
    private final Label equityLabel = InvestmentUi.tip(InvestmentUi.label(""), "equity");
    private final Label unrealLabel = InvestmentUi.tip(InvestmentUi.label(""), "unreal");
    private final Label freeLabel = InvestmentUi.tip(InvestmentUi.label(""), "free");
    private final BankAccountSelectionScreen.AccountButton accountButton = new BankAccountSelectionScreen.AccountButton();
    private final Label banner = InvestmentUi.label("");
    private final net.kroia.modutilities.gui.elements.Button depositBtn = InvestmentUi.tip(InvestmentUi.button(
            InvestmentUi.tr("deposit"), () -> openDialog(InvestmentTransferDialog.Mode.DEPOSIT, false)), "deposit");
    private final net.kroia.modutilities.gui.elements.Button withdrawBtn = InvestmentUi.tip(InvestmentUi.button(
            InvestmentUi.tr("withdraw"), () -> openDialog(InvestmentTransferDialog.Mode.WITHDRAW, false)), "withdraw");
    private final CandlestickChart chart = new CandlestickChart();
    private final OrderbookVolumeHistogram histogram;
    private final OrderMarkerOverlay tagOverlay = new OrderMarkerOverlay();
    private final InvestmentChartOverlay lineOverlay = new InvestmentChartOverlay();
    private final InvestmentMarketList marketList;
    private final InvestmentOrderPanel orderPanel;
    private final InvestmentPositionPanel positionPanel;

    private int accountNr = -1;
    private @Nullable BankAccountData accountData;
    private @Nullable InvestmentSnapshot snapshot;
    private @Nullable UUID streamId;
    private @Nullable ItemID itemID;
    private @Nullable ClientMarket subscribed;
    /** SM-466: the chart data of the shown index; null while an item is shown. {@link #itemID} is then the index key. */
    private @Nullable IndexPriceProvider indexProvider;
    /** SM-466: an index asked for before the index list arrived (preselect from the portfolio). */
    private @Nullable ItemID pendingIndex;
    private long pendingIndexAt;
    private int seenIndexVersion = 0;
    /** Markets an opening order was refused on with NOT_ALLOWED: close-only even before the next snapshot says so. */
    private final Set<ItemID> closeOnly = new HashSet<>();
    private @Nullable Result lastResult;
    private int knownMarketCount = -1;
    private long lastSummaryRefresh;
    /** Take profit / stop loss entered with an opening order: placed once the position exists. */
    private @Nullable ItemID attachFor;
    private long attachTpPrice, attachTpAmount, attachSlPrice;

    public InvestmentTradeView()
    {
        super();
        chart.setViewportKeyPrefix("invest:"); // SM-514: own saved chart views, separate from the Trading tab
        histogram = new OrderbookVolumeHistogram(chart);
        chart.addOverlay(lineOverlay);
        chart.addOverlay(tagOverlay);
        tagOverlay.setOnMoveOrder(this::onTagMoved);
        tagOverlay.setOnCancelOrder(this::onTagCancelled);

        banner.setTextColor(InvestmentUi.TEXT_WARN);
        banner.setEnableBackground(true);
        banner.setBackgroundColor(0xCC401010);
        banner.setEnabled(false);

        for (GuiElement child : accountButton.getChilds())
            if (child instanceof Label) child.setTextFontScale(0.8f);
        accountButton.setOnFallingEdge(this::openAccountSelection);

        marketList = new InvestmentMarketList(this);
        orderPanel = new InvestmentOrderPanel(this);
        positionPanel = new InvestmentPositionPanel(this);

        addChild(titleLabel);
        addChild(equityLabel);
        addChild(unrealLabel);
        addChild(freeLabel);
        addChild(accountButton);
        addChild(depositBtn);
        addChild(withdrawBtn);
        addChild(banner);
        addChild(chart);
        addChild(histogram);
        addChild(marketList);
        addChild(orderPanel);
        addChild(positionPanel);
    }

    // ── lifecycle ────────────────────────────────────────────────────────────

    /**
     * Starts the view: selects the account and the market and starts the account stream.
     *
     * @param preselect the market to show, or null for the first listed one
     * @param account   the bank / investment account, or -1 for the player's personal account
     */
    public void start(@Nullable ItemID preselect, int account)
    {
        InvestmentIndices.refresh();
        var memPrefs = getPlayerPreferences();
        ItemID remembered = lastMarket != null ? lastMarket : memPrefs.getLastInvestmentMarketID(); // SM-514: after a client restart the saved one
        if (remembered != null) preselect = remembered; // SM-503/SM-514: this tab's own last market wins over the Trading tab's market the host passes
        if (preselect != null && InvestmentIndices.isIndex(preselect)) { pendingIndex = preselect; pendingIndexAt = System.currentTimeMillis(); }
        else if (preselect != null && isListed(preselect)) showMarket(preselect);
        if (account >= 0) setAccount(account);
        else
        {
            UUID uuid = getThisPlayerUUID();
            if (uuid != null)
                getBankManager().getPersonalBankAccountDataAsync(uuid).thenAccept(d -> {
                    if (d != null) Minecraft.getInstance().execute(() -> { if (accountNr < 0) setAccount(d.accountNumber); });
                });
        }
        restoreRememberedAccount();
    }

    /** SM-497: the account the player last chose here (stored on the server per player) replaces the default one, if it is still usable. */
    private void restoreRememberedAccount()
    {
        var prefs = getPlayerPreferences();
        int remembered = prefs == null ? -1 : prefs.getLastInvestmentAccountNr();
        if (remembered < 0) return;
        getBankManager().getBankAccountDataAsync(remembered).thenAccept(d -> {
            if (d != null && d.accountNumber == remembered)
                Minecraft.getInstance().execute(() -> { if (accountNr != remembered) setAccount(remembered); });
        });
    }

    /** Stops the account stream and the price subscription. Call when the host screen closes. */
    public void stop()
    {
        stopStream();
        chart.setMarket(null);
        leaveIndex();
        if (subscribed != null) subscribed.unsubscribeFromMarketPriceUpdate();
        subscribed = null;
    }

    private void stopStream()
    {
        if (streamId != null) StreamSystem.stopStream(streamId);
        streamId = null;
    }

    /** Switches to another investment account (the bank account of the same number). */
    public void setAccount(int nr)
    {
        stopStream();
        accountNr = nr;
        snapshot = null;
        attachFor = null;
        getBankManager().getBankAccountDataAsync(nr).thenAccept(d -> Minecraft.getInstance().execute(() -> {
            if (d == null || d.accountNumber != accountNr) return;
            accountData = d;
            accountButton.setAccountData(d);
        }));
        streamId = StreamSystem.startServerToClientStream(BACKEND_INSTANCES.NETWORKING.INVESTMENT_ACCOUNT_STREAM, nr,
                this::onSnapshot, () -> streamId = null);
        requestSnapshot();
        refresh();
    }

    /** Opens the bank account selection; the chosen account is shown (also used by the portfolio view). */
    void openAccountSelection()
    {
        Screen parent = net.kroia.modutilities.gui.client.ClientCompat.screen();
        UUID uuid = getThisPlayerUUID();
        if (uuid == null) return;
        BankAccountSelectionScreen popup = new BankAccountSelectionScreen(parent, uuid,
                nr -> Minecraft.getInstance().execute(() -> {
                    setAccount(nr);
                    var prefs = getPlayerPreferences(); // SM-497: remembered on the server
                    if (prefs != null)
                    {
                        prefs.setLastInvestmentAccountNr(nr);
                        updatePlayerPreferences(prefs);
                    }
                }),
                BankPermission.DEPOSIT.getValue() | BankPermission.WITHDRAW.getValue(), true, true);
        Minecraft.getInstance().execute(() -> ClientCompat.setScreen(popup));
    }

    /** Asks the server for a fresh snapshot (the stream only sends changes). */
    void requestSnapshot()
    {
        int nr = accountNr;
        if (nr < 0) return;
        BACKEND_INSTANCES.NETWORKING.INVESTMENT_SNAPSHOT_REQUEST.sendRequestToServer(nr)
                .thenAccept(s -> Minecraft.getInstance().execute(() -> onSnapshot(s)));
    }

    private void onSnapshot(@Nullable InvestmentSnapshot s)
    {
        if (s == null || s.accountNr() != accountNr) return;
        snapshot = s;
        placeAttachments();
        refresh();
    }

    // ── market selection ─────────────────────────────────────────────────────

    /** @return true if the market can be shown here: it exists and is not a company share */
    /** SM-514: stores the shown market or index key in the player's preferences (own field, not the Trading view's), only when it changed. */
    private void rememberMarket(ItemID id)
    {
        var prefs = getPlayerPreferences();
        ItemID saved = prefs.getLastInvestmentMarketID();
        if (saved != null && saved.getShort() == id.getShort()) return;
        prefs.setLastInvestmentMarketID(id);
        updatePlayerPreferences(prefs);
    }

    boolean isListed(ItemID id)
    {
        if (InvestmentIndices.isIndex(id)) return InvestmentIndices.info(IndexTrading.indexIdOf(id)) != null; // SM-466
        return getAvailableMarkets().contains(id) && !ShareVisualHelpers.isCompanyShare(id) && isMarketVisible(id);
    }

    /** Shows a market: chart, histogram, order and position panels. */
    public void showMarket(ItemID id)
    {
        if (InvestmentIndices.isIndex(id)) // SM-466: the key of an index shows the index
        {
            showIndex(IndexTrading.indexIdOf(id));
            return;
        }
        if (id.equals(itemID) && indexProvider == null && subscribed != null) return; // SM-496: after stop() the chart has to be set again
        ClientMarket market = getMarket(id);
        if (market == null) return;
        leaveIndex();
        if (subscribed != null) subscribed.unsubscribeFromMarketPriceUpdate();
        market.subscribeToMarketPriceUpdate();
        subscribed = market;
        itemID = id;
        lastMarket = id;
        rememberMarket(id);
        attachFor = null;
        chart.setMarket(market);
        tagOverlay.setCurrentMarket(id);
        orderPanel.onMarketChanged();
        refresh();
    }

    /**
     * SM-466: shows an index: the chart is built from the candles of its legs, the histogram estimates the depth from
     * their order books, and the panels work on the index position. The legs' price streams are subscribed.
     *
     * @param indexId the index number
     */
    public void showIndex(int indexId)
    {
        ItemID key = IndexTrading.key(indexId);
        IndexTrading.Info info = InvestmentIndices.info(indexId);
        if (info == null)
        {
            pendingIndex = key; // the list is on its way
            pendingIndexAt = System.currentTimeMillis();
            return;
        }
        if (indexProvider != null && key.equals(itemID)) return;
        List<ClientMarket> legs = new ArrayList<>();
        for (IndexDefinition.Leg l : info.def().legs())
        {
            ClientMarket m = getMarket(l.item());
            if (m == null) return; // a leg market is missing: nothing to chart
            legs.add(m);
        }
        leaveIndex();
        if (subscribed != null) subscribed.unsubscribeFromMarketPriceUpdate();
        subscribed = null;
        for (ClientMarket m : legs) m.subscribeToMarketPriceUpdate();
        indexProvider = new IndexPriceProvider(info.def(), legs);
        itemID = key;
        lastMarket = key;
        rememberMarket(key);
        attachFor = null;
        boolean signed = InvestmentIndices.hasShortLeg(key);
        chart.setAllowNegativePrices(signed);
        lineOverlay.setSigned(signed);
        chart.setPriceDataProvider(indexProvider);
        List<OrderbookVolumeHistogram.IndexLeg> hist = new ArrayList<>();
        for (int i = 0; i < legs.size(); i++)
            hist.add(new OrderbookVolumeHistogram.IndexLeg(legs.get(i), info.def().legs().get(i).quantity(),
                    ClientMarketManager.marketStack(info.def().legs().get(i).item()).getHoverName().getString()));
        histogram.setIndex(hist);
        tagOverlay.setCurrentMarket(key); // SM-502: the index's orders and stop loss get their line, drag handle and X like an item's
        tagOverlay.setSigned(signed);
        orderPanel.onMarketChanged();
        refresh();
    }

    /** Leaves the index mode: unsubscribes the legs and gives the chart back to the item markets. */
    private void leaveIndex()
    {
        if (indexProvider == null) return;
        for (ClientMarket m : indexProvider.legs()) m.unsubscribeFromMarketPriceUpdate();
        indexProvider = null;
        histogram.setIndex(null);
        chart.setAllowNegativePrices(false);
        lineOverlay.setSigned(false);
        tagOverlay.setSigned(false);
    }

    /** @return true while an index (not an item) is shown */
    boolean isIndexShown() { return indexProvider != null && InvestmentIndices.isIndex(itemID); }

    /** @return the shown index as the server last reported it (state, openAllowed), or null */
    @Nullable IndexTrading.Info indexInfo() { return isIndexShown() ? InvestmentIndices.infoOf(itemID) : null; }

    /** @return the leverages a new position of the shown item or index may use */
    List<Integer> leverages()
    {
        IndexTrading.Info info = indexInfo();
        if (info != null)
        {
            List<Integer> out = new ArrayList<>();
            for (int l : info.def().leverages) out.add(l);
            return out;
        }
        if (snapshot == null) return List.of();
        InvestmentSnapshot.MarketRule rule = itemID == null ? null : snapshot.market(itemID); // SM-436: the market's own list
        return rule != null && !rule.leverages().isEmpty() ? rule.leverages() : snapshot.leverages();
    }

    /**
     * SM-496: the trading state of the shown market (an index: its most restrictive leg), same source as the Trading
     * tab (the market's price stream); OPEN while unknown.
     */
    MarketSettings.TradingState tradingState()
    {
        List<ClientMarket> ms = indexProvider != null ? indexProvider.legs() : market() == null ? List.of() : List.of(market());
        MarketSettings.TradingState state = MarketSettings.TradingState.OPEN;
        for (ClientMarket m : ms)
        {
            var st = m.getTradingStatus();
            if (st != null && st.getTradingState().ordinal() > state.ordinal()) state = st.getTradingState(); // OPEN < CLOSED < MAINTENANCE
        }
        return state;
    }

    /** @return the banner text of a closed or maintenance market (the Trading tab's texts), or "" while open */
    private String tradingBannerText()
    {
        MarketSettings.TradingState state = tradingState();
        if (state == MarketSettings.TradingState.OPEN) return "";
        if (state == MarketSettings.TradingState.MAINTENANCE)
            for (ClientMarket m : indexProvider != null ? indexProvider.legs() : market() == null ? List.<ClientMarket>of() : List.of(market()))
            {
                var st = m.getTradingStatus();
                if (st != null && st.getTradingState() == state && !st.maintenanceReason().isEmpty())
                    return Component.translatable(st.maintenanceReason()).getString();
            }
        return Component.translatable("gui.stockmarket.trade_screen." + (state == MarketSettings.TradingState.MAINTENANCE ? "maintenance" : "market_closed")).getString();
    }

    /** @return the shown index's gross value per index unit ({@code Σ |quantity| × leg price}), raw; 0 for an item */
    long grossPerUnit()
    {
        if (indexProvider == null || !indexProvider.legsReady()) return 0; // SM-480: no partial sums
        long sum = 0;
        List<IndexDefinition.Leg> defLegs = InvestmentIndices.infoOf(itemID) == null ? List.of() : InvestmentIndices.infoOf(itemID).def().legs();
        for (int i = 0; i < defLegs.size() && i < indexProvider.legs().size(); i++)
            sum += (long) Math.abs(defLegs.get(i).quantity()) * indexProvider.legs().get(i).getCurrentMarketPrice();
        return sum;
    }

    /** @return the smallest order the legs' max order volumes allow in raw index units; 0 = none known */
    long indexMaxOrderRaw()
    {
        IndexTrading.Info info = indexInfo();
        if (info == null || indexProvider == null) return 0;
        long best = 0;
        for (int i = 0; i < info.def().legs().size(); i++)
        {
            var st = indexProvider.legs().get(i).getTradingStatus();
            if (st == null || st.maxOrderVolume() <= 0) continue;
            long perUnit = st.maxOrderVolume() * scale() / Math.abs(info.def().legs().get(i).quantity());
            best = best == 0 ? perUnit : Math.min(best, perUnit);
        }
        return best;
    }

    // ── shared state for the panels ──────────────────────────────────────────

    int accountNr() { return accountNr; }
    @Nullable BankAccountData accountData() { return accountData; }
    @Nullable InvestmentSnapshot snapshot() { return snapshot; }
    @Nullable ItemID itemID() { return itemID; }
    @Nullable ClientMarket market() { return itemID == null || InvestmentIndices.isIndex(itemID) ? null : getMarket(itemID); }
    /** @return true if only reducing orders work on the market (SM-436 market rule of the snapshot, or a refused order) */
    boolean isCloseOnly(ItemID id)
    {
        if (InvestmentIndices.isIndex(id)) // SM-466: an index is close-only when its own switch or a leg does not allow opening
        {
            IndexTrading.Info info = InvestmentIndices.infoOf(id);
            return info != null && !info.openAllowed();
        }
        InvestmentSnapshot s = snapshot();
        InvestmentSnapshot.MarketRule rule = s == null ? null : s.market(id);
        return (rule != null && !rule.tradable()) || closeOnly.contains(id);
    }
    /** @return the last snapshot of the account, or null before it arrived (GUI tests) */
    public @Nullable InvestmentSnapshot getSnapshot() { return snapshot; }
    /** @return the shown investment account, or -1 while the personal account is looked up (GUI tests) */
    public int getAccountNr() { return accountNr; }
    /** @return the shown market, or null before one is selected (GUI tests) */
    public @Nullable ItemID getShownMarket() { return itemID; }
    /** @return the result of the last request (GUI tests) */
    public @Nullable Result getLastResult() { return lastResult; }
    /** @return the order panel (GUI tests) */
    public InvestmentOrderPanel getOrderPanel() { return orderPanel; }
    /** @return the position panel (GUI tests) */
    public InvestmentPositionPanel getPositionPanel() { return positionPanel; }
    /** @return the market list (GUI tests) */
    public InvestmentMarketList getMarketList() { return marketList; }
    /** @return the chart (GUI tests) */
    public CandlestickChart getChart() { return chart; }

    /** @return the snapshot entry of the shown item, or null when the account has nothing in it */
    @Nullable InvestmentSnapshot.Item item()
    {
        return snapshot == null || itemID == null ? null : itemOf(itemID);
    }

    @Nullable InvestmentSnapshot.Item itemOf(ItemID id)
    {
        if (snapshot == null) return null;
        if (InvestmentIndices.isIndex(id)) // SM-466: the index position, adapted to an item position
        {
            for (IndexTrading.Position p : snapshot.indexPositions())
                if (p.indexId() == IndexTrading.indexIdOf(id)) return InvestmentIndices.asItem(p);
            return null;
        }
        for (InvestmentSnapshot.Item i : snapshot.items())
            if (i.itemID().equals(id)) return i;
        return null;
    }

    /** @return the raw price used for the valuation: the snapshot's (same as the server) or the market's */
    long price()
    {
        if (isIndexShown()) return indexProvider.currentRaw(); // SM-466: Σ quantity × leg price, may be negative
        InvestmentSnapshot.Item i = item();
        if (i != null && i.price() > 0) return i.price();
        ClientMarket m = market();
        return m == null ? 0 : m.getCurrentMarketPrice();
    }

    /** Raw item volume scale (= money scale). */
    static long scale()
    {
        return net.kroia.banksystem.util.MoneyFormat.SCALE;
    }

    /** @return true if the account (bank or investment) or the shown item is locked: no orders, no transfers */
    boolean isLocked()
    {
        InvestmentSnapshot.Item i = item();
        return snapshot != null && (snapshot.bankLocked() || snapshot.locked() || (i != null && i.locked()));
    }

    /**
     * Unrealized profit of the cross positions other than {@code except}: what a cross liquidation price holds
     * constant.
     */
    long crossOthersUnrealized(@Nullable InvestmentSnapshot.Item except)
    {
        if (snapshot == null) return 0;
        return snapshot.crossUnrealized() - (except != null && !except.isolated() ? except.unrealized() : 0);
    }

    /**
     * Price at which the loss of the position's pool reaches {@code threshold}, for a position of {@code size} and
     * {@code entryValue} in the shown item.
     *
     * @param isolated       isolated pool (balance = {@code isolatedBalance}) or cross (main balance, other positions)
     * @param isolatedBalance the isolated balance (ignored for cross)
     */
    long thresholdPrice(long size, long entryValue, boolean isolated, long isolatedBalance, double threshold)
    {
        if (snapshot == null || size == 0) return 0;
        if (isIndexShown()) // SM-466: the index price may be negative, so the result is not cut at 0
        {
            double entryPrice = (double) entryValue * scale() / Math.abs(size);
            double balance = isolated ? isolatedBalance : snapshot.mainBalance();
            double others = isolated ? 0 : crossOthersUnrealized(item());
            return Math.round(entryPrice + (threshold * balance - others) * scale() / size);
        }
        if (isolated) return InvestmentMath.liquidationPrice(size, entryValue, isolatedBalance, threshold, scale());
        return InvestmentMath.liquidationPrice(size, entryValue, snapshot.mainBalance(), crossOthersUnrealized(item()),
                threshold, scale());
    }

    // ── requests ─────────────────────────────────────────────────────────────

    /** Market order on the shown item; see {@link InvestmentOrderRequest.InputData}. */
    CompletableFuture<Result> order(long volume, boolean isolated, int leverage, boolean close)
    {
        return order(itemID, volume, isolated, leverage, close);
    }

    /** SM-441: market order on any item (the portfolio's Close). */
    CompletableFuture<Result> order(@Nullable ItemID id, long volume, boolean isolated, int leverage, boolean close)
    {
        if (accountNr < 0 || id == null) return CompletableFuture.completedFuture(Result.NO_ACCOUNT);
        if (InvestmentIndices.isIndex(id))
            return indexTrade(id, close ? IndexTradeRequest.Kind.CLOSE : IndexTradeRequest.Kind.MARKET, volume, isolated, leverage, 0, 0);
        return handle(id, BACKEND_INSTANCES.NETWORKING.INVESTMENT_ORDER_REQUEST.sendRequestToServer(
                new InvestmentOrderRequest.InputData(accountNr, id, volume, isolated, leverage, close)));
    }

    /** Resting order request on the shown item; see {@link InvestmentLimitOrderRequest.InputData}. */
    CompletableFuture<Result> limit(InvestmentLimitOrderRequest.Action action, long orderId, long volume, long price,
                                    boolean isolated, int leverage)
    {
        return limit(itemID, action, orderId, volume, price, isolated, leverage);
    }

    /** SM-441: resting order request on any item (the portfolio's cancel buttons). */
    CompletableFuture<Result> limit(@Nullable ItemID id, InvestmentLimitOrderRequest.Action action, long orderId, long volume,
                                    long price, boolean isolated, int leverage)
    {
        if (accountNr < 0 || id == null) return CompletableFuture.completedFuture(Result.NO_ACCOUNT);
        if (InvestmentIndices.isIndex(id)) // SM-466: the same actions on the index request
            return switch (action)
            {
                case PLACE_LIMIT -> indexTrade(id, IndexTradeRequest.Kind.LIMIT_ENTRY, volume, isolated, leverage, price, 0);
                case PLACE_TAKE_PROFIT -> indexTrade(id, IndexTradeRequest.Kind.TAKE_PROFIT, volume, false, 0, price, 0);
                case CANCEL -> indexTrade(id, IndexTradeRequest.Kind.CANCEL_ORDER, 0, false, 0, 0, orderId);
                case SET_STOP_LOSS -> indexTrade(id, price == 0 ? IndexTradeRequest.Kind.CLEAR_STOP_LOSS : IndexTradeRequest.Kind.SET_STOP_LOSS,
                        price, false, 0, 0, 0);
                case CHANGE -> indexTrade(id, IndexTradeRequest.Kind.CHANGE_ORDER, volume, false, 0, price, orderId); // SM-502
            };
        return handle(id, BACKEND_INSTANCES.NETWORKING.INVESTMENT_LIMIT_ORDER_REQUEST.sendRequestToServer(
                new InvestmentLimitOrderRequest.InputData(accountNr, id, action, orderId, volume, price, isolated, leverage)));
    }

    /** Money transfer of the account; the isolated kinds use the shown item. */
    CompletableFuture<Result> transfer(TransferKind kind, long amount)
    {
        if (accountNr < 0) return CompletableFuture.completedFuture(Result.NO_ACCOUNT);
        boolean isolated = kind == TransferKind.MAIN_TO_ISOLATED || kind == TransferKind.ISOLATED_TO_MAIN;
        if (isolated && itemID == null) return CompletableFuture.completedFuture(Result.NO_MARKET);
        if (isolated && InvestmentIndices.isIndex(itemID)) // SM-466
            return indexTrade(itemID, kind == TransferKind.MAIN_TO_ISOLATED ? IndexTradeRequest.Kind.TO_ISOLATED
                    : IndexTradeRequest.Kind.FROM_ISOLATED, amount, false, 0, 0, 0);
        ItemID id = isolated ? itemID : ItemID.INVALID_ID;
        return handle(itemID, BACKEND_INSTANCES.NETWORKING.INVESTMENT_TRANSFER_REQUEST.sendRequestToServer(
                new InvestmentTransferRequest.InputData(accountNr, kind, id, amount)));
    }

    /** SM-466: a request of the index trade request; see {@link IndexTradeRequest.InputData}. */
    private CompletableFuture<Result> indexTrade(ItemID key, IndexTradeRequest.Kind kind, long amount, boolean isolated,
                                                 int leverage, long price, long orderId)
    {
        return handle(key, BACKEND_INSTANCES.NETWORKING.INDEX_TRADE_REQUEST.sendRequestToServer(
                new IndexTradeRequest.InputData(accountNr, IndexTrading.indexIdOf(key), kind, amount, isolated, leverage, price, orderId)))
                .thenApply(r -> {
                    // SM-538: "the market is closed" would not tell that one of the index's markets is meant
                    if (kind == IndexTradeRequest.Kind.SET_STOP_LOSS && r == Result.MARKET_CLOSED)
                        InvestmentUi.showMessage(InvestmentUi.resultText("index_market_closed"));
                    return r;
                });
    }

    /** Common answer handling: remember the result, learn close-only, show the reason, fetch a fresh snapshot. */
    private CompletableFuture<Result> handle(@Nullable ItemID id, CompletableFuture<Result> future)
    {
        return future.thenApply(r -> {
            Minecraft.getInstance().execute(() -> {
                lastResult = r;
                if (r == Result.NOT_ALLOWED && id != null) closeOnly.add(id);
                requestSnapshot();
                refresh();
            });
            InvestmentUi.showResult(r);
            return r;
        });
    }

    /**
     * Remembers a take profit and / or stop loss entered with an opening order; they are placed as soon as the
     * snapshot shows the position (a market order fills a moment later, a limit entry maybe much later).
     *
     * @param tpPrice  raw take-profit price, 0 = none
     * @param tpAmount raw take-profit amount
     * @param slPrice  raw stop-loss price, 0 = none
     */
    void attachAfterFill(long tpPrice, long tpAmount, long slPrice)
    {
        if (tpPrice == 0 && slPrice == 0) return; // SM-502: an index price may be negative, only 0 means none
        attachFor = itemID;
        attachTpPrice = tpPrice;
        attachTpAmount = tpAmount;
        attachSlPrice = slPrice;
    }

    private void placeAttachments()
    {
        if (attachFor == null || !attachFor.equals(itemID)) return;
        InvestmentSnapshot.Item i = item();
        if (i == null || i.size() == 0 || i.orderPending()) return;
        attachFor = null;
        if (attachTpPrice != 0)
            limit(InvestmentLimitOrderRequest.Action.PLACE_TAKE_PROFIT, 0,
                    Math.min(attachTpAmount > 0 ? attachTpAmount : Math.abs(i.size()), Math.abs(i.size())),
                    attachTpPrice, i.isolated(), i.leverage());
        if (attachSlPrice != 0)
            limit(InvestmentLimitOrderRequest.Action.SET_STOP_LOSS, 0, 0, attachSlPrice, i.isolated(), i.leverage()).thenAccept(r -> {
                // SM-538: the entry is filled already, so say that the position is unprotected, not only why
                if (r != Result.SUCCESS)
                    InvestmentUi.showMessage(InvestmentUi.noStopLossText(InvestmentUi.activeMessage()));
            });
    }

    // ── chart tags (take profits, limit entries, stop loss) ─────────────────

    /** The stop loss is fed to the tag overlay as an order with this time; the resting orders use their id. */
    private static final long STOP_LOSS_TAG = -1;

    private void onTagMoved(Order order, Double realPrice)
    {
        long price = InvestmentUi.raw(isIndexShown() ? realPrice : Math.max(0, realPrice)); // SM-502: an index price may be negative
        if (order.getTime() == STOP_LOSS_TAG)
            limit(InvestmentLimitOrderRequest.Action.SET_STOP_LOSS, 0, 0, price, false, 0);
        else
            limit(InvestmentLimitOrderRequest.Action.CHANGE, order.getTime(), Math.abs(order.getTargetVolume()), price, false, 0);
    }

    private void onTagCancelled(Order order)
    {
        if (order.getTime() == STOP_LOSS_TAG)
            limit(InvestmentLimitOrderRequest.Action.SET_STOP_LOSS, 0, 0, 0, false, 0);
        else
            limit(InvestmentLimitOrderRequest.Action.CANCEL, order.getTime(), 0, 0, false, 0);
    }

    // ── refresh ──────────────────────────────────────────────────────────────

    /** Updates every value shown from the snapshot and the market. */
    void refresh()
    {
        InvestmentSnapshot s = snapshot;
        if (s != null)
        {
            long unreal = unrealized(s), equity = equity(s);
            equityLabel.setText(InvestmentUi.tr("equity") + " " + InvestmentUi.money(equity));
            unrealLabel.setText(InvestmentUi.tr("unrealized") + " " + InvestmentUi.profit(unreal, s.paidIn()));
            unrealLabel.setTextColor(unreal < 0 ? InvestmentUi.TEXT_WARN : 0xFFFFFFFF);
            freeLabel.setText(InvestmentUi.tr("free") + " " + InvestmentUi.money(s.crossAvailable()));
        }
        else
        {
            equityLabel.setText(InvestmentUi.tr("equity") + " --");
            unrealLabel.setText("");
            freeLabel.setText("");
        }
        String bannerText = bannerText();
        boolean showBanner = !bannerText.isEmpty();
        if (showBanner != banner.isEnabled())
        {
            banner.setEnabled(showBanner);
            layoutChanged();
        }
        banner.setText(bannerText);
        boolean blocked = s == null || s.bankLocked() || s.locked();
        depositBtn.setInteractive(!blocked && s.enabled());
        withdrawBtn.setInteractive(!blocked);
        refreshChartLines();
        marketList.refreshMarkers();
        orderPanel.refresh();
        positionPanel.refresh();
    }

    /** @return unrealized profit of all positions (cross and isolated) */
    static long unrealized(InvestmentSnapshot s)
    {
        return s.crossUnrealized() + isolatedUnrealized(s);
    }

    /** @return unrealized profit of the isolated positions */
    static long isolatedUnrealized(InvestmentSnapshot s)
    {
        long unreal = 0;
        for (InvestmentSnapshot.Item i : InvestmentIndices.allItems(s))
            if (i.isolated()) unreal += i.unrealized();
        return unreal;
    }

    /** @return main balance + isolated balances + unrealized profit of every position */
    static long equity(InvestmentSnapshot s)
    {
        return s.mainBalance() + isolatedTotal(s) + unrealized(s);
    }

    /** @return the money in all isolated balances */
    static long isolatedTotal(InvestmentSnapshot s)
    {
        long sum = 0;
        for (InvestmentSnapshot.Item i : InvestmentIndices.allItems(s))
            if (i.isolated()) sum += i.isolatedBalance();
        return sum;
    }

    /** Banner of the states that block trading (design variants b and c); empty when none applies. */
    String bannerText()
    {
        InvestmentSnapshot s = snapshot;
        InvestmentSnapshot.Item i = item();
        if (s == null) return accountNr < 0 ? "" : InvestmentUi.tr("banner.loading");
        if (!s.enabled()) return InvestmentUi.tr("banner.disabled");
        if (s.bankLocked()) return InvestmentUi.tr("banner.bank_locked");
        if (s.locked()) return InvestmentUi.tr("banner.account_locked");
        if (i != null && i.locked()) return InvestmentUi.tr("banner.item_locked");
        String trading = tradingBannerText();
        if (!trading.isEmpty()) return trading;
        if (itemID != null && isCloseOnly(itemID)) return InvestmentUi.tr("banner.close_only");
        return "";
    }

    private void refreshChartLines()
    {
        List<InvestmentChartOverlay.Line> lines = new ArrayList<>();
        List<InvestmentChartOverlay.Tag> tags = new ArrayList<>();
        List<Order> tagOrders = new ArrayList<>();
        InvestmentSnapshot.Item i = item();
        InvestmentSnapshot s = snapshot;
        if (i != null && s != null && itemID != null)
        {
            if (i.size() != 0)
            {
                long entryPrice = InvestmentMath.mulDiv(i.entryValue(), scale(), Math.abs(i.size()));
                lines.add(new InvestmentChartOverlay.Line(entryPrice, InvestmentChartOverlay.ENTRY, true,
                        InvestmentUi.tr("line.entry") + " " + (i.size() > 0 ? "+" : "") + InvestmentUi.amount(i.size())));
                lines.add(new InvestmentChartOverlay.Line(
                        thresholdPrice(i.size(), i.entryValue(), i.isolated(), i.isolatedBalance(), s.marginCallFraction()),
                        InvestmentChartOverlay.MARGIN_CALL, true, InvestmentUi.tr("line.margin_call")));
                lines.add(new InvestmentChartOverlay.Line(i.liquidationPrice(), InvestmentChartOverlay.LIQUIDATION, false,
                        InvestmentUi.tr("line.liquidation")));
                if (i.stopLoss() != 0) // SM-502: an index stop loss may be negative
                {
                    tagOrders.add(Order.createInvestmentOrder(itemID, Order.Type.LIMIT, -i.size(), i.stopLoss(), STOP_LOSS_TAG, accountNr));
                    tags.add(new InvestmentChartOverlay.Tag(i.stopLoss(), InvestmentUi.tr("tag.sl"), InvestmentChartOverlay.SL));
                }
            }
            for (InvestmentSnapshot.Resting r : i.orders())
            {
                tagOrders.add(Order.createInvestmentOrder(itemID, Order.Type.LIMIT, r.volume(), r.price(), r.id(), accountNr)); // SM-502: draggable and cancellable on an index too
                tags.add(new InvestmentChartOverlay.Tag(r.price(), InvestmentUi.tr(r.takeProfit() ? "tag.tp" : "tag.entry"),
                        r.takeProfit() ? InvestmentChartOverlay.TP : InvestmentChartOverlay.ENTRY));
            }
        }
        InvestmentOrderPanel.Preview p = orderPanel.preview();
        if (p != null)
        {
            lines.add(new InvestmentChartOverlay.Line(p.marginCall(), InvestmentChartOverlay.MARGIN_CALL, true,
                    InvestmentUi.tr("line.margin_call_preview")));
            lines.add(new InvestmentChartOverlay.Line(p.liquidation(), InvestmentChartOverlay.LIQUIDATION, true,
                    InvestmentUi.tr("line.liquidation_preview")));
        }
        lineOverlay.set(lines, tags);
        tagOverlay.updateOrders(tagOrders);
    }

    /** Called by the order panel when the entered order changed: the preview lines follow. */
    void onOrderInputChanged()
    {
        refreshChartLines();
    }

    /** @return the lines currently drawn in the chart (GUI tests) */
    public List<InvestmentChartOverlay.Line> getChartLines()
    {
        return lineOverlay.getLines();
    }

    // ── dialogs ──────────────────────────────────────────────────────────────

    /** Opens a deposit, withdraw or move-margin dialog over the current screen. */
    void openDialog(InvestmentTransferDialog.Mode mode, boolean toIsolated)
    {
        Screen parent = net.kroia.modutilities.gui.client.ClientCompat.screen();
        InvestmentTransferDialog dialog = new InvestmentTransferDialog(parent, this, mode, toIsolated);
        Minecraft.getInstance().execute(() -> ClientCompat.setScreen(dialog));
    }

    // ── frame ────────────────────────────────────────────────────────────────

    @Override
    protected void render()
    {
        InvestmentIndices.refreshIfStale();
        if (pendingIndex != null && System.currentTimeMillis() - pendingIndexAt > 3000) pendingIndex = null; // unknown index: give up
        if (InvestmentIndices.version() != seenIndexVersion) // SM-466: the index list arrived or changed
        {
            seenIndexVersion = InvestmentIndices.version();
            marketList.rebuild();
            if (pendingIndex != null && InvestmentIndices.infoOf(pendingIndex) != null)
            {
                ItemID key = pendingIndex;
                pendingIndex = null;
                showMarket(key);
            }
            refresh();
        }
        // the market list arrives after the screen opened (and may change): rebuild it and pick a market
        int count = getAvailableMarkets().size();
        if (count != knownMarketCount)
        {
            knownMarketCount = count;
            marketList.rebuild();
            if ((itemID == null || !isListed(itemID)) && pendingIndex == null)
                for (ItemID id : marketList.listedMarkets()) { showMarket(id); break; }
        }
        long now = System.currentTimeMillis();
        if (now - lastSummaryRefresh > SUMMARY_REFRESH_MS)
        {
            lastSummaryRefresh = now;
            refresh(); // the price moves without a new snapshot; the market may open or close
        }
    }

    @Override
    protected void layoutChanged()
    {
        int p = padding, s = spacing;
        int w = getWidth(), h = getHeight();
        int accW = Math.min(140, w / 6);
        int x = p;
        titleLabel.setBounds(x, p, 50, HEADER_H);
        x = titleLabel.getRight() + s;
        int btnW = 50;
        // SM-503: equity (positions + free money) leads the row; the main balance is shown in the portfolio only
        int valW = (w - accW - 2 * btnW - x - 4 * s - p) / 3;
        equityLabel.setBounds(x, p, valW, HEADER_H);
        unrealLabel.setBounds(equityLabel.getRight() + s, p, valW, HEADER_H);
        freeLabel.setBounds(unrealLabel.getRight() + s, p, valW, HEADER_H);
        depositBtn.setBounds(freeLabel.getRight() + s, p, btnW, HEADER_H);
        withdrawBtn.setBounds(depositBtn.getRight() + s, p, btnW, HEADER_H);
        accountButton.setBounds(w - p - accW, p, accW, HEADER_H);
        int y = p + HEADER_H + s;
        if (banner.isEnabled())
        {
            banner.setBounds(p, y, w - 2 * p, BANNER_H);
            y += BANNER_H + s;
        }
        int rightW = Math.max(170, w / 4);
        int leftW = w - rightW - 2 * p - s;
        int restH = h - y - p;
        int histW = leftW / 10;
        int chartH = restH * 11 / 20; // the position panel needs the height for its take profit / stop loss list
        chart.setBounds(p, y, leftW - histW, chartH);
        histogram.setBounds(chart.getRight(), y, histW, chartH);
        positionPanel.setBounds(p, chart.getBottom() + s, leftW, restH - chartH - s);
        int rightX = p + leftW + s;
        int listH = restH / 4;
        marketList.setBounds(rightX, y, rightW, listH);
        orderPanel.setBounds(rightX, marketList.getBottom() + s, rightW, restH - listH - s);
    }
}
