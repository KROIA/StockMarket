package net.kroia.stockmarket.screen;

import com.google.gson.JsonObject;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.elements.*;
import net.kroia.modutilities.gui.elements.ItemSelectionView;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetManager;
import net.kroia.stockmarket.api.preset.IAsyncPresetManager;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.screen.uiElements.ApplyButton;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * Tab content element for editing market preset prices and abundance values.
 * Shows category buttons along the top, a search bar, a scrollable list of
 * preset entries with editable text fields, and a save button at the bottom.
 *
 * <pre>
 * +-Categories-+--Search: ___________________-+
 * | CommonBlock| [Icon] [name] [Price] [Abund]|
 * | Wood       | [Icon] [name] [Price] [Abund]|
 * | Ore        | ...                          |
 * | Food       |                              |
 * | ...        |                              |
 * |            | [status]              [Save] |
 * +------------+------------------------------+
 * </pre>
 */
public class PresetEditorTab extends StockMarketGuiElement {

    private static class Texts {
        private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".preset_editor_tab.";
        public static final Component SEARCH_ITEM = Component.translatable(PREFIX + "search_item");
        public static final Component SEARCH_CATEGORY = Component.translatable(PREFIX + "search_category");
        public static final Component CATEGORY_SEARCH_TOOLTIP = Component.translatable(PREFIX + "category_search.tooltip");
        public static final Component SAVE = Component.translatable(PREFIX + "save");
        public static final Component PRICE = Component.translatable(PREFIX + "price");
        public static final Component ABUNDANCE = Component.translatable(PREFIX + "abundance");
        public static final Component ABUNDANCE_TOOLTIP = Component.translatable(PREFIX + "abundance_tooltip");
        public static final Component MAX_ORDER = Component.translatable(PREFIX + "max_order");
        public static final Component MAX_ORDER_TOOLTIP = Component.translatable(PREFIX + "max_order_tooltip");
        public static final Component SAVED_OK = Component.translatable(PREFIX + "saved_ok");
        public static final String SAVE_FAILED = PREFIX + "save_failed";
        public static final String DELETE_FAILED = PREFIX + "delete_failed";
        public static final Component SAVE_PICKER_OPEN = Component.translatable(PREFIX + "save.picker_open");

        // Category/item management labels
        public static final Component NEW_CATEGORY = Component.translatable(PREFIX + "new_category");
        public static final Component RENAME = Component.translatable(PREFIX + "rename");
        public static final Component DELETE = Component.translatable(PREFIX + "delete");
        public static final Component ADD_ITEM = Component.translatable(PREFIX + "add_item");
        public static final Component CONFIRM = Component.translatable(PREFIX + "confirm");

        // T-152: label for the "+ From Inventory" button — opens the inventory picker mode.
        public static final Component ADD_FROM_INVENTORY = Component.translatable(
                "gui." + StockMarketMod.MOD_ID + ".preset_editor.add_from_inventory");

        // T-154: tooltip for the small X close button on picker headers.
        public static final Component CLOSE_PICKER = Component.translatable(
                "gui." + StockMarketMod.MOD_ID + ".preset_editor.close_picker");
    }

    // Scrollable vertical list of category buttons (left panel)
    private final ListView categoryListView;
    private final List<Button> categoryButtons = new ArrayList<>();
    // SM-410: category search (caption + field) above the category list; hides categories without a matching item
    private final Label categorySearchLabel;
    private final TextBox categorySearchField;
    // SM-410: categories currently shown as buttons (same index as categoryButtons)
    private final List<MarketPresetCategory> visibleCategories = new ArrayList<>();
    // Search bar
    private final Label searchLabel;
    private final TextBox searchField;
    // Scrollable list of preset entry widgets
    private final ListView itemGridView;
    // Save button at the bottom
    private final ApplyButton saveButton; // amber while something is unsaved

    // Currently selected category name (null = none)
    private @Nullable String selectedCategory;
    // Dirty flag for deferred grid rebuild
    private boolean itemGridDirty = false;

    // SM-552: unsaved edits and item changes, kept with the category they belong to
    private final PresetEdits edits = new PresetEdits();
    // SM-550: result of the last Save / Delete
    private final Label statusLabel = new Label("");
    // Cached categories fetched asynchronously from the server
    private final List<MarketPresetCategory> cachedCategories = new ArrayList<>();

    // Category management buttons (below category list)
    private final Button newCategoryButton;
    private final Button renameCategoryButton;
    private final Button deleteCategoryButton;

    // Inline text input for new/rename category (shown/hidden dynamically)
    private final TextBox categoryNameInput;
    private final Label nameRefusedLabel = new Label("");
    private final Button categoryNameConfirmButton;
    private boolean showCategoryNameInput = false;
    private boolean isCategoryRename = false; // true = rename mode, false = new category mode

    // Add item mode: toggles between preset list and item picker
    private final ItemSelectionView itemSelectionView;
    private final Button addItemButton;
    private final Button cancelAddItemButton;
    private boolean addItemMode = false;

    // T-152: "Add from inventory" mode — picks any ItemStack the player is currently
    // holding (with real components) and adds it to the selected category. Mirrors
    // addItemMode's enter/exit contract.
    private final VerticalListView inventoryPickerView;
    private final Button addFromInventoryButton;
    private final Button cancelAddFromInventoryButton;
    private boolean addFromInventoryMode = false;

    // SM-504: told after every successful preset save so the other tabs reload their preset lists
    private @Nullable Runnable onPresetsChanged;
    public void setOnPresetsChanged(@Nullable Runnable callback) { this.onPresetsChanged = callback; }
    private void presetsChanged() { if (onPresetsChanged != null) onPresetsChanged.run(); }

