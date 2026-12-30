package net.kroia.stockmarket.screen.investment;

import net.kroia.stockmarket.screen.uiElements.WrappedText;
import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.client.company.ShareVisualHelpers;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest.Global;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest.MarketOverride;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest.MarketRow;
import net.kroia.stockmarket.screen.PluginManagementScreen;
import net.kroia.stockmarket.screen.uiElements.ApplyButton;
import net.kroia.stockmarket.screen.uiElements.MarketItemButton;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SM-442: the admin screen of the investment feature (design section 9, mockup frame 7), opened from the Investment
 * group of the mod settings screen.
 * <ul>
 *   <li>Global defaults on top: leverage list, margin call, liquidation, max open interest factor.</li>
 *   <li>Market grid with search on the left (an orange corner marks markets with values of their own, markets that
 *       cannot be used are greyed out and cannot be selected).</li>
 *   <li>The selected market on the right: every value with a "Use default" check box, read-only open interest and
 *       virtual bank result, a pointer to the plugin management for the cascade depth.</li>
 *   <li>One save button for both parts, orange while something is unsaved.</li>
 * </ul>
 * One {@link InvestmentSettingsRequest} loads and saves everything. The screen never changes the on/off switch (that
 * belongs to the mod settings screen, which warns before closing every account); it sends back the value it loaded.
 * Only markets whose values differ from the loaded ones are sent, because each sent market has its overrides replaced
 * completely.
 */
public class InvestmentSettingsScreen extends StockMarketGuiScreen
{
    private static final int H = 16;
    private static final int STATUS_OK = GuiColors.SUCCESS_TEXT, STATUS_ERROR = GuiColors.ERROR_TEXT, STATUS_NEUTRAL = 0xFFC0C0C0;
    private static final int HEADING = GuiColors.GROUP_HEADING;
    private static final float HINT = 0.75f;

    // ── top ──────────────────────────────────────────────────────────────────
    private final Label titleLabel = new Label(InvestmentUi.tr("settings.title"));
    private final CloseButton closeButton = new CloseButton(this::onClose);
    private final Label globalHeading = heading(InvestmentUi.tr("settings.global"));
    private final GlobalRow leverageRow = new GlobalRow("settings.leverage_list", "settings.leverage_list.hint", "set_leverage_list", null);
    private final GlobalRow marginRow = new GlobalRow("settings.margin_call", "settings.margin_call.hint", "set_margin_call",
            TextBox.createRegex_onlyNumerical(true, false, 3, 2));
    private final GlobalRow liquidationRow = new GlobalRow("settings.liquidation", "settings.liquidation.hint", "set_liquidation",
            TextBox.createRegex_onlyNumerical(true, false, 3, 2));
    private final GlobalRow factorRow = new GlobalRow("settings.max_oi_factor", "settings.max_oi_factor.hint", "set_max_oi_factor",
            TextBox.createRegex_onlyNumerical(true, false, 12, 0));

    // ── markets ──────────────────────────────────────────────────────────────
    private final Label marketsHeading = heading(InvestmentUi.tr("settings.markets"));
    private final TextBox search = new TextBox();
    private final VerticalListView grid = new VerticalListView();
    private final LayoutGrid gridLayout = new LayoutGrid(0, 0, false, false, 0, 1, GuiElement.Alignment.TOP);
    private final WrappedText legendOwn = new WrappedText(InvestmentUi.tr("settings.legend.own"));
    private final WrappedText legendOff = new WrappedText(InvestmentUi.tr("settings.legend.off"));
    private final List<MarketButton> buttons = new ArrayList<>();
    private final Detail detail = new Detail();

    // ── bottom ───────────────────────────────────────────────────────────────
    private final Label statusLabel = new Label("");
    private final Button reloadButton = new Button(InvestmentUi.tr("settings.reload"), this::reload);
    /** SM-450: opens the market statistics (open interest and its history). */
    private final Button statsButton = InvestmentUi.tip(new Button(InvestmentUi.tr("stats.open"),
            () -> InvestmentMarketStatsScreen.open(this)), "stats_open");
    private final ApplyButton saveButton = new ApplyButton(InvestmentUi.tr("settings.save"), () -> save(false));

