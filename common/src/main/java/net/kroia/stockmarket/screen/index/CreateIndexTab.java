package net.kroia.stockmarket.screen.index;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.networking.request.IndexAdminRequest;
import net.kroia.stockmarket.networking.request.IndexPresetRequest;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * SM-465 (frame 3, I24, I25): the "Create Index" tab of the management screen. Left: the templates (the preset
 * indices plus "Empty"). Right: the editor with name, icon, leverage list (prefilled with the global default), one row
 * per leg (include checkbox, item, quantity with a fixed "short" slot, market exists or missing, "Create from preset",
 * "Create manually"), "+ Add item", a live composition pie, a summary, a banner with the first problem, "Save as
 * template" and "Create index".
 * <p>
 * Legs are kept by registry name (plain items); the markets are looked up by that name. Unticked legs are left out of
 * the index but kept in the list; "Save as template" stores all of them.
 */
public class CreateIndexTab extends StockMarketGuiElement {

    /** One leg row of the editor. */
    private static final class Leg {
        final String item;
        /** SM-506: the full stack (item + components); the registry name alone cannot tell two enchanted books apart. */
        final ItemStack stack;
        int quantity;
        boolean included = true;
        Leg(ItemStack stack, int quantity) { this.stack = stack; this.item = IndexClient.nameOf(stack); this.quantity = quantity; }
        /** A leg of a template; an unknown item gives an empty stack, so the registry name is kept for the row text. */
        Leg(IndexPreset.Leg t) {
            this.stack = IndexClient.stackOf(t);
            this.item = t.item;
            this.quantity = t.quantity;
            this.included = t.enabled;
        }
    }

    private final StockMarketGuiScreen screen;
    private @Nullable Runnable onIndicesChanged;
    private @Nullable Runnable onPresetsChanged;

    // data
    private final List<Leg> legs = new ArrayList<>();
    private List<IndexPreset> templates = List.of();
    private @Nullable IndexPreset selectedTemplate;
    private String iconText = "";
    private String globalLeverages = "1, 2, 3, 5, 10";
    private Set<String> indexNames = new HashSet<>();
    private final Map<String, List<MarketPreset>> marketPresets = new HashMap<>(); // by registry name; several per name for components
    private final Map<ItemID, int[]> hours = new HashMap<>();
    private final Set<ItemID> hoursRequested = new HashSet<>();
    private final List<ClientMarket> subscribed = new ArrayList<>();
    private String loadedState = "";
    private boolean released;
    private boolean bannerIsInfo;
    private long lastLive;

    // templates column
    private final Label templatesTitle = new Label(IndexClient.tr("create.templates"));
    private final TextBox templateSearch = IndexClient.tip(new TextBox(), "create.templates.search.tooltip");
    private final VerticalListView templateList = new VerticalListView();
    private final Button deleteTemplate = IndexClient.tipText(new Button(IndexClient.tr("create.delete_template"), this::onDeleteTemplate),
            () -> IndexClient.tr(selectedTemplate != null ? "create.delete_template.tooltip" : "create.template.none_selected"));
    // editor
    private final Label nameLabel = IndexClient.tip(new Label(IndexClient.tr("create.name")), "create.name.tooltip");
    private final TextBox nameBox = IndexClient.tip(new TextBox(), "create.name.tooltip");
    private final Label nameState = new Label("");
    private final Label iconLabel = IndexClient.tip(new Label(IndexClient.tr("create.icon")), "create.icon.tooltip");
    private final ItemView iconView = new ItemView();
    private final Button changeIcon = IndexClient.tip(new Button(IndexClient.tr("create.change_icon"), this::onChangeIcon), "create.icon.tooltip");
    private final Label levLabel = IndexClient.tip(new Label(IndexClient.tr("create.leverages")), "create.leverages.tooltip");
    private final TextBox levBox = IndexClient.tip(new TextBox(), "create.leverages.tooltip");
    private final Label levHint = new Label(IndexClient.tr("create.leverages.hint"));
    /** SM-506: leg whose X was clicked; removed on the next render tick, never from inside its own button click. */
    private @Nullable Leg pendingRemove;
    private final Label[] headers = new Label[5];
    private final VerticalListView legList = new VerticalListView();
    private final List<RowView> rowViews = new ArrayList<>();
    private final Button addItem = IndexClient.tip(new Button(IndexClient.tr("create.add_item"), this::onAddItem), "create.add_item.tooltip");
    private final Label legCount = new Label("");
    private final CompositionView pie = new CompositionView();
    private final Label[] summaryKeys = new Label[4], summaryValues = new Label[4];
    private final Map<IndexPreset, Button> templateButtons = new HashMap<>();
    private final int defaultButtonColor = new Button("").getBackgroundColor();
    private final int defaultButtonHover = new Button("").getHoverColor();
    private final Label banner = new Label("");
    private final Button saveTemplate = IndexClient.tipText(new Button(IndexClient.tr("create.save_template"), this::onSaveTemplate),
            () -> IndexClient.tr(canSaveTemplate() ? "create.save_template.tooltip" : "create.template.no_input"));
    private final Button createIndex = IndexClient.tip(new Button(IndexClient.tr("create.create"), this::onCreate), "create.create.tooltip");
    private final Button help = IndexClient.tip(new Button("?", () -> IndexClient.openWiki("create-index")), "help.tooltip");

