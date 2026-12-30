package net.kroia.stockmarket.pluginsystem.plugins.screen;

import io.netty.buffer.ByteBuf;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.*;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.pluginsystem.plugin.core.PluginSyncData;
import net.kroia.stockmarket.pluginsystem.plugins.DefaultOrderbookVolumeDistributionPlugin;
import net.kroia.stockmarket.pluginsystem.screen.PluginGuiElement;
import net.kroia.stockmarket.screen.uiElements.ApplyButton;
import net.kroia.stockmarket.screen.widgets.OrderbookVolumeHistogram;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * Inline settings GUI for the DefaultOrderbookVolumeDistributionPlugin.
 * Displays volume scale and convergence speed inputs with an Apply button.
 */
public class VolumeDistributionGuiElement extends PluginGuiElement<DefaultOrderbookVolumeDistributionPlugin.Settings, DefaultOrderbookVolumeDistributionPlugin.RuntimeStreamData> {

    private static class Texts {
        private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".volume_distribution.";
        public static final Component VOLUME_SCALE = Component.translatable(PREFIX + "volume_scale");
        public static final Component SPEED = Component.translatable(PREFIX + "speed");
        public static final Component ACCUMULATION_RATE = Component.translatable(PREFIX + "accumulation_rate");
        public static final Component DECUMULATION_RATE = Component.translatable(PREFIX + "decumulation_rate");
        public static final Component APPLY = Component.translatable(PREFIX + "apply");
        public static final Component RESET_VOLUME = Component.translatable(PREFIX + "reset_volume");
        public static final Component VOLUME_SCALE_TOOLTIP = Component.translatable(PREFIX + "volume_scale.tooltip");
        public static final Component SPEED_TOOLTIP = Component.translatable(PREFIX + "speed.tooltip");
        public static final Component ACCUMULATION_RATE_TOOLTIP = Component.translatable(PREFIX + "accumulation_rate.tooltip");
        public static final Component DECUMULATION_RATE_TOOLTIP = Component.translatable(PREFIX + "decumulation_rate.tooltip");
        public static final Component TREND_PERIOD = Component.translatable(PREFIX + "trend_period");
        public static final Component TREND_GAIN = Component.translatable(PREFIX + "trend_gain");
        public static final Component TREND_MAX_FACTOR = Component.translatable(PREFIX + "trend_max_factor");
        public static final Component TREND_PERIOD_TOOLTIP = Component.translatable(PREFIX + "trend_period.tooltip");
        public static final Component TREND_GAIN_TOOLTIP = Component.translatable(PREFIX + "trend_gain.tooltip");
        public static final Component TREND_MAX_FACTOR_TOOLTIP = Component.translatable(PREFIX + "trend_max_factor.tooltip");
        public static final Component ROUND_LEVEL_SCALE = Component.translatable(PREFIX + "round_level_scale");
        public static final Component ROUND_LEVEL_WIDTH = Component.translatable(PREFIX + "round_level_width");
        public static final Component ROUND_LEVEL_RANGE = Component.translatable(PREFIX + "round_level_range");
        public static final Component ROUND_LEVEL_SCALE_TOOLTIP = Component.translatable(PREFIX + "round_level_scale.tooltip");
        public static final Component ROUND_LEVEL_WIDTH_TOOLTIP = Component.translatable(PREFIX + "round_level_width.tooltip");
        public static final Component ROUND_LEVEL_RANGE_TOOLTIP = Component.translatable(PREFIX + "round_level_range.tooltip");
        public static final Component WALL_PERIOD = Component.translatable(PREFIX + "wall_period");
        public static final Component WALL_DEAD_ZONE = Component.translatable(PREFIX + "wall_dead_zone");
        public static final Component WALL_STRENGTH = Component.translatable(PREFIX + "wall_strength");
        public static final Component WALL_CAP = Component.translatable(PREFIX + "wall_cap");
        public static final Component WALL_PERIOD_TOOLTIP = Component.translatable(PREFIX + "wall_period.tooltip");
        public static final Component WALL_DEAD_ZONE_TOOLTIP = Component.translatable(PREFIX + "wall_dead_zone.tooltip");
        public static final Component WALL_STRENGTH_TOOLTIP = Component.translatable(PREFIX + "wall_strength.tooltip");
        public static final Component WALL_CAP_TOOLTIP = Component.translatable(PREFIX + "wall_cap.tooltip");
        // SM-437 cascade depth
        public static final Component CASCADE_ENABLED = Component.translatable(PREFIX + "cascade_enabled");
        public static final Component CASCADE_COVER = Component.translatable(PREFIX + "cascade_cover");
        public static final Component CASCADE_DEAD_BAND = Component.translatable(PREFIX + "cascade_dead_band");
        public static final Component CASCADE_RAMP = Component.translatable(PREFIX + "cascade_ramp");
        public static final Component OPEN_INTEREST = Component.translatable(PREFIX + "open_interest");
        public static final Component OPEN_INTEREST_NET = Component.translatable(PREFIX + "open_interest_net");
        public static final Component CASCADE_ENABLED_TOOLTIP = Component.translatable(PREFIX + "cascade_enabled.tooltip");
        public static final Component CASCADE_COVER_TOOLTIP = Component.translatable(PREFIX + "cascade_cover.tooltip");
        public static final Component CASCADE_DEAD_BAND_TOOLTIP = Component.translatable(PREFIX + "cascade_dead_band.tooltip");
        public static final Component CASCADE_RAMP_TOOLTIP = Component.translatable(PREFIX + "cascade_ramp.tooltip");
        public static final Component OPEN_INTEREST_TOOLTIP = Component.translatable(PREFIX + "open_interest.tooltip");
        public static final Component OPEN_INTEREST_NET_TOOLTIP = Component.translatable(PREFIX + "open_interest_net.tooltip");
    }

