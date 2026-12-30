package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.SortableListHeader;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.layout.LayoutVertical;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * SM-441: the pieces every list of the investment screens is built from: a scrollable list view below a
 * {@link SortableListHeader}, rows whose cells follow the header's column geometry, and an item cell (icon + name).
 */
final class InvestmentTable
{
    private InvestmentTable() {}

    /** Row height of the lists. */
    static final int ROW = 12;

    /** Space between a cell's text and the edge its text is aligned to, as in {@link SortableListHeader}. */
    private static final int CELL_PADDING = 3;
    /** Column titles, to see whether a header's words fit (the header widget does not give them out). */
    private static final java.util.Map<SortableListHeader.Column<?>, String> TITLES = new java.util.WeakHashMap<>();

    /** A flexible column whose title {@link #place} keeps readable. */
    static <T> SortableListHeader.Column<T> col(String key, float weight, GuiElement.Alignment alignment,
                                               java.util.Comparator<T> comparator, String tip)
    {
        String title = InvestmentUi.tr(key);
        SortableListHeader.Column<T> c = SortableListHeader.Column.flexible(title, weight, alignment, comparator);
        TITLES.put(c, title);
        return tip == null ? c : c.tooltip(InvestmentUi.tr(tip));
    }

    /**
     * @param sample a typical cell text of the column
     * @return the weight that shares a table's width by what each column needs: its title or a typical value
     */
    static float need(String key, String sample)
    {
        Label probe = InvestmentUi.label("");
        return Math.max(probe.getTextWidth(InvestmentUi.tr(key)) + 8, probe.getTextWidth(sample) + 6);
    }

    /** The header font is the larger one: the rows' size as soon as a title does not fit its column. */
    private static void fitHeader(SortableListHeader<?> header)
    {
        header.setTextFontScale(1f);
        for (int k = 0; k < header.getColumns().size(); k++)
        {
            String title = TITLES.get(header.getColumns().get(k));
            if (title != null && header.getTextWidth(title) + 8 > header.getColumnWidth(k)) // 8: padding + sort arrow
            {
                header.setTextFontScale(InvestmentUi.FONT);
                break;
            }
        }
    }

    /** Replaces the columns of a header (their widths follow the rows' texts) and keeps its sort order. */
    static <T> void columns(SortableListHeader<T> header, List<SortableListHeader.Column<T>> columns)
    {
        int sorted = header.getSortColumn();
        boolean ascending = header.isAscending();
        header.setColumns(columns);
        header.setSort(sorted, ascending);
        fitHeader(header);
    }

    /** @return the weight of an item column ({@link #need}): its title or the widest name, so names are not cut */
    static float needNames(java.util.stream.Stream<String> names)
    {
        Label probe = InvestmentUi.label("");
        int icon = 18; // icon, gap and the name label's padding
        return Math.max(need("col.item", "Gemstones"), names.mapToInt(n -> probe.getTextWidth(n) + icon).max().orElse(0));
    }

    /** @return a list view whose rows fill its width */
    static VerticalListView listView()
    {
        VerticalListView l = new VerticalListView();
        l.setLayout(new LayoutVertical(0, 0, true, false));
        return l;
    }

    /**
     * Places a header and its list: the header is as wide as the list without its scrollbar (MU-187 note).
     *
     * @param header the column header
     * @param list   the list view below it
     * @param x      left edge
     * @param y      top edge of the header
     * @param w      width of the list
     * @param h      height of header + list
     */
    static void place(SortableListHeader<?> header, VerticalListView list, int x, int y, int w, int h)
    {
        int hw = Math.max(0, w - list.getScrollbarThickness() - 1);
        header.setBounds(x, y, hw, SortableListHeader.DEFAULT_HEIGHT);
        // SM-503: the column geometry stays as wide as the rows, but the header bar must cover the scrollbar too:
        // a background-only filler child sits right of the header (children are not clipped to their parent).
        GuiElement filler = null;
        for (GuiElement c : header.getChilds())
            if (c instanceof Filler) filler = c;
        if (filler == null)
        {
            filler = new Filler();
            filler.setBackgroundColor(header.getBackgroundColor());
            header.addChild(filler);
        }
        filler.setBounds(hw, 0, w - hw, SortableListHeader.DEFAULT_HEIGHT);
        fitHeader(header);
        list.setBounds(x, header.getBottom(), w, Math.max(0, h - SortableListHeader.DEFAULT_HEIGHT));
    }