    /**
     * @param screen the management screen this tab lives in (the dialogs return to it)
     */
    public CreateIndexTab(StockMarketGuiScreen screen) {
        this.screen = screen;
        setEnableBackground(false);
        templateList.setLayout(stretchLayout(padding, spacing));
        legList.setLayout(stretchLayout(0, 2));
        templateSearch.setOnTextChanged(t -> rebuildTemplates());
        nameBox.setMaxChars(IndexDefinition.MAX_NAME);
        levBox.setMatchRegex("[0-9, ]*");
        levBox.setMaxChars(60);
        levHint.setTextColor(GuiColors.SECONDARY_TEXT);
        levHint.setTextFontScale(0.8f);
        String[] hk = {"include", "item", "quantity", "market", "price"};
        for (int i = 0; i < headers.length; i++) {
            headers[i] = new Label(IndexClient.tr("create.col." + hk[i]));
            headers[i].setTextColor(GuiColors.SECONDARY_TEXT);
            addChild(headers[i]);
        }
        GuiColors.setButtonColor(createIndex, GuiColors.POSITIVE);
        GuiColors.setButtonColor(deleteTemplate, GuiColors.DANGER);
        pie.setShowTable(false);
        String[] sk = {"price", "gross", "hours", "history"};
        for (int i = 0; i < 4; i++) {
            summaryKeys[i] = IndexClient.tip(new Label(IndexClient.tr("create.summary." + sk[i])), "create.summary." + sk[i] + ".tooltip");
            summaryKeys[i].setTextColor(GuiColors.SECONDARY_TEXT);
            summaryValues[i] = new Label("");
            addChild(summaryKeys[i]);
            addChild(summaryValues[i]);
        }
        summaryValues[3].setText(IndexClient.tr("create.summary.history_value"));
        for (GuiElement e : new GuiElement[]{templatesTitle, templateSearch, templateList, deleteTemplate, nameLabel, nameBox, nameState,
                iconLabel, iconView, changeIcon, levLabel, levBox, levHint, legList, addItem, legCount, pie, banner, saveTemplate, createIndex, help})
            addChild(e);
        nameBox.setOnTextChanged(t -> refreshLive());
        levBox.setOnTextChanged(t -> refreshLive());
        addChild(new Ticker());
        loadAll();
        loadTemplate(null);
    }

    private static LayoutVertical stretchLayout(int padding, int spacing) {
        LayoutVertical lv = new LayoutVertical();
        lv.stretchX = true;
        lv.stretchY = false;
        lv.padding = padding;
        lv.spacing = spacing;
        return lv;
    }

    /** @param callback called when an index was created (the overview refreshes its index list) */
    public void setOnIndicesChanged(@Nullable Runnable callback) { this.onIndicesChanged = callback; }

    /** SM-504: @param callback called after "Create manually" (it may have saved a market preset; other tabs reload theirs) */
    public void setOnPresetsChanged(@Nullable Runnable callback) { this.onPresetsChanged = callback; }

    /** Drops the price subscriptions of the leg markets; call when the screen closes. */
    public void release() {
        released = true; // SM-550: a late answer (preset reload after "Save") must not subscribe again
        for (ClientMarket m : subscribed) m.unsubscribeFromMarketPriceUpdate();
        subscribed.clear();
    }

    // ---- loading ----

    /** SM-504: re-reads the market presets (after one was saved elsewhere). */
    public void reloadMarketPresets() {
        IndexClient.onMain(IndexClient.presetManager().getCategoriesAsync(), cats -> {
            marketPresets.clear();
            if (cats != null) for (MarketPresetCategory c : cats) for (MarketPreset p : c.getPresets()) marketPresets.computeIfAbsent(p.getItemId(), k -> new ArrayList<>()).add(p);
            refreshLive();
        });
    }

