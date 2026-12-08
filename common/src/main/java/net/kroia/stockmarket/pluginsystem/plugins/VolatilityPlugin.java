package net.kroia.stockmarket.pluginsystem.plugins;

import net.kroia.modutilities.NbtCompat;

import io.netty.buffer.ByteBuf;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.TimerMillis;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.pluginsystem.plugin.ServerPlugin;
import net.kroia.stockmarket.pluginsystem.interaction.MarketInterface;
import net.kroia.stockmarket.util.NormalizedRandomPriceGenerator;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.codec.StreamCodec;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.LongSupplier;

/**
 * Random-walk volatility on top of the flow equilibrium.
 * <p>
 * T-213: the net-flow price model (flow band, capacity, θ cap, saturation, equilibrium) moved to the
 * {@link NetFlowPlugin}. This plugin only reads the equilibrium the NetFlowPlugin published this tick
 * ({@link net.kroia.stockmarket.api.plugin.interaction.IPluginMarket#getEquilibriumPrice}, the default price if
 * there is none) and sets the target price to {@code equilibrium x (1 + noise x volatilityScale)}.
 */
public class VolatilityPlugin extends ServerPlugin<VolatilityPlugin.Settings, Void> {

    /**
     * Default amplitude of the price noise relative to the equilibrium price. At 0.1 the target price usually
     * deviates about +-3% from the equilibrium, 90% of the time within +-8%, mostly as multi-day trends; hourly
     * moves are about 0.7%. SM-438: lowered from 0.3 (the default of 2.1.0 to 2.2.2); {@link #load} switches
     * markets still on the old default once.
     * The noise is four mean-reverting walks (tau 5 min / 1 h / 8 h / 60 h, total sigma ~0.47 noise), see
     * {@link NormalizedRandomPriceGenerator}.
     */
    public static final float DEFAULT_VOLATILITY_SCALE = 0.1f;

    /** SM-438: the default before 2.4.0; markets still on it are switched to {@link #DEFAULT_VOLATILITY_SCALE} once. */
    public static final float OLD_DEFAULT_VOLATILITY_SCALE = 0.3f;

    /** SM-438: plugin NBT flag, written by every save; its absence marks a save from before the default change. */
    public static final String SCALE_SWITCH_DONE_KEY = "volatilityDefault01Done";

    /**
     * Custom per-market settings of the noise.
     *
     * @param volatilityScale multiplier of the noise relative to the equilibrium price (0.1 = target usually
     *                        about +-3%, 90% of the time within +-8%, mostly as multi-day trends; hourly moves about 0.7%;
     *                        see {@link NormalizedRandomPriceGenerator})
     */
    public record Settings(float volatilityScale) {
        /**
         * Wire layout (T-213): one float, volatilityScale. Older payloads (1 float, or 5/6/8 fields from before
         * T-213 that also carried the flow settings, now in {@link NetFlowPlugin}) start with the same float;
         * their trailing bytes are skipped (every decode path wraps exactly one payload per buffer).
         */
        public static final StreamCodec<ByteBuf, Settings> CODEC = new StreamCodec<>() {
            @Override
            public Settings decode(ByteBuf buf) {
                float volatilityScale = buf.readFloat();
                buf.skipBytes(buf.readableBytes());
                return new Settings(volatilityScale);
            }
            @Override
            public void encode(ByteBuf buf, Settings s) {
                buf.writeFloat(s.volatilityScale());
            }
        };

        /** Creates a Settings instance with all default values. */
        public static Settings createDefault() {
            return new Settings(DEFAULT_VOLATILITY_SCALE);
        }
    }

    /**
     * Per-market data holding an independent price generator and timer,
     * so each market gets its own random walk.
     */
    static class MarketData {
        final NormalizedRandomPriceGenerator priceGenerator;
        final TimerMillis timer;
        /** Source of the walk step intervals: the shared RNG, or a seeded one ({@link #test_setSeed}). */
        final Random rng;
        Settings settings = Settings.createDefault();

