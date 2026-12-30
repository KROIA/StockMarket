package net.kroia.stockmarket.screen.uiElements;

import net.kroia.modutilities.gui.GuiColors;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.*;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.networking.request.CancelOrderRequest;
import net.kroia.stockmarket.screen.TradeScreen;
import net.kroia.stockmarket.stockmarket.market.core.order.InterMarketOrder;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Scrollable panel displaying the player's active (pending) orders with cancel buttons.
 * <p>
 * Receives order data from the {@code ActiveOrdersStream} via {@link #updateOrders(List)}.
 * Uses a dirty-flag pattern to defer the UI rebuild to the next render frame,
 * avoiding ConcurrentModificationException when updates arrive during iteration.
 */
public class PendingOrdersPanel extends StockMarketGuiElement {

    private final VerticalListView orderListView;

    // Dirty-flag for deferred rebuild
    private boolean needsRebuild = true; // SM-551: builds the "Loading..." line
    private boolean loaded = false;
    private List<Order> pendingOrders = new ArrayList<>();
    private List<InterMarketOrder> pendingInterMarketOrders = new ArrayList<>();

    /** Called when the user clicks an item icon to switch to that market. */
    private @Nullable Consumer<ItemID> onMarketSwitch;

    // Pair direction for inter-market order display: determines which volume to show
    private @Nullable ItemID pairHaveItemID;

    public PendingOrdersPanel() {
        super();
        setEnableBackground(true);

        orderListView = new VerticalListView();
        LayoutVertical layout = new LayoutVertical();
        layout.stretchX = true;
        layout.stretchY = false;
        orderListView.setLayout(layout);
        addChild(orderListView);
    }

    /**
     * Updates the displayed regular orders. Called when the ActiveOrdersStream pushes new data.
     * Uses a dirty flag to defer the rebuild to the next render frame.
     *
     * @param orders the current list of active orders for this player
     */
    public void updateOrders(List<Order> orders) {
        needsRebuild = true;
        loaded = true;
        pendingOrders = orders != null ? new ArrayList<>(orders) : new ArrayList<>();
    }

    /**
     * Updates the displayed inter-market orders. Called when the ActiveOrdersStream pushes new data.
     * Uses a dirty flag to defer the rebuild to the next render frame.
     *
     * @param orders the current list of pending inter-market orders for this player
     */
    public void updateInterMarketOrders(List<InterMarketOrder> orders) {
        needsRebuild = true;
        pendingInterMarketOrders = orders != null ? new ArrayList<>(orders) : new ArrayList<>();
    }

    /** @return the number of listed orders, -1 before the first answer (SM-551) */
    public int getRowCount() {
        return loaded ? pendingOrders.size() + pendingInterMarketOrders.size() : -1;
    }

    /** Applies pending data now, as the next frame does (test seam). */
    public void applyPendingOrders() {
        if (needsRebuild) {
            needsRebuild = false;
            rebuildOrderList(pendingOrders, pendingInterMarketOrders);
        }
    }

    /**
     * Sets a callback that fires when the user clicks an item icon in a pending order row.
     * Allows switching the active market from the pending orders panel.
     *
     * @param callback receives the ItemID of the clicked order's market, or null to disable
     */
    public void setOnMarketSwitch(@Nullable Consumer<ItemID> callback) {
        this.onMarketSwitch = callback;
    }

    /**
     * Sets the pair direction so inter-market order widgets can show the correct volume.
     * When set, orders whose sell-item matches pairHaveItemID are buy-direction (show buy volume),
     * and orders in the opposite direction are sell-direction (show sell volume).
     */
    public void setPairDirection(@Nullable ItemID pairHaveItemID) {
        this.pairHaveItemID = pairHaveItemID;
    }

    @Override
    protected void render() {
        applyPendingOrders();
    }

    @Override
    protected void layoutChanged() {
        orderListView.setBounds(0, 0, getWidth(), getHeight());
    }

    /**
     * Clears and rebuilds the order list view from the given orders.
     * Regular orders are sorted most recent first (by timestamp descending),
     * followed by inter-market orders also sorted most recent first.
     */
    private void rebuildOrderList(List<Order> orders, List<InterMarketOrder> interMarketOrders) {
        orderListView.removeChilds();

        // Sort regular orders by time descending (most recent first)
        List<Order> sorted = new ArrayList<>(orders);
        sorted.sort(Comparator.comparingLong(Order::getTime).reversed());

        for (Order order : sorted) {
            OrderEntryWidget entry = new OrderEntryWidget(order);
            orderListView.addChild(entry);
        }

        // Sort inter-market orders by time descending (most recent first)
        List<InterMarketOrder> sortedInterMarket = new ArrayList<>(interMarketOrders);
        sortedInterMarket.sort(Comparator.comparingLong(InterMarketOrder::getTime).reversed());

        for (InterMarketOrder imo : sortedInterMarket) {
            InterMarketOrderEntryWidget entry = new InterMarketOrderEntryWidget(imo);
            orderListView.addChild(entry);
        }
        if (sorted.isEmpty() && sortedInterMarket.isEmpty())
            orderListView.addChild(UiTexts.emptyLine(loaded, "pending_orders_panel.empty"));

        layoutChanged();
    }

    /**
     * Sends a cancel request to the server for the given order.
     * The ActiveOrdersStream will push an updated order list after the cancel takes effect.
     */
    private void onCancelOrder(Order order) {
        CancelOrderRequest.InputData input = new CancelOrderRequest.InputData(
                order.getItemID(),
                order.getTime(),
                order.getType().ordinal(),
                order.getStartPrice(),
                order.getTargetVolume()
        );
        TradeScreen.reportCancel(BACKEND_INSTANCES.NETWORKING.CANCEL_ORDER_REQUEST.sendRequestToServer(input));
    }

    /**
     * Sends a cancel request to the server for the given inter-market order.
     * Identifies the order by its unique group ID.
     */
    private void onCancelInterMarketOrder(InterMarketOrder order) {
        TradeScreen.reportCancel(BACKEND_INSTANCES.NETWORKING.CANCEL_INTER_MARKET_ORDER_REQUEST.sendRequestToServer(order.getInterMarketGroupID()));
    }

    // -------------------------------------------------------------------------
    //  OrderEntryWidget — single row representing one pending order
    // -------------------------------------------------------------------------

    /**
     * Displays a single pending order as a compact row:
     * {@code [ItemIcon 16x16] [BUY/SELL] [filled/total] [@ price] [Cancel btn]}
     * <p>
     * The item icon is clickable — clicking it fires the market switch callback
     * to navigate to that order's market. A hover overlay indicates clickability.
     */
    private class OrderEntryWidget extends StockMarketGuiElement {

        private final ItemView itemIcon;
        private final Label typeLabel;
        private final Label amountLabel;
        private final Label priceLabel;
        private final Button cancelButton;
        private final Order order;

        // Layout constants for icon hit-testing
        private static final int ICON_SIZE = 16;
        private static final int ICON_MARGIN = 2;

        OrderEntryWidget(Order order) {
            super();
            this.order = order;
            setEnableBackground(true);

            // Item icon from the order's ItemID
            itemIcon = new ItemView(ClientMarketManager.marketStack(order.getItemID()));
            addChild(itemIcon);

            // BUY / SELL type label
            boolean isBuy = order.getTargetVolume() > 0;
            typeLabel = new Label(Component.translatable(isBuy ? "gui.stockmarket.order_row.buy" : "gui.stockmarket.order_row.sell").getString());
            typeLabel.setTextFontScale(0.8f);
            addChild(typeLabel);

            // Amount: filled / total (convert from backend to display values)
            double filled = Math.abs(MarketManager.convertToRealAmountStatic(order.getFilledVolume()));
            double total = Math.abs(MarketManager.convertToRealAmountStatic(order.getTargetVolume()));
            amountLabel = new Label(Numbers.amount(filled) + "/" + Numbers.amount(total));
            amountLabel.setTextFontScale(0.8f);
            addChild(amountLabel);

            // Price display (convert backend price to human-readable)
            String priceStr = order.getType() == Order.Type.LIMIT
                    ? "@ " + Numbers.money(order.getStartPrice())
                    : Component.translatable("gui.stockmarket.pending_orders_panel.at_market").getString();
            priceLabel = new Label(priceStr);
            priceLabel.setTextFontScale(0.8f);
            addChild(priceLabel);

            // Cancel button
            cancelButton = new Button("x", () -> onCancelOrder(order));
            GuiColors.setButtonColor(cancelButton, GuiColors.DANGER);
            UiTexts.tip(cancelButton, "gui.stockmarket.pending_orders_panel.cancel.tooltip"); // SM-550
            addChild(cancelButton);

            setHeight(24);
        }

        @Override
        protected void render() {
            // Draw hover overlay on the item icon when the mouse is over it
            if (isMouseOver() && isInIconArea(getMouseX(), getMouseY())) {
                int iconX = ICON_MARGIN;
                int iconY = (getHeight() - ICON_SIZE) / 2;
                drawRect(iconX, iconY, ICON_SIZE, ICON_SIZE, 0x60FFFFFF);
            }
        }

        @Override
        protected boolean mouseClickedOverElement(int button) {
            if (button == net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT && isInIconArea(getMouseX(), getMouseY())) {
                if (onMarketSwitch != null) {
                    onMarketSwitch.accept(order.getItemID());
                }
                return true;
            }
            return false;
        }

        /**
         * Checks if the given local coordinates fall within the item icon area.
         */
        private boolean isInIconArea(int mouseX, int mouseY) {
            int iconX = ICON_MARGIN;
            int iconY = (getHeight() - ICON_SIZE) / 2;
            return mouseX >= iconX && mouseX < iconX + ICON_SIZE
                    && mouseY >= iconY && mouseY < iconY + ICON_SIZE;
        }

        @Override
        protected void layoutChanged() {
            int w = getWidth();
            int h = getHeight();
            int btnSize = 16;
            int s = 2;
            int x = s;

            itemIcon.setBounds(x, (h - ICON_SIZE) / 2, ICON_SIZE, ICON_SIZE);
            x += ICON_SIZE + s;
            int typeWidth = UiTexts.widthFor(typeLabel, 30, "order_row.buy", "order_row.sell");
            typeLabel.setBounds(x, 0, typeWidth, h);
            x += typeWidth + s;
            int remaining = w - x - btnSize - s * 2;
            int amountWidth = remaining / 2;
            int priceWidth = remaining - amountWidth;
            amountLabel.setBounds(x, 0, amountWidth, h);
            x += amountWidth + s;
            priceLabel.setBounds(x, 0, priceWidth, h);
            cancelButton.setBounds(w - btnSize - s, (h - btnSize) / 2, btnSize, btnSize);
        }
    }

    // -------------------------------------------------------------------------
    //  InterMarketOrderEntryWidget — single row representing one pending inter-market order
    // -------------------------------------------------------------------------

    /**
     * Displays a single pending inter-market order as a compact row:
     * {@code [haveIcon → wantIcon] [LIMIT/MKT] [filled/total] [@ rate] [Cancel btn]}
     * <p>
     * The have icon (sell item) and want icon (buy item) are displayed with an arrow between them.
     * Clicking either icon fires the market switch callback to navigate to that item's market.
     */
    private class InterMarketOrderEntryWidget extends StockMarketGuiElement {

        private final ItemView haveIcon;
        private final Label arrowLabel;
        private final ItemView wantIcon;
        private final Label typeLabel;
        private final Label amountLabel;
        private final Label rateLabel;
        private final Button cancelButton;
        private final InterMarketOrder order;

        // Layout constants
        private static final int ICON_SIZE = 16;
        private static final int ICON_MARGIN = 2;

        InterMarketOrderEntryWidget(InterMarketOrder order) {
            super();
            this.order = order;
            setEnableBackground(true);

            // Have icon: the item being sold (sell side)
            haveIcon = new ItemView(ClientMarketManager.marketStack(order.getSellItemID()));
            addChild(haveIcon);

            // Arrow label between icons
            arrowLabel = new Label("→"); // Unicode right arrow
            arrowLabel.setTextFontScale(0.7f);
            addChild(arrowLabel);

            // Want icon: the item being bought (buy side)
            wantIcon = new ItemView(ClientMarketManager.marketStack(order.getBuyItemID()));
            addChild(wantIcon);

            // Type label: LIMIT or MKT
            boolean isLimit = !order.isMarketOrder();
            typeLabel = new Label(Component.translatable(isLimit ? "gui.stockmarket.order_row.limit" : "gui.stockmarket.order_row.market").getString());
            typeLabel.setTextFontScale(0.8f);
            addChild(typeLabel);

            // Amount: show volume in terms of the pair's want-item.
            // Buy direction (sell matches pairHave): show buy target (want-items to receive).
            // Sell direction (opposite): show sell volume (want-items being sold).
            boolean orderMatchesPairDirection = pairHaveItemID != null
                    && order.getSellItemID().equals(pairHaveItemID);
            double filled, total;
            if (orderMatchesPairDirection) {
                filled = Math.abs(MarketManager.convertToRealAmountStatic(order.getBuyOrder().getFilledVolume()));
                total = Math.abs(MarketManager.convertToRealAmountStatic(order.getBuyOrder().getTargetVolume()));
            } else {
                filled = Math.abs(MarketManager.convertToRealAmountStatic(order.getSellOrder().getFilledVolume()));
                total = Math.abs(MarketManager.convertToRealAmountStatic(order.getTargetSellVolume()));
            }
            amountLabel = new Label(Numbers.amount(filled) + "/" + Numbers.amount(total));
            amountLabel.setTextFontScale(0.8f);
            addChild(amountLabel);

            // Rate: cross-rate limit in pair format (have-per-want), or "MKT" for market orders.
            // Buy direction: "≤ rate" (max you'll pay). Sell direction: "≥ rate" (min you'll accept).
            // Sell orders store the inverted rate, so invert it back for display.
            if (isLimit) {
                double rawRate = (double) order.getCrossRateLimit() / net.kroia.banksystem.BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR;
                if (orderMatchesPairDirection) {
                    rateLabel = new Label("≤ " + Numbers.money(rawRate));
                } else {
                    double pairRate = (rawRate > 0) ? 1.0 / rawRate : 0;
                    rateLabel = new Label("≥ " + Numbers.money(pairRate));
                }
            } else {
                rateLabel = new Label(Component.translatable("gui.stockmarket.order_row.market").getString());
            }
            rateLabel.setTextFontScale(0.8f);
            addChild(rateLabel);

            // Cancel button
            cancelButton = new Button("x", () -> onCancelInterMarketOrder(order));
            GuiColors.setButtonColor(cancelButton, GuiColors.DANGER);
            UiTexts.tip(cancelButton, "gui.stockmarket.pending_orders_panel.cancel.tooltip"); // SM-550
            addChild(cancelButton);

            setHeight(24);
        }

        @Override
        protected void render() {
            // Draw hover overlay on the have icon when the mouse is over it
            if (isMouseOver()) {
                int mouseX = getMouseX();
                int mouseY = getMouseY();
                if (isInHaveIconArea(mouseX, mouseY)) {
                    int iconX = ICON_MARGIN;
                    int iconY = (getHeight() - ICON_SIZE) / 2;
                    drawRect(iconX, iconY, ICON_SIZE, ICON_SIZE, 0x60FFFFFF);
                } else if (isInWantIconArea(mouseX, mouseY)) {
                    // wantIcon position: after haveIcon + arrow
                    int iconY = (getHeight() - ICON_SIZE) / 2;
                    drawRect(wantIcon.getLeft(), iconY, ICON_SIZE, ICON_SIZE, 0x60FFFFFF);
                }
            }
        }

        @Override
        protected boolean mouseClickedOverElement(int button) {
            if (button == net.kroia.modutilities.gui.InputConstants.MOUSE_BUTTON_LEFT && onMarketSwitch != null) {
                int mouseX = getMouseX();
                int mouseY = getMouseY();
                if (isInHaveIconArea(mouseX, mouseY)) {
                    onMarketSwitch.accept(order.getSellItemID());
                    return true;
                } else if (isInWantIconArea(mouseX, mouseY)) {
                    onMarketSwitch.accept(order.getBuyItemID());
                    return true;
                }
            }
            return false;
        }

        /** Checks if the given local coordinates fall within the have (sell) item icon area. */
        private boolean isInHaveIconArea(int mouseX, int mouseY) {
            int iconX = ICON_MARGIN;
            int iconY = (getHeight() - ICON_SIZE) / 2;
            return mouseX >= iconX && mouseX < iconX + ICON_SIZE
                    && mouseY >= iconY && mouseY < iconY + ICON_SIZE;
        }

        /** Checks if the given local coordinates fall within the want (buy) item icon area. */
        private boolean isInWantIconArea(int mouseX, int mouseY) {
            int iconX = wantIcon.getLeft();
            int iconY = (getHeight() - ICON_SIZE) / 2;
            return mouseX >= iconX && mouseX < iconX + ICON_SIZE
                    && mouseY >= iconY && mouseY < iconY + ICON_SIZE;
        }

        @Override
        protected void layoutChanged() {
            int w = getWidth();
            int h = getHeight();
            int btnSize = 16;
            int s = 2;
            int arrowWidth = 10;
            int typeLabelWidth = UiTexts.widthFor(typeLabel, 35, "order_row.limit", "order_row.market");
            int x = s;

            // [haveIcon] [→] [wantIcon]
            haveIcon.setBounds(x, (h - ICON_SIZE) / 2, ICON_SIZE, ICON_SIZE);
            x += ICON_SIZE;
            arrowLabel.setBounds(x, 0, arrowWidth, h);
            x += arrowWidth;
            wantIcon.setBounds(x, (h - ICON_SIZE) / 2, ICON_SIZE, ICON_SIZE);
            x += ICON_SIZE + s;

            // [LIMIT/MKT]
            typeLabel.setBounds(x, 0, typeLabelWidth, h);
            x += typeLabelWidth + s;

            // Divide remaining space between amount and rate
            int remaining = w - x - btnSize - s * 2;
            int amountWidth = remaining / 2;
            int rateWidth = remaining - amountWidth;
            amountLabel.setBounds(x, 0, amountWidth, h);
            x += amountWidth + s;
            rateLabel.setBounds(x, 0, rateWidth, h);

            // Cancel button at the right edge
            cancelButton.setBounds(w - btnSize - s, (h - btnSize) / 2, btnSize, btnSize);
        }
    }
}