    public PresetEditorTab() {
        super();
        setEnableBackground(false);

        // Category list (scrollable vertical list on the left)
        categoryListView = new VerticalListView();
        LayoutVertical catLayout = new LayoutVertical();
        catLayout.stretchX = true;
        catLayout.stretchY = false;
        categoryListView.setLayout(catLayout);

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
        searchField.setOnTextChanged(s -> itemGridDirty = true);

        // Scrollable item list
        itemGridView = new VerticalListView();
        LayoutVertical layout = new LayoutVertical();
        layout.stretchX = true;
        layout.stretchY = false;
        itemGridView.setLayout(layout);

        // Save button
        saveButton = new ApplyButton(Texts.SAVE.getString(), this::onSaveClicked);
        saveButton.setHoverTooltipSupplier(() -> addItemMode || addFromInventoryMode ? Texts.SAVE_PICKER_OPEN.getString() : "");
        saveButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

        // Category management buttons
        newCategoryButton = new Button(Texts.NEW_CATEGORY.getString(), this::onNewCategoryClicked);
        renameCategoryButton = new Button(Texts.RENAME.getString(), this::onRenameCategoryClicked);
        deleteCategoryButton = new Button(Texts.DELETE.getString(), this::onDeleteCategoryClicked);
        deleteCategoryButton.setBackgroundColor(0xFFc0392b);
        deleteCategoryButton.setHoverColor(0xFFe74c3c);

        // Inline category name input (hidden by default)
        categoryNameInput = new TextBox();
        categoryNameInput.setEnabled(false);
        categoryNameConfirmButton = new Button(Texts.CONFIRM.getString(), this::onCategoryNameConfirmed);
        categoryNameConfirmButton.setEnabled(false);

        // Item selection view for adding items (hidden by default)
        itemSelectionView = new ItemSelectionView(this::onItemSelectedFromPicker);
        itemSelectionView.setEnabled(false);

        // Add/Cancel item buttons
        addItemButton = new Button(Texts.ADD_ITEM.getString(), this::onAddItemClicked);
        addItemButton.setBackgroundColor(0xFF2980b9);
        addItemButton.setHoverColor(0xFF3498db);
        // T-154: Cancel became a small square "X" button in the picker header row.
        cancelAddItemButton = new Button("X", this::onCancelAddItemClicked);
        cancelAddItemButton.setHoverTooltipSupplier(Texts.CLOSE_PICKER::getString);
        cancelAddItemButton.setEnabled(false);

        // T-152: inventory picker. Container stacks two sub-grids vertically:
        // 3x9 main inventory on top, 1x9 hotbar below, with a small vanilla-style
        // vertical gap between them. Each sub-grid is built with its own LayoutGrid
        // in rebuildInventoryPicker().
        inventoryPickerView = new VerticalListView();
        inventoryPickerView.setEnableBackground(true);
        inventoryPickerView.setLayout(new LayoutVertical(0, 4, false, false));
        inventoryPickerView.setEnabled(false);

        addFromInventoryButton = new Button(Texts.ADD_FROM_INVENTORY.getString(), this::onAddFromInventoryClicked);
        addFromInventoryButton.setBackgroundColor(0xFF2980b9);
        addFromInventoryButton.setHoverColor(0xFF3498db);
        // T-154: Cancel became a small square "X" button in the picker header row.
        cancelAddFromInventoryButton = new Button("X", this::onCancelAddFromInventoryClicked);
        cancelAddFromInventoryButton.setHoverTooltipSupplier(Texts.CLOSE_PICKER::getString);
        cancelAddFromInventoryButton.setEnabled(false);

        // T-155 fix B: red background on the close "X" buttons so the destructive
        // close action stands out. Matches deleteCategoryButton's red palette.
        cancelAddItemButton.setBackgroundColor(0xFFc0392b);
        cancelAddItemButton.setHoverColor(0xFFe74c3c);
        cancelAddFromInventoryButton.setBackgroundColor(0xFFc0392b);
        cancelAddFromInventoryButton.setHoverColor(0xFFe74c3c);

        // Add children
        addChild(categorySearchLabel);
        addChild(categorySearchField);
        addChild(categoryListView);
        addChild(searchLabel);
        addChild(searchField);
        addChild(itemGridView);
        addChild(saveButton);
        addChild(statusLabel);
        addChild(newCategoryButton);
        addChild(renameCategoryButton);
        addChild(deleteCategoryButton);
        addChild(categoryNameInput);
        nameRefusedLabel.setEnabled(false);
        addChild(nameRefusedLabel);
        addChild(categoryNameConfirmButton);
        addChild(itemSelectionView);
        addChild(addItemButton);
        addChild(cancelAddItemButton);
        addChild(inventoryPickerView);
        addChild(addFromInventoryButton);
        addChild(cancelAddFromInventoryButton);

        // T-123 (untrusted slave gate): every editing input on this tab writes
        // to the master via PresetUpdateRequest / preset category mutations.
        // Disable them all so a user on an untrusted slave sees the presets
        // read-only (they can still browse categories and see current values).
        if (isUntrustedSlave()) {
            saveButton.setEnabled(false);
            newCategoryButton.setEnabled(false);
            renameCategoryButton.setEnabled(false);
            deleteCategoryButton.setEnabled(false);
            addItemButton.setEnabled(false);
            addFromInventoryButton.setEnabled(false);
        }

        // Fetch categories from server asynchronously
        loadCategoriesFromServer();
    }

    /**
     * Fetches categories from the server asynchronously and builds the UI when data arrives.
     */
    private void loadCategoriesFromServer() {
        IAsyncPresetManager pm = getPresetManager();
        if (pm == null) return;
        pm.getCategoriesAsync().thenAccept(categories -> {
            runNextTick(() -> {
                if (categories == null) return; // SM-533: refused
                cachedCategories.clear();
                cachedCategories.addAll(categories);
                buildCategoryButtons();
            });
        });
    }

    /**
     * Builds category buttons from the cached categories.
     */
    private void buildCategoryButtons() {
        categoryListView.removeChilds();
        categoryButtons.clear();

        visibleCategories.clear();
        // SM-410: same filter as the Create Markets tab (display name or item ID, empty = all)
        String catSearch = categorySearchField.getText().toLowerCase().trim();
        for (MarketPresetCategory category : cachedCategories) {
            if (!catSearch.isEmpty() && category.getPresets().stream().noneMatch(p -> CreateMarketTab.presetMatches(p, catSearch)))
                continue;
            visibleCategories.add(category);
            // SM-373: show the translated name; selection, rename, save and delete keep the stored name
            Button btn = new Button(category.displayName(Minecraft.getInstance().options.languageCode),
                    () -> onCategorySelected(category.getCategory()));
            btn.setHeight(defaultElementHeight);
            categoryButtons.add(btn);
            categoryListView.addChild(btn);
        }
        layoutChangedInternal(); // SM-365: the category column is measured from the button texts

        // Keep the selection while its category is still visible; otherwise pick the first visible one (or none)
        boolean stillVisible = selectedCategory != null
                && visibleCategories.stream().anyMatch(c -> c.getCategory().equals(selectedCategory));
        if (!stillVisible) {
            selectedCategory = visibleCategories.isEmpty() ? null : visibleCategories.get(0).getCategory();
        }
        rebuildItemGrid();
    }

    /**
     * Called when a category button is clicked.
     */
    private void onCategorySelected(String category) {
        selectedCategory = category;
        searchField.setText("");
        statusLabel.setText("");
        rebuildItemGrid();
    }

