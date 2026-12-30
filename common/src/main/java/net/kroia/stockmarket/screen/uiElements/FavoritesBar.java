package net.kroia.stockmarket.screen.uiElements;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.stockmarket.client.company.ShareVisualHelpers;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Scrollable grid panel displaying ALL available markets.
 * <p>
 * Each market is shown as a {@link MarketFavoriteButton} with a star overlay
 * to toggle favorite status. Favorites are pinned to the top of the grid in
 * their stable add-order from player preferences; non-favorites follow sorted
 * alphabetically by display name.
 * <p>
 * An {@link ItemView} at the top shows the currently selected market icon.
 */
public class FavoritesBar extends StockMarketGuiElement {

    private final Consumer<ItemID> onMarketSelected;

    private final ItemView selectedMarketView;
    private final Label priceLabel;
    private final Label searchLabel;
    private final TextBox searchField;
    private final VerticalListView marketGrid;
    private final LayoutGrid gridLayout;

    /** All market buttons in display order, kept for search filtering. */
    private final List<MarketFavoriteButton> allMarketButtons = new ArrayList<>();

    // Bank balance display section
    private final Label emptyLabel;
    private boolean marketsLoaded = false;
    private final Frame balanceFrame;
    private final Label balanceTitleLabel;
    private final ItemView currencyIcon;
    private final Label currencyBalanceLabel;
    private final ItemView marketItemIcon;
    private final Label marketItemBalanceLabel;
    @Nullable
    private ItemID tradingCurrencyID;

    // Timer for periodic balance refresh
    private long lastBalanceRefreshMs = 0;
    private static final long BALANCE_REFRESH_INTERVAL_MS = 2000;

    /**
     * T-131 (balance-display fix): the bank account whose balances are shown in the
     * "Bank Balance" frame. Mirrors {@code TradeScreen.selectedBankAccountNr} so this
     * panel displays the SELECTED account's holdings (not always the personal one).
     * {@code -1} means "not resolved yet" and falls back to the player's personal
     * account, preserving behaviour for single-account players.
     */
    private int selectedBankAccountNr = -1;

    /** The market currently displayed in the trade screen. */
    @Nullable
    private ItemID currentMarketID;

    /**
     * T-155: the active market group (Commodities vs Companies) this bar filters by.
     * Driven by the shared, top-level segmented control owned by {@code TradeScreen}
     * (see {@link #setActiveGroup(PairSelectorWidget.Tab)}). Only markets whose group
     * matches this value are shown in the grid — commodities are ItemIDs for which
     * {@link ShareVisualHelpers#isCompanyShare(ItemID)} is false, companies are those
     * for which it is true. Initialized from the shared session state so the group
     * chosen in pair mode carries over when opening in money mode.
     */
    private PairSelectorWidget.Tab activeGroup = PairSelectorWidget.getActiveTab();

    // Dirty-flag for deferred rebuild (avoids ConcurrentModificationException
    // when rebuild is triggered from inside a click handler while the GUI
    // framework is still iterating the children list).
    private boolean needsRebuild = false;
    private List<ItemID> pendingAllMarkets;
    private List<ItemID> pendingFavoriteIDs;
    @Nullable
    private ItemID pendingSelectedID;

