package net.kroia.stockmarket.screen.uiElements.trading_panel;

import net.kroia.modutilities.ColorUtilities;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.screen.UI_Colors;
import net.kroia.stockmarket.screen.uiElements.Numbers;
import net.kroia.stockmarket.util.StockMarketGuiElement;

import java.util.function.DoubleConsumer;

/**
 * SM-551: the quantity buttons of the four order panels: 0, +1/+10/+64/+320 over -1/-10/-64/-320, and Max (top: the
 * most that can be bought, bottom: everything that can be sold). Unusable buttons stay in place, greyed out with the
 * reason as tooltip.
 */
final class StepButtons {
    private static final int[] STEPS = {1, 10, 64, 320};
    /** Column widths relative to each other: 0, the four steps, Max. */
    private static final int[] WEIGHTS = {12, 18, 24, 24, 30, 26};

    private final Button zero;
    private final Button[] plus = new Button[STEPS.length];
    private final Button[] minus = new Button[STEPS.length];
    private final Button maxBuy;
    private final Button maxSell;

    /**
     * @param parent  the panel the buttons are added to
     * @param add     adds a (signed) step to the quantity
     * @param onZero  clears the quantity
     * @param onMax   sets the quantity to the given maximum: {@code true} = buy, {@code false} = sell
     */
    StepButtons(GuiElement parent, DoubleConsumer add, Runnable onZero, java.util.function.Consumer<Boolean> onMax) {
        int buyColor = ColorUtilities.setBrightness(UI_Colors.buyColorGreen_dark, 0.8f);
        int sellColor = ColorUtilities.setBrightness(UI_Colors.sellColorRed_dark, 0.8f);
        zero = button(parent, "0", GuiElement.DEFAULT_OUTLINE_COLOR, onZero);
        for (int i = 0; i < STEPS.length; i++) {
            int step = STEPS[i];
            plus[i] = button(parent, "+" + step, buyColor, () -> add.accept(step));
            minus[i] = button(parent, "-" + step, sellColor, () -> add.accept(-step));
        }
        String max = TradingPanel.text("max");
        maxBuy = button(parent, max, buyColor, () -> onMax.accept(true));
        maxSell = button(parent, max, sellColor, () -> onMax.accept(false));
    }

    private static Button button(GuiElement parent, String text, int outline, Runnable onClick) {
        Button b = new Button(text, onClick);
        b.setOutlineColor(outline);
        parent.addChild(b);
        return b;
    }

    /** Places the two rows; @return the bottom of the lower row */
    int layout(int x, int y, int width) {
        int spacing = StockMarketGuiElement.spacing;
        int row = StockMarketGuiElement.defaultElementHeight;
        int free = width - (WEIGHTS.length - 1) * spacing;
        int total = 0;
        for (int w : WEIGHTS) total += w;
        int left = x;
        for (int col = 0; col < WEIGHTS.length; col++) {
            int w = col == WEIGHTS.length - 1 ? x + width - left : free * WEIGHTS[col] / total;
            if (col == 0) {
                zero.setBounds(left, y, w, 2 * row + spacing);
            } else {
                Button top = col <= STEPS.length ? plus[col - 1] : maxBuy;
                Button bottom = col <= STEPS.length ? minus[col - 1] : maxSell;
                top.setBounds(left, y, w, row);
                bottom.setBounds(left, y + row + spacing, w, row);
            }
            left += w + spacing;
        }
        return y + 2 * row + spacing;
    }

    /**
     * @param quantity the current quantity
     * @param buyMax   the most that can be bought, 0 if nothing
     * @param sellMax  the most that can be sold, 0 if nothing
     */
    void update(double quantity, double buyMax, double sellMax) {
        for (int i = 0; i < STEPS.length; i++) {
            TradingPanel.gate(minus[i], quantity >= STEPS[i] ? null
                    : quantity <= 0 ? TradingPanel.reason("enter_quantity") : TradingPanel.reason("below_step"));
        }
        TradingPanel.gate(maxBuy, buyMax > 0 ? null : TradingPanel.reason("not_enough_money"), TradingPanel.text("max_buy.tooltip"));
        TradingPanel.gate(maxSell, sellMax > 0 ? null : TradingPanel.reason("not_enough_items"), TradingPanel.text("max_sell.tooltip"));
    }

    /** @return {@code real} rounded down to the two decimals an amount can have */
    static double floor(double real) {
        return Math.floor(real * 100 + 1e-6) / 100;
    }
}
