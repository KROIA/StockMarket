package net.kroia.stockmarket.screen.index;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.networking.request.IndexAdminRequest;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.screen.investment.IndexPriceProvider;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.screen.widgets.OrderbookVolumeHistogram;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * SM-465 (frame 2, I26): market settings of an index. Only the name and the icon are editable (Apply); the two own
 * switches (maintenance, investment allowed) apply at once; the composition (pie chart and table with share column),
 * leverage list, trading hours and creation data are read only. The legs and leverage list are fixed once created, to
 * change them an admin creates a new index and deletes this one.
 * <p>
 * Layout as the market settings of an item (SM-470): chart and depth on the left, the settings column on the right,
 * the composition across the full width below.
 */
public class IndexSettingsScreen extends StockMarketGuiScreen {
    private static final int P = StockMarketGuiElement.padding, S = StockMarketGuiElement.spacing, EH = StockMarketGuiElement.defaultElementHeight;

    private final int indexId;
    private IndexTrading.Info info;
    private List<IndexTrading.Info> allIndices = List.of();
    private String iconText;
    private boolean loading;

    private final Label title = new Label("");
    private final CompositionView composition = new CompositionView();
    private final VerticalListView compositionScroll = new VerticalListView();
    private final CheckBox maintenance = IndexClient.tip(new CheckBox(IndexClient.tr("settings.maintenance")), "settings.maintenance.tooltip");
    private final CheckBox allowed = IndexClient.tip(new CheckBox(IndexClient.tr("settings.allowed")), "settings.allowed.tooltip");
    private final Label nameLabel = IndexClient.tip(new Label(IndexClient.tr("settings.name")), "settings.name.tooltip");
    private final TextBox nameBox = IndexClient.tip(new TextBox(), "settings.name.tooltip");
    private final Label iconLabel = IndexClient.tip(new Label(IndexClient.tr("settings.icon")), "settings.icon.tooltip");
    private final ItemView iconView = new ItemView();
    private final Button changeIcon = IndexClient.tip(new Button(IndexClient.tr("settings.change_icon"), this::onChangeIcon), "settings.icon.tooltip");
    private final Label leverageLabel = IndexClient.tip(new Label(IndexClient.tr("settings.leverages")), "settings.leverages.tooltip");
    private final Label leverageValue = new Label("");
    private final Label hoursLabel = IndexClient.tip(new Label(IndexClient.tr("settings.hours")), "settings.hours.tooltip");
    private final Label hoursValue = new Label("");
    private final Label oiLabel = IndexClient.tip(new Label(IndexClient.tr("settings.oi")), "settings.oi.tooltip");
    private final Label oiValue = new Label("");
    private final CandlestickChart chart = new CandlestickChart();
    private final OrderbookVolumeHistogram depth = new OrderbookVolumeHistogram(chart);
    private @org.jetbrains.annotations.Nullable IndexPriceProvider chartProvider;
    private final Label createdLabel = IndexClient.tip(new Label(IndexClient.tr("settings.created")), "settings.created.tooltip");
    private final Label createdValue = new Label("");
    private final Label legNote = new Label("");
    private final Label banner = new Label("");
    private final Button apply = IndexClient.tip(new Button(IndexClient.tr("settings.apply"), this::onApply), "settings.apply.tooltip");
    private final Button help = IndexClient.tip(new Button("?", () -> IndexClient.openWiki("index-settings")), "help.tooltip");
    private final Ticker ticker = new Ticker();
    private final List<ClientMarket> subscribed = new ArrayList<>();

    /**
     * Opens the settings of an index.
     *
     * @param parent  the screen to return to
     * @param indexId the index's number
     */
    public IndexSettingsScreen(StockMarketGuiScreen parent, int indexId) {
        super(Component.literal(IndexClient.tr("settings.title")), parent);
        this.indexId = indexId;
        title.setAlignment(Label.Alignment.CENTER);
        banner.setTextColor(0xFFFF6060);
        legNote.setTextColor(0xFFE8901C);
        nameBox.setMaxChars(IndexDefinition.MAX_NAME);
        nameBox.setOnTextChanged(t -> refreshButtons());
        maintenance.setOnStateChanged(on -> { if (!loading) setFlag(IndexAdminRequest.Kind.SET_MAINTENANCE, on); });
        allowed.setOnStateChanged(on -> { if (!loading) setFlag(IndexAdminRequest.Kind.SET_ALLOWED, on); });
        LayoutVertical lv = new LayoutVertical();
        lv.stretchX = true;
        lv.stretchY = false;
        compositionScroll.setLayout(lv);
        compositionScroll.addChild(composition);
        for (var e : List.of(title, chart, depth, oiLabel, oiValue, compositionScroll, maintenance, allowed, nameLabel, nameBox, iconLabel, iconView, changeIcon,
                leverageLabel, leverageValue, hoursLabel, hoursValue, createdLabel, createdValue, legNote, banner, apply, help, ticker))
            addElement(e);
        for (Label l : List.of(oiLabel, nameLabel, iconLabel, leverageLabel, hoursLabel, createdLabel)) l.setAlignment(Label.Alignment.RIGHT);
        reload();
    }

