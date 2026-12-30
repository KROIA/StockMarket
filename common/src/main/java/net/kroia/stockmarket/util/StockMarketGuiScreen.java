package net.kroia.stockmarket.util;

import net.kroia.modutilities.gui.ScreenNotice;
import net.kroia.banksystem.api.bankmanager.IClientBankManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.client.GuiScreen;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.marketmanager.IClientMarketManager;
import net.kroia.stockmarket.api.pluginmanager.IClientPluginManager;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

public abstract class StockMarketGuiScreen extends GuiScreen {

    protected static StockMarketModBackend.ClientInstances BACKEND_INSTANCES;
    public static void setBackend(StockMarketModBackend.ClientInstances backend) {
        BACKEND_INSTANCES = backend;
        StockMarketGuiElement.setBackend(backend);
    }


    public static final float guiScale = 0.5f;

    protected StockMarketGuiScreen(Component pTitle) {
        super(pTitle);
        setGuiScale(guiScale);
        BACKEND_INSTANCES.MARKET_MANAGER.requestMarkets();
    }
    protected StockMarketGuiScreen(Component pTitle, Screen parent) {
        super(pTitle, parent);
        setGuiScale(guiScale);
        BACKEND_INSTANCES.MARKET_MANAGER.requestMarkets();
    }

    /** A {@link ScreenNotice} belongs to the screen that showed it: it does not lie over the next one. */
    @Override
    public void removed() {
        ScreenNotice.show(null);
        super.removed();
    }

    /**
     * Called on the client main thread when the server reports that a market was
     * deleted (see {@code MarketChangedPacket} REMOVED). Invoked after the client market
     * caches have been purged, so {@code getMarket(marketID)} already returns null.
     * <p>
     * Default implementation does nothing. Screens that hold a market selection
     * (TradeScreen, ManagementScreen) override this to deselect the dead market and
     * refresh their market lists. Note: only the currently displayed screen is
     * notified — screens hidden behind a popup must re-validate their selection
     * when they resume (TradeScreen does this in {@code tick()}).
     *
     * @param marketID the market that no longer exists on the server
     */
    public void onMarketRemoved(ItemID marketID)
    {
        // Default: nothing to do. Screens without a market selection ignore this.
    }

    /**
     * Called on the client main thread after a market change was applied to the client cache (SM-310,
     * through {@code StockMarketClientHooks.notifyScreenMarketsChanged}): a {@code MarketChangedPacket}, or a
     * {@code requestMarkets()} answer with new markets (e.g. the one this constructor starts).
     * {@code getAvailableMarkets()} and {@code getMarket(id).getTradingState()} already reflect it.
     * REMOVED is not delivered here but to {@link #onMarketRemoved(ItemID)}.
     * <p>
     * Default implementation does nothing. Screens that list markets (TradeScreen, ManagementScreen,
     * MarketSelectorPopup) override this to refresh those lists or state markers. Only the currently
     * displayed screen is notified; popups forward it to their parent.
     *
     * @param kind     ADDED, OPENED, CLOSED, MAINTENANCE_ON or MAINTENANCE_OFF
     * @param marketID the market that changed, or null when several markets were added at once
     */
    public void onMarketsChanged(MarketChangedPacket.Kind kind, @Nullable ItemID marketID)
    {
        // Default: nothing to do. Screens without market lists ignore this.
    }

    protected IClientMarketManager getMarketManager()
    {
        return BACKEND_INSTANCES.MARKET_MANAGER;
    }
    protected IClientBankManager getBankManager()
    {
        return BACKEND_INSTANCES.BANK_SYSTEM_API.getClientBankManager();
    }
    protected List<ItemID> getAvailableMarkets()
    {
        return BACKEND_INSTANCES.MARKET_MANAGER.getAvailableMarkets();
    }
    protected IClientPluginManager getPluginManager()
    {
        return BACKEND_INSTANCES.PLUGIN_MANAGER;
    }

    protected @Nullable ClientMarket getMarket(ItemID itemID)
    {
        return BACKEND_INSTANCES.MARKET_MANAGER.getMarket(itemID);
    }

    /**
     * Whether the server this client is connected to is the MASTER server
     * (single servers count as their own master). The flag is synced once at
     * player join via {@code PlayerJoinSyncPacket} → {@link ClientSettings}.
     * <p>
     * Used to gate master-only UI such as the "Mod Settings" button in the
     * ManagementScreen. This is a UI convenience only — the server independently
     * enforces master + permission checks in {@code ModSettingsRequest}.
     *
     * @return true if connected to the master server, false on slaves or when
     *         the sync has not arrived yet
     */
    protected static boolean isMasterServer()
    {
        return BACKEND_INSTANCES != null
                && BACKEND_INSTANCES.SETTINGS != null
                && BACKEND_INSTANCES.SETTINGS.isMasterServer();
    }

    /**
     * Whether the master server trusts the slave this client is connected to
     * (T-123). Synced at join via {@code PlayerJoinSyncPacket} → {@link ClientSettings}.
     * <p>
     * A master server always reports {@code true} (implicit self-trust).
     *
     * @return true if the client is on a trusted slave or a master server;
     *         false only on an <b>untrusted</b> slave (or when the sync has
     *         not arrived yet — the safer default is "don't disable buttons",
     *         so {@link #isUntrustedSlave()} — not this method — should be
     *         used to drive gray-out logic)
     */
    protected static boolean isSlaveTrusted()
    {
        return BACKEND_INSTANCES != null
                && BACKEND_INSTANCES.SETTINGS != null
                && BACKEND_INSTANCES.SETTINGS.isSlaveTrusted();
    }

    /**
     * Convenience for the T-123 client gate: true iff the client is on a
     * slave server whose trust flag is currently {@code false}. Used to
     * gray out mutating buttons and show the "untrusted slave" info banner.
     * <p>
     * Returns {@code false} on the master (implicit self-trust) and on any
     * slave that IS trusted — those clients see the full UI.
     *
     * @return true when the mutating UI should be disabled
     */
    protected static boolean isUntrustedSlave()
    {
        return !isMasterServer() && !isSlaveTrusted();
    }

    protected LocalPlayer getThisPlayer()
    {
        return Minecraft.getInstance().player;
    }
    protected UUID getThisPlayerUUID()
    {
        return getThisPlayer().getUUID();
    }
    protected String getThisPlayerName()
    {
        return getThisPlayer().getDisplayName().getString();
    }




    protected void info(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[StockMarketGuiScreen] " + msg);
    }
    protected void error(String msg)
    {
        BACKEND_INSTANCES.LOGGER.error("[StockMarketGuiScreen] " + msg);
    }
    protected void error(String msg, Throwable e)
    {
        BACKEND_INSTANCES.LOGGER.error("[StockMarketGuiScreen] " + msg, e);
    }
    protected void warn(String msg)
    {
        BACKEND_INSTANCES.LOGGER.warn("[StockMarketGuiScreen] " + msg);
    }
    protected void debug(String msg)
    {
        BACKEND_INSTANCES.LOGGER.debug("[StockMarketGuiScreen] " + msg);
    }
}
