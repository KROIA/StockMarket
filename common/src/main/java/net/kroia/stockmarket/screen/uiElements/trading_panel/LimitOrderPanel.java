package net.kroia.stockmarket.screen.uiElements.trading_panel;

import net.kroia.modutilities.ColorUtilities;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.screen.UI_Colors;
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

    private final Button zeroButton;
    private final Button add1Button;
    private final Button remove1Button;
    private final Button add10Button;
    private final Button add32Button;
    private final Button add64Button;
    private final Button add128Button;
    private final Button remove10Button;
    private final Button remove32Button;
    private final Button remove64Button;
    private final Button remove128Button;

    private final Label estimatedCostLabel;

    //private final HorizontalSlider quantitySlider;

    private final Button buyButton;
    private final Button sellButton;

    //private IAsyncBank itemBank;
    // private IAsyncBank moneyBank;
    private double quantity = 0;
    private double price = 0;
    private double currentMarketPrice = 0;
    private double moneyBalance = 0;
    private double itemBalance = 0;
    private String currencyName = "";
    private boolean marketOpen = true;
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
                quantityTextBox.setText(String.valueOf(quantity));
            }
            updateButtons();
            updateEstimatedCost();
            updateValidation();
        });

        quantityLabel =  new Label(Texts.QUANTITY.getString());
        quantityLabel.setTextFontScale(0.8f);

        itemNameLabel = new Label();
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

        zeroButton = new Button("0", () -> { quantity = 0; quantityTextBox.setText("0.0"); updateButtons(); updateEstimatedCost(); updateValidation(); });
        zeroButton.setTextFontScale(1.3f);

        add1Button = new Button("+1", () -> addQuantity(1.0));
        add1Button.setOutlineColor(darkerBuyColor1);
        add1Button.setTextFontScale(1.3f);

        remove1Button = new Button("-1", () -> addQuantity(-1.0));
        remove1Button.setOutlineColor(darkerSellColor1);
        remove1Button.setTextFontScale(1.3f);

        add10Button = new Button("+10", () -> addQuantity(10.0));
        add32Button = new Button("+32", () -> addQuantity(32.0));
        add64Button = new Button("+64", () -> addQuantity(64.0));
        add128Button = new Button("+128", () -> addQuantity(128.0));
        add10Button.setOutlineColor(darkerBuyColor1);
        add32Button.setOutlineColor(darkerBuyColor1);
        add64Button.setOutlineColor(darkerBuyColor1);
        add128Button.setOutlineColor(darkerBuyColor1);
        add10Button.setTextFontScale(1.3f);
        add32Button.setTextFontScale(1.3f);
        add64Button.setTextFontScale(1.3f);
        add128Button.setTextFontScale(1.3f);

        remove10Button = new Button("-10", () -> addQuantity(-10.0));
        remove32Button = new Button("-32", () -> addQuantity(-32.0));
        remove64Button = new Button("-64", () -> addQuantity(-64.0));
        remove128Button = new Button("-128", () -> addQuantity(-128.0));
        remove10Button.setOutlineColor(darkerSellColor1);
        remove32Button.setOutlineColor(darkerSellColor1);
        remove64Button.setOutlineColor(darkerSellColor1);
        remove128Button.setOutlineColor(darkerSellColor1);
        remove10Button.setTextFontScale(1.3f);
        remove32Button.setTextFontScale(1.3f);
        remove64Button.setTextFontScale(1.3f);
        remove128Button.setTextFontScale(1.3f);

        //quantitySlider = new HorizontalSlider();
        //quantitySlider.setSliderValue(0);

        // Estimated cost label displayed between quantity buttons and buy/sell buttons
        estimatedCostLabel = new Label("");
        estimatedCostLabel.setTextFontScale(0.8f);
        estimatedCostLabel.setAlignment(Alignment.CENTER);

        buyButton = TradingPanel.tradeButton(Texts.BUY.getString(), () -> onBuy.accept(quantity, price));
        buyButton.setBackgroundColor(darkerBuyColor1);
        buyButton.setHoverColor(darkerBuyColor2);
        buyButton.setPressedColor(darkerBuyColor3);
        buyButton.setOutlineColor(darkerBuyColor4);
        sellButton = TradingPanel.tradeButton(Texts.SELL.getString(), () -> onSell.accept(quantity, price));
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

        addChild(zeroButton);
        addChild(add1Button);
        addChild(remove1Button);
        addChild(add10Button);
        addChild(add32Button);
        addChild(add64Button);
        addChild(add128Button);
        addChild(remove10Button);
        addChild(remove32Button);
        addChild(remove64Button);
        addChild(remove128Button);
        //addChild(quantitySlider);
        addChild(estimatedCostLabel);
        addChild(buyButton);
        addChild(sellButton);

        quantityTextBox.setText(String.valueOf(quantity));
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

    public void setMarketOpen(boolean open) {
        this.marketOpen = open;
        updateValidation();
    }
    public void setQuantity(double quantity)
    {
        quantity = MarketSettings.clampOrderAmount(quantity, maxQuantity); // T-179
        quantityTextBox.setText(String.valueOf(quantity));
        this.quantity =  quantity;
        updateButtons();
    }
    public double getQuantity()
    {
        return quantity;
    }
    public void setPrice(double price)
    {
        // to string with only 2 digits after comma
        String priceString = String.format( "%.2f", price);
        priceTextBox.setText(priceString);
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

        int rowHeight = defaultElementHeight;
        int twoRowHeight = rowHeight * 2 + spacing;
        int zeroWidth = (width - 5 * spacing) / 6;
        int smallBtnWidth = zeroWidth - 6; // SM-516: "+1" is short, give the width to "+128"
        int buttonAvail = width - zeroWidth - smallBtnWidth - 5 * spacing;
        int buttonWidth = (buttonAvail - 10) / 4;
        int wideButtonWidth = buttonAvail - 3 * buttonWidth;
        int rightStart = padding + zeroWidth + spacing + smallBtnWidth + spacing;
        int topY = quantityTextBox.getBottom() + spacing;

        zeroButton.setBounds(padding, topY, zeroWidth, twoRowHeight);
        add1Button.setBounds(zeroButton.getRight() + spacing, topY, smallBtnWidth, rowHeight);
        remove1Button.setBounds(zeroButton.getRight() + spacing, add1Button.getBottom() + spacing, smallBtnWidth, rowHeight);

        add10Button.setBounds(rightStart, topY, buttonWidth, rowHeight);
        add32Button.setBounds(add10Button.getRight() + spacing, topY, buttonWidth, rowHeight);
        add64Button.setBounds(add32Button.getRight() + spacing, topY, buttonWidth, rowHeight);
        add128Button.setBounds(add64Button.getRight() + spacing, topY, wideButtonWidth, rowHeight);

        remove10Button.setBounds(rightStart, add10Button.getBottom() + spacing, buttonWidth, rowHeight);
        remove32Button.setBounds(remove10Button.getRight() + spacing, remove10Button.getTop(), buttonWidth, rowHeight);
        remove64Button.setBounds(remove32Button.getRight() + spacing, remove32Button.getTop(), buttonWidth, rowHeight);
        remove128Button.setBounds(remove64Button.getRight() + spacing, remove64Button.getTop(), wideButtonWidth, rowHeight);

        // Estimated cost label between remove buttons and buy/sell buttons
        estimatedCostLabel.setBounds(padding, remove10Button.getBottom()+spacing, width, StockMarketGuiElement.defaultElementHeight/2);

        buyButton.setBounds(padding, height-(StockMarketGuiElement.defaultElementHeight-padding), (width-spacing)/2, StockMarketGuiElement.defaultElementHeight);
        sellButton.setBounds(buyButton.getRight()+spacing, buyButton.getTop(), buyButton.getWidth(), buyButton.getHeight());


    }
    private void addQuantity(double amount)
    {
        quantity += amount;
        if(quantity < 0)
            quantity = 0;
        quantity = MarketSettings.clampOrderAmount(quantity, maxQuantity); // T-179
        quantityTextBox.setText(String.valueOf(quantity));
        updateButtons();
        updateEstimatedCost();
        updateValidation();
    }
    private void updateButtons()
    {
        remove1Button.setEnabled(quantity >= 1);
        remove10Button.setEnabled(quantity >= 10);
        remove32Button.setEnabled(quantity >= 32);
        remove64Button.setEnabled(quantity >= 64);
        remove128Button.setEnabled(quantity >= 128);
    }

    /**
     * Updates the estimated cost label based on current quantity and price.
     * Colors the text red if the player cannot afford the trade.
     */
    private void updateEstimatedCost()
    {
        double cost = quantity * price;
        String costText = Component.translatable(Texts.ESTIMATED_COST, String.format(Locale.ROOT, "%.2f", cost), currencyName).getString();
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
    private void updateValidation()
    {
        double cost = quantity * price;
        boolean validInput = quantity > 0 && price > 0;
        buyButton.setEnabled(marketOpen && validInput && cost <= moneyBalance);
        sellButton.setEnabled(marketOpen && validInput && quantity <= itemBalance);
    }
}