    /**
     * @param onMarketSelected callback fired when a market button is clicked
     */
    public FavoritesBar(Consumer<ItemID> onMarketSelected) {
        super();
        this.onMarketSelected = onMarketSelected;
        setEnableBackground(true);

        // Icon showing the currently selected market item
        selectedMarketView = new ItemView();
        selectedMarketView.setEnabled(false);
        addChild(selectedMarketView);

        // Live price label next to the selected market icon
        priceLabel = new Label("--");
        priceLabel.setTextFontScale(0.7f);
        priceLabel.setEnabled(false);
        addChild(priceLabel);

        // Search label and field for filtering the market grid
        searchLabel = new Label(Component.translatable("gui.stockmarket.search").getString());
        searchLabel.setTextFontScale(0.7f);
        searchLabel.setAlignment(Label.Alignment.RIGHT);
        addChild(searchLabel);

        searchField = new TextBox();
        searchField.setTextFontScale(0.7f);
        searchField.setMaxChars(40);
        searchField.setOnTextChanged(text -> applySearchFilter());
        addChild(searchField);

        // Scrollable grid for all market buttons
        marketGrid = new VerticalListView();
        gridLayout = new LayoutGrid(0, 0, false, false, 0, 1, Alignment.TOP);
        marketGrid.setLayout(gridLayout);
        addChild(marketGrid);

        // SM-551: line over the empty grid (not a grid child: the cells are icon sized)
        emptyLabel = UiTexts.emptyLine(false, "list.no_market");
        emptyLabel.setEnabled(false);
        addChild(emptyLabel);

        // Bank balance frame below the grid
        balanceFrame = new Frame();
        balanceFrame.setEnableBackground(true);
        addChild(balanceFrame);

        balanceTitleLabel = new Label(Component.translatable("gui.stockmarket.favorites_bar.bank_balance").getString());
        balanceTitleLabel.setAlignment(Label.Alignment.CENTER);
        balanceTitleLabel.setTextFontScale(0.7f);
        UiTexts.tip(balanceTitleLabel, "gui.stockmarket.favorites_bar.bank_balance.tooltip");
        balanceFrame.addChild(balanceTitleLabel);

        currencyIcon = new ItemView();
        currencyIcon.setEnabled(false);
        // Open the item tooltip to the LEFT of the mouse (TOP_RIGHT anchors the tooltip's right edge at the cursor)
        currencyIcon.setTooltipPositionAlignment(Alignment.TOP_RIGHT);
        balanceFrame.addChild(currencyIcon);
        currencyBalanceLabel = new Label("--");
        currencyBalanceLabel.setTextFontScale(0.7f);
        balanceFrame.addChild(currencyBalanceLabel);

        marketItemIcon = new ItemView();
        marketItemIcon.setEnabled(false);
        marketItemIcon.setTooltipPositionAlignment(Alignment.TOP_RIGHT); // tooltip opens left, see currencyIcon
        balanceFrame.addChild(marketItemIcon);
        marketItemBalanceLabel = new Label("--");
        marketItemBalanceLabel.setTextFontScale(0.7f);
        balanceFrame.addChild(marketItemBalanceLabel);
    }

    /**
     * Clears and rebuilds the grid from the given market lists.
     * Call this when markets change or when the selected market switches.
     *
     * @param allMarkets       all available market IDs
     * @param favoriteIDs      ordered list of favorite market IDs (in the order they were added)
     * @param selectedMarketID the currently active market, or null if none
     */
    public void rebuild(List<ItemID> allMarkets, List<ItemID> favoriteIDs,
                        @Nullable ItemID selectedMarketID) {
        this.currentMarketID = selectedMarketID;
        marketGrid.removeChilds();
        allMarketButtons.clear();

        // Update selected market icon
        if (selectedMarketID != null) {
            selectedMarketView.setItemStack(ClientMarketManager.marketStack(selectedMarketID));
            selectedMarketView.setEnabled(true);
            priceLabel.setEnabled(true);
            marketItemIcon.setItemStack(ClientMarketManager.marketStack(selectedMarketID));
            marketItemIcon.setEnabled(true);
        } else {
            selectedMarketView.setEnabled(false);
            priceLabel.setEnabled(false);
            marketItemIcon.setEnabled(false);
        }

        // Build sorted list: favorites first (stable order), then non-favorites alphabetically
        List<ItemID> sorted = new ArrayList<>();
        for (ItemID fav : favoriteIDs) {
            if (allMarkets.contains(fav)) {
                sorted.add(fav);
            }
        }
        List<ItemID> nonFavorites = new ArrayList<>();
        for (ItemID market : allMarkets) {
            if (!favoriteIDs.contains(market)) {
                nonFavorites.add(market);
            }
        }
        nonFavorites.sort(StockMarketGuiElement.MARKET_TYPE_COMPARATOR);
        sorted.addAll(nonFavorites);

        // Create buttons (stored for search filtering)
        for (ItemID marketID : sorted) {
            boolean isFav = favoriteIDs.contains(marketID);
            boolean isSel = marketID.equals(selectedMarketID);
            MarketFavoriteButton btn = new MarketFavoriteButton(
                    ClientMarketManager.marketStack(marketID),
                    marketID,
                    id -> onMarketSelected.accept(id),
                    () -> onFavoriteToggled(marketID)
            );
            btn.setFavorite(isFav);
            btn.setSelected(isSel);
            allMarketButtons.add(btn);
        }

        // Apply current search filter to populate the grid
        applySearchFilter();

        // Fetch updated bank balances
        refreshBalances();

        // Trigger layout recalculation
        layoutChanged();
    }

    /**
     * Schedules a rebuild for the next render frame.
     * Use this instead of rebuild() when called from inside a click handler.
     */
    public void scheduleRebuild(List<ItemID> allMarkets, List<ItemID> favoriteIDs,
                                @Nullable ItemID selectedMarketID) {
        needsRebuild = true;
        pendingAllMarkets = allMarkets;
        pendingFavoriteIDs = favoriteIDs;
        pendingSelectedID = selectedMarketID;
    }

