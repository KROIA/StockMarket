package net.kroia.stockmarket.testing.tests;

import net.kroia.stockmarket.screen.investment.InvestmentIndices;
import net.kroia.stockmarket.networking.request.IndexPresetRequest;
import net.kroia.stockmarket.screen.index.IndexSettingsScreen;
import net.kroia.stockmarket.screen.index.IndexDeleteDialog;
import net.kroia.stockmarket.screen.index.IndexClient;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.stockmarket.screen.MarketManagementScreen;
import net.kroia.stockmarket.screen.custom.DisplayConfigScreen;
import net.kroia.stockmarket.screen.index.ManualMarketDialog;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.banksystem.screen.widgets.BalanceHistoryChart;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.stockmarket.investment.InvestmentAccount;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentStatistics;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.screen.investment.InvestmentOrderPanel;
import net.kroia.stockmarket.screen.ModSettingsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentPortfolioView;
import net.kroia.stockmarket.screen.investment.InvestmentSettingsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentSwitchOffDialog;
import net.kroia.stockmarket.screen.investment.InvestmentPositionPanel;
import net.kroia.stockmarket.screen.TradeScreen;
import net.kroia.stockmarket.screen.investment.InvestmentTab;
import net.kroia.stockmarket.screen.investment.InvestmentTradeView;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.networking.request.NewsAdminRequest;
import net.kroia.stockmarket.pluginsystem.plugins.screen.NewsPluginGuiElement;
import net.kroia.stockmarket.screen.ManagementScreen;
import net.kroia.stockmarket.screen.uiElements.MarketItemButton;
import net.kroia.testkit.gui.Keys;
import net.kroia.testkit.gui.Screenshots;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;

import java.util.List;
import java.util.UUID;

/**
 * SM-440: drives the investment trade view ({@link InvestmentTab}) on the game client with TestKit's
 * {@link Gui}. A {@link net.kroia.testkit.TestSuite.Side#CLIENT} suite, registered on the client only (DevBootstrap).
 * <p>
 * Needs the integrated server (sp): it creates a fixture market with book depth and funds the player's personal
 * investment account directly on the server, and restores the bank balance afterwards. Skips without the
 * ModUtilities GuiLocator, like {@link TradeScreenGuiTestSuite}.
 */
public class InvestmentScreenGuiTestSuite extends TestSuite {

