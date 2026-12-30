package net.kroia.stockmarket.screen.custom;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.ScreenNotice;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;
import net.kroia.stockmarket.screen.index.IndexClient;
import net.kroia.stockmarket.screen.investment.InvestmentIndices;
import net.kroia.stockmarket.networking.entity.UpdateStockMarketDisplayConfigPacket;
import net.kroia.stockmarket.screen.uiElements.MarketItemButton;
import net.kroia.stockmarket.screen.uiElements.UiTexts;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Configuration screen for the StockMarket display block.
 * Allows the player to select a display type and a target market.
 */
public class DisplayConfigScreen extends StockMarketGuiScreen {

    /** T-159: lang keys of this screen (gui.stockmarket.display_config_screen.*). */
    private static class Texts {
        private static final String PREFIX = "gui.stockmarket.display_config_screen.";
        private static final Component TITLE = Component.translatable(PREFIX + "title");
    }

    private final BlockPos blockPos;
    private StockMarketDisplayBlockEntity.DisplayType selectedType;
    private ItemID selectedItemID;
    private ItemID selectedSecondItemID;
    /** SM-550: what the block shows now, to tell whether there is something to save. */
    private StockMarketDisplayBlockEntity.DisplayType savedType;
    private ItemID savedItemID;
    private ItemID savedSecondItemID;

    private final Label titleLabel;
    private final Label typeLabel;
    private final Button priceChartButton;
    private final Label marketLabel;
    /** SM-500: switches the primary grid between item markets and investment indices. */
    private final Button indexToggleButton;
    private boolean showIndices;
    /** SM-500: the indices as the server reports them (loaded when the screen opens). */
    private List<IndexTrading.Info> indexInfos = List.of();
    private final Label searchLabel;
    private final TextBox searchField;
    private final VerticalListView marketListView;
    private final Label selectedLabel;
    private final Label secondMarketLabel;
    private final Label secondSearchLabel;
    private final TextBox secondSearchField;
    private final VerticalListView secondMarketListView;
    private final Label secondSelectedLabel;
    private final Button clearSecondButton;
    private final Button applyButton;

    /** SM-550: how long a save may take before it counts as refused or unanswered. */
    private static final long SAVE_TIMEOUT_MS = 3000;
    /** SM-550: when Save was sent (0 = nothing to wait for) and what it sent. */
    private long sentAt;
    private StockMarketDisplayBlockEntity.DisplayType sentType;
    private ItemID sentItem, sentSecondItem;
    /** SM-550: the "not saved (yet)" notice of this save was shown. */
    private boolean saveNoticeShown;
    private final StockMarketGuiElement ticker = new StockMarketGuiElement() {
        { setEnableBackground(false); }
        @Override
        protected void render() { tickSave(); }
        @Override
        protected void layoutChanged() {}
    };

    /** SM-413: grid layouts of the two market icon grids; columns follow the available width. */
    private final LayoutGrid marketGridLayout;
    private final LayoutGrid secondMarketGridLayout;

    /** All primary market icons, kept for search filtering (SM-413). */
    private final List<MarketItemButton> allMarketButtons = new ArrayList<>();
    /** All secondary market icons, kept for search filtering (SM-413). */
    private final List<MarketItemButton> allSecondMarketButtons = new ArrayList<>();

    /** SM-413: gap between grid icons; one grid cell is an item icon plus this gap (same as the Market Creation tab). */
    private static final int GRID_SPACING = 1;
    private static final int GRID_CELL = ItemView.DEFAULT_WIDTH + GRID_SPACING;

