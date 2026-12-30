package net.kroia.stockmarket.screen.uiElements;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.EmptyButton;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.client.ClientGraphics;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.stockmarket.client.company.ShareVisualHelpers;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
//import net.minecraft.client.gui.GuiGraphics; // mc<=1.21.11
import net.minecraft.client.gui.GuiGraphicsExtractor; // mc>=26.1
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Widget for selecting a trading pair in Item-to-Item mode.
 * <p>
 * Layout:
 * <pre>
 * ┌─────────────────────────────────┐
 * │  I WANT:         I HAVE:        │
 * │  [Gold Ingot]    [Iron Ingot]   │
 * │  Rate: 10.0 iron/gold     [Swap]│
 * │  Balance: 128 iron | 3 gold     │
 * └─────────────────────────────────┘
 * </pre>
 * <p>
 * Clicking either item icon opens a dropdown grid of available markets.
 * The swap button [Swap] exchanges the "have" and "want" selections.
 * The cross-rate is calculated client-side: {@code rate = wantPrice / havePrice}.
 */
public class PairSelectorWidget extends StockMarketGuiElement {

    /** Callback fired when the pair changes (either item changes or swap). */
    private final Consumer<PairSelection> onPairSelected;

    // "I HAVE" side
    private final Label haveLabel;
    /** Clickable slot behind the "have" icon; always drawn so the slot is visible even when empty. */
    private final EmptyButton haveSlotButton;
    private final ItemView haveItemView;
    private final Label haveNameLabel;

    // "I WANT" side
    private final Label wantLabel;
    /** Clickable slot behind the "want" icon; always drawn so the slot is visible even when empty. */
    private final EmptyButton wantSlotButton;
    private final ItemView wantItemView;
    private final Label wantNameLabel;

    // Rate and swap
    private final Label rateLabel;
    private final Button swapButton;

    // Balance labels. T-159: two lines per side — a "Balance" title row and the
    // value row below it — so long translated texts fit narrow widths
    // (ModUtilities' Label renders a single line only).
    private final Label haveBalanceTitleLabel;
    private final Label wantBalanceTitleLabel;
    private final Label haveBalanceLabel;
    private final Label wantBalanceLabel;

    // Dropdown for item selection (shown one at a time)
    private final Frame dropdownFrame;
    private final Label dropdownSearchLabel;
    private final TextBox dropdownSearchField;
    private final VerticalListView dropdownList;
    private final Label dropdownEmptyLabel;
    private final LayoutGrid dropdownGridLayout;

    /** All dropdown buttons in display order, kept for search filtering. */
    private final List<MarketFavoriteButton> allDropdownButtons = new ArrayList<>();

    /** Which side the dropdown is currently selecting for, or null if closed. */
    @Nullable
    private Side dropdownTarget = null;

    /** Currently selected "have" market item. */
    @Nullable
    private ItemID haveMarketID = null;

    /** Currently selected "want" market item. */
    @Nullable
    private ItemID wantMarketID = null;

    /**
     * T-131 (balance-display fix): the bank account whose balances are shown next to
     * the "have"/"want" items. Mirrors {@code TradeScreen.selectedBankAccountNr} so
     * the "Balance:" labels reflect the SELECTED account (not always the personal one).
     * {@code -1} falls back to the player's personal account.
     */
    private int selectedBankAccountNr = -1;

    /** Cached trading currency ID for display. */
    @Nullable
    private ItemID tradingCurrencyID = null;

    // Timer for periodic balance refresh
    private long lastBalanceRefreshMs = 0;
    private static final long BALANCE_REFRESH_INTERVAL_MS = 2000;

    /** Enum to track which side the dropdown is selecting for. */
    private enum Side { HAVE, WANT }

    /**
     * T-146: market category tabs shown at the top of the dropdown.
     * {@code COMMODITIES} = markets whose ItemID is NOT a BankSystem company share.
     * {@code COMPANIES}   = markets classified as company shares by
     * {@link ShareVisualHelpers#isCompanyShare(ItemID)}.
     */
    public enum Tab { COMMODITIES, COMPANIES }

    /**
     * T-146: available sort modes for the dropdown market list.
     * {@code SUPPLY_RATIO} is only exposed on the Companies tab (auto-skipped
     * when cycling on the Commodities tab). {@code VOLUME} currently has no
     * client-side data source and falls back to the name sort — see the
     * comment in {@link #sortMarkets(List, Sort)}.
     */
    public enum Sort { NAME, PRICE, SUPPLY_RATIO, VOLUME }

    /**
     * Session-static: which market group (Commodities vs Companies) is currently active.
     * <p>
     * T-155: this is now the SHARED filter state driven by the top-level
     * Commodities/Companies segmented control owned by {@code TradeScreen}. Both the
     * pair-mode dropdown (this widget) and money-mode {@link FavoritesBar} read it so
     * the selected group persists across a mode switch. Defaults to Commodities on
     * first open. Mutated via {@link #setActiveTab(Tab)} (from the shared control) and
     * read via {@link #getActiveTab()}.
     */
    private static Tab activeTab = Tab.COMMODITIES;