    /**
     * Rebuilds the item grid for the currently selected category, applying the search filter.
     */
    private void rebuildItemGrid() {
        itemGridView.removeChilds();

        if (selectedCategory == null) return;

        MarketPresetCategory category = findCategory(selectedCategory);
        if (category == null) return;

        String searchText = searchField.getText().toLowerCase().trim();

        for (MarketPreset preset : category.getPresets()) {
            ItemStack stack = preset.toItemStack();
            if (stack.isEmpty()) continue;

            // Apply search filter on display name, registry ID, and component text (enchantments, potions, etc.)
            String displayName = stack.getHoverName().getString().toLowerCase();
            if (!searchText.isEmpty()
                    && !displayName.contains(searchText)
                    && !preset.getItemId().toLowerCase().contains(searchText)
                    && !ClientPlayerUtilities.getItemDisplayText(stack).toLowerCase().contains(searchText)) {
                continue;
            }

            // Use edited values if available, otherwise use original preset values
            PresetEntryWidget entry = new PresetEntryWidget(stack, preset, edits.shown(selectedCategory, preset));
            itemGridView.addChild(entry);
        }
    }

    // ---- Category management ----

    private void onNewCategoryClicked() {
        isCategoryRename = false;
        categoryNameInput.setText("");
        showCategoryNameInput(true);
    }

    private void onRenameCategoryClicked() {
        if (selectedCategory == null) return;
        isCategoryRename = true;
        categoryNameInput.setText(selectedCategory);
        showCategoryNameInput(true);
    }

    private void onDeleteCategoryClicked() {
        if (selectedCategory == null) return;
        IAsyncPresetManager pm = getPresetManager();
        if (pm == null) return;

        String toDelete = selectedCategory;
        pm.deleteCategoryAsync(toDelete).thenAccept(success -> {
            runNextTick(() -> {
                if (success) {
                    cachedCategories.removeIf(c -> c.getCategory().equals(toDelete));
                    if (selectedCategory != null && selectedCategory.equals(toDelete)) {
                        selectedCategory = cachedCategories.isEmpty() ? null : cachedCategories.get(0).getCategory();
                    }
                    edits.drop(toDelete);
                    presetsChanged();
                    buildCategoryButtons();
                    rebuildItemGrid();
                } else {
                    showStatus(Component.translatable(Texts.DELETE_FAILED, toDelete).getString(), false);
                }
            });
        });
    }

    private void onCategoryNameConfirmed() {
        String name = categoryNameInput.getText().trim();
        if (name.isEmpty()) return;

        IAsyncPresetManager pm = getPresetManager();
        if (pm == null) return;

        // SM-541: a taken name too, because saving a "new" category would replace the existing one with an empty one
        boolean unchanged = isCategoryRename && name.equals(selectedCategory);
        if (!unchanged && (!MarketPresetManager.isValidName(name) || findCategory(name) != null)) {
            showNameRefused(name);
            return;
        }

        if (isCategoryRename) {
            if (selectedCategory == null) return;
            String oldName = selectedCategory;
            pm.renameCategoryAsync(oldName, name).thenAccept(success -> {
                runNextTick(() -> {
                    if (success) {
                        MarketPresetCategory cat = findCategory(oldName);
                        if (cat != null) cat.setCategory(name);
                        edits.rename(oldName, name);
                        selectedCategory = name;
                        presetsChanged();
                        buildCategoryButtons();
                    } else {
                        showNameRefused(name);
                        return;
                    }
                    showCategoryNameInput(false);
                });
            });
        } else {
            MarketPresetCategory newCat = new MarketPresetCategory(name, new ArrayList<>());
            pm.saveCategoryAsync(newCat).thenAccept(success -> {
                runNextTick(() -> {
                    if (success) {
                        cachedCategories.add(newCat);
                        presetsChanged();
                        selectedCategory = name;
                        buildCategoryButtons();
                        rebuildItemGrid();
                    } else {
                        showNameRefused(name);
                        return;
                    }
                    showCategoryNameInput(false);
                });
            });
        }
    }

    /** The name input stays open, with the reason above the item grid. */
    private void showNameRefused(String name) {
        nameRefusedLabel.setText(Component.translatable("message.stockmarket.preset_category_refused", name).getString());
        nameRefusedLabel.setEnabled(true);
        layoutChanged();
    }

    private void showCategoryNameInput(boolean show) {
        nameRefusedLabel.setEnabled(false);
        showCategoryNameInput = show;
        categoryNameInput.setEnabled(show);
        categoryNameConfirmButton.setEnabled(show);
        newCategoryButton.setEnabled(!show);
        renameCategoryButton.setEnabled(!show);
        deleteCategoryButton.setEnabled(!show);
        layoutChanged();
    }

    // ---- Item add/remove ----

    private void onAddItemClicked() {
        // T-154 mutual exclusion: never allow both pickers open at once.
        if (addFromInventoryMode) exitAddFromInventoryMode();
        addItemMode = true;
        itemSelectionView.setEnabled(true);
        cancelAddItemButton.setEnabled(true);
        itemGridView.setEnabled(false);
        addItemButton.setEnabled(false);
        addFromInventoryButton.setEnabled(false);
        searchLabel.setEnabled(false);
        searchField.setEnabled(false);
        saveButton.setInteractive(false);
        layoutChanged();
    }

    private void onCancelAddItemClicked() {
        // T-154 fix #1: defer mutation. Clicking Cancel dispatches through
        // GuiElement.mouseClickedInternal which is iterating child list; exiting
        // the mode calls removeChilds() on the picker which would CME.
        // tell() unconditionally enqueues for the next tick — execute() would
        // run inline on the render thread and still CME.
        runNextTick(this::exitAddItemMode);
    }

    private void exitAddItemMode() {
        addItemMode = false;
        itemSelectionView.setEnabled(false);
        cancelAddItemButton.setEnabled(false);
        itemGridView.setEnabled(true);
        addItemButton.setEnabled(true);
        addFromInventoryButton.setEnabled(true);
        searchLabel.setEnabled(true);
        searchField.setEnabled(true);
        saveButton.setInteractive(true);
        layoutChanged();
    }