    /**
     * Rebuilds a list in the header's sort order.
     *
     * @param header the header that sorts
     * @param list   the list view
     * @param rows   the data rows
     * @param cells  builds the cells of a row, one per column
     */
    static <T> void refill(SortableListHeader<T> header, VerticalListView list, List<T> rows, Function<T, List<GuiElement>> cells)
    {
        header.refill(list, rows, r -> new Row<>(header, r, cells.apply(r)));
    }

    /** @return the data of the rows in the order the list shows them (GUI tests) */
    @SuppressWarnings("unchecked")
    static <T> List<T> shown(VerticalListView list)
    {
        List<T> out = new ArrayList<>();
        for (GuiElement e : list.getChilds())
            if (e instanceof Row<?> r) out.add((T) r.data);
        return out;
    }

    /** An icon + name cell; the id may be an index key (SM-466: name and icon come from the index list). */
    static GuiElement itemCell(ItemID id)
    {
        return new ItemCell(id, null);
    }

    /**
     * SM-466: an icon + name cell with a hover text (the legs of an index position).
     *
     * @param tip gives the text, or null for none; a null result shows no tooltip
     */
    static GuiElement itemCell(ItemID id, java.util.function.Supplier<String> tip)
    {
        return new ItemCell(id, tip);
    }

    /** A value label with a colour: red for a negative number, green for a positive one when {@code colored}. */
    static Label num(String text, long sign, boolean colored)
    {
        Label l = InvestmentUi.value();
        l.setText(text);
        if (colored && sign != 0) l.setTextColor(sign < 0 ? InvestmentUi.TEXT_WARN : InvestmentUi.TEXT_GOOD);
        return l;
    }

    /** Draws only the (default) background; widens a header over its list's scrollbar. */
    private static final class Filler extends GuiElement
    {
        Filler() { setEnableOutline(false); }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {}
    }

    /** One list row; its cells follow the column geometry of the header. */
    static final class Row<T> extends GuiElement
    {
        private final SortableListHeader<T> header;
        private final List<GuiElement> cells;
        /** The data shown by the row. */
        final T data;

        Row(SortableListHeader<T> header, T data, List<GuiElement> cells)
        {
            this.header = header;
            this.data = data;
            this.cells = cells;
            setHeight(ROW);
            for (GuiElement c : cells) addChild(c);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            for (int k = 0; k < cells.size() && k < header.getColumns().size(); k++)
            {
                // the header pads its titles, so the texts below do too: otherwise a right-aligned number runs into the next column
                int pad = cells.get(k) instanceof Label ? CELL_PADDING : 0;
                boolean right = pad > 0 && ((Label) cells.get(k)).getAlignment() == Alignment.RIGHT;
                cells.get(k).setBounds(header.getColumnX(k) + (right ? 0 : pad), 0,
                        Math.max(0, header.getColumnWidth(k) - pad), getHeight());
            }
        }
    }

    private static final class ItemCell extends GuiElement
    {
        private final ItemView icon = new ItemView();
        private final Label name;

        ItemCell(ItemID id, java.util.function.Supplier<String> tip)
        {
            icon.setItemStack(InvestmentIndices.stack(id));
            icon.setShowTooltip(!InvestmentIndices.isIndex(id));
            name = InvestmentUi.label(InvestmentIndices.name(id));
            if (tip == null) net.kroia.stockmarket.screen.uiElements.UiTexts.shorten(name);
            else name.setEllipsisEnabled(true); // the cell has its own hover text
            if (tip != null)
            {
                setHoverTooltipSupplier(tip);
            }
            addChild(icon);
            addChild(name);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            int s = Math.min(10, getHeight());
            icon.setBounds(1, (getHeight() - s) / 2, s, s);
            name.setBounds(s + 3, 0, Math.max(0, getWidth() - s - 3), getHeight());
        }
    }
}