    /** Session-static: last sort choice per tab (so switching tabs restores its sort). */
    private static final EnumMap<Tab, Sort> sortByTab = new EnumMap<>(Tab.class);
    static {
        sortByTab.put(Tab.COMMODITIES, Sort.NAME);
        sortByTab.put(Tab.COMPANIES, Sort.NAME);
    }

    /** Counts recomputed on every {@link #populateDropdown()} call, used to render tab labels. */
    private int commodityCount = 0;
    private int companyCount = 0;

    // T-146 controls (inside the dropdown frame)
    private final Button commoditiesTabButton;
    private final Button companiesTabButton;
    private final Button sortButton;

    /** Highlight color for the active tab. Muted grey for the inactive tab. */
    private static final int ACTIVE_TAB_COLOR = net.kroia.modutilities.gui.GuiColors.SELECTED;
    private static final int INACTIVE_TAB_COLOR = 0xFF4a4a4a;

    /**
     * Data class representing the current pair selection.
     */
    public static class PairSelection {
        public final @Nullable ItemID haveMarketID;
        public final @Nullable ItemID wantMarketID;

        public PairSelection(@Nullable ItemID haveMarketID, @Nullable ItemID wantMarketID) {
            this.haveMarketID = haveMarketID;
            this.wantMarketID = wantMarketID;
        }
    }

