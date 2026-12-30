package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.screen.custom.BankAccountSelectionScreen;
import net.kroia.banksystem.screen.widgets.BalanceHistoryChart;
import net.kroia.banksystem.util.ItemColorUtil;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.PieChart;
import net.kroia.modutilities.gui.elements.SortableListHeader;
import net.kroia.modutilities.gui.elements.SortableListHeader.Column;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentHistory.ClosedPosition;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.investment.InvestmentStatistics;
import net.kroia.stockmarket.networking.request.InvestmentHistoryRequest;
import net.kroia.stockmarket.networking.request.InvestmentLimitOrderRequest.Action;
import net.kroia.stockmarket.networking.request.InvestmentStatisticsRequest;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.function.Consumer;

/**
 * SM-441: the "Portfolio" view of the investment screens (design section 10, mockup frame 2), self-contained so the
 * root tabs (SM-439) can host it. Left: the investment account with Deposit / Withdraw and the pie chart "Positions
 * by value" with its legend. Right: the tabs Open positions | Pending orders | History | Events and the statistics
 * with the profit chart (BankSystem's {@link BalanceHistoryChart}) and the per-item list that is the chart's legend.
 * <p>
 * It has no stream of its own: the account, its snapshot, the requests and the dialogs belong to the
 * {@link InvestmentTradeView} it is built with (one account stream for both views). History and statistics are
 * fetched with the SM-435 requests and reloaded when the account's revision changes.
 */
public class InvestmentPortfolioView extends StockMarketGuiElement
{
    private static final int P = 4, S = 4, KEY_ROW = 11, BTN_H = 13, ACCOUNT_BTN_H = 18;
    /** History and statistics reload at most this often after an account change. */
    private static final long RELOAD_MS = 2000;
    /** The statistics (open profit, profit series) are refreshed this often while nothing changes. */
    private static final long STATS_REFRESH_MS = 30_000;
    private static final int TAB_POSITIONS = 0, TAB_PENDING = 1, TAB_HISTORY = 2, TAB_EVENTS = 3; // SM-510: Open positions is the first tab

    // ── row data (records: a list is rebuilt only when its rows changed) ────

    /** One open position. {@code base} = the balance that covers it (percentage of the P/L). */
    public record PositionRow(ItemID item, String name, boolean isolated, int leverage, long size, long entry, long price,
                              long pl, long base, long liquidation, String tpsl) {}

    /**
     * One pending order of any item.
     *
     * @param orderId the resting order's number; -1 for the stop loss
     * @param kind    translated kind
     * @param buy     buys (true) or sells
     * @param all     stop loss: closes the whole position
     */
    public record PendingRow(ItemID item, String name, long orderId, String kind, boolean buy, long amount, boolean all,
                             long price, long reserved) {}

    /** One event of the account; {@code unread} = shown orange. */
    public record EventRow(long id, long time, String text, boolean unread) {}

    /**
     * One row of the statistics per item; {@code item == null} is the Total row.
     *
     * @param color line colour in the profit chart
     */
    public record StatRow(@Nullable ItemID item, String name, int trades, int won, long realized, long open, long profit,
                          double average, int color) {}

    private final InvestmentTradeView trade;
    private int seenIndexVersion = 0;
    private Consumer<ItemID> onTrade = id -> {};

    // account
    private final BankAccountSelectionScreen.AccountButton accountButton = new BankAccountSelectionScreen.AccountButton();
    private final Box accountBox;
    private final Label accountTitle = InvestmentUi.label(InvestmentUi.tr("portfolio.account_title"));
    private final Label[] accountKeys = new Label[6];
    private final Label[] accountValues = new Label[6];
    private final Button depositBtn, withdrawBtn;

