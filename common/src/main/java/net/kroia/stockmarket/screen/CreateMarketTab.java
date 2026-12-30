package net.kroia.stockmarket.screen;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.elements.*;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.api.preset.IAsyncPresetManager;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.screen.index.IndexClient;
import net.kroia.stockmarket.screen.index.ItemPickerDialog;
import net.kroia.stockmarket.screen.index.ManualMarketDialog;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.kroia.modutilities.gui.ScreenNotice;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tab content element for creating markets from preset categories.
 * Shows category buttons along the top, a grid of selectable items on the left,
 * and a list of selected items with a "Create All" button on the right.
 *
 * <pre>
 * +-Categories-+--Search: ________--+-Selected Items--+
 * | CommonBlock|  [item] [item]     | - Iron Ingot    |
 * | Wood       |  [item] [item]     |   price: 10.0   |
 * | Ore        |  [item] [item]     | - Gold Ingot    |
 * | Food       |  [item] [item]     |   price: 50.0   |
 * | ...        |                    |                  |
 * |            |                    | [Clear]          |
 * |            |                    | [Create All]     |
 * +------------+--------------------+------------------+
 * </pre>
 */
public class CreateMarketTab extends StockMarketGuiElement {

    private static class Texts {
        private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".create_market_tab.";
        public static final Component TITLE = Component.translatable(PREFIX + "title");
        public static final Component CREATE_ALL = Component.translatable(PREFIX + "create_all");
        public static final Component SELECTED_ITEMS = Component.translatable(PREFIX + "selected_items");
        public static final Component SELECT_ALL_NONE = Component.translatable(PREFIX + "select_all.none");
        public static final Component SEARCH_ITEM = Component.translatable(PREFIX + "search_item");
        public static final Component SEARCH_CATEGORY = Component.translatable(PREFIX + "search_category");
        public static final Component NO_PRESETS = Component.translatable(PREFIX + "no_presets");
        public static final Component PRICE_LABEL = Component.translatable(PREFIX + "price");
        public static final Component ABUNDANCE_LABEL = Component.translatable(PREFIX + "abundance");
        public static final Component ORDERBOOK_ENABLED_LABEL = Component.translatable(PREFIX + "orderbook_enabled");
        public static final Component IGNORE_PLUGIN_AUTOSUBSCRIBE_LABEL = Component.translatable(PREFIX + "ignore_plugin_autosubscribe");
        public static final Component ALREADY_EXISTS = Component.translatable(PREFIX + "already_exists");
        public static final Component CLEAR_SELECTION = Component.translatable(PREFIX + "clear_selection");
        public static final Component SELECT_ALL = Component.translatable(PREFIX + "select_all");
        public static final Component CATEGORY_SEARCH_TOOLTIP = Component.translatable(PREFIX + "category_search.tooltip");
        public static final Component CREATE_MANUALLY = Component.translatable(PREFIX + "create_manually");
        public static final Component CREATE_MANUALLY_TOOLTIP = Component.translatable(PREFIX + "create_manually.tooltip");
        public static final Component PICK_TITLE = Component.translatable(PREFIX + "pick_title");
        public static final Component PICK_NOTE = Component.translatable(PREFIX + "pick_note");
        public static final Component PICK_EXISTS = Component.translatable(PREFIX + "pick_exists");
        public static final Component DESELECT_ALL = Component.translatable(PREFIX + "deselect_all");
    }

    // Scrollable vertical list of category buttons (left panel)
    private final ListView categoryListView;
    private final List<Button> categoryButtons = new ArrayList<>();
    // SM-410: categories currently shown as buttons (same index as categoryButtons)
    private final List<MarketPresetCategory> visibleCategories = new ArrayList<>();
    // SM-410: search above the category list; hides categories without a matching item
    private final TextBox categorySearchField;
    // SM-410: "Search" caption left of the category search field
    private final Label categorySearchLabel;
    // Search box for filtering items within a category
    private final TextBox searchField;
    private final Label searchLabel;
    // Grid of item icons from the selected category
    private final ListView itemGridView;
    private final LayoutGrid itemGridLayout;
    // Bulk selection buttons above the item grid — apply to the whole current category
    private final Button selectAllButton;
    private final Button deselectAllButton;
    // Right panel: list of selected items
    private final Label selectedLabel;
    private final ListView selectedItemsView;
    private final Button createButton;
    private final Button clearButton;
    // SM-504: create a market for an item that is in no preset category (same dialog as "Create manually" in the Create Index tab)
    private final Button manualButton;
    private final StockMarketGuiScreen screen;

    // Currently selected category name (null = none)
    private @Nullable String selectedCategory;
    // Map of unique preset keys to preset references for batch creation
    private final LinkedHashMap<String, MarketPreset> selectedPresets = new LinkedHashMap<>();
    // Cached list of existing market ItemStacks for component-aware "already exists" detection
    private final List<ItemStack> existingMarketStacks = new ArrayList<>();
    // Dirty flags — rebuilt in render() to avoid modifying child lists during event handling
    private boolean selectedListDirty = false;
    private boolean itemGridDirty = false;
    private @Nullable Runnable onMarketsChanged;
    // Cached categories fetched asynchronously from the server
    private final List<MarketPresetCategory> cachedCategories = new ArrayList<>();

