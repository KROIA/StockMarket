package net.kroia.stockmarket.screen.uiElements;

import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketMod;
import net.minecraft.network.chat.Component;

/** Small text helpers of the trading screen's lists. */
public final class UiTexts {

    private UiTexts() {}

    /**
     * SM-551: the grey line of an empty list: "Loading..." until the first answer, then what is missing.
     *
     * @param loaded  whether the list's data arrived
     * @param textKey the empty text, below {@code gui.stockmarket.}
     * @return a centred grey label
     */
    public static Label emptyLine(boolean loaded, String textKey) {
        Label l = new Label(Component.translatable("gui." + StockMarketMod.MOD_ID + "." + (loaded ? textKey : "list.loading")).getString());
        l.setTextFontScale(0.8f);
        l.setTextColor(0xFFB0B0B0);
        l.setAlignment(Label.Alignment.CENTER);
        l.setHeight(24);
        return l;
    }

    /**
     * Shortens a too long label with "..." and shows the full text on hover.
     *
     * @param label the label
     * @return the label
     */
    public static Label shorten(Label label) {
        label.setEllipsisEnabled(true);
        label.setHoverTooltipSupplier(() -> label.getDisplayedText().equals(label.getText()) ? "" : label.getText());
        return label;
    }

    /**
     * The width a label needs for the longest of the given words, so a fixed column does not cut a translation.
     *
     * @param label the label the word is shown in
     * @param min   the narrowest width
     * @param keys  the words it can show, below {@code gui.stockmarket.}
     * @return the width
     */
    public static int widthFor(Label label, int min, String... keys) {
        for (String key : keys)
            min = Math.max(min, label.getTextWidth(Component.translatable("gui." + StockMarketMod.MOD_ID + "." + key).getString())
                    + 2 * label.getPadding() + 8); // 8: a gap to the next column
        return min;
    }

    /**
     * SM-550: gives {@code element} a short tooltip.
     *
     * @param element the element
     * @param key     the full lang key
     * @return the element
     */
    public static <T extends GuiElement> T tip(T element, String key) {
        element.setHoverTooltipSupplier(() -> Component.translatable(key).getString());
        return element;
    }
}
