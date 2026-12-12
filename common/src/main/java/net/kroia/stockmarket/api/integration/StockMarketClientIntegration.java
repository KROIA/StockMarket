package net.kroia.stockmarket.api.integration;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.networking.packet.OpenTradeScreenPacket;
import net.kroia.stockmarket.screen.widgets.DisplayCandlestickChart;
import org.jetbrains.annotations.NotNull;

/**
 * Client-side integration entry points for other mods (SM-313), e.g. BankSystem's company screen.
 * <p>
 * <b>Reflection contract:</b> BankSystem has no compile dependency on StockMarket and calls this class
 * by reflection, by name. The class name, the method names and their signatures must never change.
 * <p>
 * All methods are <b>client thread only</b> (the render thread, e.g. from a screen's button handler or
 * {@code init()}). Unlike {@link IStockMarketIntegration} (server thread, bank master), these work on
 * any client: on a slave server too, through the player's own server and client market cache.
 */
public final class StockMarketClientIntegration {

    private StockMarketClientIntegration() {}

    /**
     * Opens the StockMarket trade screen with {@code market} selected, without the StockMarket block.
     * The server still checks every order.
     * <ul>
     *   <li>Returns {@code false} and sends nothing if the client market cache has no market for
     *       {@code market}: no market exists, it was deleted, this slave cannot resolve its item, the
     *       master was down when the player joined, or the player is not in a world.</li>
     *   <li>Otherwise sends a request to the player's own server and returns {@code true}. That server
     *       opens the screen the same way as the block: a slave without a master link refuses and
     *       the player gets the "not connected" chat message instead. A closed market or one under
     *       maintenance opens normally and shows its banner.</li>
     * </ul>
     * Client thread only.
     *
     * @param market the market to show (the company share item for BankSystem)
     * @return true if the request was sent; the screen opens when the server answers
     */
    public static boolean openTradeScreen(@NotNull ItemID market) {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null || client.MARKET_MANAGER == null || client.MARKET_MANAGER.getMarket(market) == null)
            return false;
        OpenTradeScreenPacket.send(market);
        return true;
    }

    private static volatile boolean investmentEnabled, investmentAdmin;
    private static long lastProbeMs;

    /** Asks the master (at most every 5 s) whether the feature is on (every player, SM-486) and whether the player is an admin. */
    private static void probeInvestmentAdmin() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        long now = System.currentTimeMillis();
        if (client == null || client.NETWORKING == null || now - lastProbeMs < 5000) return;
        lastProbeMs = now;
        client.NETWORKING.INVESTMENT_ADMIN_REQUEST.sendRequestToServer(
                net.kroia.stockmarket.networking.request.InvestmentAdminRequest.InputData.get(-1)).thenAccept(out -> {
            investmentAdmin = out != null && out.status() == net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status.OK;
            investmentEnabled = out != null && out.enabled();
        });
    }

    /**
     * SM-433: whether the investment feature is on, for BankSystem's "Investments" button and the trade screen's
     * Investments tab (SM-486, valid for every player, not only admins). The value comes from the
     * master with the last probe (SM-443); the first call after joining answers false and starts the probe, so the
     * button shows from the next screen on.
     *
     * @return true when the feature is on
     */
    public static boolean isInvestmentEnabled() {
        probeInvestmentAdmin();
        return investmentEnabled;
    }

    /**
     * SM-433: whether the local player may use the investment admin tools (BankSystem admin and StockMarket admin),
     * for BankSystem's "Investments" button. Same probe as {@link #isInvestmentEnabled()}.
     *
     * @return true for an admin
     */
    public static boolean isInvestmentAdmin() {
        probeInvestmentAdmin();
        return investmentAdmin;
    }

    /**
     * SM-433 / SM-443: opens the investment admin screen of a bank account. The server checks every action.
     *
     * @param accountNr the bank account number
     * @param parent    the screen to return to
     * @return true if the screen was opened
     */
    public static boolean openInvestmentAdminScreen(int accountNr, net.minecraft.client.gui.screens.Screen parent) {
        if (StockMarketModBackend.getClientInstances() == null) return false;
        net.kroia.stockmarket.screen.investment.InvestmentAdminScreen.open(accountNr, parent);
        return true;
    }

    /**
     * Creates a live candlestick chart of {@code market} to embed in another mod's screen.
     * <ul>
     *   <li>The returned element is a {@link DisplayCandlestickChart} and implements {@link AutoCloseable}.</li>
     *   <li>It subscribes to the market's live prices on creation if the market is in the client cache,
     *       else (no market, deleted, unresolvable on this slave) it stays empty and retries on every
     *       render, so it fills in once the market appears.</li>
     *   <li>It unsubscribes on {@code close()} and when it is removed from its GUI ({@code setRoot(null)}),
     *       and reconnects lazily on the next render if it is shown again.</li>
     *   <li>Its zoom and position are stored separately from the trade screen's; the first time it
     *       fits itself to the market's prices.</li>
     * </ul>
     * <b>The host MUST call {@code ((AutoCloseable) chart).close()} in its screen's {@code removed()}</b>,
     * otherwise the price stream subscription leaks for the rest of the session. Calling it more than
     * once is harmless.
     * <p>
     * Client thread only.
     *
     * @param market the market to chart (the company share item for BankSystem)
     * @return a new chart element; never null
     */
    public static @NotNull GuiElement createPriceChart(@NotNull ItemID market) {
        return DisplayCandlestickChart.createEmbedded(market);
    }
}