    /**
     * Shared logic for adding a stack to the selected category — used by both
     * the registry picker and the inventory picker. Callers are responsible for
     * deferring via {@code runNextTick(...)} so that they
     * don't mutate widget trees while a click iterator is still active.
     */
    private void addStackToSelectedCategory(ItemStack stack) {
        if (selectedCategory == null || stack == null || stack.isEmpty()) return;

        MarketPresetCategory category = findCategory(selectedCategory);
        if (category == null) return;

        // Build a MarketPreset from the selected ItemStack.
        // serializeItemStack() internally normalizes the stack via BankSystem's
        // VolatileItemComponents.normalize(), so volatile components (e.g. TFC's
        // tfc:food creation date on creative-tab/JEI picker stacks) are stripped
        // before they can be frozen into the persisted preset JSON.
        JsonObject serialized = MarketPreset.serializeItemStack(stack);
        String itemId = serialized.get("id").getAsString();
        JsonObject components = serialized.has("components") ? serialized.getAsJsonObject("components") : null;
        MarketPreset newPreset = new MarketPreset(itemId, components, 10.0f, 100.0f); // price 10, abundance 100

        category.getPresets().add(newPreset);
        edits.changed(selectedCategory);
    }

    private void onItemSelectedFromPicker(ItemStack stack) {
        // T-154 fix #1: defer — ItemSelectionView dispatches this from inside
        // its child-list mouse iteration; exitAddItemMode() clears children →
        // ConcurrentModificationException without this deferral. tell() enqueues
        // for the next tick (execute() would run inline on the render thread).
        runNextTick(() -> {
            addStackToSelectedCategory(stack);
            exitAddItemMode();
            rebuildItemGrid();
        });
    }

    // ---- T-152: Add from inventory mode ----

    /**
     * Enters the "add from inventory" mode: the right panel switches from the
     * preset list to a grid of the player's current inventory items. The Save
     * button and other normal-mode controls are disabled while the picker is open.
     */
    private void onAddFromInventoryClicked() {
        // T-154 mutual exclusion: close the registry picker if it was open.
        if (addItemMode) exitAddItemMode();
        addFromInventoryMode = true;
        inventoryPickerView.setEnabled(true);
        cancelAddFromInventoryButton.setEnabled(true);
        itemGridView.setEnabled(false);
        addItemButton.setEnabled(false);
        addFromInventoryButton.setEnabled(false);
        searchLabel.setEnabled(false);
        searchField.setEnabled(false);
        saveButton.setInteractive(false);
        // layoutChanged() will size the picker view; rebuildInventoryPicker()
        // needs those bounds to compute cell sizes so we call it after.
        layoutChanged();
        rebuildInventoryPicker();
    }

    /**
     * Cancel button handler for the inventory picker — just exits the mode.
     */
    private void onCancelAddFromInventoryClicked() {
        // T-154 fix #1: defer — same CME reason as onCancelAddItemClicked.
        // tell() enqueues for next tick; execute() would run inline.
        runNextTick(this::exitAddFromInventoryMode);
    }

    /**
     * Restores the normal preset-list view after the inventory picker was open.
     * Re-enables Save and the other normal-mode controls, and clears the picker
     * grid so a subsequent open rebuilds it from the current inventory.
     */
    private void exitAddFromInventoryMode() {
        addFromInventoryMode = false;
        inventoryPickerView.setEnabled(false);
        cancelAddFromInventoryButton.setEnabled(false);
        itemGridView.setEnabled(true);
        addItemButton.setEnabled(true);
        addFromInventoryButton.setEnabled(true);
        searchLabel.setEnabled(true);
        searchField.setEnabled(true);
        saveButton.setInteractive(true);
        inventoryPickerView.removeChilds();
        layoutChanged();
    }

    /**
     * Populates the picker from the local player's inventory in a vanilla-style
     * layout: a 3x9 main-inventory grid on top and a 1x9 hotbar grid below,
     * separated by a small vertical gap. Each cell is a plain {@link ItemView}
     * (no chrome, no close button) that fires {@link #onInventoryItemSelected}
     * on left-click. Empty slots are rendered as invisible spacer elements so
     * grid positions still mirror the real inventory. Duplicates are
     * intentionally NOT collapsed — one cell per slot.
     */
    private void rebuildInventoryPicker() {
        inventoryPickerView.removeChilds();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        int pickerW = inventoryPickerView.getWidth();
        int pickerH = inventoryPickerView.getHeight();
        if (pickerW <= 0 || pickerH <= 0) return;

        // Task 1 (slot-size fix): vanilla inventory slots are 18px for a 16px
        // item — a 1px border on each side. Previously the cell was clamped to
        // 16..32 and ballooned to ~24px (≈1.5x the icon). Pin the cell to a
        // vanilla-like 18px so the slot hugs the item with just a thin frame.
        final int cellSize = 18;

        // Snapshot of the 36 main slots via getItem(i): Inventory.items became
        // private in 1.21.5, getItem(int) works on every version.
        List<ItemStack> items = new ArrayList<>(36);
        for (int i = 0; i < 36; i++) {
            items.add(mc.player.getInventory().getItem(i));
        }

        // Main inventory: 3 rows x 9 cols, slots 9..35 in row-major order.
        inventoryPickerView.addChild(buildSlotGrid(items, 9, 36, 3, cellSize));
        // Hotbar: 1 row x 9 cols, slots 0..8.
        inventoryPickerView.addChild(buildSlotGrid(items, 0, 9, 1, cellSize));
    }