    /**
     * @param onPairSelected callback fired when the pair changes
     */
    public PairSelectorWidget(Consumer<PairSelection> onPairSelected) {
        super();
        this.onPairSelected = onPairSelected;
        setEnableBackground(true);

        // "I HAVE" side
        haveLabel = new Label(Component.translatable("gui.stockmarket.pair_selector.i_have").getString());
        haveLabel.setTextFontScale(0.7f);
        haveLabel.setAlignment(Label.Alignment.CENTER);
        addChild(haveLabel);

        // Slot button: EmptyButton draws its background in every state and switches to
        // its built-in hover/pressed colors, so the slot reads as clickable even when
        // no item is selected. The ItemView is a child that only draws the icon.
        haveSlotButton = new EmptyButton(() -> openDropdown(Side.HAVE));
        haveSlotButton.setEnableOutline(true);
        haveItemView = new ItemView();
        haveSlotButton.addChild(haveItemView);
        addChild(haveSlotButton);

        haveNameLabel = new Label(Component.translatable("gui.stockmarket.pair_selector.select").getString());
        haveNameLabel.setTextFontScale(0.6f);
        haveNameLabel.setAlignment(Label.Alignment.CENTER);
        haveNameLabel.setEllipsisEnabled(true); // SM-368: long item names end in "..."
        addChild(haveNameLabel);

        // "I WANT" side
        wantLabel = new Label(Component.translatable("gui.stockmarket.pair_selector.i_want").getString());
        wantLabel.setTextFontScale(0.7f);
        wantLabel.setAlignment(Label.Alignment.CENTER);
        addChild(wantLabel);

        // Same slot button setup as the "have" side.
        wantSlotButton = new EmptyButton(() -> openDropdown(Side.WANT));
        wantSlotButton.setEnableOutline(true);
        wantItemView = new ItemView();
        wantSlotButton.addChild(wantItemView);
        addChild(wantSlotButton);

        wantNameLabel = new Label(Component.translatable("gui.stockmarket.pair_selector.select").getString());
        wantNameLabel.setTextFontScale(0.6f);
        wantNameLabel.setAlignment(Label.Alignment.CENTER);
        wantNameLabel.setEllipsisEnabled(true); // SM-368: long item names end in "..."
        addChild(wantNameLabel);

        // Rate label
        rateLabel = new Label(Component.translatable("gui.stockmarket.pair_selector.rate_unknown").getString());
        rateLabel.setTextFontScale(0.7f);
        rateLabel.setAlignment(Label.Alignment.CENTER);
        addChild(rateLabel);

        // Swap button
        swapButton = new Button(Component.translatable("gui.stockmarket.pair_selector.swap").getString(), this::onSwap);
        swapButton.setTextFontScale(0.8f);
        addChild(swapButton);

        // Balance labels: title row ("Balance") + value row
        String balanceTitle = Component.translatable("gui.stockmarket.pair_selector.balance").getString();
        haveBalanceTitleLabel = new Label(balanceTitle);
        haveBalanceTitleLabel.setTextFontScale(0.6f);
        haveBalanceTitleLabel.setAlignment(Label.Alignment.CENTER);
        addChild(haveBalanceTitleLabel);

        wantBalanceTitleLabel = new Label(balanceTitle);
        wantBalanceTitleLabel.setTextFontScale(0.6f);
        wantBalanceTitleLabel.setAlignment(Label.Alignment.CENTER);
        addChild(wantBalanceTitleLabel);

        haveBalanceLabel = new Label(Component.translatable("gui.stockmarket.pair_selector.balance_unknown").getString());
        haveBalanceLabel.setTextFontScale(0.6f);
        haveBalanceLabel.setAlignment(Label.Alignment.CENTER);
        addChild(haveBalanceLabel);

        wantBalanceLabel = new Label(Component.translatable("gui.stockmarket.pair_selector.balance_unknown").getString());
        wantBalanceLabel.setTextFontScale(0.6f);
        wantBalanceLabel.setAlignment(Label.Alignment.CENTER);
        addChild(wantBalanceLabel);

        // Dropdown overlay (hidden by default)
        dropdownFrame = new Frame();
        dropdownFrame.setEnableBackground(true);
        dropdownFrame.setBackgroundColor(0xFF2a2a2a);  // dark opaque background for clear overlay
        dropdownFrame.setEnabled(false);

        // T-146: category tab toggles at the top of the dropdown.
        // T-155: the Commodities/Companies split is now driven by a SHARED,
        // top-level segmented control owned by TradeScreen (visible in both money
        // and pair modes). These in-dropdown toggle buttons are therefore redundant
        // and are disabled so they neither render nor consume input — otherwise two
        // competing tab controls would exist. They are kept as fields (rather than
        // removed) so the existing updateTabButtonLabels() bookkeeping stays valid;
        // the shared control now owns the group selection. Only the Sort control
        // below remains active inside the dropdown.
        commoditiesTabButton = new Button(
                Component.translatable("gui.stockmarket.pair_selector.tab.commodities").getString(),
                () -> setActiveTab(Tab.COMMODITIES));
        commoditiesTabButton.setTextFontScale(0.7f);
        commoditiesTabButton.setEnabled(false);
        dropdownFrame.addChild(commoditiesTabButton);

        companiesTabButton = new Button(
                Component.translatable("gui.stockmarket.pair_selector.tab.companies").getString(),
                () -> setActiveTab(Tab.COMPANIES));
        companiesTabButton.setTextFontScale(0.7f);
        companiesTabButton.setEnabled(false);
        dropdownFrame.addChild(companiesTabButton);

        // T-146: sort cycle button — label is refreshed by updateSortButtonLabel()
        sortButton = new Button(
                Component.translatable("gui.stockmarket.pair_selector.sort.name").getString(),
                this::cycleSort);
        sortButton.setTextFontScale(0.7f);
        dropdownFrame.addChild(sortButton);

        dropdownSearchLabel = new Label(Component.translatable("gui.stockmarket.search").getString());
        dropdownSearchLabel.setTextFontScale(0.7f);
        dropdownSearchLabel.setAlignment(Label.Alignment.RIGHT);
        dropdownFrame.addChild(dropdownSearchLabel);

        dropdownSearchField = new TextBox();
        dropdownSearchField.setTextFontScale(0.7f);
        dropdownSearchField.setMaxChars(40);
        dropdownSearchField.setOnTextChanged(text -> applyDropdownFilter());
        dropdownFrame.addChild(dropdownSearchField);

        dropdownList = new VerticalListView();
        dropdownGridLayout = new LayoutGrid(0, 0, false, false, 0, 0, Alignment.TOP);
        dropdownList.setLayout(dropdownGridLayout);
        dropdownFrame.addChild(dropdownList);
        dropdownEmptyLabel = UiTexts.emptyLine(true, "list.no_market"); // SM-551
        dropdownEmptyLabel.setEnabled(false);
        dropdownFrame.addChild(dropdownEmptyLabel);
        UiTexts.tip(swapButton, "gui.stockmarket.pair_selector.swap.tooltip"); // SM-550
        UiTexts.tip(rateLabel, "gui.stockmarket.pair_selector.rate.tooltip");
        UiTexts.tip(sortButton, "gui.stockmarket.pair_selector.sort.tooltip");
        addChild(dropdownFrame);

        // Fetch trading currency ID for display
        getMarketManager().getTradingCurrencyIDAsync().thenAccept(currencyID -> {
            tradingCurrencyID = currencyID;
        });
    }

    // ── Public API ──

    /**
     * Returns the currently selected "have" market ID, or null if none selected.
     */
    public @Nullable ItemID getHaveMarketID() {
        return haveMarketID;
    }

    /**
     * Returns the currently selected "want" market ID, or null if none selected.
     */
    public @Nullable ItemID getWantMarketID() {
        return wantMarketID;
    }

    /**
     * Sets the "have" market selection programmatically.
     * Does not fire the onPairSelected callback.
     */
    public void setHaveMarketID(@Nullable ItemID marketID) {
        haveMarketID = marketID;
        updateHaveDisplay();
        updateRate();
    }

