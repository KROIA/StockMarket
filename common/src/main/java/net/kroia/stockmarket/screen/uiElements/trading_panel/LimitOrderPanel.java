package net.kroia.stockmarket.screen.uiElements.trading_panel;

import net.kroia.modutilities.ColorUtilities;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.screen.UI_Colors;
import net.kroia.stockmarket.screen.uiElements.Numbers;
import net.kroia.stockmarket.screen.uiElements.UiTexts;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.BiConsumer;

public class LimitOrderPanel extends StockMarketGuiElement
{
    private static class Texts{
        private static final String PREFIX = "gui."+ StockMarketMod.MOD_ID + ".limit_order_panel.";
        private static final Component QUANTITY = Component.translatable(PREFIX +"quantity");
        private static final Component PRICE = Component.translatable(PREFIX +"price");
        private static final Component BUY = Component.translatable(PREFIX +"buy");
        private static final Component SELL = Component.translatable(PREFIX +"sell");
        // T-159: "Market" button (sets the limit price to the current market price)
        private static final Component MARKET_PRICE = Component.translatable(PREFIX +"market_price");
        // T-159: "Est: <cost> <currency>" — shared with MarketOrderPanel
        private static final String ESTIMATED_COST = "gui."+ StockMarketMod.MOD_ID + ".trade_panel.estimated_cost";
    }

    private final TextBox quantityTextBox;
    private final Label quantityLabel;
    private final Label itemNameLabel;

    private final Button marketPriceButton;
    private final TextBox priceTextBox;
    private final Label priceLabel;
    private final Label currencyLabel;

    private final StepButtons steps;

    private final Label estimatedCostLabel;

    //private final HorizontalSlider quantitySlider;

    private final Button buyButton;
    private final Button sellButton;

    //private IAsyncBank itemBank;
    // private IAsyncBank moneyBank;
    private double quantity = 0;
    private double price = 0;
    private double currentMarketPrice = 0;
    private double moneyBalance = -1; // -1 = no answer yet
    private double itemBalance = -1;
    private String currencyName = "";
    private boolean marketOpen = true;
    /** SM-551: why the market blocks trading; shown on the greyed buttons while {@link #marketOpen} is false. */
    private String closedReason = TradingPanel.reason("market_closed");
    // T-179: max order volume of the market(s) in amount-box units (real items); 0 = unlimited.
    private double maxQuantity = 0;

