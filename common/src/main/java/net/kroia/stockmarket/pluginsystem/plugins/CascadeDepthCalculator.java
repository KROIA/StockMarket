package net.kroia.stockmarket.pluginsystem.plugins;

import net.kroia.stockmarket.api.plugin.interaction.IVolumeDistributionCalculator;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;

/**
 * SM-437: cascade depth, the extra order-book volume of the default order-book plugin that is sized from the open
 * interest (design SM-426, section 5.1, drawing {@code oi_depth_shape.png}).
 * <p>
 * The layer is even per unit of log price (the same depth per percent of price), the same on both sides, and centred
 * on the market's target price. From the centre outward: a dead band without extra volume, a straight ramp up, a
 * plateau that reaches past the cover limit, and a ramp down of the same width as a reserve. The plateau height
 * {@code c} (items per unit of log price) makes the area of one side up to the cover limit equal the larger of the
 * long and short open interest, so a full liquidation cascade is absorbed at or before the cover limit.
 * <p>
 * A price level of width {@code tick} at price {@code p} then holds {@code c x weight x tick / p} items.
 * The pure math is static ({@link #shape}, {@link #weight}, {@link #density}); the instance holds the state the
 * plugin sets every tick ({@link #set}) and is registered on the market's order book like the default calculator.
 */
public final class CascadeDepthCalculator implements IVolumeDistributionCalculator
{
    /** Default cover limit in percent: a full long cascade moves the price to about -50 % (shorts: +100 %). */
    public static final float DEFAULT_COVER_PERCENT = 50f;
    /** Default dead band in percent below the centre (above: the same log distance, +11.1 %). */
    public static final float DEFAULT_DEAD_BAND_PERCENT = 10f;
    /** Default ramp width in percent, measured below the dead band (both ramps get the same log width). */
    public static final float DEFAULT_RAMP_PERCENT = 10f;
    /**
     * Relative change of the plateau height below which the {@link #getRevision revision} is not bumped. Keeps the
     * NetFlowPlugin from resampling its book measure on every small fill; a 1 % stale measure is negligible.
     */
    static final double REVISION_TOLERANCE = 0.01;

    /**
     * The layer's shape as distances from the centre in ln price (the same on both sides).
     *
     * @param dead    end of the dead band
     * @param rampEnd end of the ramp up = start of the plateau
     * @param limit   the cover limit (inside the plateau)
     * @param outer   end of the ramp down ({@code limit + rampEnd - dead})
     */
    public record Shape(double dead, double rampEnd, double limit, double outer)
    {
        /** @return the log width of one ramp */
        public double ramp() { return rampEnd - dead; }

        /** @return the area of one side up to the cover limit per unit of plateau height (straight ramps) */
        public double coverArea() { return limit - dead - ramp() / 2; }
    }

    /**
     * The shape for the three settings in percent, measured below the centre (the side a long cascade walks).
     * Sanitized: cover limit in [1, 95], dead band in [0, cover - 1], ramp in [0.1, cover - dead], so the
     * cover limit always lies on the plateau; NaN = default.
     *
     * @param coverPercent    how far a full cascade may move the price down, in percent
     * @param deadBandPercent the range around the centre without extra volume, in percent
     * @param rampPercent     the ramp width below the dead band, in percent
     * @return the shape in ln-price distances
     */
    public static Shape shape(float coverPercent, float deadBandPercent, float rampPercent)
    {
        double cover = clamp(Float.isNaN(coverPercent) ? DEFAULT_COVER_PERCENT : coverPercent, 1, 95);
        double dead = clamp(Float.isNaN(deadBandPercent) ? DEFAULT_DEAD_BAND_PERCENT : deadBandPercent, 0, cover - 1);
        double ramp = clamp(Float.isNaN(rampPercent) ? DEFAULT_RAMP_PERCENT : rampPercent, 0.1, cover - dead);
        double d = -Math.log(1 - dead / 100);
        double e = -Math.log(1 - (dead + ramp) / 100);
        double l = -Math.log(1 - cover / 100);
        return new Shape(d, e, l, l + (e - d));
    }

    /**
     * Relative height of the layer (0..1) at a distance from the centre: 0 in the dead band, straight ramps,
     * 1 on the plateau, 0 beyond the ramp down.
     *
     * @param absLnDistance |ln(price / centre)|
     * @param s             the shape
     * @return the weight in [0, 1], 0 for non-finite input
     */
    public static double weight(double absLnDistance, Shape s)
    {
        if (!Double.isFinite(absLnDistance)) return 0;
        double r = s.ramp();
        double up = Math.min(1, Math.max(0, (absLnDistance - s.dead()) / r));
        double down = Math.min(1, Math.max(0, (s.outer() - absLnDistance) / r));
        return Math.min(up, down);
    }