    /**
     * Sets the "want" market selection programmatically.
     * Does not fire the onPairSelected callback.
     */
    public void setWantMarketID(@Nullable ItemID marketID) {
        wantMarketID = marketID;
        updateWantDisplay();
        updateRate();
    }

    /**
     * Sets the bank account whose balances are shown next to the "have"/"want" items
     * (T-131 balance-display fix) and refreshes the "Balance:" labels immediately so they
     * follow the account selected in the trade screen. Passing {@code -1} restores the
     * personal-account fallback.
     * @param accountNr the selected account number, or {@code -1} for personal
     */
    public void setSelectedBankAccountNr(int accountNr) {
        this.selectedBankAccountNr = accountNr;
        // Reflect the new account immediately instead of waiting for the next refresh.
        refreshBalances();
    }

    // ── Click handling ──

    /**
     * Intercepts clicks on the "have" and "want" item areas to open the dropdown.
     * Clicks elsewhere close the dropdown if open.
     */
    @Override
    protected boolean mouseClickedOverElement(int button) {
        if (button != net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT) return false;

        int mx = getMouseX();
        int my = getMouseY();

        // When dropdown is open, only allow clicks inside the dropdown or close it
        if (dropdownTarget != null && dropdownFrame.isEnabled()) {
            if (isInBounds(mx, my, dropdownFrame)) {
                return false; // Let dropdown children handle the click
            }
            closeDropdown();
            return true; // Consume the click (don't let it reach swap button etc.)
        }

        // Check if click is in the "have" area (name/header label; the icon slot is
        // an EmptyButton that opens the dropdown itself and consumes the click)
        if (isInBounds(mx, my, haveNameLabel) || isInBounds(mx, my, haveLabel)) {
            openDropdown(Side.HAVE);
            return true;
        }

        // Check if click is in the "want" area (name/header label; see above)
        if (isInBounds(mx, my, wantNameLabel) || isInBounds(mx, my, wantLabel)) {
            openDropdown(Side.WANT);
            return true;
        }

        return false;
    }

    /**
     * Checks whether the given mouse coordinates (relative to this element) fall
     * within the bounds of a child element.
     */
    private boolean isInBounds(int mx, int my, GuiElement child) {
        return mx >= child.getLeft() && mx < child.getRight()
                && my >= child.getTop() && my < child.getBottom();
    }

    // ── Dropdown ──

    /**
     * Opens the dropdown grid for the specified side, populated with all available
     * markets except the one already selected on the opposite side.
     */
    private void openDropdown(Side side) {
        dropdownTarget = side;
        dropdownSearchField.setText("");
        populateDropdown();

        // Hide elements that the dropdown covers
        haveSlotButton.setEnabled(false);
        wantSlotButton.setEnabled(false);
        haveNameLabel.setEnabled(false);
        wantNameLabel.setEnabled(false);
        haveBalanceTitleLabel.setEnabled(false);
        wantBalanceTitleLabel.setEnabled(false);
        haveBalanceLabel.setEnabled(false);
        wantBalanceLabel.setEnabled(false);
        rateLabel.setEnabled(false);
        swapButton.setEnabled(false);

        dropdownFrame.setEnabled(true);
        // Pre-compute grid columns from known dropdown width (don't wait for container layout)
        int dropdownWidth = getWidth() - 2 * 2; // p = 2 on each side
        int cols = Math.max(1, dropdownWidth / ItemView.DEFAULT_WIDTH);
        dropdownGridLayout.columns = cols;

        layoutChanged();
    }

    /**
     * T-146: rebuilds the dropdown list for the current {@link #activeTab} and
     * sort mode. Splits {@link #getAvailableMarkets()} into commodity/company
     * groups via {@link ShareVisualHelpers#isCompanyShare(ItemID)}, counts them
     * (for tab labels), then sorts and displays only the group matching the
     * active tab. Must only be called while {@link #dropdownTarget} is non-null.
     */
    private void populateDropdown() {
        dropdownList.removeChilds();
        allDropdownButtons.clear();

        ItemID excludeID = (dropdownTarget == Side.HAVE) ? wantMarketID : haveMarketID;
        ItemID currentSelection = (dropdownTarget == Side.HAVE) ? haveMarketID : wantMarketID;

        List<ItemID> commodities = new ArrayList<>();
        List<ItemID> companies = new ArrayList<>();
        for (ItemID id : getAvailableMarkets()) {
            if (id.equals(excludeID)) continue;
            if (ShareVisualHelpers.isCompanyShare(id)) companies.add(id);
            else commodities.add(id);
        }
        commodityCount = commodities.size();
        companyCount = companies.size();

        List<ItemID> visible = (activeTab == Tab.COMPANIES) ? companies : commodities;
        sortMarkets(visible, sortByTab.get(activeTab));

        for (ItemID marketID : visible) {
            // custom share icon when available (T-148); vanilla ItemStack fallback
            MarketFavoriteButton btn = new MarketFavoriteButton(
                    ClientMarketManager.marketStack(marketID),
                    marketID,
                    id -> onDropdownItemSelected(id),
                    () -> {} // No favorite toggle in pair selector
            ) {
                @Override
                protected void render() {
                    //GuiGraphics raw = (getGraphics() instanceof ClientGraphics cg) ? cg.getGraphics() : null; // mc<=1.21.11
                    GuiGraphicsExtractor raw = (getGraphics() instanceof ClientGraphics cg) ? cg.getGraphics() : null; // mc>=26.1
                    boolean customDrawn = raw != null
                            && ShareVisualHelpers.tryRenderShareIcon(raw, 0, 0, getWidth(), getHeight(), getMarketID());
                    if (!customDrawn) {
                        super.render();
                        return;
                    }
                    // Suppress the vanilla item draw inside super.render() (and its
                    // tooltip, which we redraw manually below to preserve the share name).
                    ItemStack saved = getItemStack();
                    setItemStack(null);
                    super.render(); // draws the favorite star overlay only
                    setItemStack(saved);
                    if (isMouseOver() && saved != null) {
                        drawTooltip(saved, getMousePos());
                    }
                }
            };
            btn.setSelected(marketID.equals(currentSelection));
            btn.setFavorite(false);
            allDropdownButtons.add(btn);
        }
        applyDropdownFilter();
        updateTabButtonLabels();
        updateSortButtonLabel();
    }