    /** Reloads templates, market presets, index names and the global leverage default. */
    private void loadAll() {
        IndexClient.onMain(IndexClient.presets(IndexPresetRequest.Kind.LIST, new IndexPreset()), out -> {
            if (out != null) { templates = out.presets(); rebuildTemplates(); }
        });
        reloadMarketPresets();
        reloadIndexNames();
        IndexClient.onMain(IndexClient.globalLeverageText(), text -> {
            if (text != null && !text.isBlank()) {
                boolean untouched = levBox.getText().isBlank() || levBox.getText().equals(globalLeverages);
                globalLeverages = text;
                if (untouched) levBox.setText(text);
            }
        });
    }

    /** Re-reads the index names the "name taken" check uses (after a create or a delete). */
    public void reloadIndexNames() {
        IndexClient.onMain(IndexClient.list(ItemID.INVALID_ID), list -> {
            if (list == null) return;
            indexNames = new HashSet<>();
            for (IndexTrading.Info i : list) indexNames.add(i.def().name.trim().toLowerCase(Locale.ROOT));
            refreshLive();
        });
    }

    private void rebuildTemplates() {
        templateList.removeChilds();
        templateButtons.clear();
        String filter = templateSearch.getText().trim().toLowerCase(Locale.ROOT);
        templateList.addChild(templateButton(null));
        for (IndexPreset p : templates)
            if (filter.isEmpty() || matches(p, filter)) templateList.addChild(templateButton(p));
        markSelectedTemplate();
    }

    /** SM-479: the filter matches the template name or the display name of any of its items (case-insensitive). */
    private static boolean matches(IndexPreset p, String filter) {
        if (p.name.toLowerCase(Locale.ROOT).contains(filter)) return true;
        for (IndexPreset.Leg l : p.legs) {
            if (l.item.toLowerCase(Locale.ROOT).contains(filter)) return true;
            ItemStack st = IndexClient.stackOf(l.item);
            if (!st.isEmpty() && st.getHoverName().getString().toLowerCase(Locale.ROOT).contains(filter)) return true;
        }
        return false;
    }

    private Button templateButton(@Nullable IndexPreset p) {
        Button b = new Button(p == null ? IndexClient.tr("create.template_empty") : p.name, () -> onPickTemplate(p));
        b.setHeight(defaultElementHeight);
        templateButtons.put(p, b);
        return b;
    }

    /** Colors the selected template's button (idle + hover, MU Button defaults restored on the others) without rebuilding the list. */
    private void markSelectedTemplate() {
        for (Map.Entry<IndexPreset, Button> e : templateButtons.entrySet()) {
            Button b = e.getValue();
            boolean sel = e.getKey() == selectedTemplate;
            b.setBackgroundColor(sel ? GuiColors.SELECTED : defaultButtonColor);
            b.setHoverColor(sel ? GuiColors.SELECTED : defaultButtonHover);
        }
        enable(deleteTemplate, selectedTemplate != null);
    }

    /** What the editor holds, to tell whether a template would replace something typed (SM-550). */
    private String editorState() {
        String lev = levBox.getText();
        StringBuilder sb = new StringBuilder(nameBox.getText()).append('|').append(iconText).append('|')
                .append(lev.isBlank() || lev.equals(globalLeverages) ? "" : lev);
        for (Leg l : legs) sb.append('|').append(System.identityHashCode(l)).append(',').append(l.quantity).append(',').append(l.included);
        return sb.toString();
    }

    /** SM-550: asks before a template replaces changes. */
    private void onPickTemplate(@Nullable IndexPreset p) {
        if (editorState().equals(loadedState)) { loadTemplate(p); return; }
        ClientCompat.setScreen(new QuestionScreen(screen, IndexClient.tr("create.replace.title"), IndexClient.tr("create.replace.question"),
                IndexClient.tr("create.replace.action"), () -> loadTemplate(p)).danger());
    }

