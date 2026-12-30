package net.kroia.stockmarket.screen.uiElements;

import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.util.StockMarketGuiElement;

/** A fixed text, word-wrapped to the width it is placed with. */
public final class WrappedText extends StockMarketGuiElement {

    private static final int INSET = 2, LINE_GAP = 3;

    private final String text;
    private String[] lines = {};

    /** @param text the text to show */
    public WrappedText(String text) {
        this.text = text;
        setEnableBackground(false);
        setEnableOutline(false);
    }

    /** @return the whole text, without line breaks added by wrapping */
    public String getText() { return text; }

    /**
     * Wraps the text to {@code width} and sets the bounds; the parent must already be attached to its screen.
     *
     * @return the height the text needs
     */
    public int place(int x, int y, int width) {
        lines = GuiElement.wrapText(text, Math.max(1, width - 2 * INSET), this::getTextWidth).split("\n");
        int height = lines.length * (getTextHeight() + LINE_GAP) + LINE_GAP;
        setBounds(x, y, width, height);
        return height;
    }

    @Override
    protected void render() {
        for (int i = 0; i < lines.length; i++) drawText(lines[i], INSET, LINE_GAP + i * (getTextHeight() + LINE_GAP));
    }

    @Override
    protected void layoutChanged() {}
}
