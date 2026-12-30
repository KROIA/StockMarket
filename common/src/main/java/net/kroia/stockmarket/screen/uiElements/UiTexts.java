package net.kroia.stockmarket.screen.uiElements;

import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.util.StockMarketGuiElement;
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
     * SM-550: gives {@code element} a short tooltip.
     *
     * @param element the element
     * @param key     the full lang key
     * @return the element
     */
    public static <T extends GuiElement> T tip(T element, String key) {
        element.setHoverTooltipSupplier(() -> Component.translatable(key).getString());
        element.setHoverTooltipFontScale(StockMarketGuiElement.hoverToolTipFontSize);
        element.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
        return element;
    }
}