        MarketData() {
            rng = testSeed != null ? new Random(testSeed) : random;
            priceGenerator = new NormalizedRandomPriceGenerator(testSeed != null ? rng : null);
            LongSupplier clock = testClock;
            timer = clock == null ? new TimerMillis(false) : new TimerMillis(false) {
                @Override
                public long currentTimeMillis() { return clock.getAsLong(); }
            };
            timer.start(rng.nextInt(10000));
        }
    }

    private static final Random random = new Random();
    /** SM-336 test hook: seed of the random walk of markets subscribed from now on (null = unseeded). */
    private static Long testSeed = null;
    /** SM-336 test hook: clock (ms) of the walk timer of markets subscribed from now on (null = wall clock). */
    private static LongSupplier testClock = null;

    /**
     * SM-336 test hook: seeds the random walk (step values and step intervals) of every market subscribed
     * after this call, so a simulation replays the same walk. null restores the unseeded production RNG.
     *
     * @param seed the seed, or null
     */
    public static void test_setSeed(Long seed) { testSeed = seed; }

    /**
     * SM-336 test hook: drives the walk timer of every market subscribed after this call from a simulated
     * clock instead of the wall clock, so a simulation faster than 20 TPS steps the walk at game speed.
     *
     * @param clock current simulated time in ms (must start above 0), or null for the wall clock
     */
    public static void test_setClock(LongSupplier clock) { testClock = clock; }
    private final Map<ItemID, MarketData> marketData = new HashMap<>();
    /**
     * SM-327: each market's loaded "marketData" entry, written back under the current keys on save. A pre-T-213
     * entry also holds the old flow settings and flow state the NetFlowPlugin split reads; if the split fails and
     * the world is saved before the retry, they would otherwise be lost. Cleared by {@link #dropLegacyFlowData()}
     * once the split has succeeded.
     */
    private final Map<ItemID, CompoundTag> legacyMarketTags = new HashMap<>();

    public VolatilityPlugin()
    {
        super();
    }

    @Override
    public void init() {

    }

    @Override
    public void deInit() {

    }

    @Override
    public void update(List<MarketInterface> markets) {
        for (MarketInterface market : markets) {
            MarketData data = marketData.get(market.market.getMarketID());
            if (data == null) continue;

            // The random-walk target price is only meaningful for markets whose
            // virtual orderbook is enabled — the downstream consumers (e.g.
            // TargetPriceBot) also skip disabled markets, so producing a target
            // here would be dead work.
            if (!market.market.isVirtualOrderbookEnabled()) continue;

            // Each market advances its own random walk timer independently
            if (data.timer.check()) {
                // SM-337: the walk advances by the elapsed (real or simulated) time, not by the step count
                long elapsedMs = data.timer.getElapsedTime();
                data.timer.start(100 + data.rng.nextLong(100 * 10L + 1));
                data.priceGenerator.step(elapsedMs);
            }

            // T-213: the random walk oscillates around the NetFlowPlugin's equilibrium (default price without one).
            double equilibrium = market.market.getEquilibriumPrice();

            // Scale random walk proportionally to the equilibrium price for equal percentage volatility
            double deviation = data.priceGenerator.getCurrentValue() * data.settings.volatilityScale();
            market.market.setTargetPrice(Math.max(0, equilibrium * (1.0 + deviation)));
        }
    }

    /**
     * @param marketID the market
     * @return the settings the plugin currently runs this market with (after load), null for unknown markets
     */
    public Settings getMarketSettings(ItemID marketID) {
        MarketData data = marketData.get(marketID);
        return data != null ? data.settings : null;
    }

    @Override
    public void finalize(List<MarketInterface> markets) {

    }

    @Override
    public void onMarketSubscribed(ItemID marketID) {
        marketData.put(marketID, new MarketData());
    }

    @Override
    public void onMarketUnsubscribed(ItemID marketID) {
        marketData.remove(marketID);
    }