    public void setOnMarketsChanged(@Nullable Runnable callback) {
        this.onMarketsChanged = callback;
    }

    /** @param screen the management screen this tab lives in (the manual-creation dialogs return to it) */
    public CreateMarketTab(StockMarketGuiScreen screen) {
        super();
        this.screen = screen;
        setEnableBackground(false);

        // Category list (scrollable vertical list on the left)
        categoryListView = new VerticalListView();
        LayoutVertical catLayout = new LayoutVertical();
        catLayout.stretchX = true;
        catLayout.stretchY = false;
        categoryListView.setLayout(catLayout);

        // SM-410: category search (tooltip explains it; empty = all categories)
        categorySearchLabel = new Label(Texts.SEARCH_CATEGORY.getString());
        categorySearchLabel.setAlignment(Label.Alignment.LEFT);
        categorySearchField = new TextBox();
        categorySearchField.setMaxChars(50);
        categorySearchField.setHoverTooltipSupplier(() -> Texts.CATEGORY_SEARCH_TOOLTIP.getString());
        categorySearchField.setOnTextChanged(s -> buildCategoryButtons());

        // Search bar
        searchLabel = new Label(Texts.SEARCH_ITEM.getString());
        searchLabel.setAlignment(Label.Alignment.RIGHT);
        searchField = new TextBox();
        searchField.setMaxChars(50);
        searchField.setOnTextChanged(s -> rebuildItemGrid());

        // Item grid (scrollable)
        itemGridView = new VerticalListView();
        itemGridLayout = new LayoutGrid(0, 0, false, false, 0, 1, Alignment.TOP);
        itemGridView.setLayout(itemGridLayout);

        // Bulk selection buttons: they operate on the whole current category
        // regardless of the search filter. "Select all" adds every not-yet-
        // existing preset in the category to the selection; "Deselect all"
        // removes every preset in the category from the selection.
        // Disabled by default — enabled state is recomputed inside
        // rebuildItemGrid() once categories are loaded and a category is
        // selected. Guards against the brief window between construction and
        // the async category load returning.
        selectAllButton = new Button(Texts.SELECT_ALL.getString(), this::onSelectAllClicked);
        selectAllButton.setInteractive(false);
        // Deselect-all is always enabled per admin request — clearing an already-empty
        // selection is a harmless no-op, so gating the button just gets in the way.
        deselectAllButton = new Button(Texts.DESELECT_ALL.getString(), this::onDeselectAllClicked);

        // Right panel
        selectedLabel = new Label(Texts.SELECTED_ITEMS.getString());
        selectedLabel.setAlignment(Label.Alignment.CENTER);

        selectedItemsView = new VerticalListView();
        LayoutVertical selectedLayout = new LayoutVertical();
        selectedLayout.stretchX = true;
        selectedLayout.stretchY = false;
        selectedItemsView.setLayout(selectedLayout);

        createButton = new Button(Texts.CREATE_ALL.getString(), this::onCreateAllClicked);
        createButton.setBackgroundColor(0xFF2d8a4e);
        createButton.setHoverColor(0xFF238b40);
        createButton.setPressedColor(0xFF1a6b30);

        clearButton = new Button(Texts.CLEAR_SELECTION.getString(), this::onClearSelectionClicked);

        manualButton = new Button(Texts.CREATE_MANUALLY.getString(), this::onCreateManuallyClicked);
        manualButton.setHoverTooltipSupplier(() -> Texts.CREATE_MANUALLY_TOOLTIP.getString());

        // Add children
        addChild(categorySearchLabel);
        addChild(categorySearchField);
        addChild(categoryListView);
        addChild(searchLabel);
        addChild(searchField);
        addChild(selectAllButton);
        addChild(deselectAllButton);
        addChild(itemGridView);
        addChild(selectedLabel);
        addChild(selectedItemsView);
        addChild(createButton);
        addChild(clearButton);
        addChild(manualButton);

        // T-123 (untrusted slave gate): the "Create All" button is the only
        // mutating action on this tab. Users can still browse categories and
        // build a selection; only the write to master is blocked. (The Clear
        // button just resets the client-side selection, so it stays enabled.)
        if (isUntrustedSlave()) {
            createButton.setEnabled(false);
            manualButton.setEnabled(false);
        }

        // Fetch categories from server asynchronously
        loadCategoriesFromServer();

        // Cache existing markets
        refreshExistingMarkets();
    }

    /**
     * Fetches categories from the server asynchronously and builds the UI when data arrives.
     */
    public void loadCategoriesFromServer() {
        IAsyncPresetManager pm = getPresetManager();
        if (pm == null) return;
        pm.getCategoriesAsync().thenAccept(categories -> {
            Minecraft.getInstance().execute(() -> {
                if (categories == null) return; // SM-533: refused
                cachedCategories.clear();
                cachedCategories.addAll(categories);
                buildCategoryButtons();
            });
        });
    }

