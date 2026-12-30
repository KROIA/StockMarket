package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.networking.request.ModSettingsRequest;
import net.kroia.stockmarket.pluginsystem.plugins.NewsPlugin;
import net.kroia.stockmarket.pluginsystem.plugins.screen.NewsPluginGuiElement;
import net.kroia.stockmarket.pluginsystem.screen.PluginGuiElement;
import net.kroia.stockmarket.screen.ModSettingsScreen;
import net.kroia.stockmarket.screen.PluginManagementScreen;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketPermissions;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * SM-550/SM-551 on the client (sp only, the settings are edited on the integrated server): search and unsaved
 * question of the Mod Settings, the unsaved question of a plugin form and the questions before deleting a plugin
 * and stopping all news.
 */
public class SettingsScreensGuiTestSuite extends TestSuite {

    private static final int OPEN_TICKS = 200; // upper limit: the server can stall for 5 s
    private static final long WAIT_MS = 10_000;
    private static final String PORT = "Integrations.WEB_INTERFACE_PORT"; // unused while the web interface is off

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.SETTINGS_GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("mod_settings_search_keeps_hidden_values", () -> asAdmin(this::test_search));
        addTest("mod_settings_refused_load_shows_nothing_to_save", () -> asAdmin(this::test_refused));
        addTest("mod_settings_unsaved_question", () -> asAdmin(this::test_unsaved));
        addTest("plugin_delete_and_stop_all_ask_first", () -> asAdmin(this::test_dangerous));
        addTest("plugin_form_unsaved_question", () -> asAdmin(this::test_pluginForm));
        addTest("news_market_switch_keeps_scheduler_edits", () -> asAdmin(this::test_marketSwitch));
        addTest("plugin_list_answer_after_close", () -> asAdmin(this::test_lateList));
        addTest("news_scheduler_edits_survive_list_rebuild", () -> asAdmin(this::test_rebuild));
        addTest("plugin_form_boxes_keep_the_margin", () -> asAdmin(this::test_formMargin));
        addTest("apply_all_message_names_the_save_button", () -> asAdmin(this::test_saveWord));
    }

    /** Waits for a condition that is checked on the client thread (so it must not call {@link Gui} itself). */
    private static boolean wait(BooleanSupplier onClient) {
        return Gui.waitUntil(onClient, OPEN_TICKS);
    }

    /**
     * Whether the settings list shows the row: the search removes hidden elements from their parents, which for a
     * row inside a hidden section is the section itself, not the row. Client thread only.
     */
    private static boolean shown(ModSettingsScreen screen, String key) {
        GuiElement element = screen.getRow(key);
        while (element != null && element != screen.getSettingsList())
            element = element.getParent();
        return element != null;
    }

    /**
     * The requests of these screens need operator level 2 and the StockMarket admin flag (an earlier suite may have
     * taken the flag away), on the integrated master server. The flag is restored afterwards.
     */
    private TestResult asAdmin(java.util.function.Supplier<TestResult> test) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer)");
        var srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("needs the integrated master server");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        boolean op = await(server.submit(() -> PermissionCompat.hasPermission(
                server.getPlayerList().getPlayer(self), StockMarketPermissions.FALLBACK_LEVEL)), WAIT_MS);
        if (!op) return skip("the player has no operator level 2 (cheats off)");
        boolean wasAdmin = await(server.submit(() -> srv.MARKET_MANAGER.getSync().isStockmarketAdmin(self)), WAIT_MS);
        setAdmin(true);
        try {
            return test.get();
        } finally {
            setAdmin(wasAdmin);
        }
    }

    private void setAdmin(boolean admin) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        await(server.submit(() -> StockMarketModBackend.getServerInstances().MARKET_MANAGER.getSync()
                .setStockmarketAdminMode(self, admin)), WAIT_MS);
    }

    private static int serverPort() {
        return StockMarketModBackend.getServerInstances().SERVER_SETTINGS.INTEGRATIONS.WEB_INTERFACE_PORT.get();
    }

    private static ModSettingsScreen openSettings() {
        Gui.onClient(() -> ModSettingsScreen.open(null));
        ModSettingsScreen screen = Gui.waitForScreen(ModSettingsScreen.class, OPEN_TICKS);
        if (!wait(screen::isLoaded))
            throw new IllegalStateException("the settings did not load: " + Gui.onClient(screen::getStatusText));
        return screen;
    }

    private static void setPort(ModSettingsScreen screen, String port) {
        Gui.onClient(() -> screen.getTextBox(PORT).setText(port));
    }

    /** Presses the question's action ("Save", "Delete"), option ("Discard") or cancel button with the mouse. */
    private static boolean answer(java.util.function.Function<QuestionScreen, GuiElement> button) {
        if (!wait(() -> ClientCompat.screen() instanceof QuestionScreen q && button.apply(q).getWidth() > 0))
            return false;
        QuestionScreen question = (QuestionScreen) Gui.screen();
        GuiElement element = Gui.onClient(() -> button.apply(question));
        Gui.click(Gui.find(n -> n.handle() == element, "question button"));
        return true;
    }

    /** Drops whatever screen is up, without the unsaved question. */
    private static void discard() {
        Gui.onClient(() -> ClientCompat.setScreen(null));
    }

    /** Closes the plugin screen (ends its streams) with its edits dropped. */
    private static void discard(PluginManagementScreen screen) {
        Gui.onClient(() -> {
            screen.forms().forEach(PluginGuiElement::discardChanges);
            screen.onClose();
        });
        discard();
    }

    /** Saves {@code port} through the screen (restores the test's change) and leaves no screen open. */
    private void restorePort(int port) {
        try {
            ModSettingsScreen screen = openSettings();
            setPort(screen, String.valueOf(port));
            Gui.onClient(screen::onClose);
            if (serverPort() != port) answer(q -> q.getWindow().getActionButton());
            wait(() -> ClientCompat.screen() != screen);
        } finally {
            discard();
        }
    }

    private TestResult test_search() {
        int before = serverPort();
        int changed = before == 45123 ? 45124 : 45123;
        try {
            ModSettingsScreen screen = openSettings();
            setPort(screen, String.valueOf(changed));
            Gui.onClient(() -> screen.getSettings().setSearch(Component.translatable(
                    "gui.stockmarket.mod_settings_screen.setting.Utilities.LOGGING_ENABLE_DEBUG").getString()));
            if (!wait(() -> !shown(screen, PORT)))
                return fail("a row that does not match the search is still shown");
            TestResult r = assertTrue("the matching row is shown", Gui.onClient(() ->
                    shown(screen, "Utilities.LOGGING_ENABLE_DEBUG")));
            if (!r.passed()) return r;
            r = assertTrue("the hidden row's edit still counts", Gui.onClient(screen::isDirty));
            if (!r.passed()) return r;
            Gui.onClient(screen::onClose);
            if (!answer(q -> q.getWindow().getActionButton())) return fail("no unsaved question for a hidden row");
            if (!wait(() -> ClientCompat.screen() == null)) return fail("Save did not close the screen");
            return assertEquals("the hidden row's value reached the server", changed, serverPort());
        } finally {
            restorePort(before);
        }
    }

    private TestResult test_refused() {
        setAdmin(false); // asAdmin restores the flag
        try {
            Gui.onClient(() -> ModSettingsScreen.open(null));
            ModSettingsScreen screen = Gui.waitForScreen(ModSettingsScreen.class, OPEN_TICKS);
            String loading = Component.translatable("gui.stockmarket.mod_settings_screen.status.loading").getString();
            if (!wait(() -> !screen.getStatusText().equals(loading))) return fail("the refusal never arrived");
            TestResult r = assertTrue("no settings, Save or Defaults to use", Gui.onClient(() ->
                    !screen.getSettings().isEnabled() && !screen.getApplyButton().isClickable()
                            && !screen.getDefaultsButton().isClickable()));
            if (!r.passed()) return r;
            var answer = await(StockMarketModBackend.getServerInstances().NETWORKING.MOD_SETTINGS_REQUEST
                    .handleOnMasterServer(new ModSettingsRequest.InputData(ModSettingsRequest.Action.GET, ""), "", null), WAIT_MS);
            r = assertEquals("the server sends the reason as a lang key",
                    ModSettingsRequest.REASON + "no_permission", answer.message());
            if (!r.passed()) return r;
            r = assertTrue("the screen shows it translated", Gui.onClient(() -> screen.getStatusText()
                    .equals(Component.translatable(ModSettingsRequest.REASON + "no_permission").getString())
                    && !screen.getStatusText().startsWith("gui.")));
            if (!r.passed()) return r;
            Gui.onClient(() -> screen.getSettings().setSearch("zzz")); // reads every row, the item ones have no value
            Gui.close();
            return assertTrue("closes without a question", Gui.screen() == null);
        } finally {
            discard();
        }
    }

    private TestResult test_unsaved() {
        int before = serverPort();
        int changed = before == 45123 ? 45124 : 45123;
        try {
            openSettings();
            Gui.close();
            TestResult r = assertTrue("no question without a change", Gui.screen() == null);
            if (!r.passed()) return r;

            ModSettingsScreen screen = openSettings();
            setPort(screen, String.valueOf(changed));
            Gui.close();
            if (!wait(() -> ClientCompat.screen() instanceof QuestionScreen)) return fail("no unsaved question on close");
            Gui.close(); // Escape on the question: stay, nothing saved or discarded
            if (!wait(() -> ClientCompat.screen() == screen)) return fail("Escape did not return to the settings");
            r = assertTrue("Escape keeps the edit", Gui.onClient(screen::isDirty));
            if (!r.passed()) return r;
            Gui.close();
            if (!answer(q -> q.getWindow().getOptionButton())) return fail("no unsaved question the second time");
            if (!wait(() -> ClientCompat.screen() == null)) return fail("Discard did not close the screen");
            return assertEquals("Discard saves nothing", before, serverPort());
        } finally {
            restorePort(before);
        }
    }

    private static PluginManagementScreen openPlugins() {
        Gui.onClient(() -> ClientCompat.setScreen(new PluginManagementScreen(null)));
        PluginManagementScreen screen = Gui.waitForScreen(PluginManagementScreen.class, OPEN_TICKS);
        wait(() -> !screen.entries().isEmpty()); // the screen requests the list itself; a second request would
        return screen;                          // rebuild the forms again under the test's feet
    }

    private static NewsPluginGuiElement newsForm(PluginManagementScreen screen) {
        return Gui.onClient(() -> (NewsPluginGuiElement) screen.forms().stream()
                .filter(f -> f instanceof NewsPluginGuiElement).findFirst().orElse(null));
    }

    private TestResult test_dangerous() {
        var client = StockMarketModBackend.getClientInstances();
        PluginManagementScreen screen = openPlugins();
        try {
            NewsPluginGuiElement news = newsForm(screen);
            if (news == null) return skip("the world has no news plugin");
            Gui.onClient(news::onStopAllClicked);
            if (!answer(q -> q.getWindow().getCancelButton())) return fail("Stop all did not ask");
            if (!wait(() -> ClientCompat.screen() == screen)) return fail("Cancel did not return");

            // a plugin of its own to delete
            int count = Gui.onClient(() -> screen.entries().size());
            List<UUID> old = Gui.onClient(() -> screen.entries().stream().map(e -> e.getInstanceID()).toList());
            String type = Gui.onClient(() -> screen.entries().get(0).getPluginTypeID());
            await(Gui.onClient(() -> client.PLUGIN_MANAGER.requestCreatePlugin(type)), WAIT_MS);
            Gui.onClient(screen::refreshPluginList);
            if (!wait(() -> screen.entries().size() == count + 1)) return fail("the test plugin was not created");
            UUID created = Gui.onClient(() -> screen.entries().stream().map(e -> e.getInstanceID())
                    .filter(id -> !old.contains(id)).findFirst().orElseThrow());
            try {
                Runnable delete = () -> screen.entries().stream()
                        .filter(e -> e.getInstanceID().equals(created)).findFirst().orElseThrow().onDeleteClicked();
                Gui.onClient(delete);
                if (!answer(q -> q.getWindow().getCancelButton())) return fail("Delete did not ask");
                if (!wait(() -> ClientCompat.screen() == screen)) return fail("Cancel did not return");
                TestResult r = assertEquals("nothing deleted after Cancel", count + 1,
                        await(Gui.onClient(() -> client.PLUGIN_MANAGER.requestPluginList()), WAIT_MS).size());
                if (!r.passed()) return r;
                Gui.onClient(delete);
                if (!answer(q -> q.getWindow().getActionButton())) return fail("Delete did not ask again");
                if (!wait(() -> screen.entries().size() == count)) return fail("the confirmed delete did nothing");
                return pass("delete and stop all ask first");
            } finally {
                await(Gui.onClient(() -> client.PLUGIN_MANAGER.requestDeletePlugin(created)), WAIT_MS);
            }
        } finally {
            discard(screen);
        }
    }

    private TestResult test_pluginForm() {
        var client = StockMarketModBackend.getClientInstances();
        List<ItemID> markets = Gui.onClient(() -> client.MARKET_MANAGER.getAvailableMarkets());
        if (markets.isEmpty()) return skip("the world has no market");
        PluginManagementScreen screen = openPlugins();
        PluginGuiElement<NewsPlugin.Settings, ?> second = null;
        NewsPlugin.Settings[] original = new NewsPlugin.Settings[1];
        try {
            PluginGuiElement<NewsPlugin.Settings, ?> form = shownNewsForm(screen, markets.get(0));
            if (form == null) return skip("the world has no news plugin");
            TestResult r = assertTrue("a shown form is not unsaved", !Gui.onClient(form::hasUnsavedChanges));
            if (!r.passed()) return r;
            Gui.onClient(() -> form.editForm(s -> original[0] = s)); // reads the saved values
            Runnable edit = () -> form.editForm(s -> new NewsPlugin.Settings(!s.newsEnabled(), s.sensitivity()));

            Gui.onClient(edit);
            Gui.close();
            if (!answer(q -> q.getWindow().getOptionButton())) return fail("no unsaved question for the plugin form");
            PluginManagementScreen first = screen;
            if (!wait(() -> ClientCompat.screen() != first
                    && !(ClientCompat.screen() instanceof QuestionScreen)))
                return fail("Discard did not close the screen");
            r = assertTrue("Discard put the saved values back", !Gui.onClient(form::hasUnsavedChanges));
            if (!r.passed()) return r;

            screen = openPlugins();
            second = shownNewsForm(screen, markets.get(0));
            PluginGuiElement<NewsPlugin.Settings, ?> saved = second;
            Gui.onClient(() -> saved.editForm(s -> new NewsPlugin.Settings(!s.newsEnabled(), s.sensitivity())));
            Gui.close();
            if (!answer(q -> q.getWindow().getActionButton())) return fail("no unsaved question the second time");
            PluginManagementScreen again = screen;
            return assertTrue("Save closed after the server confirmed", wait(() ->
                    ClientCompat.screen() != again
                            && !(ClientCompat.screen() instanceof QuestionScreen)));
        } finally {
            if (second != null) { // the market's saved setting goes back to what it was
                PluginGuiElement<NewsPlugin.Settings, ?> saved = second;
                Gui.onClient(() -> saved.editForm(s -> original[0]));
                await(Gui.onClient(saved::saveChanges), WAIT_MS);
            }
            discard(screen);
        }
    }

    private TestResult test_marketSwitch() {
        var client = StockMarketModBackend.getClientInstances();
        List<ItemID> markets = Gui.onClient(() -> client.MARKET_MANAGER.getAvailableMarkets());
        if (markets.size() < 2) return skip("needs two markets");
        PluginManagementScreen screen = openPlugins();
        try {
            PluginGuiElement<NewsPlugin.Settings, ?> form = shownNewsForm(screen, markets.get(0));
            if (form == null) return skip("the world has no news plugin");
            NewsPluginGuiElement news = newsForm(screen);
            Gui.onClient(() -> news.typeSchedulerMin("987654"));
            Gui.onClient(() -> form.editForm(s -> new NewsPlugin.Settings(!s.newsEnabled(), s.sensitivity())));
            Gui.onClient(() -> news.chooseMarket(markets.get(1)));
            if (!answer(q -> q.getWindow().getOptionButton())) return fail("no unsaved question on the market switch");
            if (!wait(() -> ClientCompat.screen() == screen)) return fail("Discard did not return");
            return assertTrue("the scheduler edit survived Discard", Gui.onClient(news::hasSchedulerEdits));
        } finally {
            discard(screen);
        }
    }

    private TestResult test_lateList() {
        PluginManagementScreen screen = openPlugins();
        try {
            int count = Gui.onClient(() -> screen.entries().size());
            if (count == 0) return skip("the world has no plugin");
            Gui.close();
            Gui.onClient(() -> screen.rebuildPluginList(List.of())); // an answer arriving now
            return assertEquals("a closed screen is not rebuilt", count, Gui.onClient(() -> screen.entries().size()));
        } finally {
            discard();
        }
    }

    private TestResult test_rebuild() {
        PluginManagementScreen screen = openPlugins();
        try {
            NewsPluginGuiElement news = newsForm(screen);
            if (news == null) return skip("the world has no news plugin");
            Gui.onClient(() -> news.typeSchedulerMin("987654"));
            Gui.onClient(screen::refreshPluginList); // what toggling a plugin does
            if (!wait(() -> screen.forms().stream().noneMatch(f -> f == news))) return fail("the list was not rebuilt");
            NewsPluginGuiElement rebuilt = newsForm(screen);
            TestResult r = assertTrue("still unsaved", Gui.onClient(rebuilt::hasSchedulerEdits));
            if (!r.passed()) return r;
            return assertEquals("the typed value is still shown", "987654", Gui.onClient(rebuilt::getSchedulerMinText));
        } finally {
            discard(screen);
        }
    }

    private TestResult test_formMargin() {
        PluginManagementScreen screen = openPlugins();
        try {
            // the inline forms once they are laid out: no text box reaches into the right margin
            wait(() -> screen.forms().stream().anyMatch(f -> f.getWidth() > 0));
            List<String> touching = Gui.onClient(() -> screen.forms().stream()
                    .filter(f -> f.getWidth() > 0 && !f.needsCustomScreen())
                    .filter(f -> f.getChilds().stream().anyMatch(c -> c instanceof TextBox
                            && c.getRight() > f.getWidth() - StockMarketGuiElement.padding))
                    .map(f -> f.getClass().getSimpleName()).toList());
            return assertEquals("forms whose boxes touch the frame", List.of(), touching);
        } finally {
            discard(screen);
        }
    }

    private TestResult test_saveWord() {
        String prefix = "gui.stockmarket.mod_settings_screen.";
        return assertTrue("the message names the Save button", Gui.onClient(() ->
                Component.translatable(prefix + "apply_all_max_order.confirm_message", "1", "1").getString()
                        .contains(Component.translatable(prefix + "apply").getString())));
    }

    /** The news form of the screen showing {@code market}, or null if the world has no news plugin. */
    @SuppressWarnings("unchecked")
    private static PluginGuiElement<NewsPlugin.Settings, ?> shownNewsForm(PluginManagementScreen screen, ItemID market) {
        PluginGuiElement<NewsPlugin.Settings, ?> form =
                (PluginGuiElement<NewsPlugin.Settings, ?>) (PluginGuiElement<?, ?>) newsForm(screen);
        if (form != null) Gui.onClient(() -> form.setActiveMarket(market));
        return form;
    }
}