    /** Loads a template into the editor (null = Empty). Unsaved edits are replaced. */
    private void loadTemplate(@Nullable IndexPreset p) {
        selectedTemplate = p;
        legs.clear();
        if (p == null) {
            nameBox.setText("");
            iconText = "";
            levBox.setText(globalLeverages);
        } else {
            nameBox.setText(p.name);
            iconText = p.icon == null ? "" : p.icon;
            StringBuilder sb = new StringBuilder();
            for (int l : p.leverages) sb.append(sb.length() == 0 ? "" : ", ").append(l);
            levBox.setText(p.leverages.isEmpty() ? globalLeverages : sb.toString());
            for (IndexPreset.Leg l : p.legs) legs.add(new Leg(l));
        }
        iconView.setItemStack(IndexIcons.stackFor(iconText));
        markSelectedTemplate(); // SM-471: recolor only, never rebuild the list from inside its own button click
        rebuildRows();
        setBanner("", false);
        refreshLive();
        loadedState = editorState();
    }

    // ---- rows ----

    private void rebuildRows() {
        legList.removeChilds();
        rowViews.clear();
        for (Leg l : legs) {
            RowView r = new RowView(l);
            rowViews.add(r);
            legList.addChild(r);
        }
        for (RowView r : rowViews) r.setWidth(legList.getContainerWidth());
    }

    private int includedCount() {
        int n = 0;
        for (Leg l : legs) if (l.included) n++;
        return n;
    }

    /** SM-506: duplicate check on the full stack (item + components), like the server's ItemID check. */
    private boolean hasLeg(ItemStack stack) {
        for (Leg l : legs) if (ItemStack.isSameItemSameComponents(l.stack, stack)) return true;
        return false;
    }

    /** SM-506: market preset of a leg; only plain items have one (presets know no components). */
    private @Nullable MarketPreset presetOf(Leg l) {
        // SM-515: match item + components (enchanted books), not the registry name alone
        return MarketPreset.findFor(marketPresets.getOrDefault(l.item, List.of()), l.stack);
    }

    private void onAddItem() {
        StockMarketGuiScreen.setScreen(new ItemPickerDialog(screen, this::hasLeg, stack -> {
            legs.add(new Leg(stack, 1));
            rebuildRows();
            refreshLive();
        }));
    }

    private void onChangeIcon() {
        IndexIconEditor.open(screen, iconText, text -> { iconText = text; iconView.setItemStack(IndexIcons.stackFor(text)); });
    }

    // ---- live state ----

    /** The first problem with the editor's content, or null when an index can be created (the banner shows it). */
    private @Nullable String firstProblem() {
        String name = nameBox.getText().trim();
        if (name.isEmpty()) return IndexClient.problemText(IndexDefinition.Problem.NAME_EMPTY);
        if (indexNames.contains(name.toLowerCase(Locale.ROOT))) return IndexClient.problemText(IndexDefinition.Problem.NAME_TAKEN);
        int n = includedCount();
        if (n == 0) return IndexClient.problemText(IndexDefinition.Problem.NO_LEGS);
        if (n > IndexDefinition.MAX_LEGS) return IndexClient.problemText(IndexDefinition.Problem.TOO_MANY_LEGS);
        boolean positive = false;
        for (Leg l : legs) {
            if (!l.included) continue;
            if (l.quantity == 0 || Math.abs(l.quantity) > IndexDefinition.MAX_QUANTITY) return IndexClient.problemText(IndexDefinition.Problem.QUANTITY_RANGE);
            positive |= l.quantity > 0;
        }
        if (!positive) return IndexClient.problemText(IndexDefinition.Problem.NO_POSITIVE_LEG);
        if (parseLeverages() == null) return IndexClient.problemText(IndexDefinition.Problem.LEVERAGE_LIST);
        for (Leg l : legs)
            if (l.included && IndexClient.marketOf(l.stack) == null) return IndexClient.tr("create.problem_missing", l.stack.getHoverName().getString());
        if (!IndexHours.hasCommon(knownWindows())) return IndexClient.problemText(IndexDefinition.Problem.NO_COMMON_HOURS);
        return null;
    }

    /** @return the leverage list as typed (ascending, 1..100, no duplicates), or null when it is not valid */
    private @Nullable List<Integer> parseLeverages() {
        List<Integer> out = new ArrayList<>();
        int last = 0;
        for (String part : levBox.getText().split(",")) {
            if (part.isBlank()) continue;
            int v;
            try { v = Integer.parseInt(part.trim()); } catch (NumberFormatException e) { return null; }
            if (v < 1 || v > 100 || v <= last) return null;
            out.add(v);
            last = v;
        }
        return out.isEmpty() ? null : out;
    }

    private List<int[]> knownWindows() {
        List<int[]> w = new ArrayList<>();
        for (Leg l : legs) {
            if (!l.included) continue;
            ItemID id = IndexClient.marketOf(l.stack);
            int[] h = id == null ? null : hours.get(id);
            if (h != null) w.add(h);
        }
        return w;
    }

