package net.kroia.stockmarket.screen.widgets;

import net.kroia.stockmarket.screen.uiElements.UiTexts;
import net.kroia.modutilities.TimerMillis;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.networking.request.ServerTimeRequest;
import net.kroia.stockmarket.screen.uiElements.ApplyButton;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

public class MarketSettingsWidget extends StockMarketGuiElement {

    private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".market_settings_widget.";
    private static final Component MAINTENANCE_TEXT = Component.translatable(PREFIX + "maintenance");
    private static final Component MAINTENANCE_TOOLTIP = Component.translatable(PREFIX + "maintenance.tooltip");
    private static final Component DEFAULT_PRICE_TEXT = Component.translatable(PREFIX + "default_price");
    private static final Component ABUNDANCE_TEXT = Component.translatable(PREFIX + "abundance");
    private static final Component MAX_ORDER_TEXT = Component.translatable(PREFIX + "max_order_volume");
    private static final Component MAX_ORDER_TOOLTIP = Component.translatable(PREFIX + "max_order_volume.tooltip");
    private static final Component VIRTUAL_ORDERBOOK_ENABLED_TEXT = Component.translatable(PREFIX + "virtual_orderbook_enabled");
    private static final Component VIRTUAL_ORDERBOOK_ENABLED_TOOLTIP = Component.translatable(PREFIX + "virtual_orderbook_enabled.tooltip");
    private static final Component RESET_VIRTUAL_ORDERBOOK_TEXT = Component.translatable(PREFIX + "reset_virtual_orderbook");
    private static final Component RESET_VIRTUAL_ORDERBOOK_TOOLTIP = Component.translatable(PREFIX + "reset_virtual_orderbook.tooltip");
    private static final Component CLEAR_VIRTUAL_ORDERBOOK_TEXT = Component.translatable(PREFIX + "clear_virtual_orderbook");
    private static final Component CLEAR_VIRTUAL_ORDERBOOK_TOOLTIP = Component.translatable(PREFIX + "clear_virtual_orderbook.tooltip");
    // T-159: net player item flow row + apply button
    private static final Component NET_FLOW_TEXT = Component.translatable(PREFIX + "net_flow");
    /** Explains the sign of the net flow value (positive = players net-sold, negative = net-bought). */
    private static final Component NET_FLOW_TOOLTIP = Component.translatable(PREFIX + "net_flow.tooltip");
    private static final Component RESET_NET_FLOW_TEXT = Component.translatable(PREFIX + "reset_net_flow");
    private static final Component RESET_NET_FLOW_TOOLTIP = Component.translatable(PREFIX + "reset_net_flow.tooltip");
    // #89: faded (decaying) net flow, the value the price plugins read
    private static final Component FADED_NET_FLOW_TEXT = Component.translatable(PREFIX + "faded_net_flow");
    private static final Component FADED_NET_FLOW_TOOLTIP = Component.translatable(PREFIX + "faded_net_flow.tooltip");
    private static final Component APPLY_TEXT = Component.translatable(PREFIX + "apply");
    private static final Component SAVED_TEXT = Component.translatable(PREFIX + "saved");
    private static final Component SAVE_FAILED_TEXT = Component.translatable(PREFIX + "failed");
    private static final Component ACTION_FAILED_TEXT = Component.translatable(PREFIX + "action_failed");
    private static final Component INVALID_TIME_TOOLTIP = Component.translatable(PREFIX + "invalid_time.tooltip");
    private static final Component VIRTUAL_OFF_TOOLTIP = Component.translatable(PREFIX + "virtual_off.tooltip");

    private static final Component TRADING_HOURS_TEXT = Component.translatable(PREFIX + "trading_hours");
    private static final Component APPLY_ALL_HOURS_TEXT = Component.translatable(PREFIX + "apply_all_hours");
    private static final Component APPLY_ALL_HOURS_TOOLTIP = Component.translatable(PREFIX + "apply_all_hours.tooltip");
    private static final Component APPLY_ALL_HOURS_CONFIRM_TITLE = Component.translatable(PREFIX + "apply_all_hours_confirm.title");
    private static final String APPLY_ALL_HOURS_CONFIRM_MESSAGE_KEY = PREFIX + "apply_all_hours_confirm.message";
    private static final Component INVALID_TIME_TEXT = Component.translatable(PREFIX + "invalid_time");
    private static final String SERVER_TIME_KEY = PREFIX + "server_time";
    private static final Component CLOCK_SOURCE_INGAME = Component.translatable(PREFIX + "clock_source.ingame");
    private static final Component CLOCK_SOURCE_SERVER = Component.translatable(PREFIX + "clock_source.server");
    /** Apply-all feedback: "Trading hours %s-%s applied to %s/%s markets". */
    private static final String APPLY_ALL_HOURS_DONE_KEY = PREFIX + "apply_all_hours_done";

    /** Typing filter for the HH:MM boxes; full validation happens in {@link MarketSettings#parseMinute(String)}. */
    private static final String TIME_TYPING_REGEX = "^\\d{0,2}(:\\d{0,2})?$";

    private static final int elementHeight = 20;

