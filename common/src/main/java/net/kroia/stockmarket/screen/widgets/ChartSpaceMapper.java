package net.kroia.stockmarket.screen.widgets;

import org.jetbrains.annotations.Nullable;

/**
 * SM-447 (sketch, no implementation yet): the time/price to chart pixel mapping that BankSystem's drawing core (BS-319)
 * calls to place script shapes on a display's candlestick chart. A script's x is a real timestamp (epoch ms, the
 * candles' {@code openTimestamp}), y a real price.
 * <p>
 * The chart itself is indexed by candle, not by time: {@link CandlestickChart#toCanvasSpaceX(long)} takes a candle index
 * (0 = newest, counting back) and {@link CandlestickChart#toCanvasSpaceY(double)} a real price. An implementation
 * therefore converts the timestamp to a fractional candle index from the chart's loaded candles (interpolating between
 * the candles that enclose it, extrapolating with the candle delta beyond the newest), then goes through the chart's own
 * transform, so shapes stay on the candles when the view moves. It is read on the client every frame, after the
 * candles were drawn.
 */
public interface ChartSpaceMapper {

    /**
     * @param timeMs real timestamp in ms
     * @param price  real price
     * @return {x, y} in the chart element's coordinates (as {@code CandlestickChart.getCanvasBounds()}), or null while the
     *         chart has no candles to map the time with
     */
    int @Nullable [] toPixel(long timeMs, double price);

    /**
     * @return the plot area {x, y, width, height} in the same pixel coordinates; shapes are clipped to it (scissor), so a point outside the
     *         view is not drawn
     */
    int[] plotArea();
}