    /** Recomputes everything that depends on the markets, prices and typed values. Cheap; also run about once a second. */
    private void refreshLive() {
        List<CompositionView.Part> parts = new ArrayList<>();
        double price = 0, gross = 0;
        boolean allKnown = true;
        for (Leg l : legs) {
            if (!l.included) continue;
            ItemID id = IndexClient.marketOf(l.stack);
            ClientMarket m = id == null ? null : getMarket(id);
            double p = Double.NaN;
            boolean estimated = false;
            if (m != null) {
                p = m.getCurrentMarketRealPrice();
                if (!released && !subscribed.contains(m) && m.subscribeToMarketPriceUpdate()) subscribed.add(m);
                if (hoursRequested.add(id)) m.getSettings().thenAccept(s -> hours.put(id, new int[]{s.tradingOpenMinute, s.tradingCloseMinute}));
                price += l.quantity * p;
                gross += Math.abs(l.quantity) * p;
            } else {
                allKnown = false;
                MarketPreset mp = presetOf(l);
                if (mp != null) { p = mp.getDefaultPrice(); estimated = true; }
            }
            parts.add(new CompositionView.Part(l.stack, l.stack.getHoverName().getString(), l.quantity, p, estimated));
        }
        pie.setParts(parts);
        boolean show = allKnown && !parts.isEmpty();
        summaryValues[0].setText(show ? String.format(Locale.ROOT, "%.2f", price) : "-");
        summaryValues[1].setText(show ? String.format(Locale.ROOT, "%.2f", gross) : "-");
        summaryValues[2].setText(IndexHours.describe(knownWindows()));
        legCount.setText(IndexClient.tr("create.leg_count", includedCount(), IndexDefinition.MAX_LEGS));
        for (RowView r : rowViews) r.refresh();
        String problem = firstProblem();
        createIndex.setClickable(problem == null);
        createIndex.setInteractive(problem == null); // SM-504: grey out while the banner shows a problem
        if (!bannerIsInfo) { banner.setText(problem == null ? "" : problem); banner.setTextColor(GuiColors.ERROR_TEXT); }
        String name = nameBox.getText().trim();
        boolean taken = indexNames.contains(name.toLowerCase(Locale.ROOT));
        nameState.setText(name.isEmpty() ? "" : IndexClient.tr(taken ? "create.name_taken" : "create.name_free"));
        nameState.setTextColor(taken ? GuiColors.ERROR_TEXT : GuiColors.SUCCESS_TEXT);
        enable(saveTemplate, canSaveTemplate());
        enable(deleteTemplate, selectedTemplate != null);
    }

    private boolean canSaveTemplate() {
        return !nameBox.getText().trim().isEmpty() && !legs.isEmpty();
    }

    /** SM-550: a button that cannot be used is greyed (its tooltip says why). */
    private static void enable(Button button, boolean enabled) {
        button.setClickable(enabled);
        button.setInteractive(enabled);
    }

    private void setBanner(String text, boolean info) {
        bannerIsInfo = info && !text.isEmpty();
        banner.setText(text);
        banner.setTextColor(info ? GuiColors.SUCCESS_TEXT : GuiColors.ERROR_TEXT);
    }

    // ---- actions ----

    private void onCreate() {
        String problem = firstProblem();
        if (problem != null) { setBanner(problem, false); return; }
        List<IndexDefinition.Leg> out = new ArrayList<>();
        for (Leg l : legs) if (l.included) out.add(new IndexDefinition.Leg(IndexClient.marketOf(l.stack), l.quantity));
        createIndex.setClickable(false);
        IndexClient.onMain(IndexClient.admin(new IndexAdminRequest.InputData(IndexAdminRequest.Kind.CREATE, 0, nameBox.getText().trim(), iconText,
                parseLeverages(), out, false)), res -> {
            if (res != null && res.success()) {
                loadedState = editorState(); // created: nothing left to lose
                setBanner(IndexClient.tr("create.created", nameBox.getText().trim()), true);
                reloadIndexNames();
                if (onIndicesChanged != null) onIndicesChanged.run();
            } else {
                setBanner(res == null ? IndexClient.tr("no_answer") : IndexClient.problemText(res.problem()) + (res.message().isEmpty() ? "" : " " + res.message()), false);
                refreshLive();
            }
        });
    }