    /** Color of the outline drawn around the trading-hours group. */
    private static final int TRADING_HOURS_FRAME_COLOR = 0xFF777777;

    /** How often the Net Flow value is re-requested from the server, in milliseconds. */
    private static final long NET_FLOW_REFRESH_INTERVAL_MS = 1000;

    private final ClientMarket market;
    private final MarketSettings settings;
    private boolean loading = false;

    /**
     * Throttle for the live Net Flow refresh. Auto-restarting, ticked from {@link #render()},
     * which the GUI framework only calls while this element is actually visible
     * (see {@code GuiElement.renderInternal} / {@code isVisible}). That means the polling
     * stops by itself as soon as the panel is hidden, the tab is switched away or the screen
     * is closed — there is no background thread or scheduled task to tear down.
     */
    private final TimerMillis netFlowRefreshTimer = new TimerMillis(true);

    /** Guards against stacking requests if the server (or a master hop) is slow to answer. */
    private boolean netFlowRequestInFlight = false;

    /** Same guard as {@link #netFlowRequestInFlight}, for the server-time request. */
    private boolean serverTimeRequestInFlight = false;

    private final CheckBox maintenanceCheckBox;
    /** SM-551: the maintenance box applies at once; no refresh overrides it while the answer is pending. */
    private boolean maintenanceRequestInFlight = false;
    /** SM-550: result of Save and of the buttons that act at once. */
    private final Label statusLabel = new Label("");
    private final CheckBox virtualOrderbookEnabledCheckBox;
    private final Label defaultPriceLabel;
    private final TextBox defaultPriceTextBox;
    private final Label abundanceLabel;
    private final TextBox abundanceTextBox;
    /** T-166: max volume of a single player order (MarketSettings.maxOrderVolume, 0 = unlimited). */
    private final Label maxOrderLabel;
    private final TextBox maxOrderTextBox;
    private final Label netFlowLabel;
    private final Label netFlowValueLabel;
    private final Button resetNetFlowButton;
    /** #89: faded net flow row (read-only, refreshed together with the net flow). */
    private final Label fadedNetFlowLabel;
    private final Label fadedNetFlowValueLabel;
    private final Button resetVirtualOrderbookButton;
    private final Button clearVirtualOrderbookButton;
    /** T-219: turns orange while the form differs from {@link #savedFormState}. */
    private final ApplyButton applyButton;
    /**
     * T-219: {@link #formState()} as last loaded from / applied to the server; null until the
     * first load, so nothing counts as unsaved before that.
     */
    private List<Object> savedFormState = null;

    private final Label tradingHoursLabel;
    private final TextBox tradingOpenTextBox;
    private final Label tradingHoursDashLabel;
    private final TextBox tradingCloseTextBox;
    private final Button applyAllHoursButton;
    /** Shows {@code invalid_time} (red) while the window is invalid, otherwise apply-all feedback. */
    private final Label tradingHoursStatusLabel;
    private final Label serverTimeLabel;
    /** Top edge and height of the outline around the trading-hours group; computed in {@link #layoutChanged()}. */
    private int tradingHoursFrameY = 0;
    private int tradingHoursFrameHeight = 0;
    /** Default text color of the time boxes, restored once the input becomes valid again. */
    private final int defaultTimeTextColor;