    public DisplayConfigScreen(BlockPos blockPos, StockMarketDisplayBlockEntity.DisplayType currentType, ItemID currentItemID, ItemID currentSecondItemID) {
        super(Texts.TITLE);
        this.blockPos = blockPos;
        this.selectedType = (currentType != null && currentType != StockMarketDisplayBlockEntity.DisplayType.NONE)
                ? currentType : StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART;
        this.selectedItemID = currentItemID;
        this.selectedSecondItemID = currentSecondItemID;
        this.savedType = this.selectedType;
        this.savedItemID = currentItemID;
        this.savedSecondItemID = currentSecondItemID;

        titleLabel = new Label(Texts.TITLE.getString());
        titleLabel.setAlignment(GuiElement.Alignment.CENTER);
        addElement(titleLabel);

        typeLabel = new Label(Component.translatable(Texts.PREFIX + "display_type").getString());
        addElement(typeLabel);

        priceChartButton = new Button(Component.translatable(Texts.PREFIX + "price_chart").getString());
        priceChartButton.setOnFallingEdge(() -> {
            selectedType = StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART;
            updateTypeButtons();
        });
        addElement(priceChartButton);

        marketLabel = new Label(Component.translatable(Texts.PREFIX + "market").getString());
        addElement(marketLabel);

        indexToggleButton = new Button("", () -> {
            showIndices = !showIndices;
            updateIndexToggle();
            loadMarkets();
        });
        addElement(indexToggleButton);

        searchLabel = new Label(Component.translatable("gui.stockmarket.search").getString());
        addElement(searchLabel);

        searchField = new TextBox();
        searchField.setTextFontScale(0.7f);
        searchField.setMaxChars(40);
        searchField.setOnTextChanged(text -> applyMarketFilter());
        addElement(searchField);

        marketListView = new VerticalListView();
        marketGridLayout = new LayoutGrid(0, GRID_SPACING, false, false, 0, 1, GuiElement.Alignment.TOP_LEFT);
        marketListView.setLayout(marketGridLayout);
        addElement(marketListView);

        selectedLabel = UiTexts.shorten(new Label("")); // long item names
        addElement(selectedLabel);

        secondMarketLabel = new Label(Component.translatable(Texts.PREFIX + "second_market").getString());
        addElement(secondMarketLabel);

        secondSearchLabel = new Label(Component.translatable("gui.stockmarket.search").getString());
        addElement(secondSearchLabel);

        secondSearchField = new TextBox();
        secondSearchField.setTextFontScale(0.7f);
        secondSearchField.setMaxChars(40);
        secondSearchField.setOnTextChanged(text -> applySecondMarketFilter());
        addElement(secondSearchField);

        secondMarketListView = new VerticalListView();
        secondMarketGridLayout = new LayoutGrid(0, GRID_SPACING, false, false, 0, 1, GuiElement.Alignment.TOP_LEFT);
        secondMarketListView.setLayout(secondMarketGridLayout);
        addElement(secondMarketListView);

        secondSelectedLabel = UiTexts.shorten(new Label(""));
        addElement(secondSelectedLabel);

        clearSecondButton = new Button(Component.translatable(Texts.PREFIX + "clear_pair").getString());
        clearSecondButton.setOnFallingEdge(() -> {
            selectedSecondItemID = null;
            loadSecondMarkets();
            updateSelectedLabel();
        });
        addElement(clearSecondButton);

        applyButton = new Button(Component.translatable(Texts.PREFIX + "apply").getString());
        applyButton.setOnFallingEdge(this::onApply);
        // SM-551: Save is the button that stands out; greyed with the reason while no market is chosen
        GuiColors.setButtonColor(applyButton, GuiColors.POSITIVE);
        applyButton.setHoverTooltipSupplier(() -> selectedItemID != null ? ""
                : Component.translatable(Texts.PREFIX + "apply.no_market").getString());
        addElement(applyButton);
        addElement(ticker);

        updateTypeButtons();
        showIndices = isIndex(currentItemID); // SM-500: opens on the list the current market is in
        updateIndexToggle();
        loadMarkets();
        loadSecondMarkets();
        IndexClient.onMain(IndexClient.list(ItemID.INVALID_ID), list -> {
            if (list == null) return;
            indexInfos = list;
            if (showIndices) loadMarkets();
        });
    }

    /** SM-500: @return true if the id is an index key (not an item market) */
    private static boolean isIndex(ItemID id) {
        return id != null && IndexTrading.isIndexKey(id);
    }

    /** SM-500: the toggle shows what a click switches to. */
    private void updateIndexToggle() {
        indexToggleButton.setText(Component.translatable(Texts.PREFIX + (showIndices ? "show_items" : "show_indices")).getString());
    }