    private final Label volumeScaleLabel;
    private final TextBox volumeScaleTextBox;
    private final Label speedLabel;
    private final TextBox speedTextBox;
    private final Label accumulationRateLabel;
    private final TextBox accumulationRateTextBox;
    private final Label decumulationRateLabel;
    private final TextBox decumulationRateTextBox;
    private final Label trendPeriodLabel;
    private final TextBox trendPeriodTextBox;
    private final Label trendGainLabel;
    private final TextBox trendGainTextBox;
    private final Label trendMaxFactorLabel;
    private final TextBox trendMaxFactorTextBox;
    /** T-212 round-level cluster fields: scale S, width sigma, range lambda. */
    private final Label roundLevelScaleLabel;
    private final TextBox roundLevelScaleTextBox;
    private final Label roundLevelWidthLabel;
    private final TextBox roundLevelWidthTextBox;
    private final Label roundLevelRangeLabel;
    private final TextBox roundLevelRangeTextBox;
    /** SM-340 slow-average wall fields: period, dead zone, strength, cap. */
    private final Label wallPeriodLabel;
    private final TextBox wallPeriodTextBox;
    private final Label wallDeadZoneLabel;
    private final TextBox wallDeadZoneTextBox;
    private final Label wallStrengthLabel;
    private final TextBox wallStrengthTextBox;
    private final Label wallCapLabel;
    private final TextBox wallCapTextBox;
    /** SM-437 cascade depth: on/off, cover limit, dead band, ramp width (percent), and the read-only open interest. */
    private final CheckBox cascadeEnabledCheckBox;
    private final Label cascadeCoverLabel;
    private final TextBox cascadeCoverTextBox;
    private final Label cascadeDeadBandLabel;
    private final TextBox cascadeDeadBandTextBox;
    private final Label cascadeRampLabel;
    private final TextBox cascadeRampTextBox;
    private final Label openInterestLabel;
    private final Label openInterestValue;
    private final Label openInterestNetLabel;
    private final Label openInterestNetValue;
    private final ApplyButton applyButton;
    private final Button applyAllButton;
    private final Button resetVolumeButton;
    /** Fills the form with the plugin defaults (null = hidden); own row below the buttons. */
    private final @Nullable Button defaultsButton;
    private @Nullable OrderbookVolumeHistogram histogram;
    private @Nullable OrderbookVolumeHistogram.Overlay volumeOverlay;
    private float currentVolumeScale = 1.0f;
    private final Map<Short, DefaultOrderbookVolumeDistributionPlugin.RuntimeStreamData.MarketDistribution> marketDistributions = new HashMap<>();
    private Map<ItemID, DefaultOrderbookVolumeDistributionPlugin.Settings> allSettings = new HashMap<>();