    /**
     * Builds one inventory sub-grid (either the 3x9 main area or the 1x9
     * hotbar). Cells are stretched to {@code cellSize} by the grid layout.
     *
     * @param items     player's inventory backing list
     * @param startSlot inclusive start index into {@code items}
     * @param endSlot   exclusive end index into {@code items}
     * @param rows      number of rows in this sub-grid (always 9 columns)
     * @param cellSize  desired cell size in pixels
     */
    private GuiElement buildSlotGrid(List<ItemStack> items, int startSlot, int endSlot,
                                     int rows, int cellSize) {
        final int spacing = 1;
        final int columns = 9;
        GuiElement grid = new StockMarketGuiElement() {
            @Override protected void render() { }
            @Override protected void layoutChanged() { }
        };
        grid.setEnableBackground(false);
        // LayoutGrid signature: (padding, spacing, stretchX, stretchY, rows, columns, alignment).
        // stretchX/Y=true so LayoutGrid sizes each child to exactly one cell.
        grid.setLayout(new LayoutGrid(0, spacing, true, true, rows, columns, Alignment.TOP));
        grid.setSize(columns * cellSize + (columns - 1) * spacing,
                     rows * cellSize + (rows - 1) * spacing);

        for (int slot = startSlot; slot < endSlot; slot++) {
            ItemStack raw = slot < items.size() ? items.get(slot) : ItemStack.EMPTY;
            if (raw == null || raw.isEmpty()) {
                // Invisible spacer: keeps the grid cell reserved so non-empty
                // slots stay in their vanilla positions. Renders nothing.
                GuiElement spacer = new StockMarketGuiElement() {
                    @Override protected void render() { }
                    @Override protected void layoutChanged() { }
                };
                // Task 2: draw empty slots with the same background + frame as
                // occupied ones so the picker reads as a full vanilla-style grid
                // (empty cells are just an empty slot, not a hole).
                spacer.setEnableBackground(true);
                spacer.setEnableOutline(true);
                spacer.setSize(cellSize, cellSize);
                grid.addChild(spacer);
            } else {
                final ItemStack captured = raw.copy();
                // Plain ItemView cell with click-to-pick behavior. No close
                // button, no selection overlay — just the icon and a click
                // that forwards to the picker's selection handler.
                ItemView cell = new ItemView(captured) {
                    @Override
                    protected boolean mouseClickedOverElement(int button) {
                        if (button == net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT) {
                            // T-154 fix (resurfaced after inventory-picker rewrite):
                            // defer the selection callback so that no ancestor's
                            // child list is mutated while GuiElement.mouseClickedInternal
                            // is still iterating it (CME at GuiElement.java:1114).
                            // onInventoryItemSelected itself also defers, but wrapping
                            // here as well ensures the click dispatch returns cleanly
                            // before any mode/exit/rebuild logic runs. tell() enqueues
                            // for the next tick — execute() short-circuits and runs
                            // inline on the render thread, so it would still CME.
                            runNextTick(() -> onInventoryItemSelected(captured));
                            return true;
                        }
                        return false;
                    }
                };
                cell.setSize(cellSize, cellSize);
                // Task 2 (slot-border fix): ItemView disables its background and
                // outline in its constructor, so a filled slot showed only the
                // bare icon with no frame. Re-enable both here. The framework
                // draws the whole tree's backgrounds/outlines in a separate pass
                // (renderBackgroundInternal) BEFORE the foreground/item pass
                // (renderInternal), so the slot fill + frame always render behind
                // the item — even for occupied slots. ItemView centers the 16px
                // icon within the 18px cell (1px inset), leaving the outline
                // visible around the item rather than covered by it.
                cell.setEnableBackground(true);
                cell.setEnableOutline(true);
                grid.addChild(cell);
            }
        }
        return grid;
    }

    /**
     * Click handler for a MarketItemButton in the inventory picker grid.
     * Adds the picked stack to the currently selected category via the same
     * code path used by the registry picker, then exits the picker mode.
     */
    private void onInventoryItemSelected(ItemStack stack) {
        // T-154 fix #1: defer mutation — MarketItemButton dispatches this from
        // inside GuiElement.mouseClickedInternal's child iteration.
        // exitAddFromInventoryMode() clears the picker's children (36 buttons)
        // and CMEs the iterator without this deferral. tell() enqueues for the
        // next tick (execute() would run inline on the render thread).
        runNextTick(() -> {
            if (stack == null || stack.isEmpty()) return;
            addStackToSelectedCategory(stack);
            exitAddFromInventoryMode();
            rebuildItemGrid();
        });
    }

    private void removePresetFromCategory(MarketPreset preset) {
        if (selectedCategory == null) return;
        MarketPresetCategory category = findCategory(selectedCategory);
        if (category == null) return;

        category.getPresets().removeIf(p -> p.getUniqueKey().equals(preset.getUniqueKey()));
        edits.remove(selectedCategory, preset.getUniqueKey());
        itemGridDirty = true;
    }

    // ---- Save ----

    /**
     * SM-552: saves every category with unsaved price/abundance edits or added/removed items, not only the
     * shown one. A category that could not be saved keeps its edits and is named in the status line.
     */
    private void onSaveClicked() {
        IAsyncPresetManager pm = getPresetManager();
        if (pm == null) return;

        List<String> failed = new ArrayList<>();
        List<CompletableFuture<Void>> saves = new ArrayList<>();
        for (String name : edits.pending()) {
            MarketPresetCategory category = findCategory(name);
            if (category == null) {
                edits.drop(name);
                continue;
            }
            PresetEdits.Sent sent = edits.send(category);
            saves.add(pm.saveCategoryAsync(category).handle((success, error) -> {
                runNextTick(() -> {
                    if (error == null && Boolean.TRUE.equals(success)) {
                        edits.saved(sent);
                        presetsChanged();
                    } else {
                        edits.failed(sent);
                        failed.add(name);
                    }
                });
                return null;
            }));
        }
        if (saves.isEmpty()) return;
        statusLabel.setText("");
        // queued after the per-category tasks above, so "failed" is complete
        CompletableFuture.allOf(saves.toArray(new CompletableFuture[0])).thenRun(() -> runNextTick(() ->
                showStatus(failed.isEmpty() ? Texts.SAVED_OK.getString()
                        : Component.translatable(Texts.SAVE_FAILED, String.join(", ", failed)).getString(), failed.isEmpty())));
    }

    private void showStatus(String text, boolean ok) {
        statusLabel.setText(text);
        statusLabel.setTextColor(ok ? 0xFF55FF55 : 0xFFFF5555);
    }

    private @Nullable MarketPresetCategory findCategory(String name) {
        for (MarketPresetCategory cat : cachedCategories) {
            if (cat.getCategory().equals(name)) return cat;
        }
        return null;
    }

