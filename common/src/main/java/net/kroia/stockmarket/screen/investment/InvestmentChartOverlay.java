package net.kroia.stockmarket.screen.investment;

import net.kroia.modutilities.gui.geometry.Rectangle;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;

import java.util.ArrayList;
import java.util.List;

/**
 * SM-440: the fixed price lines of an investment position in the trade chart: entry, margin call and liquidation, and
 * the dashed preview lines of the order being entered. Also writes "TP" / "SL" next to the draggable tags that
 * {@link net.kroia.stockmarket.screen.widgets.OrderMarkerOverlay} draws for the take profits and the stop loss.
 * Not interactive.
 */
class InvestmentChartOverlay implements CandlestickChart.Overlay
{
    static final int ENTRY = 0xFFE0E0E0, MARGIN_CALL = 0xFFE8901C, LIQUIDATION = 0xFFFF3B3B;
    static final int TP = 0xFF3FFF8B, SL = 0xFFFF716C;
    private static final float FONT = 0.7f;

    /**
     * One horizontal line.
     *
     * @param price  raw price
     * @param color  ARGB colour
     * @param dashed dashed (preview, entry) or solid
     * @param label  text at the left end of the line
     */
    record Line(long price, int color, boolean dashed, String label) {}

    /**
     * A short label written left of a draggable tag.
     *
     * @param price raw price of the tag
     * @param text  e.g. "TP" or "SL"
     * @param color text colour
     */
    record Tag(long price, String text, int color) {}

    private List<Line> lines = new ArrayList<>();
    private List<Tag> tags = new ArrayList<>();
    /** SM-466: prices may be negative (an index with a short leg); only 0 means "no line". */
    private boolean signed;

    /** @param signed true to draw lines at negative prices too */
    void setSigned(boolean signed) { this.signed = signed; }

    /** Replaces the lines and tags drawn from the next frame on. */
    void set(List<Line> lines, List<Tag> tags)
    {
        this.lines = lines;
        this.tags = tags;
    }

    /** @return the lines of the last {@link #set} (GUI tests) */
    List<Line> getLines()
    {
        return lines;
    }

    @Override
    public void render(CandlestickChart chart)
    {
        Rectangle b = chart.getCanvasBounds();
        for (Line l : lines)
        {
            if (l.price() == 0 || (l.price() < 0 && !signed)) continue;
            int y = chart.toCanvasSpaceY(InvestmentUi.real(l.price()));
            if (y < b.y || y > b.y + b.height) continue;
            if (l.dashed())
                for (int x = b.x; x < b.x + b.width; x += 8)
                    chart.drawRect(x, y, Math.min(4, b.x + b.width - x), 1, l.color());
            else
                chart.drawRect(b.x, y, b.width, 1, l.color());
            String text = l.label() + " " + InvestmentUi.money(l.price());
            chart.drawText(text, b.x + 2, y - chart.getTextHeight(), l.color(), FONT);
        }
        int tagX = b.x + b.width / 2; // OrderMarkerOverlay starts its handles in the middle of the canvas
        for (Tag t : tags)
        {
            int y = chart.toCanvasSpaceY(InvestmentUi.real(t.price()));
            if (y < b.y || y > b.y + b.height) continue;
            // getTextWidth already includes the chart's own text scale, the tag is drawn at FONT
            int w = (int) Math.ceil(chart.getTextWidth(t.text()) / chart.getTextFontScale() * FONT);
            chart.drawRect(tagX - w - 6, y - 7, w + 4, 14, 0xCC202020);
            chart.drawText(t.text(), tagX - w - 4, y - 3, t.color(), FONT);
        }
    }
}