    /**
     * Sorts the given list of markets in place according to the requested {@link Sort} mode.
     * <ul>
     *   <li>{@link Sort#NAME} — reversed-segment name grouping (same as elsewhere).</li>
     *   <li>{@link Sort#PRICE} — descending by current market price; missing markets last.</li>
     *   <li>{@link Sort#SUPPLY_RATIO} — descending {@code totalSharesIssued / maxSupply};
     *       unlimited-cap companies ({@code maxSupply == 0}) and non-companies sort last.</li>
     *   <li>{@link Sort#VOLUME} — <b>no-op fallback</b>: no client-side 24h-volume
     *       accessor exists yet, so this currently sorts by name. See task T-146 report.</li>
     * </ul>
     */
    private void sortMarkets(List<ItemID> markets, Sort sort) {
        switch (sort) {
            case NAME:
                markets.sort(StockMarketGuiElement.MARKET_TYPE_COMPARATOR);
                break;
            case PRICE:
                markets.sort((a, b) -> {
                    ClientMarket ma = getMarket(a);
                    ClientMarket mb = getMarket(b);
                    double pa = ma != null ? ma.getCurrentMarketRealPrice() : Double.NEGATIVE_INFINITY;
                    double pb = mb != null ? mb.getCurrentMarketRealPrice() : Double.NEGATIVE_INFINITY;
                    return Double.compare(pb, pa);
                });
                break;
            case SUPPLY_RATIO:
                markets.sort((a, b) -> Double.compare(supplyRatio(b), supplyRatio(a)));
                break;
            case VOLUME:
                // No 24h volume accessor exists on IClientMarket/ClientMarket yet.
                // T-146 report: sort falls back to name until a volume accessor is added.
                markets.sort(StockMarketGuiElement.MARKET_TYPE_COMPARATOR);
                break;
        }
    }

    /**
     * @return {@code totalSharesIssued / maxSupply} for company shares, or
     *         {@link Double#NEGATIVE_INFINITY} when the item is not a company
     *         share or has unlimited supply ({@code maxSupply == 0}). Using
     *         {@code NEGATIVE_INFINITY} sinks these to the bottom of the
     *         descending sort.
     */
    private static double supplyRatio(ItemID id) {
        var sv = ShareVisualHelpers.getShareVisualsOrNull(id);
        if (sv == null || sv.maxSupply() == 0) return Double.NEGATIVE_INFINITY;
        return (double) sv.totalSharesIssued() / (double) sv.maxSupply();
    }

    /**
     * @return the shared active market group (Commodities vs Companies).
     *         T-155: read by the top-level segmented control (TradeScreen) to
     *         initialize its highlighted state, and by {@link FavoritesBar}.
     */
    public static Tab getActiveTab() {
        return activeTab;
    }

    /**
     * Switches the active market group and persists the choice for the rest of the
     * session, then repopulates the open dropdown so the pair-mode list reflects the
     * new group. When the dropdown is closed the static state is still updated (so the
     * next open shows the right group).
     * <p>
     * T-155: made public so the shared top-level Commodities/Companies control on
     * {@code TradeScreen} can drive this widget's split instead of the (now hidden)
     * in-dropdown toggle. Safe to call in either mode.
     * @param tab the market group to activate
     */
    public void setActiveTab(Tab tab) {
        if (activeTab == tab) return;
        activeTab = tab;
        if (dropdownTarget != null) {
            populateDropdown();
            layoutChanged();
        }
    }

