package net.kroia.stockmarket.screen;


import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.*;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.client.company.ShareVisualHelpers;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.networking.request.IndexAdminRequest;
import net.kroia.stockmarket.screen.index.CreateIndexTab;
import net.kroia.stockmarket.screen.index.IndexClient;
import net.kroia.stockmarket.screen.index.IndexDeleteDialog;
import net.kroia.stockmarket.screen.index.IndexIcons;
import net.kroia.stockmarket.screen.index.IndexSettingsScreen;
import net.kroia.stockmarket.screen.index.MarketDeleteWarningDialog;
import net.kroia.stockmarket.pluginsystem.screen.PluginGuiElement;
import net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Management screen using a TabElement to organize:
 * - Overview tab: market selector, candlestick chart, market management widgets, plugin overview
 * - Create Markets tab: category-based preset browser for batch market creation
 */

public class ManagementScreen extends StockMarketGuiScreen {

    private static class Texts{
        private static final String PREFIX = "gui."+ StockMarketMod.MOD_ID + ".management_screen.";
        private static final Component TITLE = Component.translatable(PREFIX +"title");


        public static final Component NEW_MARKET_TITLE = Component.translatable(PREFIX + "new_market_title");
        public static final Component NEW_CUSTOM_MARKET_BUTTON = Component.translatable(PREFIX + "new_custom_market");
        public static final Component NEW_MARKET_BY_CATEGORY = Component.translatable(PREFIX + "new_market_by_category");
        public static final Component SELECTED_MARKET_TITLE = Component.translatable(PREFIX + "selected_market_title");
        public static final Component REMOVE_MARKET_BUTTON = Component.translatable(PREFIX + "remove_market");

        public static final Component ASK_TITLE = Component.translatable(PREFIX + "ask_remove_title");
        public static final Component ASK_MSG = Component.translatable(PREFIX + "ask_remove_message");
        public static final Component MARKET_SETTINGS = Component.translatable(PREFIX + "market_settings");
        public static final Component MAINTENANCE = Component.translatable(PREFIX + "maintenance");
        /** Shared with MarketSettingsWidget's maintenance checkbox. */
        public static final Component MAINTENANCE_TOOLTIP = Component.translatable("gui." + StockMarketMod.MOD_ID + ".market_settings_widget.maintenance.tooltip");
        public static final Component TOOLTIP_NEW_CUSTOM_MARKET = Component.translatable(PREFIX + "new_custom_market.tooltip");
        public static final Component TOOLTIP_NEW_MARKET_BY_CATEGORY = Component.translatable(PREFIX + "new_market_by_category.tooltip");
        public static final Component TOOLTIP_REMOVE_SELECTED_TRADING_PAIR = Component.translatable(PREFIX + "remove_selected_trading_pair.tooltip");
        //public static final Component TOOLTIP_SELECTED_TRADING_PAIR = Component.translatable(PREFIX + "selected_trading_pair.tooltip");

        // "Broken market" placeholder texts: shown when a market's ItemID can no
        // longer be resolved to an ItemStack (dangling registry entry, e.g. caused
        // by items whose data components drift over time).
        public static Component brokenMarketName(short marketID) {
            return Component.translatable(PREFIX + "broken_market_name", String.valueOf(marketID));
        }
        public static final Component BROKEN_MARKET_TOOLTIP_LINE1 = Component.translatable(PREFIX + "broken_market.tooltip_line1");
        public static final Component BROKEN_MARKET_TOOLTIP_LINE2 = Component.translatable(PREFIX + "broken_market.tooltip_line2");


        public static final Component GENERAL_TITLE = Component.translatable(PREFIX + "general.title");
        public static final Component GENERAL_MAINTENANCE_ALL_MARKETS = Component.translatable(PREFIX + "general.maintenance_all_markets");
        public static final Component GENERAL_MAINTENANCE_ALL_MARKETS_TOOLTIP = Component.translatable(PREFIX + "general.maintenance_all_markets.tooltip");
        public static final Component GENERAL_END_MAINTENANCE_ALL_MARKETS = Component.translatable(PREFIX + "general.end_maintenance_all_markets");
        public static final Component GENERAL_END_MAINTENANCE_ALL_MARKETS_TOOLTIP = Component.translatable(PREFIX + "general.end_maintenance_all_markets.tooltip");
        public static final Component GENERAL_RESET_ALL_MARKETS_PRICE_CHART = Component.translatable(PREFIX + "general.reset_all_markets_price_chart");
        public static final Component GENERAL_RESET_ALL_MARKETS_PRICE_CHART_TOOLTIP = Component.translatable(PREFIX + "general.reset_all_markets_price_chart.tooltip");
        public static final Component GENERAL_RESET_ALL_MARKETS_PRICE_CHART_POPUP_ASK = Component.translatable(PREFIX + "general.reset_all_markets_price_chart_popup_ask");
        public static final Component GENERAL_RESET_ALL_MARKETS_PRICE_CHART_POPUP_MSG = Component.translatable(PREFIX + "general.reset_all_markets_price_chart_popup_msg");
        public static final Component GENERAL_DELETE_ALL_MARKETS = Component.translatable(PREFIX + "general.delete_all_markets");
        public static final Component GENERAL_DELETE_ALL_MARKETS_TOOLTIP = Component.translatable(PREFIX + "general.delete_all_markets.tooltip");
        public static final Component GENERAL_DELETE_ALL_MARKETS_POPUP_ASK = Component.translatable(PREFIX + "general.delete_all_markets_popup_ask");
        public static final Component GENERAL_DELETE_ALL_MARKETS_POPUP_MSG = Component.translatable(PREFIX + "general.delete_all_markets_popup_msg");

        public static final Component PLUGINS_TITLE = Component.translatable(PREFIX + "plugins.title");
        public static final Component PLUGINS_ENABLED = Component.translatable(PREFIX + "plugins.enabled");
        public static final Component PLUGINS_MANAGE = Component.translatable(PREFIX + "plugins.manage");
        public static final Component PLUGINS_MANAGE_TOOLTIP = Component.translatable(PREFIX + "plugins.manage.tooltip");
        public static final Component PLUGINS_ENABLED_TOOLTIP = Component.translatable(PREFIX + "plugins.enabled.tooltip");

        public static final Component MOD_SETTINGS = Component.translatable(PREFIX + "mod_settings");
        public static final Component MOD_SETTINGS_TOOLTIP = Component.translatable(PREFIX + "mod_settings.tooltip");