    public VolumeDistributionGuiElement() {
        volumeScaleLabel = new Label(Texts.VOLUME_SCALE.getString());
        volumeScaleLabel.setAlignment(Alignment.RIGHT);
        volumeScaleTextBox = new TextBox();
        volumeScaleTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        speedLabel = new Label(Texts.SPEED.getString());
        speedLabel.setAlignment(Alignment.RIGHT);
        speedTextBox = new TextBox();
        speedTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        accumulationRateLabel = new Label(Texts.ACCUMULATION_RATE.getString());
        accumulationRateLabel.setAlignment(Alignment.RIGHT);
        accumulationRateTextBox = new TextBox();
        accumulationRateTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        decumulationRateLabel = new Label(Texts.DECUMULATION_RATE.getString());
        decumulationRateLabel.setAlignment(Alignment.RIGHT);
        decumulationRateTextBox = new TextBox();
        decumulationRateTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        trendPeriodLabel = new Label(Texts.TREND_PERIOD.getString());
        trendPeriodLabel.setAlignment(Alignment.RIGHT);
        trendPeriodTextBox = new TextBox();
        trendPeriodTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        trendGainLabel = new Label(Texts.TREND_GAIN.getString());
        trendGainLabel.setAlignment(Alignment.RIGHT);
        trendGainTextBox = new TextBox();
        trendGainTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        trendMaxFactorLabel = new Label(Texts.TREND_MAX_FACTOR.getString());
        trendMaxFactorLabel.setAlignment(Alignment.RIGHT);
        trendMaxFactorTextBox = new TextBox();
        trendMaxFactorTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        roundLevelScaleLabel = new Label(Texts.ROUND_LEVEL_SCALE.getString());
        roundLevelScaleLabel.setAlignment(Alignment.RIGHT);
        roundLevelScaleTextBox = new TextBox();
        roundLevelScaleTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        roundLevelWidthLabel = new Label(Texts.ROUND_LEVEL_WIDTH.getString());
        roundLevelWidthLabel.setAlignment(Alignment.RIGHT);
        roundLevelWidthTextBox = new TextBox();
        roundLevelWidthTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        roundLevelRangeLabel = new Label(Texts.ROUND_LEVEL_RANGE.getString());
        roundLevelRangeLabel.setAlignment(Alignment.RIGHT);
        roundLevelRangeTextBox = new TextBox();
        roundLevelRangeTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        wallPeriodLabel = new Label(Texts.WALL_PERIOD.getString());
        wallPeriodLabel.setAlignment(Alignment.RIGHT);
        wallPeriodTextBox = new TextBox();
        wallPeriodTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        wallDeadZoneLabel = new Label(Texts.WALL_DEAD_ZONE.getString());
        wallDeadZoneLabel.setAlignment(Alignment.RIGHT);
        wallDeadZoneTextBox = new TextBox();
        wallDeadZoneTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        wallStrengthLabel = new Label(Texts.WALL_STRENGTH.getString());
        wallStrengthLabel.setAlignment(Alignment.RIGHT);
        wallStrengthTextBox = new TextBox();
        wallStrengthTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        wallCapLabel = new Label(Texts.WALL_CAP.getString());
        wallCapLabel.setAlignment(Alignment.RIGHT);
        wallCapTextBox = new TextBox();
        wallCapTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        cascadeEnabledCheckBox = new CheckBox(Texts.CASCADE_ENABLED.getString());
        cascadeCoverLabel = rightLabel(Texts.CASCADE_COVER);
        cascadeCoverTextBox = numberBox();
        cascadeDeadBandLabel = rightLabel(Texts.CASCADE_DEAD_BAND);
        cascadeDeadBandTextBox = numberBox();
        cascadeRampLabel = rightLabel(Texts.CASCADE_RAMP);
        cascadeRampTextBox = numberBox();
        openInterestLabel = rightLabel(Texts.OPEN_INTEREST);
        openInterestValue = new Label("-");
        openInterestNetLabel = rightLabel(Texts.OPEN_INTEREST_NET);
        openInterestNetValue = new Label("-");

        applyButton = new ApplyButton(Texts.APPLY.getString(), this::onApply);
        resetVolumeButton = new Button(Texts.RESET_VOLUME.getString(), this::onResetVolume);
        // Apply-to-all never resets the volume (resetVolume = false)
        applyAllButton = new Button(ApplyAllTexts.APPLY_ALL.getString(), () -> confirmApplyToAllMarkets(readSettings(false)));
        setSettingTooltip(ApplyAllTexts.APPLY_ALL_TOOLTIP, applyAllButton);
        defaultsButton = createDefaultsButton();

        setSettingTooltip(Texts.VOLUME_SCALE_TOOLTIP, volumeScaleLabel, volumeScaleTextBox);
        setSettingTooltip(Texts.SPEED_TOOLTIP, speedLabel, speedTextBox);
        setSettingTooltip(Texts.ACCUMULATION_RATE_TOOLTIP, accumulationRateLabel, accumulationRateTextBox);
        setSettingTooltip(Texts.DECUMULATION_RATE_TOOLTIP, decumulationRateLabel, decumulationRateTextBox);
        setSettingTooltip(Texts.TREND_PERIOD_TOOLTIP, trendPeriodLabel, trendPeriodTextBox);
        setSettingTooltip(Texts.TREND_GAIN_TOOLTIP, trendGainLabel, trendGainTextBox);
        setSettingTooltip(Texts.TREND_MAX_FACTOR_TOOLTIP, trendMaxFactorLabel, trendMaxFactorTextBox);
        setSettingTooltip(Texts.ROUND_LEVEL_SCALE_TOOLTIP, roundLevelScaleLabel, roundLevelScaleTextBox);
        setSettingTooltip(Texts.ROUND_LEVEL_WIDTH_TOOLTIP, roundLevelWidthLabel, roundLevelWidthTextBox);
        setSettingTooltip(Texts.ROUND_LEVEL_RANGE_TOOLTIP, roundLevelRangeLabel, roundLevelRangeTextBox);
        setSettingTooltip(Texts.WALL_PERIOD_TOOLTIP, wallPeriodLabel, wallPeriodTextBox);
        setSettingTooltip(Texts.WALL_DEAD_ZONE_TOOLTIP, wallDeadZoneLabel, wallDeadZoneTextBox);
        setSettingTooltip(Texts.WALL_STRENGTH_TOOLTIP, wallStrengthLabel, wallStrengthTextBox);
        setSettingTooltip(Texts.WALL_CAP_TOOLTIP, wallCapLabel, wallCapTextBox);
        setSettingTooltip(Texts.CASCADE_ENABLED_TOOLTIP, cascadeEnabledCheckBox);
        setSettingTooltip(Texts.CASCADE_COVER_TOOLTIP, cascadeCoverLabel, cascadeCoverTextBox);
        setSettingTooltip(Texts.CASCADE_DEAD_BAND_TOOLTIP, cascadeDeadBandLabel, cascadeDeadBandTextBox);
        setSettingTooltip(Texts.CASCADE_RAMP_TOOLTIP, cascadeRampLabel, cascadeRampTextBox);
        setSettingTooltip(Texts.OPEN_INTEREST_TOOLTIP, openInterestLabel, openInterestValue);
        setSettingTooltip(Texts.OPEN_INTEREST_NET_TOOLTIP, openInterestNetLabel, openInterestNetValue);

        addChild(volumeScaleLabel);
        addChild(volumeScaleTextBox);
        addChild(speedLabel);
        addChild(speedTextBox);
        addChild(accumulationRateLabel);
        addChild(accumulationRateTextBox);
        addChild(decumulationRateLabel);
        addChild(decumulationRateTextBox);
        addChild(trendPeriodLabel);
        addChild(trendPeriodTextBox);
        addChild(trendGainLabel);
        addChild(trendGainTextBox);
        addChild(trendMaxFactorLabel);
        addChild(trendMaxFactorTextBox);
        addChild(roundLevelScaleLabel);
        addChild(roundLevelScaleTextBox);
        addChild(roundLevelWidthLabel);
        addChild(roundLevelWidthTextBox);
        addChild(roundLevelRangeLabel);
        addChild(roundLevelRangeTextBox);
        addChild(wallPeriodLabel);
        addChild(wallPeriodTextBox);
        addChild(wallDeadZoneLabel);
        addChild(wallDeadZoneTextBox);
        addChild(wallStrengthLabel);
        addChild(wallStrengthTextBox);
        addChild(wallCapLabel);
        addChild(wallCapTextBox);
        addChild(cascadeEnabledCheckBox);
        addChild(cascadeCoverLabel);
        addChild(cascadeCoverTextBox);
        addChild(cascadeDeadBandLabel);
        addChild(cascadeDeadBandTextBox);
        addChild(cascadeRampLabel);
        addChild(cascadeRampTextBox);
        addChild(openInterestLabel);
        addChild(openInterestValue);
        addChild(openInterestNetLabel);
        addChild(openInterestNetValue);
        addChild(applyButton);
        addChild(applyAllButton);
        addChild(resetVolumeButton);
        if (defaultsButton != null) addChild(defaultsButton);

        // 20 label+field rows (SM-437: 4 cascade settings + 2 open interest rows), 1 button row with Apply +
        // Apply-to-all + Reset side by side, and the Defaults button in its own row
        setHeight(22 * (defaultElementHeight + spacing) + padding);
    }