    /**
     * Cycles the sort mode for the currently active tab. On the Commodities tab
     * {@link Sort#SUPPLY_RATIO} is skipped because non-company markets have no
     * supply ratio to sort on.
     */
    private void cycleSort() {
        Sort[] options = availableSorts(activeTab);
        Sort current = sortByTab.get(activeTab);
        int idx = 0;
        for (int i = 0; i < options.length; i++) {
            if (options[i] == current) { idx = i; break; }
        }
        sortByTab.put(activeTab, options[(idx + 1) % options.length]);
        if (dropdownTarget != null) {
            populateDropdown();
            layoutChanged();
        }
    }

    /**
     * @return the sort cycle for the given tab. Companies get all four options;
     *         Commodities skip {@link Sort#SUPPLY_RATIO}.
     */
    private static Sort[] availableSorts(Tab tab) {
        if (tab == Tab.COMPANIES) {
            return new Sort[] { Sort.NAME, Sort.PRICE, Sort.SUPPLY_RATIO, Sort.VOLUME };
        }
        return new Sort[] { Sort.NAME, Sort.PRICE, Sort.VOLUME };
    }

    /**
     * Refreshes the tab button labels to include the per-tab count and applies
     * a background color that visually distinguishes the active tab.
     */
    private void updateTabButtonLabels() {
        String cmd = Component.translatable("gui.stockmarket.pair_selector.tab.commodities").getString();
        String cpn = Component.translatable("gui.stockmarket.pair_selector.tab.companies").getString();
        commoditiesTabButton.setText(cmd + " (" + commodityCount + ")");
        companiesTabButton.setText(cpn + " (" + companyCount + ")");
        commoditiesTabButton.setBackgroundColor(activeTab == Tab.COMMODITIES ? ACTIVE_TAB_COLOR : INACTIVE_TAB_COLOR);
        companiesTabButton.setBackgroundColor(activeTab == Tab.COMPANIES ? ACTIVE_TAB_COLOR : INACTIVE_TAB_COLOR);
    }

    /**
     * Refreshes the sort button label to reflect the current tab's sort choice.
     */
    private void updateSortButtonLabel() {
        Sort s = sortByTab.get(activeTab);
        String key;
        switch (s) {
            case PRICE: key = "gui.stockmarket.pair_selector.sort.price"; break;
            case SUPPLY_RATIO: key = "gui.stockmarket.pair_selector.sort.supplyRatio"; break;
            case VOLUME: key = "gui.stockmarket.pair_selector.sort.volume"; break;
            case NAME:
            default: key = "gui.stockmarket.pair_selector.sort.name"; break;
        }
        sortButton.setText(Component.translatable(key).getString());
    }

    /**
     * SM-310: re-fills the dropdown from the client market cache if it is open (a market was
     * created while the player was choosing); keeps the search text. A closed dropdown is filled
     * when it opens, so nothing happens then.
     */
    public void refreshDropdown() {
        if (dropdownTarget != null)
            populateDropdown();
    }

    /**
     * Closes the dropdown and clears the selection target.
     */
    private void closeDropdown() {
        dropdownTarget = null;
        dropdownFrame.setEnabled(false);
        allDropdownButtons.clear();

        // Restore hidden elements
        haveSlotButton.setEnabled(true);
        wantSlotButton.setEnabled(true);
        haveNameLabel.setEnabled(true);
        wantNameLabel.setEnabled(true);
        haveBalanceTitleLabel.setEnabled(true);
        wantBalanceTitleLabel.setEnabled(true);
        haveBalanceLabel.setEnabled(true);
        wantBalanceLabel.setEnabled(true);
        rateLabel.setEnabled(true);
        swapButton.setEnabled(true);
    }

    /**
     * Filters the dropdown list based on the current search field text.
     * Matches against the item display name first, then falls back to the full
     * tooltip text (includes enchantment names, potion effects, etc.).
     */
    private void applyDropdownFilter() {
        dropdownList.removeChilds();
        String filter = dropdownSearchField.getText().toLowerCase().trim();
        for (MarketFavoriteButton btn : allDropdownButtons) {
            if (filter.isEmpty()
                    || btn.getItemStack().getHoverName().getString().toLowerCase().contains(filter)
                    || ClientPlayerUtilities.getItemDisplayText(btn.getItemStack()).toLowerCase().contains(filter)) {
                dropdownList.addChild(btn);
            }
        }
        boolean empty = dropdownList.getChilds().isEmpty();
        dropdownEmptyLabel.setEnabled(empty);
        dropdownList.setEnabled(!empty); // SM-551: the line stands in the list's place, not on top of it
    }

    /**
     * Called when an item is selected from the dropdown grid.
     */
    private void onDropdownItemSelected(ItemID selectedID) {
        if (dropdownTarget == Side.HAVE) {
            haveMarketID = selectedID;
            updateHaveDisplay();
        } else if (dropdownTarget == Side.WANT) {
            wantMarketID = selectedID;
            updateWantDisplay();
        }
        closeDropdown();
        updateRate();
        refreshBalances();
        firePairSelected();
    }