    @Override
    protected void updateLayout(Gui gui) {
        int w = getWidth();
        int h = getHeight();
        int p = StockMarketGuiElement.padding;
        int s = StockMarketGuiElement.spacing;
        int eh = StockMarketGuiElement.defaultElementHeight;
        int centerW = Math.min(300, w - p * 2);
        int x = (w - centerW) / 2;
        int y = p;

        // Fixed-height elements above the lists
        titleLabel.setBounds(x, y, centerW, 14);
        y += 14 + s;

        typeLabel.setBounds(x, y, centerW, 12);
        y += 12 + s;

        priceChartButton.setBounds(x, y, centerW, eh);
        y += eh + s;

        int toggleW = 90;
        marketLabel.setBounds(x, y, centerW - toggleW - s, 14);
        indexToggleButton.setBounds(x + centerW - toggleW, y, toggleW, 14);
        y += 14 + s;

        // Search row for primary market list
        int searchLabelW = centerW / 4;
        int searchFieldX = x + searchLabelW + s;
        int searchFieldW = centerW - searchLabelW - s;
        searchLabel.setBounds(x, y, searchLabelW, 14);
        searchField.setBounds(searchFieldX, y, searchFieldW, 14);
        y += 14 + s;

        // Fixed-height elements below the lists:
        // selectedLabel(14) + secondMarketLabel(12) + secondSearch(14) + secondList + secondSelectedLabel(14)
        // + buttons(eh), a spacing after each of the five (the two lists included) and the bottom padding
        int bottomFixedH = 14 + 12 + 14 + 14 + eh + 5 * s + p;

        // Split remaining height between the two market lists
        int availableForLists = h - y - bottomFixedH;
        int listH = Math.max(20, availableForLists / 2);

        // SM-413: set the column count before setBounds so the grid lays out with it
        marketGridLayout.columns = gridColumns(marketListView, centerW);
        marketListView.setBounds(x, y, centerW, listH);
        y += listH + s;

        selectedLabel.setBounds(x, y, centerW, 14);
        y += 14 + s;

        secondMarketLabel.setBounds(x, y, centerW, 12);
        y += 12 + s;

        // Search row for secondary market list
        secondSearchLabel.setBounds(x, y, searchLabelW, 14);
        secondSearchField.setBounds(searchFieldX, y, searchFieldW, 14);
        y += 14 + s;

        secondMarketGridLayout.columns = gridColumns(secondMarketListView, centerW);
        secondMarketListView.setBounds(x, y, centerW, listH);
        y += listH + s;

        secondSelectedLabel.setBounds(x, y, centerW, 14);
        y += 14 + s;

        int halfW = (centerW - s) / 2;
        clearSecondButton.setBounds(x, y, halfW, eh);
        applyButton.setBounds(x + halfW + s, y, halfW, eh);
        ticker.setBounds(0, 0, 1, 1);
    }

    private void updateTypeButtons() {
        boolean isPriceChart = selectedType == StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART;
        GuiColors.setButtonColor(priceChartButton, isPriceChart ? GuiColors.SELECTED : 0);
    }

    private void updateSelectedLabel() {
        applyButton.setInteractive(selectedItemID != null);
        if (selectedItemID != null) {
            String name = isIndex(selectedItemID) ? InvestmentIndices.name(selectedItemID) : ClientMarketManager.marketStack(selectedItemID).getHoverName().getString();
            selectedLabel.setText(Component.translatable(Texts.PREFIX + "selected", name).getString());
        } else {
            selectedLabel.setText(Component.translatable(Texts.PREFIX + "no_market_selected").getString());
        }

        if (selectedSecondItemID != null) {
            String firstName = selectedItemID != null ? ClientMarketManager.marketStack(selectedItemID).getHoverName().getString() : "?";
            String secondName = ClientMarketManager.marketStack(selectedSecondItemID).getHoverName().getString();
            secondSelectedLabel.setText(Component.translatable(Texts.PREFIX + "pair", firstName, secondName).getString());
        } else {
            secondSelectedLabel.setText(Component.translatable(Texts.PREFIX + "no_pair").getString());
        }
    }

    /**
     * SM-413: number of icon columns that fit into a grid list of the given width
     * (its scroll container is the width minus the scrollbar and a 1 px border).
     *
     * @param list  the grid list view
     * @param width the list view's outer width in pixels
     * @return at least 1
     */
    private static int gridColumns(VerticalListView list, int width) {
        int containerW = width - list.getScrollbarThickness() - 1;
        return Math.max(1, (containerW + GRID_SPACING) / GRID_CELL);
    }

    /**
     * SM-413: creates a selectable market icon (no close button) with the item's full vanilla tooltip on hover.
     *
     * @param itemID     the market the icon stands for
     * @param selected   whether it starts highlighted
     * @param onSelected called with {@code itemID} when the icon is clicked
     * @return the icon
     */
    private static MarketItemButton createMarketIcon(ItemID itemID, boolean selected, Consumer<ItemID> onSelected) {
        // getStack() is the registered template with its components, so ItemView's default hover tooltip is the
        // full vanilla one (name, enchantments, potion effects, ...) like in an inventory
        MarketItemButton icon = new MarketItemButton(ClientMarketManager.marketStack(itemID), itemID, onSelected, null);
        icon.setSelected(selected);
        return icon;
    }