    // pie
    private final Box pieBox;
    private final Label pieTitle = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("portfolio.positions_by_value")), "positions_by_value");
    private final PieChart pie = new PieChart();
    private final VerticalListView legend = InvestmentTable.listView();
    private final Label pieTotal = InvestmentUi.label("");
    private final Label pieNote = InvestmentUi.label(InvestmentUi.tr("portfolio.short_counts"));
    private List<LegendEntry> legendEntries = List.of();

    // positions
    private final Label positionsTitle = tabTitle(InvestmentUi.tr("portfolio.open_positions", 999)); // SM-510: tab title with the count
    private final SortableListHeader<PositionRow> positionsHeader = new SortableListHeader<>();
    private final VerticalListView positionsList = InvestmentTable.listView();
    private final Label footnote = InvestmentUi.label(InvestmentUi.tr("cross_footnote"));
    private List<PositionRow> positionRows = List.of();

    // tabs: open positions, pending orders, history, events
    private final TabElement tabs = new TabElement();
    private final Label pendingTitle = tabTitle(InvestmentUi.tr("tab.pending", 999));
    private final Label historyTitle = tabTitle(InvestmentUi.tr("tab.history"));
    private final Label eventsTitle = tabTitle(InvestmentUi.tr("tab.events_unread", 999));
    private final SortableListHeader<PendingRow> pendingHeader = new SortableListHeader<>();
    private final VerticalListView pendingList = InvestmentTable.listView();
    private final SortableListHeader<ClosedPosition> historyHeader = new SortableListHeader<>();
    private final VerticalListView historyList = InvestmentTable.listView();
    private final SortableListHeader<EventRow> eventsHeader = new SortableListHeader<>();
    private final VerticalListView eventsList = InvestmentTable.listView();
    private List<PendingRow> pendingRows = List.of();
    private List<ClosedPosition> historyRows = List.of();
    private List<EventRow> eventRows = List.of();
    /** Events shown orange during this visit of the Events tab (the first load marks them read on the server). */
    private final Set<Long> unreadSeen = new HashSet<>();
    private int shownTab = -1;

    // statistics
    private final Box statsBox;
    private final Label statsTitle = InvestmentUi.label(InvestmentUi.tr("portfolio.statistics"));
    private final Label chartTitle = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("portfolio.profit_over_time")), "profit_chart");
    private final BalanceHistoryChart chart = new BalanceHistoryChart();
    private final Label[] totalKeys = new Label[8];
    private final Label[] totalValues = new Label[8];
    private final SortableListHeader<StatRow> statsHeader = new SortableListHeader<>();
    private final VerticalListView statsList = InvestmentTable.listView();
    private List<StatRow> statRows = List.of();
    private @Nullable InvestmentStatistics statistics;
    /** Lines switched off by their swatch, by series key (item id, or "total"). */
    private final Set<String> hiddenSeries = new HashSet<>();
    private final Map<String, BalanceHistoryChart.LineSeries> seriesByKey = new HashMap<>();
    /** Time range of the profit chart: window in ms, &lt; 0 = all. */
    private long windowMs = -1;
    /** The next statistics answer re-centres the chart (first load, account or time range changed). */
    private boolean recenter = true;

    // reload bookkeeping
    private int shownAccount = -2;
    private @Nullable InvestmentSnapshot shownSnapshot;
    private long loadedRevision = Long.MIN_VALUE, lastReload, lastStats, lastTabLoad;

    /**
     * @param trade the trade view that holds the account, its snapshot and the requests
     */
    public InvestmentPortfolioView(InvestmentTradeView trade)
    {
        this.trade = trade;

        for (GuiElement child : accountButton.getChilds())
            if (child instanceof Label) child.setTextFontScale(0.8f);
        accountButton.setOnFallingEdge(trade::openAccountSelection);
        addChild(accountButton);

        // account
        String[] keys = {"portfolio.main_cross", "portfolio.in_isolated", "portfolio.unrealized_pl", "equity",
                "portfolio.required_cross", "portfolio.free_main"};
        String[] tips = {"main", "in_isolated", "unreal", "equity", "required_cross", "free"};
        accountBox = new Box(this::layoutAccount);
        accountBox.addChild(accountTitle);
        for (int k = 0; k < keys.length; k++)
        {
            accountKeys[k] = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr(keys[k])), tips[k]);
            accountKeys[k].setEllipsisEnabled(true);
            accountValues[k] = InvestmentUi.value();
            accountBox.addChild(accountKeys[k]);
            accountBox.addChild(accountValues[k]);
        }
        depositBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("deposit"),
                () -> trade.openDialog(InvestmentTransferDialog.Mode.DEPOSIT, false)), "deposit");
        withdrawBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("withdraw"),
                () -> trade.openDialog(InvestmentTransferDialog.Mode.WITHDRAW, false)), "withdraw");
        accountBox.addChild(depositBtn);
        accountBox.addChild(withdrawBtn);
        addChild(accountBox);

        // pie
        pieBox = new Box(this::layoutPie);
        pie.setHoverTooltipSupplier(this::pieTooltip);
        pieTotal.setTextColor(InvestmentUi.TEXT_DIM);
        pieNote.setTextColor(InvestmentUi.TEXT_DIM);
        pieNote.setTextFontScale(0.6f);
        for (GuiElement e : new GuiElement[]{pieTitle, pie, legend, pieTotal, pieNote}) pieBox.addChild(e);
        addChild(pieBox);

        // positions
        positionColumns();
        positionsHeader.setSort(6, false); // P/L, largest first (mockup "P/L ▼")
        positionsHeader.setOnSortChanged(this::refillPositions);
        footnote.setTextColor(InvestmentUi.TEXT_DIM);
        footnote.setTextFontScale(0.6f);

        // tabs: pending orders, history, events
        pendingHeader.setColumns(List.of(
                col("col.item", 1.4f, Alignment.LEFT, Comparator.comparing(PendingRow::name), null),
                col("col.kind", 1.2f, Alignment.LEFT, Comparator.comparing(PendingRow::kind), "tip.kind"),
                col("col.side", 0.6f, Alignment.LEFT, Comparator.comparing(PendingRow::buy), "tip.side"),
                col("col.amount", 1f, Alignment.RIGHT, Comparator.comparingLong(PendingRow::amount), "tip.amount"),
                col("col.price", 1.4f, Alignment.RIGHT, Comparator.comparingLong(PendingRow::price), "tip.orders_price"),
                col("col.reserved", 1.1f, Alignment.RIGHT, Comparator.comparingLong(PendingRow::reserved), "tip.reserved"),
                Column.<PendingRow>fixed("", 14, Alignment.CENTER, null)));
        pendingHeader.setSort(0, true); // mockup "Item ▲"
        pendingHeader.setOnSortChanged(this::refillPending);
        historyHeader.setColumns(List.of(
                col("col.item", 1.4f, Alignment.LEFT, Comparator.comparing((ClosedPosition c) -> InvestmentIndices.name(c.item())), null),
                col("col.side", 0.6f, Alignment.LEFT, Comparator.comparing((ClosedPosition c) -> c.largestSize() > 0), "tip.side"),
                col("size", 0.6f, Alignment.RIGHT, Comparator.comparingLong((ClosedPosition c) -> Math.abs(c.largestSize())), "tip.size"),
                col("col.entry", 0.8f, Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::entryPrice), "tip.entry"),
                col("col.exit", 0.8f, Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::exitPrice), "tip.exit"),
                col("pl", 1.4f, Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::profit), "tip.history_pl"),
                col("col.duration", 0.9f, Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::durationMs), null),
                col("col.ended_by", 1.2f, Alignment.LEFT, Comparator.comparing((ClosedPosition c) -> InvestmentUi.cause(c.endedBy())), "tip.ended_by"),
                col("col.closed", 1.3f, Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::closedMs), null)));
        historyHeader.setSort(8, false); // newest first
        historyHeader.setOnSortChanged(this::refillHistory);
        eventsHeader.setColumns(List.of(
                col("col.time", 1f, Alignment.LEFT, Comparator.comparingLong(EventRow::id), null),
                col("col.event", 6f, Alignment.LEFT, Comparator.comparing(EventRow::text), null)));
        eventsHeader.setSort(0, false); // newest first
        eventsHeader.setOnSortChanged(this::refillEvents);
        tabs.setTextFontScale(InvestmentUi.FONT);
        tabs.addTab(positionsTitle, new ListTab(positionsHeader, positionsList, footnote));
        tabs.addTab(pendingTitle, new ListTab(pendingHeader, pendingList, null));
        historyTitle.setText(InvestmentUi.tr("tab.history")); // the count follows with the data
        tabs.addTab(historyTitle, new ListTab(historyHeader, historyList, null));
        tabs.addTab(eventsTitle, new ListTab(eventsHeader, eventsList, null));
        tabs.setTitleElementHoverTooltipSupplier(k -> InvestmentUi.tr(k == TAB_POSITIONS ? "tip.tab_positions"
                : k == TAB_PENDING ? "tip.tab_pending" : k == TAB_HISTORY ? "tip.tab_history" : "tip.tab_events"));
        addChild(tabs);

        // statistics
        statsBox = new Box(this::layoutStats);
        chartTitle.setTextColor(InvestmentUi.TEXT_DIM);
        chartTitle.setAlignment(Alignment.RIGHT);
        chart.setSpaceFitsValueAxisOnly(true); // BS-317: Space as in the candlestick chart
        chart.setAllowNegativeValues(true); // SM-441: losses are shown below the 0 line (needs the BS dev_2.4.0 chart option)
        chart.setOverlayTimescaleButtons(true); // SM-510: period buttons inside the canvas like the candlestick chart (no reserved row)
        chart.setLiveView(true); // time axis: rescales while the data is shorter than the span, then scrolls with the clock
        chart.setTimescaleChangeListener(ms -> {
            windowMs = ms;
            recenter = true;
            loadStatistics();
        });
        String[] totals = {"stats.closed_positions", "stats.liquidations", "stats.best", "stats.worst", "stats.paid_in",
                "stats.realized_pl", "portfolio.unrealized_pl", "stats.total_profit"};
        String[] totalTips = {"closed_positions", "liquidations", null, null, "paid_in", "realized_pl", "unreal", "total_profit"};
        for (GuiElement e : new GuiElement[]{statsTitle, chartTitle, chart}) statsBox.addChild(e);
        for (int k = 0; k < totals.length; k++)
        {
            totalKeys[k] = InvestmentUi.label(InvestmentUi.tr(totals[k], ""));
            if (totalTips[k] != null) InvestmentUi.tip(totalKeys[k], totalTips[k]);
            totalKeys[k].setEllipsisEnabled(true);
            if (totalTips[k] == null) net.kroia.stockmarket.screen.uiElements.UiTexts.shorten(totalKeys[k]);
            totalValues[k] = InvestmentUi.value();
            statsBox.addChild(totalKeys[k]);
            statsBox.addChild(totalValues[k]);
        }
        statsHeader.setColumns(List.of(
                Column.<StatRow>fixed("", 12, Alignment.CENTER, null),
                col("col.item", InvestmentTable.need("col.item", "Gemstones"), Alignment.LEFT, Comparator.comparing(StatRow::name), null),
                col("col.trades", InvestmentTable.need("col.trades", "99"), Alignment.RIGHT, Comparator.comparingInt(StatRow::trades), "tip.closed_positions"),
                col("col.won", InvestmentTable.need("col.won", "99"), Alignment.RIGHT, Comparator.comparingInt(StatRow::won), null),
                col("col.realized", InvestmentTable.need("col.realized", "+1'000.00"), Alignment.RIGHT, Comparator.comparingLong(StatRow::realized), "tip.realized"),
                col("col.open", InvestmentTable.need("col.open", "+1'000.00"), Alignment.RIGHT, Comparator.comparingLong(StatRow::open), "tip.open"),
                col("col.profit", InvestmentTable.need("col.profit", "+1'000.00"), Alignment.RIGHT, Comparator.comparingLong(StatRow::profit), "tip.profit"),
                col("col.avg_trade", InvestmentTable.need("col.avg_trade", "+22.3 %"), Alignment.RIGHT, Comparator.comparingDouble((StatRow r) -> Double.isNaN(r.average()) ? -1e9 : r.average()), "tip.avg_trade")));
        statsHeader.setSort(6, false); // mockup "Profit ▼"
        statsHeader.setOnSortChanged(this::refillStats);
        statsBox.addChild(statsHeader);
        statsBox.addChild(statsList);
        addChild(statsBox);
    }

    private static <T> Column<T> col(String key, float weight, Alignment alignment, Comparator<T> comparator, @Nullable String tip)
    {
        return InvestmentTable.col(key, weight, alignment, comparator, tip);
    }

    private static Label tabTitle(String widest)
    {
        Label probe = new Label("");
        probe.setTextFontScale(InvestmentUi.FONT);
        // 6 extra characters: the count of the label changes (3 digits) and the label must never scroll
        int minWidth = probe.getTextWidth(widest) + 16 + 6 * probe.getTextWidth("0");
        // TabElement.layoutChanged() resets every Label title to its text width + 6 on each layout: the tab may grow,
        // but never shrink below the minimum.
        Label l = new Label("")
        {
            @Override
            public void setWidth(int w)
            {
                super.setWidth(Math.max(w, minWidth));
            }
        };
        l.setEnableBackground(true);
        l.setTextFontScale(InvestmentUi.FONT);
        l.setAlignment(Alignment.CENTER);
        l.setWidth(minWidth);
        return l;
    }

    /** @param onTrade called with the item when a position's Trade button is pressed (the host shows the trade view) */
    public void setOnTrade(Consumer<ItemID> onTrade)
    {
        this.onTrade = onTrade;
    }

    // ── loading ──────────────────────────────────────────────────────────────

    @Override
    protected void render()
    {
        InvestmentIndices.refreshIfStale();
        if (InvestmentIndices.version() != seenIndexVersion) // SM-466: names and icons of the index rows
        {
            seenIndexVersion = InvestmentIndices.version();
            refreshFromSnapshot();
        }
        int nr = trade.accountNr();
        if (nr != shownAccount)
        {
            shownAccount = nr;
            BankAccountData d = trade.accountData();
            if (d != null) accountButton.setAccountData(d);
            statistics = null;
            historyRows = List.of();
            eventRows = List.of();
            loadedRevision = Long.MIN_VALUE;
            recenter = true;
            refillHistory();
            refillEvents();
            lastStats = 0;
        }
        BankAccountData d = trade.accountData();
        if (d != null && d.accountNumber == nr) accountButton.setAccountData(d);

        InvestmentSnapshot s = trade.snapshot();
        if (s != shownSnapshot)
        {
            shownSnapshot = s;
            refreshFromSnapshot();
        }
        int tab = tabs.getSelectedTab();
        long now = System.currentTimeMillis();
        boolean changed = s != null && s.revision() != loadedRevision && now - lastReload > RELOAD_MS;
        if (tab != shownTab || changed)
        {
            if (tab != shownTab) unreadSeen.clear();
            shownTab = tab;
            if (changed)
            {
                loadedRevision = s.revision();
                lastReload = now;
                loadStatistics();
            }
            loadTab();
        }
        if (now - lastStats > STATS_REFRESH_MS) loadStatistics();
        // BS-339: the history / events list also re-fetches on a timer (a new close or event need not change the
        // snapshot revision); the open tab only, page 1 only, so nothing but the rows is replaced
        if (now - lastTabLoad > REFRESH_MS) loadTab();
    }

    /** Loads the history list of the selected tab (Pending orders come from the snapshot). */
    private void loadTab()
    {
        int nr = shownAccount;
        if (nr < 0) return;
        InvestmentHistory.PageKind kind = shownTab == TAB_HISTORY ? InvestmentHistory.PageKind.CLOSED
                : shownTab == TAB_EVENTS ? InvestmentHistory.PageKind.EVENTS : null;
        if (kind == null) return;
        lastTabLoad = System.currentTimeMillis();
        BACKEND_INSTANCES.NETWORKING.INVESTMENT_HISTORY_REQUEST.sendRequestToServer(new InvestmentHistoryRequest.InputData(
                        nr, kind, 0, InvestmentHistory.MAX_PAGE, kind == InvestmentHistory.PageKind.EVENTS))
                .thenAccept(page -> Minecraft.getInstance().execute(() -> onPage(nr, page)));
    }

    private void onPage(int nr, @Nullable InvestmentHistory.Page page)
    {
        if (page == null || nr != shownAccount) return;
        if (page.kind() == InvestmentHistory.PageKind.CLOSED)
        {
            if (page.closed().equals(historyRows)) return; // BS-339: unchanged -> keep scroll position and rows
            historyRows = page.closed();
            refillHistory();
        }
        else if (page.kind() == InvestmentHistory.PageKind.EVENTS)
        {
            List<EventRow> rows = new ArrayList<>();
            for (InvestmentHistory.Event e : page.events())
            {
                if (page.isUnread(e)) unreadSeen.add(e.id());
                rows.add(new EventRow(e.id(), e.time(), e.describe(id -> ClientMarketManager.marketStack(id).getHoverName()).getString(), unreadSeen.contains(e.id())));
            }
            if (rows.equals(eventRows)) return; // BS-339: unchanged -> keep scroll position and rows
            eventRows = rows;
            refillEvents();
        }
    }

    /** Asks for the statistics and profit series of the chosen time range. */
    private void loadStatistics()
    {
        int nr = shownAccount;
        lastStats = System.currentTimeMillis();
        if (nr < 0) return;
        long now = lastStats;
        long from = windowMs < 0 ? 0 : now - windowMs;
        BACKEND_INSTANCES.NETWORKING.INVESTMENT_STATISTICS_REQUEST.sendRequestToServer(
                        new InvestmentStatisticsRequest.InputData(nr, from, now))
                .thenAccept(st -> Minecraft.getInstance().execute(() -> {
                    if (st == null || st.accountNr() != shownAccount) return;
                    statistics = st;
                    showStatistics(st, from, now);
                }));
    }

    // ── snapshot: account, pie, positions, pending orders ───────────────────

    private void refreshFromSnapshot()
    {
        InvestmentSnapshot s = shownSnapshot;
        boolean blocked = s == null || s.bankLocked() || s.locked();
        depositBtn.setInteractive(!blocked && s.enabled());
        withdrawBtn.setInteractive(!blocked);
        if (s == null)
        {
            for (Label v : accountValues) v.setText("--");
            setPositions(List.of());
            setPending(List.of());
            setPie(List.of());
            eventsTitle.setText(InvestmentUi.tr("tab.events"));
            return;
        }
        long unreal = InvestmentTradeView.unrealized(s);
        accountValues[0].setText(InvestmentUi.money(s.mainBalance() + s.crossUnrealized())); // SM-497: equity, not the balance
        accountValues[1].setText(InvestmentUi.money(InvestmentTradeView.isolatedTotal(s) + InvestmentTradeView.isolatedUnrealized(s)));
        accountValues[2].setText(InvestmentUi.profit(unreal, s.paidIn()));
        accountValues[2].setTextColor(color(unreal));
        accountValues[3].setText(InvestmentUi.money(InvestmentTradeView.equity(s)));
        accountValues[4].setText(InvestmentUi.money(s.crossRequired()));
        accountValues[5].setText(InvestmentUi.money(s.crossAvailable()));
        layoutAccount(); // the values' widths decide how much the names get
        eventsTitle.setText(s.unreadEvents() > 0 ? InvestmentUi.tr("tab.events_unread", s.unreadEvents()) : InvestmentUi.tr("tab.events"));
        eventsTitle.setTextColor(s.unreadEvents() > 0 ? InvestmentUi.TEXT_UNREAD : 0xFFFFFFFF);

        long scale = InvestmentTradeView.scale();
        List<PositionRow> positions = new ArrayList<>();
        List<PendingRow> pending = new ArrayList<>();
        List<LegendEntry> slices = new ArrayList<>();
        for (InvestmentSnapshot.Item i : InvestmentIndices.allItems(s)) // SM-466: index positions are rows like items
        {
            String name = InvestmentIndices.name(i.itemID());
            int tps = 0;
            for (InvestmentSnapshot.Resting r : i.orders())
            {
                if (r.takeProfit()) tps++;
                long reserve = r.takeProfit() ? 0 : InvestmentMath.entryReserve(r.volume(), r.price(), i.leverage(), scale);
                pending.add(new PendingRow(i.itemID(), name, r.id(), InvestmentUi.tr(r.takeProfit() ? "kind.take_profit" : "kind.limit_entry"),
                        r.volume() > 0, Math.abs(r.volume()), false, r.price(), reserve));
            }
            if (i.size() == 0) continue;
            if (i.stopLoss() > 0)
                pending.add(new PendingRow(i.itemID(), name, -1, InvestmentUi.tr("kind.stop_loss"), i.size() < 0,
                        Math.abs(i.size()), true, i.stopLoss(), 0));
            String tpsl = (tps > 0 ? InvestmentUi.tr("tpsl.tp", tps) : "")
                    + (tps > 0 && i.stopLoss() > 0 ? " · " : "")
                    + (i.stopLoss() > 0 ? InvestmentUi.tr("tpsl.sl", InvestmentUi.money(i.stopLoss())) : "");
            positions.add(new PositionRow(i.itemID(), name, i.isolated(), i.leverage(), i.size(),
                    InvestmentMath.mulDiv(i.entryValue(), scale, Math.abs(i.size())), i.price(), i.unrealized(),
                    i.isolated() ? i.isolatedBalance() : s.mainBalance(), i.liquidationPrice(), tpsl.isEmpty() ? "–" : tpsl));
            slices.add(new LegendEntry(i.itemID(), name, i.size() > 0,
                    InvestmentIndices.isIndex(i.itemID()) ? InvestmentIndices.grossValue(s, i.itemID())
                            : Math.abs(InvestmentMath.marketValue(i.size(), i.price(), scale)), itemColor(i.itemID()), 0));
        }
        setPositions(positions);
        setPending(pending);
        setPie(slices);
    }

    private void setPositions(List<PositionRow> rows)
    {
        positionsTitle.setText(InvestmentUi.tr("portfolio.open_positions", rows.size()));
        if (rows.equals(positionRows)) return;
        positionRows = rows;
        refillPositions();
    }

    private void setPending(List<PendingRow> rows)
    {
        pendingTitle.setText(InvestmentUi.tr("tab.pending", rows.size()));
        if (rows.equals(pendingRows)) return;
        pendingRows = rows;
        refillPending();
    }

    // ── pie chart ────────────────────────────────────────────────────────────

    /** One slice of the pie and its legend row; {@code share} is filled in by {@link #setPie}. */
    private record LegendEntry(ItemID item, String name, boolean isLong, long value, int color, double share) {}

    private void setPie(List<LegendEntry> entries)
    {
        long total = entries.stream().mapToLong(LegendEntry::value).sum();
        List<LegendEntry> sorted = new ArrayList<>();
        for (LegendEntry e : entries)
            sorted.add(new LegendEntry(e.item(), e.name(), e.isLong(), e.value(), e.color(), total > 0 ? (double) e.value() / total : 0));
        sorted.sort(Comparator.comparingLong(LegendEntry::value).reversed());
        pieTotal.setText(InvestmentUi.tr("portfolio.total_position_value", InvestmentUi.money(total)));
        if (sorted.equals(legendEntries)) return;
        legendEntries = sorted;
        List<PieChart.Slice> slices = new ArrayList<>();
        legend.removeChilds();
        for (int i = 0; i < sorted.size(); i++)
        {
            LegendEntry e = sorted.get(i);
            // the icon is drawn by PieChart only on slices wide enough (SM-477)
            slices.add(new PieChart.Slice(e.value(), e.color(), InvestmentIndices.stack(e.item()), false));
            legend.addChild(new LegendRow(e, i, pie::setHighlightedSlice));
        }
        pie.setSlices(slices);
    }

    private String pieTooltip()
    {
        int k = pie.getHoveredSlice();
        if (k < 0 || k >= legendEntries.size()) return null;
        LegendEntry e = legendEntries.get(k);
        return e.name() + "  " + InvestmentUi.tr(e.isLong() ? "long" : "short") + "  " + InvestmentUi.money(e.value())
                + "  " + String.format(Locale.ROOT, "%.1f %%", e.share() * 100);
    }

    /** @return the item's colour, the same BankSystem's balance history and the profit chart use */
    static int itemColor(ItemID id)
    {
        return ItemColorUtil.getColor(id.getShort(), InvestmentIndices.stack(id), Math.abs(id.getShort()));
    }

    private static int color(long sign)
    {
        return sign < 0 ? InvestmentUi.TEXT_WARN : sign > 0 ? InvestmentUi.TEXT_GOOD : 0xFFFFFFFF;
    }

    // ── statistics and profit chart ──────────────────────────────────────────

    private void showStatistics(InvestmentStatistics st, long from, long now)
    {
        totalValues[0].setText(InvestmentUi.tr("stats.closed_value", st.closedPositions(), st.won(), st.lost()));
        totalValues[1].setText(String.valueOf(st.liquidations()));
        showBestWorst(2, "stats.best", st.best());
        showBestWorst(3, "stats.worst", st.worst());
        totalValues[4].setText(InvestmentUi.money(st.paidIn()));
        setProfit(totalValues[5], st.realized(), st.realizedFraction());
        setProfit(totalValues[6], st.unrealized(), st.unrealizedFraction());
        setProfit(totalValues[7], st.totalProfit(), st.totalFraction());

        // chart: one line per item + the total in gold, pinned on top
        chart.clearSeries();
        chart.clearHoverBindings();
        seriesByKey.clear();
        double scale = MoneyFormat.SCALE;
        List<StatRow> rows = new ArrayList<>();
        for (InvestmentStatistics.ItemRow r : st.items())
        {
            int c = itemColor(r.item());
            String name = InvestmentIndices.name(r.item());
            rows.add(new StatRow(r.item(), name, r.trades(), r.won(), r.realized(), r.open(), r.profit(), r.averageFraction(), c));
            BalanceHistoryChart.LineSeries line = series(keyOf(r.item()), name, c, st.series().get(r.item()), r.profit(), st, scale);
            chart.addSeries(line);
        }
        BalanceHistoryChart.LineSeries total = series("total", InvestmentUi.tr("stats.total"), InvestmentUi.TOTAL_COLOR,
                st.totalSeries(), st.totalProfit(), st, scale);
        chart.addSeries(total);
        chart.setPinnedSeries(total);
        StatRow totalRow = new StatRow(null, InvestmentUi.tr("stats.total"), st.closedPositions(), st.won(), st.realized(),
                st.unrealized(), st.totalProfit(), st.averageFraction(), InvestmentUi.TOTAL_COLOR);
        if (recenter)
        {
            recenter = false;
            if (windowMs < 0) chart.autoCenterView();
            else chart.autoCenterViewWithinRange(from, now);
        }
        statsHeader.setPinnedRow(totalRow);
        statRows = rows;
        layoutStats();
        refillStats();
    }

    /** A chart line from profit points (realized + unrealized), ending at the current profit. */
    private BalanceHistoryChart.LineSeries series(String key, String name, int color, @Nullable List<InvestmentMath.ProfitPoint> points,
                                                  long current, InvestmentStatistics st, double scale)
    {
        BalanceHistoryChart.LineSeries line = new BalanceHistoryChart.LineSeries(name, color);
        if (points != null)
            for (InvestmentMath.ProfitPoint p : points)
                line.points.add(new BalanceHistoryChart.DataPoint(p.time(), (p.realized() + p.unrealized()) / scale));
        // SM-450: the current value takes effect at the last snapshot, not at the fetch time; without a newer
        // snapshot the chart carries the last stored point forward
        long since = st.liveTime(points);
        if (since > 0) line.points.add(new BalanceHistoryChart.DataPoint(since, current / scale));
        line.visible = !hiddenSeries.contains(key);
        seriesByKey.put(key, line);
        return line;
    }

    private void showBestWorst(int k, String key, @Nullable ClosedPosition c)
    {
        totalKeys[k].setText(InvestmentUi.tr(key, c == null ? "" : "(" + InvestmentIndices.name(c.item()) + ")"));
        if (c == null) totalValues[k].setText("--");
        else setProfit(totalValues[k], c.profit(), c.fraction());
    }

    private static void setProfit(Label l, long raw, double fraction)
    {
        String pct = InvestmentUi.percent(fraction);
        l.setText(InvestmentUi.signedMoney(raw) + (pct.isEmpty() ? "" : " (" + pct + ")"));
        l.setTextColor(color(raw));
    }

    private static String seriesKey(StatRow r)
    {
        return r.item() == null ? "total" : keyOf(r.item());
    }

    private static String keyOf(ItemID id)
    {
        return String.valueOf(id.getShort());
    }

    // ── list fills ───────────────────────────────────────────────────────────

    /** @return the width of a column with the two row buttons of these texts */
    private int buttonsWidth(String a, String b)
    {
        return (int) ((getTextWidth(InvestmentUi.tr(a)) + getTextWidth(InvestmentUi.tr(b))) * InvestmentUi.FONT) + 14;
    }

    /** The positions table; built again with the rows, the item column follows their names. */
    private void positionColumns()
    {
        InvestmentTable.columns(positionsHeader, List.of(
                col("col.item", InvestmentTable.needNames(positionRows.stream().map(PositionRow::name)), Alignment.LEFT, Comparator.comparing(PositionRow::name), null),
                col("margin", InvestmentTable.need("margin", InvestmentUi.tr("isolated")), Alignment.LEFT, Comparator.comparing(PositionRow::isolated), "tip.mode"),
                col("col.lev", InvestmentTable.need("col.lev", "10x"), Alignment.RIGHT, Comparator.comparingInt(PositionRow::leverage), "tip.lev"),
                col("size", InvestmentTable.need("size", "+20000"), Alignment.RIGHT, Comparator.comparingLong(PositionRow::size), "tip.size"),
                col("col.entry", InvestmentTable.need("col.entry", "1'000.00"), Alignment.RIGHT, Comparator.comparingLong(PositionRow::entry), "tip.entry"),
                col("price", InvestmentTable.need("price", "1'000.00"), Alignment.RIGHT, Comparator.comparingLong(PositionRow::price), "tip.price"),
                col("pl", InvestmentTable.need("pl", "+113.95 (+1.4 %)"), Alignment.RIGHT, Comparator.comparingLong(PositionRow::pl), "tip.pl"),
                col("col.liq_price", InvestmentTable.need("col.liq_price", "-1'349.26 *"), Alignment.RIGHT, Comparator.comparingLong(PositionRow::liquidation), "tip.liq_price"),
                col("col.tpsl", InvestmentTable.need("col.tpsl", "2 TP, SL"), Alignment.LEFT, Comparator.comparing(PositionRow::tpsl), "tip.tpsl"),
                Column.<PositionRow>fixed("", buttonsWidth("trade", "close"), Alignment.CENTER, null)));
    }

    private void refillPositions()
    {
        positionColumns();
        InvestmentTable.refill(positionsHeader, positionsList, positionRows, r -> List.of(
                InvestmentIndices.isIndex(r.item())
                        ? InvestmentTable.itemCell(r.item(), () -> InvestmentIndices.positionTooltip(r.item(), shownSnapshot)) // legs of the index
                        : InvestmentTable.itemCell(r.item()),
                InvestmentUi.label(InvestmentUi.tr(r.isolated() ? "isolated" : "cross")),
                InvestmentTable.num(r.leverage() + "x", 0, false),
                InvestmentTable.num((r.size() > 0 ? "+" : "") + InvestmentUi.amount(r.size()), 0, false),
                InvestmentTable.num(InvestmentUi.money(r.entry()), 0, false),
                InvestmentTable.num(InvestmentUi.money(r.price()), 0, false),
                InvestmentTable.num(InvestmentUi.profit(r.pl(), r.base()), r.pl(), true),
                InvestmentTable.num(r.liquidation() == 0 || (r.liquidation() < 0 && !InvestmentIndices.isIndex(r.item())) ? "--" : InvestmentUi.money(r.liquidation()) + (r.isolated() ? "" : " *"), 0, false),
                InvestmentUi.label(r.tpsl()),
                new Buttons(InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("trade"), () -> onTrade.accept(r.item())), "trade"),
                        InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("close"), () -> close(r)), "close_all"))));
    }

    private void close(PositionRow r)
    {
        trade.order(r.item(), -r.size(), r.isolated(), r.leverage(), true);
    }

    private void refillPending()
    {
        InvestmentTable.refill(pendingHeader, pendingList, pendingRows, r -> List.of(
                InvestmentTable.itemCell(r.item()),
                InvestmentUi.label(r.kind()),
                InvestmentUi.label(InvestmentUi.tr(r.buy() ? "side.buy" : "side.sell")),
                InvestmentTable.num(r.all() ? InvestmentUi.tr("amount_all", InvestmentUi.amount(r.amount())) : InvestmentUi.amount(r.amount()), 0, false),
                InvestmentTable.num(r.orderId() < 0 ? InvestmentUi.tr("price_trigger", InvestmentUi.money(r.price())) : InvestmentUi.money(r.price()), 0, false),
                InvestmentTable.num(r.reserved() > 0 ? InvestmentUi.money(r.reserved()) : "–", 0, false),
                cancelButton(r)));
    }

    /** T3: the small x that cancels an order, red as on the trading tab. */
    private Button cancelButton(PendingRow r)
    {
        Button b = InvestmentUi.tip(InvestmentUi.button("x", () -> cancel(r)), "cancel");
        net.kroia.modutilities.gui.GuiColors.setButtonColor(b, net.kroia.modutilities.gui.GuiColors.DANGER);
        return b;
    }

    private void cancel(PendingRow r)
    {
        if (r.orderId() < 0) trade.limit(r.item(), Action.SET_STOP_LOSS, 0, 0, 0, false, 0);
        else trade.limit(r.item(), Action.CANCEL, r.orderId(), 0, 0, false, 0);
    }

    private void refillHistory()
    {
        historyTitle.setText(InvestmentUi.tr("tab.history") + " (" + historyRows.size() + ")"); // SM-551
        InvestmentTable.refill(historyHeader, historyList, historyRows, c -> {
            Label endedBy = InvestmentUi.label("   " + InvestmentUi.cause(c.endedBy())); // SM-503: indent so the right-aligned duration before it does not run into it
            if (c.endedBy() == InvestmentHistory.Cause.LIQUIDATION)
                InvestmentUi.tip(endedBy, "liquidation").setTextColor(InvestmentUi.TEXT_WARN);
            String pct = InvestmentUi.percent(c.fraction());
            return List.of(
                    InvestmentTable.itemCell(c.item()),
                    InvestmentUi.label(InvestmentUi.tr(c.largestSize() > 0 ? "long" : "short")),
                    InvestmentTable.num(InvestmentUi.amount(Math.abs(c.largestSize())), 0, false),
                    InvestmentTable.num(InvestmentUi.money(c.entryPrice()), 0, false),
                    InvestmentTable.num(InvestmentUi.money(c.exitPrice()), 0, false),
                    InvestmentTable.num(InvestmentUi.signedMoney(c.profit()) + (pct.isEmpty() ? "" : " (" + pct + ")"), c.profit(), true),
                    InvestmentTable.num(InvestmentUi.duration(c.durationMs()), 0, false),
                    endedBy,
                    InvestmentTable.num(InvestmentUi.time(c.closedMs()), 0, false));
        });
    }

    private void refillEvents()
    {
        InvestmentTable.refill(eventsHeader, eventsList, eventRows, e -> {
            Label time = InvestmentUi.label(InvestmentUi.time(e.time()));
            Label text = InvestmentUi.label(e.text());
            if (e.unread())
            {
                time.setTextColor(InvestmentUi.TEXT_UNREAD);
                text.setTextColor(InvestmentUi.TEXT_UNREAD);
            }
            return List.of(time, text);
        });
    }

    private void refillStats()
    {
        InvestmentTable.refill(statsHeader, statsList, statRows, r -> {
            Label name = InvestmentUi.label(r.name());
            if (r.item() == null) InvestmentUi.tip(name, "stats_total").setTextColor(InvestmentUi.TOTAL_COLOR);
            return List.of(
                    new Swatch(r),
                    r.item() == null ? name : InvestmentTable.itemCell(r.item()),
                    InvestmentTable.num(String.valueOf(r.trades()), 0, false),
                    InvestmentTable.num(String.valueOf(r.won()), 0, false),
                    InvestmentTable.num(InvestmentUi.signedMoney(r.realized()), r.realized(), true),
                    InvestmentTable.num(InvestmentUi.signedMoney(r.open()), r.open(), true),
                    InvestmentTable.num(InvestmentUi.signedMoney(r.profit()), r.profit(), true),
                    InvestmentTable.num(Double.isNaN(r.average()) ? "–" : InvestmentUi.percent(r.average()), 0, false));
        });
        // hovering a row highlights its line (BankSystem's balance history behaviour)
        chart.clearHoverBindings();
        for (GuiElement e : statsList.getChilds())
            if (e instanceof InvestmentTable.Row<?> row && row.data instanceof StatRow r)
            {
                BalanceHistoryChart.LineSeries line = seriesByKey.get(seriesKey(r));
                if (line != null) chart.bindHoverElement(row, line);
            }
    }

    // ── GUI test access ──────────────────────────────────────────────────────

    /** @return the rows of the open positions (GUI tests) */
    public List<PositionRow> getPositionRows() { return positionRows; }
    /** @return the pending orders in the order the list shows them (GUI tests) */
    public List<PendingRow> getShownPending() { return InvestmentTable.shown(pendingList); }
    /** @return the title label of the Pending orders tab (GUI tests) */
    public Label getPendingTitle() { return pendingTitle; }
    /** @return the title label of the Events tab (GUI tests) */
    public Label getEventsTitle() { return eventsTitle; }
    /** @return the header of the pending-orders list (GUI tests) */
    public SortableListHeader<PendingRow> getPendingHeader() { return pendingHeader; }
    /** @return the closed positions of the History tab (GUI tests) */
    public List<ClosedPosition> getHistoryRows() { return historyRows; }
    /** @return the events of the Events tab (GUI tests) */
    public List<EventRow> getEventRows() { return eventRows; }
    /** @return the last statistics from the server, or null before they arrived (GUI tests) */
    public @Nullable InvestmentStatistics getStatistics() { return statistics; }
    /** @return the per-item rows of the statistics, without the Total row (GUI tests) */
    public List<StatRow> getStatRows() { return statRows; }
    /** @return the value labels of the totals: closed, liquidations, best, worst, paid in, realized, unrealized, total (GUI tests) */
    public Label[] getTotalValues() { return totalValues; }
    /** @return the profit chart (GUI tests) */
    public BalanceHistoryChart getChart() { return chart; }
    /** @return the pie chart (GUI tests) */
    public PieChart getPie() { return pie; }
    /** @return the tabs Open positions | Pending orders | History | Events (GUI tests) */
    public TabElement getTabs() { return tabs; }
    /** @return the Deposit button (GUI tests) */
    public Button getDepositButton() { return depositBtn; }
    /** @return the title label of the Open positions tab (GUI tests) */
    public Label getPositionsTitle() { return positionsTitle; }
    /** @return the open positions list (GUI tests) */
    public VerticalListView getPositionsList() { return positionsList; }
    /** @return the statistics per item list (GUI tests) */
    public VerticalListView getStatsList() { return statsList; }

    // ── layout ───────────────────────────────────────────────────────────────

    @Override
    protected void layoutChanged()
    {
        int w = getWidth(), h = getHeight();
        int leftW = Math.max(150, w / 4);
        int rightX = P + leftW + S, rightW = w - rightX - P;
        accountButton.setBounds(P, P, leftW, ACCOUNT_BTN_H);
        int accountH = 2 + KEY_ROW * 7 + BTN_H + 3 * P;
        accountBox.setBounds(P, accountButton.getBottom() + S, leftW, accountH);
        pieBox.setBounds(P, accountBox.getBottom() + S, leftW, h - accountBox.getBottom() - S - P);

        // SM-510: the tabs (incl. the open positions) take 34 % of the height, the statistics get the rest
        int restH = h - 2 * P;
        int tabsH = restH * 34 / 100;
        tabs.setBounds(rightX, P, rightW, tabsH);
        statsBox.setBounds(rightX, tabs.getBottom() + S, rightW, h - tabs.getBottom() - S - P);
    }

    private void layoutAccount()
    {
        int w = accountBox.getWidth() - 2 * P;
        accountTitle.setBounds(P, P, w, KEY_ROW);
        int valueW = 0; // as wide as the widest value, the names get the rest
        for (Label v : accountValues) valueW = Math.max(valueW, v.getTextWidth(v.getText()) + 2 * v.getPadding() + 2);
        valueW = Math.min(valueW, w / 2);
        for (int k = 0; k < accountKeys.length; k++)
        {
            int y = accountTitle.getBottom() + 2 + k * KEY_ROW;
            accountKeys[k].setBounds(P, y, w - valueW, KEY_ROW);
            accountValues[k].setBounds(P + w - valueW, y, valueW, KEY_ROW);
        }
        int y = accountValues[accountValues.length - 1].getBottom() + P;
        depositBtn.setBounds(P, y, (w - S) / 2, BTN_H);
        withdrawBtn.setBounds(depositBtn.getRight() + S, y, w - (w - S) / 2 - S, BTN_H);
    }

    private void layoutPie()
    {
        int w = pieBox.getWidth() - 2 * P, h = pieBox.getHeight();
        pieTitle.setBounds(P, P, w, KEY_ROW);
        int noteH = 8, totalH = KEY_ROW;
        int free = h - pieTitle.getBottom() - totalH - noteH - 3 * P;
        int d = Math.max(0, Math.min(w, free / 2));
        pie.setBounds(P + (w - d) / 2, pieTitle.getBottom() + 2, d, d);
        legend.setBounds(P, pie.getBottom() + 2, w, Math.max(0, h - pie.getBottom() - 2 - totalH - noteH - 2 * P));
        pieTotal.setBounds(P, legend.getBottom() + 2, w, totalH);
        pieNote.setBounds(P, pieTotal.getBottom(), w, noteH);
    }

    private void layoutStats()
    {
        int w = statsBox.getWidth() - 2 * P, h = statsBox.getHeight();
        statsTitle.setBounds(P, 2, w / 3, KEY_ROW);
        chartTitle.setBounds(P + w / 3, 2, w - w / 3, KEY_ROW);
        // SM-510: the chart takes the freed height: 62 % of the box, but the 8 totals rows below it must stay on screen
        // (at small sizes the chart shrinks down to 40 px first)
        int totalsH = totalKeys.length * KEY_ROW;
        int chartH = Math.max(40, Math.min((h - KEY_ROW) * 62 / 100, h - KEY_ROW - 1 - S - totalsH - P));
        chart.setBounds(P, statsTitle.getBottom() + 1, w, chartH);
        int y = chart.getBottom() + S;
        int need = 0;
        for (int k = 0; k < totalKeys.length; k++)
            need = Math.max(need, totalKeys[k].getTextWidth(totalKeys[k].getText()) + totalValues[k].getTextWidth(totalValues[k].getText()) + 8);
        int totalsW = Math.max(Math.max(120, w * 32 / 100), Math.min(need, w * 42 / 100));
        for (int k = 0; k < totalKeys.length; k++)
        {
            int valueW = Math.min(totalsW * 2 / 3, totalValues[k].getTextWidth(totalValues[k].getText()) + 2 * totalValues[k].getPadding() + 2);
            totalKeys[k].setBounds(P, y + k * KEY_ROW, totalsW - valueW, KEY_ROW);
            totalValues[k].setBounds(P + totalsW - valueW, y + k * KEY_ROW, valueW, KEY_ROW);
        }
        int listX = P + totalsW + 2 * S;
        InvestmentTable.place(statsHeader, statsList, listX, y, P + w - listX, h - y - P);
    }

    // ── small elements ───────────────────────────────────────────────────────

    /** A panel with a background whose children are placed by {@code layout}. */
    private static final class Box extends GuiElement
    {
        private final Runnable layout;

        Box(Runnable layout)
        {
            this.layout = layout;
            setEnableBackground(true);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() { layout.run(); }
    }

    /** Content of one tab: a header and its list. */
    private static final class ListTab extends GuiElement
    {
        private final SortableListHeader<?> header;
        private final VerticalListView list;
        /** Optional small note under the list (the cross footnote of the open positions). */
        private final @Nullable Label note;

        ListTab(SortableListHeader<?> header, VerticalListView list, @Nullable Label note)
        {
            this.header = header;
            this.list = list;
            this.note = note;
            addChild(header);
            addChild(list);
            if (note != null) addChild(note);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            int noteH = note == null ? 0 : 9;
            InvestmentTable.place(header, list, 3, 3, getWidth() - 6, getHeight() - 6 - noteH);
            if (note != null) note.setBounds(3, list.getBottom() + 1, getWidth() - 6, 8);
        }
    }

    /** Trade and Close side by side in one cell. */
    private static final class Buttons extends GuiElement
    {
        private final Button a, b;

        Buttons(Button a, Button b)
        {
            this.a = a;
            this.b = b;
            addChild(a);
            addChild(b);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            int ta = a.getTextWidth(a.getText()), tb = b.getTextWidth(b.getText());
            int wa = (getWidth() - 2) * ta / Math.max(1, ta + tb); // SM-550: by text width
            a.setBounds(0, 0, wa, getHeight());
            b.setBounds(wa + 2, 0, getWidth() - wa - 2, getHeight());
        }
    }

    /** The coloured square of a statistics row: shows the line colour and switches the line on and off. */
    private final class Swatch extends GuiElement
    {
        private final StatRow row;

        Swatch(StatRow row)
        {
            this.row = row;
            InvestmentUi.tip(this, "swatch");
        }

        private @Nullable BalanceHistoryChart.LineSeries line()
        {
            return seriesByKey.get(seriesKey(row));
        }

        @Override
        protected void render()
        {
            BalanceHistoryChart.LineSeries line = line();
            int s = Math.min(8, Math.min(getWidth(), getHeight()) - 2);
            int x = (getWidth() - s) / 2, y = (getHeight() - s) / 2;
            boolean on = line == null || line.visible;
            drawRect(x, y, s, s, on ? row.color() : 0xFF3C3C3C);
            if (!on) drawFrame(x, y, s, s, row.color(), 1);
        }

        @Override
        protected boolean mouseClickedOverElement(int button)
        {
            BalanceHistoryChart.LineSeries line = line();
            if (button != 0 || line == null) return false;
            line.visible = !line.visible;
            String key = seriesKey(row);
            if (line.visible) hiddenSeries.remove(key);
            else hiddenSeries.add(key);
            return true;
        }

        @Override
        protected void layoutChanged() {}
    }

    /** One row of the pie legend: icon, name, direction and share in the slice colour. */
    private static final class LegendRow extends GuiElement
    {
        private final ItemView icon = new ItemView();
        private final Label name, side, share;

        private final int index;
        private final java.util.function.IntConsumer onHover;
        private boolean wasHover;

        /** @param index slice index of this row, @param onHover called with the index while hovered, -1 when the mouse leaves */
        LegendRow(LegendEntry e, int index, java.util.function.IntConsumer onHover)
        {
            this.index = index;
            this.onHover = onHover;
            setHeight(InvestmentTable.ROW);
            icon.setItemStack(InvestmentIndices.stack(e.item()));
            icon.setShowTooltip(!InvestmentIndices.isIndex(e.item()));
            name = InvestmentUi.label(e.name());
            name.setTextColor(e.color() | 0xFF000000);
            side = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr(e.isLong() ? "long" : "short")), e.isLong() ? "long" : "short");
            side.setTextColor(e.isLong() ? InvestmentUi.TEXT_GOOD : InvestmentUi.TEXT_WARN);
            share = InvestmentUi.value();
            share.setText(String.format(Locale.ROOT, "%.1f %%", e.share() * 100));
            for (GuiElement c : new GuiElement[]{icon, name, side, share}) addChild(c);
        }

        @Override
        protected void render()
        {
            boolean over = isMouseOver();
            if (over) onHover.accept(index);
            else if (wasHover) onHover.accept(-1);
            wasHover = over;
        }

        @Override
        protected void layoutChanged()
        {
            int w = getWidth(), h = getHeight();
            icon.setBounds(1, 1, h - 2, h - 2);
            int x = h + 2, rest = w - x;
            name.setBounds(x, 0, rest * 5 / 10, h);
            side.setBounds(name.getRight(), 0, rest * 2 / 10, h);
            share.setBounds(side.getRight(), 0, w - side.getRight(), h);
        }
    }
}