        public static final Component NEWS = Component.translatable(PREFIX + "news");
        public static final Component NEWS_TOOLTIP = Component.translatable(PREFIX + "news.tooltip");

    }
    public static final int elementHeight = 20;

    // Tab names
    private static final String TAB_OVERVIEW = Component.translatable("gui.stockmarket.management_screen.tab_overview").getString();
    private static final String TAB_CREATE_MARKETS = Component.translatable("gui.stockmarket.create_market_tab.title").getString();
    private static final String TAB_CREATE_INDEX = Component.translatable("gui.stockmarket.index_admin.tab_create_index").getString();
    private static final String TAB_PRESETS = Component.translatable("gui.stockmarket.management_screen.tab_presets").getString();

    // ---- Inner widget classes (used inside OverviewTab) ----

    /**
     * Widget for managing the currently selected market.
     * Shows the selected item icon, remove button, open/close toggle, and settings button.
     */
    public final class CurrentMarketManagerWidget extends StockMarketGuiElement{

        private final ItemView currentItemView;
        private final Label selectedMarketLabel;
        private final Button removeTradingPairButton;
        private final Button marketSettingsButton;
        private final CheckBox maintenanceCheckBox;
        private final Button endMaintenanceAllMarketsButton;
        private final Button maintenanceAllMarketsButton;
        private final ManagementScreen parentScreen;
        private boolean loadingCheckBox = false;
        // Tracks whether a market is currently selected. Drives the visibility of
        // maintenanceCheckBox and marketSettingsButton — both are meaningless without
        // a target market, and now hide instead of showing a dead-looking control.
        private boolean hasSelection = false;
        /** SM-465: the selected index, when an index (not a market) is selected; the widget then acts on it. */
        private @Nullable IndexTrading.Info currentIndex = null;

        public CurrentMarketManagerWidget(ManagementScreen parent)
        {
            super();
            this.setEnableBackground(false);
            parentScreen = parent;
            selectedMarketLabel = new Label(Texts.SELECTED_MARKET_TITLE.getString());
            selectedMarketLabel.setAlignment(Label.Alignment.CENTER);


            removeTradingPairButton = new Button(Texts.REMOVE_MARKET_BUTTON.getString(), this::onRemoveTradingPairButtonClicked);
            removeTradingPairButton.setBackgroundColor(0xFFe8711c);
            removeTradingPairButton.setHoverColor(0xFFe04c12);
            removeTradingPairButton.setPressedColor(0xFFe04c12);
            removeTradingPairButton.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            removeTradingPairButton.setHoverTooltipSupplier(Texts.TOOLTIP_REMOVE_SELECTED_TRADING_PAIR::getString);
            removeTradingPairButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            currentItemView = new ItemView();
            currentItemView.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            currentItemView.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            marketSettingsButton = new Button(Texts.MARKET_SETTINGS.getString(), this::onMarketSettingsButtonClicked);

            maintenanceCheckBox = new CheckBox(Texts.MAINTENANCE.getString(),this::onMaintenanceCheckBoxChanged);
            maintenanceCheckBox.setTextAlignment(GuiElement.Alignment.CENTER);
            maintenanceCheckBox.setHoverTooltipSupplier(Texts.MAINTENANCE_TOOLTIP::getString);
            maintenanceCheckBox.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            maintenanceCheckBox.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            endMaintenanceAllMarketsButton = new Button(Texts.GENERAL_END_MAINTENANCE_ALL_MARKETS.getString(), this::onEndMaintenanceAllMarkets);
            endMaintenanceAllMarketsButton.setHoverTooltipSupplier(Texts.GENERAL_END_MAINTENANCE_ALL_MARKETS_TOOLTIP::getString);
            endMaintenanceAllMarketsButton.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            endMaintenanceAllMarketsButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            maintenanceAllMarketsButton = new Button(Texts.GENERAL_MAINTENANCE_ALL_MARKETS.getString(), this::onMaintenanceAllMarkets);
            maintenanceAllMarketsButton.setHoverTooltipSupplier(Texts.GENERAL_MAINTENANCE_ALL_MARKETS_TOOLTIP::getString);
            maintenanceAllMarketsButton.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            maintenanceAllMarketsButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);

            this.addChild(selectedMarketLabel);
            this.addChild(removeTradingPairButton);
            this.addChild(currentItemView);
            this.addChild(marketSettingsButton);
            this.addChild(maintenanceCheckBox);
            this.addChild(endMaintenanceAllMarketsButton);
            this.addChild(maintenanceAllMarketsButton);

            this.setHeight(5*(elementHeight+spacing));

            // T-125: per-element disable from T-123 is intentionally removed —
            // an untrusted slave now cannot open the ManagementScreen at all
            // (see the openScreen() entry guard), so the per-widget gate here
            // would be dead code. If the screen ever becomes reachable on an
            // untrusted slave via a new entry point, add the guard THERE, not
            // back here.
        }
        @Override
        protected void render() {

        }

        @Override
        protected void layoutChanged() {
            int width = getWidth()-2*padding;

            selectedMarketLabel.setBounds(padding, padding, width, elementHeight-spacing);

            // Task 3: when no market is selected, hide the orange Delete button too
            // (same off-screen-bounds pattern used for maintenanceCheckBox / marketSettingsButton).
            // The item view stays full-width in that state so the "no selection" placeholder
            // reads cleanly without a floating Delete button to its right.
            if (hasSelection) {
                currentItemView.setBounds(padding, selectedMarketLabel.getBottom()+spacing, width/2, elementHeight);
                removeTradingPairButton.setBounds(currentItemView.getRight()+spacing, currentItemView.getTop(), width/2-spacing, elementHeight);
            } else {
                currentItemView.setBounds(padding, selectedMarketLabel.getBottom()+spacing, width, elementHeight);
                removeTradingPairButton.setBounds(-1000, -1000, 0, 0);
            }

            // Task 3: hide maintenanceCheckBox + marketSettingsButton when no market
            // is selected. Collapse their rows to zero-height so the open/close-all
            // buttons slide up and no dead space remains. Visibility is derived from
            // hasSelection (set by setCurrentMarket).
            if (hasSelection) {
                maintenanceCheckBox.setBounds(currentItemView.getLeft(), currentItemView.getBottom()+spacing, width, elementHeight);
                marketSettingsButton.setBounds(maintenanceCheckBox.getLeft(), maintenanceCheckBox.getBottom()+spacing, width, elementHeight);
            } else {
                // Zero-size + off-screen so hit-testing can't trigger these controls.
                maintenanceCheckBox.setBounds(-1000, -1000, 0, 0);
                marketSettingsButton.setBounds(-1000, -1000, 0, 0);
            }

            int btnW = (width - spacing) / 2;
            int btnY = hasSelection
                    ? marketSettingsButton.getBottom() + spacing
                    : currentItemView.getBottom() + spacing;
            endMaintenanceAllMarketsButton.setBounds(padding, btnY, btnW, elementHeight);
            maintenanceAllMarketsButton.setBounds(endMaintenanceAllMarketsButton.getRight() + spacing, btnY, btnW, elementHeight);
        }
        /**
         * SM-465: shows an index as the selection. Delete retires it, the checkbox is its own maintenance switch and
         * Market Settings opens its settings screen.
         *
         * @param info the index, or null for no selection
         */
        public void setCurrentIndex(@Nullable IndexTrading.Info info) {
            if (info == null) { setCurrentMarket(null); return; }
            currentIndex = info;
            selectedMarketLabel.setText(IndexClient.tr("overview.selected_index", info.def().name));
            currentItemView.setItemStack(IndexIcons.namedStackFor(info.def()));
            setMaintenanceCheckBoxChecked(info.def().maintenance);
            hasSelection = true;
            setBounds(getLeft(), getTop(), getWidth(), getHeight());
        }