    private static Label rightLabel(Component text) {
        Label label = new Label(text.getString());
        label.setAlignment(Alignment.RIGHT);
        return label;
    }

    private static TextBox numberBox() {
        TextBox box = new TextBox();
        box.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));
        return box;
    }

    /** SM-437: shows the open interest of the active market from the last stream data ("-" if none yet). */
    private void showOpenInterest() {
        ItemID active = getActiveMarket();
        var d = active == null ? null : marketDistributions.get(active.getShort());
        if (d == null) {
            openInterestValue.setText("-");
            openInterestNetValue.setText("-");
            return;
        }
        openInterestValue.setText(groupThousands(d.openInterestLong()) + " / " + groupThousands(d.openInterestShort()));
        double net = d.openInterestLong() - d.openInterestShort();
        openInterestNetValue.setText((net > 0 ? "+" : "") + groupThousands(net));
    }

    /** @return the value rounded to whole items, thousands separated by an apostrophe (3'200'000) */
    private static String groupThousands(double v) {
        return String.format(java.util.Locale.ROOT, "%,.0f", v).replace(',', '\'');
    }

    @Override
    public void setOrderbookVolumeHistogram(@Nullable OrderbookVolumeHistogram histogram) {
        if (this.histogram != null && volumeOverlay != null) {
            this.histogram.removeOverlay(volumeOverlay);
        }
        this.histogram = histogram;
        if (histogram != null) {
            volumeOverlay = this::renderVolumeOverlay;
            histogram.addOverlay(volumeOverlay);
        } else {
            volumeOverlay = null;
        }
    }

    @Override
    protected DefaultOrderbookVolumeDistributionPlugin.Settings readForm() {
        return readSettings(false);
    }

    @Override
    protected StreamCodec<ByteBuf, DefaultOrderbookVolumeDistributionPlugin.Settings> customSettingsCodec() {
        return DefaultOrderbookVolumeDistributionPlugin.Settings.CODEC;
    }

    @Override
    protected StreamCodec<ByteBuf, DefaultOrderbookVolumeDistributionPlugin.RuntimeStreamData> runtimeDataCodec() {
        return DefaultOrderbookVolumeDistributionPlugin.RuntimeStreamData.CODEC;
    }

    @Override
    protected void onRuntimeDataReceived(DefaultOrderbookVolumeDistributionPlugin.RuntimeStreamData data) {
        marketDistributions.clear();
        for (var entry : data.entries()) {
            marketDistributions.put(entry.itemId(), entry);
        }
        showOpenInterest();
    }

    @Override
    protected void onPluginSyncDataReceived(PluginSyncData data, @Nullable Map<ItemID, DefaultOrderbookVolumeDistributionPlugin.Settings> customSettingsMap) {
        if (customSettingsMap != null) {
            allSettings = new HashMap<>(customSettingsMap);
        }
        // Populate textboxes if a market is already selected
        ItemID active = getActiveMarket();
        if (active != null && allSettings.containsKey(active)) {
            populateSettingsFromMarket(active);
        }
        startDataStream();
    }

    private void populateSettingsFromMarket(ItemID marketID) {
        DefaultOrderbookVolumeDistributionPlugin.Settings s = allSettings.get(marketID);
        if (s != null) {
            volumeScaleTextBox.setText(s.volumeScale(), 6);
            speedTextBox.setText(s.speed(), 6);
            accumulationRateTextBox.setText(s.accumulationRate(), 6);
            decumulationRateTextBox.setText(s.decumulationRate(), 6);
            showTrend(s);
            currentVolumeScale = s.volumeScale();
        }
    }

    @Override
    protected DefaultOrderbookVolumeDistributionPlugin.Settings defaultSettings() {
        return DefaultOrderbookVolumeDistributionPlugin.Settings.createDefault();
    }

    @Override
    protected void showSettings(DefaultOrderbookVolumeDistributionPlugin.Settings s) {
        // only the form; currentVolumeScale (overlay) follows on Apply
        volumeScaleTextBox.setText(s.volumeScale(), 6);
        speedTextBox.setText(s.speed(), 6);
        accumulationRateTextBox.setText(s.accumulationRate(), 6);
        decumulationRateTextBox.setText(s.decumulationRate(), 6);
        showTrend(s);
    }

    /** Fills the trend accumulation, (T-212) round-level cluster and (SM-340) wall fields from {@code s}. */
    private void showTrend(DefaultOrderbookVolumeDistributionPlugin.Settings s) {
        trendPeriodTextBox.setText(s.trendPeriodMinutes(), 6);
        trendGainTextBox.setText(s.trendGain(), 6);
        trendMaxFactorTextBox.setText(s.trendMaxFactor(), 6);
        roundLevelScaleTextBox.setText(s.roundLevelScale(), 6);
        roundLevelWidthTextBox.setText(s.roundLevelWidth(), 6);
        roundLevelRangeTextBox.setText(s.roundLevelRange(), 6);
        wallPeriodTextBox.setText(s.wallPeriodMinutes(), 6);
        wallDeadZoneTextBox.setText(s.wallDeadZone(), 6);
        wallStrengthTextBox.setText(s.wallStrength(), 6);
        wallCapTextBox.setText(s.wallCap(), 6);
        cascadeEnabledCheckBox.setChecked(s.cascadeEnabled());
        cascadeCoverTextBox.setText(s.cascadeCoverPercent(), 6);
        cascadeDeadBandTextBox.setText(s.cascadeDeadBandPercent(), 6);
        cascadeRampTextBox.setText(s.cascadeRampPercent(), 6);
    }

    @Override
    protected void onActiveMarketChanged(@Nullable ItemID marketID) {
        if (marketID != null && allSettings.containsKey(marketID)) {
            populateSettingsFromMarket(marketID);
        }
        showOpenInterest();
    }

    @Override
    protected void onCustomSettingsResponse(boolean success, @Nullable ItemID marketID, @Nullable DefaultOrderbookVolumeDistributionPlugin.Settings confirmedSettings) {
        if (success && marketID != null && confirmedSettings != null) {
            allSettings.put(marketID, confirmedSettings);
        }
    }

    /**
     * Builds the settings from the current input values.
     *
     * @param resetVolume true to also wipe the market's current virtual volume
     */
    private DefaultOrderbookVolumeDistributionPlugin.Settings readSettings(boolean resetVolume) {
        return new DefaultOrderbookVolumeDistributionPlugin.Settings(
                (float) volumeScaleTextBox.getDouble(),
                (float) speedTextBox.getDouble(),
                (float) accumulationRateTextBox.getDouble(),
                (float) decumulationRateTextBox.getDouble(),
                resetVolume,
                (float) trendPeriodTextBox.getDouble(),
                (float) trendGainTextBox.getDouble(),
                (float) trendMaxFactorTextBox.getDouble(),
                (float) roundLevelScaleTextBox.getDouble(),
                (float) roundLevelWidthTextBox.getDouble(),
                (float) roundLevelRangeTextBox.getDouble(),
                (float) wallPeriodTextBox.getDouble(),
                (float) wallDeadZoneTextBox.getDouble(),
                (float) wallStrengthTextBox.getDouble(),
                (float) wallCapTextBox.getDouble(),
                cascadeEnabledCheckBox.isChecked(),
                (float) cascadeCoverTextBox.getDouble(),
                (float) cascadeDeadBandTextBox.getDouble(),
                (float) cascadeRampTextBox.getDouble()
        );
    }

    private void onApply() {
        ItemID market = getActiveMarket();
        if (market == null) return;
        sendCustomSettings(market, readSettings(false));
        currentVolumeScale = (float) volumeScaleTextBox.getDouble();
    }

    private void onResetVolume() {
        ItemID market = getActiveMarket();
        if (market == null) return;
        sendCustomSettings(market, readSettings(true));
        currentVolumeScale = (float) volumeScaleTextBox.getDouble();
    }

    @Override
    protected void layoutChanged() {
        int w = getWidth();
        int eh = defaultElementHeight;
        int labelW = w / 2;
        int fieldW = w - labelW - spacing - padding * 2;
        int padding = PluginGuiElement.padding;

        int y = padding;
        volumeScaleLabel.setBounds(padding, y, labelW, eh);
        volumeScaleTextBox.setBounds(volumeScaleLabel.getRight() + spacing, y, fieldW, eh);

        y = volumeScaleTextBox.getBottom() + spacing;
        speedLabel.setBounds(padding, y, labelW, eh);
        speedTextBox.setBounds(speedLabel.getRight() + spacing, y, fieldW, eh);

        y = speedTextBox.getBottom() + spacing;
        accumulationRateLabel.setBounds(padding, y, labelW, eh);
        accumulationRateTextBox.setBounds(accumulationRateLabel.getRight() + spacing, y, fieldW, eh);

        y = accumulationRateTextBox.getBottom() + spacing;
        decumulationRateLabel.setBounds(padding, y, labelW, eh);
        decumulationRateTextBox.setBounds(decumulationRateLabel.getRight() + spacing, y, fieldW, eh);

        y = decumulationRateTextBox.getBottom() + spacing;
        trendPeriodLabel.setBounds(padding, y, labelW, eh);
        trendPeriodTextBox.setBounds(trendPeriodLabel.getRight() + spacing, y, fieldW, eh);

        y = trendPeriodTextBox.getBottom() + spacing;
        trendGainLabel.setBounds(padding, y, labelW, eh);
        trendGainTextBox.setBounds(trendGainLabel.getRight() + spacing, y, fieldW, eh);

        y = trendGainTextBox.getBottom() + spacing;
        trendMaxFactorLabel.setBounds(padding, y, labelW, eh);
        trendMaxFactorTextBox.setBounds(trendMaxFactorLabel.getRight() + spacing, y, fieldW, eh);

        y = trendMaxFactorTextBox.getBottom() + spacing;
        roundLevelScaleLabel.setBounds(padding, y, labelW, eh);
        roundLevelScaleTextBox.setBounds(roundLevelScaleLabel.getRight() + spacing, y, fieldW, eh);

        y = roundLevelScaleTextBox.getBottom() + spacing;
        roundLevelWidthLabel.setBounds(padding, y, labelW, eh);
        roundLevelWidthTextBox.setBounds(roundLevelWidthLabel.getRight() + spacing, y, fieldW, eh);

        y = roundLevelWidthTextBox.getBottom() + spacing;
        roundLevelRangeLabel.setBounds(padding, y, labelW, eh);
        roundLevelRangeTextBox.setBounds(roundLevelRangeLabel.getRight() + spacing, y, fieldW, eh);

        y = roundLevelRangeTextBox.getBottom() + spacing;
        wallPeriodLabel.setBounds(padding, y, labelW, eh);
        wallPeriodTextBox.setBounds(wallPeriodLabel.getRight() + spacing, y, fieldW, eh);

        y = wallPeriodTextBox.getBottom() + spacing;
        wallDeadZoneLabel.setBounds(padding, y, labelW, eh);
        wallDeadZoneTextBox.setBounds(wallDeadZoneLabel.getRight() + spacing, y, fieldW, eh);

        y = wallDeadZoneTextBox.getBottom() + spacing;
        wallStrengthLabel.setBounds(padding, y, labelW, eh);
        wallStrengthTextBox.setBounds(wallStrengthLabel.getRight() + spacing, y, fieldW, eh);

        y = wallStrengthTextBox.getBottom() + spacing;
        wallCapLabel.setBounds(padding, y, labelW, eh);
        wallCapTextBox.setBounds(wallCapLabel.getRight() + spacing, y, fieldW, eh);

        y = wallCapTextBox.getBottom() + spacing;
        cascadeEnabledCheckBox.setBounds(padding, y, w - 2 * padding, eh);

        y = cascadeEnabledCheckBox.getBottom() + spacing;
        cascadeCoverLabel.setBounds(padding, y, labelW, eh);
        cascadeCoverTextBox.setBounds(cascadeCoverLabel.getRight() + spacing, y, fieldW, eh);

        y = cascadeCoverTextBox.getBottom() + spacing;
        cascadeDeadBandLabel.setBounds(padding, y, labelW, eh);
        cascadeDeadBandTextBox.setBounds(cascadeDeadBandLabel.getRight() + spacing, y, fieldW, eh);

        y = cascadeDeadBandTextBox.getBottom() + spacing;
        cascadeRampLabel.setBounds(padding, y, labelW, eh);
        cascadeRampTextBox.setBounds(cascadeRampLabel.getRight() + spacing, y, fieldW, eh);

        y = cascadeRampTextBox.getBottom() + spacing;
        openInterestLabel.setBounds(padding, y, labelW, eh);
        openInterestValue.setBounds(openInterestLabel.getRight() + spacing, y, fieldW, eh);

        y = openInterestValue.getBottom() + spacing;
        openInterestNetLabel.setBounds(padding, y, labelW, eh);
        openInterestNetValue.setBounds(openInterestNetLabel.getRight() + spacing, y, fieldW, eh);

        y = openInterestNetValue.getBottom() + spacing;
        int buttonW = (w - 2 * padding - 2 * spacing) / 3;
        applyButton.setBounds(padding, y, buttonW, eh);
        applyAllButton.setBounds(applyButton.getRight() + spacing, y, buttonW, eh);
        if (defaultsButton != null) defaultsButton.setBounds(padding, applyButton.getBottom() + spacing, buttonW, eh);
        // second row, two buttons wide: its text does not fit a third of the row
        resetVolumeButton.setBounds(padding + buttonW + spacing, applyButton.getBottom() + spacing, 2 * buttonW + spacing, eh);
    }

    @Override
    protected void render() {
        applyButton.setUnsaved(hasUnsavedChanges()); // SM-550
    }

    private void renderVolumeOverlay(OrderbookVolumeHistogram histogram) {
        ClientMarket market = histogram.getMarket();
        if (market == null) return;

        var distribution = marketDistributions.get(market.getItemID().getShort());
        if (distribution == null) return;

        double startPrice = histogram.getStartPrice();
        double endPrice = histogram.getEndPrice();
        if (startPrice >= endPrice) return;

        float maxAbsVolume = histogram.getMaxAbsVolume();
        if (maxAbsVolume <= 0) return;

        // Streamed data is in raw per-backend-price-point units (same as orderbook).
        // Histogram shows summed raw volume per chunk. Multiply by backend prices per chunk.
        float scaleFactor = market.getItemFractionScaleFactor();
        int histogramChunks = histogram.getChunkCount();
        if (histogramChunks <= 0) histogramChunks = 50;
        float backendPricesPerChunk = (float)((endPrice - startPrice) * scaleFactor / histogramChunks);

        int chunkCount = 50;
        double chunkPriceDelta = (endPrice - startPrice) / chunkCount;

        int lastX = -1;
        int lastY = -1;
        int lineColor = 0xFFFFAA00;

        for (int i = 0; i <= chunkCount; i++) {
            double price = startPrice + chunkPriceDelta * i;
            float targetVolume = Math.abs(distribution.volumeAt(price)) * backendPricesPerChunk / scaleFactor;
            int x = histogram.toCanvasSpaceX(targetVolume);
            int y = histogram.toCanvasSpaceY(price);

            if (lastX >= 0) {
                histogram.drawLine(lastX, lastY, x, y, 1.5f, lineColor);
            }
            lastX = x;
            lastY = y;
        }
    }
}