    /**
     * Called when the star on a market button is toggled.
     * Adds or removes the market from favorites and triggers a rebuild.
     */
    private void onFavoriteToggled(ItemID marketID) {
        var prefs = getPlayerPreferences();
        if (prefs.isFavorite(marketID)) {
            prefs.removeFavorite(marketID);
        } else {
            prefs.addFavorite(marketID);
        }
        updatePlayerPreferences(prefs);
        scheduleRebuild(getAvailableMarkets(), prefs.getFavoriteMarketIDs(), currentMarketID);
    }

    /**
     * T-155: sets the active market group (Commodities vs Companies) this bar filters
     * by and re-applies the grid filter immediately so money mode reflects the shared
     * top-level control's selection. No-op-safe to call even when the group is
     * unchanged.
     * @param group the market group to display
     */
    public void setActiveGroup(PairSelectorWidget.Tab group) {
        this.activeGroup = group;
        applySearchFilter();
    }

    /**
     * Filters the market grid based on the current search field text.
     * Matches against the item display name first, then falls back to the full
     * tooltip text (includes enchantment names, potion effects, etc.).
     */
    private void applySearchFilter() {
        marketGrid.removeChilds();
        String filter = searchField.getText().toLowerCase().trim();
        for (MarketFavoriteButton btn : allMarketButtons) {
            // T-155: first apply the shared Commodities/Companies group filter — a
            // market is only eligible when its group matches the active group.
            boolean isCompany = ShareVisualHelpers.isCompanyShare(btn.getMarketID());
            boolean groupMatches = (activeGroup == PairSelectorWidget.Tab.COMPANIES) == isCompany;
            if (!groupMatches) continue;
            // prefer company displayName if this ItemID is a stamped share (T-147)
            String displayName = ShareVisualHelpers
                    .getDisplayName(btn.getMarketID(), btn.getItemStack().getHoverName())
                    .getString().toLowerCase();
            if (filter.isEmpty()
                    || displayName.contains(filter)
                    || btn.getItemStack().getHoverName().getString().toLowerCase().contains(filter)
                    || ClientPlayerUtilities.getItemDisplayText(btn.getItemStack()).toLowerCase().contains(filter)) {
                marketGrid.addChild(btn);
            }
        }
        updateEmptyLabel();
    }

    /** SM-551: "Loading..." until the market list arrived, "No market found" when nothing matches. */
    private void updateEmptyLabel() {
        boolean empty = marketGrid.getChilds().isEmpty();
        boolean loading = allMarketButtons.isEmpty() && !marketsLoaded;
        emptyLabel.setText(Component.translatable(loading ? "gui.stockmarket.list.loading" : "gui.stockmarket.list.no_market").getString());
        emptyLabel.setEnabled(empty);
        marketGrid.setEnabled(!empty); // SM-551: the line stands in the grid's place, not on top of it
    }

    /** SM-551: the server answered the market list request. */
    public void setMarketsLoaded() {
        marketsLoaded = true;
        updateEmptyLabel();
    }

    /**
     * Fetches current bank balances for the trading currency and the selected market item.
     * Called after market switch and periodically from render().
     */
    public void refreshBalances() {
        if (currentMarketID == null) return;
        UUID playerUUID = Minecraft.getInstance().player != null
                ? Minecraft.getInstance().player.getUUID() : null;
        if (playerUUID == null) return;

        // Fetch currency ID if not yet known
        if (tradingCurrencyID == null) {
            getMarketManager().getTradingCurrencyIDAsync().thenAccept(currencyID -> {
                tradingCurrencyID = currencyID;
                if (currencyID != null) {
                    currencyIcon.setItemStack(ClientMarketManager.marketStack(currencyID));
                    currencyIcon.setEnabled(true);
                }
                fetchBalances(playerUUID);
            });
        } else {
            fetchBalances(playerUUID);
        }
    }

    /**
     * Sets the bank account whose balances are shown in the "Bank Balance" frame
     * (T-131 balance-display fix) and immediately refreshes the labels so the
     * displayed holdings follow the account selected in the trade screen. Passing
     * {@code -1} restores the personal-account fallback.
     * @param accountNr the selected account number, or {@code -1} for personal
     */
    public void setSelectedBankAccountNr(int accountNr) {
        this.selectedBankAccountNr = accountNr;
        // Reflect the new account immediately instead of waiting for the 2s timer.
        refreshBalances();
    }

