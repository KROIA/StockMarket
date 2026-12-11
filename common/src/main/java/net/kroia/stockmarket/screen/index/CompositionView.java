package net.kroia.stockmarket.screen.index;

import net.kroia.modutilities.gui.elements.PieChart;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SM-465 (design I28): the composition of an index: a pie chart of the share of each item in the gross value
 * ({@code |quantity| x price}), above a full-width table with the columns Item, Qty, Price, Value and Share. Hovering a
 * slice shows name, quantity and share. Used by the index settings screen (read only) and the Create Index tab (live).
 * Items that are short (negative quantity) show "short" in red; an item priced from its market preset (the market does
 * not exist yet) gets a lighter slice and "~" before the price.
 */
public class CompositionView extends StockMarketGuiElement {

    /**
     * One row of the composition.
     *
     * @param stack     the item to draw
     * @param name      display name
     * @param quantity  signed quantity
     * @param price     price of one item in money units, or NaN when unknown (then it has no slice)
     * @param estimated the price comes from a market preset, not from a market
     */
    public record Part(ItemStack stack, String name, int quantity, double price, boolean estimated) {
        /** @return the part's gross value {@code |quantity| x price}, 0 when the price is unknown */
        public double value() { return Double.isNaN(price) ? 0 : Math.abs(quantity) * price; }
    }

    /** Slice colours, cycled. */
    private static final int[] PALETTE = {0xFF4E79C4, 0xFFE08A2E, 0xFF5BAA5B, 0xFFC4505A, 0xFF8A62B8,
            0xFF3FA6B0, 0xFFC9B23C, 0xFFB86A9A, 0xFF7E8C99, 0xFFA8734A};
    private static final int ROW_H = 18;

    private final PieChart pie = new PieChart();
    private final List<Part> parts = new ArrayList<>();
    /** Part index of every pie slice. */
    private final List<Integer> sliceParts = new ArrayList<>();
    private double total;
    private int pieHeight = 120;
    private boolean showTable = true;

    public CompositionView() {
        setEnableBackground(false);
        setEnableOutline(false);
        addChild(pie);
        IndexClient.tipText(pie, this::sliceTooltip);
    }

    /** @param show whether the table below the pie is drawn (default true) */
    public void setShowTable(boolean show) { this.showTable = show; }

    /** @param height height of the pie area in pixels (default 120) */
    public void setPieHeight(int height) { this.pieHeight = height; layoutChanged(); }

    /** @return the height this view needs for its current rows */
    public int getPreferredHeight() { return pieHeight + (showTable ? (parts.size() + 1) * ROW_H : 0) + 2 * padding; }

    /**
     * Shows a new composition.
     *
     * @param newParts the rows, in leg order
     */
    public void setParts(List<Part> newParts) {
        parts.clear();
        parts.addAll(newParts);
        total = 0;
        for (Part p : parts) total += p.value();
        List<PieChart.Slice> slices = new ArrayList<>();
        sliceParts.clear();
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            if (p.value() <= 0) continue;
            int color = PALETTE[i % PALETTE.length];
            slices.add(new PieChart.Slice(p.value(), p.estimated() ? (color & 0x00FFFFFF) | 0x88000000 : color));
            sliceParts.add(i);
        }
        pie.setSlices(slices);
        setHeight(getPreferredHeight());
        layoutChanged();
    }

    private double share(Part p) { return total <= 0 ? 0 : p.value() / total * 100.0; }

    private String sliceTooltip() {
        int s = pie.getHoveredSlice();
        if (s < 0 || s >= sliceParts.size()) return "";
        Part p = parts.get(sliceParts.get(s));
        return String.format(Locale.ROOT, "%s x%d  %.1f %%", p.name(), p.quantity(), share(p));
    }

    @Override
    protected void layoutChanged() {
        int size = Math.min(pieHeight, getWidth() - 2 * padding);
        pie.setBounds((getWidth() - size) / 2, padding, size, size);
    }

    @Override
    protected void render() {
        if (!showTable) return;
        int y = pieHeight + padding;
        int w = getWidth();
        // columns: item (rest) | qty | price | value | share
        int share = w - 60, value = share - 90, price = value - 80, qty = price - 50;
        drawRect(0, y, w, ROW_H, 0x40FFFFFF);
        drawText(IndexClient.tr("composition.item"), 22, y + 5, 0xFFDDDDDD, 0.9f);
        drawText(IndexClient.tr("composition.qty"), qty, y + 5, 0xFFDDDDDD, 0.9f);
        drawText(IndexClient.tr("composition.price"), price, y + 5, 0xFFDDDDDD, 0.9f);
        drawText(IndexClient.tr("composition.value"), value, y + 5, 0xFFDDDDDD, 0.9f);
        drawText(IndexClient.tr("composition.share"), share, y + 5, 0xFFDDDDDD, 0.9f);
        y += ROW_H;
        for (int i = 0; i < parts.size(); i++, y += ROW_H) {
            Part p = parts.get(i);
            drawRect(2, y + 5, 6, 8, PALETTE[i % PALETTE.length]);
            drawItem(p.stack(), 10, y + 1);
            String name = p.name();
            drawText(name, 28, y + 5, 0xFFFFFFFF, 0.9f);
            boolean isShort = p.quantity() < 0;
            drawText((isShort ? "" : "") + p.quantity() + (isShort ? " " + IndexClient.tr("composition.short") : ""),
                    qty, y + 5, isShort ? 0xFFFF6060 : 0xFFFFFFFF, 0.9f);
            boolean known = !Double.isNaN(p.price());
            drawText(known ? (p.estimated() ? "~" : "") + fmt(p.price()) : "-", price, y + 5, 0xFFFFFFFF, 0.9f);
            drawText(known ? fmt(p.value()) : "-", value, y + 5, 0xFFFFFFFF, 0.9f);
            drawText(known && total > 0 ? String.format(Locale.ROOT, "%.1f %%", share(p)) : "-", share, y + 5, 0xFFFFFFFF, 0.9f);
        }
    }

    private static String fmt(double v) { return String.format(Locale.ROOT, "%.2f", v); }
}