    // ── Swap ──

    /**
     * Swaps the "have" and "want" selections and fires the callback.
     */
    private void onSwap() {
        ItemID temp = haveMarketID;
        haveMarketID = wantMarketID;
        wantMarketID = temp;
        updateHaveDisplay();
        updateWantDisplay();
        updateRate();
        refreshBalances();
        firePairSelected();
    }

    // ── Display updates ──

    /**
     * Updates the "have" side display (icon and name label).
     */
    private void updateHaveDisplay() {
        if (haveMarketID != null) {
            haveItemView.setItemStack(ClientMarketManager.marketStack(haveMarketID));
            haveNameLabel.setText(ClientMarketManager.marketStack(haveMarketID).getHoverName().getString());
        } else {
            haveItemView.setItemStack(null); // empty slot: button background stays visible
            haveNameLabel.setText(Component.translatable("gui.stockmarket.pair_selector.select").getString());
        }
    }

    /**
     * Updates the "want" side display (icon and name label).
     */
    private void updateWantDisplay() {
        if (wantMarketID != null) {
            wantItemView.setItemStack(ClientMarketManager.marketStack(wantMarketID));
            wantNameLabel.setText(ClientMarketManager.marketStack(wantMarketID).getHoverName().getString());
        } else {
            wantItemView.setItemStack(null); // empty slot: button background stays visible
            wantNameLabel.setText(Component.translatable("gui.stockmarket.pair_selector.select").getString());
        }
    }

    /**
     * Recalculates and updates the cross-rate label from the two market prices.
     * Rate = wantPrice / havePrice (how many "have" items per 1 "want" item).
     * SM-368: called by the trade screen every tick, together with the trade panel's rate, so both
     * show the same value (this widget used to refresh on its own 500 ms timer and lag behind).
     */
    public void updateRate() {
        if (haveMarketID == null || wantMarketID == null) {
            rateLabel.setText(Component.translatable("gui.stockmarket.pair_selector.rate_unknown").getString());
            return;
        }

        ClientMarket haveMarket = getMarket(haveMarketID);
        ClientMarket wantMarket = getMarket(wantMarketID);
        if (haveMarket == null || wantMarket == null) {
            rateLabel.setText(Component.translatable("gui.stockmarket.pair_selector.rate_unknown").getString());
            return;
        }

        double havePrice = haveMarket.getCurrentMarketRealPrice();
        double wantPrice = wantMarket.getCurrentMarketRealPrice();

        if (havePrice <= 0) {
            rateLabel.setText(Component.translatable("gui.stockmarket.pair_selector.rate_unknown").getString());
            return;
        }

        double rate = wantPrice / havePrice;
        String haveName = ClientMarketManager.marketStack(haveMarketID).getHoverName().getString();
        String wantName = ClientMarketManager.marketStack(wantMarketID).getHoverName().getString();
        rateLabel.setText(Numbers.money(rate) + " " + haveName + " / " + wantName);
    }

    /**
     * Fetches bank balances for both the "have" and "want" items and updates the labels.
     */
    private void refreshBalances() {
        UUID playerUUID = Minecraft.getInstance().player != null
                ? Minecraft.getInstance().player.getUUID() : null;
        if (playerUUID == null) return;

        // T-131 balance-display fix: show the SELECTED account's balances; only fall
        // back to the personal account while none has been resolved (nr == -1).
        java.util.concurrent.CompletableFuture<net.kroia.banksystem.banking.clientdata.BankAccountData> accountFuture =
                (selectedBankAccountNr == -1)
                        ? getBankManager().getPersonalBankAccountDataAsync(playerUUID)
                        : getBankManager().getBankAccountDataAsync(selectedBankAccountNr);
        accountFuture.thenAccept(bankAccountData -> {
            if (bankAccountData == null) return;

            // "Have" item balance
            if (haveMarketID != null) {
                BankData haveBalance = bankAccountData.bankData.get(haveMarketID);
                haveBalanceLabel.setText(Numbers.amount(haveBalance != null ? haveBalance.getRealBalance() : 0.0)); // SM-550
            } else {
                haveBalanceLabel.setText(Component.translatable("gui.stockmarket.pair_selector.balance_unknown").getString());
            }

            // "Want" item balance
            if (wantMarketID != null) {
                BankData wantBalance = bankAccountData.bankData.get(wantMarketID);
                wantBalanceLabel.setText(Numbers.amount(wantBalance != null ? wantBalance.getRealBalance() : 0.0));
            } else {
                wantBalanceLabel.setText(Component.translatable("gui.stockmarket.pair_selector.balance_unknown").getString());
            }
        });
    }

    /**
     * Fires the pair selected callback with the current selections.
     */
    private void firePairSelected() {
        onPairSelected.accept(new PairSelection(haveMarketID, wantMarketID));
    }