    // ── data ─────────────────────────────────────────────────────────────────
    /** The last answer of the server (null until loaded). */
    private @Nullable InvestmentSettingsRequest.OutputData loaded;
    /** The rows of the last answer, in the display order of the grid. */
    private final Map<ItemID, MarketRow> rows = new LinkedHashMap<>();
    /** The values of every market as the editors hold them; starts as the loaded overrides. */
    private final Map<ItemID, MarketOverride> drafts = new LinkedHashMap<>();
    private @Nullable ItemID selected;
    /** A save is on its way; the buttons wait for the answer. */
    private boolean busy;

    /**
     * Creates the screen and loads the settings from the master.
     *
     * @param parent the screen to return to (the mod settings screen); may be null
     */
    public InvestmentSettingsScreen(@Nullable StockMarketGuiScreen parent)
    {
        super(net.minecraft.network.chat.Component.translatable(InvestmentUi.KEY + "settings.title"), parent);
        titleLabel.setAlignment(Label.Alignment.LEFT);
        statusLabel.setAlignment(Label.Alignment.LEFT);
        search.setMaxChars(40);
        search.setTextFontScale(0.8f);
        search.setOnTextChanged(t -> applyFilter());
        InvestmentUi.tip(search, "search");
        grid.setLayout(gridLayout);
        legendOwn.setTextColor(InvestmentUi.TEXT_DIM);
        legendOff.setTextColor(InvestmentUi.TEXT_DIM);
        legendOwn.setTextFontScale(HINT);
        legendOff.setTextFontScale(HINT);
        saveUsable(false);
        for (GuiElement e : new GuiElement[]{titleLabel, closeButton, globalHeading, leverageRow, marginRow, liquidationRow,
                factorRow, marketsHeading, search, grid, legendOwn, legendOff, detail, statusLabel, reloadButton, statsButton, saveButton})
            addElement(e);
        detail.setEnabled(false);
        setStatus(InvestmentUi.tr("settings.loading"), STATUS_NEUTRAL);
        load();
    }