        public void setCurrentMarket(ItemID marketID) {
            currentIndex = null;
            selectedMarketLabel.setText(Texts.SELECTED_MARKET_TITLE.getString());
            if(marketID == null) {
                currentItemView.setItemStack(ItemStack.EMPTY);
                hasSelection = false;
                // Re-layout so maintenanceCheckBox / marketSettingsButton hide.
                setBounds(getLeft(), getTop(), getWidth(), getHeight());
                return;
            }
            // Dangling or wrong item: show a placeholder instead of a blank slot (or another item),
            // so the admin can see what is selected and delete it.
            ItemStack stack = marketStack(marketID);
            currentItemView.setItemStack(stack);
            hasSelection = true;
            setBounds(getLeft(), getTop(), getWidth(), getHeight());
        }
        /** Updates the "Maintenance mode" checkbox without firing its change callback. */
        public void setMaintenanceCheckBoxChecked(boolean maintenance) {
            loadingCheckBox = true;
            maintenanceCheckBox.setChecked(maintenance);
            loadingCheckBox = false;
        }

        private void onRemoveTradingPairButtonClicked()
        {
            if (currentIndex != null) {
                setScreen(new IndexDeleteDialog(parentScreen, currentIndex, parentScreen::onIndexRetired));
                return;
            }
            // Delete by the screen's selected ItemID instead of the selected ClientMarket:
            // broken markets (unresolvable item stack) never get a ClientMarket instance
            // on the client, but the server can still delete them by their ItemID.
            ItemID marketID = parentScreen.getSelectedMarketID();
            if (marketID == null) return;
            // SM-465 (I13): a market that is a leg of indices gets the warning that lists them
            IndexClient.onMain(IndexClient.list(marketID), contained -> {
                if (contained != null && !contained.isEmpty())
                    setScreen(new MarketDeleteWarningDialog(parentScreen, marketID, contained, () -> setScreen(new ManagementScreen())));
                else setScreen(new ConfirmDeletePopup(parentScreen, marketID));
            });
        }
        private void onMarketSettingsButtonClicked()
        {
            if (currentIndex != null) {
                setScreen(new IndexSettingsScreen(parentScreen, currentIndex.def().id));
                return;
            }
            ClientMarket currentMarket = getSelectedMarket();
            if(currentMarket == null)
                return;

            MarketManagementScreen managementScreen = new MarketManagementScreen(parentScreen, currentMarket.getItemID());
            setScreen(managementScreen);
        }
        private void onMaintenanceCheckBoxChanged(Boolean maintenance)
        {
            if (loadingCheckBox) return;
            if (currentIndex != null) {
                IndexClient.onMain(IndexClient.admin(IndexClient.flag(IndexAdminRequest.Kind.SET_MAINTENANCE, currentIndex.def().id, maintenance)),
                        out -> overviewTab.refreshIndexList());
                return;
            }
            ClientMarket currentMarket = getSelectedMarket();
            if (currentMarket == null) return;
            // whenComplete: also after a failed request (no answer; it may have been applied) the tiles
            // re-read the real state from the server. Nothing is undone or resent.
            currentMarket.setMaintenanceAsync(maintenance).whenComplete((success, error) -> {
                if (error != null || Boolean.TRUE.equals(success)) {
                    Minecraft.getInstance().execute(() -> overviewTab.refreshMarketStates());
                } else {
                    // refused (trading currency, or SM-256: the item is missing): the box goes back
                    Minecraft.getInstance().execute(() -> setMaintenanceCheckBoxChecked(!maintenance));
                }
            });
        }
        /** Enables or disables maintenance mode on every market, then refreshes the checkbox and tile overlays. */
        private void setAllMarketsMaintenance(boolean maintenance) {
            // SM-465 (I11): the indices have their own maintenance switch; "all" covers them too
            for (IndexTrading.Info i : overviewTab.indices())
                IndexClient.admin(IndexClient.flag(IndexAdminRequest.Kind.SET_MAINTENANCE, i.def().id, maintenance))
                        .whenComplete((o, e) -> Minecraft.getInstance().execute(overviewTab::refreshIndexList));
            List<ItemID> markets = getAvailableMarkets();
            int total = markets.size();
            final int[] completed = {0};
            for (ItemID marketID : markets) {
                ClientMarket market = getMarket(marketID);
                if (market == null) { completed[0]++; continue; }
                // whenComplete: a failed request still counts as done, so the final refresh runs
                market.setMaintenanceAsync(maintenance).whenComplete((success, error) -> {
                    completed[0]++;
                    if (completed[0] >= total) {
                        Minecraft.getInstance().execute(() -> {
                            setMaintenanceCheckBoxChecked(maintenance);
                            overviewTab.refreshMarketStates();
                        });
                    }
                });
            }
        }
        private void onEndMaintenanceAllMarkets() {
            setAllMarketsMaintenance(false);
        }
        private void onMaintenanceAllMarkets() {
            setAllMarketsMaintenance(true);
        }
    }

    /**
     * Widget that shows a summary of the plugin system and provides
     * a button to open the plugin management screen.
     *
     * <pre>
     * +---------------------------+
     * |       Plugins             |  (title label, centered)
     * |   2 / 3 enabled           |  (status label, live-updated)
     * |  [ Manage Plugins ]       |  (button, opens PluginManagementScreen)
     * +---------------------------+
     * </pre>
     */
    public final class PluginOverviewWidget extends StockMarketGuiElement {
        private final Label titleLabel;
        private final Label statusLabel;
        private final Button managePluginsButton;
        private final ManagementScreen parentScreen;

        public PluginOverviewWidget(ManagementScreen parent) {
            super();
            this.setEnableBackground(false);
            parentScreen = parent;

            titleLabel = new Label(Texts.PLUGINS_TITLE.getString());
            titleLabel.setAlignment(Label.Alignment.CENTER);

            statusLabel = new Label("");
            statusLabel.setAlignment(Label.Alignment.CENTER);

            managePluginsButton = new Button(Texts.PLUGINS_MANAGE.getString(), this::onManagePluginsButtonClicked);
            PluginGuiElement.setSettingTooltip(Texts.PLUGINS_MANAGE_TOOLTIP, managePluginsButton);
            PluginGuiElement.setSettingTooltip(Texts.PLUGINS_ENABLED_TOOLTIP, statusLabel);

            this.addChild(titleLabel);
            this.addChild(statusLabel);
            this.addChild(managePluginsButton);

            this.setHeight(3 * (defaultElementHeight + spacing));
        }

        @Override
        protected void render() {
            int enabled = getPluginManager().getEnabledPluginCount();
            int total = getPluginManager().getPluginCount();
            statusLabel.setText(enabled + " / " + total + " " + Texts.PLUGINS_ENABLED.getString());
        }

        @Override
        protected void layoutChanged() {
            int width = getWidth() - 2 * padding;

            titleLabel.setBounds(padding, padding, width, defaultElementHeight - spacing);
            statusLabel.setBounds(padding, titleLabel.getBottom() + spacing, width, defaultElementHeight);
            managePluginsButton.setBounds(padding, statusLabel.getBottom() + spacing, width, defaultElementHeight);
        }

        private void onManagePluginsButtonClicked() {
            PluginManagementScreen pluginScreen = new PluginManagementScreen(parentScreen);
            setScreen(pluginScreen);
        }
    }

    // ---- Overview tab ----

    /**
     * Container element for the "Overview" tab content.
     * Holds the candlestick chart, the search field, three icon lists (items over the full width, company shares and
     * indices side by side below, SM-465) and the settings/widget list view (current market manager + plugin overview).
     */
    public final class OverviewTab extends StockMarketGuiElement {
        private final CandlestickChart candlestickChart;
        private final Label searchLabel;
        private final TextBox searchField;
        private final ListView marketGridView;
        private final LayoutGrid marketGridLayout;
        private final ListView shareGridView;
        private final LayoutGrid shareGridLayout;
        private final ListView indexGridView;
        private final LayoutGrid indexGridLayout;
        private final Label itemsTitle = new Label("");
        private final Label sharesTitle = new Label("");
        private final Label indicesTitle = new Label("");
        private final List<MarketItemView> allMarketItems = new ArrayList<>();
        private final List<IndexItemView> allIndexItems = new ArrayList<>();
        private List<IndexTrading.Info> indexInfos = List.of();
        private final ListView listView;
        private final CurrentMarketManagerWidget currentMarketManagerWidget;
        private final PluginOverviewWidget pluginOverviewWidget;

        public OverviewTab(ManagementScreen parent) {
            super();
            setEnableBackground(false);

            candlestickChart = new CandlestickChart();

            searchLabel = new Label(Component.translatable("gui.stockmarket.create_market_tab.search").getString());
            searchLabel.setAlignment(Label.Alignment.RIGHT);

            searchField = new TextBox();
            searchField.setOnTextChanged(text -> applySearchFilter());
            IndexClient.tip(searchField, "overview.search.tooltip");

            marketGridView = newGridView();
            marketGridLayout = gridLayout(marketGridView);
            shareGridView = newGridView();
            shareGridLayout = gridLayout(shareGridView);
            indexGridView = newGridView();
            indexGridLayout = gridLayout(indexGridView);
            IndexClient.tip(itemsTitle, "overview.items.tooltip");
            IndexClient.tip(sharesTitle, "overview.shares.tooltip");
            IndexClient.tip(indicesTitle, "overview.indices.tooltip");

            listView = new VerticalListView();
            LayoutVertical layout = new LayoutVertical();
            layout.stretchX = true;
            layout.stretchY = false;
            listView.setLayout(layout);

            currentMarketManagerWidget = new CurrentMarketManagerWidget(parent);
            listView.addChild(currentMarketManagerWidget);

            pluginOverviewWidget = new PluginOverviewWidget(parent);
            listView.addChild(pluginOverviewWidget);

            // News button: opens the newspaper screen (T-074) — available to
            // everyone, the news feed is not admin-gated.
            Button newsButton = new Button(Texts.NEWS.getString(),
                    () -> setScreen(new NewsScreen(parent)));
            newsButton.setHeight(elementHeight);
            newsButton.setHoverTooltipSupplier(Texts.NEWS_TOOLTIP::getString);
            newsButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
            newsButton.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
            listView.addChild(newsButton);

            // SM-450: market statistics (open interest, flow, bank result over time), for those who may open the
            // investment admin screens: the same gate as the mod settings (master, operator level 2); the server
            // also requires the admin flag.
            if (ModSettingsScreen.canOpen()) {
                Button statsButton = new Button(Component.translatable("gui.stockmarket.investment.stats.open").getString(),
                        () -> InvestmentMarketStatsScreen.open(parent));
                statsButton.setHeight(elementHeight);
                statsButton.setHoverTooltipSupplier(() -> Component.translatable("gui.stockmarket.investment.tip.stats_open").getString());
                statsButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
                statsButton.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
                listView.addChild(statsButton);
            }

            // Button that opens the Mod Settings screen (edits the server's
            // settings.json in-game). Shown only if ModSettingsScreen.canOpen():
            // master server (synced at join via PlayerJoinSyncPacket/ClientSettings)
            // and operator level 2; the admin flag is implied by being on this screen.
            // The server enforces op level 2 + admin flag + master in ModSettingsRequest.
            if (ModSettingsScreen.canOpen()) {
                Button modSettingsButton = new Button(Texts.MOD_SETTINGS.getString(),
                        () -> ModSettingsScreen.open(parent));
                modSettingsButton.setHeight(elementHeight);
                modSettingsButton.setHoverTooltipSupplier(Texts.MOD_SETTINGS_TOOLTIP::getString);
                modSettingsButton.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
                modSettingsButton.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
                listView.addChild(modSettingsButton);
            }

            addChild(candlestickChart);
            addChild(searchLabel);
            addChild(searchField);
            addChild(itemsTitle);
            addChild(sharesTitle);
            addChild(indicesTitle);
            addChild(marketGridView);
            addChild(shareGridView);
            addChild(indexGridView);
            addChild(listView);

            loadMarketGrid();
            loadIndexList();
            getPluginManager().requestPluginList();
        }

        private ListView newGridView() {
            return new VerticalListView();
        }

        /** Gives a list the icon grid layout of the market list and returns it (the column count is set on layout). */
        private LayoutGrid gridLayout(ListView view) {
            LayoutGrid grid = new LayoutGrid(0, 0, false, false, 0, 1, Alignment.TOP);
            view.setLayout(grid);
            return grid;
        }

        private void loadMarketGrid() {
            getMarketManager().requestMarkets().thenAccept(markets -> {
                Minecraft.getInstance().execute(() -> {
                    // SM-362: clear here, not before the request. Several refreshes can be in
                    // flight at once (one per ADDED broadcast plus CreateMarketTab's callback);
                    // clearing up front let every answer append a full copy of the list.
                    allMarketItems.clear();
                    List<ItemID> sorted = new ArrayList<>(markets);
                    sorted.sort(MARKET_TYPE_COMPARATOR);
                    for (ItemID id : sorted) {
                        // T-237: a slave hides markets for items it cannot resolve (an item only
                        // the master has); the placeholder below is for the master only
                        if (!StockMarketGuiElement.isMarketVisible(id))
                            continue;
                        ItemStack stack = marketStack(id);
                        allMarketItems.add(new MarketItemView(stack, id));
                    }
                    applySearchFilter(); // rebuilds the grids from allMarketItems
                    refreshMarketStates();
                });
            });
        }

        /**
         * SM-465: loads the indices and rebuilds the index list; keeps the selection when the index still exists.
         */
        private void loadIndexList() {
            IndexClient.onMain(IndexClient.list(ItemID.INVALID_ID), list -> {
                if (list == null) return;
                indexInfos = list;
                allIndexItems.clear();
                for (IndexTrading.Info info : list) allIndexItems.add(new IndexItemView(info));
                applySearchFilter();
                if (selectedIndexId >= 0) {
                    IndexTrading.Info selected = null;
                    for (IndexTrading.Info i : list) if (i.def().id == selectedIndexId) selected = i;
                    if (selected == null) onIndexSelected(null);
                    else currentMarketManagerWidget.setCurrentIndex(selected);
                }
            });
        }

        /** @return the indices as last loaded */
        List<IndexTrading.Info> indices() { return indexInfos; }

        /** SM-465: reloads the index list (after a switch, creation or retire). */
        public void refreshIndexList() { loadIndexList(); }

        /**
         * Filters the three lists based on the search field text (one search for all three).
         * Matches against the item display name first, then falls back to the full
         * tooltip text (includes enchantment names, potion effects, etc.); an index matches by its name.
         */
        private void applySearchFilter() {
            String filter = searchField.getText().toLowerCase();
            marketGridView.removeChilds();
            shareGridView.removeChilds();
            indexGridView.removeChilds();
            int items = 0, shares = 0;
            for (MarketItemView view : allMarketItems) {
                if (filter.isEmpty()
                        || view.itemName.toLowerCase().contains(filter)
                        || ClientPlayerUtilities.getItemDisplayText(view.getItemStack()).toLowerCase().contains(filter)) {
                    if (view.share) { shareGridView.addChild(view); shares++; }
                    else { marketGridView.addChild(view); items++; }
                }
            }
            int indexCount = 0;
            for (IndexItemView view : allIndexItems) {
                if (filter.isEmpty() || view.info.def().name.toLowerCase().contains(filter)) { indexGridView.addChild(view); indexCount++; }
            }
            itemsTitle.setText(IndexClient.tr("overview.items", items));
            sharesTitle.setText(IndexClient.tr("overview.shares", shares));
            indicesTitle.setText(IndexClient.tr("overview.indices", indexCount));
        }

        public void refreshMarketList() {
            loadMarketGrid();
            loadIndexList(); // a removed market retires its indices
        }

        /**
         * SM-310: sets the maintenance marker of one market's grid icon.
         *
         * @param marketID    the market; null or not in the grid: nothing happens
         * @param maintenance true if the market is under maintenance
         */
        void setMarketMaintenance(@Nullable ItemID marketID, boolean maintenance) {
            for (MarketItemView view : allMarketItems)
                if (view.marketID.equals(marketID))
                    view.setMaintenance(maintenance);
            loadIndexList(); // an index closes with any leg
        }

        public void refreshMarketStates() {
            for (MarketItemView view : allMarketItems) {
                ClientMarket market = getMarket(view.marketID);
                if (market != null) {
                    market.isUnderMaintenanceAsync().thenAccept(maintenance ->
                        Minecraft.getInstance().execute(() -> view.setMaintenance(maintenance))
                    );
                }
            }
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            int w = getWidth() - 2 * padding;
            int h = getHeight() - 2 * padding;

            // Right panel width: 3/10 of the width so the side-by-side "Maintenance all" buttons fit their labels.
            int rightWidth = w * 3 / 10;
            int leftWidth = w - rightWidth - spacing;

            // SM-465 (frame 1): chart on top, one search row, the items list over the full width, then company
            // shares and indices side by side. Each list has a one-line title.
            int rest = h - h * 40 / 100 - elementHeight - 4 * spacing;
            int listH = rest / 2;
            candlestickChart.setBounds(padding, padding, leftWidth, h * 40 / 100);

            int searchY = candlestickChart.getBottom() + spacing;
            int searchLabelW = w / 8;
            searchLabel.setBounds(padding, searchY, searchLabelW, elementHeight);
            searchField.setBounds(searchLabel.getRight() + spacing, searchY, leftWidth - searchLabelW - spacing, elementHeight);

            int titleH = elementHeight - 4;
            int itemsY = searchField.getBottom() + spacing;
            itemsTitle.setBounds(padding, itemsY, leftWidth, titleH);
            marketGridView.setBounds(padding, itemsTitle.getBottom(), leftWidth, listH - titleH);
            int lowY = marketGridView.getBottom() + spacing;
            int halfW = (leftWidth - spacing) / 2;
            sharesTitle.setBounds(padding, lowY, halfW, titleH);
            shareGridView.setBounds(padding, sharesTitle.getBottom(), halfW, h - (lowY - padding) - titleH);
            indicesTitle.setBounds(padding + halfW + spacing, lowY, halfW, titleH);
            indexGridView.setBounds(padding + halfW + spacing, indicesTitle.getBottom(), halfW, h - (lowY - padding) - titleH);

            marketGridLayout.columns = Math.max(1, marketGridView.getContainerWidth() / ItemView.DEFAULT_WIDTH);
            shareGridLayout.columns = Math.max(1, shareGridView.getContainerWidth() / ItemView.DEFAULT_WIDTH);
            indexGridLayout.columns = Math.max(1, indexGridView.getContainerWidth() / ItemView.DEFAULT_WIDTH);

            listView.setBounds(candlestickChart.getRight() + spacing, padding, rightWidth, h);
        }

        public CurrentMarketManagerWidget getCurrentMarketManagerWidget() {
            return currentMarketManagerWidget;
        }

        public CandlestickChart getCandlestickChart() {
            return candlestickChart;
        }

        /**
         * Item icon in the market grid with a green/red overlay indicating running/under-maintenance state.
         */
        private class MarketItemView extends ItemView {
            private final ItemID marketID;
            private final String itemName;
            /** SM-465: a company share (shown in the shares list, not in the items list). */
            private final boolean share;
            private boolean maintenance = false;

            MarketItemView(ItemStack stack, ItemID marketID) {
                super(stack);
                this.marketID = marketID;
                this.itemName = stack.getHoverName().getString();
                this.share = ShareVisualHelpers.isCompanyShare(marketID);
            }

            void setMaintenance(boolean maintenance) {
                this.maintenance = maintenance;
            }

            @Override
            public void renderBackground() {
                super.renderBackground();
                int overlayColor = maintenance ? 0x40FF0000 : 0x3000FF00;
                drawRect(0, 0, getWidth(), getHeight(), overlayColor);
                if (selectedIndexId < 0 && marketID.equals(selectedMarketID))
                    drawFrame(0, 0, getWidth(), getHeight(), 0xFFFFFFFF, 1);
                if (isMouseOver()) {
                    drawRect(0, 0, getWidth(), getHeight(), 0x40FFFFFF);
                }
            }

            @Override
            protected boolean mouseClickedOverElement(int button) {
                if (button == net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT) {
                    // Select strictly by the market's ItemID. Never round-trip through the
                    // ItemStack: a stack whose components drifted away from the registry
                    // template would re-register as a *new* ItemID and select nothing.
                    onMarketSelected(marketID);
                    return true;
                }
                return false;
            }
        }

        /**
         * SM-465: an index icon in the index list. Green tint = open, red = in maintenance (own or a leg's), grey =
         * closed (a leg is outside its trading hours). The tooltip is the index name and its legs.
         */
        private class IndexItemView extends ItemView {
            private final IndexTrading.Info info;

            IndexItemView(IndexTrading.Info info) {
                super(IndexIcons.namedStackFor(info.def()));
                this.info = info;
            }

            @Override
            public void renderBackground() {
                super.renderBackground();
                int overlayColor = switch (info.state()) {
                    case MAINTENANCE -> 0x40FF0000;
                    case CLOSED -> 0x40808080;
                    default -> 0x3000FF00;
                };
                drawRect(0, 0, getWidth(), getHeight(), overlayColor);
                if (info.def().id == selectedIndexId)
                    drawFrame(0, 0, getWidth(), getHeight(), 0xFFFFFFFF, 1);
                if (isMouseOver()) {
                    drawRect(0, 0, getWidth(), getHeight(), 0x40FFFFFF);
                }
            }

            @Override
            protected boolean mouseClickedOverElement(int button) {
                if (button == net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT) {
                    onIndexSelected(info);
                    return true;
                }
                return false;
            }
        }
    }

    // ---- ManagementScreen fields ----

    private final TabElement tabElement;
    private final OverviewTab overviewTab;
    private final CreateMarketTab createMarketTab;
    private final CreateIndexTab createIndexTab;
    private final PresetEditorTab presetEditorTab;
    // T-125: the T-123 in-screen banner label has been removed. Untrusted
    // slaves never reach this screen (openScreen()/openGUI() send a chat
    // message and return early), so the banner would be unreachable UI.

    /**
     * The ItemID of the market currently selected in the overview tab.
     * Tracked separately from {@link StockMarketGuiElement#getSelectedMarket()} because
     * broken markets (whose item can no longer be resolved) have no ClientMarket
     * instance, yet must still be selectable so they can be removed.
     */
    private @Nullable ItemID selectedMarketID = null;
    /** SM-465: the index selected in the overview tab, or -1 (a market and an index are never selected together). */
    private int selectedIndexId = -1;
    /** SM-470: the chart's data source while an index is selected (its leg subscriptions end with it). */
    private @Nullable net.kroia.stockmarket.screen.investment.IndexPriceProvider indexChart;

    private void hideIndexChart()
    {
        net.kroia.stockmarket.screen.index.IndexChart.hide(overviewTab.getCandlestickChart(), null, indexChart);
        indexChart = null;
    }

    /**
     * @return the ItemID of the market currently selected in the overview tab,
     *         or {@code null} if none is selected
     */
    public @Nullable ItemID getSelectedMarketID() {
        return selectedMarketID;
    }

    public ManagementScreen() {
        super(Texts.TITLE);

        tabElement = new TabElement();

        // Overview tab -- wraps existing chart/selector/widgets
        overviewTab = new OverviewTab(this);
        tabElement.addTab(TAB_OVERVIEW, overviewTab);

        // Create Markets tab -- category-based preset browser
        createMarketTab = new CreateMarketTab(this);
        createMarketTab.setOnMarketsChanged(overviewTab::refreshMarketList);
        tabElement.addTab(TAB_CREATE_MARKETS, createMarketTab);

        // Create Index tab (SM-465) -- templates, leg editor and live composition
        createIndexTab = new CreateIndexTab(this);
        createIndexTab.setOnIndicesChanged(overviewTab::refreshIndexList);
        createIndexTab.setOnPresetsChanged(createMarketTab::loadCategoriesFromServer); // SM-504
        tabElement.addTab(TAB_CREATE_INDEX, createIndexTab);

        // Presets tab -- edit preset prices and abundance values
        presetEditorTab = new PresetEditorTab();
        // SM-504: a saved preset shows up in the Create Markets and Create Index tabs without reopening the screen
        presetEditorTab.setOnPresetsChanged(() -> { createMarketTab.loadCategoriesFromServer(); createIndexTab.reloadMarketPresets(); });
        tabElement.addTab(TAB_PRESETS, presetEditorTab);

        // T-125: the T-123 red info banner has been removed. See the
        // openScreen() entry guard: untrusted slaves never reach construction.

        addElement(tabElement);
    }

    /**
     * Opens the Management screen. On an untrusted slave the screen is NOT
     * opened at all (T-125 user request: "don't allow the opening of that
     * screen when on an untrusted server"). Instead a chat message points the
     * player at {@code /banksystem trust <slaveID>}.
     * <p>
     * The other T-123 screens (TradeScreen, PluginManagementScreen,
     * CreateMarketScreen, PresetEditorTab, CreateMarketTab) keep their
     * per-element disable + banner — only Management uses the "block entirely"
     * pattern.
     */
    public static void openScreen()
    {
        if (StockMarketGuiElement.isUntrustedSlave()) {
            // Chat notice via the local player. Same idiom as the other
            // "action unavailable" chat notices in the mod (no toast API in
            // ModUtilities for this).
            net.minecraft.client.player.LocalPlayer player = Minecraft.getInstance().player;
            if (player != null) {
                net.kroia.modutilities.PlayerCompat.sendMessage(player,
                        Component.translatable("gui.stockmarket.untrusted_slave.management_blocked"),
                        false);
            }
            return;
        }
        ManagementScreen screen = new ManagementScreen();
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(screen);
    }

    @Override
    public void onClose()
    {
        ClientMarket currentMarket = StockMarketGuiElement.getSelectedMarket();
        if(currentMarket != null)
        {
            currentMarket.unsubscribeFromMarketPriceUpdate();
            StockMarketGuiElement.selectMarket(null);
        }
        selectedMarketID = null;
        hideIndexChart();
        selectedIndexId = -1;
        createIndexTab.release();
        super.onClose();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = StockMarketGuiElement.padding;
        int w = getWidth() - 2 * p;
        int h = getHeight() - 2 * p;

        // T-125: banner reserve removed alongside the banner Label itself.
        // TabElement fills the full available area.
        tabElement.setBounds(p, p, w, h);
    }

    /**
     * Called when a market item is selected in the overview tab's market selector.
     * <p>
     * Selection is done strictly by the market's {@link ItemID}. The ItemStack is
     * intentionally never re-registered via
     * {@code ItemID.getOrRegisterFromItemStackClientSide}: for items with volatile
     * data components (e.g. TerraFirmaCraft food decay) the displayed stack may no
     * longer component-match the registry template, so a stack round-trip would
     * mint a different ItemID and the market would become unselectable.
     *
     * @param itemID the ItemID key of the clicked market
     */
    private void onMarketSelected(ItemID itemID)
    {
        hideIndexChart();
        selectedIndexId = -1;
        ClientMarket currentMarket = StockMarketGuiElement.getSelectedMarket();
        if(currentMarket != null)
        {
            currentMarket.unsubscribeFromMarketPriceUpdate();
            StockMarketGuiElement.selectMarket(null);
            overviewTab.getCurrentMarketManagerWidget().setCurrentMarket(null);
        }
        selectedMarketID = itemID;
        ClientMarket market = getMarket(itemID);
        if(market != null) {
            market.subscribeToMarketPriceUpdate();
            StockMarketGuiElement.selectMarket(itemID);
            overviewTab.getCandlestickChart().setMarket(market);
            overviewTab.getCurrentMarketManagerWidget().setCurrentMarket(itemID);
            market.isUnderMaintenanceAsync().thenAccept(maintenance ->
                Minecraft.getInstance().execute(() ->
                    overviewTab.getCurrentMarketManagerWidget().setMaintenanceCheckBoxChecked(maintenance)
                )
            );
        }
        else {
            // Broken market: no ClientMarket exists because the item can't be resolved.
            // Still display it as the selected market so the Remove button can delete it.
            overviewTab.getCurrentMarketManagerWidget().setCurrentMarket(itemID);
        }
    }

    /**
     * SM-465: an index was clicked in the index list (or the selection ends with null). Deselects the market (and its
     * price stream), shows the index in the management widget and clears the chart (the index chart is built by the
     * investment trade view, not here).
     *
     * @param info the index, or null for no selection
     */
    private void onIndexSelected(@Nullable IndexTrading.Info info)
    {
        ClientMarket currentMarket = StockMarketGuiElement.getSelectedMarket();
        if (currentMarket != null) {
            currentMarket.unsubscribeFromMarketPriceUpdate();
            StockMarketGuiElement.selectMarket(null);
        }
        selectedMarketID = null;
        hideIndexChart();
        overviewTab.getCandlestickChart().setMarket(null);
        selectedIndexId = info == null ? -1 : info.def().id;
        if (info != null)
            indexChart = net.kroia.stockmarket.screen.index.IndexChart.show(overviewTab.getCandlestickChart(), null, info.def());
        overviewTab.getCurrentMarketManagerWidget().setCurrentIndex(info);
    }

    /** SM-465: an index was retired (by this admin); clears the selection and reloads the lists. */
    void onIndexRetired()
    {
        onIndexSelected(null);
        overviewTab.refreshIndexList();
        createIndexTab.reloadIndexNames(); // SM-506: the retired index's name is free again; the tab kept the old name list
    }

    /**
     * {@inheritDoc}
     * Server broadcast: a market was deleted (possibly by another admin or via the
     * {@code /stockmarket <market> remove} command). Deselects the market if it was
     * the current selection and reloads the market grid from the server.
     */
    @Override
    public void onMarketRemoved(ItemID marketID) {
        if (marketID.equals(selectedMarketID)) {
            // The ClientMarket (and its price stream) is already gone — only clear
            // the screen-side selection state.
            selectedMarketID = null;
            StockMarketGuiElement.selectMarket(null);
            overviewTab.getCurrentMarketManagerWidget().setCurrentMarket(null);
            overviewTab.getCandlestickChart().setMarket(null);
        }
        // Refresh the grid so the deleted market disappears from the selector.
        overviewTab.refreshMarketList();
    }

    /**
     * {@inheritDoc}
     * SM-304: a market was created (possibly by another admin, a slave or BankSystem);
     * reload the market grid so it appears. The selection is kept.
     * SM-310: a market entered or left maintenance (possibly by another admin or BankSystem);
     * update its grid marker and, if it is selected, the maintenance checkbox.
     */
    @Override
    public void onMarketsChanged(MarketChangedPacket.Kind kind, @Nullable ItemID marketID) {
        switch (kind) {
            case ADDED -> overviewTab.refreshMarketList();
            case MAINTENANCE_ON, MAINTENANCE_OFF -> {
                boolean maintenance = kind == MarketChangedPacket.Kind.MAINTENANCE_ON;
                overviewTab.setMarketMaintenance(marketID, maintenance);
                if (marketID != null && marketID.equals(selectedMarketID))
                    overviewTab.getCurrentMarketManagerWidget().setMaintenanceCheckBoxChecked(maintenance);
            }
            default -> {} // OPENED/CLOSED: the grid shows only maintenance
        }
    }

    /**
     * Builds a placeholder ItemStack for a market whose {@link ItemID} can no longer
     * be resolved to an item ("broken" market). This happens when the registered item
     * template dangles or drifts — e.g. items with volatile data components such as
     * TerraFirmaCraft food decay. Instead of rendering an invisible entry (which made
     * such markets unselectable and undeletable in this GUI), the market is shown as
     * a barrier icon with an explanatory name and tooltip so it stays visible and can
     * still be selected and removed.
     *
     * @param marketID the dangling market ItemID
     * @return a barrier stack carrying a translatable "broken market" name and tooltip
     */
    private static ItemStack marketStack(ItemID marketID) {
        // SM-256: a wrong-item market comes back as its barrier placeholder
        ItemStack stack = ClientMarketManager.marketStack(marketID);
        // The ItemID can no longer be resolved to an item: an explicit "broken market" placeholder keeps the
        // market visible, selectable and deletable.
        return stack.isEmpty() ? createBrokenMarketPlaceholder(marketID) : stack;
    }

    private static ItemStack createBrokenMarketPlaceholder(ItemID marketID) {
        ItemStack placeholder = new ItemStack(Items.BARRIER);
        placeholder.set(DataComponents.CUSTOM_NAME,
                Texts.brokenMarketName(marketID.getShort()).copy().withStyle(style -> style.withItalic(false)));
        placeholder.set(DataComponents.LORE, new ItemLore(List.of(
                Texts.BROKEN_MARKET_TOOLTIP_LINE1,
                Texts.BROKEN_MARKET_TOOLTIP_LINE2)));
        return placeholder;
    }

    /**
     * Confirmation popup shown before deleting a market.
     * Displays the market name, a warning message, and Yes/No buttons.
     * On confirm, sends the delete request to the server and returns to a fresh ManagementScreen.
     */
    private static class ConfirmDeletePopup extends StockMarketGuiScreen {
        private final ManagementScreen parentScreen;
        private final ItemID marketID;

        private final Label titleLabel;
        private final Label msgLabel;
        private final Button confirmButton;
        private final Button cancelButton;

        ConfirmDeletePopup(ManagementScreen parent, ItemID marketID) {
            super(Texts.ASK_TITLE, parent);
            this.parentScreen = parent;
            this.marketID = marketID;

            titleLabel = new Label(Texts.ASK_TITLE.getString());
            titleLabel.setAlignment(Label.Alignment.CENTER);

            msgLabel = new Label(Texts.ASK_MSG.getString());
            msgLabel.setAlignment(Label.Alignment.CENTER);

            confirmButton = new Button(CommonComponents.GUI_YES.getString(), this::onConfirm);
            confirmButton.setBackgroundColor(0xFFe8711c);
            confirmButton.setHoverColor(0xFFe04c12);
            confirmButton.setPressedColor(0xFFe04c12);

            cancelButton = new Button(CommonComponents.GUI_NO.getString(), this::onCancel);

            addElement(titleLabel);
            addElement(msgLabel);
            addElement(confirmButton);
            addElement(cancelButton);
        }

        @Override
        protected void updateLayout(Gui gui) {
            int p = StockMarketGuiElement.padding;
            int s = StockMarketGuiElement.spacing;
            int eh = StockMarketGuiElement.defaultElementHeight;

            int panelW = (int)(getWidth() * 0.4);
            int panelH = 4 * eh + 5 * s;
            int panelX = (getWidth() - panelW) / 2;
            int panelY = (getHeight() - panelH) / 2;

            titleLabel.setBounds(panelX, panelY, panelW, eh);
            msgLabel.setBounds(panelX, titleLabel.getBottom() + s, panelW, eh * 2);

            int btnW = (panelW - s) / 2;
            int btnY = msgLabel.getBottom() + s;
            confirmButton.setBounds(panelX, btnY, btnW, eh);
            cancelButton.setBounds(confirmButton.getRight() + s, btnY, btnW, eh);
        }

        private void onConfirm() {
            getMarketManager().requestDeleteMarket(marketID).thenAccept(success -> {
                Minecraft.getInstance().execute(() -> {
                    if (success) {
                        // Unsubscribe from price updates and deselect
                        ClientMarket market = getMarket(marketID);
                        if (market != null) {
                            market.unsubscribeFromMarketPriceUpdate();
                        }
                        StockMarketGuiElement.selectMarket(null);
                    }
                    // Return to a fresh ManagementScreen so the market list is refreshed
                    setScreen(new ManagementScreen());
                });
            });
        }

        private void onCancel() {
            setScreen(parentScreen);
        }

        /**
         * {@inheritDoc}
         * While this popup is displayed it is the screen receiving market-removed
         * notifications — forward them to the covered ManagementScreen so its
         * selection/grid stay consistent when e.g. another admin deletes a market.
         */
        @Override
        public void onMarketRemoved(ItemID removedMarketID) {
            parentScreen.onMarketRemoved(removedMarketID);
        }

        /** SM-304/SM-310: forwarded to the covered ManagementScreen, like {@link #onMarketRemoved}. */
        @Override
        public void onMarketsChanged(MarketChangedPacket.Kind kind, @Nullable ItemID marketID) {
            parentScreen.onMarketsChanged(kind, marketID);
        }
    }
}