    @Override
    public void onEnable() {

    }

    @Override
    public void onDisable() {

    }

    @Override
    public boolean save(CompoundTag tag) {
        // Save per-market price generator state so random walks persist across restarts
        ListTag marketsTag = new ListTag();
        for (Map.Entry<ItemID, MarketData> entry : marketData.entrySet()) {
            CompoundTag legacy = legacyMarketTags.get(entry.getKey());
            CompoundTag marketTag = legacy != null ? legacy.copy() : new CompoundTag(); // SM-327: keep the old flow keys
            entry.getKey().save(marketTag);
            CompoundTag generatorTag = new CompoundTag();
            entry.getValue().priceGenerator.save(generatorTag);
            marketTag.put("priceGenerator", generatorTag);
            marketTag.putFloat("volatilityScale", entry.getValue().settings.volatilityScale());
            marketsTag.add(marketTag);
        }
        tag.put("marketData", marketsTag);
        tag.putBoolean(SCALE_SWITCH_DONE_KEY, true);
        return true;
    }

    @Override
    public boolean load(CompoundTag tag) {
        // Restore per-market price generator state (marketData map is already populated
        // because subscribeToMarket() is called before load() in ServerPluginManager).
        // T-213: pre-T-213 saves also carry the flow keys (flowSensitivity, satFlow, ...); the
        // NetFlowPlugin migration reads them, this plugin ignores them but keeps them for save (SM-327).
        if (tag.contains("marketData")) {
            ListTag marketsTag = NbtCompat.getList(tag, "marketData", 10);
            for (int i = 0; i < marketsTag.size(); i++) {
                CompoundTag marketTag = NbtCompat.getCompound(marketsTag, i);
                ItemID marketID = ItemID.createFromTag(marketTag);
                if (marketID != null && marketID.isValid()) {
                    MarketData data = marketData.get(marketID);
                    if (data != null) {
                        legacyMarketTags.put(marketID, marketTag.copy());
                        if (marketTag.contains("priceGenerator")) {
                            data.priceGenerator.load(NbtCompat.getCompound(marketTag, "priceGenerator"));
                        }
                        if (marketTag.contains("volatilityScale"))
                            data.settings = new Settings(NbtCompat.getFloat(marketTag, "volatilityScale"));
                    }
                }
            }
        }
        if (!NbtCompat.getBoolean(tag, SCALE_SWITCH_DONE_KEY))
            switchOldDefaultScale();
        return true;
    }

    /**
     * SM-438: one-time switch of every market whose scale is still the old default 0.3 (tolerance 1e-3) to the
     * new default 0.1; other values stay. Runs from {@link #load} only for saves without
     * {@link #SCALE_SWITCH_DONE_KEY}, and every save writes the flag, so a scale an admin sets to 0.3 later
     * is kept. Logs how many markets were switched and left.
     */
    private void switchOldDefaultScale() {
        int switched = 0;
        int left = 0;
        for (Map.Entry<ItemID, MarketData> entry : marketData.entrySet()) {
            if (Math.abs(entry.getValue().settings.volatilityScale() - OLD_DEFAULT_VOLATILITY_SCALE) < 1e-3f) {
                // replaceCustomSettings also updates the per-market settings map that is saved and shown in the UI
                replaceCustomSettings(entry.getKey(), new Settings(DEFAULT_VOLATILITY_SCALE));
                switched++;
            } else
                left++;
        }
        StockMarketMod.LOGGER.info("[StockMarket] Default volatility scale 0.3 -> 0.1: switched {} markets, left {} unchanged",
                switched, left);
    }

    /** SM-327: called after the NetFlowPlugin split has succeeded; later saves write only this plugin's own keys. */
    public void dropLegacyFlowData() {
        legacyMarketTags.clear();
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
        MarketData data = marketData.get(marketID);
        if (data != null) {
            data.settings = settings;
        }
    }
}