    private static final int OPEN_TICKS = 200, DATA_TICKS = 200, TAB_SHOWN_TICKS = 300; // upper limits: the server can stall for 5 s; the client probes the feature flag at most every 5 s
    /** Fixed wait before looking at the screen, and the first try before the market list is requested again. */
    private static final int SETTLE_TICKS = 40;
    private static final long WAIT_MS = 10_000;
    /** Raw market price of the fixture market. */
    private static final long PRICE = 10_000;
    /** Raw money moved into the main balance. */
    private static final long MAIN = 1_000_000;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.INVESTMENT_GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("trade_view_places_short_market_order", this::test_tradeView);
        // SM-440 review findings
        addTest("trade_view_submit_disabled_after_leverage_drop", () -> tradeView(0, this::test_submitDisabledAfterLeverageDrop));
        addTest("trade_view_max_order_size_info", () -> tradeView(2, this::test_maxOrderSizeInfo));
        addTest("trade_view_margin_call_listed_before_liquidation", () -> tradeView(0, this::test_marginCallFirst));
        addTest("trade_view_panel_buttons_share_right_edge", () -> tradeView(0, this::test_rightEdges));
        // MU-188
        addTest("trade_view_typing_replaces_selection_in_decimal_box", () -> tradeView(0, this::test_typeOverSelection));
        // SM-441: portfolio view, history tables, sorting, statistics
        addTest("portfolio_opens_with_key_widgets", () -> portfolio(false, this::test_portfolioWidgets));
        addTest("portfolio_history_and_fills_after_closed_trade", () -> portfolio(true, this::test_portfolioHistory));
        addTest("portfolio_long_item_name_not_shortened", () -> portfolio(false, this::test_itemNameFits)); // SM-550
        addTest("portfolio_sorting_reorders_rows", () -> portfolio(false, this::test_portfolioSorting));
        addTest("portfolio_statistics_match_server", () -> portfolio(true, this::test_portfolioStatistics));
        // SM-442: investment settings screen and the switch-off warning
        addTest("settings_use_default_on_off_and_save", () -> settingsTest(this::test_settingsUseDefault));
        addTest("settings_name_labels_fit_and_are_right_aligned", () -> settingsTest(this::test_settingsLabels));
        addTest("portfolio_tab_labels_fit_with_three_digit_count", () -> portfolio(false, this::test_tabLabels));
        addTest("mod_settings_investment_button_is_reachable", () -> settingsTest(this::test_modSettingsLayout));
        addTest("switch_off_warning_cancel_keeps_feature_on", () -> settingsTest(c -> test_switchOff(c, false)));
        addTest("switch_off_warning_confirm_pays_out", () -> settingsTest(c -> test_switchOff(c, true)));
        // SM-450: market statistics
        addTest("market_stats_checkboxes_toggle_lines", () -> settingsTest(this::test_statsToggles));
        addTest("market_stats_opens_on_last_selected_market", () -> settingsTest(this::test_statsRemembersMarket));
        addTest("manage_screen_statistics_button_opens_stats", () -> settingsTest(this::test_manageButton));
        // SM-528: texts of the bank result and of the empty index list
        addTest("bank_result_is_shown_as_the_banks_gain", () -> settingsTest(this::test_bankResultShown));
        addTest("index_list_hint_only_without_indices", () -> tradeView(0, this::test_indexListHint));
        // SM-529: a layered index icon is drawn lit from the front
        addTest("index_icon_drawn_at_full_brightness", () -> tradeView(0, this::test_indexIconBrightness));
        // SM-527: management screen paths
        addTest("create_index_manual_market_keeps_item_data", () -> settingsTest(this::test_manualMarketItemData));
        addTest("preset_category_rename_delete_shows_in_create_markets", () -> settingsTest(this::test_categoryChangesShown));
        // SM-530: the news filter box
        // SM-550..552: admin screens
        addTest("market_settings_maintenance_applies_at_once_and_save_keeps_it", () -> settingsTest(this::test_maintenanceAtOnce));
        addTest("preset_autosubscribe_box_is_inverse_of_stored_flag", () -> settingsTest(this::test_presetAutosubscribeBox));
        addTest("create_markets_shows_autosubscribe_inverted", () -> settingsTest(this::test_createMarketsAutosubscribe));
        addTest("manual_market_autosubscribe_box_is_inverse_of_stored_flag", () -> settingsTest(this::test_manualAutosubscribeBox));
        addTest("display_setup_save_needs_a_market", () -> settingsTest(this::test_displaySave));
        addTest("news_filter_finds_displayed_name_and_enchantment", () -> settingsTest(this::test_newsFilter));
        addTest("market_settings_close_asks_only_with_unsaved_changes", () -> settingsTest(this::test_unsavedMarketSettings));
        addTest("preset_editor_tab_change_asks_only_with_unsaved_edits", () -> settingsTest(this::test_unsavedPresets));
        addTest("maintenance_of_all_markets_asks_first", () -> settingsTest(this::test_maintenanceAllAsks));
        addTest("news_clear_asks_first", () -> settingsTest(this::test_clearNewsAsks));
        addTest("display_setup_close_asks_only_after_a_change", () -> settingsTest(this::test_unsavedDisplaySetup));
        addTest("market_settings_reset_button_keeps_typed_values", () -> settingsTest(this::test_resetKeepsEdits));
        addTest("index_settings_save_on_close_leaves_no_subscription", () -> settingsTest(this::test_indexSaveOnClose));
        addTest("index_template_delete_keeps_edits_unselected", () -> settingsTest(this::test_templateDeleteWithEdits));
        addTest("display_setup_refused_save_stays_open", () -> settingsTest(this::test_displayRefusedSave));
        addTest("display_setup_late_save_keeps_newer_choice", () -> settingsTest(this::test_displayLateSave));
        addTest("index_switch_keeps_typed_name", () -> settingsTest(this::test_indexSwitchKeepsName));
        addTest("index_delete_waits_for_the_confirm", () -> settingsTest(this::test_indexDeleteAsks));
        addTest("index_template_replace_and_delete_ask", () -> settingsTest(this::test_templateAsks));
    }

    /** Everything the test sets up on the integrated server, and what it restores. */
    private static final class Setup {
        TestFixture fixture;
        ItemID market;
        int account;
        long bankBefore;
        Boolean enabledBefore;
    }

    /**
     * Opens the view on a fixture market with the player's funded account: the chart, market list, order and
     * position panels are there; Isolated with an amount and no isolated balance highlights Add and greys Submit;
     * after switching to Cross, Short + 1 + Submit opens a short position on the server, and the margin mode is then
     * fixed in the panel.
     */
    private TestResult test_tradeView() {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to fund the investment account");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Setup setup;
        try {
            setup = await(server.submit(() -> setUp(self)), WAIT_MS);
        } catch (RuntimeException e) {
            return fail("server setup failed: " + e.getMessage());
        }
        try {
            ItemID id = setup.market;
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, SETTLE_TICKS)) {
                Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
                if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, OPEN_TICKS))
                    return fail("fixture market " + id + " never reached the client");
            }
            InvestmentTab screen = openInvestmentsTab(id, false);
            if (screen == null) return fail("investments tab did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator");
            InvestmentTradeView view = screen.getView();
            if (!Gui.waitUntil(() -> view.getSnapshot() != null && id.equals(view.getShownMarket()), OPEN_TICKS))
                return fail("no snapshot or market: account " + view.getAccountNr() + ", market " + view.getShownMarket());
            if (view.getAccountNr() != setup.account)
                return fail("view shows account " + view.getAccountNr() + ", personal account is " + setup.account);
            if (!Gui.waitUntil(() -> view.getSnapshot().mainBalance() == MAIN, DATA_TICKS))
                return fail("main balance " + view.getSnapshot().mainBalance() + ", expected " + MAIN);

            InvestmentOrderPanel panel = view.getOrderPanel();
            for (GuiElement e : List.of(view.getChart(), view.getMarketList(), panel, view.getPositionPanel(),
                    panel.getLongButton(), panel.getShortButton(), panel.getSubmitButton(), panel.getAddButton()))
                if (node(e) == null) return fail("widget not shown: " + e.getClass().getSimpleName());
            if (panel.getLeverageButtons().isEmpty()) return fail("no leverage buttons");

            // isolated, 1 item, no isolated balance: Add is highlighted and Submit greyed
            String problem = click(panel.getMarginButtons()[0]);
            if (problem == null) problem = click(panel.getShortButton());
            if (problem == null) problem = clickText("+1");
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> panel.isAddHighlighted() && !panel.getSubmitButton().isInteractive(), DATA_TICKS))
                return fail("isolated without balance: Add highlighted " + panel.isAddHighlighted()
                        + ", submit interactive " + panel.getSubmitButton().isInteractive());

            // cross: the main balance covers it, the short goes through
            problem = click(panel.getMarginButtons()[1]);
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> panel.getSubmitButton().isInteractive(), DATA_TICKS))
                return fail("cross with a funded main balance: submit stays greyed (hint '" + panel.getHint().getText() + "')");
            problem = click(panel.getSubmitButton());
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> view.getLastResult() != null, OPEN_TICKS)) return fail("no answer to the order");
            if (view.getLastResult() != Result.SUCCESS) return fail("order refused: " + view.getLastResult());

            long size = await(server.submit(() -> {
                InvestmentAccount a = manager().getAccount(setup.account);
                InvestmentAccount.ItemState s = a == null ? null : a.items.get(id);
                return s == null ? 0L : s.size;
            }), WAIT_MS);
            if (size >= 0) return fail("server position size " + size + " after the short");
            if (!Gui.waitUntil(() -> !panel.getMarginButtons()[0].isInteractive() && !panel.getMarginButtons()[1].isInteractive(), DATA_TICKS))
                return fail("margin mode not fixed in the panel after the fill");
            return pass("short of " + size + " opened through the panel");
        } finally {
            discardScreen();
            try {
                await(server.submit(() -> tearDown(setup)), WAIT_MS);
            } catch (RuntimeException ignored) {
                // best effort: the fixture is gone with the world
            }
        }
    }

    // ── SM-440 review findings: the trade view's order panel ─────────────────

    /** What a trade-view test gets: the server, its setup and the open view. */
    /**
     * SM-486: opens the trade screen on a market, waits for the Investments root tab (the client probes the feature
     * flag) and selects it.
     *
     * @param id        the market to show
     * @param portfolio true to switch the tab to the Portfolio view
     * @return the tab content, or null if the screen or the tab never appeared
     */
    private static InvestmentTab openInvestmentsTab(ItemID id, boolean portfolio) {
        Gui.onClient(() -> TradeScreen.openScreen(id));
        TradeScreen trade = Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
        if (trade == null) return null;
        if (!Gui.waitUntil(trade::isInvestmentsTabShown, TAB_SHOWN_TICKS)) return null;
        Gui.onClient(trade::selectInvestmentsTab);
        InvestmentTab tab = trade.getInvestmentTab();
        if (!Gui.waitUntil(tab::isActive, OPEN_TICKS)) return null;
        if (portfolio) Gui.onClient(() -> tab.showPortfolio(true));
        return tab;
    }

    private record TCtx(MinecraftServer server, Setup setup, InvestmentTab screen, InvestmentTradeView view) {}

    @FunctionalInterface
    private interface TradeTest {
        TestResult run(TCtx ctx) throws Exception;
    }

    /**
     * Opens the trade view on a fixture market with the funded account (see {@link #test_tradeView}), sets the market's
     * max order volume to {@code maxOrder} (0 = unlimited) and waits until the client has it, runs the test and
     * cleans up.
     */
    private TestResult tradeView(long maxOrder, TradeTest test) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to fund the investment account");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Setup setup;
        try {
            setup = await(server.submit(() -> setUp(self)), WAIT_MS);
        } catch (RuntimeException e) {
            return fail("server setup failed: " + e.getMessage());
        }
        try {
            ItemID id = setup.market;
            await(server.submit(() -> {
                backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings().maxOrderVolume = maxOrder;
                return null;
            }), WAIT_MS);
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, SETTLE_TICKS)) {
                Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
                if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, OPEN_TICKS))
                    return fail("fixture market " + id + " never reached the client");
            }
            InvestmentTab screen = openInvestmentsTab(id, false);
            if (screen == null) return fail("investments tab did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator");
            InvestmentTradeView view = screen.getView();
            if (!Gui.waitUntil(() -> view.getSnapshot() != null && id.equals(view.getShownMarket()), OPEN_TICKS))
                return fail("no snapshot or market: account " + view.getAccountNr() + ", market " + view.getShownMarket());
            if (!Gui.waitUntil(() -> view.getSnapshot().mainBalance() == MAIN, DATA_TICKS))
                return fail("main balance " + view.getSnapshot().mainBalance() + ", expected " + MAIN);
            if (!Gui.waitUntil(() -> {
                var st = client.MARKET_MANAGER.getMarket(id).getTradingStatus();
                return st != null && st.maxOrderVolume() == maxOrder;
            }, OPEN_TICKS)) return fail("the client never got the max order volume " + maxOrder + " of the market");
            return test.run(new TCtx(server, setup, screen, view));
        } catch (Exception e) {
            return fail("exception: " + e);
        } finally {
            discardScreen();
            try {
                await(server.submit(() -> tearDown(setup)), WAIT_MS);
            } catch (RuntimeException ignored) {
                // best effort: the fixture is gone with the world
            }
        }
    }

    /**
     * Leverage highest, Max, then the lowest leverage: the amount stays but the main balance no longer backs it, so the
     * submit button has to be disabled with a reason in the hint; Max at the low leverage enables it again.
     */
    private TestResult test_submitDisabledAfterLeverageDrop(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        List<Button> lev = panel.getLeverageButtons();
        if (lev.size() < 2) return skip("needs at least two leverages, have " + lev.size());
        String problem = click(panel.getMarginButtons()[1]);
        if (problem == null) problem = click(lev.get(lev.size() - 1));
        if (problem == null) problem = click(panel.getMaxButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> panel.getAmountBox().getDouble() > 0 && panel.getSubmitButton().isInteractive(), DATA_TICKS))
            return fail("highest leverage + Max: submit not enabled (amount '" + panel.getAmountBox().getText()
                    + "', hint '" + panel.getHint().getText() + "')");
        problem = click(lev.get(0));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !panel.getSubmitButton().isInteractive(), DATA_TICKS))
            return fail("lowest leverage with the amount of the highest: submit stays enabled");
        if (panel.getHint().getText().isEmpty()) return fail("submit disabled without a reason in the hint");
        problem = click(panel.getMaxButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> panel.getSubmitButton().isInteractive(), DATA_TICKS))
            return fail("Max at the lowest leverage: submit stays disabled (hint '" + panel.getHint().getText() + "')");
        return pass("an amount the balance cannot back disables submit with a reason; Max enables it again");
    }

    /**
     * With a max order size of 2 items an amount of 10 shows "max order size is 2" and disables submit; 1 item is
     * accepted. Typing a limit price also re-validates.
     */
    private TestResult test_maxOrderSizeInfo(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        String problem = click(panel.getMarginButtons()[1]);
        if (problem == null) problem = clickText("+10");
        if (problem != null) return fail(problem);
        String expected = InvestmentOrderPanel.maxOrderHintText(2 * MoneyFormat.SCALE);
        if (!Gui.waitUntil(() -> expected.equals(panel.getHint().getText()), DATA_TICKS))
            return fail("hint '" + panel.getHint().getText() + "', expected '" + expected + "'");
        if (panel.getSubmitButton().isInteractive()) return fail("submit enabled above the max order size");
        Gui.onClient(() -> panel.getAmountBox().setText("1"));
        if (!Gui.waitUntil(() -> panel.getSubmitButton().isInteractive() && panel.getHint().getText().isEmpty(), DATA_TICKS))
            return fail("1 item (max 2): submit '" + panel.getSubmitButton().isInteractive() + "', hint '" + panel.getHint().getText() + "'");
        return pass("an amount above the max order size says so and disables submit; a smaller one is accepted");
    }

    /** The margin call row comes before the liquidation row, in the order panel's summary and the position panel. */
    private TestResult test_marginCallFirst(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        String mc = Gui.onClient(() -> InvestmentOrderPanel.keyText("margin_call_at"));
        String liq = Gui.onClient(() -> InvestmentOrderPanel.keyText("liquidation_at"));
        var keys = panel.getSummaryKeys();
        int mcAt = -1, liqAt = -1;
        for (int k = 0; k < keys.length; k++) {
            if (keys[k].getText().equals(mc)) mcAt = k;
            if (keys[k].getText().equals(liq)) liqAt = k;
        }
        if (mcAt < 0 || liqAt < 0) return fail("summary rows missing: margin call at " + mcAt + ", liquidation at " + liqAt);
        if (mcAt + 1 != liqAt) return fail("order panel: margin call row " + mcAt + ", liquidation row " + liqAt);
        var pos = c.view().getPositionPanel().getKeyLabels();
        mcAt = liqAt = -1;
        for (int k = 0; k < pos.length; k++) {
            if (pos[k].getText().equals(mc)) mcAt = k;
            if (pos[k].getText().equals(liq)) liqAt = k;
        }
        if (mcAt < 0 || liqAt != mcAt + 1) return fail("position panel: margin call row " + mcAt + ", liquidation row " + liqAt);
        return pass("margin call is listed first, the liquidation below it, in both panels");
    }

    /** Every button that ends a row of the order panel ends at the same x (Long/Short, margin mode, leverage, Remove, Limit, Max, +, Set, submit). */
    private TestResult test_rightEdges(TCtx c) {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        if (!Gui.waitUntil(() -> !panel.getLeverageButtons().isEmpty(), DATA_TICKS)) return fail("no leverage buttons");
        // the panel is wider than its rows: also check an odd width, where the remainder of the division used to leave a gap
        for (int extra = 0; extra < 3; extra++) {
            final int e = extra;
            List<Integer> rights = Gui.onClient(() -> {
                panel.setSize(panel.getWidth() + e, panel.getHeight());
                return panel.getRightEdgeButtons().stream().map(GuiElement::getRight).toList();
            });
            if (rights.stream().distinct().count() != 1)
                return fail("right edges differ at width +" + e + ": " + rights);
        }
        return pass("all right-most buttons end at the same x for three panel widths");
    }

    /** MU-188: with the whole text of the amount box selected, typing a digit replaces it (it is not refused as "12.345"). */
    private TestResult test_typeOverSelection(TCtx c) throws Exception {
        InvestmentOrderPanel panel = c.view().getOrderPanel();
        net.kroia.modutilities.gui.elements.TextBox box = panel.getAmountBox();
        String problem = click(box);
        if (problem != null) return fail(problem);
        Gui.onClient(() -> box.setText("12.34"));
        java.lang.reflect.Field start = net.kroia.modutilities.gui.elements.TextBox.class.getDeclaredField("selectionCursonIdxStart");
        java.lang.reflect.Field end = net.kroia.modutilities.gui.elements.TextBox.class.getDeclaredField("selectionCursonIdxEnd");
        start.setAccessible(true);
        end.setAccessible(true);
        Gui.onClient(() -> {
            try {
                start.setInt(box, 0);
                end.setInt(box, box.getText().length());
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        });
        Gui.type("5");
        String text = Gui.onClient(box::getText);
        if (!text.equals("5")) return fail("typing '5' over the selected '12.34' gave '" + text + "'");
        return pass("a typed digit replaces the selection in a field limited to two decimals");
    }

    // ── SM-441: portfolio view ───────────────────────────────────────────────

    /** What a portfolio test gets: the server, its setup and the open screen. */
    private record Ctx(MinecraftServer server, Setup setup, InvestmentTab screen, InvestmentPortfolioView view) {}

    @FunctionalInterface
    private interface PortfolioTest {
        TestResult run(Ctx ctx) throws Exception;
    }

    /**
     * Sets up the funded account on a fixture market, optionally trades one closed position (open long 1, close),
     * opens the screen on the Portfolio view, runs the test and cleans up (account paid out and its history removed,
     * bank balance and setting restored, market deleted).
     */
    private TestResult portfolio(boolean closedTrade, PortfolioTest test) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to fund the investment account");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        Setup setup;
        try {
            setup = await(server.submit(() -> setUp(self)), WAIT_MS);
        } catch (RuntimeException e) {
            return fail("server setup failed: " + e.getMessage());
        }
        try {
            ItemID id = setup.market;
            if (closedTrade) {
                String problem = closedTrade(server, setup);
                if (problem != null) return fail(problem);
            }
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, SETTLE_TICKS)) {
                Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
                if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, OPEN_TICKS))
                    return fail("fixture market " + id + " never reached the client");
            }
            InvestmentTab screen = openInvestmentsTab(id, true);
            if (screen == null) return fail("investments tab did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty())
                return skip("needs the ModUtilities GuiLocator");
            if (!screen.isPortfolioShown()) return fail("the tab did not open on the portfolio");
            InvestmentTradeView trade = screen.getView();
            if (!Gui.waitUntil(() -> trade.getSnapshot() != null && trade.getAccountNr() == setup.account, OPEN_TICKS))
                return fail("no snapshot of account " + setup.account + " (shown " + trade.getAccountNr() + ")");
            return test.run(new Ctx(server, setup, screen, screen.getPortfolio()));
        } catch (Exception e) {
            return fail("exception: " + e);
        } finally {
            discardScreen();
            try {
                await(server.submit(() -> tearDown(setup)), WAIT_MS);
            } catch (RuntimeException ignored) {
                // best effort: the fixture is gone with the world
            }
        }
    }

    /** Opens a long of 1 item at market and closes it again; waits for both fills. Returns a problem or null. */
    private String closedTrade(MinecraftServer server, Setup setup) {
        long scale = await(server.submit(() -> backend().BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor()), WAIT_MS);
        Result opened = await(server.submit(() -> manager().placeMarketOrder(setup.account, setup.market, scale, false,
                manager().snapshot(setup.account).leverages().get(0), null)), WAIT_MS);
        if (opened != Result.SUCCESS) return "opening order refused: " + opened;
        if (!waitServer(server, () -> positionSize(setup) > 0)) return "the long never filled";
        Result closed = await(server.submit(() -> manager().closePosition(setup.account, setup.market, null)), WAIT_MS);
        if (closed != Result.SUCCESS) return "close refused: " + closed;
        if (!waitServer(server, () -> {
            InvestmentHistory h = manager().getHistory(setup.account);
            return positionSize(setup) == 0 && h != null && h.unreadCount() > 0;
        })) return "the position never closed";
        return null;
    }

    private static long positionSize(Setup setup) {
        InvestmentAccount a = manager().getAccount(setup.account);
        InvestmentAccount.ItemState st = a == null ? null : a.items.get(setup.market);
        return st == null ? 0 : st.size;
    }

    /** Polls a server-side condition once every two ticks. */
    private boolean waitServer(MinecraftServer server, java.util.function.BooleanSupplier condition) {
        for (int i = 0; i < OPEN_TICKS / 2; i++) {
            if (await(server.submit(condition::getAsBoolean), WAIT_MS)) return true;
            Gui.waitTicks(2);
        }
        return false;
    }

    /** The portfolio's panels, lists and charts are on screen; the Open positions tab is selected first. */
    private TestResult test_portfolioWidgets(Ctx c) {
        InvestmentPortfolioView v = c.view();
        for (GuiElement e : List.of(v.getDepositButton(), v.getPie(), v.getPositionsList(), v.getTabs(), v.getChart(), v.getStatsList()))
            if (node(e) == null) return fail("widget not shown: " + e.getClass().getSimpleName());
        if (node(c.screen().getView().getChart()) != null) return fail("the trade view's chart shows behind the portfolio");
        if (v.getTabs().getSelectedTab() != 0) return fail("selected tab " + v.getTabs().getSelectedTab() + ", expected Open positions");
        if (!Gui.waitUntil(() -> v.getStatistics() != null, OPEN_TICKS)) return fail("no statistics from the server");
        if (v.getChart().getSeries().isEmpty()) return fail("profit chart has no Total line");
        return pass("account panel, pie chart, positions, tabs, profit chart and per-item list shown");
    }

    /**
     * After a closed trade the History tab lists it as the server has it, the Events tab lists the fills (unread
     * ones orange), and the trade view's Fills tab lists the opening and closing fill of the item.
     */
    private TestResult test_portfolioHistory(Ctx c) throws Exception {
        InvestmentPortfolioView v = c.view();
        List<InvestmentHistory.ClosedPosition> server = await(await(c.server().submit(() -> manager().historyPage(
                c.setup().account, InvestmentHistory.PageKind.CLOSED, 0, 50, false)), WAIT_MS), WAIT_MS).closed();
        if (server.size() != 1) return fail("server has " + server.size() + " closed positions, expected 1");
        String problem = click(v.getTabs().getTabTitleElement(2));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> v.getHistoryRows().size() == 1, OPEN_TICKS))
            return fail("history rows " + v.getHistoryRows().size() + ", server 1");
        if (!v.getHistoryRows().get(0).equals(server.get(0))) return fail("history row " + v.getHistoryRows().get(0) + " vs server " + server.get(0));

        problem = click(v.getTabs().getTabTitleElement(3));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> v.getEventRows().size() >= 2, OPEN_TICKS)) return fail("events " + v.getEventRows().size() + ", expected the two fills");
        if (v.getEventRows().stream().noneMatch(InvestmentPortfolioView.EventRow::unread)) return fail("no event shown unread");
        boolean read = waitServer(c.server(), () -> manager().getHistory(c.setup().account).unreadCount() == 0);
        if (!read) return fail("opening the Events tab did not mark the events read");

        Gui.onClient(() -> c.screen().showPortfolio(false));
        InvestmentPositionPanel panel = c.screen().getView().getPositionPanel();
        if (!Gui.waitUntil(() -> c.setup().market.equals(c.screen().getView().getShownMarket()), OPEN_TICKS))
            return fail("trade view does not show the fixture market");
        problem = click(panel.getTabs().getTabTitleElement(2));
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> panel.getFillRows().size() == 2, OPEN_TICKS)) return fail("fills " + panel.getFillRows().size() + ", expected 2");
        return pass("history row equals the server's, events listed and marked read, 2 fills in the trade view");
    }

    /** Two limit entries at different prices: a click on the Price header sorts ascending, a second click descending. */
    private TestResult test_portfolioSorting(Ctx c) {
        long scale = await(c.server().submit(() -> backend().BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor()), WAIT_MS);
        // higher price placed first: the default order (Item, ties in placement order) is then descending, so the
        // first click has to reorder the rows
        for (long price : new long[]{PRICE * 9 / 10, PRICE * 8 / 10}) {
            Result r = await(c.server().submit(() -> manager().placeLimitOrder(c.setup().account, c.setup().market, scale, price,
                    false, manager().snapshot(c.setup().account).leverages().get(0), null)), WAIT_MS);
            if (r != Result.SUCCESS) return fail("limit entry at " + price + " refused: " + r);
        }
        InvestmentPortfolioView v = c.view();
        if (!Gui.waitUntil(() -> v.getShownPending().size() == 2, OPEN_TICKS)) return fail("pending rows " + v.getShownPending().size() + ", expected 2");
        final int priceColumn = 4;
        Gui.onClient(() -> v.getTabs().selectTab(1)); // SM-510: the pending orders are the second tab now
        Gui.waitTicks(2);
        String problem = clickColumn(v.getPendingHeader(), priceColumn);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> prices(v).equals(List.of(PRICE * 8 / 10, PRICE * 9 / 10)), DATA_TICKS))
            return fail("after one click: prices " + prices(v) + ", expected ascending");
        problem = clickColumn(v.getPendingHeader(), priceColumn);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> prices(v).equals(List.of(PRICE * 9 / 10, PRICE * 8 / 10)), DATA_TICKS))
            return fail("after two clicks: prices " + prices(v) + ", expected descending");
        return pass("price column sorts the pending orders ascending, then descending");
    }

    /** SM-550: in a table as wide as at 1920x1080, a long item name is shown in full (German titles). */
    private TestResult test_itemNameFits(Ctx c) {
        InvestmentPortfolioView v = c.view();
        // the cell shows the item's own name, so the row needs a real item with a long one
        ItemID item = itemId(new ItemStack(net.minecraft.world.item.Items.POLISHED_BLACKSTONE));
        String name = Gui.onClient(() -> InvestmentIndices.name(item));
        if (name.length() < "Industry Metals".length()) return fail("item name too short for this test: " + name);
        String shown = LangTextInGameTestSuite.withLanguage("de_de", () -> Gui.onClient(() -> {
            try { // in one client task: no snapshot can replace the row in between
                var set = InvestmentPortfolioView.class.getDeclaredMethod("setPositions", List.class);
                set.setAccessible(true);
                set.invoke(v, List.of(new InvestmentPortfolioView.PositionRow(item, name, false, 2,
                        500, 16320, 18599, 11395, 100000, -134926, "1 TP")));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            v.getPositionsList().getParent().setBounds(0, 0, 620, 200);
            List<GuiElement> all = new java.util.ArrayList<>(v.getPositionsList().getChilds());
            for (int i = 0; i < all.size(); i++) all.addAll(all.get(i).getChilds());
            Label liquidation = null, takeProfit = null;
            for (GuiElement e : all) {
                if (e instanceof Label l && l.getText().endsWith(" *")) liquidation = l;
                if (e instanceof Label l && "1 TP".equals(l.getText())) takeProfit = l;
            }
            // "15.44" and "1 TP" ran together to "15.441 TP"
            if (liquidation == null || takeProfit == null) return "no liquidation or take profit cell";
            if (takeProfit.getX() - liquidation.getX() - liquidation.getWidth() < 4) return "liquidation price touches the take profit";
            if (!liquidation.getText().equals(liquidation.getDisplayedText())) return "cut: " + liquidation.getDisplayedText();
            for (GuiElement e : all)
                if (e instanceof Label l && name.equals(l.getText())) return l.getDisplayedText();
            return "no row";
        }));
        return assertEquals("item name as shown", name, shown);
    }

    private static List<Long> prices(InvestmentPortfolioView v) {
        return v.getShownPending().stream().map(InvestmentPortfolioView.PendingRow::price).toList();
    }

    /** The totals, the per-item rows and the chart lines are the server's statistics. */
    private TestResult test_portfolioStatistics(Ctx c) {
        InvestmentPortfolioView v = c.view();
        InvestmentStatistics server = await(await(c.server().submit(() -> manager().statistics(c.setup().account, 0,
                System.currentTimeMillis())), WAIT_MS), WAIT_MS);
        if (server.closedPositions() != 1) return fail("server statistics: " + server.closedPositions() + " closed positions");
        if (!Gui.waitUntil(() -> v.getStatistics() != null && v.getStatistics().closedPositions() == 1, OPEN_TICKS))
            return fail("no statistics with the closed trade on the client");
        InvestmentStatistics shown = v.getStatistics();
        if (shown.won() != server.won() || shown.lost() != server.lost() || shown.realized() != server.realized()
                || shown.paidIn() != server.paidIn() || shown.unrealized() != server.unrealized())
            return fail("client " + shown.won() + "/" + shown.lost() + "/" + shown.realized() + "/" + shown.paidIn()
                    + " vs server " + server.won() + "/" + server.lost() + "/" + server.realized() + "/" + server.paidIn());
        String closedText = Gui.onClient(() -> v.getTotalValues()[0].getText());
        if (!closedText.startsWith("1 ")) return fail("closed positions shown as '" + closedText + "'");
        String realizedText = Gui.onClient(() -> v.getTotalValues()[5].getText());
        if (!realizedText.contains(MoneyFormat.format(Math.abs(server.realized()))))
            return fail("realized shown as '" + realizedText + "', server " + MoneyFormat.format(server.realized()));
        if (v.getStatRows().size() != server.items().size()) return fail("per-item rows " + v.getStatRows().size() + " vs " + server.items().size());
        if (v.getStatRows().get(0).trades() != 1 || v.getStatRows().get(0).realized() != server.realized())
            return fail("item row " + v.getStatRows().get(0));
        List<BalanceHistoryChart.LineSeries> series = v.getChart().getSeries();
        if (series.size() != server.items().size() + 1) return fail("chart lines " + series.size() + ", expected items + Total");
        BalanceHistoryChart.LineSeries total = series.get(series.size() - 1);
        if (total.color != 0xFFFFD700) return fail("Total line colour " + Integer.toHexString(total.color));
        double last = total.points.get(total.points.size() - 1).value();
        if (Math.abs(last - (double) server.totalProfit() / MoneyFormat.SCALE) > 1e-6)
            return fail("Total line ends at " + last + ", server total profit " + server.totalProfit());
        return pass("totals, per-item row and chart lines match the server's statistics");
    }

    /** Clicks a header column the way a player does. */
    private static String clickColumn(net.kroia.modutilities.gui.elements.SortableListHeader<?> header, int column) {
        GuiNode n = node(header);
        if (n == null) return "header not on screen";
        // node coordinates are scaled by the ModUtilities gui scale, the column geometry is not
        double scale = header.getWidth() > 0 ? (double) n.width() / header.getWidth() : 1;
        Gui.click(n.x() + (header.getColumnX(column) + header.getColumnWidth(column) / 2.0) * scale, n.centerY(), 0);
        Gui.waitTicks(2);
        return null;
    }

    // ── SM-442: investment settings ──────────────────────────────────────────

    @FunctionalInterface
    private interface SettingsTest {
        TestResult run(Ctx2 ctx) throws Exception;
    }

    /** What a settings test gets: the server and its setup. */
    private record Ctx2(MinecraftServer server, Setup setup) {}

    /**
     * Sets up the fixture market and the funded account, runs the test and cleans up: the account is paid out, the
     * market deleted and Investment.ENABLED, the leverage list, and every other value the test changed are put back.
     */
    private TestResult settingsTest(SettingsTest test) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer) to fund the investment account");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        if (StockMarketModBackend.getClientInstances() == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        // the requests need operator level 2 and the StockMarket admin flag (same pattern as ClientSettingsSyncTestSuite)
        boolean op = await(server.submit(() -> net.kroia.modutilities.PermissionCompat.hasPermission(
                server.getPlayerList().getPlayer(self), net.kroia.stockmarket.util.StockMarketPermissions.FALLBACK_LEVEL)), WAIT_MS);
        if (!op) return skip("the player has no operator level 2 (cheats off)");
        boolean wasAdmin = await(server.submit(() -> srv.MARKET_MANAGER.getSync().isStockmarketAdmin(self)), WAIT_MS);
        Setup setup;
        String leverageBefore;
        try {
            if (!wasAdmin) await(server.submit(() -> srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, true)), WAIT_MS);
            setup = await(server.submit(() -> setUp(self)), WAIT_MS);
            leverageBefore = await(server.submit(() -> backend().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get()), WAIT_MS);
        } catch (RuntimeException e) {
            return fail("server setup failed: " + e.getMessage());
        }
        try {
            return test.run(new Ctx2(server, setup));
        } catch (Exception e) {
            return fail("exception: " + e);
        } finally {
            discardScreen();
            try {
                await(server.submit(() -> {
                    backend().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set(leverageBefore);
                    if (!wasAdmin) srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, false);
                    return tearDown(setup);
                }), WAIT_MS);
            } catch (RuntimeException ignored) {
                // best effort: the fixture is gone with the world
            }
        }
    }

    /**
     * "Use default" greys the market's value out and shows the global one; unchecking makes it editable; saving
     * sends the market's own list and the changed global list; checking "use default" again and saving removes the
     * market's own list.
     */
    private TestResult test_settingsUseDefault(Ctx2 c) {
        ItemID id = c.setup().market;
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentSettingsScreen(null)));
        InvestmentSettingsScreen screen = Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS);
        if (screen == null) return fail("investment settings screen did not open");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("settings never loaded: " + screen.getStatusText());
        Gui.onClient(() -> screen.select(id));
        if (!id.equals(screen.getSelected())) return fail("fixture market cannot be selected (greyed out?)");
        if (!Gui.waitUntil(() -> screen.getLeverageDefaultBox().isChecked() && !screen.getLeverageBox().isInteractive(), DATA_TICKS))
            return fail("use default: the leverage field is not greyed out");
        if (!screen.getLeverageBox().getText().equals(screen.getGlobalLeverageBox().getText()))
            return fail("use default: the field shows '" + screen.getLeverageBox().getText() + "', not the global '"
                    + screen.getGlobalLeverageBox().getText() + "'");
        if (screen.hasUnsavedChanges()) return fail("unsaved changes right after loading");

        String problem = click(screen.getLeverageDefaultBox());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.getLeverageDefaultBox().isChecked() && screen.getLeverageBox().isInteractive(), DATA_TICKS))
            return fail("use default off: the leverage field is not editable");
        Gui.onClient(() -> {
            screen.getLeverageBox().setText("2, 4");
            screen.getGlobalLeverageBox().setText("1, 2, 3, 5");
        });
        if (!Gui.waitUntil(screen::hasUnsavedChanges, DATA_TICKS)) return fail("edits not counted as unsaved changes");
        problem = click(screen.getSaveButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.hasUnsavedChanges() && screen.isLoaded(), OPEN_TICKS))
            return fail("save did not finish: " + screen.getStatusText());
        int[] own = await(c.server().submit(() -> {
            var ms = backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings();
            return ms.investmentLeverages;
        }), WAIT_MS);
        if (!java.util.Arrays.equals(own, new int[]{2, 4})) return fail("server market leverages " + java.util.Arrays.toString(own) + ", expected [2, 4]");
        String global = await(c.server().submit(() -> backend().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get()), WAIT_MS);
        if (!java.util.Arrays.equals(net.kroia.stockmarket.StockMarketModSettings.Investment.parseLeverages(global), new int[]{1, 2, 3, 5}))
            return fail("server global leverages '" + global + "', expected 1, 2, 3, 5");

        problem = click(screen.getLeverageDefaultBox());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> screen.getLeverageDefaultBox().isChecked() && screen.hasUnsavedChanges(), DATA_TICKS))
            return fail("use default on again: not counted as a change");
        problem = click(screen.getSaveButton());
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.hasUnsavedChanges() && screen.isLoaded(), OPEN_TICKS))
            return fail("second save did not finish: " + screen.getStatusText());
        int[] after = await(c.server().submit(() -> backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings().investmentLeverages), WAIT_MS);
        if (after != null && after.length > 0) return fail("server market still has its own leverages " + java.util.Arrays.toString(after));
        return pass("use default greys out and follows the global list, save stores the market's own list, use default removes it");
    }

    /** Every name label of the global defaults and of the selected market fits its column and is right-aligned. */
    private TestResult test_settingsLabels(Ctx2 c) {
        ItemID id = c.setup().market;
        Gui.onClient(() -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentSettingsScreen(null)));
        InvestmentSettingsScreen screen = Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS);
        if (screen == null) return fail("investment settings screen did not open");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("settings never loaded: " + screen.getStatusText());
        Gui.onClient(() -> screen.select(id));
        if (!id.equals(screen.getSelected())) return fail("fixture market cannot be selected (greyed out?)");
        Gui.waitTicks(4);
        List<net.kroia.modutilities.gui.elements.Label> all = new java.util.ArrayList<>(screen.getGlobalNameLabels());
        all.addAll(screen.getMarketNameLabels());
        for (var l : all) {
            int need = l.getTextWidth(l.getText()) + 2 * l.getPadding();
            if (need > l.getWidth()) return fail("label '" + l.getText() + "' needs " + need + " px, has " + l.getWidth());
            if (l.getAlignment() != GuiElement.Alignment.RIGHT) return fail("label '" + l.getText() + "' is " + l.getAlignment() + ", not right-aligned");
        }
        return pass(all.size() + " name labels fit their column and are right-aligned");
    }

    /** The Open positions, Pending orders and Events tab titles fit with a three-digit count (no scrolling text). */
    private TestResult test_tabLabels(Ctx c) {
        InvestmentPortfolioView v = c.view();
        for (var l : List.of(v.getPositionsTitle(), v.getPendingTitle(), v.getEventsTitle())) {
            String old = l.getText();
            Gui.onClient(() -> l.setText(net.minecraft.network.chat.Component.translatable(
                    l == v.getPositionsTitle() ? "gui.stockmarket.investment.portfolio.open_positions"
                    : l == v.getPendingTitle() ? "gui.stockmarket.investment.tab.pending" : "gui.stockmarket.investment.tab.events_unread", 999).getString()));
            // force a layout pass of the tab element (it resets Label titles to their text width + 6), then measure
            var tabs = v.getTabs();
            Gui.onClient(() -> {
                tabs.setBounds(tabs.getLeft(), tabs.getTop(), tabs.getWidth() + 1, tabs.getHeight());
                tabs.setBounds(tabs.getLeft(), tabs.getTop(), tabs.getWidth() - 1, tabs.getHeight());
            });
            Gui.waitTicks(2);
            int need = l.getTextWidth(l.getText()) + 2 * l.getPadding();
            int have = l.getWidth();
            Gui.onClient(() -> l.setText(old));
            if (need > have) return fail("tab '" + l.getText() + "' needs " + need + " px with 3 digits, has " + have);
        }
        return pass("both tab titles fit a three-digit count");
    }

    /**
     * The expanded Investment section of the mod settings screen holds the "Investment settings" button: it lies
     * inside the section's bounds, can be scrolled into the visible list area, and clicking it opens the screen.
     */
    private TestResult test_modSettingsLayout(Ctx2 c) {
        Gui.onClient(() -> ModSettingsScreen.open(null));
        ModSettingsScreen screen = Gui.waitForScreen(ModSettingsScreen.class, OPEN_TICKS);
        if (screen == null) return skip("the mod settings screen needs operator level 2 on the master");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("mod settings never loaded");
        var section = screen.getInvestmentSection();
        Gui.onClient(() -> section.setExpanded(true));
        Gui.waitTicks(4);
        Button button = screen.getInvestmentButton();
        if (button.getHeight() <= 0) return fail("the button has no height");
        if (section.getHeight() < section.getHeaderHeight() + section.getContentHeight())
            return fail("section height " + section.getHeight() + " is smaller than its content "
                    + (section.getHeaderHeight() + section.getContentHeight()));
        GuiNode list = node(screen.getSettingsList());
        if (list == null) return fail("the settings list is not on screen");
        // scroll the list down in steps until the button is shown inside it (offsets, not wheel: the direction is certain)
        var listView = screen.getSettingsList();
        for (int off = 0; off < 3000 && (node(button) == null || !inside(node(button), list)); off += 20) {
            int o = off;
            Gui.onClient(() -> listView.setScrollOffset(o));
            Gui.waitTicks(1);
        }
        GuiNode b = node(button);
        GuiNode sectionNode = node(section);
        String numbers = " [section top " + section.getTop() + " height " + section.getHeight() + " expanded " + section.isExpanded()
                + ", button top " + button.getTop() + " height " + button.getHeight() + " enabled " + button.isEnabled()
                + ", list height " + listView.getHeight() + " scroll " + listView.getScrollOffset()
                + ", section node " + sectionNode + ", button node " + b + ", list node " + list + "]";
        if (b == null || sectionNode == null) return fail("button or section not on screen" + numbers);
        if (!inside(b, sectionNode)) return fail("the button lies outside its section" + numbers);
        if (!inside(b, list)) return fail("the button cannot be scrolled into the list area" + numbers);
        if (!button.isClickable()) return fail("the button is not clickable");
        Gui.click(b);
        if (Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS) == null) return fail("clicking the button did not open the investment settings");
        return pass("the Investment settings button is inside its section and the visible list, and opens the screen");
    }

    /** @return true if {@code inner} lies fully inside {@code outer} */
    private static boolean inside(GuiNode inner, GuiNode outer) {
        return inner.x() >= outer.x() && inner.y() >= outer.y()
                && inner.x() + inner.width() <= outer.x() + outer.width()
                && inner.y() + inner.height() <= outer.y() + outer.height();
    }

    /**
     * Switching the feature off in the mod settings screen and pressing Apply opens the warning with the funded
     * account. Cancel sends nothing (the feature stays on, the money stays in the account); the confirm button
     * switches the feature off and pays the account back into its bank account.
     */
    private TestResult test_switchOff(Ctx2 c, boolean confirm) {
        Setup setup = c.setup();
        Gui.onClient(() -> ModSettingsScreen.open(null));
        ModSettingsScreen screen = Gui.waitForScreen(ModSettingsScreen.class, OPEN_TICKS);
        if (screen == null) return skip("the mod settings screen needs operator level 2 on the master");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(screen::isLoaded, OPEN_TICKS)) return fail("mod settings never loaded");
        Gui.onClient(() -> screen.getInvestmentSection().setFeatureEnabled(false));
        String problem = click(screen.getApplyButton());
        if (problem != null) return fail(problem);
        InvestmentSwitchOffDialog dialog = Gui.waitForScreen(InvestmentSwitchOffDialog.class, OPEN_TICKS);
        if (dialog == null) return fail("no warning dialog after switching the feature off");
        if (dialog.getShownAccounts().stream().noneMatch(a -> a.accountNr() == setup.account))
            return fail("the dialog does not list the funded account " + setup.account);
        boolean enabled;
        if (!confirm) {
            problem = click(dialog.getCancelButton());
            if (problem != null) return fail(problem);
            if (Gui.waitForScreen(ModSettingsScreen.class, OPEN_TICKS) == null) return fail("Cancel did not return to the mod settings");
            Gui.waitTicks(20); // nothing may be sent after Cancel
            enabled = await(c.server().submit(() -> backend().SERVER_SETTINGS.INVESTMENT.ENABLED.get()), WAIT_MS);
            if (!enabled) return fail("Cancel switched the feature off");
            long main = await(c.server().submit(() -> manager().snapshot(setup.account).mainBalance()), WAIT_MS);
            if (main != MAIN) return fail("Cancel changed the main balance to " + main);
            return pass("Cancel keeps the feature on and the money in the account");
        }
        problem = click(dialog.getConfirmButton());
        if (problem != null) return fail(problem);
        if (!waitServer(c.server(), () -> !Boolean.TRUE.equals(backend().SERVER_SETTINGS.INVESTMENT.ENABLED.get())))
            return fail("the feature is still on after confirming");
        if (!waitServer(c.server(), () -> manager().getAffectedAccounts().stream().noneMatch(a -> a.accountNr() == setup.account)))
            return fail("the account was not paid out");
        long bank = await(c.server().submit(() -> currencyBank(setup.account).getBalance()), WAIT_MS);
        if (bank < setup.bankBefore + MAIN) return fail("bank balance " + bank + ", expected at least " + (setup.bankBefore + MAIN));
        return pass("confirming switches the feature off and pays " + MAIN + " back into the bank account");
    }

    // ── server side (integrated server thread) ───────────────────────────────

    private static StockMarketModBackend.ServerInstances backend() {
        return StockMarketModBackend.getServerInstances();
    }

    private static InvestmentManager manager() {
        return backend().INVESTMENT_MANAGER;
    }

    private static IServerBank currencyBank(int account) {
        var backend = backend();
        IServerBankAccount a = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(account);
        if (a == null) throw new IllegalStateException("no bank account " + account);
        IServerBank bank = a.getOrCreateBank(backend.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID());
        if (bank == null) throw new IllegalStateException("no currency bank in account " + account);
        return bank;
    }

    /** Fixture market with depth at {@link #PRICE}, investments on, {@link #MAIN} in the player's main balance. */
    private static Setup setUp(UUID player) {
        var backend = backend();
        Setup s = new Setup();
        s.enabledBefore = backend.SERVER_SETTINGS.INVESTMENT.ENABLED.get();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
        s.fixture = new TestFixture("inv_gui");
        s.fixture.setBackend(backend);
        long scale = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        IServerMarket market = s.fixture.createMarket("inv_gui");
        market.test_setDefaultVolumeProviderFunction(p -> 50f / scale);
        market.test_setCurrentMarketPrice(PRICE);
        market.test_clearOrderbook();
        market.test_resetVirtualOrderBookVolume();
        s.market = market.getItemID();
        s.account = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getPersonalBankAccountNr(player);
        manager().closeAccount(s.account, "SM-440 GUI test setup"); // leftovers of an aborted run
        manager().test_removeAccount(s.account); // SM-441: start with an empty history
        IServerBank bank = currencyBank(s.account);
        s.bankBefore = bank.getBalance();
        bank.deposit(MAIN);
        if (manager().transfer(s.account, TransferKind.BANK_TO_MAIN, null, MAIN, null) != Result.SUCCESS)
            throw new IllegalStateException("deposit into the main balance refused");
        return s;
    }

    /** Closes the investment account, puts the bank balance back, deletes the market and restores the setting. */
    private static Void tearDown(Setup s) {
        var backend = backend();
        try {
            manager().closeAccount(s.account, "SM-440 GUI test cleanup");
            manager().test_removeAccount(s.account); // SM-441: drop the history rows the test created
            IServerBank bank = currencyBank(s.account);
            long diff = bank.getBalance() - s.bankBefore;
            if (diff > 0) bank.withdraw(diff);
            else if (diff < 0) bank.deposit(-diff);
        } finally {
            s.fixture.cleanup();
            backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(s.enabledBefore);
        }
        return null;
    }

    // ── client helpers ───────────────────────────────────────────────────────

    private static GuiNode node(GuiElement element) {
        List<GuiNode> found = Gui.findAll(n -> n.visible() && n.handle() == element);
        return found.isEmpty() ? null : found.get(0);
    }

    /** Clicks a widget the way a player does; returns a problem text or null. */
    private static String click(GuiElement element) {
        GuiNode n = node(element);
        if (n == null) return "widget not on screen: " + (element instanceof Button b ? b.getText() : element.getClass().getSimpleName());
        Gui.click(n);
        Gui.waitTicks(2);
        return null;
    }

    private static String clickText(String text) {
        List<GuiNode> found = Gui.findAll(n -> n.visible() && n.handle() instanceof Button b && text.equals(b.getText()));
        if (found.isEmpty()) return "no button '" + text + "'";
        Gui.click(found.get(0));
        Gui.waitTicks(2);
        return null;
    }

    // ── SM-450: market statistics ────────────────────────────────────────────

    /** The chart holds five lines; the check boxes show and hide them (the bank result starts hidden). */
    private TestResult test_statsToggles(Ctx2 c) {
        ItemID id = c.setup().market;
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.open(null));
        var screen = Gui.waitForScreen(net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.class, OPEN_TICKS);
        if (screen == null) return fail("market statistics screen did not open");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (!Gui.waitUntil(() -> !screen.getMarketButtons().isEmpty(), OPEN_TICKS)) return fail("no markets listed");
        // the first market's history may already be loaded: wait for the map the fixture market's answer publishes
        Object[] before = new Object[1];
        Gui.onClient(() -> { before[0] = screen.getLines(); screen.select(id); });
        if (!Gui.waitUntil(() -> id.equals(screen.getSelected()) && screen.getLines() != before[0] && screen.getLines().size() == 5, DATA_TICKS))
            return fail("the chart has no five lines of the fixture market");
        if (!screen.getChart().isAllowNegativeValues()) return fail("the chart does not allow negative values");
        var boxes = screen.getToggles();
        var group = screen.getOiGroup();
        for (int i = 0; i < 3; i++)
            if (boxes[i].getLeft() < 0 || boxes[i].getTop() < 0 || boxes[i].getRight() > group.getWidth() || boxes[i].getBottom() > group.getHeight())
                return fail("check box " + i + " lies outside the open interest group: " + boxes[i].getLeft() + "," + boxes[i].getTop()
                        + " to " + boxes[i].getRight() + "," + boxes[i].getBottom() + " in " + group.getWidth() + "x" + group.getHeight());
        for (int i = 3; i < 5; i++)
            if (boxes[i].getBottom() > 0 && boxes[i].getParent() == group) return fail("check box " + i + " is inside the open interest group");
        var label = screen.getSearchLabel();
        var search = screen.getSearchBox();
        if (label.getRight() > search.getLeft() || label.getTop() != search.getTop() || label.getHeight() != search.getHeight())
            return fail("the Search label is not left of the search box on the same row");
        var lines = screen.getLines();
        if (boxes.length != 5) return fail("expected 5 check boxes, got " + boxes.length);
        boolean[] expected = {true, true, true, true, false};
        String[] keys = {"long", "short", "combined", "flow", "bank"};
        for (int i = 0; i < 5; i++)
            if (boxes[i].isChecked() != expected[i] || lines.get(keys[i]).visible != expected[i])
                return fail("start state of " + keys[i] + ": box " + boxes[i].isChecked() + ", line " + lines.get(keys[i]).visible);
        String problem = click(boxes[4]);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> screen.getLines().get("bank").visible, DATA_TICKS)) return fail("checking the bank box did not show the line");
        problem = click(boxes[0]);
        if (problem != null) return fail(problem);
        if (!Gui.waitUntil(() -> !screen.getLines().get("long").visible, DATA_TICKS)) return fail("unchecking the long box did not hide the line");
        if (!screen.getLines().get("short").visible) return fail("the short line followed the long box");
        return pass("each check box shows or hides its own chart line");
    }

    private static net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen openStats() {
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.open(null));
        var screen = Gui.waitForScreen(net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.class, OPEN_TICKS);
        if (screen != null) Gui.waitUntil(() -> screen.getSelected() != null, OPEN_TICKS);
        return screen;
    }

    /** A market is selected on opening: the remembered one, else the first of the list. */
    private TestResult test_statsRemembersMarket(Ctx2 c) {
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.setLastSelected(null));
        var screen = openStats();
        if (screen == null) return fail("market statistics screen did not open");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        if (screen.getMarketButtons().size() < 2) return skip("needs at least two markets");
        ItemID first = screen.getMarketButtons().get(0).getMarketID();
        ItemID second = screen.getMarketButtons().get(1).getMarketID();
        if (!first.equals(screen.getSelected())) return fail("opened on " + screen.getSelected() + ", not the first market " + first);
        Gui.onClient(() -> screen.select(second));
        Gui.close();
        var again = openStats();
        if (again == null || !second.equals(again.getSelected()))
            return fail("reopened on " + (again == null ? null : again.getSelected()) + ", not the last selected " + second);
        Gui.close();
        Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.setLastSelected(ItemID.INVALID_ID));
        var third = openStats();
        if (third == null || !first.equals(third.getSelected()))
            return fail("with an unknown remembered market it opened on " + (third == null ? null : third.getSelected()) + ", not the first " + first);
        return pass("the stats screen opens on the last selected market, else on the first");
    }

    /** The Market statistics button of the manage screen opens the stats screen. */
    private TestResult test_manageButton(Ctx2 c) {
        Gui.onClient(net.kroia.stockmarket.screen.ManagementScreen::openScreen);
        if (!Gui.waitUntil(() -> net.kroia.modutilities.gui.client.ClientCompat.screen() instanceof net.kroia.stockmarket.screen.ManagementScreen, OPEN_TICKS))
            return skip("the manage screen did not open (needs the admin flag)");
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        String text = Gui.onClient(() -> net.minecraft.network.chat.Component.translatable("gui.stockmarket.investment.stats.open").getString());
        if (Gui.findAll(n -> n.handle() instanceof Button b && text.equals(b.getText())).isEmpty())
            return fail("the manage screen has no '" + text + "' button");
        String problem = clickText(text);
        if (problem != null) return fail(problem + " (is it scrolled out of the list?)");
        if (Gui.waitForScreen(net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.class, OPEN_TICKS) == null)
            return fail("the button did not open the market statistics");
        return pass("the manage screen offers Market statistics and opens the screen");
    }

    // ── SM-527..SM-530: what only shows on screen ────────────────────────────

    /** Raw money the players lost on the fixture market, i.e. what the virtual bank gained. */
    private static final long LOSS = 12_345;
    /** Two small symbols on the white index card. */
    private static final String LAYERED_ICON = "[{\"symbol\":\"stockmarket:bars\",\"tint\":-14659376},"
            + "{\"symbol\":\"stockmarket:pickaxe\",\"tint\":-2084816,\"small\":true,\"slot\":8}]";

    /** The three screens with a bank result show a player loss as a positive bank result. */
    @SuppressWarnings("unchecked")
    private TestResult test_bankResultShown(Ctx2 c) throws Exception {
        ItemID id = c.setup().market;
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        var bank = backend().BANK_SYSTEM_API.getServerBankManager().getSync();
        String expected = "+" + MoneyFormat.format(LOSS);
        boolean wasBankAdmin = await(c.server().submit(() -> bank.isBanksystemAdmin(self)), WAIT_MS);
        Map<ItemID, Long> realized = (Map<ItemID, Long>) field(manager(), "realizedByMarket");
        try {
            await(c.server().submit(() -> {
                realized.put(id, -LOSS);
                bank.setBanksystemAdminMode(self, true);
            }), WAIT_MS);

            Gui.onClient(() -> net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.open(null));
            var stats = Gui.waitForScreen(net.kroia.stockmarket.screen.investment.InvestmentMarketStatsScreen.class, OPEN_TICKS);
            if (stats == null) return fail("market statistics screen did not open");
            if (!Gui.waitUntil(() -> !stats.getMarketButtons().isEmpty(), OPEN_TICKS)) return fail("no markets listed");
            Gui.onClient(() -> stats.select(id));
            Label statsValue = ((Label[]) field(stats, "statValues"))[6];
            if (!Gui.waitUntil(() -> expected.equals(statsValue.getText()), OPEN_TICKS))
                return fail("statistics screen: bank result '" + statsValue.getText() + "', expected " + expected);
            Gui.close();

            Gui.onClient(() -> ClientCompat.setScreen(new InvestmentSettingsScreen(null)));
            var settings = Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS);
            if (settings == null || !Gui.waitUntil(settings::isLoaded, OPEN_TICKS)) return fail("investment settings never loaded");
            Gui.onClient(() -> settings.select(id));
            Label settingsValue = ((Label[]) field(field(settings, "detail"), "statValues"))[4];
            if (!Gui.waitUntil(() -> expected.equals(settingsValue.getText()), OPEN_TICKS))
                return fail("settings screen: bank result '" + settingsValue.getText() + "', expected " + expected);
            Gui.close();

            Gui.onClient(() -> ClientCompat.setScreen(new net.kroia.stockmarket.screen.investment.InvestmentAdminScreen(c.setup().account, null)));
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            // the realized column shows the loss with a minus, so the plus text can only be the bank result
            for (int i = 0; i < 20 && Gui.findAll(n -> expected.equals(n.text())).isEmpty(); i++) Gui.waitTicks(10);
            if (Gui.findAll(n -> expected.equals(n.text())).isEmpty())
                return fail("admin screen: no virtual bank cell shows " + expected);
            return pass("statistics, settings and admin screen show the bank result " + expected);
        } finally {
            await(c.server().submit(() -> {
                realized.remove(id);
                bank.setBanksystemAdminMode(self, wasBankAdmin);
            }), WAIT_MS);
        }
    }

    private int createIndex(MinecraftServer server, ItemID leg) {
        return await(server.submit(() -> {
            var r = manager().indices().create("GuiTestIndex", LAYERED_ICON, new int[]{1, 2},
                    List.of(new IndexDefinition.Leg(leg, 1)));
            if (r.def() == null) throw new IllegalStateException("index not created: " + r.problem());
            return r.def().id;
        }), WAIT_MS);
    }

    private void retireIndex(MinecraftServer server, int index) {
        await(server.submit(() -> manager().indices().retire(index, "GUI test cleanup")), WAIT_MS);
    }

    /** The index button of the market list, or null. */
    private static GuiNode indexButton(int index) {
        List<GuiNode> found = Gui.findAll(n -> n.visible() && n.handle() instanceof MarketItemButton b
                && IndexTrading.key(index).equals(b.getMarketID()));
        return found.isEmpty() ? null : found.get(0);
    }

    private static GuiNode waitIndexButton(int index) {
        for (int i = 0; i < 30; i++) { // the list reloads every few seconds
            GuiNode n = indexButton(index);
            if (n != null) return n;
            Gui.waitTicks(10);
        }
        return null;
    }

    /** "No indices yet." shows only while there is no index, not with one listed or filtered away. */
    private TestResult test_indexListHint(TCtx c) throws Exception {
        var list = c.view().getMarketList();
        Label hint = (Label) field(list, "hint");
        String problem = click((GuiElement) field(list, "indicesBtn"));
        if (problem != null) return fail(problem);
        String none = Gui.onClient(() -> Component.translatable("gui.stockmarket.investment.index.list_hint").getString());
        if (await(c.server().submit(() -> manager().indices().all().isEmpty()), WAIT_MS)
                && !Gui.waitUntil(() -> none.equals(hint.getText()), DATA_TICKS))
            return fail("no index, but the hint reads '" + hint.getText() + "'");
        int index = createIndex(c.server(), c.setup().market);
        try {
            if (waitIndexButton(index) == null) return fail("the new index never appeared in the list");
            if (!hint.getText().isEmpty()) return fail("an index is listed, but the hint reads '" + hint.getText() + "'");
            problem = click((GuiElement) field(list, "search"));
            if (problem != null) return fail(problem);
            Gui.type("zzzz");
            Gui.waitTicks(5);
            if (indexButton(index) != null) return fail("the search did not filter the index away");
            if (!hint.getText().isEmpty()) return fail("a search without a match shows '" + hint.getText() + "'");
            return pass("the hint shows only without indices");
        } finally {
            retireIndex(c.server(), index);
        }
    }

    /** The white card of a layered index icon must be white on screen (it was about half as bright, 129 of 255). */
    private TestResult test_indexIconBrightness(TCtx c) throws Exception {
        String problem = click((GuiElement) field(c.view().getMarketList(), "indicesBtn"));
        if (problem != null) return fail(problem);
        int index = createIndex(c.server(), c.setup().market);
        try {
            GuiNode button = waitIndexButton(index);
            if (button == null) return fail("the new index never appeared in the list");
            Gui.hover(0, 0); // no hover highlight or tooltip over the icon
            int[] window = Gui.onClient(() -> {
                var w = Minecraft.getInstance().getWindow();
                return new int[]{w.getWidth(), w.getHeight(), w.getGuiScaledWidth()};
            });
            // the current window size and GUI scale, so the node position stays valid
            var scene = new Screenshots.Scene(window[0], window[1], Gui.guiScale(), 6000, false);
            double px = (double) window[0] / window[2];
            var crop = new java.awt.Rectangle((int) (button.x() * px), (int) (button.y() * px),
                    (int) (button.width() * px), (int) (button.height() * px));
            var image = javax.imageio.ImageIO.read(Screenshots.take("stockmarket/test/index-icon.png", scene, crop).toFile());
            int white = 0;
            for (int y = 0; y < image.getHeight(); y++)
                for (int x = 0; x < image.getWidth(); x++) {
                    int rgb = image.getRGB(x, y);
                    if ((rgb >> 16 & 0xFF) >= 235 && (rgb >> 8 & 0xFF) >= 235 && (rgb & 0xFF) >= 235) white++;
                }
            // about a third of the picture is the white of the card; at half brightness no pixel counts
            int needed = image.getWidth() * image.getHeight() / 6;
            if (white < needed)
                return fail("only " + white + " white pixels in the index icon, expected at least " + needed + " (icon drawn too dark?)");
            return pass(white + " white pixels in the layered index icon");
        } finally {
            retireIndex(c.server(), index);
        }
    }

    /** A stored-enchantment book of the client's world. */
    private static ItemStack book(net.minecraft.resources.ResourceKey<net.minecraft.world.item.enchantment.Enchantment> key, int level) {
        return Gui.onClient(() -> {
            var holder = Minecraft.getInstance().level.registryAccess()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT).get(key).orElseThrow();
            ItemStack stack = new ItemStack(Items.ENCHANTED_BOOK);
            var m = new net.minecraft.world.item.enchantment.ItemEnchantments.Mutable(net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
            m.set(holder, level);
            stack.set(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS, m.toImmutable());
            return stack;
        });
    }

    private ItemID itemId(ItemStack stack) {
        return await(Gui.onClient(() -> ItemID.getOrRegisterFromItemStackClientSide(stack)), WAIT_MS);
    }

    private static String openManagement(String tabKey) {
        Gui.onClient(ManagementScreen::openScreen);
        if (!Gui.waitUntil(() -> ClientCompat.screen() instanceof ManagementScreen, OPEN_TICKS))
            return "the manage screen did not open";
        Gui.waitTicks(SETTLE_TICKS);
        if (tabKey != null) {
            Gui.click(translate(tabKey));
            Gui.waitTicks(SETTLE_TICKS);
        }
        return null;
    }

    private static String translate(String key) {
        return Gui.onClient(() -> Component.translatable(key).getString());
    }

    /** Create Index → "+ Add item" (an enchanted book) → "Create manually" → Create gives that book a market. */
    private TestResult test_manualMarketItemData(Ctx2 c) throws Exception {
        ItemStack target = book(net.minecraft.world.item.enchantment.Enchantments.BANE_OF_ARTHROPODS, 4);
        ItemID id = itemId(target);
        ItemID plain = itemId(new ItemStack(Items.ENCHANTED_BOOK));
        var markets = backend().MARKET_MANAGER.getSync();
        if (await(c.server().submit(() -> markets.marketExists(id)), WAIT_MS)) return skip("the book already has a market");
        boolean hadPlain = await(c.server().submit(() -> markets.marketExists(plain)), WAIT_MS);
        try {
            String problem = openManagement("gui.stockmarket.index_admin.tab_create_index");
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            problem = clickText(translate("gui.stockmarket.index_admin.create.add_item"));
            if (problem != null) return fail(problem);
            Gui.click(Gui.find(n -> n.visible() && n.handle() instanceof TextBox, "item search field"));
            Gui.type("bane of arthropods iv");
            Gui.waitTicks(10);
            Gui.click(Gui.find(n -> n.visible() && n.handle() instanceof ItemView v
                    && ItemStack.isSameItemSameComponents(v.getItemStack(), target), "the Bane of Arthropods IV book"));
            Gui.waitTicks(SETTLE_TICKS);
            problem = clickText(translate("gui.stockmarket.index_admin.create.row.manual"));
            if (problem != null) return fail(problem);
            problem = clickText(translate("gui.stockmarket.index_admin.manual.create"));
            if (problem != null) return fail(problem);
            if (!waitServer(c.server(), () -> markets.marketExists(id)))
                return fail("no market for the enchanted book (plain book market: "
                        + await(c.server().submit(() -> markets.marketExists(plain)), WAIT_MS) + ")");
            if (!hadPlain && await(c.server().submit(() -> markets.marketExists(plain)), WAIT_MS))
                return fail("a market for the plain enchanted book was created too");
            // the dialog must also find that market again for a client-made copy of the book, or it reports a missing market
            if (!Gui.waitUntil(() -> id.equals(net.kroia.stockmarket.screen.index.IndexClient.marketOf(target)), OPEN_TICKS))
                return fail("the Create Index tab does not find the book's new market");
            return pass("the manual market belongs to the enchanted book");
        } finally {
            discardScreen();
            await(c.server().submit(() -> {
                if (markets.marketExists(id)) markets.deleteMarket(id);
                if (!hadPlain && markets.marketExists(plain)) markets.deleteMarket(plain);
            }), WAIT_MS);
        }
    }

    /** SM-551: the maintenance box acts without Save, and a later Save keeps the market's state. */
    private TestResult test_maintenanceAtOnce(Ctx2 c) throws Exception {
        ItemID id = c.setup().market;
        var client = StockMarketModBackend.getClientInstances();
        if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, SETTLE_TICKS))
            Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
        if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, DATA_TICKS))
            return fail("the client does not know the fixture market");
        String problem = openManagement(null);
        if (problem != null) return fail(problem);
        show(() -> new MarketManagementScreen((ManagementScreen) ClientCompat.screen(), id));
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        Object widget = field(Gui.onClient(() -> ClientCompat.screen()), "marketSettingsWidget");
        if (!Gui.waitUntil(() -> field(widget, "savedFormState") != null, DATA_TICKS)) return fail("the settings never arrived");
        CheckBox box = (CheckBox) field(widget, "maintenanceCheckBox");
        java.util.function.Supplier<net.kroia.stockmarket.stockmarket.market.MarketSettings> settings =
                () -> backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings(); // read anew each time: a Save may replace the object

        problem = click(box);
        if (problem != null) return fail(problem);
        if (!waitServer(c.server(), () -> settings.get().maintenance)) return fail("maintenance not set without Save");

        TextBox maxOrder = (TextBox) field(widget, "maxOrderTextBox");
        Button save = (Button) field(widget, "applyButton");
        Gui.onClient(() -> maxOrder.setText("1234"));
        scrollIntoList(save);
        problem = click(save);
        if (problem != null) return fail(problem);
        if (!waitServer(c.server(), () -> settings.get().maxOrderVolume == 1234)) return fail("Save did not store the max order size");
        if (!await(c.server().submit(() -> settings.get().maintenance), WAIT_MS)) return fail("Save changed maintenance back");

        // switched off elsewhere while the screen is open: the box follows, and Save does not switch it on again
        await(c.server().submit(() -> { settings.get().maintenance = false; return null; }), WAIT_MS);
        if (!Gui.waitUntil(() -> !box.isChecked(), DATA_TICKS)) return fail("the box does not follow the server");
        Gui.onClient(() -> maxOrder.setText("4321"));
        problem = click(save);
        if (problem != null) return fail(problem);
        if (!waitServer(c.server(), () -> settings.get().maxOrderVolume == 4321)) return fail("the second Save did not arrive");
        return assertFalse("Save sent the old maintenance state", await(c.server().submit(() -> settings.get().maintenance), WAIT_MS));
    }

    private static final String SUBSCRIBE_CATEGORY = "GuiTestSubscribe";

    private void saveSubscribeCategory(MarketPreset... presets) {
        await(Gui.onClient(() -> StockMarketModBackend.getClientInstances().PRESET_MANAGER
                .saveCategoryAsync(new MarketPresetCategory(SUBSCRIBE_CATEGORY, new ArrayList<>(List.of(presets))))), WAIT_MS);
    }

    private void deleteSubscribeCategory() {
        await(Gui.onClient(() -> StockMarketModBackend.getClientInstances().PRESET_MANAGER
                .deleteCategoryAsync(SUBSCRIBE_CATEGORY)), WAIT_MS);
    }

    /** @return the stored "ignore plugin autosubscribe" flag of the test category's preset */
    private boolean storedIgnore() {
        return await(Gui.onClient(() -> StockMarketModBackend.getClientInstances().PRESET_MANAGER.getCategoriesAsync()), WAIT_MS)
                .stream().filter(p -> p.getCategory().equals(SUBSCRIBE_CATEGORY))
                .findFirst().orElseThrow().getPresets().get(0).isIgnorePluginAutosubscribe();
    }

    /** SM-551: in the preset editor a checked box stores "do not ignore", an unchecked one "ignore". */
    private TestResult test_presetAutosubscribeBox(Ctx2 c) throws Exception {
        try {
            saveSubscribeCategory(new MarketPreset("minecraft:dead_bush", null, 10f, 100f));
            String problem = openManagement("gui.stockmarket.management_screen.tab_presets");
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object editor = field(Gui.onClient(() -> ClientCompat.screen()), "presetEditorTab");
            Button category = categoryButton(editor, SUBSCRIBE_CATEGORY);
            if (category == null) return fail("the test category is not listed");
            scrollIntoList(category);
            problem = click(category);
            if (problem != null) return fail(problem);
            ListView rows = (ListView) field(editor, "itemGridView");
            for (boolean checked : new boolean[]{false, true}) {
                Gui.waitTicks(SETTLE_TICKS);
                Object row = Gui.onClient(() -> rows.getChilds().get(0));
                CheckBox box = (CheckBox) field(row, "autosubscribeCheckBox");
                if (box.isChecked() == checked) return fail("the box does not show the stored flag");
                problem = click(box);
                if (problem != null) return fail(problem);
                problem = click((Button) field(editor, "saveButton"));
                if (problem != null) return fail(problem);
                Gui.waitTicks(SETTLE_TICKS);
                if (storedIgnore() == checked) return fail("box " + (checked ? "checked" : "unchecked") + " stored ignore=" + checked);
            }
            return pass("checked stores ignore=false, unchecked ignore=true");
        } finally {
            discardScreen();
            deleteSubscribeCategory();
        }
    }

    private static Button categoryButton(Object tab, String name) {
        return Gui.onClient(() -> ((List<?>) field(tab, "categoryButtons")).stream().map(b -> (Button) b)
                .filter(b -> b.getText().equals(name)).findFirst().orElse(null));
    }

    /** SM-551: Create Markets has no box; its "Plugins subscribe automatically" value is the inverse of the flag. */
    private TestResult test_createMarketsAutosubscribe(Ctx2 c) throws Exception {
        try {
            saveSubscribeCategory(new MarketPreset("minecraft:dead_bush", null, 10f, 100f, true, false),
                    new MarketPreset("minecraft:cobweb", null, 10f, 100f, true, true));
            String problem = openManagement("gui.stockmarket.create_market_tab.title");
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object tab = field(Gui.onClient(() -> ClientCompat.screen()), "createMarketTab");
            Button category = categoryButton(tab, SUBSCRIBE_CATEGORY);
            if (category == null) return fail("the test category is not listed");
            scrollIntoList(category);
            problem = click(category);
            if (problem != null) return fail(problem);
            problem = click((Button) field(tab, "selectAllButton"));
            if (problem != null) return fail(problem);
            Gui.waitTicks(SETTLE_TICKS);
            ListView selected = (ListView) field(tab, "selectedItemsView");
            List<String> values = Gui.onClient(() -> selected.getChilds().stream()
                    .map(e -> ((Label) field(e, "autosubValueLabel")).getText()).sorted().toList());
            if (values.size() != 2) return skip("one of the test items already has a market");
            return assertEquals("one on, one off",
                    java.util.stream.Stream.of(translate("gui.stockmarket.create_market_tab.on"),
                            translate("gui.stockmarket.create_market_tab.off")).sorted().toList(), values);
        } finally {
            discardScreen();
            deleteSubscribeCategory();
        }
    }

    /** SM-551: the manual market dialog starts checked and stores the inverse of its box. */
    private TestResult test_manualAutosubscribeBox(Ctx2 c) throws Exception {
        var markets = backend().MARKET_MANAGER.getSync();
        ItemStack[] stacks = {new ItemStack(Items.DEAD_BUSH), new ItemStack(Items.COBWEB)};
        List<ItemID> created = new ArrayList<>();
        try {
            String problem = openManagement(null);
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            ManagementScreen parent = (ManagementScreen) Gui.onClient(() -> ClientCompat.screen());
            for (int i = 0; i < stacks.length; i++) {
                ItemStack stack = stacks[i];
                boolean ignore = i == 1;
                ItemID id = itemId(stack);
                if (await(c.server().submit(() -> markets.marketExists(id)), WAIT_MS)) return skip("a test item already has a market");
                created.add(id);
                boolean[] done = {false};
                Gui.onClient(() -> ClientCompat.setScreen(new ManualMarketDialog(parent, stack, ok -> done[0] = true)));
                Gui.waitTicks(SETTLE_TICKS);
                Object dialog = Gui.onClient(() -> ClientCompat.screen());
                CheckBox box = (CheckBox) field(dialog, "autoSubscribe");
                if (!box.isChecked()) return fail("the box does not start checked");
                if (ignore) {
                    problem = click(box);
                    if (problem != null) return fail(problem);
                }
                problem = clickText(translate("gui.stockmarket.index_admin.manual.create"));
                if (problem != null) return fail(problem);
                if (!Gui.waitUntil(() -> done[0], DATA_TICKS)) return fail("the dialog did not finish");
                boolean stored = await(c.server().submit(() -> backend().MARKET_MANAGER.getServerMarketManager()
                        .getServerMarket(id).getSettings().ignorePluginAutosubscribe), WAIT_MS);
                if (stored != ignore) return fail("box " + (ignore ? "unchecked" : "checked") + " stored ignore=" + stored);
            }
            return pass("checked stores ignore=false, unchecked ignore=true");
        } finally {
            discardScreen();
            await(c.server().submit(() -> {
                for (ItemID id : created)
                    if (markets.marketExists(id)) markets.deleteMarket(id);
            }), WAIT_MS);
        }
    }

    /** SM-551: the display setup's Save is greyed until a market is chosen. */
    private TestResult test_displaySave(Ctx2 c) {
        ItemID id = c.setup().market;
        for (ItemID chosen : new ItemID[]{null, id}) {
            boolean interactive = Gui.onClient(() -> new DisplayConfigScreen(net.minecraft.core.BlockPos.ZERO,
                    StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART, chosen, null).getSaveButton().isInteractive());
            if (interactive != (chosen != null))
                return fail(chosen == null ? "Save is clickable without a market" : "Save is not clickable with a market");
        }
        return pass("Save needs a market");
    }

    // ── SM-550: questions and unsaved changes ────────────────────────────────

    /** @return true once a question is open; false if none opened within {@link #SETTLE_TICKS} */
    private static boolean questionOpen() {
        return Gui.waitUntil(() -> ClientCompat.screen() instanceof QuestionScreen, SETTLE_TICKS);
    }

    /** Presses a button of the open question by its ModUtilities word ("cancel", "save", "discard"). */
    private static String answer(String word) {
        Object question = currentScreen();
        String problem = clickText(translate("gui.modutilities." + word));
        if (problem == null && !Gui.waitUntil(() -> ClientCompat.screen() != question, DATA_TICKS))
            problem = "'" + word + "' did not close the question";
        return problem;
    }

    /** "Unsaved changes" has no Cancel button: Escape stays on the screen. */
    private static String stay() {
        Gui.key(Keys.ESCAPE);
        return Gui.waitUntil(() -> !(ClientCompat.screen() instanceof QuestionScreen), DATA_TICKS) ? null : "Escape did not close the question";
    }

    /** Opens a screen built on the client thread and waits for its first layout, like {@link Gui#open}. */
    private static void show(java.util.function.Supplier<net.minecraft.client.gui.screens.Screen> screen) {
        Gui.onClient(() -> ClientCompat.setScreen(screen.get()));
        Gui.waitTicks(1);
    }

    /** Like {@link Gui#waitUntil}, for a condition that runs on the test thread (it asks the server or uses Gui). */
    private static boolean poll(java.util.function.BooleanSupplier condition) {
        for (int i = 0; i < DATA_TICKS; i++) {
            if (condition.getAsBoolean()) return true;
            Gui.waitTicks(1);
        }
        return condition.getAsBoolean();
    }

    /** Teardown: drops the screen without the unsaved question a changed one would ask (SM-550). */
    private static void discardScreen() {
        Gui.onClient(() -> ClientCompat.setScreen(null));
    }

    private static void closeScreen() {
        Gui.onClient(() -> ClientCompat.screen().onClose());
    }

    private static Object currentScreen() {
        return Gui.onClient(() -> ClientCompat.screen());
    }

    /** Market settings: closing asks only with unsaved changes; Cancel keeps them, Discard drops, Save stores. */
    private TestResult test_unsavedMarketSettings(Ctx2 c) throws Exception {
        ItemID id = c.setup().market;
        var client = StockMarketModBackend.getClientInstances();
        if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, SETTLE_TICKS))
            Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
        if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, DATA_TICKS))
            return fail("the client does not know the fixture market");
        java.util.function.LongSupplier stored = () -> await(c.server().submit(() ->
                backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings().maxOrderVolume), WAIT_MS);
        long before = stored.getAsLong();
        try {
            String problem = openManagement(null);
            if (problem != null) return fail(problem);
            Object management = currentScreen();
            for (String choice : new String[]{null, "discard", "save"}) {
                show(() -> new MarketManagementScreen((ManagementScreen) management, id));
                if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
                Object screen = currentScreen();
                Object widget = field(screen, "marketSettingsWidget");
                if (!Gui.waitUntil(() -> field(widget, "savedFormState") != null, DATA_TICKS)) return fail("the settings never arrived");
                if (choice == null) {
                    closeScreen();
                    if (questionOpen()) return fail("asked although nothing was changed");
                    continue;
                }
                TextBox maxOrder = (TextBox) field(widget, "maxOrderTextBox");
                Gui.onClient(() -> maxOrder.setText("2468"));
                closeScreen();
                if (!questionOpen()) return fail("closed with unsaved changes without asking");
                problem = stay();
                if (problem != null) return fail(problem);
                if (currentScreen() != screen || !"2468".equals(Gui.onClient(maxOrder::getText))) return fail("Cancel lost the edit");
                closeScreen();
                if (!questionOpen()) return fail("no question the second time");
                problem = answer(choice);
                if (problem != null) return fail(problem);
                if (!Gui.waitUntil(() -> ClientCompat.screen() == management, DATA_TICKS)) return fail(choice + " did not close");
                if (choice.equals("save")) {
                    if (stored.getAsLong() != 2468) return fail("Save did not store");
                } else if (stored.getAsLong() != before) return fail("Discard stored the edit");
            }
            return pass("asks only with changes; Cancel, Discard and Save do what they say");
        } finally {
            discardScreen();
        }
    }

    /** SM-550: "reset net flow" acts at once and must not drop a value typed beside it. */
    private TestResult test_resetKeepsEdits(Ctx2 c) throws Exception {
        ItemID id = c.setup().market;
        var client = StockMarketModBackend.getClientInstances();
        if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, SETTLE_TICKS))
            Gui.onClient(() -> { client.MARKET_MANAGER.requestMarkets(); });
        if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(id) != null, DATA_TICKS))
            return fail("the client does not know the fixture market");
        try {
            await(c.server().submit(() -> {
                backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).setNetPlayerItemFlow(5_000_000L);
                return null;
            }), WAIT_MS);
            String problem = openManagement(null);
            if (problem != null) return fail(problem);
            Object management = currentScreen();
            show(() -> new MarketManagementScreen((ManagementScreen) management, id));
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object widget = field(currentScreen(), "marketSettingsWidget");
            if (!Gui.waitUntil(() -> field(widget, "savedFormState") != null, DATA_TICKS)) return fail("the settings never arrived");
            TextBox maxOrder = (TextBox) field(widget, "maxOrderTextBox");
            Gui.onClient(() -> maxOrder.setText("2468"));
            Label flow = (Label) field(widget, "netFlowValueLabel");
            String shownFlow = Gui.onClient(flow::getText);
            problem = click((Button) field(widget, "resetNetFlowButton"));
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> !shownFlow.equals(flow.getText()), DATA_TICKS)) return fail("the net flow was not reset");
            return assertEquals("the typed max order volume", "2468", Gui.onClient(maxOrder::getText));
        } finally {
            discardScreen();
        }
    }

    /** SM-550: the switches of the index settings act at once and must not drop a typed name. */
    private TestResult test_indexSwitchKeepsName(Ctx2 c) throws Exception {
        int index = createIndex(c.server(), c.setup().market);
        try {
            String problem = openManagement(null);
            if (problem != null) return fail(problem);
            Object management = currentScreen();
            show(() -> new IndexSettingsScreen((ManagementScreen) management, index));
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object screen = currentScreen();
            TextBox name = (TextBox) field(screen, "nameBox");
            if (!Gui.waitUntil(() -> field(screen, "info") != null, DATA_TICKS)) return fail("the index never arrived");
            CheckBox box = (CheckBox) field(screen, "maintenance");
            Object shown = field(screen, "info");
            Gui.onClient(() -> name.setText("Typed name"));
            problem = click(box);
            if (problem != null) return fail(problem);
            // the reload after the server's answer replaces the shown info
            if (!Gui.waitUntil(() -> field(screen, "info") != null && field(screen, "info") != shown, DATA_TICKS))
                return fail("no reload after the switch");
            return assertEquals("the typed name", "Typed name", Gui.onClient(name::getText));
        } finally {
            discardScreen();
            retireIndex(c.server(), index);
        }
    }

    /** SM-550: "Save" in the close question; the reload's late answer must not subscribe the closed screen again. */
    private TestResult test_indexSaveOnClose(Ctx2 c) throws Exception {
        ItemID leg = c.setup().market;
        var client = StockMarketModBackend.getClientInstances();
        int index = createIndex(c.server(), leg);
        try {
            String problem = openManagement(null);
            if (problem != null) return fail(problem);
            Object management = currentScreen();
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getMarket(leg) != null, DATA_TICKS))
                return fail("the client does not know the fixture market");
            Object market = Gui.onClient(() -> client.MARKET_MANAGER.getMarket(leg));
            int before = (Integer) Gui.onClient(() -> field(market, "streamSubscriberCount"));
            show(() -> new IndexSettingsScreen((ManagementScreen) management, index));
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object screen = currentScreen();
            if (!Gui.waitUntil(() -> field(screen, "info") != null, DATA_TICKS)) return fail("the index never arrived");
            TextBox name = (TextBox) field(screen, "nameBox");
            Gui.onClient(() -> name.setText("GuiTestIndexSaved"));
            closeScreen();
            if (!questionOpen()) return fail("closed with a typed name without asking");
            problem = answer("save");
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> ClientCompat.screen() == management, DATA_TICKS)) return fail("Save did not close");
            // answers come in order: once this one is here, the screen's late LIST answer was handled
            await(Gui.onClient(() -> IndexClient.list(ItemID.INVALID_ID)), WAIT_MS);
            return assertEquals("subscribers of the leg market", before,
                    (Integer) Gui.onClient(() -> field(market, "streamSubscriberCount")));
        } finally {
            discardScreen();
            retireIndex(c.server(), index);
        }
    }

    /** SM-550: a deleted template does not stay selected when the editor keeps its edits. */
    private TestResult test_templateDeleteWithEdits(Ctx2 c) throws Exception {
        net.kroia.stockmarket.stockmarket.market.preset.IndexPreset template =
                new net.kroia.stockmarket.stockmarket.market.preset.IndexPreset();
        template.name = "GuiTestTemplate2";
        template.legs.add(new net.kroia.stockmarket.stockmarket.market.preset.IndexPreset.Leg("minecraft:stone", 1));
        try {
            await(Gui.onClient(() -> IndexClient.presets(IndexPresetRequest.Kind.SAVE, template)), WAIT_MS);
            String problem = openManagement("gui.stockmarket.index_admin.tab_create_index");
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object tab = field(currentScreen(), "createIndexTab");
            java.util.function.Supplier<Button> button = () -> ((java.util.Map<?, ?>) field(tab, "templateButtons")) // client thread only
                    .values().stream().map(b -> (Button) b).filter(b -> b.getText().equals(template.name)).findFirst().orElse(null);
            if (!Gui.waitUntil(() -> button.get() != null, DATA_TICKS)) return fail("the template is not listed");
            scrollIntoList(Gui.onClient(button::get));
            problem = click(Gui.onClient(button::get));
            if (problem != null) return fail(problem);
            TextBox name = (TextBox) field(tab, "nameBox");
            Gui.onClient(() -> name.setText("Typed name"));
            problem = click((Button) field(tab, "deleteTemplate"));
            if (problem == null && !questionOpen()) problem = "deleted without asking";
            if (problem == null) problem = clickText(translate("gui.stockmarket.index_admin.delete.action"));
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> button.get() == null, DATA_TICKS)) return fail("the template was not deleted");
            if (field(tab, "selectedTemplate") != null) return fail("the deleted template stays selected");
            return assertEquals("the typed name", "Typed name", Gui.onClient(name::getText));
        } finally {
            discardScreen();
            await(Gui.onClient(() -> IndexClient.presets(IndexPresetRequest.Kind.DELETE, template)), WAIT_MS);
        }
    }

    /** SM-550: Save closes only once the block shows the setup; a refused save keeps the screen open. */
    /** @return the text ModUtilities' notice currently holds, or null */
    private static Object noticeText() {
        return Gui.onClient(() -> {
            try {
                var message = net.kroia.modutilities.gui.ScreenNotice.class.getDeclaredField("message");
                message.setAccessible(true);
                return message.get(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private TestResult test_displayRefusedSave(Ctx2 c) throws Exception {
        ItemID id = c.setup().market;
        try {
            // no display block at this position, so the server drops the packet
            show(() -> new DisplayConfigScreen(net.minecraft.core.BlockPos.ZERO,
                    StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART, id, id));
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object screen = currentScreen();
            Button save = ((DisplayConfigScreen) screen).getSaveButton();
            String problem = click(save);
            if (problem != null) return fail(problem);
            // Save is locked until the screen gives up on the block's update
            if (!Gui.waitUntil(save::isClickable, 10 * DATA_TICKS)) return fail("Save stays locked after the refusal");
            if (currentScreen() != screen) return fail("the screen closed although nothing was stored");
            // nothing differs from what the screen opened with, but the block never confirmed it
            if (!Gui.waitUntil(() -> save.getBackgroundColor() == net.kroia.modutilities.gui.GuiColors.UNSAVED, SETTLE_TICKS))
                return fail("Save is not amber after a refused save");
            if (noticeText() == null) return fail("no notice after the refused save");
            problem = click((Button) field(screen, "clearSecondButton")); // a change
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> save.getBackgroundColor() == net.kroia.modutilities.gui.GuiColors.UNSAVED, SETTLE_TICKS))
                return fail("Save does not mark unsaved changes");
            discardScreen();
            if (noticeText() != null) return fail("the screen's notice stays after the screen is gone");
            return pass("a refused save keeps the screen open, Save amber; the notice leaves with the screen");
        } finally {
            discardScreen();
        }
    }

    /**
     * SM-550: the server refuses (player out of reach), then stores the sent setup itself, which stands for a late
     * answer: a choice made meanwhile keeps the screen open; a match after the notice still closes it.
     */
    private TestResult test_displayLateSave(Ctx2 c) throws Exception {
        ItemID id = c.setup().market;
        var type = StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART;
        net.minecraft.core.BlockPos pos = Gui.onClient(() -> Minecraft.getInstance().player.blockPosition().above(20));
        var before = await(c.server().submit(() -> c.server().overworld().getBlockState(pos)), WAIT_MS);
        java.util.function.Consumer<ItemID> serverStores = second -> await(c.server().submit(() -> {
            if (c.server().overworld().getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity d) d.setConfig(type, id, second);
            return null;
        }), WAIT_MS);
        try {
            await(c.server().submit(() -> {
                c.server().overworld().setBlockAndUpdate(pos, net.kroia.stockmarket.minecraft.block.StockMarketBlocks.STOCKMARKET_DISPLAY_BLOCK.get()
                        .defaultBlockState().setValue(net.minecraft.world.level.block.HorizontalDirectionalBlock.FACING, net.minecraft.core.Direction.NORTH));
                return null;
            }), WAIT_MS);
            if (!Gui.waitUntil(() -> Minecraft.getInstance().level.getBlockEntity(pos) instanceof StockMarketDisplayBlockEntity, DATA_TICKS))
                return fail("the display did not reach the client");
            show(() -> new DisplayConfigScreen(pos, type, id, id));
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object screen = currentScreen();
            Button save = ((DisplayConfigScreen) screen).getSaveButton();

            // the choice changes while the save runs
            String problem = click(save);
            if (problem == null) problem = click((Button) field(screen, "clearSecondButton"));
            if (problem != null) return fail(problem);
            serverStores.accept(id);
            if (!Gui.waitUntil(save::isClickable, 10 * DATA_TICKS)) return fail("Save stays locked");
            if (!Gui.waitUntil(() -> (Long) field(screen, "sentAt") == 0, DATA_TICKS)) return fail("the sent setup never arrived");
            if (currentScreen() != screen) return fail("the newer choice was dropped");

            // the sent setup arrives after the notice
            problem = click(save);
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(save::isClickable, 10 * DATA_TICKS)) return fail("Save stays locked without an answer");
            if (currentScreen() != screen) return fail("closed without an answer");
            serverStores.accept(null);
            if (!Gui.waitUntil(() -> ClientCompat.screen() != screen, DATA_TICKS)) return fail("the late answer was ignored");
            if (questionOpen()) return fail("asked about a setup that is saved");
            return pass("a late answer counts and a newer choice survives it");
        } finally {
            discardScreen();
            await(c.server().submit(() -> { c.server().overworld().setBlockAndUpdate(pos, before); return null; }), WAIT_MS);
        }
    }

    /** SM-550: nothing is deleted until the dialog is confirmed; Cancel does nothing. */
    private TestResult test_indexDeleteAsks(Ctx2 c) throws Exception {
        int index = createIndex(c.server(), c.setup().market);
        java.util.function.BooleanSupplier exists = () -> await(c.server().submit(() ->
                manager().indices().all().stream().anyMatch(d -> d.id == index)), WAIT_MS);
        try {
            String problem = openManagement(null);
            if (problem != null) return fail(problem);
            Object management = currentScreen();
            IndexTrading.Info info = await(Gui.onClient(() -> IndexClient.list(ItemID.INVALID_ID)), WAIT_MS)
                    .stream().filter(i -> i.def().id == index).findFirst().orElse(null);
            if (info == null) return fail("the client does not get the new index");
            boolean[] deleted = {false};
            for (String key : new String[]{"cancel", "delete.action"}) {
                show(() -> new IndexDeleteDialog((ManagementScreen) management, info, () -> deleted[0] = true));
                if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
                if (!exists.getAsBoolean() || deleted[0]) return fail("deleted before any click");
                problem = clickText(translate("gui.stockmarket.index_admin." + key));
                if (problem != null) return fail(problem);
                if (key.equals("cancel") && !Gui.waitUntil(() -> !(ClientCompat.screen() instanceof IndexDeleteDialog), DATA_TICKS))
                    return fail("Cancel did not close the dialog");
                if (key.equals("cancel") && (!exists.getAsBoolean() || deleted[0])) return fail("Cancel deleted the index");
            }
            if (!Gui.waitUntil(() -> deleted[0], DATA_TICKS) || exists.getAsBoolean()) return fail("Delete did not delete");
            return pass("only Delete deletes the index");
        } finally {
            discardScreen();
            if (exists.getAsBoolean()) retireIndex(c.server(), index);
        }
    }

    /** SM-550: a template asks before it replaces typed values; deleting a template asks first. */
    private TestResult test_templateAsks(Ctx2 c) throws Exception {
        net.kroia.stockmarket.stockmarket.market.preset.IndexPreset template =
                new net.kroia.stockmarket.stockmarket.market.preset.IndexPreset();
        template.name = "GuiTestTemplate";
        template.legs.add(new net.kroia.stockmarket.stockmarket.market.preset.IndexPreset.Leg("minecraft:stone", 1));
        java.util.function.BooleanSupplier stored = () -> await(Gui.onClient(() ->
                IndexClient.presets(IndexPresetRequest.Kind.LIST, template)), WAIT_MS)
                .presets().stream().anyMatch(p -> p.name.equals(template.name));
        try {
            await(Gui.onClient(() -> IndexClient.presets(IndexPresetRequest.Kind.SAVE, template)), WAIT_MS);
            String problem = openManagement("gui.stockmarket.index_admin.tab_create_index");
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object tab = field(currentScreen(), "createIndexTab");
            java.util.function.Supplier<Button> button = () -> ((java.util.Map<?, ?>) field(tab, "templateButtons")) // client thread only
                    .values().stream().map(b -> (Button) b).filter(b -> b.getText().equals(template.name)).findFirst().orElse(null);
            if (!Gui.waitUntil(() -> button.get() != null, DATA_TICKS)) return fail("the template is not listed");
            TextBox name = (TextBox) field(tab, "nameBox");
            Gui.onClient(() -> name.setText("Typed name"));
            scrollIntoList(Gui.onClient(button::get));
            problem = click(Gui.onClient(button::get));
            if (problem != null) return fail(problem);
            if (!questionOpen()) return fail("the template replaced typed values without asking");
            problem = answer("cancel");
            if (problem != null) return fail(problem);
            if (!"Typed name".equals(Gui.onClient(name::getText))) return fail("Cancel lost the typed name");
            problem = click(Gui.onClient(button::get));
            if (problem == null) problem = clickText(translate("gui.stockmarket.index_admin.create.replace.action"));
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> !(ClientCompat.screen() instanceof QuestionScreen), DATA_TICKS)) return fail("Replace did not close the question");
            for (boolean confirm : new boolean[]{false, true}) {
                problem = click((Button) field(tab, "deleteTemplate"));
                if (problem != null) return fail(problem);
                if (!questionOpen() || !stored.getAsBoolean()) return fail("deleted without asking");
                problem = confirm ? clickText(translate("gui.stockmarket.index_admin.delete.action")) : answer("cancel");
                if (problem != null) return fail(problem);
                if (confirm ? !poll(() -> !stored.getAsBoolean()) : !stored.getAsBoolean())
                    return fail(confirm ? "Delete did not delete" : "Cancel deleted the template");
            }
            return pass("replacing and deleting ask first");
        } finally {
            discardScreen();
            await(Gui.onClient(() -> IndexClient.presets(IndexPresetRequest.Kind.DELETE, template)), WAIT_MS);
        }
    }

    /** Preset editor: leaving the tab asks only with unsaved edits. */
    private TestResult test_unsavedPresets(Ctx2 c) throws Exception {
        String createTab = translate("gui.stockmarket.create_market_tab.title");
        try {
            saveSubscribeCategory(new MarketPreset("minecraft:dead_bush", null, 10f, 100f));
            String problem = openManagement("gui.stockmarket.management_screen.tab_presets");
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object screen = currentScreen();
            Object editor = field(screen, "presetEditorTab");
            Button category = categoryButton(editor, SUBSCRIBE_CATEGORY);
            if (category == null) return fail("the test category is not listed");
            scrollIntoList(category);
            problem = click(category);
            if (problem != null) return fail(problem);
            ListView rows = (ListView) field(editor, "itemGridView");
            net.kroia.modutilities.gui.elements.TabElement tabs =
                    (net.kroia.modutilities.gui.elements.TabElement) field(screen, "tabElement");
            int presetIndex = Gui.onClient(tabs::getSelectedTab);
            Gui.click(createTab);
            if (questionOpen()) return fail("asked although nothing was changed");
            Gui.click(translate("gui.stockmarket.management_screen.tab_presets"));
            for (String choice : new String[]{"discard", "save"}) {
                if (!Gui.waitUntil(() -> !rows.getChilds().isEmpty(), DATA_TICKS)) return fail("no preset rows");
                Gui.waitTicks(1); // their first layout
                problem = click((CheckBox) field(Gui.onClient(() -> rows.getChilds().get(0)), "autosubscribeCheckBox"));
                if (problem != null) return fail(problem);
                Gui.click(createTab);
                if (!questionOpen()) return fail("left the tab with unsaved edits without asking");
                problem = stay();
                if (problem != null) return fail(problem);
                if (currentScreen() != screen || !Gui.onClient(() -> ((net.kroia.stockmarket.screen.PresetEditorTab) editor).isUnsaved()))
                    return fail("Cancel lost the edit");
                Gui.click(createTab);
                if (!questionOpen()) return fail("no question the second time");
                problem = answer(choice);
                if (problem != null) return fail(problem);
                // the tab changes only after the discard or the confirmed save
                if (!Gui.waitUntil(() -> tabs.getSelectedTab() != presetIndex, DATA_TICKS)) return fail(choice + " did not leave the tab");
                if (storedIgnore() != choice.equals("save")) return fail(choice + " stored ignore=" + storedIgnore());
                Gui.click(translate("gui.stockmarket.management_screen.tab_presets"));
                if (questionOpen()) return fail("asked on entering the tab");
            }
            return pass("asks only with edits; Cancel keeps, Discard drops, Save stores");
        } finally {
            discardScreen();
            deleteSubscribeCategory();
        }
    }

    /** "Maintenance all" and "End maintenance all" do nothing until confirmed. */
    private TestResult test_maintenanceAllAsks(Ctx2 c) throws Exception {
        ItemID id = c.setup().market;
        java.util.function.Supplier<net.kroia.stockmarket.stockmarket.market.MarketSettings> settings =
                () -> backend().MARKET_MANAGER.getServerMarketManager().getServerMarket(id).getSettings();
        try {
            String problem = openManagement(null);
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            String all = translate("gui.stockmarket.management_screen.general.maintenance_all_markets");
            String end = translate("gui.stockmarket.management_screen.general.end_maintenance_all_markets");
            problem = clickText(all);
            if (problem != null) return fail(problem);
            if (!questionOpen()) return fail("no question before maintenance of all markets");
            problem = answer("cancel");
            if (problem != null) return fail(problem);
            if (await(c.server().submit(() -> settings.get().maintenance), WAIT_MS)) return fail("Cancel started the maintenance");
            await(c.server().submit(() -> { settings.get().maintenance = true; return null; }), WAIT_MS);
            problem = clickText(end);
            if (problem != null) return fail(problem);
            if (!questionOpen()) return fail("no question before ending all maintenance");
            if (!await(c.server().submit(() -> settings.get().maintenance), WAIT_MS)) return fail("ended before the answer");
            problem = clickText(end);
            if (problem != null) return fail(problem);
            if (!waitServer(c.server(), () -> !settings.get().maintenance)) return fail("confirming did not end the maintenance");
            return pass("both ask first");
        } finally {
            discardScreen();
            await(c.server().submit(() -> { settings.get().maintenance = false; return null; }), WAIT_MS);
        }
    }

    /** The newspaper's Clear asks first. */
    private TestResult test_clearNewsAsks(Ctx2 c) throws Exception {
        java.util.function.LongSupplier cleared = () -> Gui.onClient(() ->
                net.kroia.stockmarket.util.StockMarketGuiElement.getPlayerPreferences().getNewsClearedBeforeMs());
        long before = cleared.getAsLong();
        try {
            Gui.onClient(net.kroia.stockmarket.screen.NewsScreen::openScreen);
            Gui.waitForScreen(net.kroia.stockmarket.screen.NewsScreen.class, OPEN_TICKS);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            String clear = translate("gui.stockmarket.news_screen.clear_button");
            String problem = clickText(clear);
            if (problem != null) return fail(problem);
            if (!questionOpen()) return fail("cleared without asking");
            problem = answer("cancel");
            if (problem != null) return fail(problem);
            if (cleared.getAsLong() != before) return fail("Cancel cleared the news");
            problem = clickText(clear);
            if (problem == null && !questionOpen()) problem = "no question the second time";
            if (problem == null) problem = clickText(clear);
            if (problem != null) return fail(problem);
            return assertTrue("confirming clears", poll(() -> cleared.getAsLong() > before));
        } finally {
            discardScreen();
            Gui.onClient(() -> {
                var prefs = net.kroia.stockmarket.util.StockMarketGuiElement.getPlayerPreferences();
                prefs.setNewsClearedBeforeMs(before);
                net.kroia.stockmarket.util.StockMarketGuiElement.updatePlayerPreferences(prefs);
            });
        }
    }

    /** Display setup: closing asks only when the choice was changed. */
    private TestResult test_unsavedDisplaySetup(Ctx2 c) {
        ItemID id = c.setup().market;
        try {
            for (boolean change : new boolean[]{false, true}) {
                show(() -> new DisplayConfigScreen(net.minecraft.core.BlockPos.ZERO,
                        StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART, id, id));
                if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
                if (change) {
                    String problem = click((Button) field(currentScreen(), "clearSecondButton"));
                    if (problem != null) return fail(problem);
                }
                closeScreen();
                if (questionOpen() != change) return fail(change ? "closed a changed setup without asking" : "asked without a change");
                if (change) {
                    String problem = answer("discard");
                    if (problem != null) return fail(problem);
                    if (!Gui.waitUntil(() -> !(ClientCompat.screen() instanceof DisplayConfigScreen), DATA_TICKS))
                        return fail("Discard did not close");
                }
            }
            return pass("asks only after a change");
        } finally {
            discardScreen();
        }
    }

    private static List<String> createMarketCategories() {
        Object screen = Gui.onClient(() -> ClientCompat.screen());
        return Gui.onClient(() -> ((List<?>) field(field(screen, "createMarketTab"), "categoryButtons")).stream()
                .map(b -> ((Button) b).getText()).toList());
    }

    private static boolean waitCategories(Predicate<List<String>> condition) {
        for (int i = 0; i < 30; i++) {
            if (condition.test(createMarketCategories())) return true;
            Gui.waitTicks(5);
        }
        return false;
    }

    /** Enters a name in the Preset Editor after one of its category buttons was clicked. */
    private static String enterCategoryName(Object editor, String buttonKey, String name) {
        String problem = clickText(translate("gui.stockmarket.preset_editor_tab." + buttonKey));
        if (problem != null) return problem;
        TextBox box = (TextBox) field(editor, "categoryNameInput");
        Gui.onClient(() -> box.setText(name));
        problem = clickText(translate("gui.stockmarket.preset_editor_tab.confirm"));
        Gui.waitTicks(SETTLE_TICKS);
        return problem;
    }

    /** Renaming and deleting a preset category shows in Create Markets without reopening the screen. */
    private TestResult test_categoryChangesShown(Ctx2 c) throws Exception {
        String first = "GuiTestCat", second = "GuiTestCatRenamed";
        String createTab = translate("gui.stockmarket.create_market_tab.title");
        String presetTab = translate("gui.stockmarket.management_screen.tab_presets");
        try {
            String problem = openManagement("gui.stockmarket.management_screen.tab_presets");
            if (problem != null) return fail(problem);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Object editor = field(Gui.onClient(() -> ClientCompat.screen()), "presetEditorTab");
            problem = enterCategoryName(editor, "new_category", first);
            if (problem != null) return fail(problem);
            Gui.click(createTab);
            if (!waitCategories(n -> n.contains(first))) return fail("new category not in Create Markets: " + createMarketCategories());

            Gui.click(presetTab);
            problem = enterCategoryName(editor, "rename", second);
            if (problem != null) return fail(problem);
            Gui.click(createTab);
            if (!waitCategories(n -> n.contains(second) && !n.contains(first)))
                return fail("rename not shown in Create Markets: " + createMarketCategories());

            Gui.click(presetTab);
            Gui.waitTicks(5);
            // SM-550: Delete asks; Cancel keeps the category
            String delete = translate("gui.stockmarket.preset_editor_tab.delete");
            problem = clickText(delete);
            if (problem != null) return fail(problem);
            if (!questionOpen()) return fail("deleted without asking");
            problem = answer("cancel");
            if (problem != null) return fail(problem);
            Gui.click(createTab);
            if (!waitCategories(n -> n.contains(second))) return fail("Cancel deleted the category");
            Gui.click(presetTab);
            Gui.waitTicks(5);
            problem = clickText(delete);
            if (problem == null && !questionOpen()) problem = "no question the second time";
            if (problem == null) problem = clickText(delete);
            if (problem != null) return fail(problem);
            Gui.waitTicks(SETTLE_TICKS);
            Gui.click(createTab);
            if (!waitCategories(n -> !n.contains(second))) return fail("deleted category still in Create Markets");
            return pass("Create Markets follows rename and delete");
        } finally {
            discardScreen();
            for (String name : new String[]{first, second})
                await(Gui.onClient(() -> StockMarketModBackend.getClientInstances().PRESET_MANAGER.deleteCategoryAsync(name)), WAIT_MS);
        }
    }

    private static NewsAdminRequest.EventDetails newsEvent(String id, String headline, ItemID market, String item) {
        return new NewsAdminRequest.EventDetails(id, true, false, false, 0, 1f,
                new LinkedHashMap<>(Map.of("en_us", headline)), new LinkedHashMap<>(), 0, 0, 1.2, 10, 10, "ramp", 5,
                List.of(new NewsAdminRequest.EventDetails.MarketImpact(market.getShort(), item, 1f)));
    }

    private static List<String> newsRows() {
        return Gui.findAll(n -> n.visible() && "EventDefRow".equals(n.type())).stream()
                .map(n -> String.valueOf(field(n.handle(), "headline"))).toList();
    }

    /** Replaces the text of the filter box by typing, as a player does. */
    private static void typeFilter(TextBox box, String text) {
        GuiNode n = node(box);
        Gui.click(n);
        int length = Gui.onClient(() -> box.getText().length());
        for (int i = 0; i < length; i++) Gui.key(Keys.RIGHT);
        for (int i = 0; i < length; i++) Gui.key(Keys.BACKSPACE);
        Gui.type(text);
        Gui.waitTicks(5);
    }

    /** Scrolls the list that holds the element so the element's row is at the top. */
    private static void scrollIntoList(GuiElement element) {
        Gui.onClient(() -> {
            GuiElement row = element;
            GuiElement parent = row.getParent();
            while (parent != null && !(parent instanceof ListView)) {
                if (!(parent.getParent() instanceof ListView)) row = parent;
                parent = parent.getParent();
            }
            if (parent instanceof ListView list) list.setScrollOffset(row.getTop());
        });
        Gui.waitTicks(5);
    }

    /**
     * The real news settings screen (Manage Plugins → News → All events) with two injected event definitions:
     * typing "dust" finds the redstone event by its displayed name, "sharpness" the book event by its enchantment.
     */
    @SuppressWarnings("unchecked")
    private TestResult test_newsFilter(Ctx2 c) throws Exception {
        ItemID redstone = itemId(new ItemStack(Items.REDSTONE));
        ItemID sharpness = itemId(book(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS, 5));
        if (!Gui.waitUntil(() -> !redstone.getStack().isEmpty() && !sharpness.getStack().isEmpty(), OPEN_TICKS))
            return fail("the client does not know the test items");
        String problem = openManagement(null);
        if (problem != null) return fail(problem);
        if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
        problem = clickText(translate("gui.stockmarket.management_screen.plugins.manage"));
        if (problem != null) return fail(problem);
        Predicate<GuiNode> newsEntry = n -> "PluginEntryWidget".equals(n.type())
                && field(n.handle(), "pluginGuiElement") instanceof NewsPluginGuiElement;
        for (int i = 0; i < 20 && Gui.findAll(newsEntry).isEmpty(); i++) Gui.waitTicks(10);
        if (Gui.findAll(newsEntry).isEmpty()) return skip("no news plugin instance in this world");
        Object entry = Gui.findAll(newsEntry).get(0).handle();
        Object news = field(entry, "pluginGuiElement");
        Button open = (Button) field(entry, "openPluginScreenButton");
        scrollIntoList(open);
        problem = click(open);
        if (problem != null) return fail(problem);
        Gui.waitTicks(SETTLE_TICKS);
        problem = clickText(translate("gui.stockmarket.news_plugin.tab_all_events"));
        if (problem != null) Gui.click(translate("gui.stockmarket.news_plugin.tab_all_events")); // a tab title, not a Button
        List<?> loaded = (List<?>) field(news, "allEventDetails");
        if (!Gui.waitUntil(() -> !loaded.isEmpty(), OPEN_TICKS)) return fail("the news definitions never arrived");

        Gui.onClient(() -> {
            var subscribed = (Map<Short, ItemID>) field(news, "subscribedMarketsByShort");
            subscribed.put(redstone.getShort(), redstone);
            subscribed.put(sharpness.getShort(), sharpness);
            try {
                var refresh = NewsPluginGuiElement.class.getDeclaredMethod("refreshEventDetails", List.class);
                refresh.setAccessible(true);
                refresh.invoke(news, List.of(newsEvent("gui_test_a", "Event A", redstone, "minecraft:redstone"),
                        newsEvent("gui_test_b", "Event B", sharpness, "minecraft:enchanted_book")));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        Gui.waitTicks(10);
        TextBox filter = (TextBox) field(field(news, "allEventsTab"), "filterField");
        if (node(filter) == null) return fail("the filter box is not on screen");
        if (!List.of("Event A", "Event B").equals(newsRows())) return fail("unfiltered rows: " + newsRows());
        typeFilter(filter, "dust"); // "Redstone Dust"; the id is minecraft:redstone
        if (!List.of("Event A").equals(newsRows())) return fail("rows for 'dust': " + newsRows());
        typeFilter(filter, "sharpness");
        if (!List.of("Event B").equals(newsRows())) return fail("rows for 'sharpness': " + newsRows());
        typeFilter(filter, "zzzz");
        if (!newsRows().isEmpty()) return fail("rows for 'zzzz': " + newsRows());
        return pass("the filter finds events by displayed item name and by enchantment");
    }

    /** Reads a private field, also an inherited one. */
    private static Object field(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
                // inherited: look in the superclass
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        throw new IllegalStateException("no field " + name + " in " + target.getClass().getName());
    }
}
