package net.kroia.stockmarket.screen.index;

import net.kroia.modutilities.gui.elements.PieChart;
import net.kroia.modutilities.gui.elements.SortableListHeader;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * SM-465 (design I28): the composition of an index: a pie chart (right) of the share of each item in the gross value
 * ({@code |quantity| x price}), with a table on its left (sortable by click on a column title, MU {@code SortableListHeader}) with the columns Item, Qty, Price, Value and Share. The item icon sits on its slice and short items are hatched. Hovering a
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
    private final SortableListHeader<Part> header = new SortableListHeader<>();
    private final VerticalListView rows = new VerticalListView();
    private final List<Part> parts = new ArrayList<>();
    /** Part index of every pie slice. */
    private final List<Integer> sliceParts = new ArrayList<>();
    private double total;
    private int pieHeight = 120;
    private boolean showTable = true;
    private int minHeight = 0;

    public CompositionView() {
        setEnableBackground(false);
        setEnableOutline(false);
        addChild(pie);
        IndexClient.tipText(pie, this::sliceTooltip);
        LayoutVertical lv = new LayoutVertical();
        lv.stretchX = true;
        lv.stretchY = false;
        lv.padding = 0;
        lv.spacing = 0;
        rows.setLayout(lv);
        header.setColumns(List.of(
                SortableListHeader.Column.<Part>flexible(IndexClient.tr("composition.item"), 3, GuiElement.Alignment.LEFT, Comparator.comparing(Part::name)),
                SortableListHeader.Column.<Part>fixed(IndexClient.tr("composition.qty"), 60, GuiElement.Alignment.RIGHT, Comparator.comparingInt(Part::quantity)),
                SortableListHeader.Column.<Part>fixed(IndexClient.tr("composition.price"), 80, GuiElement.Alignment.RIGHT, Comparator.comparingDouble(Part::price)),
                SortableListHeader.Column.<Part>fixed(IndexClient.tr("composition.value"), 90, GuiElement.Alignment.RIGHT, Comparator.comparingDouble(Part::value)),
                SortableListHeader.Column.<Part>fixed(IndexClient.tr("composition.share"), 70, GuiElement.Alignment.RIGHT, Comparator.comparingDouble(Part::value))));
        header.setOnSortChanged(this::fillRows);
        addChild(header);
        addChild(rows);
    }

    /** @param show whether the table below the pie is drawn (default true) */
    public void setShowTable(boolean show) {
        this.showTable = show;
        header.setEnabled(show);
        rows.setEnabled(show);
    }

    /** @param height height of the pie area in pixels (default 120) */
    public void setPieHeight(int height) { this.pieHeight = height; layoutChanged(); }

    /** @param height SM-481: minimum height of the view, so a panel is filled (table list full height, pie centered) */
    public void setMinHeight(int height) { if (height == minHeight) return; this.minHeight = height; setHeight(getPreferredHeight()); layoutChanged(); }

    /** SM-481: highlights the slice of a part (index in the list given to setParts), -1 for none; parts without a slice clear it. */
    public void highlightPart(int partIndex) { pie.setHighlightedSlice(partIndex < 0 ? -1 : sliceParts.indexOf(partIndex)); }

    /** @return the height this view needs for its current rows */
    public int getPreferredHeight() { return Math.max(minHeight, Math.max(pieHeight, showTable ? SortableListHeader.DEFAULT_HEIGHT + parts.size() * ROW_H : 0) + 2 * padding); }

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
            int color = color(i);
            slices.add(new PieChart.Slice(p.value(), p.estimated() ? (color & 0x00FFFFFF) | 0x88000000 : color, p.stack(), p.quantity() < 0));
            sliceParts.add(i);
        }
        pie.setSlices(slices);
        if (showTable) fillRows();
        setHeight(getPreferredHeight());
        layoutChanged();
    }

    private static int color(int partIndex) { return PALETTE[partIndex % PALETTE.length]; }

    private void fillRows() {
        header.refill(rows, parts, RowView::new);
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
        if (!showTable) { // pie only: centred
            int size = Math.min(pieHeight, getWidth() - 2 * padding);
            pie.setBounds((getWidth() - size) / 2, padding, size, size);
            return;
        }
        if (getWidth() <= 0 || getHeight() <= 0) return; // SM-481: not sized yet
        // SM-476: table left, pie right
        int size = Math.max(0, Math.min(Math.min(pieHeight, getWidth() / 3), getHeight() - 2 * padding));
        pie.setBounds(getWidth() - size - padding, (getHeight() - size) / 2, size, size);
        int tw = pie.getLeft() - padding;
        header.setBounds(0, padding, tw, SortableListHeader.DEFAULT_HEIGHT);
        rows.setBounds(0, padding + SortableListHeader.DEFAULT_HEIGHT, tw, Math.max(0, Math.max(parts.size() * ROW_H, getHeight() - 2 * padding - SortableListHeader.DEFAULT_HEIGHT)));
    }

    @Override
    protected void render() {}

    private static String fmt(double v) { return String.format(Locale.ROOT, "%.2f", v); }

    /** One table row: colour swatch, icon, name and the numbers, aligned with the header columns. */
    private final class RowView extends GuiElement {
        private final Part part;

        RowView(Part part) {
            super(0, 0, 100, ROW_H);
            this.part = part;
            setEnableBackground(false);
            setEnableOutline(false);
        }

        @Override
        protected void layoutChanged() {}

        private boolean wasHover;

        @Override
        protected void render() {
            boolean over = isMouseOver(); // SM-476: hovering a row highlights its slice
            if (over) pie.setHighlightedSlice(sliceParts.indexOf(parts.indexOf(part)));
            else if (wasHover) pie.setHighlightedSlice(-1);
            wasHover = over;
            int w = getWidth();
            int[] cw = SortableListHeader.columnWidths(header.getColumns(), w);
            int[] cx = new int[cw.length];
            for (int i = 1; i < cw.length; i++) cx[i] = cx[i - 1] + cw[i - 1];
            drawRect(2, 5, 6, 8, color(parts.indexOf(part)));
            drawItem(part.stack(), 10, 1);
            drawText(part.name(), 28, 5, 0xFFFFFFFF, 0.9f);
            boolean isShort = part.quantity() < 0;
            right(String.valueOf(part.quantity()) + (isShort ? " " + IndexClient.tr("composition.short") : ""), cx[1] + cw[1] - 4, isShort ? 0xFFFF6060 : 0xFFFFFFFF);
            boolean known = !Double.isNaN(part.price());
            right(known ? (part.estimated() ? "~" : "") + fmt(part.price()) : "-", cx[2] + cw[2] - 4, 0xFFFFFFFF);
            right(known ? fmt(part.value()) : "-", cx[3] + cw[3] - 4, 0xFFFFFFFF);
            right(known && total > 0 ? String.format(Locale.ROOT, "%.1f %%", share(part)) : "-", cx[4] + cw[4] - 4, 0xFFFFFFFF);
        }

        private void right(String text, int xRight, int color) {
            drawText(text, xRight - Math.round(getTextWidth(text) * 0.9f), 5, color, 0.9f);
        }
    }
}