    // ── Render ──

    @Override
    protected void render() {
        long now = System.currentTimeMillis();

        // Periodic balance refresh (~2s)
        if (now - lastBalanceRefreshMs > BALANCE_REFRESH_INTERVAL_MS) {
            lastBalanceRefreshMs = now;
            refreshBalances();
        }
    }

    // ── Layout ──

    /**
     * Layout:
     * <pre>
     * Row 0: [I WANT:    ] [I HAVE:    ]
     * Row 1: [  ItemIcon  ] [  ItemIcon  ]
     * Row 2: [  ItemName  ] [  ItemName  ]
     * Row 3: [  Balance   ] [  Balance   ]
     *        [    xxx     ] [    xxx     ]
     * Row 4: [ Rate: x.xx have/want ] [Swap]
     * (Dropdown overlays the bottom half when open)
     * </pre>
     */
    @Override
    protected void layoutChanged() {
        int p = 2;
        int s = 2;
        int w = getWidth();
        int h = getHeight();
        int halfW = (w - p * 2 - s) / 2;
        int iconSize = 24;
        int labelHeight = 12;
        int balanceLineHeight = 8; // T-159: one line of the two-line balance block (font scale 0.6)
        int buttonHeight = 16;
        int swapButtonWidth = 36;

        int y = p;
        int leftX = p;
        int rightX = p + halfW + s;

        // Row 0: labels — WANT (traded item) on the left, HAVE on the right
        wantLabel.setBounds(leftX, y, halfW, labelHeight);
        haveLabel.setBounds(rightX, y, halfW, labelHeight);
        y += labelHeight + s;

        // Row 1: item icons (centered in each half)
        int iconLeftOffset = (halfW - iconSize) / 2;
        wantSlotButton.setBounds(leftX + iconLeftOffset, y, iconSize, iconSize);
        haveSlotButton.setBounds(rightX + iconLeftOffset, y, iconSize, iconSize);
        wantItemView.setBounds(0, 0, iconSize, iconSize);
        haveItemView.setBounds(0, 0, iconSize, iconSize);
        y += iconSize + s;

        // Row 2: item names
        wantNameLabel.setBounds(leftX, y, halfW, labelHeight);
        haveNameLabel.setBounds(rightX, y, halfW, labelHeight);
        y += labelHeight + s;

        // Row 3: balances — "Balance" title line, value line below
        wantBalanceTitleLabel.setBounds(leftX, y, halfW, balanceLineHeight);
        haveBalanceTitleLabel.setBounds(rightX, y, halfW, balanceLineHeight);
        y += balanceLineHeight;
        wantBalanceLabel.setBounds(leftX, y, halfW, balanceLineHeight);
        haveBalanceLabel.setBounds(rightX, y, halfW, balanceLineHeight);
        y += balanceLineHeight + s;

        // Row 4: rate label and swap button
        int rateWidth = w - p * 2 - swapButtonWidth - s;
        rateLabel.setBounds(leftX, y, rateWidth, buttonHeight);
        swapButton.setBounds(leftX + rateWidth + s, y, swapButtonWidth, buttonHeight);

        // Dropdown frame spans full width, below the header labels
        if (dropdownTarget != null && dropdownFrame.isEnabled()) {
            int dropdownY = haveLabel.getBottom() + s;
            int dropdownH = h - dropdownY - p;

            dropdownFrame.setBounds(leftX, dropdownY, w - 2 * p, Math.max(0, dropdownH));

            // T-146 / T-155 layout inside the dropdown:
            //   Row B: [Search: field]                        [Sort]
            //   Row C: market list (fills remaining)
            // T-155: the Commodities/Companies tab row was removed — the shared
            // top-level segmented control (TradeScreen) now owns the group split, so
            // the search row starts at the top of the dropdown and the reclaimed
            // vertical space goes to the market list.
            int innerP = 2;
            int searchH = 14;
            int sortW = 70;
            int dw = dropdownFrame.getWidth() - 2 * innerP;

            int searchY = innerP;
            int searchLabelW = Math.max(24, (dw - sortW - innerP) / 4);
            int searchFieldW = dw - searchLabelW - innerP - sortW - innerP;
            dropdownSearchLabel.setBounds(innerP, searchY, searchLabelW, searchH);
            dropdownSearchField.setBounds(innerP + searchLabelW + innerP, searchY,
                    Math.max(0, searchFieldW), searchH);
            sortButton.setBounds(innerP + dw - sortW, searchY, sortW, searchH);

            int listY = dropdownSearchField.getBottom() + innerP;
            dropdownList.setBounds(0, listY, dropdownFrame.getWidth(), Math.max(0, dropdownFrame.getHeight() - listY));
            dropdownEmptyLabel.setBounds(0, listY, dropdownFrame.getWidth(), 24);
        }
    }
}