    @Override
    protected void render() {
        // Process deferred grid rebuild safely outside event propagation
        if (itemGridDirty) {
            itemGridDirty = false;
            rebuildItemGrid();
        }

        saveButton.setUnsaved(!edits.pending().isEmpty());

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

        // 2-column layout: [categories + buttons | content]. SM-365: the left column is as wide as
        // its longest (translated) button text, at most a fifth of the tab.
        int catTextWidth = 0;
        for (Button btn : categoryButtons) catTextWidth = Math.max(catTextWidth, btn.getTextWidth(btn.getText()));
        for (Button btn : List.of(newCategoryButton, renameCategoryButton, deleteCategoryButton, categoryNameConfirmButton))
            catTextWidth = Math.max(catTextWidth, btn.getTextWidth(btn.getText()));
        // + list frame, scrollbar and layout padding (8) and a few px so the text does not touch the edge
        // SM-410: wide enough for the category search row (caption + a usable field)
        int catSearchLabelWidth = categorySearchLabel.getTextWidth(categorySearchLabel.getText()) + 2 * categorySearchLabel.getPadding();
        int catWidth = Math.max(Math.min(width / 5, catTextWidth + 16), catSearchLabelWidth + spacing + 50);
        int rightWidth = width - catWidth - spacing;
        int rightX = padding + catWidth + spacing;

        // Left column: category search row on top, category list, management buttons at bottom
        categorySearchLabel.setBounds(padding, padding, catSearchLabelWidth, 15);
        categorySearchField.setBounds(categorySearchLabel.getRight() + spacing, padding,
                catWidth - catSearchLabelWidth - spacing, 15);
        int catListTop = padding + 15 + spacing;
        int catBtnHeight = eh;
        int catBtnAreaHeight;
        if (showCategoryNameInput) {
            catBtnAreaHeight = catBtnHeight + spacing + catBtnHeight; // text input + confirm
            int catListHeight = height - catBtnAreaHeight - spacing - (catListTop - padding);
            categoryListView.setBounds(padding, catListTop, catWidth, catListHeight);

            int btnY = categoryListView.getBottom() + spacing;
            categoryNameInput.setBounds(padding, btnY, catWidth, catBtnHeight);
            categoryNameConfirmButton.setBounds(padding, categoryNameInput.getBottom() + spacing, catWidth, catBtnHeight);
        } else {
            catBtnAreaHeight = catBtnHeight * 3 + spacing * 2; // new + rename + delete
            int catListHeight = height - catBtnAreaHeight - spacing - (catListTop - padding);
            categoryListView.setBounds(padding, catListTop, catWidth, catListHeight);

            int btnY = categoryListView.getBottom() + spacing;
            newCategoryButton.setBounds(padding, btnY, catWidth, catBtnHeight);
            renameCategoryButton.setBounds(padding, newCategoryButton.getBottom() + spacing, catWidth, catBtnHeight);
            deleteCategoryButton.setBounds(padding, renameCategoryButton.getBottom() + spacing, catWidth, catBtnHeight);
        }

        // Right column
        if (addItemMode) {
            // T-154: Cancel is now a small square "X" button in the top-right of
            // the picker header. The picker list starts BELOW the header (same
            // row as X) and only reserves one button row at the bottom for Save.
            int btnHeight = eh;
            int xSize = 16;
            cancelAddItemButton.setBounds(rightX + rightWidth - xSize, padding, xSize, xSize);
            int listTop = padding + xSize + spacing;
            int bottomReserved = btnHeight + spacing;
            int listHeight = Math.max(eh, padding + height - bottomReserved - listTop);
            itemSelectionView.setBounds(rightX, listTop, rightWidth, listHeight);
            // T-154: hide the bottom-row Add buttons while picking (setBounds off-panel).
            addItemButton.setBounds(0, 0, 0, 0);
            addFromInventoryButton.setBounds(0, 0, 0, 0);
        } else if (addFromInventoryMode) {
            int btnHeight = eh;
            int xSize = 16;
            cancelAddFromInventoryButton.setBounds(rightX + rightWidth - xSize, padding, xSize, xSize);
            int listTop = padding + xSize + spacing;
            int bottomReserved = btnHeight + spacing;
            int listHeight = Math.max(eh, padding + height - bottomReserved - listTop);
            inventoryPickerView.setBounds(rightX, listTop, rightWidth, listHeight);
            addItemButton.setBounds(0, 0, 0, 0);
            addFromInventoryButton.setBounds(0, 0, 0, 0);
            // T-154 CME fix (option c): do NOT rebuild the inventory picker from
            // layoutChanged(). This method can be re-entered during a click's
            // mouseClickedInternal dispatch (any callback that triggers a layout
            // pass on the tab tree cascades here), and rebuildInventoryPicker()
            // calls inventoryPickerView.removeChilds() which mutates
            // ScrollContainer.childs while GuiElement.mouseClickedInternal is
            // still iterating that same list at GuiElement.java:1114 →
            // ConcurrentModificationException. The picker is built exactly once
            // per mode entry in onAddFromInventoryClicked(). Cost: cell size
            // does not reflow if the parent tab resizes while the picker is
            // open — an acceptable trade for guaranteed no-CME.
        } else {
            // Normal mode: search bar + item grid + [add item | + from inventory] + save
            int searchLabelWidth = searchLabel.getTextWidth(searchLabel.getText()) + 4; // SM-365: measured
            searchLabel.setBounds(rightX, padding, searchLabelWidth, 15);
            searchField.setBounds(searchLabel.getRight() + spacing, padding, rightWidth - searchLabelWidth - spacing, 15);

            int btnHeight = eh;
            int saveWidth = rightWidth / 3; // SM-550: status line left of Save
            statusLabel.setBounds(rightX, padding + height - btnHeight, rightWidth - saveWidth - spacing, btnHeight);
            saveButton.setBounds(rightX + rightWidth - saveWidth, padding + height - btnHeight, saveWidth, btnHeight);
            // T-152: split the add-item row into two side-by-side buttons — registry
            // picker on the left, inventory picker on the right.
            int addRowY = saveButton.getTop() - spacing - btnHeight;
            int halfWidth = (rightWidth - spacing) / 2;
            addItemButton.setBounds(rightX, addRowY, halfWidth, btnHeight);
            addFromInventoryButton.setBounds(rightX + halfWidth + spacing, addRowY,
                    rightWidth - halfWidth - spacing, btnHeight);

            int gridTop = searchLabel.getBottom() + spacing;
            if (nameRefusedLabel.isEnabled()) {
                nameRefusedLabel.setBounds(rightX, gridTop, rightWidth, 15);
                gridTop = nameRefusedLabel.getBottom() + spacing;
            }
            int gridHeight = addRowY - spacing - gridTop;
            itemGridView.setBounds(rightX, gridTop, rightWidth, gridHeight);
        }
    }

    // ---- Inner class: single preset entry with editable price and abundance ----

    /**
     * A row in the preset editor grid showing an item icon, name, and editable
     * price/abundance text fields.
     */
    private class PresetEntryWidget extends StockMarketGuiElement {
        private final ItemView itemView;
        private final Label nameLabel;
        private final Label priceLabel;
        private final TextBox priceTextBox;
        private final Label abundanceLabel;
        private final TextBox abundanceTextBox;
        // Max volume of a single player order (MarketPreset.maxOrderVolume, 0 = unlimited)
        private final Label maxOrderLabel;
        private final TextBox maxOrderTextBox;
        // Toggles MarketPreset.orderbookEnabled — propagates into MarketSettings.virtualOrderbookEnabled
        // when a market is created from this preset.
        private final CheckBox orderbookEnabledCheckBox;
        // Unchecked sets MarketPreset.ignorePluginAutosubscribe — propagates into MarketSettings so the
        // ServerPluginManager skips this market in autoSubscribeNewMarket.
        private final CheckBox autosubscribeCheckBox; // shows the inverse of the stored "ignore" flag (SM-551)
        private final Button removeButton;
        private final MarketPreset originalPreset;
        private final String presetKey;
        /** False while the constructor fills the controls, so showing a row does not count as an edit (SM-552). */
        private final boolean built;
        /** True while the row is too narrow for the full checkbox labels (SM-365): the tooltips then name them. */
        private boolean checkboxesCut = false;