    /** Opens the screen over {@code parent}. */
    public static void open(StockMarketGuiScreen parent)
    {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentSettingsScreen(parent));
    }

    private static Label heading(String text)
    {
        Label l = new Label(text);
        l.setAlignment(Label.Alignment.LEFT);
        l.setTextColor(HEADING);
        return l;
    }

    // ── server ───────────────────────────────────────────────────────────────

    /** Fetches the settings (GET) and refills every editor. Unsaved edits are dropped. */
    private void load()
    {
        saveUsable(false);
        setStatus(InvestmentUi.tr("settings.loading"), STATUS_NEUTRAL);
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.INVESTMENT_SETTINGS_REQUEST,
                InvestmentSettingsRequest.InputData.get()).whenComplete((out, err) -> Minecraft.getInstance().execute(() -> {
            if (err != null || out == null || !out.success())
            {
                setStatus(out != null && !out.message().isEmpty() ? out.message() : InvestmentUi.tr("settings.no_response"), STATUS_ERROR);
                return;
            }
            accept(out);
            setStatus(InvestmentUi.tr("settings.loaded"), STATUS_OK);
        }));
    }

    /** SM-550: "Reload" asks before it drops edits. */
    private void reload()
    {
        detail.sync();
        if (!hasUnsavedChanges()) load();
        else net.kroia.modutilities.gui.client.ClientCompat.setScreen(QuestionScreen.unsavedChanges(this, this::load, () -> save(false)));
    }

    /** SM-550: X, Esc and the close key ask while something is unsaved. */
    @Override
    public void onClose()
    {
        detail.sync();
        if (!hasUnsavedChanges()) leave();
        else net.kroia.modutilities.gui.client.ClientCompat.setScreen(QuestionScreen.unsavedChanges(this, this::leave, () -> save(true)));
    }

    private void leave()
    {
        super.onClose();
    }

    /** Takes a server answer as the new baseline and shows it. */
    private void accept(InvestmentSettingsRequest.OutputData out)
    {
        loaded = out;
        rows.clear();
        drafts.clear();
        List<MarketRow> sorted = new ArrayList<>(out.markets());
        sorted.sort((a, b) -> StockMarketGuiElement.MARKET_TYPE_COMPARATOR.compare(a.override().itemID(), b.override().itemID()));
        for (MarketRow r : sorted)
        {
            rows.put(r.override().itemID(), r);
            drafts.put(r.override().itemID(), r.override());
        }
        Global g = out.global();
        leverageRow.box.setText(g.leverageList());
        marginRow.box.setText(number(g.marginCallPercent()));
        liquidationRow.box.setText(number(g.liquidationPercent()));
        factorRow.box.setText(g.maxOpenInterestFactor());
        if (selected != null && !rows.containsKey(selected)) selected = null;
        rebuildGrid();
        select(selected);
        saveUsable(!busy);
    }

    /** Validates and sends the global values and every changed market (SET). */
    /** @param closeAfter leave the screen once the master confirmed; a refused or failed save stays with its message */
    private void save(boolean closeAfter)
    {
        detail.sync(); // the drafts are polled once per tick: take what the editors hold right now
        String error = validate();
        if (error != null || loaded == null)
        {
            setStatus(error == null ? InvestmentUi.tr("settings.no_response") : error, STATUS_ERROR);
            return;
        }
        List<MarketOverride> changed = changedMarkets();
        Global g = new Global(loaded.global().enabled(), leverageRow.box.getText().trim(),
                (float) marginRow.box.getDouble(), (float) liquidationRow.box.getDouble(), factorRow.box.getLong());
        busy = true;
        saveUsable(false);
        setStatus(InvestmentUi.tr("settings.loading"), STATUS_NEUTRAL);
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.INVESTMENT_SETTINGS_REQUEST,
                new InvestmentSettingsRequest.InputData(true, g, changed)).whenComplete((out, err) -> Minecraft.getInstance().execute(() -> {
            busy = false;
            if (err != null || out == null)
            {
                saveUsable(true); // the master may have applied it; saving again gives the same result
                setStatus(InvestmentUi.tr("settings.outcome_unknown"), STATUS_ERROR);
                return;
            }
            accept(out);
            setStatus(out.success() ? InvestmentUi.tr("settings.saved") : out.message(), out.success() ? STATUS_OK : STATUS_ERROR);
            if (closeAfter && out.success() && net.kroia.modutilities.gui.client.ClientCompat.screen() == this) leave();
        }));
    }

    // ── editing state ────────────────────────────────────────────────────────

    /** @return the markets whose values differ from the loaded ones */
    private List<MarketOverride> changedMarkets()
    {
        List<MarketOverride> out = new ArrayList<>();
        for (Map.Entry<ItemID, MarketOverride> e : drafts.entrySet())
        {
            MarketRow r = rows.get(e.getKey());
            if (r != null && !r.override().equals(e.getValue())) out.add(e.getValue());
        }
        return out;
    }

    /** @return true if the global fields differ from the loaded values */
    private boolean globalChanged()
    {
        if (loaded == null) return false;
        Global g = loaded.global();
        return !leverageRow.box.getText().trim().equals(g.leverageList())
                || !marginRow.box.getText().equals(number(g.marginCallPercent()))
                || !liquidationRow.box.getText().equals(number(g.liquidationPercent()))
                || !factorRow.box.getText().equals(String.valueOf(g.maxOpenInterestFactor()));
    }

    /** @return true while something differs from what the master has */
    public boolean hasUnsavedChanges()
    {
        return globalChanged() || !changedMarkets().isEmpty();
    }

    /**
     * Checks the global fields and every changed market.
     *
     * @return the first problem as a translated text, or null if the values can be saved
     */
    private @Nullable String validate()
    {
        if (leverageError(leverageRow.box.getText()) != null)
            return InvestmentUi.tr("settings.err.leverage");
        double margin = parse(marginRow.box.getText()), liq = parse(liquidationRow.box.getText());
        if (Double.isNaN(liq) || liq < 10 || liq > 100) return InvestmentUi.tr("settings.err.liquidation");
        if (Double.isNaN(margin) || margin < 1 || margin >= liq) return InvestmentUi.tr("settings.err.margin_call", number((float) liq));
        if (factorRow.box.getText().isEmpty()) return InvestmentUi.tr("settings.err.factor");
        if (detail.error != null) return detail.error;
        return null;
    }

    /** @return null if the text is a valid leverage list (whole numbers 1 to 100, comma separated), else a marker */
    private static @Nullable String leverageError(String text)
    {
        if (text.trim().isEmpty()) return "empty";
        for (String part : text.split(",", -1))
        {
            try {
                int v = Integer.parseInt(part.trim());
                if (v < 1 || v > 100) return part;
            } catch (NumberFormatException e) {
                return part;
            }
        }
        return null;
    }

    private static double parse(String text)
    {
        try {
            return Double.parseDouble(text.trim());
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** A float as short text: {@code 75}, {@code 12.5}. */
    private static String number(float v)
    {
        return new BigDecimal(String.format(Locale.ROOT, "%.2f", v)).stripTrailingZeros().toPlainString();
    }

    // ── grid ─────────────────────────────────────────────────────────────────

    private void rebuildGrid()
    {
        buttons.clear();
        for (ItemID id : rows.keySet()) buttons.add(new MarketButton(id));
        applyFilter();
    }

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

    /** @return true if the market cannot be edited: a company share, or one the server cannot trade for another reason than its own switch */
    private boolean unavailable(ItemID id)
    {
        MarketRow r = rows.get(id);
        if (ShareVisualHelpers.isCompanyShare(id)) return true;
        return r != null && !r.tradable() && !Boolean.FALSE.equals(r.override().allowed());
    }

    /**
     * Shows a market in the detail panel (nothing for a market that is not available).
     *
     * @param id the market, or null to clear the panel
     */
    public void select(@Nullable ItemID id)
    {
        if (id != null && (!rows.containsKey(id) || unavailable(id))) id = null;
        selected = id;
        for (MarketButton b : buttons) b.setSelected(b.getMarketID().equals(id));
        detail.show(id);
    }

    /** One icon of the market grid: orange corner = own values, dimmed = not available. */
    private final class MarketButton extends MarketItemButton
    {
        MarketButton(ItemID id)
        {
            super(ClientMarketManager.marketStack(id), id, InvestmentSettingsScreen.this::select, null);
            setHoverTooltipSupplier(() -> getItemStack().getHoverName().getString()
                    + (unavailable(id) ? "\n" + InvestmentUi.tr("settings.tip.unavailable") : "")
                    + (hasOwnValues(id) ? "\n" + InvestmentUi.tr("settings.tip.own") : ""));
        }

        @Override
        protected void render()
        {
            super.render();
            ItemID id = getMarketID();
            var graphics = getGraphics();
            graphics.pushPose();
            graphics.translate(0, 0, 200);
            if (hasOwnValues(id))
                for (int k = 0; k < 5; k++) drawRect(0, k, 5 - k, 1, InvestmentChartOverlay.MARGIN_CALL);
            if (unavailable(id)) drawRect(0, 0, getWidth(), getHeight(), 0xA0202020);
            graphics.popPose();
        }
    }

    private boolean hasOwnValues(ItemID id)
    {
        MarketOverride o = drafts.get(id);
        return o != null && (o.allowed() != null || !o.leverages().isEmpty() || o.maxOpenInterest() != -1);
    }

    // ── detail panel ─────────────────────────────────────────────────────────

    /** The values of the selected market: three editable rows with "Use default", then read-only numbers. */
    private final class Detail extends StockMarketGuiElement
    {
        private final ItemView icon = new ItemView();
        private final Label name = new Label("");
        private final Label bookInfo = InvestmentUi.label("");
        private final Label colSetting = InvestmentUi.label(InvestmentUi.tr("settings.col.setting"));
        private final Label colUseDefault = InvestmentUi.label(InvestmentUi.tr("settings.use_default"));
        private final Label colValue = InvestmentUi.label(InvestmentUi.tr("settings.col.value"));

        private final Label allowedLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("settings.allowed")), "set_allowed");
        private final CheckBox allowedDefault = InvestmentUi.tip(new CheckBox(""), "set_use_default"); // the column header names it
        private final CheckBox allowedBox = InvestmentUi.tip(new CheckBox(""), "set_allowed");
        private final Label allowedHint = InvestmentUi.label("");

        private final Label leverageLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("settings.leverage_list")), "set_leverage_list");
        private final CheckBox leverageDefault = InvestmentUi.tip(new CheckBox(""), "set_use_default"); // the column header names it
        private final TextBox leverageBox = InvestmentUi.tip(new TextBox(), "set_leverage_list");
        private final Label leverageHint = InvestmentUi.label("");

        private final Label oiLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("settings.max_oi_items")), "set_max_oi_items");
        private final CheckBox oiDefault = InvestmentUi.tip(new CheckBox(""), "set_use_default"); // the column header names it
        private final TextBox oiBox = InvestmentUi.tip(new TextBox(), "set_max_oi_items");
        private final Label oiHint = InvestmentUi.label("");

        private final Label rightNow = heading(InvestmentUi.tr("settings.right_now"));
        private final Label[] statKeys = new Label[6];
        private final Label[] statValues = new Label[6];
        private final WrappedText pluginHint = new WrappedText(InvestmentUi.tr("settings.cascade_hint"));
        private final Button pluginButton = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("settings.plugin_button"),
                () -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new PluginManagementScreen(InvestmentSettingsScreen.this))), "set_plugin");

        /** The state of the three "Use default" boxes the editors were last synchronized with (change detection). */
        private final boolean[] lastDefault = {true, true, true};
        private @Nullable ItemID shown;
        /** First problem of the shown market's own values (translated), or null. */
        @Nullable String error;

        Detail()
        {
            setEnableBackground(true);
            name.setAlignment(Label.Alignment.LEFT);
            icon.setShowTooltip(true);
            bookInfo.setTextColor(InvestmentUi.TEXT_DIM);
            allowedHint.setTextColor(InvestmentUi.TEXT_DIM);
            leverageHint.setTextColor(InvestmentUi.TEXT_DIM);
            oiHint.setTextColor(InvestmentUi.TEXT_DIM);
            leverageBox.setMaxChars(40);
            oiBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 0));
            allowedDefault.setChecked(true);
            leverageDefault.setChecked(true);
            oiDefault.setChecked(true);
            String[] keys = {"settings.oi_long", "settings.oi_short", "settings.oi_net", "settings.accounts", "settings.bank_result", "settings.realized"};
            String[] tips = {"set_oi_long", "set_oi_short", "set_oi_net", "set_accounts", "set_bank_result", "set_realized"};
            for (int i = 0; i < statKeys.length; i++)
            {
                statKeys[i] = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr(keys[i])), tips[i]);
                statValues[i] = InvestmentUi.value();
                addChild(statKeys[i]);
                addChild(statValues[i]);
            }
            pluginHint.setTextColor(InvestmentUi.TEXT_DIM); pluginHint.setTextFontScale(InvestmentUi.FONT);
            for (Label l : new Label[]{allowedLabel, leverageLabel, oiLabel}) tableCell(l);
            for (GuiElement e : new GuiElement[]{icon, name, bookInfo, colSetting, colUseDefault, colValue,
                    allowedLabel, allowedDefault, allowedBox, allowedHint, leverageLabel, leverageDefault, leverageBox, leverageHint,
                    oiLabel, oiDefault, oiBox, oiHint, rightNow, pluginHint, pluginButton})
                addChild(e);
        }

        /** Fills the panel with a market's draft (or hides it for null). */
        void show(@Nullable ItemID id)
        {
            shown = id;
            setEnabled(id != null);
            error = null;
            if (id == null) return;
            MarketRow r = rows.get(id);
            MarketOverride o = drafts.get(id);
            icon.setItemStack(ClientMarketManager.marketStack(id));
            name.setText(ClientMarketManager.marketStack(id).getHoverName().getString());
            bookInfo.setText("");
            ClientMarket m = InvestmentSettingsScreen.this.getMarket(id);
            if (m != null)
                m.getSettings().thenAccept(s -> Minecraft.getInstance().execute(() -> {
                    if (s != null && id.equals(shown)) // SM-533: null = refused or removed market
                        bookInfo.setText(InvestmentUi.tr("settings.book_info",
                                InvestmentUi.tr(s.virtualOrderbookEnabled ? "settings.on" : "settings.off"),
                                s.maxOrderVolume <= 0 ? InvestmentUi.tr("settings.unlimited") : InvestmentUi.amount(s.maxOrderVolume * net.kroia.banksystem.util.MoneyFormat.SCALE)));
                }));
            allowedDefault.setChecked(o.allowed() == null);
            allowedBox.setChecked(o.allowed() == null || o.allowed());
            leverageDefault.setChecked(o.leverages().isEmpty());
            leverageBox.setText(o.leverages().isEmpty() ? globalLeverageText() : joinLeverages(o.leverages()));
            oiDefault.setChecked(o.maxOpenInterest() < 0);
            oiBox.setText(o.maxOpenInterest() < 0 ? r.defaultCap() : o.maxOpenInterest());
            lastDefault[0] = allowedDefault.isChecked();
            lastDefault[1] = leverageDefault.isChecked();
            lastDefault[2] = oiDefault.isChecked();
            refreshStatic(r);
            applyInteractivity();
        }

        private void refreshStatic(MarketRow r)
        {
            allowedHint.setText(InvestmentUi.tr("settings.default_value", InvestmentUi.tr("settings.on")));
            leverageHint.setText(InvestmentUi.tr("settings.default_value", globalLeverageText()));
            long factor = factorRow.box.getText().isEmpty() ? 0 : factorRow.box.getLong();
            oiHint.setText(InvestmentUi.tr("settings.default_value", r.defaultCap() == 0 ? InvestmentUi.tr("settings.unlimited")
                    : InvestmentUi.amount(r.defaultCap() * net.kroia.banksystem.util.MoneyFormat.SCALE) + " (" + factor + " x)"));
            statValues[0].setText(InvestmentUi.amount(r.openLong()));
            statValues[1].setText(InvestmentUi.amount(r.openShort()));
            long netOi = r.openLong() - r.openShort();
            statValues[2].setText((netOi > 0 ? "+" : "") + InvestmentUi.amount(netOi));
            statValues[3].setText(String.valueOf(r.accountsWithPosition()));
            long bankGain = InvestmentManager.bankGain(r.virtualBankResult());
            statValues[4].setText(InvestmentUi.signedMoney(bankGain));
            statValues[4].setTextColor(bankGain < 0 ? InvestmentUi.TEXT_WARN : bankGain > 0 ? InvestmentUi.TEXT_GOOD : 0xFFFFFFFF);
            statValues[5].setText(InvestmentUi.signedMoney(r.realizedProfit()));
        }

        private String globalLeverageText()
        {
            return loaded == null ? "" : loaded.global().leverageList();
        }

        private static String joinLeverages(List<Integer> l)
        {
            StringBuilder sb = new StringBuilder();
            for (int v : l) sb.append(sb.length() == 0 ? "" : ", ").append(v);
            return sb.toString();
        }

        /** Greys out the value editor of every row that uses its default. */
        private void applyInteractivity()
        {
            allowedBox.setInteractive(!allowedDefault.isChecked());
            leverageBox.setInteractive(!leverageDefault.isChecked());
            oiBox.setInteractive(!oiDefault.isChecked());
        }

        /**
         * Polls the editors: when a "Use default" box flips to checked the editor shows the default again; then the
         * values are written to the draft of the shown market.
         */
        void sync()
        {
            if (shown == null) return;
            MarketRow r = rows.get(shown);
            if (r == null) return;
            if (allowedDefault.isChecked() && !lastDefault[0]) allowedBox.setChecked(true);
            if (leverageDefault.isChecked() && !lastDefault[1]) leverageBox.setText(globalLeverageText());
            if (oiDefault.isChecked() && !lastDefault[2]) oiBox.setText(r.defaultCap());
            lastDefault[0] = allowedDefault.isChecked();
            lastDefault[1] = leverageDefault.isChecked();
            lastDefault[2] = oiDefault.isChecked();
            applyInteractivity();
            if (leverageDefault.isChecked() && !leverageBox.getText().equals(globalLeverageText()))
                leverageBox.setText(globalLeverageText());

            error = null;
            // the master keeps only "off" as a value of its own: an own "on" is the default
            Boolean allowed = allowedDefault.isChecked() || allowedBox.isChecked() ? null : Boolean.FALSE;
            List<Integer> leverages = List.of();
            if (!leverageDefault.isChecked())
            {
                String text = leverageBox.getText();
                if (leverageError(text) != null)
                {
                    error = InvestmentUi.tr("settings.err.market_leverage", name.getText());
                    leverages = drafts.get(shown).leverages(); // keep the last valid value in the draft
                }
                else
                {
                    List<Integer> l = new ArrayList<>();
                    for (int v : StockMarketModSettings.Investment.parseLeverages(text)) l.add(v);
                    leverages = l;
                }
            }
            long oi = -1;
            if (!oiDefault.isChecked())
            {
                if (oiBox.getText().isEmpty())
                {
                    error = InvestmentUi.tr("settings.err.market_oi", name.getText());
                    oi = drafts.get(shown).maxOpenInterest();
                }
                else oi = oiBox.getLong();
            }
            drafts.put(shown, new MarketOverride(shown, allowed, leverages, oi));
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            int p = StockMarketGuiElement.padding, w = getWidth() - 2 * p, rowH = H;
            int y = p;
            icon.setBounds(p, y, 16, 16);
            name.setBounds(p + 20, y, w - 20, 16);
            y += 18;
            bookInfo.setBounds(p, y, w, 10);
            y += 14;
            int lw = columnWidth(allowedLabel, leverageLabel, oiLabel, colSetting);
            int rest = Math.max(0, w - lw - 4);
            int c1 = p, c2 = p + lw + 4, c3 = c2 + (int) (rest * 0.30), c4 = c3 + (int) (rest * 0.40);
            colSetting.setBounds(c1, y, c2 - c1, 10);
            colUseDefault.setBounds(c2, y, c3 - c2, 10);
            colValue.setBounds(c3, y, c4 - c3, 10);
            y += 12;
            int[] ys = new int[3];
            for (int i = 0; i < 3; i++) { ys[i] = y; y += rowH + 4; }
            place(allowedLabel, allowedDefault, allowedBox, allowedHint, ys[0], c1, c2, c3, c4, w + p, rowH);
            place(leverageLabel, leverageDefault, leverageBox, leverageHint, ys[1], c1, c2, c3, c4, w + p, rowH);
            place(oiLabel, oiDefault, oiBox, oiHint, ys[2], c1, c2, c3, c4, w + p, rowH);
            y += 6;
            rightNow.setBounds(p, y, w, 12);
            y += 14;
            for (int i = 0; i < statKeys.length; i++)
            {
                statKeys[i].setBounds(p, y, (int) (w * 0.6), 10);
                statValues[i].setBounds(p + (int) (w * 0.6), y, w - (int) (w * 0.6), 10);
                y += 12;
            }
            y += 6;
            int hintH = pluginHint.place(p, y, w);
            pluginButton.setBounds(p, y + hintH + 2, Math.min(w, 120), 14);
        }

        private void place(GuiElement label, GuiElement useDefault, GuiElement value, GuiElement hint, int y,
                           int c1, int c2, int c3, int c4, int right, int h)
        {
            label.setBounds(c1, y, c2 - c1, h);
            useDefault.setBounds(c2, y, c3 - c2, h);
            value.setBounds(c3, y, c4 - c3 - 2, h);
            hint.setBounds(c4, y, right - c4, h);
        }
    }

    /** The look of a setting name in both sections: right-aligned, with a border like a table cell. */
    private static void tableCell(Label l)
    {
        l.setAlignment(Label.Alignment.RIGHT);
        l.setEnableOutline(true);
    }

    /** @return the width a name column needs for these labels: the widest text plus the label's padding and a margin */
    private static int columnWidth(Label... labels)
    {
        int w = 0;
        for (Label l : labels) w = Math.max(w, l.getTextWidth(l.getText()) + 2 * l.getPadding());
        return w + 6;
    }

    // ── global rows ──────────────────────────────────────────────────────────

    /** One global value: label, text box and a short hint. */
    private final class GlobalRow extends StockMarketGuiElement
    {
        final Label label;
        final TextBox box = new TextBox();
        final Label hint;
        /** Width of the name column, set by the screen from the widest label of all rows. */
        int nameWidth = 100;

        GlobalRow(String labelKey, String hintKey, String tipKey, @Nullable String regex)
        {
            setEnableBackground(false);
            label = InvestmentUi.tip(new Label(InvestmentUi.tr(labelKey)), tipKey);
            tableCell(label);
            hint = InvestmentUi.label(InvestmentUi.tr(hintKey));
            hint.setTextColor(InvestmentUi.TEXT_DIM);
            if (regex != null) box.setMatchRegex(regex);
            else box.setMaxChars(40);
            InvestmentUi.tip(box, tipKey);
            addChild(label);
            addChild(box);
            addChild(hint);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            int w = getWidth(), lw = nameWidth, bw = Math.max(80, (int) ((w - lw) * 0.35));
            label.setBounds(0, 0, lw, getHeight());
            box.setBounds(lw + 4, 0, bw, getHeight());
            hint.setBounds(lw + bw + 10, 0, Math.max(0, w - lw - bw - 10), getHeight());
        }
    }

    // ── screen ───────────────────────────────────────────────────────────────

    /** SM-551: Save stays in place, greyed out while the settings are not loaded; the tooltip shows the status line. */
    private void saveUsable(boolean usable)
    {
        saveButton.setInteractive(usable);
        saveButton.setHoverTooltipSupplier(usable ? null : statusLabel::getText);
    }

    private void setStatus(String text, int color)
    {
        statusLabel.setText(text);
        statusLabel.setTextColor(color);
    }

    @Override
    public void tick()
    {
        super.tick();
        detail.sync();
        boolean unsaved = hasUnsavedChanges();
        saveButton.setUnsaved(unsaved);
        if (loaded != null && !busy) saveUsable(true);
    }

    @Override
    protected void updateLayout(Gui gui)
    {
        int p = StockMarketGuiElement.padding, s = StockMarketGuiElement.spacing;
        int w = getWidth() - 2 * p;
        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, w - 20 - s, 20);
        int y = titleLabel.getBottom() + s;
        globalHeading.setBounds(p, y, w, 14);
        y = globalHeading.getBottom();
        int nameW = columnWidth(leverageRow.label, marginRow.label, liquidationRow.label, factorRow.label);
        for (GlobalRow r : new GlobalRow[]{leverageRow, marginRow, liquidationRow, factorRow})
        {
            r.nameWidth = nameW;
            r.setBounds(p, y, w, H);
            y += H + 2;
        }
        y += s;
        marketsHeading.setBounds(p, y, w, 14);
        y = marketsHeading.getBottom();

        int bottomY = getHeight() - p - 20;
        int leftW = Math.max(120, w * 28 / 100);
        search.setBounds(p, y, leftW, 14);
        int offH = legendOff.place(p, 0, leftW), ownH = legendOwn.place(p, 0, leftW); // wrapped, so measure first
        legendOff.setBounds(p, bottomY - s - offH, leftW, offH);
        legendOwn.setBounds(p, legendOff.getTop() - ownH, leftW, ownH);
        grid.setBounds(p, search.getBottom() + 2, leftW, Math.max(0, legendOwn.getTop() - 2 - search.getBottom() - 2));
        int cw = grid.getContainerWidth();
        if (cw > 0) gridLayout.columns = Math.max(1, cw / ItemView.DEFAULT_WIDTH);
        detail.setBounds(p + leftW + s, y, w - leftW - s, bottomY - s - y);

        int buttonW = Math.max(60, w / 8);
        saveButton.setBounds(getWidth() - p - buttonW, bottomY, buttonW, 20);
        reloadButton.setBounds(saveButton.getLeft() - s - buttonW, bottomY, buttonW, 20);
        statsButton.setBounds(reloadButton.getLeft() - s - buttonW, bottomY, buttonW, 20);
        statusLabel.setBounds(p, bottomY, statsButton.getLeft() - s - p, 20);
    }

    // ── GUI tests ────────────────────────────────────────────────────────────

    /** @return true once the settings of the master are shown */
    public boolean isLoaded() { return loaded != null; }
    /** @return the market the detail panel shows, or null */
    public @Nullable ItemID getSelected() { return selected; }
    /** @return the grid icons (GUI tests) */
    public List<? extends MarketItemButton> getMarketButtons() { return buttons; }
    /** @return the save button (GUI tests) */
    public ApplyButton getSaveButton() { return saveButton; }
    /** @return the leverage list field of the global part (GUI tests) */
    public TextBox getGlobalLeverageBox() { return leverageRow.box; }
    /** @return the "Use default" check box of the market's leverage list (GUI tests) */
    public CheckBox getLeverageDefaultBox() { return detail.leverageDefault; }
    /** @return the market's own leverage list field (GUI tests) */
    public TextBox getLeverageBox() { return detail.leverageBox; }
    /** @return the "Use default" check box of the market's open interest limit (GUI tests) */
    public CheckBox getOpenInterestDefaultBox() { return detail.oiDefault; }
    /** @return the market's own open interest limit field (GUI tests) */
    public TextBox getOpenInterestBox() { return detail.oiBox; }
    /** @return the "Use default" check box of "investment allowed" (GUI tests) */
    public CheckBox getAllowedDefaultBox() { return detail.allowedDefault; }
    /** @return the "investment allowed" check box (GUI tests) */
    public CheckBox getAllowedBox() { return detail.allowedBox; }
    /** @return the setting-name labels of the global defaults (GUI tests) */
    public List<Label> getGlobalNameLabels() { return List.of(leverageRow.label, marginRow.label, liquidationRow.label, factorRow.label); }
    /** @return the setting-name labels of the market section (GUI tests) */
    public List<Label> getMarketNameLabels() { return List.of(detail.allowedLabel, detail.leverageLabel, detail.oiLabel); }
    /** @return the status text (GUI tests) */
    public String getStatusText() { return statusLabel.getText(); }
}