    /**
     * Builds the category buttons from the cached categories.
     */
    private void buildCategoryButtons() {
        categoryListView.removeChilds();
        categoryButtons.clear();
        visibleCategories.clear();

        for (MarketPresetCategory category : cachedCategories) {
            // SM-410: skip categories without an item matching the category search
            if (!categoryMatchesSearch(category)) continue;
            visibleCategories.add(category);
            // SM-373: show the translated name; selection keeps the stored name
            Button btn = new Button(category.displayName(Minecraft.getInstance().options.languageCode),
                    () -> onCategorySelected(category.getCategory()));
            btn.setHeight(defaultElementHeight);
            categoryButtons.add(btn);
            categoryListView.addChild(btn);
        }

        // Keep the selection while its category is still visible; otherwise pick the first
        // visible one (or none), as on the initial load.
        boolean stillVisible = selectedCategory != null
                && visibleCategories.stream().anyMatch(c -> c.getCategory().equals(selectedCategory));
        if (!stillVisible) {
            selectedCategory = visibleCategories.isEmpty() ? null : visibleCategories.get(0).getCategory();
        }
        rebuildItemGrid();
    }

    /** SM-410: true if the preset's display name or item ID contains the (lower-case) text. */
    static boolean presetMatches(MarketPreset preset, String text) {
        if (text.isEmpty()) return true;
        ItemStack stack = preset.toItemStack();
        return preset.getItemId().toLowerCase().contains(text)
                || (!stack.isEmpty() && stack.getHoverName().getString().toLowerCase().contains(text));
    }

    private boolean categoryMatchesSearch(MarketPresetCategory category) {
        String text = categorySearchField.getText().toLowerCase().trim();
        if (text.isEmpty()) return true;
        for (MarketPreset preset : category.getPresets()) {
            if (presetMatches(preset, text)) return true;
        }
        return false;
    }

    /**
     * Caches existing market ItemStacks so we can do component-aware "already exists" detection.
     * Uses full ItemStack comparison instead of just item ID strings, so that e.g.
     * "Enchanted Book (Infinity)" and "Enchanted Book (Mending)" are treated as distinct items.
     */
    private void refreshExistingMarkets() {
        existingMarketStacks.clear();
        List<ItemID> markets = BACKEND_INSTANCES.MARKET_MANAGER.getAllMarkets(); // SM-256: they exist too
        if (markets != null) {
            for (ItemID id : markets) {
                ItemStack stack = id.getStack();
                if (stack != null && !stack.isEmpty()) {
                    existingMarketStacks.add(stack);
                }
            }
        }
    }

    /**
     * Called when a category button is clicked.
     */
    private void onCategorySelected(String category) {
        selectedCategory = category;
        searchField.setText("");
        rebuildItemGrid();
    }

    /**
     * Rebuilds the item grid for the currently selected category, applying search filter.
     * Also refreshes the enabled state of the Select-all / Deselect-all buttons based
     * on how many presets in the category are selectable and how many are in the
     * current selection set.
     */
    private void rebuildItemGrid() {
        itemGridView.removeChilds();

        if (selectedCategory == null) {
            selectAllButton.setInteractive(false);
            // Deselect-all stays enabled unconditionally — see button construction.
            return;
        }

        MarketPresetCategory category = findCategory(selectedCategory);
        if (category == null) {
            selectAllButton.setInteractive(false);
            return;
        }

        String searchText = searchField.getText().toLowerCase().trim();

        // Refresh existing markets cache
        refreshExistingMarkets();

        // Track category-scoped selectable/selected counts so we can enable
        // or disable the bulk buttons at the end of the loop. This piggybacks
        // on the existing iteration to avoid a second pass over the presets.
        int selectableInCategory = 0;
        int selectedInCategory = 0;

        for (MarketPreset preset : category.getPresets()) {
            ItemStack stack = preset.toItemStack();
            if (stack.isEmpty()) continue;

            String key = preset.getUniqueKey();
            // Component-aware comparison: matches item type AND components (e.g. enchantments)
            boolean alreadyExists = existingMarketStacks.stream()
                    .anyMatch(existing -> ItemStack.isSameItemSameComponents(existing, stack));
            boolean isSelected = selectedPresets.containsKey(key);

            // Count against the WHOLE category (before the search filter drops
            // rows) so the bulk-selection buttons reflect the true state of
            // the category, not just what the current search shows.
            if (!alreadyExists) selectableInCategory++;
            if (isSelected) selectedInCategory++;

            // Apply search filter on display name, registry ID, and component text (enchantments, potions, etc.)
            String displayName = stack.getHoverName().getString().toLowerCase();
            if (!searchText.isEmpty()
                    && !displayName.contains(searchText)
                    && !preset.getItemId().toLowerCase().contains(searchText)
                    && !ClientPlayerUtilities.getItemDisplayText(stack).toLowerCase().contains(searchText)) {
                continue;
            }

            // SM-410: the category search also narrows the grid to the matching items
            if (!presetMatches(preset, categorySearchField.getText().toLowerCase().trim())) continue;

            SelectableItemView itemView = new SelectableItemView(stack, key, isSelected, alreadyExists, preset);
            itemGridView.addChild(itemView);
        }

        // Select-all only enables when there's something in the category to add.
        // Deselect-all stays enabled unconditionally (harmless no-op on empty).
        selectAllButton.setInteractive(selectableInCategory > 0);
        String reason = selectableInCategory > 0 ? "" : Texts.SELECT_ALL_NONE.getString(); // SM-550
        selectAllButton.setHoverTooltipSupplier(() -> reason);
        selectAllButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
    }

