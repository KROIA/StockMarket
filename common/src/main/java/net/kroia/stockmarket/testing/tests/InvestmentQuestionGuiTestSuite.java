package net.kroia.stockmarket.testing.tests;

import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.screen.investment.InvestmentAdminScreen;
import net.kroia.stockmarket.screen.investment.InvestmentSettingsScreen;
import net.kroia.stockmarket.screen.uiElements.OrderHistoryPanel;
import net.kroia.stockmarket.stockmarket.marketmanager.PlayerPreferences;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.kroia.testkit.gui.GuiNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.UUID;

/**
 * SM-550 (R4, R10): the questions of the investment screens and the trade screen's order history: unsaved changes ask
 * (not when nothing changed), Save and Discard do what they say, and "Clear" does nothing until confirmed.
 * Client suite, registered on the client only (DevBootstrap).
 */
public class InvestmentQuestionGuiTestSuite extends TestSuite {

    private static final int OPEN_TICKS = 200;
    private static final long WAIT_MS = 10_000;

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
        addTest("settings_unsaved_question_cancel_discard_reload", this::test_settingsUnsaved);
        addTest("settings_unsaved_save_closes_only_after_success", this::test_settingsSave);
        addTest("admin_queued_changes_ask_before_closing", this::test_adminUnsaved);
        addTest("clear_order_history_asks_first", this::test_clearHistory);
        addTest("admin_changed_account_greys_out_save", this::test_adminChangedAccount);
        addTest("admin_late_answer_does_not_reopen_the_screen", this::test_adminLateAnswer);
    }

    private TestResult test_settingsUnsaved() {
        return withSettings(server -> {
            InvestmentSettingsScreen screen = openSettings();
            if (screen == null) return fail("investment settings never loaded");
            Gui.onClient(screen::onClose);
            Gui.waitTicks(3);
            if (screen() != null) return fail("closing without changes asked or did not close");

            screen = openSettings();
            if (screen == null) return fail("investment settings never loaded");
            InvestmentSettingsScreen s = screen;
            String before = Gui.onClient(() -> s.getGlobalLeverageBox().getText());
            Gui.onClient(() -> s.getGlobalLeverageBox().setText("1, 7"));
            Gui.key(GLFW.GLFW_KEY_ESCAPE);
            if (question() == null) return fail("Esc with changes did not ask");
            Gui.key(GLFW.GLFW_KEY_ESCAPE);
            Gui.waitTicks(3);
            if (screen() != s || !"1, 7".equals(s.getGlobalLeverageBox().getText())) return fail("Esc on the question lost the screen or the edit");

            String problem = clickText(Component.translatable("gui.stockmarket.investment.settings.reload").getString());
            if (problem != null) return fail(problem);
            QuestionScreen q = question();
            if (q == null) return fail("Reload with changes did not ask");
            problem = click(q.getWindow().getOptionButton()); // Discard
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> before.equals(s.getGlobalLeverageBox().getText()), OPEN_TICKS)) return fail("Discard did not reload");

            Gui.onClient(() -> s.getGlobalLeverageBox().setText("1, 7"));
            Gui.onClient(s::onClose);
            q = question();
            if (q == null) return fail("closing with changes did not ask");
            problem = click(q.getWindow().getOptionButton());
            if (problem != null) return fail(problem);
            if (screen() != null) return fail("Discard did not close the screen");
            String stored = await(server.submit(() -> StockMarketModBackend.getServerInstances().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get()), WAIT_MS);
            return assertTrue("Discard changed the server's leverage list to " + stored, !stored.contains("7"));
        });
    }

    private TestResult test_settingsSave() {
        return withSettings(server -> {
            InvestmentSettingsScreen screen = openSettings();
            if (screen == null) return fail("investment settings never loaded");
            Gui.onClient(() -> screen.getGlobalLeverageBox().setText("x"));
            Gui.onClient(screen::onClose);
            QuestionScreen q = question();
            if (q == null) return fail("closing with changes did not ask");
            String problem = click(q.getWindow().getActionButton()); // Save
            if (problem != null) return fail(problem);
            Gui.waitTicks(10);
            if (screen() != screen) return fail("a refused save closed the screen");

            Gui.onClient(() -> screen.getGlobalLeverageBox().setText("1, 7"));
            Gui.onClient(screen::onClose);
            q = question();
            if (q == null) return fail("closing with changes did not ask");
            problem = click(q.getWindow().getActionButton());
            if (problem != null) return fail(problem);
            if (!Gui.waitUntil(() -> ClientCompat.screen() == null, OPEN_TICKS)) return fail("Save did not close the screen: " + screen.getStatusText());
            String stored = await(server.submit(() -> StockMarketModBackend.getServerInstances().SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get()), WAIT_MS);
            return assertTrue("saved leverage list is " + stored, stored.contains("7"));
        });
    }

    /** Nothing is sent: the changes are only queued, and the confirmation of Save is cancelled. */
    private TestResult test_adminUnsaved() {
        if (StockMarketModBackend.getClientInstances() == null) return skip("not in a world");
        try {
            Gui.onClient(() -> ClientCompat.setScreen(new InvestmentAdminScreen(-1, null)));
            InvestmentAdminScreen screen = Gui.waitForScreen(InvestmentAdminScreen.class, OPEN_TICKS);
            if (screen == null) return fail("investment admin screen did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            Gui.onClient(screen::onClose);
            Gui.waitTicks(3);
            if (screen() != null) return fail("closing without changes asked or did not close");

            Gui.onClient(() -> ClientCompat.setScreen(screen));
            Gui.waitTicks(3);
            String problem = clickText(Component.translatable("gui.stockmarket.investment.admin.pay_out").getString());
            if (problem != null) return fail(problem);
            Gui.key(GLFW.GLFW_KEY_ESCAPE);
            if (question() == null) return fail("Esc with a queued change did not ask");
            Gui.key(GLFW.GLFW_KEY_ESCAPE);
            Gui.waitTicks(3);
            if (screen() != screen || screen.getQueuedActions().size() != 1) return fail("Esc on the question lost the queue");

            problem = click(screen.getSaveButton());
            if (problem != null) return fail(problem);
            QuestionScreen confirm = question();
            if (confirm == null) return fail("Save did not ask to confirm the queued changes");
            problem = click(confirm.getWindow().getCancelButton());
            if (problem != null) return fail(problem);
            if (screen() != screen || screen.getQueuedActions().size() != 1) return fail("Cancel on the confirmation lost the queue");

            Gui.onClient(screen::onClose);
            QuestionScreen q = question();
            if (q == null) return fail("closing with a queued change did not ask");
            problem = click(q.getWindow().getOptionButton()); // Discard
            if (problem != null) return fail(problem);
            return assertTrue("Discard closes the screen and drops the queue",
                    screen() == null && screen.getQueuedActions().isEmpty());
        } finally {
            Gui.onClient(() -> ClientCompat.setScreen(null)); // no question left behind
        }
    }

    /** Once the account changed, "Save" of the question would be refused and drop the queue: it cannot be clicked. */
    private TestResult test_adminChangedAccount() {
        if (StockMarketModBackend.getClientInstances() == null) return skip("not in a world");
        try {
            Gui.onClient(() -> ClientCompat.setScreen(new InvestmentAdminScreen(-1, null)));
            InvestmentAdminScreen screen = Gui.waitForScreen(InvestmentAdminScreen.class, OPEN_TICKS);
            if (screen == null) return fail("investment admin screen did not open");
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            String problem = clickText(Component.translatable("gui.stockmarket.investment.admin.pay_out").getString());
            if (problem != null) return fail(problem);
            Gui.onClient(() -> {
                try {
                    var changed = InvestmentAdminScreen.class.getDeclaredField("changedSinceLoad");
                    changed.setAccessible(true);
                    changed.setBoolean(screen, true);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                screen.onClose();
            });
            QuestionScreen q = question();
            if (q == null) return fail("closing with a queued change did not ask");
            return assertTrue("Save is greyed out after the account changed", !q.getWindow().getActionButton().isInteractive());
        } finally {
            Gui.onClient(() -> ClientCompat.setScreen(null));
        }
    }

    /** A refused save answering after the player left shows no notice (which would bring the screen back). */
    private TestResult test_adminLateAnswer() {
        if (StockMarketModBackend.getClientInstances() == null) return skip("not in a world");
        Gui.onClient(() -> {
            InvestmentAdminScreen left = new InvestmentAdminScreen(-1, null);
            try {
                var onSaved = InvestmentAdminScreen.class.getDeclaredMethod("onSaved",
                        net.kroia.stockmarket.networking.request.InvestmentAdminRequest.OutputData.class, boolean.class);
                onSaved.setAccessible(true);
                onSaved.invoke(left, null, false); // no answer = failed
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        Gui.waitTicks(3);
        return assertTrue("no notice over the game after the screen was left", screen() == null);
    }

    /** The order history panel alone on a screen. */
    private static final class Host extends StockMarketGuiScreen {
        private final OrderHistoryPanel panel = new OrderHistoryPanel();

        private Host() {
            super(Component.literal("order history test"));
            addElement(panel);
        }

        @Override
        protected void updateLayout(net.kroia.modutilities.gui.Gui gui) {
            panel.setBounds(0, 0, getWidth() / 2, getHeight() / 2);
        }
    }

    private TestResult test_clearHistory() {
        if (StockMarketModBackend.getClientInstances() == null) return skip("not in a world");
        long before = Gui.onClient(() -> StockMarketGuiElement.getPlayerPreferences().getOrderHistoryClearedBeforeMs());
        try {
            setCleared(0);
            Host host = Gui.onClient(() -> {
                Host h = new Host();
                ClientCompat.setScreen(h);
                return h;
            });
            Gui.waitTicks(3);
            if (Gui.findAll(n -> n.handle() instanceof GuiElement).isEmpty()) return skip("needs the ModUtilities GuiLocator");
            for (boolean confirm : new boolean[]{false, true}) {
                String problem = click(host.panel.getClearButton());
                if (problem != null) return fail(problem);
                QuestionScreen q = question();
                if (q == null) return fail("Clear did not ask");
                if (cleared() != 0) return fail("Clear acted before the answer");
                problem = click(confirm ? q.getWindow().getActionButton() : q.getWindow().getCancelButton());
                if (problem != null) return fail(problem);
                if (screen() != host) return fail("the question did not return to the screen");
                if (!confirm && cleared() != 0) return fail("Cancel cleared the history");
            }
            return assertTrue("confirming clears the history", cleared() > 0);
        } finally {
            setCleared(before);
            Gui.onClient(() -> ClientCompat.setScreen(null));
        }
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private interface SettingsTest {
        TestResult run(MinecraftServer server);
    }

    /** Integrated server, operator and StockMarket admin (the settings request needs both); restores the leverage list. */
    private TestResult withSettings(SettingsTest test) {
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer)");
        StockMarketModBackend.ServerInstances srv = StockMarketModBackend.getServerInstances();
        if (srv == null || srv.MARKET_MANAGER.isSlave()) return skip("investments are master only");
        if (StockMarketModBackend.getClientInstances() == null) return skip("not in a world");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        boolean op = await(server.submit(() -> net.kroia.modutilities.PermissionCompat.hasPermission(
                server.getPlayerList().getPlayer(self), net.kroia.stockmarket.util.StockMarketPermissions.FALLBACK_LEVEL)), WAIT_MS);
        if (!op) return skip("the player has no operator level 2 (cheats off)");
        boolean wasAdmin = await(server.submit(() -> srv.MARKET_MANAGER.getSync().isStockmarketAdmin(self)), WAIT_MS);
        String leverage = await(server.submit(() -> srv.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get()), WAIT_MS);
        try {
            if (!wasAdmin) await(server.submit(() -> srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, true)), WAIT_MS);
            return test.run(server);
        } finally {
            Gui.onClient(() -> ClientCompat.setScreen(null));
            await(server.submit(() -> {
                srv.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set(leverage);
                if (!wasAdmin) srv.MARKET_MANAGER.getSync().setStockmarketAdminMode(self, false);
                return null;
            }), WAIT_MS);
        }
    }

    private static InvestmentSettingsScreen openSettings() {
        Gui.onClient(() -> ClientCompat.setScreen(new InvestmentSettingsScreen(null)));
        InvestmentSettingsScreen screen = Gui.waitForScreen(InvestmentSettingsScreen.class, OPEN_TICKS);
        return screen != null && Gui.waitUntil(screen::isLoaded, OPEN_TICKS) ? screen : null;
    }

    private static Screen screen() {
        return Gui.onClient(() -> ClientCompat.screen());
    }

    private static QuestionScreen question() {
        Gui.waitTicks(3);
        return screen() instanceof QuestionScreen q ? q : null;
    }

    /** Clicks a widget as a player does, then waits for the deferred answer; returns a problem text or null. */
    private static String click(GuiElement element) {
        List<GuiNode> found = Gui.findAll(n -> n.visible() && n.handle() == element);
        if (found.isEmpty()) return "widget not on screen: " + (element instanceof Button b ? b.getText() : element);
        Gui.click(found.get(0));
        Gui.waitTicks(3);
        return null;
    }

    private static String clickText(String text) {
        List<GuiNode> found = Gui.findAll(n -> n.visible() && n.handle() instanceof Button b && text.equals(b.getText()));
        if (found.isEmpty()) return "no button '" + text + "'";
        Gui.click(found.get(0));
        Gui.waitTicks(3);
        return null;
    }

    private static long cleared() {
        return Gui.onClient(() -> StockMarketGuiElement.getPlayerPreferences().getOrderHistoryClearedBeforeMs());
    }

    private static void setCleared(long ms) {
        Gui.onClient(() -> {
            PlayerPreferences prefs = StockMarketGuiElement.getPlayerPreferences();
            prefs.setOrderHistoryClearedBeforeMs(ms);
            StockMarketGuiElement.updatePlayerPreferences(prefs);
        });
    }
}