    /** Loads the index list and fills the screen. */
    private void reload() {
        IndexClient.onMain(IndexClient.list(ItemID.INVALID_ID), list -> {
            if (list == null) { banner.setText(IndexClient.tr("no_answer")); return; }
            allIndices = list;
            info = null;
            for (IndexTrading.Info i : list) if (i.def().id == indexId) info = i;
            if (info == null) { onClose(); return; } // retired meanwhile
            fill();
        });
    }

    private void fill() {
        IndexDefinition d = info.def();
        loading = true;
        maintenance.setChecked(d.maintenance);
        allowed.setChecked(d.allowed);
        loading = false;
        title.setText(IndexClient.tr("settings.title_of", d.name));
        nameBox.setText(d.name);
        iconText = d.icon;
        iconView.setItemStack(IndexIcons.stackFor(iconText));
        StringBuilder lev = new StringBuilder();
        for (int l : d.leverages) lev.append(lev.length() == 0 ? "" : ", ").append(l).append('x');
        leverageValue.setText(lev.toString());
        createdValue.setText(new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(d.createdMs)) + "  -  ID " + d.id);
        boolean legClosed = info.state() != IndexTrading.State.OPEN && !d.maintenance && d.allowed;
        legNote.setText(legClosed ? IndexClient.tr("settings.leg_closes") : "");
        for (ClientMarket m : subscribed) m.unsubscribeFromMarketPriceUpdate();
        subscribed.clear();
        for (IndexDefinition.Leg leg : d.legs()) {
            ClientMarket m = getMarket(leg.item());
            if (m != null && m.subscribeToMarketPriceUpdate()) subscribed.add(m);
        }
        if (chartProvider == null) chartProvider = IndexChart.show(chart, depth, d);
        IndexClient.onMain(IndexClient.stats(indexId), list -> {
            if (list == null || list.isEmpty()) return;
            var st = list.get(0);
            oiValue.setText(getBankManager().convertToRealAmount(st.longUnits()) + " / " + getBankManager().convertToRealAmount(st.shortUnits()) + " " + IndexClient.tr("settings.oi_units"));
        });
        refreshComposition();
        loadHours();
        refreshButtons();
    }

    private void refreshComposition() {
        if (info == null) return;
        List<CompositionView.Part> parts = new ArrayList<>();
        for (IndexDefinition.Leg leg : info.def().legs()) {
            ClientMarket m = getMarket(leg.item());
            ItemStack stack = leg.item().getStack();
            String name = stack.isEmpty() ? leg.item().getName() : stack.getHoverName().getString();
            parts.add(new CompositionView.Part(stack, name, leg.quantity(), m == null ? Double.NaN : m.getCurrentMarketRealPrice(), false));
        }
        int before = composition.getHeight();
        composition.setParts(parts);
        if (before != composition.getHeight())
            compositionScroll.setBounds(compositionScroll.getLeft(), compositionScroll.getTop(), compositionScroll.getWidth(), compositionScroll.getHeight());
    }

    /** Computes the common trading hours of the legs from their market settings. */
    private void loadHours() {
        List<int[]> windows = new ArrayList<>();
        List<java.util.concurrent.CompletableFuture<MarketSettings>> futures = new ArrayList<>();
        for (IndexDefinition.Leg leg : info.def().legs()) {
            ClientMarket m = getMarket(leg.item());
            if (m != null) futures.add(m.getSettings());
        }
        hoursValue.setText("...");
        java.util.concurrent.CompletableFuture.allOf(futures.toArray(new java.util.concurrent.CompletableFuture[0])).whenComplete((v, e) ->
                Minecraft.getInstance().execute(() -> {
                    if (e != null) { hoursValue.setText("-"); return; }
                    for (var f : futures) { MarketSettings s = f.join(); windows.add(new int[]{s.tradingOpenMinute, s.tradingCloseMinute}); }
                    hoursValue.setText(IndexHours.describe(windows));
                }));
    }

    private void refreshButtons() {
        if (info == null) return;
        String name = nameBox.getText().trim();
        String problem = nameProblem(name);
        nameBox.setTextColor(problem == null ? 0xFFFFFFFF : 0xFFFF6060);
        boolean changed = !name.equals(info.def().name) || !iconText.equals(info.def().icon);
        apply.setClickable(changed && problem == null);
        if (problem != null) banner.setText(problem);
        else if (banner.getText().equals(IndexClient.tr("problem.name_taken"))) banner.setText("");
    }

    private String nameProblem(String name) {
        if (name.isEmpty()) return IndexClient.problemText(IndexDefinition.Problem.NAME_EMPTY);
        for (IndexTrading.Info i : allIndices)
            if (i.def().id != indexId && IndexDefinition.sameName(i.def().name, name)) return IndexClient.problemText(IndexDefinition.Problem.NAME_TAKEN);
        return null;
    }

    private void setFlag(IndexAdminRequest.Kind kind, boolean on) {
        IndexClient.onMain(IndexClient.admin(IndexClient.flag(kind, indexId, on)), out -> {
            banner.setText(out != null && out.success() ? "" : out == null ? IndexClient.tr("no_answer") : IndexClient.problemText(out.problem()) + " " + out.message());
            reload();
        });
    }

    private void onChangeIcon() {
        IndexIconEditor.open(this, iconText, text -> { iconText = text; iconView.setItemStack(IndexIcons.stackFor(text)); refreshButtons(); });
    }

    private void onApply() {
        apply.setClickable(false);
        IndexClient.onMain(IndexClient.admin(new IndexAdminRequest.InputData(IndexAdminRequest.Kind.EDIT, indexId, nameBox.getText().trim(),
                iconText, List.of(), List.of(), false)), out -> {
            if (out != null && out.success()) { banner.setText(""); reload(); }
            else { banner.setText(out == null ? IndexClient.tr("no_answer") : IndexClient.problemText(out.problem())); refreshButtons(); }
        });
    }

    @Override
    public void onClose() {
        IndexChart.hide(chart, depth, chartProvider);
        chartProvider = null;
        for (ClientMarket m : subscribed) m.unsubscribeFromMarketPriceUpdate();
        subscribed.clear();
        super.onClose();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int w = getWidth() - 2 * P, h = getHeight() - 2 * P;
        int right = w * 3 / 8, depthW = w / 10, chartW = w - right - depthW - S;
        title.setBounds(P, P, w - EH - S, EH);
        help.setBounds(P + w - EH, P, EH, EH);
        int top = title.getBottom() + S;
        int upperH = Math.max(200, (h - EH - S) * 55 / 100);
        chart.setBounds(P, top, chartW, upperH);
        depth.setBounds(chart.getRight(), top, depthW, upperH);
        int rx = depth.getRight() + S, rw = right;
        int y = top, lw = rw / 3, fx = rx + lw + S, fw = rw - lw - S;
        maintenance.setBounds(rx, y, rw, EH);
        allowed.setBounds(rx, y += EH + S, rw, EH);
        nameLabel.setBounds(rx, y += EH + S, lw, EH);
        nameBox.setBounds(fx, y, fw, EH);
        iconLabel.setBounds(rx, y += EH + S, lw, EH);
        iconView.setBounds(fx, y, ItemView.DEFAULT_WIDTH, ItemView.DEFAULT_WIDTH);
        changeIcon.setBounds(fx + ItemView.DEFAULT_WIDTH + S, y, fw - ItemView.DEFAULT_WIDTH - S, EH);
        leverageLabel.setBounds(rx, y += EH + S, lw, EH);
        leverageValue.setBounds(fx, y, fw, EH);
        hoursLabel.setBounds(rx, y += EH + S, lw, EH);
        hoursValue.setBounds(fx, y, fw, EH);
        oiLabel.setBounds(rx, y += EH + S, lw, EH);
        oiValue.setBounds(fx, y, fw, EH);
        createdLabel.setBounds(rx, y += EH + S, lw, EH);
        createdValue.setBounds(fx, y, fw, EH);
        legNote.setBounds(rx, y += EH + S, rw, EH);
        banner.setBounds(rx, y += EH, rw, EH);
        apply.setBounds(rx, top + upperH - EH, rw, EH);
        int lowTop = top + upperH + S;
        compositionScroll.setBounds(P, lowTop, w, P + h - lowTop);
        composition.setWidth(compositionScroll.getContainerWidth());
        // SM-481: viewport height = list height - 2 border px - 2 layout paddings (getContainerHeight() is the CONTENT height, feeding it back would grow every pass)
        composition.setMinHeight(Math.max(0, compositionScroll.getHeight() - 2 - 2 * compositionScroll.getLayout().padding));
        ticker.setBounds(0, 0, 1, 1);
    }

    /** Invisible element whose render hook refreshes the composition prices about once a second. */
    private final class Ticker extends StockMarketGuiElement {
        private long last;
        @Override
        protected void render() {
            long now = System.currentTimeMillis();
            if (now - last > 1000) { last = now; refreshComposition(); }
        }
        @Override
        protected void layoutChanged() {}
    }
}