    public MarketSettingsWidget(ClientMarket market)
    {
        this.market = market;
        this.settings = new MarketSettings();

        maintenanceCheckBox = new CheckBox(MAINTENANCE_TEXT.getString());
        maintenanceCheckBox.setChecked(settings.maintenance);
        maintenanceCheckBox.setOnStateChanged(this::onMaintenanceChanged);
        maintenanceCheckBox.setHoverTooltipSupplier(MAINTENANCE_TOOLTIP::getString);

        virtualOrderbookEnabledCheckBox = new CheckBox(VIRTUAL_ORDERBOOK_ENABLED_TEXT.getString(),
                this::onVirtualOrderbookEnabledChanged);
        // NOTE: initial setChecked is deferred to after clear/reset buttons are constructed,
        // because the listener dereferences them.
        virtualOrderbookEnabledCheckBox.setHoverTooltipSupplier(VIRTUAL_ORDERBOOK_ENABLED_TOOLTIP::getString);

        defaultPriceLabel = new Label(DEFAULT_PRICE_TEXT.getString());
        defaultPriceLabel.setAlignment(Label.Alignment.RIGHT);

        defaultPriceTextBox = new TextBox();
        defaultPriceTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false,
                (int)Math.log10((double)(Long.MAX_VALUE/getBankManager().getItemFractionScaleFactor())),
                (int)Math.log10(getBankManager().getItemFractionScaleFactor())));

        abundanceLabel = new Label(ABUNDANCE_TEXT.getString());
        abundanceLabel.setAlignment(Label.Alignment.RIGHT);

        abundanceTextBox = new TextBox();
        abundanceTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 6));

        maxOrderLabel = new Label(MAX_ORDER_TEXT.getString());
        maxOrderLabel.setAlignment(Label.Alignment.RIGHT);
        maxOrderLabel.setHoverTooltipSupplier(MAX_ORDER_TOOLTIP::getString);

        maxOrderTextBox = new TextBox();
        maxOrderTextBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 0));
        maxOrderTextBox.setHoverTooltipSupplier(MAX_ORDER_TOOLTIP::getString);

        netFlowLabel = new Label(NET_FLOW_TEXT.getString());
        netFlowLabel.setAlignment(Label.Alignment.RIGHT);
        netFlowLabel.setHoverTooltipSupplier(NET_FLOW_TOOLTIP::getString);

        netFlowValueLabel = new Label("0");
        netFlowValueLabel.setAlignment(Label.Alignment.LEFT);

        fadedNetFlowLabel = new Label(FADED_NET_FLOW_TEXT.getString());
        fadedNetFlowLabel.setAlignment(Label.Alignment.RIGHT);
        fadedNetFlowLabel.setHoverTooltipSupplier(FADED_NET_FLOW_TOOLTIP::getString);

        fadedNetFlowValueLabel = new Label("0");
        fadedNetFlowValueLabel.setAlignment(Label.Alignment.LEFT);

        resetNetFlowButton = new Button(RESET_NET_FLOW_TEXT.getString(), () -> {
            market.resetNetPlayerItemFlow().thenAccept(success -> {
                if (success) refreshServerFields();
                else showStatus(ACTION_FAILED_TEXT, false);
            });
        });

        resetNetFlowButton.setHoverTooltipSupplier(RESET_NET_FLOW_TOOLTIP::getString);

        // Reset button for the virtual orderbook — fires an admin-gated request that
        // clears the bot-generated depth on the master. On success we reload settings
        // so any related fields the server may have adjusted are refreshed.
        resetVirtualOrderbookButton = new Button(RESET_VIRTUAL_ORDERBOOK_TEXT.getString(), () -> {
            market.resetVirtualOrderbook().thenAccept(success -> {
                if (success) refreshServerFields();
                else showStatus(ACTION_FAILED_TEXT, false);
            });
        });
        resetVirtualOrderbookButton.setHoverTooltipSupplier(() ->
                (virtualOrderbookEnabledCheckBox.isChecked() ? RESET_VIRTUAL_ORDERBOOK_TOOLTIP : VIRTUAL_OFF_TOOLTIP).getString());

        // Sticky-clear button — parallel to reset but goes through the distinct
        // ClearVirtualOrderbook FunctionType. Both live server-side in ServerMarket;
        // clear zeros + sets the sticky-clear flag; reset refills + drops it.
        clearVirtualOrderbookButton = new Button(CLEAR_VIRTUAL_ORDERBOOK_TEXT.getString(), () -> {
            market.clearVirtualOrderbook().thenAccept(success -> {
                if (success) refreshServerFields();
                else showStatus(ACTION_FAILED_TEXT, false);
            });
        });
        clearVirtualOrderbookButton.setHoverTooltipSupplier(() ->
                (virtualOrderbookEnabledCheckBox.isChecked() ? CLEAR_VIRTUAL_ORDERBOOK_TOOLTIP : VIRTUAL_OFF_TOOLTIP).getString());

        applyButton = new ApplyButton(APPLY_TEXT.getString(), this::saveSettings);
        applyButton.setHoverTooltipSupplier(() -> readTradingHours() != null ? "" : INVALID_TIME_TOOLTIP.getString());

        // Trading hours row: [label] [open] - [close], followed by the apply-all button.
        tradingHoursLabel = new Label(TRADING_HOURS_TEXT.getString());
        tradingHoursLabel.setAlignment(Label.Alignment.RIGHT);
        tradingOpenTextBox = new TextBox();
        tradingOpenTextBox.setMatchRegex(TIME_TYPING_REGEX);
        tradingOpenTextBox.setOnTextChanged(t -> validateTradingHours());
        tradingHoursDashLabel = new Label("-");
        tradingHoursDashLabel.setAlignment(Label.Alignment.CENTER);
        tradingCloseTextBox = new TextBox();
        tradingCloseTextBox.setMatchRegex(TIME_TYPING_REGEX);
        tradingCloseTextBox.setOnTextChanged(t -> validateTradingHours());
        defaultTimeTextColor = tradingOpenTextBox.getTextColor();

        applyAllHoursButton = new Button(APPLY_ALL_HOURS_TEXT.getString(), this::onApplyAllHoursClicked);
        applyAllHoursButton.setHoverTooltipSupplier(() ->
                (readTradingHours() != null ? APPLY_ALL_HOURS_TOOLTIP : INVALID_TIME_TOOLTIP).getString());

        tradingHoursStatusLabel = new Label("");
        serverTimeLabel = UiTexts.shorten(new Label(""));
        serverTimeLabel.setTextFontScale(0.8f); // the longest line of the panel

        // Now that clear/reset buttons exist, safe to fire the listener via setChecked.
        virtualOrderbookEnabledCheckBox.setChecked(settings.virtualOrderbookEnabled);

        addChild(maintenanceCheckBox);
        addChild(virtualOrderbookEnabledCheckBox);
        addChild(defaultPriceLabel);
        addChild(defaultPriceTextBox);
        addChild(abundanceLabel);
        addChild(abundanceTextBox);
        addChild(maxOrderLabel);
        addChild(maxOrderTextBox);
        addChild(netFlowLabel);
        addChild(netFlowValueLabel);
        addChild(resetNetFlowButton);
        addChild(fadedNetFlowLabel);
        addChild(fadedNetFlowValueLabel);
        addChild(resetVirtualOrderbookButton);
        addChild(clearVirtualOrderbookButton);
        addChild(applyButton);
        addChild(statusLabel);
        addChild(tradingHoursLabel);
        addChild(tradingOpenTextBox);
        addChild(tradingHoursDashLabel);
        addChild(tradingCloseTextBox);
        addChild(applyAllHoursButton);
        addChild(tradingHoursStatusLabel);
        addChild(serverTimeLabel);

        // 10 base rows + trading hours, apply-all, status and server-time rows;
        // +2 padding for the inner top/bottom margin of the trading-hours frame.
        setHeight(14 * elementHeight + 17 * padding);
        setTradingHoursText(settings.tradingOpenMinute, settings.tradingCloseMinute);
        loadSettings();
        netFlowRefreshTimer.start(NET_FLOW_REFRESH_INTERVAL_MS);
    }

    /**
     * Drives the live Net Flow refresh. {@code netPlayerItemFlow} is server-side state
     * (ServerMarket) that is shipped inside {@link MarketSettings}; there is no server push
     * for it, so the client has to re-request it. We reuse the existing
     * {@code ClientMarket.getSettings()} request rather than adding a dedicated one, and
     * throttle it to roughly once per second via {@link #netFlowRefreshTimer}.
     * <p>
     * Only {@code netFlowValueLabel} is updated — deliberately <b>not</b> {@link #setSettings}.
     * That method also calls {@code setText} on the price/abundance text boxes and
     * {@code setChecked} on the checkboxes, so running it on a timer would clobber whatever
     * the admin is currently typing or toggling before they press Apply.
     * <p>
     * The framework only calls {@code render()} while the element is visible, so this stops
     * polling automatically when the panel is hidden or the screen is closed.
     */
    @Override
    protected void render() {
        // T-219: orange Apply while the form has unsaved changes (checked every frame, before the timer return).
        boolean unsaved = isUnsaved();
        applyButton.setUnsaved(unsaved);
        if (unsaved && statusLabel.getText().equals(SAVED_TEXT.getString())) statusLabel.setText("");

        // Outline grouping the trading-hours controls (incl. "Apply to all", which only
        // copies the trading hours). Drawn before the timer early-return so it shows every frame.
        if (tradingHoursFrameHeight > 0)
            drawFrame(padding, tradingHoursFrameY, getWidth() - 2 * padding, tradingHoursFrameHeight, TRADING_HOURS_FRAME_COLOR, 1);

        // The same once-per-second tick also refreshes the server-time row. Each request has
        // its own in-flight guard so a slow one never stacks and never blocks the other.
        if (!netFlowRefreshTimer.check())
            return;
        if (!netFlowRequestInFlight) {
            netFlowRequestInFlight = true;
            // whenComplete (not thenAccept) so an exceptionally completed future still clears
            // the in-flight flag — otherwise one failed request would stop the refresh forever.
            market.getSettings().whenComplete((result, error) -> updateNetFlowLabel(error == null ? result : null));
        }
        if (!serverTimeRequestInFlight) {
            serverTimeRequestInFlight = true;
            BACKEND_INSTANCES.NETWORKING.SERVER_TIME_REQUEST.sendRequestToServer(System.currentTimeMillis())
                    .whenComplete((result, error) -> updateServerTimeLabel(error == null ? result : null));
        }
    }

    /**
     * Writes the master's real and in-game clock plus the active clock source into the
     * server-time row.
     *
     * @param data the server-time response; may be {@code null} if the request failed
     */
    private void updateServerTimeLabel(ServerTimeRequest.OutputData data) {
        serverTimeRequestInFlight = false;
        if (data == null)
            return;
        String source = (data.useRealTime() ? CLOCK_SOURCE_SERVER : CLOCK_SOURCE_INGAME).getString();
        serverTimeLabel.setText(Component.translatable(SERVER_TIME_KEY,
                MarketSettings.formatMinute(data.realMinuteOfDay()),
                MarketSettings.formatMinute(data.gameMinuteOfDay()),
                source).getString());
    }

    /**
     * Writes the freshly fetched net player item flow into the value label and keeps the
     * locally cached {@link #settings} in sync, so a later Apply does not push a stale value
     * back to the server. Touches nothing else on the form — see {@link #render()}.
     *
     * @param marketSettings the settings snapshot returned by the server; may be {@code null}
     *                       if the request failed
     */
    private void updateNetFlowLabel(MarketSettings marketSettings) {
        netFlowRequestInFlight = false;
        if (marketSettings == null)
            return;
        settings.netPlayerItemFlow = marketSettings.netPlayerItemFlow;
        settings.fadedNetPlayerItemFlow = marketSettings.fadedNetPlayerItemFlow;
        setNetFlowTexts();
        // SM-551: maintenance changed elsewhere (e.g. "all markets") must not be sent back by the next Save
        if (!maintenanceRequestInFlight && settings.maintenance != marketSettings.maintenance) {
            settings.maintenance = marketSettings.maintenance;
            showMaintenance(settings.maintenance);
        }
    }

    /** SM-551: like its twins on the management and index screens, this box does not wait for Save. */
    private void onMaintenanceChanged(Boolean on) {
        if (loading) return;
        maintenanceRequestInFlight = true;
        settings.maintenance = on; // at once: a Save sent before the answer must not send the old state
        market.setMaintenanceAsync(on).whenComplete((success, error) -> Minecraft.getInstance().execute(() -> {
            maintenanceRequestInFlight = false;
            if (error == null && Boolean.TRUE.equals(success)) {
                showStatus(SAVED_TEXT, true);
            } else {
                settings.maintenance = !on;
                showMaintenance(!on);
                showStatus(ACTION_FAILED_TEXT, false);
            }
        }));
    }

    /** Sets the maintenance box to the server's state without sending anything. */
    private void showMaintenance(boolean maintenance) {
        loading = true;
        maintenanceCheckBox.setChecked(maintenance);
        loading = false;
    }

    private void showStatus(Component text, boolean ok) {
        statusLabel.setText(text.getString());
        statusLabel.setTextColor(ok ? GuiColors.SUCCESS_TEXT : GuiColors.ERROR_TEXT);
    }

    /** Shows the real and the faded net flow (#89) of {@link #settings} in real units. */
    private void setNetFlowTexts() {
        netFlowValueLabel.setText(String.valueOf(getBankManager().convertToRealAmount(settings.netPlayerItemFlow)));
        fadedNetFlowValueLabel.setText(String.valueOf(getBankManager().convertToRealAmount(settings.fadedNetPlayerItemFlow)));
    }

    @Override
    protected void layoutChanged() {
        int width = getWidth() - 2 * padding;
        // SM-550: the label column grows with translated labels, at most to half
        int labelWidth = width / 3;
        for (Label l : List.of(defaultPriceLabel, abundanceLabel, maxOrderLabel, netFlowLabel, fadedNetFlowLabel, tradingHoursLabel))
            labelWidth = Math.max(labelWidth, Math.min(width / 2, l.getTextWidth(l.getText()) + 2 * l.getPadding() + padding));
        int fieldWidth = width - labelWidth - spacing;

        maintenanceCheckBox.setBounds(padding, padding, width, elementHeight);

        virtualOrderbookEnabledCheckBox.setBounds(padding, maintenanceCheckBox.getBottom() + padding, width, elementHeight);

        defaultPriceLabel.setBounds(padding, virtualOrderbookEnabledCheckBox.getBottom() + padding, labelWidth, elementHeight);
        defaultPriceTextBox.setBounds(defaultPriceLabel.getRight() + spacing, defaultPriceLabel.getTop(), fieldWidth, elementHeight);

        abundanceLabel.setBounds(padding, defaultPriceLabel.getBottom() + padding, labelWidth, elementHeight);
        abundanceTextBox.setBounds(abundanceLabel.getRight() + spacing, abundanceLabel.getTop(), fieldWidth, elementHeight);

        maxOrderLabel.setBounds(padding, abundanceLabel.getBottom() + padding, labelWidth, elementHeight);
        maxOrderTextBox.setBounds(maxOrderLabel.getRight() + spacing, maxOrderLabel.getTop(), fieldWidth, elementHeight);

        // Net flow row: label | value label | reset button
        int resetButtonWidth = Math.max(40, resetNetFlowButton.getTextWidth(resetNetFlowButton.getText()) + 8);
        int valueWidth = fieldWidth - resetButtonWidth - spacing;
        netFlowLabel.setBounds(padding, maxOrderLabel.getBottom() + padding, labelWidth, elementHeight);
        netFlowValueLabel.setBounds(netFlowLabel.getRight() + spacing, netFlowLabel.getTop(), valueWidth, elementHeight);
        resetNetFlowButton.setBounds(netFlowValueLabel.getRight() + spacing, netFlowLabel.getTop(), resetButtonWidth, elementHeight);
        fadedNetFlowLabel.setBounds(padding, netFlowLabel.getBottom() + padding, labelWidth, elementHeight);
        fadedNetFlowValueLabel.setBounds(fadedNetFlowLabel.getRight() + spacing, fadedNetFlowLabel.getTop(), fieldWidth, elementHeight);

        // Virtual-orderbook control group: the enable checkbox and the Clear/Reset
        // buttons sit together as a visually cohesive block so the "these buttons act
        // on the same subsystem the checkbox toggles" relationship reads at a glance.
        // Task 3 also gates Clear/Reset enabled state on the checkbox value.
        virtualOrderbookEnabledCheckBox.setBounds(padding, fadedNetFlowLabel.getBottom() + padding, width, elementHeight);

        // Clear and Reset side by side directly beneath the checkbox, split by the width their texts need.
        clearVirtualOrderbookButton.setTextFontScale(1f);
        resetVirtualOrderbookButton.setTextFontScale(1f);
        int clearText = clearVirtualOrderbookButton.getTextWidth(clearVirtualOrderbookButton.getText());
        int resetText = resetVirtualOrderbookButton.getTextWidth(resetVirtualOrderbookButton.getText());
        // both texts in full: a smaller font when the row is a few pixels short
        float textScale = Math.min(1f, (width - spacing - 6f) / Math.max(1, clearText + resetText));
        clearVirtualOrderbookButton.setTextFontScale(textScale);
        resetVirtualOrderbookButton.setTextFontScale(textScale);
        int clearResetLeftW = (width - spacing) * clearText / Math.max(1, clearText + resetText);
        int clearResetRightW = width - clearResetLeftW - spacing;
        clearVirtualOrderbookButton.setBounds(padding, virtualOrderbookEnabledCheckBox.getBottom() + padding, clearResetLeftW, elementHeight);
        resetVirtualOrderbookButton.setBounds(clearVirtualOrderbookButton.getRight() + spacing, clearVirtualOrderbookButton.getTop(), clearResetRightW, elementHeight);

        // Trading-hours group, enclosed by an outline (drawn in render()) and inset by one
        // padding on every side. The label column ends at the same x as the rows above so the
        // fields stay aligned; only the right edge is pulled in.
        tradingHoursFrameY = resetVirtualOrderbookButton.getBottom() + padding;
        int innerX = 2 * padding;
        int innerWidth = Math.max(0, width - 2 * padding);
        int innerLabelWidth = Math.max(0, labelWidth - padding);
        int innerFieldWidth = Math.max(0, fieldWidth - padding);

        // Trading hours row: label | open | "-" | close (the two boxes share the field width).
        int dashWidth = 8;
        int timeBoxWidth = Math.max(0, (innerFieldWidth - dashWidth - 2 * spacing) / 2);
        tradingHoursLabel.setBounds(innerX, tradingHoursFrameY + padding, innerLabelWidth, elementHeight);
        tradingOpenTextBox.setBounds(tradingHoursLabel.getRight() + spacing, tradingHoursLabel.getTop(), timeBoxWidth, elementHeight);
        tradingHoursDashLabel.setBounds(tradingOpenTextBox.getRight() + spacing, tradingHoursLabel.getTop(), dashWidth, elementHeight);
        tradingCloseTextBox.setBounds(tradingHoursDashLabel.getRight() + spacing, tradingHoursLabel.getTop(),
                Math.max(0, innerFieldWidth - timeBoxWidth - dashWidth - 2 * spacing), elementHeight);
        // "Apply to all" belongs to the trading hours (it only copies the window), so it lives inside the frame.
        applyAllHoursButton.setBounds(innerX, tradingHoursLabel.getBottom() + padding, innerWidth, elementHeight);
        tradingHoursStatusLabel.setBounds(innerX, applyAllHoursButton.getBottom() + padding, innerWidth, elementHeight);
        serverTimeLabel.setBounds(innerX, tradingHoursStatusLabel.getBottom() + padding, innerWidth, elementHeight);
        tradingHoursFrameHeight = serverTimeLabel.getBottom() + padding - tradingHoursFrameY;

        // General Apply (all settings of this market) sits below the trading-hours frame.
        int saveWidth = width / 3; // SM-550: status line left of Save
        statusLabel.setBounds(padding, tradingHoursFrameY + tradingHoursFrameHeight + padding, width - saveWidth - spacing, elementHeight);
        applyButton.setBounds(padding + width - saveWidth, statusLabel.getTop(), saveWidth, elementHeight);
    }

    /**
     * Reads and validates the trading window from the two boxes
     * (see {@link MarketSettings#parseMinute} / {@link MarketSettings#validateTradingWindow}).
     *
     * @return normalized {@code {open, close}} in minutes, or {@code null} if the input is invalid
     */
    private int[] readTradingHours() {
        return MarketSettings.validateTradingWindow(
                MarketSettings.parseMinute(tradingOpenTextBox.getText()),
                MarketSettings.parseMinute(tradingCloseTextBox.getText()));
    }

    /**
     * Re-validates the time boxes: colors them red, shows {@code invalid_time} and disables
     * Apply / Apply-to-all while invalid.
     *
     * @return true if the window is valid
     */
    private boolean validateTradingHours() {
        boolean valid = readTradingHours() != null;
        int color = valid ? defaultTimeTextColor : GuiColors.ERROR_TEXT;
        tradingOpenTextBox.setTextColor(color);
        tradingCloseTextBox.setTextColor(color);
        applyButton.setInteractive(valid);
        applyAllHoursButton.setInteractive(valid);
        tradingHoursStatusLabel.setTextColor(valid ? GuiColors.SUCCESS_TEXT : GuiColors.ERROR_TEXT);
        tradingHoursStatusLabel.setText(valid ? "" : INVALID_TIME_TEXT.getString());
        return valid;
    }

    /** Fills both time boxes (programmatic, so validation is run explicitly). */
    private void setTradingHoursText(int openMinute, int closeMinute) {
        tradingOpenTextBox.setText(MarketSettings.formatMinute(openMinute));
        tradingCloseTextBox.setText(MarketSettings.formatMinute(closeMinute));
        validateTradingHours();
    }

    /**
     * SM-550: asks in a {@link QuestionScreen}; on confirm the current window is copied to every
     * available market. Either way the user returns to the hosting screen.
     */
    private void onApplyAllHoursClicked() {
        int[] hours = readTradingHours();
        if (hours == null)
            return;
        Screen parent = net.kroia.modutilities.gui.client.ClientCompat.screen();
        String openText = MarketSettings.formatMinute(hours[0]);
        String closeText = MarketSettings.formatMinute(hours[1]);
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new QuestionScreen(parent,
                APPLY_ALL_HOURS_CONFIRM_TITLE.getString(),
                Component.translatable(APPLY_ALL_HOURS_CONFIRM_MESSAGE_KEY, openText, closeText).getString(),
                APPLY_ALL_HOURS_TEXT.getString(), () -> applyTradingHoursToAllMarkets(hours[0], hours[1])));
    }

    /**
     * Sends {@code setTradingHoursAsync} to every available market (only the window is copied)
     * and shows "Trading hours HH:MM-HH:MM (succeeded/total)" in the status row once all
     * requests have completed.
     */
    private void applyTradingHoursToAllMarkets(int openMinute, int closeMinute) {
        List<ItemID> markets = getAvailableMarkets();
        int total = markets.size();
        AtomicInteger completed = new AtomicInteger();
        AtomicInteger succeeded = new AtomicInteger();
        Runnable onOneDone = () -> {
            if (completed.incrementAndGet() < total)
                return;
            Minecraft.getInstance().execute(() -> {
                // Keep the local copy in sync so a later Apply does not revert the window.
                settings.tradingOpenMinute = openMinute;
                settings.tradingCloseMinute = closeMinute;
                // T-219: this market got the window too, so it no longer counts as unsaved.
                if (savedFormState != null && succeeded.get() == total)
                    savedFormState.set(savedFormState.size() - 1, Arrays.toString(new int[]{openMinute, closeMinute}));
                tradingHoursStatusLabel.setTextColor(succeeded.get() == total ? GuiColors.SUCCESS_TEXT : GuiColors.ERROR_TEXT);
                tradingHoursStatusLabel.setText(Component.translatable(APPLY_ALL_HOURS_DONE_KEY,
                        MarketSettings.formatMinute(openMinute), MarketSettings.formatMinute(closeMinute),
                        succeeded.get(), total).getString());
            });
        };
        for (ItemID marketID : markets) {
            ClientMarket m = getMarket(marketID);
            if (m == null) {
                onOneDone.run();
                continue;
            }
            m.setTradingHoursAsync(openMinute, closeMinute).whenComplete((success, error) -> {
                if (error == null && Boolean.TRUE.equals(success))
                    succeeded.incrementAndGet();
                onOneDone.run();
            });
        }
    }

    /**
     * Fires when the "Enable Virtual Orderbook" checkbox toggles. Grays out the Clear
     * and Reset buttons when unchecked — the server-side ops are no-ops for a disabled
     * VO (see ServerMarket.clearVirtualOrderbook/resetVirtualOrderbook), so preventing
     * the click is defense-in-depth.
     */
    private void onVirtualOrderbookEnabledChanged(Boolean enabled) {
        updateVirtualOrderbookButtonEnabled(Boolean.TRUE.equals(enabled));
    }

    private void updateVirtualOrderbookButtonEnabled(boolean enabled) {
        clearVirtualOrderbookButton.setInteractive(enabled);
        resetVirtualOrderbookButton.setInteractive(enabled);
    }

    /**
     * SM-550: after a button that acts at once, take over only what it changed on the server; the unsaved form
     * fields stay.
     */
    private void refreshServerFields()
    {
        market.getSettings().thenAccept(result -> {
            if (result == null) return;
            settings.virtualOrderbookCleared = result.virtualOrderbookCleared; // a later Save must not revert it
            updateNetFlowLabel(result);
        });
    }

    public void loadSettings()
    {
        market.getSettings().thenAccept(this::setSettings);
    }

    /** @return true while the form differs from the last loaded/saved values (SM-550) */
    public boolean isUnsaved()
    {
        return savedFormState != null && !savedFormState.equals(formState());
    }

    /** @return why the form cannot be saved (hover text for a disabled Save), or null if it can */
    public String saveProblem()
    {
        return readTradingHours() != null ? null : INVALID_TIME_TOOLTIP.getString();
    }

    public void saveSettings()
    {
        saveSettings(() -> {});
    }

    /**
     * @param onSaved run after the server confirmed the save; a refused or unanswered save only shows its message
     */
    public void saveSettings(Runnable onSaved)
    {
        // Block saving while the trading window is invalid (Apply is also disabled then).
        if (!validateTradingHours())
            return;
        applyTradingHoursToSettings();
        settings.maintenance = maintenanceCheckBox.isChecked();
        settings.virtualOrderbookEnabled = virtualOrderbookEnabledCheckBox.isChecked();
        settings.defaultPrice = getBankManager().convertToRawAmount(defaultPriceTextBox.getDouble());
        float abundance = parseAbundance(abundanceTextBox.getText());
        if (abundance > 0)
            settings.naturalAbundance = abundance;
        settings.maxOrderVolume = parseMaxOrder(maxOrderTextBox.getText(), settings.maxOrderVolume);
        List<Object> sentState = formState();
        statusLabel.setText("");
        market.setSettings(settings).whenComplete((success, error) -> Minecraft.getInstance().execute(() -> {
            if (error == null && Boolean.TRUE.equals(success)) {
                savedFormState = sentState; // T-219: Apply button back to normal
                showStatus(SAVED_TEXT, true);
                onSaved.run();
            } else {
                showStatus(SAVE_FAILED_TEXT, false);
            }
        }));
    }

    /**
     * T-219: everything Apply would send, as shown in the form: the order book checkbox, the raw texts of
     * the price / abundance / max-order boxes and the normalized trading window (always LAST, see
     * {@link #applyTradingHoursToAllMarkets}). Compared against {@link #savedFormState}.
     *
     * @return a mutable fixed-size list of the current form values
     */
    private List<Object> formState() {
        return Arrays.asList(virtualOrderbookEnabledCheckBox.isChecked(),
                defaultPriceTextBox.getText(), abundanceTextBox.getText(), maxOrderTextBox.getText(),
                Arrays.toString(readTradingHours()));
    }

    public void setSettings(MarketSettings marketSettings)
    {
        if (marketSettings == null) return; // SM-533: refused, or the market was removed meanwhile
        loading = true;
        settings.maintenance = marketSettings.maintenance;
        settings.defaultPrice = marketSettings.defaultPrice;
        settings.naturalAbundance = marketSettings.naturalAbundance;
        settings.netPlayerItemFlow = marketSettings.netPlayerItemFlow;
        settings.fadedNetPlayerItemFlow = marketSettings.fadedNetPlayerItemFlow;
        settings.virtualOrderbookEnabled = marketSettings.virtualOrderbookEnabled;
        // Round-trip fields that this widget does not surface as controls but must
        // preserve when Apply writes settings back to the server. Otherwise the
        // client would blindly overwrite server-side state with widget defaults.
        settings.virtualOrderbookCleared = marketSettings.virtualOrderbookCleared;
        settings.ignorePluginAutosubscribe = marketSettings.ignorePluginAutosubscribe;
        settings.tradingOpenMinute = marketSettings.tradingOpenMinute;
        settings.tradingCloseMinute = marketSettings.tradingCloseMinute;
        settings.maxOrderVolume = marketSettings.maxOrderVolume;
        maintenanceCheckBox.setChecked(settings.maintenance);
        virtualOrderbookEnabledCheckBox.setChecked(settings.virtualOrderbookEnabled);
        // Sync the Clear/Reset button enabled state with the freshly-loaded checkbox
        // value. Without this, the buttons would remain in their construction-time state
        // (enabled) until the user toggles the checkbox for the first time.
        updateVirtualOrderbookButtonEnabled(settings.virtualOrderbookEnabled);
        defaultPriceTextBox.setText(getBankManager().convertToRealAmount(settings.defaultPrice), getBankManager().getItemFractionDigitsCount());
        abundanceTextBox.setText(formatAbundance(settings.naturalAbundance));
        maxOrderTextBox.setText(Long.toString(settings.maxOrderVolume));
        setNetFlowTexts();
        setTradingHoursText(settings.tradingOpenMinute, settings.tradingCloseMinute);
        savedFormState = formState(); // T-219: the server state is the new baseline
        loading = false;
    }

    public MarketSettings getMarketSettings() {
        applyTradingHoursToSettings();
        settings.maintenance = maintenanceCheckBox.isChecked();
        settings.virtualOrderbookEnabled = virtualOrderbookEnabledCheckBox.isChecked();
        settings.defaultPrice = getBankManager().convertToRawAmount(defaultPriceTextBox.getDouble());
        float abundance = parseAbundance(abundanceTextBox.getText());
        if (abundance > 0)
            settings.naturalAbundance = abundance;
        settings.maxOrderVolume = parseMaxOrder(maxOrderTextBox.getText(), settings.maxOrderVolume);
        return settings;
    }

    /** Copies the window from the boxes into {@link #settings} if valid; otherwise keeps the old one. */
    private void applyTradingHoursToSettings() {
        int[] hours = readTradingHours();
        if (hours == null)
            return;
        settings.tradingOpenMinute = hours[0];
        settings.tradingCloseMinute = hours[1];
    }

    private static String formatAbundance(float value) {
        String s = String.format(Locale.ROOT, "%.4f", value);
        s = s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
        return s;
    }

    /**
     * @param text     the max-order text box content
     * @param fallback value kept when the text is not a number
     * @return the parsed max order volume (0 = unlimited)
     */
    private static long parseMaxOrder(String text, long fallback) {
        try {
            return Math.max(0, Long.parseLong(text.trim()));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static float parseAbundance(String text) {
        try {
            return Float.parseFloat(text);
        } catch (NumberFormatException e) {
            return -1f;
        }
    }
}