    /**
     * Rebuilds the right-side panel showing selected items with their preset info.
     */
    private void rebuildSelectedList() {
        selectedItemsView.removeChilds();

        for (Map.Entry<String, MarketPreset> entry : selectedPresets.entrySet()) {
            MarketPreset preset = entry.getValue();
            ItemStack stack = preset.toItemStack();
            if (stack.isEmpty()) continue;

            SelectedItemEntry selectedEntry = new SelectedItemEntry(stack, preset, entry.getKey());
            selectedItemsView.addChild(selectedEntry);
        }
    }

    /**
     * Called when "Create All" is clicked. Creates markets for all selected items.
     */
    private void onCreateAllClicked() {
        if (selectedPresets.isEmpty()) return;

        // Copy since we'll modify during iteration
        List<Map.Entry<String, MarketPreset>> toCreate = new ArrayList<>(selectedPresets.entrySet());

        List<String> failed = Collections.synchronizedList(new ArrayList<>()); // SM-550: shown to the admin
        // Collect all creation futures so we fire the callback only once when all complete
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        AtomicBoolean anyCreated = new AtomicBoolean(false);

        for (Map.Entry<String, MarketPreset> entry : toCreate) {
            String key = entry.getKey();
            MarketPreset preset = entry.getValue();

            // Use pre-registered ItemID from server when available (avoids cross-registry
            // Holder issues with enchanted books/potions in singleplayer)
            CompletableFuture<ItemID> itemIDFuture;
            if (preset.hasRegisteredItemID()) {
                itemIDFuture = CompletableFuture.completedFuture(new ItemID(preset.getRegisteredItemIDShort()));
            } else {
                ItemStack stack = preset.toItemStack();
                if (stack.isEmpty()) continue;
                itemIDFuture = ItemID.getOrRegisterFromItemStackClientSide(stack);
            }

            CompletableFuture<Void> future = itemIDFuture.thenCompose(registeredID ->
                getMarketManager().requestCreateMarket(registeredID).thenAccept(success -> {
                    if (success) {
                        anyCreated.set(true);
                        Minecraft.getInstance().execute(() -> {
                            selectedPresets.remove(key);
                            itemGridDirty = true;
                            selectedListDirty = true;
                        });
                    } else {
                        failed.add(preset.getItemId());
                    }
                })
            ).exceptionally(e -> {
                failed.add(preset.getItemId());
                return null;
            });
            futures.add(future);
        }

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).thenRun(() -> {
            if (!failed.isEmpty())
                Minecraft.getInstance().execute(() -> ScreenNotice.show(
                        Component.translatable(Texts.PREFIX + "create_failed", String.join(", ", failed))));
            if (anyCreated.get()) {
                Minecraft.getInstance().execute(() -> {
                    refreshExistingMarkets();
                    if (onMarketsChanged != null) onMarketsChanged.run();
                });
            }
        });
    }

    private static String onOff(boolean value) {
        return Component.translatable(Texts.PREFIX + (value ? "on" : "off")).getString();
    }

    /**
     * SM-504: pick an item, then open the manual market dialog of the Create Index tab. Items that already have a market
     * are refused in the picker. Afterwards the categories are reloaded (the dialog may have saved a preset) and the
     * market list refreshed.
     */
    private void onCreateManuallyClicked() {
        refreshExistingMarkets();
        StockMarketGuiScreen.setScreen(new ItemPickerDialog(screen,
                picked -> existingMarketStacks.stream().anyMatch(e -> ItemStack.isSameItemSameComponents(e, picked)), // SM-506: picker hands over the stack
                stack -> StockMarketGuiScreen.setScreen(new ManualMarketDialog(screen, stack, ok ->
                        getMarketManager().requestMarkets().whenComplete((v, e) -> Minecraft.getInstance().execute(() -> {
                            loadCategoriesFromServer();
                            refreshExistingMarkets();
                            itemGridDirty = true;
                            if (onMarketsChanged != null) onMarketsChanged.run();
                        })))),
                Texts.PICK_TITLE.getString(), Texts.PICK_NOTE.getString(), Texts.PICK_EXISTS.getString()));
    }

    /**
     * Called when "Clear Selection" is clicked.
     */
    private void onClearSelectionClicked() {
        selectedPresets.clear();
        itemGridDirty = true;
        selectedListDirty = true;
    }

    /**
     * Handler for the "Select all" button above the item grid.
     * <p>
     * Iterates every preset in the currently selected category and adds those
     * whose market does <em>not</em> yet exist to the selection set. Presets
     * are filtered using exactly the same component-aware
     * {@link ItemStack#isSameItemSameComponents} comparison used by
     * {@link #rebuildItemGrid()} so the exclusion pattern matches the
     * per-item click behaviour (already-existing markets are click-locked).
     * <p>
     * The search field is intentionally ignored: the button label reads
     * "Select all", so users expect every not-yet-existing item in the
     * category to end up selected, not only what the current filter shows.
     * Ignores the call when no category is selected.
     */
    private void onSelectAllClicked() {
        if (selectedCategory == null) return;
        MarketPresetCategory category = findCategory(selectedCategory);
        if (category == null) return;

        // Refresh so we filter against the latest set of existing markets
        // (an admin could have created some in another screen since load).
        refreshExistingMarkets();

        for (MarketPreset preset : category.getPresets()) {
            ItemStack stack = preset.toItemStack();
            if (stack.isEmpty()) continue;
            // Same "already exists" filter as SelectableItemView — keep the two in sync.
            boolean alreadyExists = existingMarketStacks.stream()
                    .anyMatch(existing -> ItemStack.isSameItemSameComponents(existing, stack));
            if (alreadyExists) continue;
            selectedPresets.put(preset.getUniqueKey(), preset);
        }
        // Defer UI rebuild to render() so we do not mutate child lists mid-event.
        itemGridDirty = true;
        selectedListDirty = true;
    }

    /**
     * Handler for the "Deselect all" button above the item grid.
     * <p>
     * Removes every preset that belongs to the currently selected category
     * from the selection set. Presets in other categories stay selected —
     * this is scoped to the category the user is looking at. Already-created
     * markets are never in the selection set to begin with, so no separate
     * exclusion is needed here. Ignores the call when no category is
     * selected.
     */
    private void onDeselectAllClicked() {
        if (selectedCategory == null) return;
        MarketPresetCategory category = findCategory(selectedCategory);
        if (category == null) return;

        for (MarketPreset preset : category.getPresets()) {
            selectedPresets.remove(preset.getUniqueKey());
        }
        // Defer UI rebuild to render() so we do not mutate child lists mid-event.
        itemGridDirty = true;
        selectedListDirty = true;
    }

    /**
     * Toggles selection state of an item in the grid.
     */
    private void toggleItemSelection(String key, MarketPreset preset, SelectableItemView view) {
        if (selectedPresets.containsKey(key)) {
            selectedPresets.remove(key);
            view.selected = false;
        } else {
            selectedPresets.put(key, preset);
            view.selected = true;
        }
        selectedListDirty = true;
    }

    private @Nullable MarketPresetCategory findCategory(String name) {
        for (MarketPresetCategory cat : cachedCategories) {
            if (cat.getCategory().equals(name)) return cat;
        }
        return null;
    }

    // ---- SM-408: rectangle drag selection ----
    // Drag start/current positions. X is global; Y is "content space" = global Y + grid scroll offset,
    // so the rectangle sticks to the items when the grid scrolls during the drag.
    private static final int DRAG_THRESHOLD = 4;
    private boolean dragging = false;      // left button pressed inside the grid
    private int dragStartX, dragStartContentY;
    private int dragCurX, dragCurContentY; // updated every frame / on release
    private boolean dragRemove = false;    // SHIFT held: deselect instead of select

    @Override
    protected void mouseClicked(int button) {
        if (button != net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT) return;
        // Only start inside the grid viewport, not on the scrollbar
        var gp = itemGridView.getGlobalPosition();
        int mx = getMouseXGlobal(), my = getMouseYGlobal();
        if (!itemGridView.isMouseOver() || mx >= gp.x + itemGridView.getContainerWidth()) return;
        dragging = true;
        dragStartX = dragCurX = mx;
        dragStartContentY = dragCurContentY = my + itemGridView.getScrollOffset();
    }

    @Override
    protected void mouseReleased(int button) {
        if (button != net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT || !dragging) return;
        dragging = false;
        updateDrag();
        List<SelectableItemView> hits = dragHits();
        boolean real = isRealDrag();
        clearDragPreview();
        if (!real) {
            // Plain click: toggle the item under the mouse (old behaviour)
            if (hits.size() == 1) toggleItemSelection(hits.get(0).presetKey, hits.get(0).preset, hits.get(0));
            return;
        }
        for (SelectableItemView v : hits) {
            if (dragRemove) {
                selectedPresets.remove(v.presetKey);
                v.selected = false;
            } else {
                selectedPresets.put(v.presetKey, v.preset);
                v.selected = true;
            }
        }
        selectedListDirty = true;
    }

    /** Refreshes the current drag position and the SHIFT mode. */
    private void updateDrag() {
        dragCurX = getMouseXGlobal();
        dragCurContentY = getMouseYGlobal() + itemGridView.getScrollOffset();
        dragRemove = isShiftPressed();
    }

    private boolean isRealDrag() {
        return Math.abs(dragCurX - dragStartX) >= DRAG_THRESHOLD
                || Math.abs(dragCurContentY - dragStartContentY) >= DRAG_THRESHOLD;
    }

    /** Selectable items intersecting the drag rectangle (a point for a plain click). */
    private List<SelectableItemView> dragHits() {
        int x1 = Math.min(dragStartX, dragCurX), x2 = Math.max(dragStartX, dragCurX);
        int y1 = Math.min(dragStartContentY, dragCurContentY), y2 = Math.max(dragStartContentY, dragCurContentY);
        int scroll = itemGridView.getScrollOffset();
        List<SelectableItemView> hits = new ArrayList<>();
        for (var child : itemGridView.getChilds()) {
            if (!(child instanceof SelectableItemView v) || v.alreadyExists) continue;
            var p = v.getGlobalPosition();
            int top = p.y + scroll;
            if (p.x <= x2 && p.x + v.getWidth() >= x1 && top <= y2 && top + v.getHeight() >= y1) hits.add(v);
        }
        return hits;
    }

    private void clearDragPreview() {
        for (var child : itemGridView.getChilds())
            if (child instanceof SelectableItemView v) v.dragPreview = 0;
    }

    /** Draws the selection rectangle above all children (clamped to the grid viewport). */
    @Override
    public void renderInternal() {
        super.renderInternal();
        if (!dragging || !isRealDrag()) return;
        var gp = itemGridView.getGlobalPosition();
        var tp = getGlobalPosition();
        int scroll = itemGridView.getScrollOffset();
        int x1 = Math.max(Math.min(dragStartX, dragCurX), gp.x);
        int x2 = Math.min(Math.max(dragStartX, dragCurX), gp.x + itemGridView.getContainerWidth());
        int y1 = Math.max(Math.min(dragStartContentY, dragCurContentY) - scroll, gp.y);
        int y2 = Math.min(Math.max(dragStartContentY, dragCurContentY) - scroll, gp.y + itemGridView.getHeight());
        if (x2 <= x1 || y2 <= y1) return;
        int color = dragRemove ? 0xFFFF4040 : 0xFF40FF40;
        graphicsPushPose();
        graphicsTranslate(getX(), getY());
        drawRect(x1 - tp.x, y1 - tp.y, x2 - x1, y2 - y1, (color & 0x00FFFFFF) | 0x30000000);
        drawFrame(x1 - tp.x, y1 - tp.y, x2 - x1, y2 - y1, color, 1);
        graphicsPopPose();
    }

    @Override
    protected void render() {
        // SM-408: stop a drag whose release was missed (e.g. released outside the window)
        if (dragging && !isLeftMouseButtonDown()) dragging = false;
        if (dragging) {
            updateDrag();
            boolean real = isRealDrag();
            Set<SelectableItemView> hits = real ? new HashSet<>(dragHits()) : Collections.emptySet();
            for (var child : itemGridView.getChilds()) {
                if (!(child instanceof SelectableItemView v)) continue;
                // Preview only items whose state would actually change
                v.dragPreview = hits.contains(v) && (dragRemove ? v.selected : !v.selected) ? (dragRemove ? 2 : 1) : 0;
            }
        }

        // Process deferred rebuilds safely outside event propagation
        if (itemGridDirty) {
            itemGridDirty = false;
            rebuildItemGrid();
        }
        if (selectedListDirty) {
            selectedListDirty = false;
            rebuildSelectedList();
        }

        // Highlight the selected category button. The buttons show translated names (SM-373),
        // so compare the stored name of the category built at the same index.
        for (int i = 0; i < categoryButtons.size(); i++) {
            boolean selected = i < visibleCategories.size()
                    && visibleCategories.get(i).getCategory().equals(selectedCategory);
            categoryButtons.get(i).setBackgroundColor(selected ? 0xFF4a6fa5 : Button.DEFAULT_BACKGROUND_COLOR);
        }
    }

    @Override
    protected void layoutChanged() {
        int width = getWidth() - 2 * padding;
        int height = getHeight() - 2 * padding;
        int eh = defaultElementHeight;

        // 3-column layout: [categories | search+items | selected]
        // SM-410: the left column also holds the category search row (label + field), so keep it wide enough
        int catSearchLabelWidth = categorySearchLabel.getTextWidth(categorySearchLabel.getText()) + 2 * categorySearchLabel.getPadding();
        int catWidth = Math.max(width / 6, catSearchLabelWidth + spacing + 50);
        int rightWidth = width / 4;
        int midWidth = width - catWidth - rightWidth - 2 * spacing;

        int midX = padding + catWidth + spacing;
        int rightX = midX + midWidth + spacing;

        // Left column: category list (full height)
        categorySearchLabel.setBounds(padding, padding, catSearchLabelWidth, 15);
        categorySearchField.setBounds(categorySearchLabel.getRight() + spacing, padding,
                catWidth - catSearchLabelWidth - spacing, 15);
        int catListTop = categorySearchField.getBottom() + spacing;
        categoryListView.setBounds(padding, catListTop, catWidth, height - (catListTop - padding));

        // Middle column: search bar on top, Select-all/Deselect-all row
        // beneath it, then the item grid filling the rest.
        int searchLabelWidth = searchLabel.getTextWidth(searchLabel.getText()) + 4;
        searchLabel.setBounds(midX, padding, searchLabelWidth, 15);
        searchField.setBounds(searchLabel.getRight() + spacing, padding, midWidth - searchLabelWidth - spacing, 15);

        // Row with the two bulk-selection buttons, split 50/50 across the
        // middle column width. The remainder of `midWidth` after the spacing
        // is distributed to the right button so the row lines up exactly with
        // the item grid on either side.
        int bulkRowY = searchLabel.getBottom() + spacing;
        int bulkLeftW = (midWidth - spacing) / 2;
        int bulkRightW = midWidth - bulkLeftW - spacing;
        selectAllButton.setBounds(midX, bulkRowY, bulkLeftW, eh);
        deselectAllButton.setBounds(selectAllButton.getRight() + spacing, bulkRowY, bulkRightW, eh);

        int gridTop = selectAllButton.getBottom() + spacing;
        int gridHeight = height - (gridTop - padding);
        itemGridView.setBounds(midX, gridTop, midWidth, gridHeight);
        int containerWidth = itemGridView.getContainerWidth();
        itemGridLayout.columns = Math.max(1, containerWidth / ItemView.DEFAULT_WIDTH);

        // Right column: selected items label, list, buttons
        selectedLabel.setBounds(rightX, padding, rightWidth, eh);

        int btnHeight = eh;
        int bottomBtnsHeight = btnHeight * 3 + 2 * spacing;
        int listTop = selectedLabel.getBottom() + spacing;
        int listHeight = height - eh - spacing - bottomBtnsHeight - spacing;
        selectedItemsView.setBounds(rightX, listTop, rightWidth, listHeight);

        clearButton.setBounds(rightX, selectedItemsView.getBottom() + spacing, rightWidth, btnHeight);
        manualButton.setBounds(rightX, clearButton.getBottom() + spacing, rightWidth, btnHeight);
        createButton.setBounds(rightX, manualButton.getBottom() + spacing, rightWidth, btnHeight);
    }

    // ---- Inner classes ----

    /**
     * An item icon in the grid that can be toggled for selection.
     * Shows a green overlay when selected, and a dark overlay when a market already exists.
     */
    private class SelectableItemView extends ItemView {
        private final String presetKey;
        private boolean selected;
        private final boolean alreadyExists;
        private final MarketPreset preset;
        // SM-408: drag-rectangle preview: 0 = none, 1 = would be selected, 2 = would be deselected
        private int dragPreview = 0;

        SelectableItemView(ItemStack stack, String presetKey, boolean selected, boolean alreadyExists, MarketPreset preset) {
            super(stack);
            this.presetKey = presetKey;
            this.selected = selected;
            this.alreadyExists = alreadyExists;
            this.preset = preset;

            // Build tooltip (includes enchantment/potion names via ClientPlayerUtilities)
            String tooltip = ClientPlayerUtilities.getItemDisplayText(stack);
            tooltip += "\n" + Texts.PRICE_LABEL.getString() + ": " + String.format(Locale.ROOT, "%.1f", preset.getDefaultPrice());
            tooltip += "\n" + Texts.ABUNDANCE_LABEL.getString() + ": " + String.format(Locale.ROOT, "%.1f", preset.getNaturalAbundance());
            if (alreadyExists) {
                tooltip += "\n" + Texts.ALREADY_EXISTS.getString();
            }
            String finalTooltip = tooltip;
            setHoverTooltipSupplier(() -> finalTooltip);
            setHoverTooltipMousePositionAlignment(Alignment.TOP_RIGHT);
            setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
            setShowTooltip(false); // Disable item tooltip, use custom one
        }

        @Override
        public void renderBackground() {
            super.renderBackground();
            if (alreadyExists) {
                // Dark overlay for existing markets
                drawRect(0, 0, getWidth(), getHeight(), 0x80000000);
            } else if (selected) {
                // Green overlay for selected items
                drawRect(0, 0, getWidth(), getHeight(), 0x6000FF00);
            }
            if (dragPreview == 1) {
                drawRect(0, 0, getWidth(), getHeight(), 0xA000FF00);
            } else if (dragPreview == 2) {
                drawRect(0, 0, getWidth(), getHeight(), 0xA0FF3030);
            }
            if (isMouseOver() && !alreadyExists && !dragging) {
                drawRect(0, 0, getWidth(), getHeight(), 0x40FFFFFF);
            }
        }
    }

    /**
     * Entry in the selected items list showing the item icon, name, price, and abundance.
     */
    private class SelectedItemEntry extends StockMarketGuiElement {
        // One line per preset setting: bullet + name at full font, value at reduced font
        // (matches StockMarketGuiElement.hoverToolTipFontSize, the codebase's standard for
        // subordinate text). Four settings → four rows + the top name/remove row.
        private static final int BULLET_ROW_HEIGHT = 10;
        private static final float VALUE_FONT_SCALE = StockMarketGuiElement.hoverToolTipFontSize;

        private final ItemView itemView;
        private final Label nameLabel;
        private final Label priceNameLabel;
        private final Label priceValueLabel;
        private final Label abundanceNameLabel;
        private final Label abundanceValueLabel;
        private final Label orderbookNameLabel;
        private final Label orderbookValueLabel;
        private final Label autosubNameLabel;
        private final Label autosubValueLabel;
        private final Button removeButton;

        SelectedItemEntry(ItemStack stack, MarketPreset preset, String presetKey) {
            super();
            setEnableBackground(true);

            itemView = new ItemView(stack);
            nameLabel = new Label(stack.getHoverName().getString());

            // Fix 1: name labels also use the reduced scale so the whole bullet list
            // reads as a compact block of secondary text under the item name.
            priceNameLabel = new Label("- " + Texts.PRICE_LABEL.getString() + ":");
            priceNameLabel.setTextFontScale(VALUE_FONT_SCALE);
            priceValueLabel = new Label(String.format(Locale.ROOT, "%.2f", preset.getDefaultPrice()));
            priceValueLabel.setTextFontScale(VALUE_FONT_SCALE);

            abundanceNameLabel = new Label("- " + Texts.ABUNDANCE_LABEL.getString() + ":");
            abundanceNameLabel.setTextFontScale(VALUE_FONT_SCALE);
            abundanceValueLabel = new Label(String.format(Locale.ROOT, "%.2f", preset.getNaturalAbundance()));
            abundanceValueLabel.setTextFontScale(VALUE_FONT_SCALE);

            orderbookNameLabel = new Label("- " + Texts.ORDERBOOK_ENABLED_LABEL.getString() + ":");
            orderbookNameLabel.setTextFontScale(VALUE_FONT_SCALE);
            orderbookValueLabel = new Label(onOff(preset.isOrderbookEnabled()));
            orderbookValueLabel.setTextFontScale(VALUE_FONT_SCALE);

            autosubNameLabel = new Label("- " + Texts.IGNORE_PLUGIN_AUTOSUBSCRIBE_LABEL.getString() + ":");
            autosubNameLabel.setTextFontScale(VALUE_FONT_SCALE);
            autosubValueLabel = new Label(onOff(!preset.isIgnorePluginAutosubscribe())); // SM-551: shown inverted
            autosubValueLabel.setTextFontScale(VALUE_FONT_SCALE);

            removeButton = new Button("x", () -> {
                selectedPresets.remove(presetKey);
                itemGridDirty = true;
                selectedListDirty = true;
            });
            removeButton.setBackgroundColor(0xFFe8711c);
            removeButton.setHoverColor(0xFFe04c12);

            addChild(itemView);
            addChild(nameLabel);
            addChild(priceNameLabel);
            addChild(priceValueLabel);
            addChild(abundanceNameLabel);
            addChild(abundanceValueLabel);
            addChild(orderbookNameLabel);
            addChild(orderbookValueLabel);
            addChild(autosubNameLabel);
            addChild(autosubValueLabel);
            addChild(removeButton);

            // Title row + 4 bullet rows + padding.
            setHeight(defaultElementHeight + 4 * (BULLET_ROW_HEIGHT + spacing) + 2 * spacing);
        }

        @Override
        protected void render() {
            // No dynamic rendering
        }

        @Override
        protected void layoutChanged() {
            int w = getWidth() - 2 * padding;
            int btnSize = 16;

            itemView.setBounds(padding, padding, 16, 16);
            nameLabel.setBounds(itemView.getRight() + spacing, padding, w - 16 - btnSize - 2 * spacing, defaultElementHeight);
            removeButton.setBounds(nameLabel.getRight() + spacing, padding, btnSize, btnSize);

            // Bullet rows underneath. The value column starts at ~55% of the row width so
            // the eye can scan the names first; both columns start left-aligned so any
            // shorter name still lines up with its sibling.
            int rowY = nameLabel.getBottom() + spacing;
            int nameCol = padding;
            // Fix 1: split shifted from 55% → 70% to give long setting names (e.g.
            // "Ignore Plugin Autosubscribe:") room to render without overlapping the
            // value column.
            int valueCol = padding + (int) (w * 0.70f);
            int nameW = valueCol - nameCol - spacing;
            int valueW = w - (valueCol - padding);

            priceNameLabel.setBounds(nameCol, rowY, nameW, BULLET_ROW_HEIGHT);
            priceValueLabel.setBounds(valueCol, rowY, valueW, BULLET_ROW_HEIGHT);
            rowY += BULLET_ROW_HEIGHT + spacing;

            abundanceNameLabel.setBounds(nameCol, rowY, nameW, BULLET_ROW_HEIGHT);
            abundanceValueLabel.setBounds(valueCol, rowY, valueW, BULLET_ROW_HEIGHT);
            rowY += BULLET_ROW_HEIGHT + spacing;

            orderbookNameLabel.setBounds(nameCol, rowY, nameW, BULLET_ROW_HEIGHT);
            orderbookValueLabel.setBounds(valueCol, rowY, valueW, BULLET_ROW_HEIGHT);
            rowY += BULLET_ROW_HEIGHT + spacing;

            autosubNameLabel.setBounds(nameCol, rowY, nameW, BULLET_ROW_HEIGHT);
            autosubValueLabel.setBounds(valueCol, rowY, valueW, BULLET_ROW_HEIGHT);
        }
    }
}
