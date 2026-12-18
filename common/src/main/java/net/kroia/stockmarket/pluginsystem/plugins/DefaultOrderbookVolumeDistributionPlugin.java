package net.kroia.stockmarket.pluginsystem.plugins;

import net.kroia.modutilities.NbtCompat;


import io.netty.buffer.ByteBuf;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.api.plugin.interaction.IPluginMarket;
import net.kroia.stockmarket.api.plugin.interaction.IPluginOrderBook;
import net.kroia.stockmarket.api.plugin.interaction.IVolumeDistributionCalculator;
import net.kroia.stockmarket.pluginsystem.interaction.MarketInterface;
import net.kroia.stockmarket.pluginsystem.plugin.ServerPlugin;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.kroia.modutilities.Tuple;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class DefaultOrderbookVolumeDistributionPlugin extends ServerPlugin<DefaultOrderbookVolumeDistributionPlugin.Settings, DefaultOrderbookVolumeDistributionPlugin.RuntimeStreamData> {

    /**
     * Custom settings record for volume scale and convergence speed parameters.
     *
     * @param trendPeriodMinutes trend accumulation: time constant of the price's moving average (minutes)
     * @param trendGain          trend accumulation: gain k of the side factor {@code exp(k * ln(price / MA))}
     * @param trendMaxFactor     trend accumulation: clamp of the side factor to [1 / max, max]; 1 = off
     * @param roundLevelScale    T-212: round-level cluster scale S, multiple of the near-price depth; 0 = off
     * @param roundLevelWidth    T-212: cluster width sigma in ln price
     * @param roundLevelRange    T-212: distance e-fold lambda in ln price (how far from the price clusters stay visible)
     * @param wallPeriodMinutes  SM-340 slow-average wall: time constant of the slow moving average of ln price (minutes);
     *                           &lt;= 0 = wall off
     * @param wallDeadZone       SM-340: half width of the dead zone around the slow average in ln price (0.15 = about
     *                           +-15%); no extra volume inside it
     * @param wallStrength       SM-340: extra depth per unit of ln distance beyond the dead zone, in multiples of the
     *                           normal near-price depth; &lt;= 0 = wall off
     * @param wallCap            SM-340: maximum extra depth, same unit as the strength; &lt;= 0 = wall off
     * @param cascadeEnabled         SM-437: cascade depth from the open interest on/off
     * @param cascadeCoverPercent    SM-437: how far a full liquidation cascade may move the price down, in percent
     *                               (upward the same log distance applies, 50 = +100 %)
     * @param cascadeDeadBandPercent SM-437: range around the target price without extra volume, in percent
     * @param cascadeRampPercent     SM-437: width of the ramps (up after the dead band, down after the cover limit),
     *                               in percent
     */
    public record Settings(float volumeScale, float speed, float accumulationRate, float decumulationRate, boolean resetVolume,
                           float trendPeriodMinutes, float trendGain, float trendMaxFactor,
                           float roundLevelScale, float roundLevelWidth, float roundLevelRange,
                           float wallPeriodMinutes, float wallDeadZone, float wallStrength, float wallCap,
                           boolean cascadeEnabled, float cascadeCoverPercent, float cascadeDeadBandPercent,
                           float cascadeRampPercent) {
        /** Settings with the default cascade depth (SM-437). */
        public Settings(float volumeScale, float speed, float accumulationRate, float decumulationRate, boolean resetVolume,
                        float trendPeriodMinutes, float trendGain, float trendMaxFactor,
                        float roundLevelScale, float roundLevelWidth, float roundLevelRange,
                        float wallPeriodMinutes, float wallDeadZone, float wallStrength, float wallCap) {
            this(volumeScale, speed, accumulationRate, decumulationRate, resetVolume, trendPeriodMinutes, trendGain, trendMaxFactor,
                    roundLevelScale, roundLevelWidth, roundLevelRange, wallPeriodMinutes, wallDeadZone, wallStrength, wallCap,
                    DEFAULT_CASCADE_ENABLED, CascadeDepthCalculator.DEFAULT_COVER_PERCENT,
                    CascadeDepthCalculator.DEFAULT_DEAD_BAND_PERCENT, CascadeDepthCalculator.DEFAULT_RAMP_PERCENT);
        }

        /** Settings with the default slow-average wall (SM-340). */
        public Settings(float volumeScale, float speed, float accumulationRate, float decumulationRate, boolean resetVolume,
                        float trendPeriodMinutes, float trendGain, float trendMaxFactor,
                        float roundLevelScale, float roundLevelWidth, float roundLevelRange) {
            this(volumeScale, speed, accumulationRate, decumulationRate, resetVolume, trendPeriodMinutes, trendGain, trendMaxFactor,
                    roundLevelScale, roundLevelWidth, roundLevelRange,
                    DEFAULT_WALL_PERIOD_MINUTES, DEFAULT_WALL_DEAD_ZONE, DEFAULT_WALL_STRENGTH, DEFAULT_WALL_CAP);
        }

        /** Settings with the default round-level clusters and wall. */
        public Settings(float volumeScale, float speed, float accumulationRate, float decumulationRate, boolean resetVolume,
                        float trendPeriodMinutes, float trendGain, float trendMaxFactor) {
            this(volumeScale, speed, accumulationRate, decumulationRate, resetVolume, trendPeriodMinutes, trendGain, trendMaxFactor,
                    DEFAULT_ROUND_LEVEL_SCALE, DEFAULT_ROUND_LEVEL_WIDTH, DEFAULT_ROUND_LEVEL_RANGE);
        }

        public Settings(float volumeScale, float speed, float accumulationRate, float decumulationRate) {
            this(volumeScale, speed, accumulationRate, decumulationRate, false);
        }

        public Settings(float volumeScale, float speed, float accumulationRate, float decumulationRate, boolean resetVolume) {
            this(volumeScale, speed, accumulationRate, decumulationRate, resetVolume,
                    DEFAULT_TREND_PERIOD_MINUTES, DEFAULT_TREND_GAIN, DEFAULT_TREND_MAX_FACTOR);
        }

        /** @return the default settings of a newly subscribed market (no volume reset) */
        public static Settings createDefault() {
            return new Settings(DEFAULT_VOLUME_SCALE, DEFAULT_SPEED, DEFAULT_ACCUMULATION_RATE, DEFAULT_DECUMULATION_RATE);
        }

        /** @return a copy with other trend accumulation parameters */
        public Settings withTrend(float periodMinutes, float gain, float maxFactor) {
            return new Settings(volumeScale, speed, accumulationRate, decumulationRate, resetVolume, periodMinutes, gain, maxFactor,
                    roundLevelScale, roundLevelWidth, roundLevelRange, wallPeriodMinutes, wallDeadZone, wallStrength, wallCap,
                    cascadeEnabled, cascadeCoverPercent, cascadeDeadBandPercent, cascadeRampPercent);
        }

        /** @return a copy with other T-212 round-level cluster parameters */
        public Settings withRoundLevels(float scale, float width, float range) {
            return new Settings(volumeScale, speed, accumulationRate, decumulationRate, resetVolume,
                    trendPeriodMinutes, trendGain, trendMaxFactor, scale, width, range,
                    wallPeriodMinutes, wallDeadZone, wallStrength, wallCap,
                    cascadeEnabled, cascadeCoverPercent, cascadeDeadBandPercent, cascadeRampPercent);
        }

        /** @return a copy with other SM-340 slow-average wall parameters */
        public Settings withWall(float periodMinutes, float deadZone, float strength, float cap) {
            return new Settings(volumeScale, speed, accumulationRate, decumulationRate, resetVolume,
                    trendPeriodMinutes, trendGain, trendMaxFactor, roundLevelScale, roundLevelWidth, roundLevelRange,
                    periodMinutes, deadZone, strength, cap,
                    cascadeEnabled, cascadeCoverPercent, cascadeDeadBandPercent, cascadeRampPercent);
        }

        /** @return a copy with other SM-437 cascade depth parameters */
        public Settings withCascade(boolean enabled, float coverPercent, float deadBandPercent, float rampPercent) {
            return new Settings(volumeScale, speed, accumulationRate, decumulationRate, resetVolume,
                    trendPeriodMinutes, trendGain, trendMaxFactor, roundLevelScale, roundLevelWidth, roundLevelRange,
                    wallPeriodMinutes, wallDeadZone, wallStrength, wallCap, enabled, coverPercent, deadBandPercent, rampPercent);
        }

        public static final StreamCodec<ByteBuf, Settings> CODEC = new StreamCodec<>() {
            @Override
            public Settings decode(ByteBuf buf) {
                float scale = buf.readFloat();
                float speed = buf.readFloat();
                float acc = buf.readFloat();
                float dec = buf.readFloat();
                boolean reset = buf.readBoolean();
                // Trend accumulation, appended later: every decode path wraps exactly one settings payload per
                // buffer, so "no bytes left" identifies the old format (defaults).
                float period = buf.isReadable() ? buf.readFloat() : DEFAULT_TREND_PERIOD_MINUTES;
                float gain = buf.isReadable() ? buf.readFloat() : DEFAULT_TREND_GAIN;
                float max = buf.isReadable() ? buf.readFloat() : DEFAULT_TREND_MAX_FACTOR;
                // T-212 round-level clusters, appended after the trend floats (older payloads: defaults)
                float rlScale = buf.isReadable() ? buf.readFloat() : DEFAULT_ROUND_LEVEL_SCALE;
                float rlWidth = buf.isReadable() ? buf.readFloat() : DEFAULT_ROUND_LEVEL_WIDTH;
                float rlRange = buf.isReadable() ? buf.readFloat() : DEFAULT_ROUND_LEVEL_RANGE;
                // SM-340 slow-average wall, appended after the round-level floats (older payloads: defaults)
                float wPeriod = buf.isReadable() ? buf.readFloat() : DEFAULT_WALL_PERIOD_MINUTES;
                float wDead = buf.isReadable() ? buf.readFloat() : DEFAULT_WALL_DEAD_ZONE;
                float wStrength = buf.isReadable() ? buf.readFloat() : DEFAULT_WALL_STRENGTH;
                float wCap = buf.isReadable() ? buf.readFloat() : DEFAULT_WALL_CAP;
                // SM-437 cascade depth, appended after the wall floats (older payloads: defaults)
                boolean cOn = buf.isReadable() ? buf.readBoolean() : DEFAULT_CASCADE_ENABLED;
                float cCover = buf.isReadable() ? buf.readFloat() : CascadeDepthCalculator.DEFAULT_COVER_PERCENT;
                float cDead = buf.isReadable() ? buf.readFloat() : CascadeDepthCalculator.DEFAULT_DEAD_BAND_PERCENT;
                float cRamp = buf.isReadable() ? buf.readFloat() : CascadeDepthCalculator.DEFAULT_RAMP_PERCENT;
                return new Settings(scale, speed, acc, dec, reset, period, gain, max, rlScale, rlWidth, rlRange,
                        wPeriod, wDead, wStrength, wCap, cOn, cCover, cDead, cRamp);
            }
            @Override
            public void encode(ByteBuf buf, Settings s) {
                buf.writeFloat(s.volumeScale());
                buf.writeFloat(s.speed());
                buf.writeFloat(s.accumulationRate());
                buf.writeFloat(s.decumulationRate());
                buf.writeBoolean(s.resetVolume());
                buf.writeFloat(s.trendPeriodMinutes());
                buf.writeFloat(s.trendGain());
                buf.writeFloat(s.trendMaxFactor());
                buf.writeFloat(s.roundLevelScale());
                buf.writeFloat(s.roundLevelWidth());
                buf.writeFloat(s.roundLevelRange());
                buf.writeFloat(s.wallPeriodMinutes());
                buf.writeFloat(s.wallDeadZone());
                buf.writeFloat(s.wallStrength());
                buf.writeFloat(s.wallCap());
                buf.writeBoolean(s.cascadeEnabled());
                buf.writeFloat(s.cascadeCoverPercent());
                buf.writeFloat(s.cascadeDeadBandPercent());
                buf.writeFloat(s.cascadeRampPercent());
            }
        };
    }

    /**
     * Runtime data containing sampled volume distribution points per market,
     * computed on the server using the actual DistributionCalculator formula.
     */
    public record RuntimeStreamData(List<MarketDistribution> entries) {
        /**
         * Sampled default volume of one market: {@code volumes[k]} is the raw volume per backend price
         * point at real price {@code startPrice + k * priceStep}. SM-437: plus the open interest long and short
         * (real items) the cascade depth is sized from, shown read-only in the settings GUI.
         */
        public record MarketDistribution(short itemId, double startPrice, double priceStep, float[] volumes,
                                         double openInterestLong, double openInterestShort) {
            /** A distribution without open interest (SM-437 values 0). */
            public MarketDistribution(short itemId, double startPrice, double priceStep, float[] volumes) {
                this(itemId, startPrice, priceStep, volumes, 0, 0);
            }

            /**
             * Linearly interpolates the sampled volume at {@code price}.
             *
             * @param price real price to sample
             * @return the interpolated volume, 0 outside the sampled range or for NaN/infinite input
             */
            public float volumeAt(double price) {
                double fractionalIndex = (price - startPrice) / priceStep;
                // Range check in double before the int cast: zoomed far out the index saturates at
                // Integer.MAX_VALUE and low + 1 overflowed past an int check (crash).
                if (!(fractionalIndex >= 0) || !(fractionalIndex < volumes.length - 1)) return 0;
                int low = (int) fractionalIndex;
                double t = fractionalIndex - low;
                return (float) (volumes[low] * (1 - t) + volumes[low + 1] * t);
            }
        }

        public static final StreamCodec<ByteBuf, RuntimeStreamData> CODEC = new StreamCodec<>() {
            @Override
            public RuntimeStreamData decode(ByteBuf buf) {
                int count = buf.readInt();
                List<MarketDistribution> entries = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    short itemId = buf.readShort();
                    double startPrice = buf.readDouble();
                    double priceStep = buf.readDouble();
                    int volCount = buf.readInt();
                    float[] volumes = new float[volCount];
                    for (int j = 0; j < volCount; j++) {
                        volumes[j] = buf.readFloat();
                    }
                    double oiLong = buf.readDouble();
                    double oiShort = buf.readDouble();
                    entries.add(new MarketDistribution(itemId, startPrice, priceStep, volumes, oiLong, oiShort));
                }
                return new RuntimeStreamData(entries);
            }
            @Override
            public void encode(ByteBuf buf, RuntimeStreamData data) {
                buf.writeInt(data.entries().size());
                for (MarketDistribution e : data.entries()) {
                    buf.writeShort(e.itemId());
                    buf.writeDouble(e.startPrice());
                    buf.writeDouble(e.priceStep());
                    buf.writeInt(e.volumes().length);
                    for (float v : e.volumes()) {
                        buf.writeFloat(v);
                    }
                    buf.writeDouble(e.openInterestLong());
                    buf.writeDouble(e.openInterestShort());
                }
            }
        };
    }

    /**
     * The default virtual depth profile. Public so in-game tests can build a market with the
     * production depth shape without running the plugin (see PluginTestSuite #89 replay).
     * <p>
     * T-214: the volume is {@code shape(|p - P| / P) x depthScale x D / P} (items per raw price tick), with the
     * depth scale from {@link #depthScaleFor}. The {@code D / P} factor keeps the depth per unit of
     * <em>relative</em> price constant when the price moves away from the default price D.
     */
    public static class DistributionCalculator implements IVolumeDistributionCalculator
    {
        private float volumeScale = 1000;
        private double defaultPrice = 0;

        public DistributionCalculator()
        {

        }

        /**
         * @param defaultPrice the market's default (fair) price in real units (0 = no value cluster, no
         *                     price normalisation)
         * @param volumeScale  depth scale in items per raw tick at {@code P = D}; the plugin uses
         *                     {@link #depthScaleFor}
         */
        public DistributionCalculator(double defaultPrice, float volumeScale)
        {
            this.defaultPrice = defaultPrice;
            this.volumeScale = volumeScale;
        }

        /**
         * T-212: round-level cluster scale S (multiple of the near-price depth, 0 = off). The 2-arg constructor
         * keeps 0, the plugin sets its setting through {@link #setRoundLevels}.
         */
        private float roundLevelScale = 0;
        /** T-212: Gaussian width sigma of a cluster in ln price. */
        private float roundLevelWidth = DEFAULT_ROUND_LEVEL_WIDTH;
        /** T-212: distance weighting e-fold lambda in ln price. */
        private float roundLevelRange = DEFAULT_ROUND_LEVEL_RANGE;
        /** T-212: one-entry cache of the levels and the reference depth for the last market price. */
        private volatile RoundLevels roundLevelCache = null;

        /**
         * @param defaultPrice    see {@link #DistributionCalculator(double, float)}
         * @param volumeScale     see {@link #DistributionCalculator(double, float)}
         * @param roundLevelScale T-212 cluster scale S (see {@link #setRoundLevels})
         * @param roundLevelWidth T-212 cluster width sigma
         * @param roundLevelRange T-212 distance e-fold lambda
         */
        public DistributionCalculator(double defaultPrice, float volumeScale,
                                      float roundLevelScale, float roundLevelWidth, float roundLevelRange)
        {
            this(defaultPrice, volumeScale);
            setRoundLevels(roundLevelScale, roundLevelWidth, roundLevelRange);
        }

        /**
         * T-212: sets the round-level cluster parameters (sanitized like the plugin settings) and drops the level cache.
         *
         * @param scale S, multiple of the near-price depth; NaN or &lt; 0 = 0 (off)
         * @param width sigma in ln price, clamped to [0.005, 0.5] (NaN = default)
         * @param range lambda in ln price, clamped to [0.05, 5] (NaN = default)
         */
        public void setRoundLevels(float scale, float width, float range)
        {
            roundLevelScale = sanitizeRoundLevelScale(scale);
            roundLevelWidth = sanitizeRoundLevelWidth(width);
            roundLevelRange = sanitizeRoundLevelRange(range);
            roundLevelCache = null;
        }

        /** @return the sanitized cluster scale S (0 = off) */
        public float getRoundLevelScale() { return roundLevelScale; }

        /**
         * T-212: the round levels kept for a market price, with their reference depth. Immutable, so the volatile
         * one-entry cache is safe between the plugin thread and the stream.
         *
         * @param price    market price the levels were computed for
         * @param refShape mean smooth shape within +-1% of the price (before the depth scale and the D / P factor)
         * @param lnLevel  ln of each kept level
         * @param weight   w(L) x exp(-|ln(L / P)| / lambda) of each kept level
         */
        public record RoundLevels(double price, double refShape, double[] lnLevel, double[] weight) {}

        /**
         * T-212: the round levels and reference depth at {@code marketPrice} (cached for the last price).
         *
         * @param marketPrice the market price (real, &gt; 0)
         * @return the levels; empty when the clusters are off
         */
        public RoundLevels roundLevels(double marketPrice)
        {
            RoundLevels c = roundLevelCache;
            if (c != null && c.price == marketPrice) return c;
            c = computeRoundLevels(marketPrice);
            roundLevelCache = c;
            return c;
        }

        private RoundLevels computeRoundLevels(double p)
        {
            if (roundLevelScale <= 0) return new RoundLevels(p, 0, new double[0], new double[0]);
            double tick = MarketManager.convertToRealAmountStatic(1);
            double lnP = Math.log(p);
            // w <= 1, so no kept level is further than lambda x ln(1 / cutoff) from P
            double maxDist = roundLevelRange * Math.log(1 / ROUND_LEVEL_CUTOFF);
            int nMin = (int) Math.floor((lnP - maxDist) / Math.log(10)) - 1;
            int nMax = (int) Math.ceil((lnP + maxDist) / Math.log(10));
            List<double[]> kept = new ArrayList<>();
            for (int n = nMin; n <= nMax; n++) {
                double decade = Math.pow(10, n);
                for (int i = 0; i < ROUND_LEVEL_MANTISSAS.length; i++) {
                    double level = ROUND_LEVEL_MANTISSAS[i] * decade;
                    if (level < tick) continue;
                    double lnL = Math.log(level);
                    double w = ROUND_LEVEL_WEIGHTS[i] * Math.exp(-Math.abs(lnL - lnP) / roundLevelRange);
                    if (w >= ROUND_LEVEL_CUTOFF) kept.add(new double[]{lnL, w});
                }
            }
            double[] lnLevel = new double[kept.size()], weight = new double[kept.size()];
            for (int i = 0; i < kept.size(); i++) { lnLevel[i] = kept.get(i)[0]; weight[i] = kept.get(i)[1]; }
            // Reference depth: mean of the continuous smooth shape over [0.99 P, 1.01 P] (midpoint rule). Continuous,
            // not per tick: dirt (0.1) has no tick inside +-1% besides P itself.
            double sum = 0;
            int samples = 2 * REF_SAMPLES_PER_SIDE;
            for (int i = 0; i < samples; i++)
                sum += smoothShape(p, p * (1 + REF_DEPTH_RANGE * ((i + 0.5) / REF_SAMPLES_PER_SIDE - 1)));
            return new RoundLevels(p, sum / samples, lnLevel, weight);
        }

        /**
         * T-212: additive cluster term in shape units, {@code S x refShape(P) x sum w x decay x gauss}, summing only
         * the levels within 5 sigma of the pick price.
         *
         * @param marketPrice     market price P (&gt; 0)
         * @param volumePickPrice pick price p
         * @return the cluster shape (0 when off or p &lt;= 0)
         */
        public double roundLevelShape(double marketPrice, double volumePickPrice)
        {
            if (roundLevelScale <= 0 || !(volumePickPrice > 0)) return 0;
            RoundLevels levels = roundLevels(marketPrice);
            if (levels.lnLevel.length == 0) return 0;
            double lnp = Math.log(volumePickPrice);
            double sigma = roundLevelWidth, sum = 0;
            for (int i = 0; i < levels.lnLevel.length; i++) {
                double z = (lnp - levels.lnLevel[i]) / sigma;
                if (Math.abs(z) < 5) sum += levels.weight[i] * Math.exp(-0.5 * z * z);
            }
            return roundLevelScale * levels.refShape * sum;
        }

        /**
         * SM-340: the slow-average wall state the plugin hands the calculator every tick. Immutable, so the volatile
         * field is safe between the plugin thread and the order book's reads.
         *
         * @param lnMA     ln of the slow moving average of the price
         * @param price    market price at the plugin's last update (the bid/ask split the wall side is chosen at)
         * @param deadZone half width of the dead zone in ln price
         * @param strength extra shape per unit of ln distance beyond the dead zone
         * @param cap      maximum extra shape
         */
        public record Wall(double lnMA, double price, float deadZone, float strength, float cap) {}

        /** SM-340: current wall, null = off (the 2-arg constructor and tests without the plugin). */
        private volatile Wall wall = null;

        /**
         * SM-340: sets the wall state (null or a non-finite/non-positive input = off).
         *
         * @param wall the new state, see {@link Wall}
         */
        public void setWall(Wall wall)
        {
            this.wall = wall != null && Double.isFinite(wall.lnMA) && wall.price > 0 && wall.strength > 0 && wall.cap > 0
                    ? wall : null;
        }

        /** @return the current wall state, null = off */
        public Wall getWall() { return wall; }

        /**
         * SM-340: extra shape of the wall at a pick price. With {@code g = ln(pick) - lnMA}, a level gets
         * {@link #wallFactor} of |g| only on the side facing away from the slow average: asks (pick above the price)
         * with g &gt; 0, bids (pick below the price) with g &lt; 0. So above the average only the asks get thicker
         * (profit taking), below it only the bids (bargain hunters); moving back toward the average stays as cheap
         * as before.
         *
         * @param volumePickPrice pick price p
         * @return the extra shape (0 when off, inside the dead zone or on the side facing the average)
         */
        public double wallShape(double volumePickPrice)
        {
            Wall w = wall;
            if (w == null || !(volumePickPrice > 0)) return 0;
            double g = Math.log(volumePickPrice) - w.lnMA;
            boolean ask = volumePickPrice > w.price;
            if (ask ? g <= 0 : g >= 0) return 0;
            return wallFactor(Math.abs(g), w.deadZone, w.strength, w.cap);
        }

        /** {@inheritDoc} SM-340: the depth without the slow-average wall ({@link #wallShape}). */
        @Override
        public float getStaticVolume(double marketPrice, double volumePickPrice) {
            if (marketPrice <= 0) return 0;
            // T-214: depth per relative price stays constant as the centre moves (more ticks per % below D).
            // #96: marketPrice is the order book's depth centre, the fair price E, so a dumped price no longer
            // multiplies the depth by D / P (16,000x at 0.01 on diamond).
            double priceNorm = defaultPrice > 0 ? defaultPrice / marketPrice : 1;
            // T-212: the cluster term is added before the depth scale and the normalisation
            double shape = smoothShape(marketPrice, volumePickPrice) + roundLevelShape(marketPrice, volumePickPrice);
            return (float) (shape * volumeScale * priceNorm);
        }

        /** {@inheritDoc} The static profile ({@link #getStaticVolume}) plus the SM-340 slow-average wall ({@link #wallShape}). */
        @Override
        public float getVolume(double marketPrice, double volumePickPrice) {
            if (marketPrice <= 0) return 0;
            float volume = getStaticVolume(marketPrice, volumePickPrice);
            // SM-340: the wall is normalised by the pick price instead of the centre, so its depth per relative price
            // (wallShape x 250 x reference order) does not depend on how far the fair price lags the price.
            double wallShape = wallShape(volumePickPrice);
            if (wallShape > 0)
                volume += (float) (wallShape * volumeScale * (defaultPrice > 0 ? defaultPrice / volumePickPrice : 1));
            return volume;
        }

        /**
         * The smooth depth shape (core, value cluster, background, demand and supply boost) before the depth scale and the
         * {@code D / P} normalisation.
         * <p>
         * #96: the order book evaluates it centred on the fair price E (see
         * {@link IPluginOrderBook#getDefaultRealVolume(double)}), so P below is E there, not the last traded price.
         *
         * @param marketPrice     centre price P (&gt; 0)
         * @param volumePickPrice pick price p
         * @return the shape (&gt;= 0)
         */
        public double smoothShape(double marketPrice, double volumePickPrice) {
            double absDistance = Math.abs((volumePickPrice - marketPrice) / marketPrice);

            // Spread gap width: at least one tick (0.01) relative to market price
            double spreadWidth = Math.max(0.005, 0.01 / marketPrice);
            double spreadNorm = absDistance / spreadWidth;

            // Bouchaud-style shape: delta^(1-mu) rise near spread, exponential decay further out.
            // mu ~ 0.6 (empirical power-law exponent), so volume grows as delta^0.4 near the spread.
            double coreShape = Math.pow(spreadNorm + 0.001, 0.4) * Math.exp(-absDistance / 0.15);
            // T-214: the spread gap is at least one 0.01 tick, so on cheap items (P < 2) spreadWidth grows as 1 / P and
            // (d / spreadWidth)^0.4 shrank the core away from the price: dirt (0.1) held only ~58 max orders of asks
            // against ~160 on diamond, so a 60-order pump emptied the book. Scaling by (spreadWidth / 0.005)^0.4 makes
            // the core density outside the spread independent of the tick-to-price ratio; at P >= 2 the factor is 1.
            coreShape *= Math.pow(spreadWidth / 0.005, 0.4);

            // Value-seeking cluster: Gaussian bump near the default/fair price
            double valueCluster = 0;
            if (defaultPrice > 0) {
                double fairRelDistance = (volumePickPrice - defaultPrice) / defaultPrice;
                double sigma = 0.15;
                valueCluster = 0.4 * Math.exp(-fairRelDistance * fairRelDistance / (2 * sigma * sigma));
            }

            // Background liquidity: thin but persistent orders at all price levels
            double background = 0.08 * Math.exp(-absDistance / 0.6);

            // Buy-side demand boost: increasing buying interest at lower prices (#96: and its sell-side mirror)
            double sideBoost = 0;
            if (volumePickPrice < marketPrice) {
                double dropFraction = (marketPrice - volumePickPrice) / marketPrice;
                sideBoost = 0.5 * Math.sqrt(dropFraction);
            }
            // #96: supply boost, the demand boost mirrored in log price (p = P x k reads like p = P / k). With the
            // book centred on the fair price instead of following the last price, the core above P is finite: a
            // large buyer swept it and every further buy jumped the price to the ask ceiling. Holders are keen to
            // sell far above the fair price, so the ask side never runs dry.
            else if (volumePickPrice > marketPrice) {
                double riseFraction = (volumePickPrice - marketPrice) / volumePickPrice;
                sideBoost = 0.5 * Math.sqrt(riseFraction);
            }

            return coreShape + valueCluster + background + sideBoost;
        }

        /** @return the depth scale (items per raw tick at the default price) */
        public float getVolumeScale() { return volumeScale; }

        /** @return the default price the shape and the normalisation use */
        public double getDefaultPrice() { return defaultPrice; }
    }

    /**
     * T-214: book density per unit of relative price, per item of the reference order size and volumeScale unit.
     * At the default price the asks within +1% then hold about 3.47 reference orders. 250 is exactly the pre-T-214
     * diamond (160, abundance 50, reference order 3,200).
     */
    public static final double DEPTH_PER_MAX_ORDER = 250;
    /**
     * T-214: floor of the depth scale per volumeScale unit, in items per raw tick. Keeps expensive items
     * (netherite, dragon egg) from a book so thin that single items jump the price.
     */
    public static final double MIN_DEPTH_PER_TICK = 0.1;

    /**
     * T-214: depth scale of a market: {@code volumeScale x max(250 x refOrder x tick / D, 0.1)}, with tick the real
     * price of one raw tick and refOrder the reference order size {@link #referenceOrderSize} of the abundance. The
     * density per unit of relative price is then {@code 250 x refOrder x volumeScale} on every market. The market's
     * max order size setting does not affect the depth.
     *
     * @param defaultPrice the market's default price D (real); &lt;= 0 gives the floor
     * @param abundance    the market's natural abundance
     * @param volumeScale  the plugin's volumeScale setting (relative multiplier, 1 = default)
     * @return the calculator's depth scale (items per raw tick at {@code P = D})
     */
    public static float depthScaleFor(double defaultPrice, float abundance, float volumeScale)
    {
        double tick = MarketManager.convertToRealAmountStatic(1);
        double refOrder = referenceOrderSize(abundance);
        double perTick = defaultPrice > 0 ? DEPTH_PER_MAX_ORDER * refOrder * tick / defaultPrice : 0;
        return (float) (volumeScale * Math.max(perTick, MIN_DEPTH_PER_TICK));
    }

    /**
     * The order size the depth is sized to: the default max order formula
     * {@link MarketSettings#defaultMaxOrderVolume(float, long)} with the compile-time factor 64 ({@code max(64, 64 x
     * abundance)}), independent of the market's max order setting and the MAX_ORDER_VOLUME_FACTOR mod setting.
     *
     * @param abundance the market's natural abundance
     * @return the reference order size in real items, &gt; 0
     */
    public static double referenceOrderSize(float abundance)
    {
        return MarketSettings.defaultMaxOrderVolume(abundance, MarketSettings.DEFAULT_MAX_ORDER_VOLUME_FACTOR);
    }

    private static final float DEFAULT_VOLUME_SCALE = 1.0f;
    private static final float DEFAULT_SPEED = 0.05f;
    private static final float DEFAULT_ACCUMULATION_RATE = 0.1f;
    private static final float DEFAULT_DECUMULATION_RATE = 0.01f;
    /** Trend accumulation: moving average time constant in minutes. */
    public static final float DEFAULT_TREND_PERIOD_MINUTES = 10f;
    /** Trend accumulation: side factor gain k. */
    public static final float DEFAULT_TREND_GAIN = 10f;
    /** Trend accumulation: side factor clamp (1 = off). */
    public static final float DEFAULT_TREND_MAX_FACTOR = 4f;

    /** SM-437: cascade depth on by default; a market without open interest is unchanged either way. */
    public static final boolean DEFAULT_CASCADE_ENABLED = true;

    // ---- SM-340 slow-average wall ----
    /**
     * SM-340: default time constant of the slow average: 2 days. Offline estimate (floodBuy, 3,200 diamonds a
     * minute): 1.5 days ends at ~1,100 after 10 days, 2 days at ~780.
     */
    public static final float DEFAULT_WALL_PERIOD_MINUTES = 2880f;
    /**
     * SM-340: default dead zone +-0.15 in ln price. The volatility noise (+-14% at 1 sigma) keeps its gap to a 2-day
     * average at about 9.5% (1 sigma), beyond 0.15 about 12% of the time, by 0.04 on average.
     */
    public static final float DEFAULT_WALL_DEAD_ZONE = 0.15f;
    /** SM-340: default strength: 10% beyond the dead zone = 20 times the normal near-price depth. */
    public static final float DEFAULT_WALL_STRENGTH = 200f;
    /** SM-340: default cap: 40 times the normal near-price depth (reached 20% beyond the dead zone). */
    public static final float DEFAULT_WALL_CAP = 40f;

    /**
     * SM-340: extra shape {@code min(cap, strength x (|g| - deadZone))} of a level at ln distance {@code |g|} from the
     * slow average; 0 inside the dead zone. One shape unit is about the normal depth near the price (250 reference
     * orders per unit of relative price).
     *
     * @param absGap   |ln(level / slow average)|
     * @param deadZone dead zone half width in ln price (NaN or &lt; 0 = 0)
     * @param strength shape per ln unit beyond the dead zone (&lt;= 0 = off)
     * @param cap      maximum shape (&lt;= 0 = off)
     * @return the extra shape, &gt;= 0, 0 for any non-finite input
     */
    public static double wallFactor(double absGap, float deadZone, float strength, float cap)
    {
        if (!(strength > 0) || !(cap > 0) || !Double.isFinite(absGap) || !Float.isFinite(strength) || !Float.isFinite(cap)) return 0;
        double excess = absGap - (deadZone > 0 ? deadZone : 0);
        return excess > 0 ? Math.min(cap, strength * excess) : 0;
    }

    // ---- T-212 round-level clusters ----
    /** T-212: default cluster scale S (multiple of the near-price depth; 0 = off). */
    public static final float DEFAULT_ROUND_LEVEL_SCALE = 1f;
    /** T-212: default cluster width sigma in ln price (about +-3%). */
    public static final float DEFAULT_ROUND_LEVEL_WIDTH = 0.03f;
    /** T-212: default distance e-fold lambda in ln price; 1,000 on a 160 market holds about 19% of the near-price depth. */
    public static final float DEFAULT_ROUND_LEVEL_RANGE = 1.1f;
    /** T-212: mantissas m of the global level grid {@code m x 10^n}. */
    static final double[] ROUND_LEVEL_MANTISSAS = {1, 2, 2.5, 3, 5};
    /** T-212: weight w of each mantissa (1 strongest, then 5). */
    static final double[] ROUND_LEVEL_WEIGHTS = {1.0, 0.6, 0.5, 0.5, 0.8};
    /** T-212: a level is kept while {@code w x exp(-|ln(L / P)| / lambda)} reaches this (about 16 levels at lambda 1.1). */
    static final double ROUND_LEVEL_CUTOFF = 0.03;
    /** T-212: half width of the reference depth window around the price (relative). */
    static final double REF_DEPTH_RANGE = 0.01;
    /** T-212: midpoint samples per side for the reference depth. */
    static final int REF_SAMPLES_PER_SIDE = 20;

    /** @return S sanitized: NaN or &lt; 0 = 0 (off) */
    public static float sanitizeRoundLevelScale(float s) { return s > 0 ? s : 0f; }
    /** @return sigma clamped to [0.005, 0.5], NaN = default */
    public static float sanitizeRoundLevelWidth(float w) { return Float.isNaN(w) ? DEFAULT_ROUND_LEVEL_WIDTH : Math.max(0.005f, Math.min(0.5f, w)); }
    /** @return lambda clamped to [0.05, 5], NaN = default */
    public static float sanitizeRoundLevelRange(float r) { return Float.isNaN(r) ? DEFAULT_ROUND_LEVEL_RANGE : Math.max(0.05f, Math.min(5f, r)); }

    static class RuntimeData
    {
        public float currentMarketPrice = 0;
        public final DistributionCalculator calculator;
        public float volumeScale = DEFAULT_VOLUME_SCALE;
        public float speed = DEFAULT_SPEED;
        public float accumulationRate = DEFAULT_ACCUMULATION_RATE;
        public float decumulationRate = DEFAULT_DECUMULATION_RATE;
        public boolean pendingReset = false;
        /** T-214: false until the depth scale was first computed for a market (no reset on the first binding). */
        public boolean depthBound = false;
        public float trendPeriodMinutes = DEFAULT_TREND_PERIOD_MINUTES;
        public float trendGain = DEFAULT_TREND_GAIN;
        public float trendMaxFactor = DEFAULT_TREND_MAX_FACTOR;
        /** Trend accumulation: ln of the price's moving average, NaN = start at the next price. */
        public double trendLnMA = Double.NaN;
        /** Trend accumulation: last ask side factor (bid side = 1 / this). */
        public float trendAskFactor = 1f;
        /** T-212: round-level cluster settings (sanitized by the calculator). */
        public float roundLevelScale = DEFAULT_ROUND_LEVEL_SCALE;
        public float roundLevelWidth = DEFAULT_ROUND_LEVEL_WIDTH;
        public float roundLevelRange = DEFAULT_ROUND_LEVEL_RANGE;
        /** SM-340 slow-average wall settings (see {@link Settings}). */
        public float wallPeriodMinutes = DEFAULT_WALL_PERIOD_MINUTES;
        public float wallDeadZone = DEFAULT_WALL_DEAD_ZONE;
        public float wallStrength = DEFAULT_WALL_STRENGTH;
        public float wallCap = DEFAULT_WALL_CAP;
        /** SM-340: ln of the slow moving average of the price, NaN = start at the next price. */
        public double wallLnMA = Double.NaN;
        /**
         * SM-340 test hook: a second calculator that gets the same wall every tick (harnesses that register their own
         * calculator on the order book instead of the plugin's); null = none.
         */
        public DistributionCalculator wallMirror = null;
        /** SM-437: cascade depth layer, registered on the order book next to {@link #calculator}. */
        public final CascadeDepthCalculator cascade = new CascadeDepthCalculator();
        public boolean cascadeEnabled = DEFAULT_CASCADE_ENABLED;
        public float cascadeCoverPercent = CascadeDepthCalculator.DEFAULT_COVER_PERCENT;
        public float cascadeDeadBandPercent = CascadeDepthCalculator.DEFAULT_DEAD_BAND_PERCENT;
        public float cascadeRampPercent = CascadeDepthCalculator.DEFAULT_RAMP_PERCENT;
        /** SM-437: open interest read on the last update (real items), streamed to the settings GUI. */
        public double openInterestLong = 0;
        public double openInterestShort = 0;

        // ---- Target-distribution cache ----
        // The expensive distribution targets (Math.pow/exp/sqrt per price level) are cached
        // together with the inputs they were computed from. As long as those inputs are
        // unchanged, the cheap convergence loop reuses the cached targets and the recompute
        // is skipped entirely.
        public float[] cachedTargets = null;            // raw target volume per editable price level
        public long cachedRangeStart = Long.MIN_VALUE;  // first backend price of the cached range
        public float cachedMarketPrice = Float.NaN;     // market price used for the computation (drives the buy/sell sign flip)
        public double cachedCenter = Double.NaN;        // #96: fair price the distribution was centred on
        public float cachedVolumeScale = Float.NaN;     // effective calculator volume scale used (changes via settings/load)
        public double cachedDefaultPrice = Double.NaN;  // calculator default/fair price used
        public double cachedWallLnMA = Double.NaN;      // SM-340: slow average the wall was computed for (NaN = off)
        public long cachedCascadeRevision = -1;         // SM-437: cascade layer revision the targets include
        public double cachedCascadeCentre = Double.NaN; // SM-437: cascade centre (target price) used, NaN = no layer

        public RuntimeData()
        {
            calculator = new DistributionCalculator();
            calculator.setRoundLevels(roundLevelScale, roundLevelWidth, roundLevelRange);
        }
    }
    private final Map<ItemID, RuntimeData> marketData = new HashMap<>();

    /** T-214: NBT key of the depth model version; saves without it (pre-T-214 books) get one hard reset on load. */
    private static final String DEPTH_MODEL_KEY = "depthModel";
    /** T-214: current depth model (price-normalised, sized to the reference order of the abundance). */
    private static final int DEPTH_MODEL = 2;

    /**
     * T-214: recomputes the calculator's default price and depth scale from the market. With
     * {@code resetOnChange}, a changed default price (after the first binding) also schedules a hard reset, so the
     * book is rebuilt at the new depth instead of converging slowly.
     *
     * @param data          the market's runtime data
     * @param market        the market
     * @param resetOnChange true = a default price change sets {@link RuntimeData#pendingReset}
     */
    private static void refreshDepth(RuntimeData data, IPluginMarket market, boolean resetOnChange)
    {
        double d = market.getDefaultRealPrice();
        if (resetOnChange && data.depthBound && d != data.calculator.defaultPrice)
            data.pendingReset = true;
        data.depthBound = true;
        data.calculator.defaultPrice = d;
        data.calculator.volumeScale = depthScaleFor(d, market.getNaturalAbundance(), data.volumeScale);
    }

    /** @return a subscribed market's distribution calculator, null if not subscribed (tests) */
    public DistributionCalculator test_getCalculator(ItemID marketID)
    {
        RuntimeData data = marketData.get(marketID);
        return data == null ? null : data.calculator;
    }

    public DefaultOrderbookVolumeDistributionPlugin()
    {
        super();
    }

    @Override
    public void init() {

    }

    @Override
    public void deInit() {

    }

    // Maximum number of markets that may recompute their expensive target distribution
    // per update cycle (round-robin). All other markets keep converging toward their
    // cached targets until it is their turn again.
    private static final int MAX_TARGET_REFRESHES_PER_UPDATE = 20;

    /**
     * #96: the targets are recomputed for a new fair price (depth centre) only once it moved more than this
     * fraction since the last computation. The equilibrium drifts a little every tick while the net flow fades;
     * without the tolerance every market would rebuild its targets every tick for a 0.01% shape change.
     */
    private static final double CENTER_REFRESH_MOVE = 0.001;

    // Rotating start index of the round-robin refresh window.
    private int targetRefreshRotation = 0;

    @Override
    public void update(List<MarketInterface> markets)
    {
        int marketCount = markets.size();
        if(marketCount == 0)
            return;

        // Round-robin: markets at indices [rotationStart, rotationStart+K) (mod n) may
        // refresh their target distribution this cycle. Advancing the rotation by K each
        // update guarantees every market gets a turn, even when markets subscribe or
        // unsubscribe in between (the modulo keeps the index valid for any list size).
        int rotationStart = ((targetRefreshRotation % marketCount) + marketCount) % marketCount;
        targetRefreshRotation = (rotationStart + MAX_TARGET_REFRESHES_PER_UPDATE) % marketCount;

        for(int i = 0; i < marketCount; i++)
        {
            MarketInterface market = markets.get(i);
            RuntimeData data = marketData.get(market.market.getMarketID());
            if(data == null)
                continue; // No runtime data for this market (interface without subscription) -> skip
            refreshDepth(data, market.market, true);   // T-214: default price changes rebuild the book
            // Markets with the virtual orderbook disabled are outside this plugin's scope:
            // there is no virtual depth to converge toward a target distribution on.
            if(!market.market.isVirtualOrderbookEnabled())
                continue;
            data.currentMarketPrice = (float) market.market.getPrice();
            updateCascade(market.market, data);
            updateTrend(market, data);
            updateWall(data);
            boolean mayRefreshTargets =
                    ((i - rotationStart + marketCount) % marketCount) < MAX_TARGET_REFRESHES_PER_UPDATE;
            updateForMarket(market, data, mayRefreshTargets);
        }
    }

    /**
     * SM-437: reads the open interest and hands the cascade layer its state for this tick: centred on the target
     * price (the price the bot steers to, so a trade cannot drag the layer along; the equilibrium if no target is
     * set yet), sized from the larger of long and short open interest, shaped by the settings.
     */
    private static void updateCascade(IPluginMarket market, RuntimeData data)
    {
        data.openInterestLong = market.getOpenInterestLong();
        data.openInterestShort = market.getOpenInterestShort();
        double centre = market.getTargetPrice();
        if (!(centre > 0) || !Double.isFinite(centre)) centre = market.getEquilibriumPrice();
        data.cascade.set(data.cascadeEnabled, centre, data.openInterestLong, data.openInterestShort,
                CascadeDepthCalculator.shape(data.cascadeCoverPercent, data.cascadeDeadBandPercent, data.cascadeRampPercent));
    }

    /** @return a subscribed market's cascade layer, null if not subscribed (tests) */
    public CascadeDepthCalculator test_getCascadeCalculator(ItemID marketID)
    {
        RuntimeData data = marketData.get(marketID);
        return data == null ? null : data.cascade;
    }

    /**
     * Trend accumulation: ask side factor {@code clamp(exp(gain * (lnPrice - lnMA)), 1 / maxFactor, maxFactor)};
     * the bid side factor is its inverse. Above the moving average (rising) the asks refill faster and the bids
     * slower, below it the other way round, so the book leans against the current move.
     *
     * @param lnPrice   ln of the current price
     * @param lnMA      ln of the price's moving average
     * @param gain      gain k (&lt;= 0 = neutral)
     * @param maxFactor clamp (&lt;= 1 = neutral)
     * @return the ask side factor, 1 if any input is not finite
     */
    public static float trendAskFactor(double lnPrice, double lnMA, float gain, float maxFactor)
    {
        if(!(maxFactor > 1) || !(gain > 0) || !Double.isFinite(lnPrice) || !Double.isFinite(lnMA)) return 1f;
        double lnMax = Math.log(maxFactor);
        double x = Math.max(-lnMax, Math.min(lnMax, gain * (lnPrice - lnMA)));
        return (float) Math.exp(x);
    }

    /**
     * Trend accumulation: one tick of the moving average (exponential in ln price, time constant
     * {@code trendPeriodMinutes}), then sends the side factors to the book's depth memory.
     */
    private void updateTrend(MarketInterface market, RuntimeData data)
    {
        double price = data.currentMarketPrice;
        if(!(price > 0)) return;
        double lnP = Math.log(price);
        if(Double.isNaN(data.trendLnMA)) data.trendLnMA = lnP;
        double periodSeconds = Math.max(1.0, data.trendPeriodMinutes * 60.0);
        data.trendLnMA += (lnP - data.trendLnMA) * (1 - Math.exp(-ServerMarket.TICK_SECONDS / periodSeconds));
        data.trendAskFactor = trendAskFactor(lnP, data.trendLnMA, data.trendGain, data.trendMaxFactor);
        market.oderBook.setVirtualDepthSideFactors(1f / data.trendAskFactor, data.trendAskFactor);
    }

    /**
     * SM-340: one tick of the slow average (exponential in ln price, time constant {@code wallPeriodMinutes}), then
     * hands the wall state to the calculator. Period, strength or cap &lt;= 0 switch the wall off; the average keeps
     * running only while it is on (switched on later, it starts at the price then).
     */
    private static void updateWall(RuntimeData data)
    {
        double price = data.currentMarketPrice;
        boolean on = data.wallPeriodMinutes > 0 && data.wallStrength > 0 && data.wallCap > 0;
        if(!on) data.wallLnMA = Double.NaN;
        DistributionCalculator.Wall wall = null;
        if(on && price > 0)
        {
            double lnP = Math.log(price);
            if(!Double.isFinite(data.wallLnMA)) data.wallLnMA = lnP;
            data.wallLnMA += (lnP - data.wallLnMA) * (1 - Math.exp(-ServerMarket.TICK_SECONDS / (data.wallPeriodMinutes * 60.0)));
            wall = new DistributionCalculator.Wall(data.wallLnMA, price, data.wallDeadZone, data.wallStrength, data.wallCap);
        }
        data.calculator.setWall(wall);
        if(data.wallMirror != null) data.wallMirror.setWall(wall);
    }

    /**
     * SM-340 test hook: hands this market's wall to {@code calc} as well, every tick, so a harness that registered its own
     * calculator on the order book sees the same wall as production (where the plugin's calculator is registered).
     *
     * @param marketID the subscribed market
     * @param calc     the harness calculator, null = stop mirroring
     */
    public void test_mirrorWallTo(ItemID marketID, DistributionCalculator calc)
    {
        RuntimeData data = marketData.get(marketID);
        if (data != null) data.wallMirror = calc;
    }

    /** @return ln of a subscribed market's slow wall average, NaN if none yet or the wall is off (tests) */
    public double test_getWallLnMA(ItemID marketID)
    {
        RuntimeData data = marketData.get(marketID);
        return data == null ? Double.NaN : data.wallLnMA;
    }

    /**
     * Sets a subscribed market's slow wall average (tests: put the price a chosen distance from it).
     *
     * @param marketID the market
     * @param lnMA     ln of the average, NaN = start at the next price
     */
    public void test_setWallLnMA(ItemID marketID, double lnMA)
    {
        RuntimeData data = marketData.get(marketID);
        if (data != null) data.wallLnMA = lnMA;
    }

    /** @return the trend accumulation ask side factor of a subscribed market (1 = neutral; tests and reports) */
    public float test_getTrendAskFactor(ItemID marketID)
    {
        RuntimeData data = marketData.get(marketID);
        return data == null ? 1f : data.trendAskFactor;
    }

    /** @return ln of a subscribed market's moving average, NaN if none yet (tests) */
    public double test_getTrendLnMA(ItemID marketID)
    {
        RuntimeData data = marketData.get(marketID);
        return data == null ? Double.NaN : data.trendLnMA;
    }

    /**
     * Converges the virtual orderbook volume of one market toward its target distribution.
     *
     * @param market the market to update
     * @param data the plugin's runtime data for that market
     * @param mayRefreshTargets true if this market is inside the round-robin refresh window
     *                          and may recompute its (expensive) target distribution this cycle
     */
    private void updateForMarket(MarketInterface market, RuntimeData data, boolean mayRefreshTargets)
    {
        Tuple<@NotNull Long,@NotNull  Long> editableRange = market.oderBook.getEditableBackendPriceRange();
        // T-202: game time, one server tick per update (as the bot's PID, T-201), so convergence
        // does not depend on server speed or wall-clock jitter.
        double deltaT = ServerMarket.TICK_SECONDS;

        IPluginOrderBook orderBook = market.oderBook;
        long rangeStart = editableRange.getA();
        int rangeSize = (int)(editableRange.getB() - rangeStart + 1);

        boolean hardReset = data.pendingReset;
        if (hardReset)
            data.pendingReset = false;

        // The cached target array is only usable at all if it still covers the current
        // editable range. The range shifts when the dynamic array re-centers on large
        // price moves (see VirtualOrderbook.setCurrentMarketPrice).
        boolean rangeMatches = data.cachedTargets != null
                && data.cachedTargets.length == rangeSize
                && data.cachedRangeStart == rangeStart;
        // The cache is fully valid only if none of the distribution inputs changed:
        // market price (drives the buy/sell sign flip), the fair price the distribution is
        // centred on (#96), effective volume scale (settings change / load) and default price.
        double center = market.market.getEquilibriumPrice();
        // SM-340: the wall moves with the slow average; rebuild once it moved like the centre tolerance
        DistributionCalculator.Wall wall = data.calculator.getWall();
        double wallLnMA = wall == null ? Double.NaN : wall.lnMA();
        boolean wallValid = Double.isNaN(wallLnMA) ? Double.isNaN(data.cachedWallLnMA)
                : Math.abs(wallLnMA - data.cachedWallLnMA) <= CENTER_REFRESH_MOVE;
        // SM-437: the cascade layer moves with the target price and changes with the open interest
        CascadeDepthCalculator cascade = data.cascade;
        double cascadeCentre = cascade.getDensity() > 0 ? cascade.getCentre() : Double.NaN;
        boolean cascadeValid = cascade.getRevision() == data.cachedCascadeRevision
                && (Double.isNaN(cascadeCentre) ? Double.isNaN(data.cachedCascadeCentre)
                    : Math.abs(cascadeCentre - data.cachedCascadeCentre) <= CENTER_REFRESH_MOVE * data.cachedCascadeCentre);
        boolean cacheValid = rangeMatches && wallValid && cascadeValid
                && data.cachedMarketPrice == data.currentMarketPrice
                && Math.abs(center - data.cachedCenter) <= CENTER_REFRESH_MOVE * data.cachedCenter
                && data.cachedVolumeScale == data.calculator.volumeScale
                && data.cachedDefaultPrice == data.calculator.defaultPrice;

        // Recompute the expensive target distribution only when needed:
        // - immediately if there is no usable cache (first update after subscribe,
        //   editable-range shift) or on a hard reset (bypasses the rotation),
        // - otherwise only when it is this market's round-robin turn. Until then the
        //   market keeps converging toward its slightly stale cached targets, which is
        //   an acceptable transient because the convergence itself is time-based.
        if (!cacheValid && (mayRefreshTargets || !rangeMatches || hardReset))
        {
            // Batch computation: market price and item fraction scale factor are fetched
            // once for the whole range instead of once per price level.
            data.cachedTargets = orderBook.getDefaultRawVolume(rangeStart, rangeSize);
            data.cachedRangeStart = rangeStart;
            data.cachedMarketPrice = data.currentMarketPrice;
            data.cachedCenter = center;
            data.cachedVolumeScale = data.calculator.volumeScale;
            data.cachedDefaultPrice = data.calculator.defaultPrice;
            data.cachedWallLnMA = wallLnMA;
            data.cachedCascadeRevision = cascade.getRevision();
            data.cachedCascadeCentre = cascadeCentre;
        }
        float[] targets = data.cachedTargets;

        if (hardReset) {
            // Hard reset: write the target distribution directly, skipping convergence.
            // Clone so the manipulation cache does not hold a reference to our cached array.
            // T-199: the reset (applied before the SET) also wipes the depth memory outside the window,
            // so the whole book starts from the new distribution.
            orderBook.resetVirtualVolume();
            orderBook.setRawVolume(rangeStart, targets.clone());
            data.trendLnMA = Double.NaN;   // the trend starts over with the fresh book
            data.wallLnMA = Double.NaN;    // SM-340: so does the slow average (e.g. a new default price)
            return;
        }

        // Cheap convergence loop: plain float arithmetic toward the cached targets.
        float askFactor = data.trendAskFactor, bidFactor = 1f / askFactor;
        float[] newVolume = new float[rangeSize];
        for(int idx = 0; idx < rangeSize; idx++)
        {
            float targetAmount = targets[idx];
            float currentVal = orderBook.getRawVirtualVolume(rangeStart + idx);
            if(currentVal < 0 && targetAmount > 0 || currentVal > 0 && targetAmount < 0)
            {
                currentVal = 0;
                newVolume[idx] = 0;
            }

            // Trend accumulation: side factor f (bids: target > 0) speeds refill up by f, slows excess removal by f
            float side = targetAmount > 0 ? bidFactor : askFactor;
            float scale;
            if(Math.abs(currentVal) > Math.abs(targetAmount))
            {
                scale = data.decumulationRate / side;
            }else{
                scale = data.accumulationRate * side;
            }
            float deltaAmount = (targetAmount - currentVal) * (float) deltaT * scale;
            if(deltaAmount < 0 && currentVal > 0 && -deltaAmount > currentVal)
            {
                deltaAmount = -currentVal;
            }
            else if(deltaAmount > 0 && currentVal < 0 && deltaAmount > -currentVal)
            {
                deltaAmount = -currentVal;
            }
            newVolume[idx] = currentVal + (deltaAmount * data.speed);
        }
        orderBook.setRawVolume(rangeStart, newVolume);
    }

    @Override
    public void finalize(List<MarketInterface> markets) {

    }

    @Override
    public void onMarketSubscribed(ItemID marketID) {
        RuntimeData data = new RuntimeData();
        data.speed = DEFAULT_SPEED;
        data.accumulationRate = DEFAULT_ACCUMULATION_RATE;
        data.decumulationRate = DEFAULT_DECUMULATION_RATE;
        data.volumeScale = DEFAULT_VOLUME_SCALE;
        marketData.put(marketID, data);

        MarketInterface interf = getMarketInterface(marketID);
        if(interf == null)
            return;
        refreshDepth(data, interf.market, false);
        interf.oderBook.registerDefaultVolumeDistributionCalculator(data.calculator);
        interf.oderBook.registerDefaultVolumeDistributionCalculator(data.cascade);   // SM-437
        interf.oderBook.resetVirtualVolume();
    }

    @Override
    public void onMarketUnsubscribed(ItemID marketID) {
        RuntimeData data = marketData.remove(marketID);
        if(data == null)
            return;

        MarketInterface interf = getMarketInterface(marketID);
        if(interf == null)
            return;
        interf.oderBook.unregisterDefaultVolumeDistributionCalculator(data.calculator);
        interf.oderBook.unregisterDefaultVolumeDistributionCalculator(data.cascade);   // SM-437
        interf.oderBook.setVirtualDepthSideFactors(1f, 1f);
    }

    @Override
    public void onEnable() {

    }

    @Override
    public void onDisable() {

    }

    @Override
    public boolean save(CompoundTag tag) {
        ListTag marketDataTag = new ListTag();
        for (Map.Entry<ItemID, RuntimeData> entry : marketData.entrySet()) {
            CompoundTag marketTag = new CompoundTag();
            entry.getKey().save(marketTag);
            marketTag.putFloat("volumeScale", entry.getValue().volumeScale);
            marketTag.putFloat("speed", entry.getValue().speed);
            marketTag.putFloat("accumulationRate", entry.getValue().accumulationRate);
            marketTag.putFloat("decumulationRate", entry.getValue().decumulationRate);
            marketTag.putFloat("trendPeriodMinutes", entry.getValue().trendPeriodMinutes);
            marketTag.putFloat("trendGain", entry.getValue().trendGain);
            marketTag.putFloat("trendMaxFactor", entry.getValue().trendMaxFactor);
            marketTag.putFloat("roundLevelScale", entry.getValue().roundLevelScale);
            marketTag.putFloat("roundLevelWidth", entry.getValue().roundLevelWidth);
            marketTag.putFloat("roundLevelRange", entry.getValue().roundLevelRange);
            if (!Double.isNaN(entry.getValue().trendLnMA)) marketTag.putDouble("trendLnMA", entry.getValue().trendLnMA);
            marketTag.putFloat("wallPeriodMinutes", entry.getValue().wallPeriodMinutes);
            marketTag.putFloat("wallDeadZone", entry.getValue().wallDeadZone);
            marketTag.putFloat("wallStrength", entry.getValue().wallStrength);
            marketTag.putFloat("wallCap", entry.getValue().wallCap);
            if (!Double.isNaN(entry.getValue().wallLnMA)) marketTag.putDouble("wallLnMA", entry.getValue().wallLnMA);
            marketTag.putBoolean("cascadeEnabled", entry.getValue().cascadeEnabled);
            marketTag.putFloat("cascadeCoverPercent", entry.getValue().cascadeCoverPercent);
            marketTag.putFloat("cascadeDeadBandPercent", entry.getValue().cascadeDeadBandPercent);
            marketTag.putFloat("cascadeRampPercent", entry.getValue().cascadeRampPercent);
            marketTag.putInt(DEPTH_MODEL_KEY, DEPTH_MODEL);
            marketDataTag.add(marketTag);
        }
        tag.put("marketData", marketDataTag);
        return true;
    }

    @Override
    public boolean load(CompoundTag tag) {
        if (tag.contains("marketData")) {
            ListTag marketDataTag = NbtCompat.getList(tag, "marketData", 10);
            for (int i = 0; i < marketDataTag.size(); i++) {
                CompoundTag marketTag = NbtCompat.getCompound(marketDataTag, i);
                ItemID marketID = ItemID.createFromTag(marketTag);
                if (marketID != null) {
                    RuntimeData data = marketData.get(marketID);
                    if (data != null) {
                        if (marketTag.contains("volumeScale")) data.volumeScale = NbtCompat.getFloat(marketTag, "volumeScale");
                        if (marketTag.contains("speed")) data.speed = NbtCompat.getFloat(marketTag, "speed");
                        if (marketTag.contains("accumulationRate")) data.accumulationRate = NbtCompat.getFloat(marketTag, "accumulationRate");
                        if (marketTag.contains("decumulationRate")) data.decumulationRate = NbtCompat.getFloat(marketTag, "decumulationRate");
                        // Trend accumulation (older saves: defaults, the average starts at the current price)
                        if (marketTag.contains("trendPeriodMinutes")) data.trendPeriodMinutes = NbtCompat.getFloat(marketTag, "trendPeriodMinutes");
                        if (marketTag.contains("trendGain")) data.trendGain = NbtCompat.getFloat(marketTag, "trendGain");
                        if (marketTag.contains("trendMaxFactor")) data.trendMaxFactor = NbtCompat.getFloat(marketTag, "trendMaxFactor");
                        // T-212 round-level clusters (older saves: defaults)
                        if (marketTag.contains("roundLevelScale")) data.roundLevelScale = NbtCompat.getFloat(marketTag, "roundLevelScale");
                        if (marketTag.contains("roundLevelWidth")) data.roundLevelWidth = NbtCompat.getFloat(marketTag, "roundLevelWidth");
                        if (marketTag.contains("roundLevelRange")) data.roundLevelRange = NbtCompat.getFloat(marketTag, "roundLevelRange");
                        data.calculator.setRoundLevels(data.roundLevelScale, data.roundLevelWidth, data.roundLevelRange);
                        data.cachedTargets = null;
                        data.trendLnMA = marketTag.contains("trendLnMA") ? NbtCompat.getDouble(marketTag, "trendLnMA") : Double.NaN;
                        // SM-340 slow-average wall (older saves: defaults, the average starts at the current price)
                        if (marketTag.contains("wallPeriodMinutes")) data.wallPeriodMinutes = NbtCompat.getFloat(marketTag, "wallPeriodMinutes");
                        if (marketTag.contains("wallDeadZone")) data.wallDeadZone = NbtCompat.getFloat(marketTag, "wallDeadZone");
                        if (marketTag.contains("wallStrength")) data.wallStrength = NbtCompat.getFloat(marketTag, "wallStrength");
                        if (marketTag.contains("wallCap")) data.wallCap = NbtCompat.getFloat(marketTag, "wallCap");
                        data.wallLnMA = marketTag.contains("wallLnMA") ? NbtCompat.getDouble(marketTag, "wallLnMA") : Double.NaN;
                        // SM-437 cascade depth (older saves: defaults)
                        if (marketTag.contains("cascadeEnabled")) data.cascadeEnabled = NbtCompat.getBoolean(marketTag, "cascadeEnabled");
                        if (marketTag.contains("cascadeCoverPercent")) data.cascadeCoverPercent = NbtCompat.getFloat(marketTag, "cascadeCoverPercent");
                        if (marketTag.contains("cascadeDeadBandPercent")) data.cascadeDeadBandPercent = NbtCompat.getFloat(marketTag, "cascadeDeadBandPercent");
                        if (marketTag.contains("cascadeRampPercent")) data.cascadeRampPercent = NbtCompat.getFloat(marketTag, "cascadeRampPercent");

                        // T-214: books saved before the price-normalised depth are rebuilt once
                        if (!marketTag.contains(DEPTH_MODEL_KEY) || NbtCompat.getInt(marketTag, DEPTH_MODEL_KEY) < DEPTH_MODEL)
                            data.pendingReset = true;

                        MarketInterface interf = getMarketInterface(marketID);
                        if (interf != null) refreshDepth(data, interf.market, false);
                    }
                }
            }
        }
        return true;
    }

    @Override
    protected StreamCodec<ByteBuf, Settings> customSettingsCodec() {
        return Settings.CODEC;
    }

    @Override
    protected Settings provideDefaultCustomSettings() {
        return Settings.createDefault();
    }

    @Override
    protected void onCustomSettingsApplied(ItemID marketID, Settings settings) {
        RuntimeData data = marketData.get(marketID);
        if (data == null) return;
        data.volumeScale = settings.volumeScale();
        data.speed = settings.speed();
        data.accumulationRate = settings.accumulationRate();
        data.decumulationRate = settings.decumulationRate();
        data.trendPeriodMinutes = settings.trendPeriodMinutes();
        data.trendGain = settings.trendGain();
        data.trendMaxFactor = settings.trendMaxFactor();
        data.roundLevelScale = settings.roundLevelScale();
        data.roundLevelWidth = settings.roundLevelWidth();
        data.roundLevelRange = settings.roundLevelRange();
        data.calculator.setRoundLevels(data.roundLevelScale, data.roundLevelWidth, data.roundLevelRange);
        data.wallPeriodMinutes = settings.wallPeriodMinutes();
        data.wallDeadZone = settings.wallDeadZone();
        data.wallStrength = settings.wallStrength();
        data.wallCap = settings.wallCap();
        data.cascadeEnabled = settings.cascadeEnabled();
        data.cascadeCoverPercent = settings.cascadeCoverPercent();
        data.cascadeDeadBandPercent = settings.cascadeDeadBandPercent();
        data.cascadeRampPercent = settings.cascadeRampPercent();

        MarketInterface interf = getMarketInterface(marketID);
        if (interf != null) refreshDepth(data, interf.market, false);   // else the next update() applies it

        // Drop the cached target distribution so the new settings take effect on this
        // market's next update instead of waiting for its round-robin refresh turn.
        data.cachedTargets = null;

        if (settings.resetVolume()) {
            data.pendingReset = true;
        }
    }

    /**
     * Samples of the streamed default distribution over {@code [0.01, 2.5 x price]}. The client draws
     * them linearly interpolated, so features (the peaks next to the price) snap to the sample grid:
     * with 64 samples (step about 1.6% of the price) the line sat up to about 1.6% off, at 256 it stays
     * within about 0.4%. Costs 1 KB per market per stream update.
     */
    private static final int SAMPLE_COUNT = 256;

    @Override
    protected StreamCodec<ByteBuf, RuntimeStreamData> runtimeDataCodec() {
        return RuntimeStreamData.CODEC;
    }

    @Override
    protected RuntimeStreamData provideRuntimeData() {
        if (marketData.isEmpty()) return null;
        List<RuntimeStreamData.MarketDistribution> entries = new ArrayList<>();
        for (Map.Entry<ItemID, RuntimeData> entry : marketData.entrySet()) {
            RuntimeData data = entry.getValue();
            MarketInterface interf = getMarketInterface(entry.getKey());
            if (interf == null) continue;
            double marketPrice = data.currentMarketPrice;
            double maxPrice = Math.max(marketPrice * 2.5, data.calculator.defaultPrice * 2.5);
            if (maxPrice <= 0.01) maxPrice = 10;
            double startPrice = 0.01;
            double priceStep = (maxPrice - startPrice) / (SAMPLE_COUNT - 1);
            float[] volumes = new float[SAMPLE_COUNT];
            // Stream raw per-backend-price-point volumes (same units as orderbook)
            for (int i = 0; i < SAMPLE_COUNT; i++) {
                double price = startPrice + priceStep * i;
                volumes[i] = interf.oderBook.getDefaultRawVolume(price);
            }
            entries.add(new RuntimeStreamData.MarketDistribution(
                    entry.getKey().getShort(), startPrice, priceStep, volumes, data.openInterestLong, data.openInterestShort));
        }
        return new RuntimeStreamData(entries);
    }

    @Override
    public long getRuntimeDataStreamInterval() {
        return 500;
    }
}