    private void onSaveTemplate() {
        IndexPreset p = new IndexPreset();
        p.name = nameBox.getText().trim();
        p.icon = iconText;
        List<Integer> lev = parseLeverages();
        if (lev != null && !levBox.getText().replace(" ", "").equals(globalLeverages.replace(" ", ""))) p.leverages = lev;
        for (Leg l : legs) {
            IndexPreset.Leg t = new IndexPreset.Leg(l.item, l.quantity == 0 ? 1 : l.quantity);
            t.enabled = l.included; // SM-506: keep the include checkbox
            t.stack = IndexClient.stackJson(l.stack); // SM-506: keep the components (enchantments ...)
            p.legs.add(t);
        }
        IndexClient.onMain(IndexClient.presets(IndexPresetRequest.Kind.SAVE, p), out -> {
            if (out != null && out.success()) {
                templates = out.presets();
                for (IndexPreset t : templates) if (t.name.equals(p.name)) selectedTemplate = t;
                rebuildTemplates();
                loadedState = editorState();
                setBanner(IndexClient.tr("create.template_saved", p.name), true);
            } else setBanner(IndexClient.tr("create.template_failed"), false);
        });
    }

    /** SM-550: asks first. */
    private void onDeleteTemplate() {
        IndexPreset template = selectedTemplate;
        if (template == null) return;
        ClientCompat.setScreen(new QuestionScreen(screen, IndexClient.tr("create.delete_template.question.title"),
                IndexClient.tr("create.delete_template.question", template.name), IndexClient.tr("delete.action"),
                () -> deleteTemplate(template)).danger());
    }

    private void deleteTemplate(IndexPreset template) {
        IndexClient.onMain(IndexClient.presets(IndexPresetRequest.Kind.DELETE, template), out -> {
            // SM-504: loadTemplate only recolours; the list itself must be rebuilt, else the deleted template stays listed
            if (out != null && out.success()) { templates = out.presets(); if (editorState().equals(loadedState)) loadTemplate(null); else selectedTemplate = null; rebuildTemplates(); }
            else setBanner(IndexClient.tr("create.template_failed"), false);
        });
    }

    /** Creates a leg's market from the first market preset of its item. */
    private void createFromPreset(Leg l) {
        MarketPreset mp = presetOf(l);
        if (mp == null) return;
        CompletableFuture<ItemID> id = mp.hasRegisteredItemID() ? CompletableFuture.completedFuture(new ItemID(mp.getRegisteredItemIDShort()))
                : ItemID.getOrRegisterFromItemStackClientSide(mp.toItemStack()); // SM-515: with components
        id.thenCompose(i -> getMarketManager().requestCreateMarket(i))
                .thenCompose(ok -> getMarketManager().requestMarkets())
                .whenComplete((v, e) -> Minecraft.getInstance().execute(this::refreshLive));
    }

    private void createManually(Leg l) {
        StockMarketGuiScreen.setScreen(new ManualMarketDialog(screen, l.stack, ok ->
                getMarketManager().requestMarkets().whenComplete((v, e) -> Minecraft.getInstance().execute(() -> {
                    loadAll();
                    if (onPresetsChanged != null) onPresetsChanged.run(); // SM-504: the dialog may have saved a market preset
                }))));
    }

    // ---- layout ----