    /**
     * Fetches bank account data and updates the currency and market item balance labels.
     * Uses the SELECTED account ({@link #selectedBankAccountNr}) when one has been
     * resolved, otherwise falls back to the player's personal account.
     */
    private void fetchBalances(UUID playerUUID) {
        java.util.concurrent.CompletableFuture<BankAccountData> accountFuture =
                (selectedBankAccountNr == -1)
                        ? getBankManager().getPersonalBankAccountDataAsync(playerUUID)
                        : getBankManager().getBankAccountDataAsync(selectedBankAccountNr);
        accountFuture.thenAccept(bankAccountData -> {
            if (bankAccountData == null) return;

            // Currency balance
            if (tradingCurrencyID != null) {
                BankData currencyBalance = bankAccountData.bankData.get(tradingCurrencyID);
                currencyBalanceLabel.setText(Numbers.money(currencyBalance != null ? currencyBalance.balance() : 0L)); // SM-550
            }

            // Market item balance
            if (currentMarketID != null) {
                BankData itemBalance = bankAccountData.bankData.get(currentMarketID);
                marketItemBalanceLabel.setText(Numbers.amount(itemBalance != null ? itemBalance.getRealBalance() : 0.0));
            }
        });
    }

    @Override
    protected void render() {
        if (needsRebuild) {
            needsRebuild = false;
            rebuild(pendingAllMarkets, pendingFavoriteIDs, pendingSelectedID);
        }

        // Update live price label
        if (currentMarketID != null) {
            ClientMarket market = getMarket(currentMarketID);
            if (market != null) {
                double price = market.getCurrentMarketRealPrice();
                priceLabel.setText(Double.isFinite(price) ? Numbers.money(price) : "--");
            }
        }

        // Periodic balance refresh
        long now = System.currentTimeMillis();
        if (now - lastBalanceRefreshMs > BALANCE_REFRESH_INTERVAL_MS) {
            lastBalanceRefreshMs = now;
            refreshBalances();
        }
    }

    /**
     * Layout:
     * [Selected Market Icon 24x24]
     * [--- Market Grid (scrollable, fills remaining) ---]
     * [--- Bank Balance Frame ---]
     * | "Bank Balance" title                        |
     * | [CurrencyIcon] balance | [ItemIcon] balance |
     */
    @Override
    protected void layoutChanged() {
        int p = 2;
        int s = 2;
        int selectedIconSize = 24;
        int balanceIconSize = 16;
        int titleHeight = 12;
        int balanceRowHeight = 18;
        int balanceFrameHeight = titleHeight + s + balanceRowHeight + p * 2;

        int y = p;
        int w = getWidth();

        // Selected market icon at top-left, price label to its right
        if (selectedMarketView.isEnabled()) {
            selectedMarketView.setBounds(p, y, selectedIconSize, selectedIconSize);
            int labelX = selectedMarketView.getRight() + s;
            priceLabel.setBounds(labelX, y, w - labelX - p, selectedIconSize);
            y = selectedMarketView.getBottom() + s;
        }

        // Search label + field between the selected market icon and the market grid
        int searchHeight = 14;
        int searchLabelW = w / 4;
        searchLabel.setBounds(p, y, searchLabelW, searchHeight);
        searchField.setBounds(p + searchLabelW + s, y, w - 2 * p - searchLabelW - s, searchHeight);
        y += searchHeight + s;

        // Market grid fills the space between the search field and the balance frame
        int gridWidth = w - 2 * p;
        int gridHeight = getHeight() - y - s - balanceFrameHeight - p;
        marketGrid.setBounds(p, y, gridWidth, Math.max(0, gridHeight));
        emptyLabel.setBounds(p, y, gridWidth, Math.min(24, Math.max(0, gridHeight)));

        // Update grid columns
        int containerWidth = marketGrid.getContainerWidth();
        if (containerWidth > 0) {
            gridLayout.columns = Math.max(1, containerWidth / ItemView.DEFAULT_WIDTH);
        }

        // Bank Balance frame at the bottom
        int frameY = marketGrid.getBottom() + s;
        balanceFrame.setBounds(p, frameY, w - 2 * p, balanceFrameHeight);

        // Layout inside the balance frame
        int fw = balanceFrame.getWidth();
        int halfW = fw / 2;
        balanceTitleLabel.setBounds(0, p, fw, titleHeight);

        int balanceY = titleHeight + s + p;
        // Left half: currency
        currencyIcon.setBounds(p, balanceY, balanceIconSize, balanceIconSize);
        currencyBalanceLabel.setBounds(p + balanceIconSize + s, balanceY, halfW - balanceIconSize - s - p * 2, balanceRowHeight);

        // Right half: market item
        marketItemIcon.setBounds(halfW + p, balanceY, balanceIconSize, balanceIconSize);
        marketItemBalanceLabel.setBounds(halfW + p + balanceIconSize + s, balanceY, halfW - balanceIconSize - s - p * 2, balanceRowHeight);
    }
}
