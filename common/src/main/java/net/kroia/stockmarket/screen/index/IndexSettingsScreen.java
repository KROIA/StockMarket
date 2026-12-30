package net.kroia.stockmarket.screen.index;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.stockmarket.screen.uiElements.ApplyButton;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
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
    private boolean applyEnabled;
    private final ApplyButton apply = IndexClient.tipText(new ApplyButton(IndexClient.tr("settings.apply"), () -> onApply(() -> {})),
            () -> IndexClient.tr(applyEnabled ? "settings.apply.tooltip" : "settings.apply.unchanged"));
    private final Button help = IndexClient.tip(new Button("?", () -> IndexClient.openWiki("index-settings")), "help.tooltip");
    private final CloseButton closeButton = new CloseButton(this::onClose);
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
        banner.setTextColor(GuiColors.ERROR_TEXT);
        legNote.setTextColor(GuiColors.WARNING_TEXT);
        IndexClient.tipText(legNote, () -> legNote.getText().isEmpty() ? "" : IndexClient.tr("settings.leg_closes.tooltip"));
        nameBox.setMaxChars(IndexDefinition.MAX_NAME);
        nameBox.setOnTextChanged(t -> refreshButtons());
        setApplyEnabled(false); // nothing to save until the index is loaded
        maintenance.setOnStateChanged(on -> { if (!loading) setFlag(IndexAdminRequest.Kind.SET_MAINTENANCE, on); });
        allowed.setOnStateChanged(on -> { if (!loading) setFlag(IndexAdminRequest.Kind.SET_ALLOWED, on); });
        for (var e : List.of(title, chart, depth, oiLabel, oiValue, composition, maintenance, allowed, nameLabel, nameBox, iconLabel, iconView, changeIcon,
                leverageLabel, leverageValue, hoursLabel, hoursValue, createdLabel, createdValue, legNote, banner, apply, help, closeButton, ticker))
            addElement(e);
        for (Label l : List.of(oiLabel, nameLabel, iconLabel, leverageLabel, hoursLabel, createdLabel)) l.setAlignment(Label.Alignment.RIGHT);
        reload();
    }

    private boolean closed;

    /** Loads the index list and fills the screen. */
    private void reload() {
        reload(false);
    }

    /** @param keepEdits true keeps a typed but unsaved name and icon (SM-550: the switches act beside them) */
    private void reload(boolean keepEdits) {
        IndexClient.onMain(IndexClient.list(ItemID.INVALID_ID), list -> {
            if (closed) return; // SM-550: a late answer must not subscribe again
            if (list == null) { banner.setText(IndexClient.tr("no_answer")); return; }
            allIndices = list;
            String name = keepEdits && info != null && !nameBox.getText().trim().equals(info.def().name) ? nameBox.getText() : null;
            String icon = keepEdits && info != null && !iconText.equals(info.def().icon) ? iconText : null;
            info = null;
            for (IndexTrading.Info i : list) if (i.def().id == indexId) info = i;
            if (info == null) { onClose(); return; } // retired meanwhile
            fill();
            if (name != null) nameBox.setText(name);
            if (icon != null) { iconText = icon; iconView.setItemStack(IndexIcons.stackFor(icon)); }
            refreshButtons();
        });
    }

    private void fill() {
        IndexDefinition d = info.def();
        loading = true;
        maintenance.setChecked(d.maintenance);
        allowed.setChecked(d.allowed);
        loading = false;
        title.setText(IndexClient.tr("settings.title_of", d.name, d.id));
        nameBox.setText(d.name);
        iconText = d.icon;
        iconView.setItemStack(IndexIcons.stackFor(iconText));
        StringBuilder lev = new StringBuilder();
        for (int l : d.leverages) lev.append(lev.length() == 0 ? "" : ", ").append(l).append('x');
        leverageValue.setText(lev.toString());
        createdValue.setText(IndexClient.tr("settings.created_value",
                new SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(new Date(d.createdMs)), d.id));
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
            ItemStack stack = ClientMarketManager.marketStack(leg.item());
            String name = stack.isEmpty() ? leg.item().getName() : stack.getHoverName().getString();
            parts.add(new CompositionView.Part(stack, name, leg.quantity(), m == null ? Double.NaN : m.getCurrentMarketRealPrice(), false));
        }
        composition.setParts(parts);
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
        nameBox.setTextColor(problem == null ? 0xFFFFFFFF : GuiColors.ERROR_TEXT);
        setApplyEnabled(isUnsaved() && problem == null);
        apply.setUnsaved(isUnsaved());
        if (problem != null) banner.setText(problem);
        else if (banner.getText().equals(IndexClient.tr("problem.name_taken"))) banner.setText("");
    }

    /** @return true while the name or icon differs from the server's (SM-550) */
    private boolean isUnsaved() {
        return info != null && (!nameBox.getText().trim().equals(info.def().name) || !iconText.equals(info.def().icon));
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
            reload(true);
        });
    }

    private void onChangeIcon() {
        IndexIconEditor.open(this, iconText, text -> { iconText = text; iconView.setItemStack(IndexIcons.stackFor(text)); refreshButtons(); });
    }

    private void setApplyEnabled(boolean enabled) {
        applyEnabled = enabled;
        apply.setClickable(enabled);
        apply.setInteractive(enabled); // SM-550: greyed, with the reason
    }

    /** @param onSaved run after the server stored name and icon; a refusal only shows its message */
    private void onApply(Runnable onSaved) {
        setApplyEnabled(false);
        IndexClient.onMain(IndexClient.admin(new IndexAdminRequest.InputData(IndexAdminRequest.Kind.EDIT, indexId, nameBox.getText().trim(),
                iconText, List.of(), List.of(), false)), out -> {
            if (out != null && out.success()) { banner.setText(""); reload(); onSaved.run(); }
            else { banner.setText(out == null ? IndexClient.tr("no_answer") : IndexClient.problemText(out.problem())); refreshButtons(); }
        });
    }

    @Override
    public void onClose() {
        if (!isUnsaved()) {
            leave();
            return;
        }
        QuestionScreen question = QuestionScreen.unsavedChanges(this, this::leave,
                () -> onApply(() -> { if (ClientCompat.screen() == this) leave(); }));
        String problem = nameProblem(nameBox.getText().trim());
        if (problem != null) question.disableAction(problem);
        ClientCompat.setScreen(question);
    }

    /** Closes without asking. */
    private void leave() {
        closed = true;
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
        title.setBounds(P, P, w - 2 * (EH + S), EH);
        help.setBounds(P + w - 2 * EH - S, P, EH, EH);
        closeButton.setBounds(P + w - EH, P, EH, EH);
        int top = title.getBottom() + S;
        int upperH = Math.max(200, (h - EH - S) * 55 / 100);
        chart.setBounds(P, top, chartW, upperH);
        depth.setBounds(chart.getRight(), top, depthW, upperH);
        int rx = depth.getRight() + S, rw = right;
        int y = top, lw = rw / 3;
        for (Label l : List.of(oiLabel, nameLabel, iconLabel, leverageLabel, hoursLabel, createdLabel))
            lw = Math.max(lw, Math.min(rw / 2, l.getTextWidth(l.getText()) + 2 * l.getPadding() + S));
        int fx = rx + lw + S, fw = rw - lw - S;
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
        composition.setBounds(P, lowTop, w, P + h - lowTop); // SM-481: plain panel, its own list scrolls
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
