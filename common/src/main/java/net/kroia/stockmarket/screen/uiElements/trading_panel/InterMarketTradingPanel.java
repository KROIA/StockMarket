package net.kroia.stockmarket.screen.uiElements.trading_panel;

import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.stockmarket.StockMarketMod;
import net.minecraft.network.chat.Component;

import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Trading panel for inter-market (pair) mode. Provides two tabs:
 * - Market Exchange: buy/sell "want" items at market rate
 * - Limit Exchange: place a limit buy/sell order with a rate limit
 *
 * Quantity is in "want" items (the traded item). The "have" item acts as the
 * currency. Estimated cost is displayed based on the current cross-rate.
 * The panel validates quantity against the player's "have" item balance
 * before enabling the buy button.
 */
public class InterMarketTradingPanel extends TabElement {
    private static class Texts {
        private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".inter_market_trading_panel.";
        private static final Component MARKET_EXCHANGE_TAB_TITLE = Component.translatable(PREFIX + "market_exchange_tab_title");
        private static final Component LIMIT_EXCHANGE_TAB_TITLE = Component.translatable(PREFIX + "limit_exchange_tab_title");
    }

    // Tab index constants
    private static final int MARKET_EXCHANGE_TAB = 0;
    private static final int LIMIT_EXCHANGE_TAB = 1;

    private final InterMarketMarketExchangePanel marketExchangePanel;
    private final InterMarketLimitExchangePanel limitExchangePanel;

    // Track the previously selected tab to detect tab switches
    private int lastSelectedTab = -1;

    /**
     * @param onBuy       called with quantity of "want" items to buy at market rate
     * @param onSell      called with quantity of "want" items to sell at market rate
     * @param onBuyLimit  called with (quantity of "want" items, rate limit) for limit buy
     * @param onSellLimit called with (quantity of "want" items, rate limit) for limit sell
     */
    public InterMarketTradingPanel(Consumer<Double> onBuy, Consumer<Double> onSell,
                                   BiConsumer<Double, Double> onBuyLimit, BiConsumer<Double, Double> onSellLimit) {
        marketExchangePanel = new InterMarketMarketExchangePanel(onBuy, onSell);
        addTab(Texts.MARKET_EXCHANGE_TAB_TITLE.getString(), marketExchangePanel);

        limitExchangePanel = new InterMarketLimitExchangePanel(onBuyLimit, onSellLimit);
        addTab(Texts.LIMIT_EXCHANGE_TAB_TITLE.getString(), limitExchangePanel);
        setTitleElementHoverTooltipSupplier(tab -> TradingPanel.text(tab == LIMIT_EXCHANGE_TAB ? "limit_order_tab.tooltip" : "market_order_tab.tooltip")); // SM-550
    }

    // --- State setters called from TradeScreen ---

    /** Sets the display name of the "have" item (currency side). */
    public void setHaveItemName(String name) {
        marketExchangePanel.setHaveItemName(name);
        limitExchangePanel.setHaveItemName(name);
    }

    /** Sets the display name of the "want" item (traded item, shown next to quantity). */
    public void setWantItemName(String name) {
        marketExchangePanel.setWantItemName(name);
        limitExchangePanel.setWantItemName(name);
    }

    /** Sets the current cross-rate (have items per 1 want item). */
    public void setCurrentRate(double rate) {
        marketExchangePanel.setCurrentRate(rate);
        limitExchangePanel.setCurrentRate(rate);
    }

    /** Sets the player's balance of the "have" item for validation. */
    public void setHaveBalance(double balance) {
        marketExchangePanel.setHaveBalance(balance);
        limitExchangePanel.setHaveBalance(balance);
    }

    /** Sets the player's balance of the "want" item (for the sell side of Max). */
    public void setWantBalance(double balance) {
        marketExchangePanel.setWantBalance(balance);
        limitExchangePanel.setWantBalance(balance);
    }

    /** @param reason why a market of the pair blocks trading (SM-551) */
    public void setClosedReason(String reason) {
        marketExchangePanel.setClosedReason(reason);
        limitExchangePanel.setClosedReason(reason);
    }

    /** Enables or disables exchange when either market is closed. */
    public void setMarketOpen(boolean open) {
        marketExchangePanel.setMarketOpen(open);
        limitExchangePanel.setMarketOpen(open);
    }

    /**
     * T-179: limits the amount boxes of both tabs (want items).
     * @param maxQuantity limit in want items; &le; 0 = unlimited
     */
    public void setMaxQuantity(double maxQuantity) {
        marketExchangePanel.setMaxQuantity(maxQuantity);
        limitExchangePanel.setMaxQuantity(maxQuantity);
    }

    /**
     * T-179: greys out buy/sell on both tabs while the player's trade cooldown runs.
     * @param remainingMs remaining cooldown in ms; &le; 0 = ready
     */
    public void setTradeCooldown(long remainingMs) {
        marketExchangePanel.setTradeCooldown(remainingMs);
        limitExchangePanel.setTradeCooldown(remainingMs);
    }

    /** Sets the quantity in both sub-panels. */
    public void setQuantity(double quantity) {
        marketExchangePanel.setQuantity(quantity);
        limitExchangePanel.setQuantity(quantity);
    }

    /** Gets the quantity from the currently active tab. */
    public double getQuantity() {
        if (getSelectedTab() == LIMIT_EXCHANGE_TAB)
            return limitExchangePanel.getQuantity();
        return marketExchangePanel.getQuantity();
    }

    @Override
    protected void render() {
        super.render();
        // When switching to the limit tab, auto-fill the rate limit with the current rate
        int currentTab = getSelectedTab();
        if (currentTab != lastSelectedTab) {
            lastSelectedTab = currentTab;
            if (currentTab == LIMIT_EXCHANGE_TAB) {
                limitExchangePanel.setRateLimit(limitExchangePanel.getCurrentRate());
            }
        }
    }
}