        PresetEntryWidget(ItemStack stack, MarketPreset preset, MarketPreset current) {
            super();
            this.originalPreset = preset;
            this.presetKey = preset.getUniqueKey();
            setEnableBackground(true);

            itemView = new ItemView(stack);
            itemView.setShowTooltip(false);
            // Custom tooltip with enchantment/potion names via ClientPlayerUtilities
            String itemTooltip = ClientPlayerUtilities.getItemDisplayText(stack);
            itemView.setHoverTooltipSupplier(() -> itemTooltip);
            itemView.setHoverTooltipMousePositionAlignment(Alignment.TOP_RIGHT);
            itemView.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            nameLabel = new Label(stack.getHoverName().getString());

            priceLabel = new Label(Texts.PRICE.getString());
            priceLabel.setAlignment(Label.Alignment.RIGHT);

            priceTextBox = new TextBox();
            priceTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));
            priceTextBox.setText(formatFloat(current.getDefaultPrice()));
            priceTextBox.setOnTextChanged(this::onPriceChanged);

            abundanceLabel = new Label(Texts.ABUNDANCE.getString());
            abundanceLabel.setAlignment(Label.Alignment.RIGHT);
            abundanceLabel.setHoverTooltipSupplier(Texts.ABUNDANCE_TOOLTIP::getString);
            abundanceLabel.setHoverTooltipMousePositionAlignment(Alignment.BOTTOM);
            abundanceLabel.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            abundanceTextBox = new TextBox();
            abundanceTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));
            abundanceTextBox.setText(formatFloat(current.getNaturalAbundance()));
            abundanceTextBox.setOnTextChanged(this::onAbundanceChanged);

            maxOrderLabel = new Label(Texts.MAX_ORDER.getString());
            maxOrderLabel.setAlignment(Label.Alignment.RIGHT);
            maxOrderLabel.setHoverTooltipSupplier(Texts.MAX_ORDER_TOOLTIP::getString);
            maxOrderLabel.setHoverTooltipMousePositionAlignment(Alignment.BOTTOM);
            maxOrderLabel.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            maxOrderTextBox = new TextBox();
            maxOrderTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 0));
            maxOrderTextBox.setText(Long.toString(current.getMaxOrderVolume()));
            maxOrderTextBox.setOnTextChanged(t -> onFieldChanged());

            orderbookEnabledCheckBox = new CheckBox(Component.translatable(
                    "gui." + StockMarketMod.MOD_ID + ".preset_editor_tab.orderbook_enabled").getString(),
                    this::onOrderbookEnabledChanged);
            orderbookEnabledCheckBox.setHoverTooltipSupplier(() -> checkboxTooltip(orderbookEnabledCheckBox,
                    "gui." + StockMarketMod.MOD_ID + ".preset_editor_tab.orderbook_enabled.tooltip"));
            orderbookEnabledCheckBox.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
            // Anchor the tooltip's TOP-RIGHT corner at the mouse so it renders to the LEFT
            // of the cursor — the checkboxes sit near the right edge of the row and a
            // default (top-left) anchor would push the tooltip off the visible area.
            orderbookEnabledCheckBox.setHoverTooltipMousePositionAlignment(Alignment.TOP_RIGHT);

            autosubscribeCheckBox = new CheckBox(Component.translatable(
                    "gui." + StockMarketMod.MOD_ID + ".preset_editor_tab.ignore_plugin_autosubscribe").getString(),
                    this::onIgnoreAutosubscribeChanged);
            // Initialize both checked states only after both fields are non-null:
            // setChecked fires the change listener → writeBack() reads both boxes.
            orderbookEnabledCheckBox.setChecked(current.isOrderbookEnabled());
            autosubscribeCheckBox.setChecked(!current.isIgnorePluginAutosubscribe());
            autosubscribeCheckBox.setHoverTooltipSupplier(() -> checkboxTooltip(autosubscribeCheckBox,
                    "gui." + StockMarketMod.MOD_ID + ".preset_editor_tab.ignore_plugin_autosubscribe.tooltip"));
            autosubscribeCheckBox.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
            autosubscribeCheckBox.setHoverTooltipMousePositionAlignment(Alignment.TOP_RIGHT);

            removeButton = new Button("x", () -> removePresetFromCategory(originalPreset));
            removeButton.setBackgroundColor(0xFFe8711c);
            removeButton.setHoverColor(0xFFe04c12);
            // Tooltip clarifies the destructive action — anchor at TOP_RIGHT so it
            // renders to the LEFT of the cursor (the button sits at the row's far right).
            removeButton.setHoverTooltipSupplier(() ->
                    Component.translatable("gui." + StockMarketMod.MOD_ID + ".preset_editor_tab.remove_preset.tooltip").getString());
            removeButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
            removeButton.setHoverTooltipMousePositionAlignment(Alignment.TOP_RIGHT);

            addChild(itemView);
            addChild(nameLabel);
            addChild(priceLabel);
            addChild(priceTextBox);
            addChild(abundanceLabel);
            addChild(abundanceTextBox);
            addChild(maxOrderLabel);
            addChild(maxOrderTextBox);
            addChild(orderbookEnabledCheckBox);
            addChild(autosubscribeCheckBox);
            addChild(removeButton);

            setHeight(24);
            built = true;
        }

        private void writeBack(float price, float abundance) {
            if (!built) return;
            MarketPreset edited = new MarketPreset(
                    originalPreset.getItemId(), originalPreset.components(), price, abundance,
                    orderbookEnabledCheckBox.isChecked(),
                    !autosubscribeCheckBox.isChecked());
            edited.setMaxOrderVolume(parseLong(maxOrderTextBox.getText(), originalPreset.getMaxOrderVolume()));
            edits.put(selectedCategory, presetKey, edited);
        }

        private void onFieldChanged() {
            float price = parseFloat(priceTextBox.getText(), originalPreset.getDefaultPrice());
            float abundance = parseFloat(abundanceTextBox.getText(), originalPreset.getNaturalAbundance());
            writeBack(price, abundance);
        }

        private void onPriceChanged(String text) {
            float price = parseFloat(text, -1f);
            if (price < 0) return;
            float abundance = parseFloat(abundanceTextBox.getText(), originalPreset.getNaturalAbundance());
            writeBack(price, abundance);
        }

        private void onAbundanceChanged(String text) {
            float abundance = parseFloat(text, -1f);
            if (abundance < 0) return;
            float price = parseFloat(priceTextBox.getText(), originalPreset.getDefaultPrice());
            writeBack(price, abundance);
        }

        private void onOrderbookEnabledChanged(Boolean enabled) {
            float price = parseFloat(priceTextBox.getText(), originalPreset.getDefaultPrice());
            float abundance = parseFloat(abundanceTextBox.getText(), originalPreset.getNaturalAbundance());
            writeBack(price, abundance);
        }

        private void onIgnoreAutosubscribeChanged(Boolean ignored) {
            float price = parseFloat(priceTextBox.getText(), originalPreset.getDefaultPrice());
            float abundance = parseFloat(abundanceTextBox.getText(), originalPreset.getNaturalAbundance());
            writeBack(price, abundance);
        }

        @Override
        protected void render() {
        }

        @Override
        protected void layoutChanged() {
            int w = getWidth() - 2 * padding;
            int h = getHeight();
            int iconSize = 16;
            int fieldHeight = h - 2;
            int removeBtnSize = 16;

            // SM-365: every width comes from its text's font width in the active language, so the
            // labels fit at any GUI scale and window size. The item name gets what is left (it
            // scrolls when too long, and the icon shows the name on hover).
            int priceLabelWidth = textSlot(priceLabel.getText());
            int abundanceLabelWidth = textSlot(abundanceLabel.getText());
            int maxOrderLabelWidth = textSlot(maxOrderLabel.getText());
            int priceFieldWidth = textSlot("000000.00");
            int abundanceFieldWidth = textSlot("000000");
            int maxOrderFieldWidth = abundanceFieldWidth;
            // CheckBox gives its label: width - box (height - 4) - 5 px (same rule as PluginManagementScreen)
            int boxOnly = (fieldHeight - 4) + 5;
            int orderbookCheckboxWidth = textSlot(orderbookEnabledCheckBox.getText()) + boxOnly + 4;
            int autosubCheckboxWidth = textSlot(autosubscribeCheckBox.getText()) + boxOnly + 4;

            int reservedFixed = iconSize + priceLabelWidth + priceFieldWidth + abundanceLabelWidth
                    + abundanceFieldWidth + maxOrderLabelWidth + maxOrderFieldWidth + removeBtnSize + 10 * spacing;
            int minNameWidth = 40;
            int nameLabelWidth = w - reservedFixed - orderbookCheckboxWidth - autosubCheckboxWidth;
            checkboxesCut = nameLabelWidth < minNameWidth;
            if (checkboxesCut) {
                // Too narrow for both full checkbox labels: they share what is left in proportion
                // and their tooltips start with the full label.
                nameLabelWidth = minNameWidth;
                int needed = orderbookCheckboxWidth + autosubCheckboxWidth;
                int checkboxTotal = Math.max(2 * boxOnly, w - reservedFixed - nameLabelWidth);
                orderbookCheckboxWidth = Math.max(boxOnly, checkboxTotal * orderbookCheckboxWidth / needed);
                autosubCheckboxWidth = Math.max(boxOnly, checkboxTotal - orderbookCheckboxWidth);
            }

            itemView.setBounds(padding, (h - iconSize) / 2, iconSize, iconSize);
            nameLabel.setBounds(itemView.getRight() + spacing, 1, nameLabelWidth, fieldHeight);

            priceLabel.setBounds(nameLabel.getRight() + spacing, 1, priceLabelWidth, fieldHeight);
            priceTextBox.setBounds(priceLabel.getRight() + spacing, 1, priceFieldWidth, fieldHeight);

            abundanceLabel.setBounds(priceTextBox.getRight() + spacing, 1, abundanceLabelWidth, fieldHeight);
            abundanceTextBox.setBounds(abundanceLabel.getRight() + spacing, 1, abundanceFieldWidth, fieldHeight);

            // Fix 2: checkbox HEIGHT must match the row's fieldHeight (same as price /
            // abundance textboxes). Passing checkboxWidth for both dimensions made the
            // widget interpret the box height as proportional to its width, which blew
            // up the whole row when the freed pixels went to the width. Only the WIDTH
            // is the variable dimension here — height stays fixed to the row.
            maxOrderLabel.setBounds(abundanceTextBox.getRight() + spacing, 1, maxOrderLabelWidth, fieldHeight);
            maxOrderTextBox.setBounds(maxOrderLabel.getRight() + spacing, 1, maxOrderFieldWidth, fieldHeight);

            orderbookEnabledCheckBox.setBounds(maxOrderTextBox.getRight() + spacing, 1,
                    orderbookCheckboxWidth, fieldHeight);

            autosubscribeCheckBox.setBounds(orderbookEnabledCheckBox.getRight() + spacing, 1,
                    autosubCheckboxWidth, fieldHeight);

            removeButton.setBounds(autosubscribeCheckBox.getRight() + spacing, (h - removeBtnSize) / 2, removeBtnSize, removeBtnSize);
        }

        /** Width that shows {@code text} in full in a Label: font width plus its padding and 2 px. */
        private int textSlot(String text) {
            return getTextWidth(text) + 4;
        }

        /** Checkbox tooltip: the full label first when {@link #checkboxesCut} cut it, then the description. */
        private String checkboxTooltip(CheckBox box, String descriptionKey) {
            String description = Component.translatable(descriptionKey).getString();
            return checkboxesCut ? box.getText() + "\n" + description : description;
        }
    }

    // ---- Utility ----

    /**
     * Formats a float for display in a text field, stripping trailing zeros.
     */
    private static String formatFloat(float value) {
        // Use up to 4 decimal places, strip trailing zeros
        String s = String.format(Locale.ROOT, "%.4f", value);
        // Remove trailing zeros after decimal point
        if (s.contains(".")) {
            s = s.replaceAll("0+$", "");
            s = s.replaceAll("\\.$", "");
        }
        return s;
    }

    /**
     * Parses a long from a string, returning defaultVal on failure.
     */
    private static long parseLong(String text, long defaultVal) {
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    /**
     * Parses a float from a string, returning defaultVal on failure.
     */
    private static float parseFloat(String text, float defaultVal) {
        try {
            return Float.parseFloat(text);
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    /**
     * Queues a task on the client main thread for the next tick. Unlike
     * {@code execute()}, this never runs inline, even when already on the main thread.
     *
     * @param task the task to run on the next client tick
     */
    private static void runNextTick(Runnable task) {
        Minecraft.getInstance().tell(task); // mc<=1.21.1
        //Minecraft.getInstance().schedule(task); // mc>=1.21.2
    }
}