    /** @return true if {@code a} and {@code b} are both non-null and the same market */
    private static boolean sameMarket(ItemID a, ItemID b) {
        return a != null && b != null && a.getShort() == b.getShort();
    }

    /** Adds the "no markets available" hint to an empty grid. */
    private static void addNoMarketsLabel(VerticalListView list) {
        Label noMarkets = new Label(Component.translatable(Texts.PREFIX + "no_markets").getString());
        noMarkets.setAlignment(GuiElement.Alignment.CENTER);
        noMarkets.setWidth(250); // the grid layout does not stretch; wide enough for the hint, clipped by the list
        list.addChild(noMarkets);
    }

    private void loadMarkets() {
        marketListView.removeChilds();
        allMarketButtons.clear();
        if (showIndices) { // SM-500: one icon per index; picking one clears the pair (an index has none)
            for (IndexTrading.Info info : indexInfos) {
                ItemID key = IndexTrading.key(info.def().id);
                MarketItemButton icon = new MarketItemButton(InvestmentIndices.iconStack(info.def()), key, clicked -> {
                    selectedItemID = clicked;
                    selectedSecondItemID = null;
                    refreshHighlights(allMarketButtons, selectedItemID);
                    loadSecondMarkets();
                    updateSelectedLabel();
                }, null);
                icon.setSelected(sameMarket(selectedItemID, key));
                allMarketButtons.add(icon);
            }
            applyMarketFilter();
            updateSelectedLabel();
            return;
        }
        List<ItemID> markets = new ArrayList<>(getAvailableMarkets());
        markets.sort(StockMarketGuiElement.MARKET_TYPE_COMPARATOR);

        if (markets.isEmpty()) {
            addNoMarketsLabel(marketListView);
            updateSelectedLabel();
            return;
        }

        for (ItemID itemID : markets) {
            allMarketButtons.add(createMarketIcon(itemID, sameMarket(selectedItemID, itemID), clicked -> {
                selectedItemID = clicked;
                // Clear second selection if it matches the new first selection
                if (sameMarket(selectedSecondItemID, clicked)) {
                    selectedSecondItemID = null;
                }
                refreshHighlights(allMarketButtons, selectedItemID);
                loadSecondMarkets();
                updateSelectedLabel();
            }));
        }
        applyMarketFilter();
        updateSelectedLabel();
    }

    /**
     * SM-413: highlights the icon of {@code selected} and clears all others in one grid.
     *
     * @param buttons  all icons of the grid (also the filtered-out ones)
     * @param selected the selected market, or null for none
     */
    private static void refreshHighlights(List<MarketItemButton> buttons, ItemID selected) {
        for (MarketItemButton b : buttons) {
            b.setSelected(sameMarket(selected, b.getMarketID()));
        }
    }

    /**
     * Populates the second market grid with all available markets except the
     * currently selected first market (cannot pair with itself).
     */
    private void loadSecondMarkets() {
        List<ItemID> markets = new ArrayList<>(getAvailableMarkets());
        markets.sort(StockMarketGuiElement.MARKET_TYPE_COMPARATOR);
        secondMarketListView.removeChilds();
        allSecondMarketButtons.clear();
        if (isIndex(selectedItemID)) return; // SM-500: no pair for an index

        if (markets.isEmpty()) {
            addNoMarketsLabel(secondMarketListView);
            return;
        }

        for (ItemID itemID : markets) {
            // Exclude the first selected market from the second list
            if (sameMarket(selectedItemID, itemID)) {
                continue;
            }
            allSecondMarketButtons.add(createMarketIcon(itemID, sameMarket(selectedSecondItemID, itemID), clicked -> {
                selectedSecondItemID = clicked;
                refreshHighlights(allSecondMarketButtons, selectedSecondItemID);
                updateSelectedLabel();
            }));
        }
        applySecondMarketFilter();
    }

    /** Filters the primary market grid based on its search text. */
    private void applyMarketFilter() {
        applyFilter(marketListView, allMarketButtons, searchField);
    }

    /** Filters the secondary market grid based on its search text. */
    private void applySecondMarketFilter() {
        applyFilter(secondMarketListView, allSecondMarketButtons, secondSearchField);
    }