    public LimitOrderPanel(BiConsumer<Double, Double> onBuy, BiConsumer<Double, Double> onSell)
    {
        //this.itemBank = itemBank;
        //this.moneyBank = moneyBank;
        int darkerBuyColor1 = ColorUtilities.setBrightness(UI_Colors.buyColorGreen_dark, 0.8f);
        int darkerBuyColor2 = ColorUtilities.setBrightness(UI_Colors.buyColorGreen_dark, 0.7f);
        int darkerBuyColor3 = ColorUtilities.setBrightness(UI_Colors.buyColorGreen_dark, 0.6f);
        int darkerBuyColor4 = ColorUtilities.setBrightness(UI_Colors.buyColorGreen_dark, 0.5f);

        int darkerSellColor1 = ColorUtilities.setBrightness(UI_Colors.sellColorRed_dark, 0.8f);
        int darkerSellColor2 = ColorUtilities.setBrightness(UI_Colors.sellColorRed_dark, 0.7f);
        int darkerSellColor3 = ColorUtilities.setBrightness(UI_Colors.sellColorRed_dark, 0.6f);
        int darkerSellColor4 = ColorUtilities.setBrightness(UI_Colors.sellColorRed_dark, 0.5f);

        quantityTextBox =  new TextBox();
        quantityTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 100,getBankManager().getItemFractionDigitsCount()));
        quantityTextBox.setAlignment(Alignment.RIGHT);
        quantityTextBox.setOnTextChanged((text)->{
            double newQuantity = quantityTextBox.getDouble();
            quantity = Math.max(0, newQuantity);
            // T-179: typed values above the market max order size snap down to it.
            double limited = MarketSettings.clampOrderAmount(quantity, maxQuantity);
            if (limited != quantity) {
                quantity = limited;
                quantityTextBox.setText(quantity, 2); // SM-552: ROOT, no exponent, no ".0"
            }
            updateButtons();
            updateEstimatedCost();
            updateValidation();
        });

        quantityLabel =  new Label(Texts.QUANTITY.getString());
        quantityLabel.setTextFontScale(0.8f);

        itemNameLabel = UiTexts.shorten(new Label()); // long names: "..." and the full name on hover
        itemNameLabel.setTextFontScale(0.8f);
        itemNameLabel.setAlignment(Alignment.RIGHT);


        priceTextBox =  new TextBox();
        priceTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 100,getBankManager().getItemFractionDigitsCount()));
        priceTextBox.setAlignment(Alignment.RIGHT);
        priceTextBox.setOnTextChanged((text)->{
            double newPrice = priceTextBox.getDouble();
            price = Math.max(0, newPrice);
            updateEstimatedCost();
            updateValidation();
        });
        priceLabel = new  Label(Texts.PRICE.getString());
        priceLabel.setTextFontScale(0.8f);

        currencyLabel = new Label();
        currencyLabel.setTextFontScale(0.8f);
        currencyLabel.setAlignment(Alignment.RIGHT);

        // "Market" button sets the price to the current market price
        marketPriceButton = new Button(Texts.MARKET_PRICE.getString(), () -> {
            setPrice(currentMarketPrice);
            updateEstimatedCost();
            updateValidation();
        });

        steps = new StepButtons(this, this::addQuantity,
                () -> { quantity = 0; quantityTextBox.setText("0"); updateButtons(); updateEstimatedCost(); updateValidation(); },
                buy -> { setQuantity(buy ? maxBuy() : maxSell()); updateEstimatedCost(); updateValidation(); });

        //quantitySlider = new HorizontalSlider();
        //quantitySlider.setSliderValue(0);

        // Estimated cost label displayed between quantity buttons and buy/sell buttons
        estimatedCostLabel = new Label("");
        estimatedCostLabel.setTextFontScale(0.8f);
        estimatedCostLabel.setAlignment(Alignment.CENTER);

        buyButton = new Button(Texts.BUY.getString(), () -> onBuy.accept(quantity, price));
        buyButton.setBackgroundColor(darkerBuyColor1);
        buyButton.setHoverColor(darkerBuyColor2);
        buyButton.setPressedColor(darkerBuyColor3);
        buyButton.setOutlineColor(darkerBuyColor4);
        sellButton = new Button(Texts.SELL.getString(), () -> onSell.accept(quantity, price));
        sellButton.setBackgroundColor(darkerSellColor1);
        sellButton.setHoverColor(darkerSellColor2);
        sellButton.setPressedColor(darkerSellColor3);
        sellButton.setOutlineColor(darkerSellColor4);


        addChild(quantityTextBox);
        addChild(quantityLabel);
        addChild(itemNameLabel);

        addChild(marketPriceButton);
        addChild(priceTextBox);
        addChild(priceLabel);
        addChild(currencyLabel);

        //addChild(quantitySlider);
        UiTexts.tip(estimatedCostLabel, "gui.stockmarket.trade_panel.estimated_limit.tooltip"); // SM-550
        UiTexts.tip(marketPriceButton, "gui.stockmarket.trade_panel.market_price.tooltip"); // SM-550
        UiTexts.tip(priceLabel, "gui.stockmarket.trade_panel.limit_price.tooltip"); // SM-550
        addChild(estimatedCostLabel);
        addChild(buyButton);
        addChild(sellButton);

        quantityTextBox.setText(quantity, 2); // SM-552: ROOT, no exponent, no ".0"
        updateButtons();
        updateEstimatedCost();
        updateValidation();
    }
    public void setItemName(String itemName)
    {
        itemNameLabel.setText(itemName);
    }
    public void setCurrencyName(String currencyName)
    {
        this.currencyName = currencyName;
        currencyLabel.setText(currencyName);
        updateEstimatedCost();
    }
    public void setCurrentMarketPrice(double price)
    {
        this.currentMarketPrice = price;
        updateEstimatedCost();
        updateValidation();
    }
    public void setMoneyBalance(double balance)
    {
        this.moneyBalance = balance;
        updateEstimatedCost();
        updateValidation();
    }
    public void setItemBalance(double balance)
    {
        this.itemBalance = balance;
        updateEstimatedCost();
        updateValidation();
    }
    /**
     * T-179: sets the market's max order size; the amount box, the +X buttons and
     * {@link #setQuantity} never exceed it. A current amount above a new limit is reduced.
     *
     * @param maxQuantity limit in real items; &le; 0 = unlimited
     */
    public void setMaxQuantity(double maxQuantity) {
        if (maxQuantity == this.maxQuantity) return;
        this.maxQuantity = maxQuantity;
        if (MarketSettings.clampOrderAmount(quantity, maxQuantity) != quantity) {
            setQuantity(quantity);
            updateButtons();
            updateEstimatedCost();
            updateValidation();
        }
    }

    /**
     * T-179: greys out buy/sell while the player's global trade cooldown runs.
     *
     * @param remainingMs remaining cooldown in ms; &le; 0 = ready
     */
    public void setTradeCooldown(long remainingMs) {
        TradingPanel.applyTradeCooldown(buyButton, remainingMs);
        TradingPanel.applyTradeCooldown(sellButton, remainingMs);
    }

    /** @param reason why the market blocks trading (closed, maintenance, frozen account) */
    public void setClosedReason(String reason) {
        this.closedReason = reason;
        updateValidation();
    }

    public void setMarketOpen(boolean open) {
        this.marketOpen = open;
        updateValidation();
    }
    public void setQuantity(double quantity)
    {
        quantity = MarketSettings.clampOrderAmount(quantity, maxQuantity); // T-179
        quantityTextBox.setText(quantity, 2); // SM-552: ROOT, no exponent, no ".0"
        this.quantity =  quantity;
        updateValidation();
    }
    public double getQuantity()
    {
        return quantity;
    }
    public void setPrice(double price)
    {
        // SM-552: Locale.ROOT, so the box reads its own text back
        priceTextBox.setText(price, "%.2f");
        this.price = price;
    }
    public double getPrice()
    {
        return price;
    }
    public double getCurrentMarketPrice()
    {
        return currentMarketPrice;
    }
    /** @return whether the market is open; Buy and Sell stay disabled while it is closed */
    public boolean isMarketOpen()
    {
        return marketOpen;
    }
    /** @return the player's item balance the Sell validation uses, in real items */
    public double getItemBalance()
    {
        return itemBalance;
    }
    /** @return the player's money balance the Buy validation uses */
    public double getMoneyBalance()
    {
        return moneyBalance;
    }


    @Override
    protected void render() {

    }

    @Override
    protected void layoutChanged() {
        int padding = StockMarketGuiElement.padding;
        int spacing =  StockMarketGuiElement.spacing;
        int width = getWidth() - padding*2;
        int height = getHeight() - padding*2;

        priceLabel.setBounds(padding, padding, width/2, StockMarketGuiElement.defaultElementHeight/2);
        currencyLabel.setBounds(priceLabel.getRight(), priceLabel.getTop(), width/2, priceLabel.getHeight());

        // "Market" button to the left of the price TextBox
        int marketBtnWidth = 45;
        marketPriceButton.setBounds(padding, priceLabel.getBottom(), marketBtnWidth, StockMarketGuiElement.defaultElementHeight);
        priceTextBox.setBounds(marketPriceButton.getRight()+spacing, priceLabel.getBottom(), width - marketBtnWidth - spacing, StockMarketGuiElement.defaultElementHeight);

        quantityLabel.setBounds(padding, priceTextBox.getBottom()+spacing*2, width/2, StockMarketGuiElement.defaultElementHeight/2);
        itemNameLabel.setBounds(quantityLabel.getRight(), quantityLabel.getTop(), width/2, quantityLabel.getHeight());
        quantityTextBox.setBounds(padding, quantityLabel.getBottom(), width, StockMarketGuiElement.defaultElementHeight);

        int stepsBottom = steps.layout(padding, quantityTextBox.getBottom() + spacing, width);

        // Estimated cost label between remove buttons and buy/sell buttons
        estimatedCostLabel.setBounds(padding, stepsBottom+spacing, width, StockMarketGuiElement.defaultElementHeight/2);

        buyButton.setBounds(padding, height-(StockMarketGuiElement.defaultElementHeight-padding), (width-spacing)/2, StockMarketGuiElement.defaultElementHeight);
        sellButton.setBounds(buyButton.getRight()+spacing, buyButton.getTop(), buyButton.getWidth(), buyButton.getHeight());


    }
    private void addQuantity(double amount)
    {
        quantity += amount;
        if(quantity < 0)
            quantity = 0;
        quantity = MarketSettings.clampOrderAmount(quantity, maxQuantity); // T-179
        quantityTextBox.setText(quantity, 2); // SM-552: ROOT, no exponent, no ".0"
        updateButtons();
        updateEstimatedCost();
        updateValidation();
    }
    private void updateButtons() {
        steps.update(quantity, maxBuy(), maxSell());
    }

    /** @return the most the balance can pay for, within the market's max order size */
    private double maxBuy() {
        if (price <= 0 || moneyBalance <= 0) return 0;
        return MarketSettings.clampOrderAmount(StepButtons.floor(moneyBalance / price), maxQuantity);
    }

    /** @return everything that can be sold, within the market's max order size */
    private double maxSell() {
        return MarketSettings.clampOrderAmount(StepButtons.floor(Math.max(0, itemBalance)), maxQuantity);
    }

    /**
     * Updates the estimated cost label based on current quantity and price.
     * Colors the text red if the player cannot afford the trade.
     */
    private void updateEstimatedCost()
    {
        double cost = quantity * price;
        String costText = Component.translatable(Texts.ESTIMATED_COST, Numbers.money(cost), currencyName).getString();
        estimatedCostLabel.setText(costText);

        // Color red only when the displayed money cost exceeds the player's balance
        // (sell-side validation is handled separately by updateValidation disabling the sell button)
        boolean buyInsufficient = cost > moneyBalance && moneyBalance > 0;
        if(buyInsufficient && quantity > 0 && price > 0)
            estimatedCostLabel.setTextColor(UI_Colors.sellColorRed);
        else
            estimatedCostLabel.setTextColor(GuiElement.DEFAULT_TEXT_COLOR);
    }

    /**
     * Enables or disables the buy/sell buttons based on balance validation.
     */
    private void updateValidation() {
        String blocked = !marketOpen ? closedReason
                : quantity <= 0 ? TradingPanel.reason("enter_quantity")
                : price <= 0 ? TradingPanel.reason("enter_price")
                : null;
        // SM-551: only what the server refuses too; a hint, the server decides
        TradingPanel.gate(buyButton, blocked != null ? blocked : moneyBalance < 0 ? TradingPanel.reason("loading")
                : quantity * price > moneyBalance + 1e-6 ? TradingPanel.reason("not_enough_money") : null);
        TradingPanel.gate(sellButton, blocked != null ? blocked : itemBalance < 0 ? TradingPanel.reason("loading")
                : quantity > itemBalance ? TradingPanel.reason("not_enough_items") : null);
        updateButtons();
    }
}