    /**
     * Plateau height: the area of one side up to the cover limit equals the larger open interest.
     *
     * @param openInterestLong  long open interest in items
     * @param openInterestShort short open interest in items
     * @param s                 the shape
     * @return items per unit of ln price, 0 without open interest or for invalid input
     */
    public static double density(double openInterestLong, double openInterestShort, Shape s)
    {
        double oi = Math.max(openInterestLong, openInterestShort);
        if (!(oi > 0) || !Double.isFinite(oi) || !(s.coverArea() > 0)) return 0;
        return oi / s.coverArea();
    }

    /**
     * Items the layer holds on one side between the centre and a distance (straight ramps, closed form).
     *
     * @param lnDistance distance from the centre in ln price, &gt;= 0
     * @param density    plateau height (items per unit of ln price)
     * @param s          the shape
     * @return the items, &gt;= 0
     */
    public static double cumulative(double lnDistance, double density, Shape s)
    {
        double r = s.ramp();
        double x = Math.max(0, lnDistance);
        double a = 0;
        if (x > s.dead()) { double t = Math.min(x, s.rampEnd()) - s.dead(); a += t * t / (2 * r); }
        if (x > s.rampEnd()) a += Math.min(x, s.limit()) - s.rampEnd();
        if (x > s.limit()) { double t = Math.min(x, s.outer()) - s.limit(); a += t - t * t / (2 * r); }
        return a * density;
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    /**
     * Immutable state, swapped as a whole (volatile), so the order book's reads never see half an update.
     *
     * @param centre  real price the layer is centred on (the target price)
     * @param density plateau height in items per unit of ln price, 0 = no layer
     * @param shape   the shape
     */
    private record State(double centre, double density, Shape shape) {}

    private volatile State state = new State(0, 0, shape(DEFAULT_COVER_PERCENT, DEFAULT_DEAD_BAND_PERCENT, DEFAULT_RAMP_PERCENT));
    /** Bumped when the density moved more than {@link #REVISION_TOLERANCE} or the shape changed. */
    private volatile long revision = 0;
    /** Density at the last revision bump. */
    private double revisionDensity = 0;

    /**
     * Sets the layer (plugin, once per tick). Switched off = density 0.
     *
     * @param enabled           the on/off setting
     * @param centre            the target price (real, &gt; 0; otherwise no layer)
     * @param openInterestLong  long open interest in items
     * @param openInterestShort short open interest in items
     * @param shape             the shape from the settings ({@link #shape})
     */
    public void set(boolean enabled, double centre, double openInterestLong, double openInterestShort, Shape shape)
    {
        double c = enabled && centre > 0 && Double.isFinite(centre) ? density(openInterestLong, openInterestShort, shape) : 0;
        State old = state;
        boolean bump = !shape.equals(old.shape)
                || (c == 0) != (revisionDensity == 0)
                || Math.abs(c - revisionDensity) > REVISION_TOLERANCE * revisionDensity;
        state = new State(centre, c, shape);
        if (bump)
        {
            revisionDensity = c;
            revision++;
        }
    }

    /** @return the plateau height in items per unit of ln price (0 = no layer) */
    public double getDensity() { return state.density(); }

    /** @return the centre price the layer was last set for */
    public double getCentre() { return state.centre(); }

    /** @return the current shape */
    public Shape getShape() { return state.shape(); }

    /** {@inheritDoc} Bumped when the plateau height changed by more than 1 % or the shape changed. */
    @Override
    public long getRevision() { return revision; }

    /**
     * {@inheritDoc} The layer ignores the order book's centre (the fair price): it is centred on the target price set
     * through {@link #set}. Included in the static profile on purpose, so the NetFlowPlugin's book measure sees it.
     */
    @Override
    public float getVolume(double marketPrice, double volumePickPrice)
    {
        State s = state;
        if (!(s.density() > 0) || !(volumePickPrice > 0)) return 0;
        double w = weight(Math.abs(Math.log(volumePickPrice / s.centre())), s.shape());
        if (w <= 0) return 0;
        return (float) (s.density() * w * MarketManager.convertToRealAmountStatic(1) / volumePickPrice);
    }
}
