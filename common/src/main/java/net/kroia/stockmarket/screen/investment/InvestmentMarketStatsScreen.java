package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.screen.widgets.BalanceHistoryChart;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.stockmarket.investment.InvestmentMath.OpenInterestPoint;
import net.kroia.stockmarket.networking.request.InvestmentOpenInterestRequest;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SM-450: the admin's market statistics. A market grid with search on the left; for the selected market its numbers
 * (open interest long, short and net, accounts with a position, realized profit, shortfall, virtual bank result,
 * from {@link InvestmentSettingsRequest}) and a chart of the open interest over time (long, short and combined = long
 * plus short, from {@link InvestmentOpenInterestRequest}), drawn with BankSystem's {@link BalanceHistoryChart}.
 * Both requests are admin only. The numbers and the chart refresh every {@value #REFRESH_TICKS} ticks.
 */
public class InvestmentMarketStatsScreen extends StockMarketGuiScreen
{
    private static final int REFRESH_TICKS = 200;
    private static final int STATUS_ERROR = 0xFFF04040, STATUS_NEUTRAL = 0xFFC0C0C0;
    static final int LONG_COLOR = 0xFF3FFF8B, SHORT_COLOR = 0xFFFF716C;
    private static final int ROW = 12;

    private final Label titleLabel = new Label(InvestmentUi.tr("stats.title"));
    private final CloseButton closeButton = new CloseButton(this::onClose);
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
    private final Label legendLong = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("stats.legend.long")), "stats_chart");
    private final Label legendShort = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("stats.legend.short")), "stats_chart");
    private final Label legendCombined = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("stats.legend.combined")), "stats_chart");
    private final BalanceHistoryChart chart = new BalanceHistoryChart();
    private final Label chartHint = InvestmentUi.label("");
    private final Label statusLabel = new Label("");
    private final Button reloadButton = new Button(InvestmentUi.tr("settings.reload"), this::reload);

    private @Nullable ItemID selected;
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
        chart.setTimescaleChangeListener(ms -> {
            windowMs = ms;
            recenter = true;
            loadHistory();
        });
        legendLong.setTextColor(LONG_COLOR);
        legendShort.setTextColor(SHORT_COLOR);
        legendCombined.setTextColor(InvestmentUi.TOTAL_COLOR);
        chartHint.setTextColor(InvestmentUi.TEXT_DIM);
        for (GuiElement e : new GuiElement[]{titleLabel, closeButton, search, grid, icon, name, legendLong, legendShort,
                legendCombined, chart, chartHint, statusLabel, reloadButton})
            addElement(e);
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
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.INVESTMENT_OPEN_INTEREST_REQUEST,
                new InvestmentOpenInterestRequest.InputData(id, from, now)).whenComplete((out, err) -> Minecraft.getInstance().execute(() -> {
            if (request != historyRequest) return;
            if (err != null || out == null || !out.success())
            {
                setStatus(out != null && !out.message().isEmpty() ? out.message() : InvestmentUi.tr("settings.no_response"), STATUS_ERROR);
                return;
            }
            showHistory(id, out.points(), from, now);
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
        legendLong.setEnabled(r != null);
        legendShort.setEnabled(r != null);
        legendCombined.setEnabled(r != null);
        chart.setEnabled(r != null);
        if (r == null)
        {
            name.setText(InvestmentUi.tr("stats.select"));
            chartHint.setText("");
            return;
        }
        icon.setItemStack(selected.getStack());
        name.setText(selected.getStack().getHoverName().getString());
        long net = r.openLong() - r.openShort();
        statValues[0].setText(InvestmentUi.amount(r.openLong()));
        statValues[1].setText(InvestmentUi.amount(r.openShort()));
        statValues[2].setText((net > 0 ? "+" : "") + InvestmentUi.amount(net));
        statValues[3].setText(String.valueOf(r.accountsWithPosition()));
        statValues[4].setText(InvestmentUi.signedMoney(r.realizedProfit()));
        statValues[5].setText(InvestmentUi.money(r.shortfall()));
        statValues[6].setText(InvestmentUi.signedMoney(r.virtualBankResult()));
        statValues[6].setTextColor(r.virtualBankResult() < 0 ? InvestmentUi.TEXT_WARN : r.virtualBankResult() > 0 ? InvestmentUi.TEXT_GOOD : 0xFFFFFFFF);
    }

    /** Fills the chart: long, short and combined, each ending at the live value (the market's row). */
    private void showHistory(ItemID id, List<OpenInterestPoint> points, long from, long now)
    {
        if (!id.equals(selected)) return;
        double scale = MoneyFormat.SCALE;
        BalanceHistoryChart.LineSeries lng = new BalanceHistoryChart.LineSeries(InvestmentUi.tr("stats.legend.long"), LONG_COLOR);
        BalanceHistoryChart.LineSeries sht = new BalanceHistoryChart.LineSeries(InvestmentUi.tr("stats.legend.short"), SHORT_COLOR);
        BalanceHistoryChart.LineSeries both = new BalanceHistoryChart.LineSeries(InvestmentUi.tr("stats.legend.combined"), InvestmentUi.TOTAL_COLOR);
        for (OpenInterestPoint p : points) add(lng, sht, both, p.time(), p.openLong(), p.openShort(), scale);
        MarketRow r = rows.get(id);
        if (r != null) add(lng, sht, both, now, r.openLong(), r.openShort(), scale);
        chart.clearSeries();
        chart.addSeries(both);
        chart.addSeries(lng);
        chart.addSeries(sht);
        chart.setPinnedSeries(both);
        chartHint.setText(points.isEmpty() ? InvestmentUi.tr("stats.no_history") : "");
        if (recenter)
        {
            recenter = false;
            if (windowMs < 0) chart.autoCenterView();
            else chart.autoCenterViewWithinRange(from, now);
        }
    }

    private static void add(BalanceHistoryChart.LineSeries lng, BalanceHistoryChart.LineSeries sht,
                            BalanceHistoryChart.LineSeries both, long time, long l, long s, double scale)
    {
        lng.points.add(new BalanceHistoryChart.DataPoint(time, l / scale));
        sht.points.add(new BalanceHistoryChart.DataPoint(time, s / scale));
        both.points.add(new BalanceHistoryChart.DataPoint(time, (l + s) / scale));
    }

    /** One icon of the market grid. */
    private final class MarketButton extends MarketItemButton
    {
        MarketButton(ItemID id)
        {
            super(id.getStack(), id, InvestmentMarketStatsScreen.this::select, null);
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
        int leftW = Math.max(120, w * 28 / 100);
        search.setBounds(p, y, leftW, 14);
        grid.setBounds(p, search.getBottom() + 2, leftW, Math.max(0, bottomY - s - search.getBottom() - 2));
        int cw = grid.getContainerWidth();
        if (cw > 0) gridLayout.columns = Math.max(1, cw / ItemView.DEFAULT_WIDTH);

        int x = p + leftW + s, rw = w - leftW - s;
        icon.setBounds(x, y, 16, 16);
        name.setBounds(x + 20, y, rw - 20, 16);
        int sy = y + 20, half = rw / 2;
        for (int i = 0; i < KEYS.length; i++)
        {
            int col = i < 4 ? 0 : 1, row = i < 4 ? i : i - 4;
            int cx = x + col * half;
            statKeys[i].setBounds(cx, sy + row * ROW, half * 6 / 10, 10);
            statValues[i].setBounds(cx + half * 6 / 10, sy + row * ROW, half * 4 / 10 - 4, 10);
        }
        int ly = sy + 4 * ROW + 4;
        int lw = Math.min(70, rw / 4);
        legendLong.setBounds(x, ly, lw, 10);
        legendShort.setBounds(x + lw, ly, lw, 10);
        legendCombined.setBounds(x + 2 * lw, ly, lw + 20, 10);
        chartHint.setBounds(x + 3 * lw + 24, ly, Math.max(0, rw - 3 * lw - 24), 10);
        chart.setBounds(x, ly + 12, rw, Math.max(40, bottomY - s - ly - 12));

        int buttonW = Math.max(60, w / 8);
        reloadButton.setBounds(getWidth() - p - buttonW, bottomY, buttonW, 20);
        statusLabel.setBounds(p, bottomY, reloadButton.getLeft() - s - p, 20);
    }

    // ── GUI tests ────────────────────────────────────────────────────────────

    /** @return the market the screen shows, or null */
    public @Nullable ItemID getSelected() { return selected; }
    /** @return the chart (GUI tests) */
    public BalanceHistoryChart getChart() { return chart; }
}
