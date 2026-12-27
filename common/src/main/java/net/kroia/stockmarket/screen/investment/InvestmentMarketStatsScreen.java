package net.kroia.stockmarket.screen.investment;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.screen.widgets.BalanceHistoryChart;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.stockmarket.data.MarketSeriesStore.Point;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.networking.request.MarketSeriesRequest;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest.MarketRow;
import net.kroia.stockmarket.screen.uiElements.MarketItemButton;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.TreeSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SM-450: the admin's market statistics. A market grid with search on the left; for the selected market its numbers
 * (open interest long, short and net, accounts with a position, realized profit, shortfall, virtual bank result,
 * from {@link InvestmentSettingsRequest}) and one chart with up to five lines over time (long, short, combined = long
 * plus short, net flow and the virtual bank result, from {@link MarketSeriesRequest}), drawn with BankSystem's
 * {@link BalanceHistoryChart}. A check box per line shows or hides it. The open interest and the flow are in items,
 * the bank result is in money: they share one value axis, so hide the lines you do not compare.
 * Both requests are admin only. The numbers and the chart refresh every {@value #REFRESH_TICKS} ticks.
 */
public class InvestmentMarketStatsScreen extends StockMarketGuiScreen
{
    private static final int REFRESH_TICKS = 200;
    private static final int STATUS_ERROR = 0xFFF04040, STATUS_NEUTRAL = 0xFFC0C0C0;
    static final int LONG_COLOR = 0xFF3FFF8B, SHORT_COLOR = 0xFFFF716C, COMBINED_COLOR = InvestmentUi.TOTAL_COLOR,
            FLOW_COLOR = 0xFF4A9EFF, BANK_COLOR = InvestmentUi.HIGHLIGHT;
    /** The lines in the order of the check boxes: long, short, combined, net flow, bank result. */
    private static final String[] LINE_KEYS = {"long", "short", "combined", "flow", "bank"};
    private static final int[] LINE_COLORS = {LONG_COLOR, SHORT_COLOR, COMBINED_COLOR, FLOW_COLOR, BANK_COLOR};
    /** Which lines are shown at first: the bank result is money, the others are items. */
    private static final boolean[] LINE_DEFAULT = {true, true, true, true, false};
    private static final int ROW = 12;

    private final Label titleLabel = new Label(InvestmentUi.tr("stats.title"));
    private final CloseButton closeButton = new CloseButton(this::onClose);
    private final Label searchLabel = InvestmentUi.label(InvestmentUi.tr("stats.search"));
    private final TextBox search = new TextBox();
    private final VerticalListView grid = new VerticalListView();
    private final LayoutGrid gridLayout = new LayoutGrid(0, 0, false, false, 0, 1, GuiElement.Alignment.TOP);
    private final List<MarketButton> buttons = new ArrayList<>();
    private final Map<ItemID, MarketRow> rows = new LinkedHashMap<>();

    private final ItemView icon = new ItemView();
    private final Label name = new Label("");
    private static final String[] KEYS = {"settings.oi_long", "settings.oi_short", "settings.oi_net", "settings.accounts",
            "settings.realized", "stats.shortfall", "settings.bank_result"};
    private static final String[] TIPS = {"set_oi_long", "set_oi_short", "set_oi_net", "set_accounts",
            "set_realized", "stats_shortfall", "set_bank_result"};
    private final Label[] statKeys = new Label[KEYS.length];
    private final Label[] statValues = new Label[KEYS.length];
    /** The outlined box around the three open-interest lines, with its title. */
    private final Frame oiGroup = new Frame();
    private final Label oiGroupTitle = InvestmentUi.label(InvestmentUi.tr("stats.group.oi"));
    private final CheckBox[] toggles = new CheckBox[LINE_KEYS.length];
    /** The chart lines of the last answer by line key, for the check boxes. */
    private volatile Map<String, BalanceHistoryChart.LineSeries> lines = new LinkedHashMap<>();
    private final BalanceHistoryChart chart = new BalanceHistoryChart();
    private final Label chartHint = InvestmentUi.label("");
    private final Label statusLabel = new Label("");
    private final Button reloadButton = new Button(InvestmentUi.tr("settings.reload"), this::reload);

    private @Nullable ItemID selected;
    /** The market selected last in this running client; not saved. The next screen opens on it. */
    private static @Nullable ItemID lastSelected;
    /** Chart window in milliseconds, -1 = all history. */
    private long windowMs = -1;
    private boolean recenter = true;
    private int ticks;
    /** Incremented per history request; an older answer is dropped. */
    private int historyRequest;

    /** @param parent the screen to return to; may be null */
    public InvestmentMarketStatsScreen(@Nullable Screen parent)
    {
        super(net.minecraft.network.chat.Component.translatable(InvestmentUi.KEY + "stats.title"), parent);
        titleLabel.setAlignment(Label.Alignment.LEFT);
        statusLabel.setAlignment(Label.Alignment.LEFT);
        name.setAlignment(Label.Alignment.LEFT);
        search.setMaxChars(40);
        search.setTextFontScale(0.8f);
        search.setOnTextChanged(t -> applyFilter());
        InvestmentUi.tip(search, "search");
        InvestmentUi.tip(reloadButton, "stats_reload");
        grid.setLayout(gridLayout);
        icon.setShowTooltip(true);
        chart.setSpaceFitsValueAxisOnly(true);
        chart.setAllowNegativeValues(true); // the net flow and the bank result go below 0
        chart.setOverlayTimescaleButtons(true); // SM-510: same as the portfolio chart, gains the button row's height
        chart.setLiveView(true);
        chart.setTimescaleChangeListener(ms -> {
            windowMs = ms;
            recenter = true;
            loadHistory();
        });
        chartHint.setTextColor(InvestmentUi.TEXT_DIM);
        searchLabel.setAlignment(Label.Alignment.LEFT);
        oiGroup.setEnableOutline(true);
        oiGroup.setEnableBackground(false);
        oiGroupTitle.setTextColor(InvestmentUi.TEXT_DIM);
        oiGroup.addChild(oiGroupTitle);
        for (GuiElement e : new GuiElement[]{titleLabel, closeButton, searchLabel, search, oiGroup, grid, icon, name, chart, chartHint,
                statusLabel, reloadButton})
            addElement(e);
        for (int i = 0; i < toggles.length; i++)
        {
            final String line = LINE_KEYS[i];
            CheckBox box = new CheckBox(InvestmentUi.tr("stats.legend." + line));
            box.setTextFontScale(InvestmentUi.FONT);
            box.setTextColor(LINE_COLORS[i]);
            box.setCheckBoxFrameColor(LINE_COLORS[i]);
            box.setCheckBoxCheckedColor(LINE_COLORS[i]);
            box.setChecked(LINE_DEFAULT[i]);
            box.setOnStateChanged(on -> applyVisibility());
            InvestmentUi.tip(box, "stats_line_" + line);
            toggles[i] = box;
            if (i < 3) oiGroup.addChild(box); // long, short, combined belong to the open interest
            else addElement(box);
        }
        for (int i = 0; i < KEYS.length; i++)
        {
            statKeys[i] = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr(KEYS[i])), TIPS[i]);
            statValues[i] = InvestmentUi.value();
            addElement(statKeys[i]);
            addElement(statValues[i]);
        }
        showSelected();
        reload();
    }

    /** Opens the screen over {@code parent}. */
    public static void open(@Nullable Screen parent)
    {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentMarketStatsScreen(parent));
    }

    // ── server ───────────────────────────────────────────────────────────────

    /** Fetches the market numbers, then the history of the selected market. */
    private void reload()
    {
        setStatus(InvestmentUi.tr("settings.loading"), STATUS_NEUTRAL);
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.INVESTMENT_SETTINGS_REQUEST,
                InvestmentSettingsRequest.InputData.get()).whenComplete((out, err) -> Minecraft.getInstance().execute(() -> {
            if (err != null || out == null || !out.success())
            {
                setStatus(out != null && !out.message().isEmpty() ? out.message() : InvestmentUi.tr("settings.no_response"), STATUS_ERROR);
                return;
            }
            setStatus("", STATUS_NEUTRAL);
            rows.clear();
            List<MarketRow> sorted = new ArrayList<>(out.markets());
            sorted.sort((a, b) -> StockMarketGuiElement.MARKET_TYPE_COMPARATOR.compare(a.override().itemID(), b.override().itemID()));
            for (MarketRow r : sorted) rows.put(r.override().itemID(), r);
            if (selected != null && !rows.containsKey(selected)) selected = null;
            // first load: the market chosen last in this game, else the first one of the list
            if (selected == null && !rows.isEmpty())
                selected = lastSelected != null && rows.containsKey(lastSelected) ? lastSelected : rows.keySet().iterator().next();
            buttons.clear();
            for (ItemID id : rows.keySet()) buttons.add(new MarketButton(id));
            applyFilter();
            select(selected);
        }));
    }

    private void loadHistory()
    {
        ItemID id = selected;
        if (id == null) return;
        int request = ++historyRequest;
        long now = System.currentTimeMillis();
        long from = windowMs < 0 ? 0 : now - windowMs;
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.MARKET_SERIES_REQUEST,
                new MarketSeriesRequest.InputData(id, List.of(InvestmentManager.SERIES_OI_LONG, InvestmentManager.SERIES_OI_SHORT,
                        InvestmentManager.SERIES_NET_FLOW, InvestmentManager.SERIES_BANK_RESULT), from, now)).whenComplete((out, err) -> Minecraft.getInstance().execute(() -> {
            if (request != historyRequest) return;
            if (err != null || out == null || !out.success())
            {
                setStatus(out != null && !out.message().isEmpty() ? out.message() : InvestmentUi.tr("settings.no_response"), STATUS_ERROR);
                return;
            }
            showHistory(id, out.series(), from, now);
        }));
    }

    // ── grid and selection ───────────────────────────────────────────────────

    private void applyFilter()
    {
        grid.removeChilds();
        String filter = search.getText().toLowerCase(Locale.ROOT).trim();
        for (MarketButton b : buttons)
            if (filter.isEmpty()
                    || b.getItemStack().getHoverName().getString().toLowerCase(Locale.ROOT).contains(filter)
                    || ClientPlayerUtilities.getItemDisplayText(b.getItemStack()).toLowerCase(Locale.ROOT).contains(filter))
                grid.addChild(b);
    }

    /**
     * Shows a market's numbers and loads its chart.
     *
     * @param id the market, or null to clear
     */
    public void select(@Nullable ItemID id)
    {
        if (id != null && !rows.containsKey(id)) id = null;
        if (!java.util.Objects.equals(id, selected)) recenter = true;
        selected = id;
        if (id != null) lastSelected = id;
        for (MarketButton b : buttons) b.setSelected(b.getMarketID().equals(id));
        showSelected();
        if (id == null)
        {
            chart.clearSeries();
            historyRequest++;
        }
        else loadHistory();
    }

    private void showSelected()
    {
        MarketRow r = selected == null ? null : rows.get(selected);
        icon.setEnabled(r != null);
        for (int i = 0; i < KEYS.length; i++)
        {
            statKeys[i].setEnabled(r != null);
            statValues[i].setEnabled(r != null);
        }
        for (CheckBox b : toggles) b.setEnabled(r != null);
        chart.setEnabled(r != null);
        if (r == null)
        {
            name.setText(InvestmentUi.tr("stats.select"));
            chartHint.setText("");
            return;
        }
        icon.setItemStack(ClientMarketManager.marketStack(selected));
        name.setText(ClientMarketManager.marketStack(selected).getHoverName().getString());
        long net = r.openLong() - r.openShort();
        statValues[0].setText(InvestmentUi.amount(r.openLong()));
        statValues[1].setText(InvestmentUi.amount(r.openShort()));
        statValues[2].setText((net > 0 ? "+" : "") + InvestmentUi.amount(net));
        statValues[3].setText(String.valueOf(r.accountsWithPosition()));
        statValues[4].setText(InvestmentUi.signedMoney(r.realizedProfit()));
        statValues[5].setText(InvestmentUi.money(r.shortfall()));
        long bankGain = InvestmentManager.bankGain(r.virtualBankResult());
        statValues[6].setText(InvestmentUi.signedMoney(bankGain));
        statValues[6].setTextColor(bankGain < 0 ? InvestmentUi.TEXT_WARN : bankGain > 0 ? InvestmentUi.TEXT_GOOD : 0xFFFFFFFF);
    }

    /** Fills the chart: the lines end at the live value (the market's row, the flow keeps its last value). */
    private void showHistory(ItemID id, Map<String, List<Point>> series, long from, long now)
    {
        if (!id.equals(selected)) return;
        double scale = MoneyFormat.SCALE;
        // no point stamped at the fetch time: a change is stored within a second, and each line is carried forward
        List<Point> lng = carried(series.get(InvestmentManager.SERIES_OI_LONG), now);
        List<Point> sht = carried(series.get(InvestmentManager.SERIES_OI_SHORT), now);
        List<Point> flow = carried(series.get(InvestmentManager.SERIES_NET_FLOW), now);
        List<Point> bank = carried(series.get(InvestmentManager.SERIES_BANK_RESULT), now).stream()
                .map(p -> new Point(p.time(), InvestmentManager.bankGain(p.value()))).toList(); // SM-528: history too
        // built completely first and published in one assignment: other threads (GUI tests) never see a half-filled map
        Map<String, BalanceHistoryChart.LineSeries> map = new LinkedHashMap<>();
        map.put("long", line(0, lng, scale));
        map.put("short", line(1, sht, scale));
        map.put("combined", line(2, combine(lng, sht), scale));
        map.put("flow", line(3, flow, scale));
        map.put("bank", line(4, bank, scale));
        lines = map;
        chart.clearSeries();
        for (int i = LINE_KEYS.length - 1; i >= 0; i--) chart.addSeries(map.get(LINE_KEYS[i]));
        chart.setPinnedSeries(map.get("combined"));
        applyVisibility();
        boolean any = false;
        for (List<Point> l : series.values()) any |= !l.isEmpty();
        chartHint.setText(any ? "" : InvestmentUi.tr("stats.no_history"));
        if (recenter)
        {
            recenter = false;
            if (windowMs < 0) chart.autoCenterView();
            else chart.autoCenterViewWithinRange(from, now);
            chart.autoFitValueAxis();
        }
    }

    private BalanceHistoryChart.LineSeries line(int index, List<Point> points, double scale)
    {
        BalanceHistoryChart.LineSeries line = new BalanceHistoryChart.LineSeries(InvestmentUi.tr("stats.legend." + LINE_KEYS[index]), LINE_COLORS[index]);
        for (Point p : points) line.points.add(new BalanceHistoryChart.DataPoint(p.time(), p.value() / scale));
        line.visible = toggles[index].isChecked();
        return line;
    }

    /** The points plus the last value repeated at {@code now}, so the line runs flat to the right edge (no step). */
    private static List<Point> carried(@Nullable List<Point> points, long now)
    {
        List<Point> out = new ArrayList<>(points == null ? List.of() : points);
        if (!out.isEmpty()) out.add(new Point(now, out.get(out.size() - 1).value()));
        return out;
    }

    /** Long plus short at every time either line has a point (each keeps its last value in between). */
    private static List<Point> combine(List<Point> a, List<Point> b)
    {
        TreeSet<Long> times = new TreeSet<>();
        for (Point p : a) times.add(p.time());
        for (Point p : b) times.add(p.time());
        List<Point> out = new ArrayList<>();
        int i = 0, j = 0;
        long va = 0, vb = 0;
        for (long t : times)
        {
            while (i < a.size() && a.get(i).time() <= t) va = a.get(i++).value();
            while (j < b.size() && b.get(j).time() <= t) vb = b.get(j++).value();
            out.add(new Point(t, va + vb));
        }
        return out;
    }

    /** Shows or hides the lines as the check boxes say and refits the value axis to what is visible. */
    private void applyVisibility()
    {
        for (int i = 0; i < LINE_KEYS.length; i++)
        {
            BalanceHistoryChart.LineSeries l = lines.get(LINE_KEYS[i]);
            if (l != null) l.visible = toggles[i].isChecked();
        }
        if (!lines.isEmpty()) chart.autoFitValueAxis();
    }

    /** One icon of the market grid. */
    private final class MarketButton extends MarketItemButton
    {
        MarketButton(ItemID id)
        {
            super(ClientMarketManager.marketStack(id), id, InvestmentMarketStatsScreen.this::select, null);
            setHoverTooltipSupplier(() -> getItemStack().getHoverName().getString());
            setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
        }
    }

    // ── screen ───────────────────────────────────────────────────────────────

    private void setStatus(String text, int color)
    {
        statusLabel.setText(text);
        statusLabel.setTextColor(color);
    }

    @Override
    public void tick()
    {
        super.tick();
        if (++ticks >= REFRESH_TICKS)
        {
            ticks = 0;
            reload();
        }
    }

    @Override
    protected void updateLayout(Gui gui)
    {
        int p = StockMarketGuiElement.padding, s = StockMarketGuiElement.spacing;
        int w = getWidth() - 2 * p;
        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, w - 20 - s, 20);
        int y = titleLabel.getBottom() + s;
        int bottomY = getHeight() - p - 20;
        // top: a small item list on the left, the numbers of the selected market on the right
        int topH = Math.min(76, Math.max(50, (bottomY - y) / 3));
        int leftW = Math.max(110, w * 22 / 100);
        int labelW = Math.min(40, leftW / 3);
        searchLabel.setBounds(p, y, labelW, 14);
        search.setBounds(p + labelW, y, leftW - labelW, 14);
        grid.setBounds(p, search.getBottom() + 2, leftW, Math.max(0, y + topH - search.getBottom() - 2));
        int cw = grid.getContainerWidth();
        if (cw > 0) gridLayout.columns = Math.max(1, cw / ItemView.DEFAULT_WIDTH);
        int x = p + leftW + s, rw = w - leftW - s;
        icon.setBounds(x, y, 16, 16);
        name.setBounds(x + 20, y, rw - 20, 16);
        int sy = y + 18, half = rw / 2;
        for (int i = 0; i < KEYS.length; i++)
        {
            int col = i < 4 ? 0 : 1, row = i < 4 ? i : i - 4;
            int cx = x + col * half;
            statKeys[i].setBounds(cx, sy + row * ROW, half * 6 / 10, 10);
            statValues[i].setBounds(cx + half * 6 / 10, sy + row * ROW, half * 4 / 10 - 4, 10);
        }
        // below: the line check boxes on the left of the chart, which spans the rest of the width
        int cy = y + topH + s;
        int toggleW = Math.max(80, Math.min(120, w / 6));
        int groupH = 14 + 3 * 14 + 2;
        oiGroup.setBounds(p, cy + 12, toggleW, groupH);
        oiGroupTitle.setBounds(3, 2, toggleW - 6, 10);
        for (int i = 0; i < 3; i++) toggles[i].setBounds(3, 14 + i * 14, toggleW - 6, 12);
        for (int i = 3; i < toggles.length; i++) toggles[i].setBounds(p, cy + 12 + groupH + 4 + (i - 3) * 14, toggleW, 12);
        chartHint.setBounds(p, cy, w, 10);
        chart.setBounds(p + toggleW + s, cy + 12, w - toggleW - s, Math.max(40, bottomY - s - cy - 12));

        int buttonW = Math.max(60, w / 8);
        reloadButton.setBounds(getWidth() - p - buttonW, bottomY, buttonW, 20);
        statusLabel.setBounds(p, bottomY, reloadButton.getLeft() - s - p, 20);
    }

    // ── GUI tests ────────────────────────────────────────────────────────────

    /** Sets the market the next screen opens on (GUI tests). */
    public static void setLastSelected(@Nullable ItemID id) { lastSelected = id; }
    /** @return the market the screen shows, or null */
    public @Nullable ItemID getSelected() { return selected; }
    /** @return the grid icons (GUI tests) */
    public List<? extends MarketItemButton> getMarketButtons() { return buttons; }
    /** @return the box around the open-interest check boxes (GUI tests) */
    public Frame getOiGroup() { return oiGroup; }
    /** @return the "Search" label (GUI tests) */
    public Label getSearchLabel() { return searchLabel; }
    /** @return the market search field (GUI tests) */
    public TextBox getSearchBox() { return search; }
    /** @return the chart (GUI tests) */
    public BalanceHistoryChart getChart() { return chart; }
    /** @return the line check boxes: long, short, combined, net flow, bank result (GUI tests) */
    public CheckBox[] getToggles() { return toggles; }
    /** @return the chart lines of the last answer by key {@code long, short, combined, flow, bank} (GUI tests) */
    public Map<String, BalanceHistoryChart.LineSeries> getLines() { return lines; }
}