    @Override
    protected void layoutChanged() {
        int p = padding, s = spacing, eh = defaultElementHeight;
        int w = getWidth() - 2 * p, h = getHeight() - 2 * p;
        int tw = Math.max(120, w / 5);
        templatesTitle.setBounds(p, p, tw, eh);
        templateSearch.setBounds(p, templatesTitle.getBottom() + s, tw, eh);
        deleteTemplate.setBounds(p, p + h - eh, tw, eh);
        templateList.setBounds(p, templateSearch.getBottom() + s, tw, h - 3 * eh - 3 * s);

        int x = p + tw + s, ew = w - tw - s;
        help.setBounds(x + ew - eh, p, eh, eh);
        int lw = ew / 8;
        for (Label l : new Label[]{nameLabel, iconLabel, levLabel}) // SM-550: translated labels stay readable
            lw = Math.max(lw, l.getTextWidth(l.getText()) + 2 * l.getPadding() + 2);
        nameLabel.setBounds(x, p, lw, eh);
        nameBox.setBounds(x + lw + s, p, ew / 3, eh);
        nameState.setBounds(nameBox.getRight() + s, p, ew / 6, eh);
        int y = p + eh + s;
        iconLabel.setBounds(x, y, lw, eh);
        iconView.setBounds(x + lw + s, y, eh, eh); // SM-479: square, as tall as the button
        changeIcon.setBounds(iconView.getRight() + s, y, 120, eh);
        y += eh + s;
        levLabel.setBounds(x, y, lw, eh);
        levBox.setBounds(x + lw + s, y, ew / 3, eh);
        levHint.setBounds(levBox.getRight() + s, y, ew / 3, eh);
        y += eh + s;
        // leg table
        int tableH = Math.max(eh * 3, (h - y - 2 * eh - 6 * s) * 45 / 100);
        int[] cols = RowView.columns(ew);
        headers[0].setBounds(x + cols[0], y, 20, eh);
        headers[1].setBounds(x + cols[1], y, cols[2] - cols[1], eh);
        headers[2].setBounds(x + cols[2], y, cols[3] - cols[2], eh);
        headers[3].setBounds(x + cols[3], y, cols[4] - cols[3], eh);
        headers[4].setBounds(x + cols[4], y, cols[5] - cols[4], eh);
        y += eh;
        legList.setBounds(x, y, ew, tableH);
        for (RowView r : rowViews) r.setWidth(legList.getContainerWidth());
        y += tableH + s;
        addItem.setBounds(x, y, 140, eh);
        legCount.setBounds(addItem.getRight() + s, y, 200, eh);
        y += eh + s;
        // pie left, summary right
        int bottom = p + h - 2 * eh - 2 * s;
        int pieH = Math.max(60, bottom - y);
        pie.setPieHeight(pieH - 2 * padding); // SM-559: the chart sits inside the view's padding, else its bottom is cut
        pie.setBounds(x, y, ew / 2 - s, pieH);
        int sx = x + ew / 2, sw = ew / 2;
        int kw = sw / 2;
        for (Label l : summaryKeys) kw = Math.max(kw, Math.min(sw * 3 / 5, l.getTextWidth(l.getText()) + 2 * l.getPadding() + 2));
        for (int i = 0; i < 4; i++) {
            summaryKeys[i].setBounds(sx, y + i * (eh + s), kw, eh);
            summaryValues[i].setBounds(sx + kw, y + i * (eh + s), sw - kw, eh);
        }
        banner.setBounds(x, bottom + s, ew, eh);
        int bw = 160;
        createIndex.setBounds(x + ew - bw, p + h - eh, bw, eh);
        saveTemplate.setBounds(createIndex.getLeft() - s - bw, p + h - eh, bw, eh);
    }

    @Override
    protected void render() {}

    /** Invisible element whose render hook keeps prices and market states fresh. */
    private final class Ticker extends StockMarketGuiElement {
        Ticker() { super(0, 0, 1, 1); setEnableBackground(false); }
        @Override
        protected void render() {
            long now = System.currentTimeMillis();
            if (pendingRemove != null) {
                legs.remove(pendingRemove);
                pendingRemove = null;
                rebuildRows();
                refreshLive();
            }
            if (now - lastLive > 1000) { lastLive = now; refreshLive(); }
        }
        @Override
        protected void layoutChanged() {}
    }

    /** One leg row. */
    private final class RowView extends StockMarketGuiElement {
        private final Leg leg;
        private final CheckBox include = IndexClient.tip(new CheckBox(""), "create.row.include.tooltip");
        private final ItemView icon;
        private final Label name;
        private final Button minus = IndexClient.tip(new Button("-", () -> step(-1)), "create.row.minus.tooltip");
        private final Button plus = IndexClient.tip(new Button("+", () -> step(1)), "create.row.plus.tooltip");
        private final TextBox qty = IndexClient.tip(new TextBox(), "create.row.quantity.tooltip");
        private final Label shortTag = new Label("");
        private final Label market = new Label("");
        private final Label price = new Label("");
        private final Button fromPreset;
        /** SM-506: removes the leg from the index (and so from a template saved afterwards). */
        private final Button remove = IndexClient.tip(new Button("X", () -> pendingRemove = leg()), "create.row.remove.tooltip");
        private final Button manual = IndexClient.tip(new Button(IndexClient.tr("create.row.manual"), () -> createManually(leg())), "create.row.manual.tooltip");