    /**
     * Shows only the icons whose item matches the search text of {@code search}
     * (see {@link #matchesFilter}). Icons keep their selection highlight.
     *
     * @param list    the grid list view
     * @param buttons all icons of that grid
     * @param search  the grid's search field
     */
    private static void applyFilter(VerticalListView list, List<MarketItemButton> buttons, TextBox search) {
        list.removeChilds();
        String filter = search.getText().toLowerCase().trim();
        for (MarketItemButton b : buttons) {
            if (filter.isEmpty() || matchesFilter(b.getItemStack(), filter)) {
                list.addChild(b);
            }
        }
    }

    /**
     * Checks if an item matches the given filter text by comparing against the
     * item's display name and full tooltip text (includes enchantment names,
     * potion effects, component text, etc.).
     *
     * @param stack  the market's item
     * @param filter the lowercase search text to match against
     * @return true if the item's name or tooltip contains the filter
     */
    private static boolean matchesFilter(ItemStack stack, String filter) {
        if (stack.getHoverName().getString().toLowerCase().contains(filter)) return true;
        return ClientPlayerUtilities.getItemDisplayText(stack).toLowerCase().contains(filter);
    }

    /** @return the Save button (GUI tests) */
    public Button getSaveButton() {
        return applyButton;
    }

    private void onApply() {
        if (selectedItemID == null || selectedType == null
                || selectedType == StockMarketDisplayBlockEntity.DisplayType.NONE) {
            return;
        }
        sentType = selectedType;
        sentItem = selectedItemID;
        sentSecondItem = secondToSend();
        sentAt = System.currentTimeMillis();
        saveNoticeShown = false;
        applyButton.setClickable(false);
        UpdateStockMarketDisplayConfigPacket.sendToServer(
                blockPos, sentType.getId(), sentItem.getShort(), sentSecondItem != null ? sentSecondItem.getShort() : (short) -1);
    }

    /**
     * SM-550: the packet has no answer, so the block's update showing the sent setup counts as saved, however late;
     * the screen then closes unless the choice was changed meanwhile. A save without it after a few seconds says why
     * and unlocks Save. Also keeps Save amber while there is something to save.
     */
    private void tickSave() {
        // after a refused save it is unknown what the block shows: amber until a save arrives
        GuiColors.setButtonColor(applyButton, unchanged() && !saveNoticeShown ? GuiColors.POSITIVE : GuiColors.UNSAVED);
        if (sentAt == 0 || ClientCompat.screen() != this) return;
        Minecraft mc = Minecraft.getInstance();
        StockMarketDisplayBlockEntity display = mc.level != null && mc.level.getBlockEntity(blockPos)
                instanceof StockMarketDisplayBlockEntity d ? d : null;
        if (display != null && display.getDisplayType() == sentType
                && Objects.equals(shortOf(display.getSelectedItemID()), shortOf(sentItem))
                && Objects.equals(shortOf(display.getSecondItemID()), shortOf(sentSecondItem))) {
            sentAt = 0;
            savedType = sentType;
            savedItemID = sentItem;
            savedSecondItemID = sentSecondItem;
            if (saveNoticeShown) ScreenNotice.show(null); // null clears the notice
            saveNoticeShown = false;
            if (unchanged()) super.onClose();
            else applyButton.setClickable(true);
        } else if (!saveNoticeShown && System.currentTimeMillis() - sentAt > SAVE_TIMEOUT_MS) {
            saveNoticeShown = true;
            applyButton.setClickable(true);
            String reason = display == null ? "apply.gone"
                    : mc.player != null && !display.isWithinReach(mc.player.position()) ? "apply.too_far" : "apply.no_answer";
            ScreenNotice.show(Component.translatable(Texts.PREFIX + reason));
        }
    }

    /** @return true while the selection is what the block already shows */
    private boolean unchanged() {
        return selectedType == savedType && Objects.equals(shortOf(selectedItemID), shortOf(savedItemID))
                && Objects.equals(shortOf(secondToSend()), shortOf(savedSecondItemID));
    }

    /** @return the pair item a save sends: an index has no pair mode */
    private ItemID secondToSend() {
        return isIndex(selectedItemID) ? null : selectedSecondItemID;
    }

    /** SM-550: X, Esc and the close key ask while the choice differs from what the block shows. */
    @Override
    public void onClose() {
        if (unchanged()) {
            super.onClose();
            return;
        }
        QuestionScreen question = QuestionScreen.unsavedChanges(this, super::onClose, this::onApply);
        if (selectedItemID == null)
            question.disableAction(Component.translatable(Texts.PREFIX + "apply.no_market").getString());
        ClientCompat.setScreen(question);
    }

    private static Short shortOf(ItemID id) {
        return id == null ? null : id.getShort();
    }
}