        RowView(Leg leg) {
            this.leg = leg;
            fromPreset = IndexClient.tip(new Button(IndexClient.tr("create.row.from_preset"), () -> createFromPreset(leg())), "create.row.from_preset.tooltip");
            setEnableBackground(false);
            setHeight(defaultElementHeight);
            icon = new ItemView(leg.stack);
            name = new Label(leg.stack.isEmpty() ? leg.item : leg.stack.getHoverName().getString());
            name.setTextFontScale(0.9f);
            include.setChecked(leg.included);
            include.setOnStateChanged(on -> { leg.included = on; refreshLive(); });
            qty.setMatchRegex("-?[0-9]{0,2}");
            qty.setMaxChars(3);
            qty.setText(String.valueOf(leg.quantity));
            qty.setOnTextChanged(t -> {
                try { leg.quantity = t.isEmpty() || t.equals("-") ? 0 : Integer.parseInt(t); } catch (NumberFormatException e) { leg.quantity = 0; }
                refreshLive();
            });
            shortTag.setTextColor(GuiColors.ERROR_TEXT);
            for (GuiElement e : new GuiElement[]{include, icon, name, minus, qty, plus, shortTag, market, price, fromPreset, manual, remove}) addChild(e);
        }

        private Leg leg() { return leg; }

        /** @return x of: include, item, quantity, market, price, buttons */
        static int[] columns(int w) {
            int item = Math.max(120, w * 25 / 100), q = Math.max(150, w * 22 / 100);
            int a = 24 + item, b = a + q, c = b + 80, d = c + 60;
            return new int[]{2, 24, a, b, c, d};
        }

        private void step(int d) {
            int v = leg.quantity + d;
            if (v == 0) v = d;
            v = Math.max(-IndexDefinition.MAX_QUANTITY, Math.min(IndexDefinition.MAX_QUANTITY, v));
            leg.quantity = v;
            qty.setText(String.valueOf(v));
            refreshLive();
        }

        void refresh() {
            ItemID id = IndexClient.marketOf(leg.stack);
            boolean exists = id != null;
            market.setText(IndexClient.tr(exists ? "create.row.exists" : "create.row.missing"));
            market.setTextColor(exists ? GuiColors.SUCCESS_TEXT : GuiColors.WARNING_TEXT);
            ClientMarket m = id == null ? null : getMarket(id);
            price.setText(m == null ? "-" : String.format(Locale.ROOT, "%.2f", m.getCurrentMarketRealPrice()));
            shortTag.setText(leg.quantity < 0 ? IndexClient.tr("composition.short") : "");
            // SM-504: no preset for this item -> no "Create from preset" button, the market has to be set up manually
            fromPreset.setEnabled(!exists && presetOf(leg) != null);
            manual.setEnabled(!exists);
            name.setTextColor(leg.included ? 0xFFFFFFFF : GuiColors.DISABLED_TEXT);
        }

        @Override
        protected void layoutChanged() {
            int[] c = columns(getWidth());
            int h = getHeight();
            include.setBounds(c[0], 0, 18, h);
            icon.setBounds(c[1], 2, ItemView.DEFAULT_WIDTH, ItemView.DEFAULT_WIDTH);
            name.setBounds(c[1] + ItemView.DEFAULT_WIDTH + 2, 0, c[2] - c[1] - ItemView.DEFAULT_WIDTH - 4, h);
            minus.setBounds(c[2], 0, 20, h);
            qty.setBounds(c[2] + 22, 0, 50, h);
            plus.setBounds(c[2] + 74, 0, 20, h);
            shortTag.setBounds(c[2] + 98, 0, c[3] - c[2] - 98, h);
            market.setBounds(c[3], 0, c[4] - c[3], h);
            price.setBounds(c[4], 0, c[5] - c[4], h);
            // the two buttons share the space by their texts, "Create from preset" is the longer one
            int bx = c[5] + 4, both = Math.max(80, getWidth() - bx - 22);
            int preset = getTextWidth(IndexClient.tr("create.row.from_preset")) + 8, own = getTextWidth(IndexClient.tr("create.row.manual")) + 8;
            int bw = both * preset / (preset + own);
            remove.setBounds(getWidth() - 20, 0, 20, h);
            fromPreset.setBounds(bx, 0, bw - 2, h);
            manual.setBounds(bx + bw, 0, both - bw - 2, h);
        }

        private boolean wasHover;

        @Override
        protected void render() {
            boolean over = isMouseOver(); // SM-481: hovering a row highlights its pie slice
            if (over || wasHover) {
                int part = -1, n = 0;
                for (Leg l : legs) { if (l == leg) { part = leg.included ? n : -1; break; } if (l.included) n++; } // parts = included legs in order
                pie.highlightPart(over ? part : -1);
            }
            wasHover = over;
            if (!leg.included) drawRect(0, 0, getWidth(), getHeight(), 0x40000000);
        }
    }
}
