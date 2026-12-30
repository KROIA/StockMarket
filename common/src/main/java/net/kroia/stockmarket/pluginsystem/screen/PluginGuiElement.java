package net.kroia.stockmarket.pluginsystem.screen;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.networking.client_server.streaming.StreamSystem;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.networking.stream.PluginRuntimeDataStream;
import net.kroia.stockmarket.pluginsystem.plugin.core.PluginSyncData;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.screen.widgets.OrderbookVolumeHistogram;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.banksystem.util.ItemID;
import net.minecraft.network.chat.Component;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.kroia.modutilities.gui.ScreenNotice;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Base GUI element for plugin-specific UI.
 * Plugin developers extend this to provide custom settings UI and/or
 * live runtime data visualization.
 *
 * <p>Type parameters correspond to the server-side {@code ServerPlugin<TSettings, TRuntimeData>}.</p>
 *
 * <p>The framework calls {@link #setPluginSyncData(PluginSyncData)} internally
 * to pass the plugin's metadata and subscribed markets. Subclasses override
 * {@link #onPluginSyncDataReceived(PluginSyncData, Object)} to react to this data.</p>
 *
 * <p>Runtime data streaming is managed via {@link #startDataStream()} and
 * {@link #stopDataStream()}. Override {@link #onRuntimeDataReceived} to
 * process incoming data.</p>
 *
 * @param <TSettings>    the custom settings type (use Void if no settings)
 * @param <TRuntimeData> the runtime data type (use Void if no runtime data)
 */
public class PluginGuiElement<TSettings, TRuntimeData> extends StockMarketGuiElement {

    /** Shared texts of the "Apply to all markets" flow, used by every plugin GUI. */
    protected static class ApplyAllTexts {
        private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".plugin_gui.";
        /** Label of the "Apply to all" button (also used as the confirm button label). */
        public static final Component APPLY_ALL = Component.translatable(PREFIX + "apply_all");
        public static final Component APPLY_ALL_TOOLTIP = Component.translatable(PREFIX + "apply_all.tooltip");
        public static final Component CONFIRM_TITLE = Component.translatable(PREFIX + "apply_all_confirm_title");
        /** Label and tooltip of the "Defaults" button (see {@link #createDefaultsButton()}). */
        public static final Component DEFAULTS = Component.translatable(PREFIX + "defaults");
        public static final Component DEFAULTS_TOOLTIP = Component.translatable(PREFIX + "defaults.tooltip");
    }

    private UUID runtimeStreamID = null;
    private PluginSyncData pluginSyncData = null;
    private @Nullable ItemID activeMarketID = null;
    /** SM-550: the form as last shown or saved ({@link #markFormSaved()}), and the market it belongs to. */
    private byte @Nullable [] savedForm = null;
    private @Nullable ItemID savedFormMarket = null;

    /**
     * Returns whether this plugin GUI element needs a dedicated full screen
     * instead of being embedded inline in the plugin entry widget.
     * <p>
     * Override and return {@code true} for complex plugins that need more space
     * (e.g. charts, visualizations). Default is {@code false} (inline mode).
     *
     * @return true to use a dedicated PluginDetailScreen, false to embed inline
     */
    public boolean needsCustomScreen() {
        return false;
    }

    /**
     * Returns the StreamCodec for this plugin's custom settings type.
     * Must match the server-side plugin's codec.
     * Return null if this plugin has no custom settings.
     */
    protected @Nullable StreamCodec<ByteBuf, TSettings> customSettingsCodec() {
        return null;
    }

    /**
     * Returns the StreamCodec for this plugin's runtime data type.
     * Must match the server-side plugin's codec.
     * Return null if this plugin does not stream runtime data.
     */
    protected @Nullable StreamCodec<ByteBuf, TRuntimeData> runtimeDataCodec() {
        return null;
    }

    /**
     * Called internally by the framework to provide plugin sync data.
     * Stores the data, decodes custom settings, and forwards to
     * {@link #onPluginSyncDataReceived(PluginSyncData, Map)}.
     * Do not override — override {@link #onPluginSyncDataReceived} instead.
     *
     * @param data the plugin sync data containing subscribed markets and metadata
     */
    public final void setPluginSyncData(PluginSyncData data) {
        this.pluginSyncData = data;
        Map<ItemID, TSettings> settingsMap = decodeAllSettings(data.getCustomSettings());
        onPluginSyncDataReceived(data, settingsMap);
        markFormSaved();
    }

    /**
     * Called when the plugin's sync data is received from the server.
     * Override to initialize the element with market data, subscriptions, etc.
     *
     * @param data              the plugin sync data containing subscribed markets and metadata
     * @param customSettingsMap the decoded per-market custom settings map, or null if not available
     */
    protected void onPluginSyncDataReceived(PluginSyncData data, @Nullable Map<ItemID, TSettings> customSettingsMap) {
        // Default: no-op. Subclasses override.
    }

    /** Returns the stored plugin sync data, or null if not yet received. */
    public PluginSyncData getPluginSyncData() {
        return pluginSyncData;
    }

    /** Returns the plugin instance UUID, or null if sync data not yet received. */
    public UUID getPluginInstanceID() {
        return pluginSyncData != null ? pluginSyncData.getInstanceID() : null;
    }

    /**
     * Sets the active market for settings editing.
     * Called by the management screen when a market button is clicked.
     */
    public final void setActiveMarket(@Nullable ItemID marketID) {
        this.activeMarketID = marketID;
        onActiveMarketChanged(marketID);
        markFormSaved();
    }

    /**
     * Returns the currently active market for settings editing.
     */
    public @Nullable ItemID getActiveMarket() {
        return activeMarketID;
    }

    /**
     * Called when the active market for settings editing changes.
     * Override to update the settings UI for the newly selected market.
     */
    protected void onActiveMarketChanged(@Nullable ItemID marketID) {
        // Default: no-op. Subclasses override to update settings display.
    }

    /**
     * Starts the runtime data stream from the server for this plugin.
     * Uses the plugin instance ID from the stored sync data.
     * Call when the GUI element becomes visible and needs live data.
     */
    public void startDataStream() {
        UUID instanceID = getPluginInstanceID();
        if (instanceID == null || runtimeStreamID != null) return;

        runtimeStreamID = StreamSystem.startServerToClientStream(
                BACKEND_INSTANCES.NETWORKING.PLUGIN_RUNTIME_DATA_STREAM,
                instanceID,
                this::handleRuntimeDataInternal,
                () -> {
                    runtimeStreamID = null;
                }
        );
    }

    /**
     * Internal handler that decodes the raw runtime data payload and forwards
     * the typed result to {@link #onRuntimeDataReceived(Object)}.
     */
    private void handleRuntimeDataInternal(PluginRuntimeDataStream.RuntimeData data) {
        StreamCodec<ByteBuf, TRuntimeData> codec = runtimeDataCodec();
        if (codec == null) return;
        ByteBuf buf = Unpooled.wrappedBuffer(data.payload);
        try {
            TRuntimeData decoded = codec.decode(buf);
            onRuntimeDataReceived(decoded);
        } finally {
            buf.release();
        }
    }

    /**
     * Stops the runtime data stream.
     * Call when the GUI element is hidden or the screen is closed.
     */
    public void stopDataStream() {
        if (runtimeStreamID != null) {
            StreamSystem.stopStream(runtimeStreamID);
            runtimeStreamID = null;
        }
    }

    /**
     * Called when runtime data is received from the server.
     * Override to process plugin-specific runtime data.
     *
     * @param data the decoded runtime data
     */
    protected void onRuntimeDataReceived(TRuntimeData data) {
        // Default: no-op. Subclasses override to process data.
    }

    /**
     * Sends custom settings to the server for this plugin.
     * Subclasses call this when the user changes plugin-specific settings.
     * The response is delivered via {@link #onCustomSettingsResponse}.
     *
     * @param settings the typed custom settings to send
     */
    protected final void sendCustomSettings(ItemID marketID, TSettings settings) {
        sendForm(marketID, settings);
    }

    /** As {@link #sendCustomSettings}; completes on the client thread with true once the server confirmed. */
    private CompletableFuture<Boolean> sendForm(ItemID marketID, TSettings settings) {
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        StreamCodec<ByteBuf, TSettings> codec = customSettingsCodec();
        UUID id = getPluginInstanceID();
        if (codec == null || id == null || settings == null || marketID == null) {
            StockMarketMod.LOGGER.warn("[PluginGuiElement] sendCustomSettings aborted: codec={}, id={}, market={}, settings={}",
                    codec != null ? "ok" : "null", id != null ? id : "null", marketID != null ? marketID : "null", settings != null ? "ok" : "null");
            done.complete(false);
            return done;
        }
        byte[] formAtSend = encodeForm(); // edits made while the request runs stay unsaved
        ByteBuf buf = Unpooled.buffer();
        try {
            codec.encode(buf, settings);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            getPluginManager().requestUpdateCustomSettings(id, marketID, bytes).whenComplete((response, error) -> {
                if (error == null && response != null && response.success() && response.confirmedPayload() != null) {
                    TSettings confirmed = decodeSettings(response.confirmedPayload());
                    onCustomSettingsResponse(true, response.marketID(), confirmed);
                    Minecraft.getInstance().execute(() -> {
                        if (marketID.equals(formMarket())) {
                            savedForm = formAtSend;
                            savedFormMarket = marketID;
                        }
                        done.complete(true);
                    });
                } else {
                    StockMarketMod.LOGGER.warn("[PluginGuiElement] Custom settings update failed for plugin {} market {}", id, marketID);
                    Minecraft.getInstance().execute(() -> {
                        ScreenNotice.show(Component.translatable("gui." + StockMarketMod.MOD_ID + ".plugin_gui.save_failed")); // SM-550
                        done.complete(false);
                    });
                    onCustomSettingsResponse(false, marketID, null);
                }
            });
        } finally {
            buf.release();
        }
        return done;
    }

    // ── Unsaved changes (SM-550) ─────────────────────────────────────────

    /**
     * The values the form holds now, or null if this element has no form with a Save button. Override it to get
     * the "Save / Discard" question before edits are dropped; {@link #showSettings} must show such a value again.
     */
    protected @Nullable TSettings readForm() {
        return null;
    }

    /** The market the form edits: the active market, or the one a custom screen has selected itself. */
    protected @Nullable ItemID formMarket() {
        return activeMarketID;
    }

    /** Takes what the form shows now as saved. Call after filling it with the server's values. */
    protected final void markFormSaved() {
        savedForm = encodeForm();
        savedFormMarket = formMarket();
    }

    private byte @Nullable [] encodeForm() {
        StreamCodec<ByteBuf, TSettings> codec = customSettingsCodec();
        TSettings form = codec == null ? null : readForm();
        if (form == null) return null;
        ByteBuf buf = Unpooled.buffer();
        try {
            codec.encode(buf, form);
            byte[] bytes = new byte[buf.readableBytes()];
            buf.readBytes(bytes);
            return bytes;
        } finally {
            buf.release();
        }
    }

    /** @return true if the form differs from what was last shown from the server or saved */
    public boolean hasUnsavedChanges() {
        return formChanged();
    }

    /** The {@link #readForm()} part of {@link #hasUnsavedChanges()}. */
    protected final boolean formChanged() {
        ItemID market = formMarket();
        return market != null && savedForm != null && market.equals(savedFormMarket)
                && !Arrays.equals(savedForm, encodeForm());
    }

    /** Changes the shown values as typing would, without saving (GUI tests). */
    public final void editForm(java.util.function.UnaryOperator<TSettings> change) {
        showSettings(change.apply(readForm()));
    }

    /** Puts the last saved values back into the form. */
    public void discardChanges() {
        discardForm();
    }

    private void discardForm() {
        if (formChanged()) showSettings(decodeSettings(savedForm));
    }

    /** Saves the form; completes on the client thread with true once the server confirmed. */
    public CompletableFuture<Boolean> saveChanges() {
        return saveForm();
    }

    private CompletableFuture<Boolean> saveForm() {
        if (!formChanged()) return CompletableFuture.completedFuture(true);
        return sendForm(formMarket(), readForm());
    }

    /** Shows the unsaved edits of {@code old}, an element of the same plugin that is being replaced, again. */
    public void takeEditsFrom(PluginGuiElement<TSettings, TRuntimeData> old) {
        if (old.formChanged() && old.formMarket().equals(formMarket()))
            showSettings(old.readForm());
    }

    /**
     * Runs {@code then}, which would drop the edits of these forms. With unsaved edits it asks first: "Save"
     * continues only once the server confirmed every save, "Discard" puts the saved values back and continues,
     * Esc stays on {@code screen}.
     */
    public static void guardUnsaved(Screen screen, List<? extends PluginGuiElement<?, ?>> forms, Runnable then) {
        List<? extends PluginGuiElement<?, ?>> dirty =
                forms.stream().filter(PluginGuiElement::hasUnsavedChanges).toList();
        if (dirty.isEmpty()) {
            then.run();
            return;
        }
        ask(screen, () -> dirty.forEach(PluginGuiElement::discardChanges),
                () -> dirty.stream().map(PluginGuiElement::saveChanges).toList(), then);
    }

    /**
     * {@link #guardUnsaved} for the {@link #readForm()} values only, for a step that replaces just them (another
     * market): edits in other parts of the element are neither discarded nor saved.
     */
    protected final void guardForm(Screen screen, Runnable then) {
        if (!formChanged()) {
            then.run();
            return;
        }
        ask(screen, this::discardForm, () -> List.of(saveForm()), then);
    }

    private static void ask(Screen screen, Runnable discard,
                            Supplier<List<CompletableFuture<Boolean>>> save, Runnable then) {
        ClientCompat.setScreen(QuestionScreen.unsavedChanges(screen,
                () -> {
                    discard.run();
                    then.run();
                },
                () -> {
                    List<CompletableFuture<Boolean>> saves = save.get();
                    CompletableFuture.allOf(saves.toArray(CompletableFuture[]::new)).thenRun(() -> {
                        if (saves.stream().allMatch(CompletableFuture::join) && ClientCompat.screen() == screen)
                            then.run();
                    });
                }));
    }

    /**
     * Sends the given custom settings to every market currently subscribed to this plugin.
     * Each market is updated through {@link #sendCustomSettings(ItemID, Object)}, so every
     * confirmation arrives individually via {@link #onCustomSettingsResponse}.
     *
     * @param settings the settings to apply to all subscribed markets
     */
    protected final void sendCustomSettingsToAllMarkets(TSettings settings) {
        if (pluginSyncData == null) return;
        for (ItemID marketID : List.copyOf(pluginSyncData.getSubscribedMarkets())) {
            sendCustomSettings(marketID, settings);
        }
    }

    /**
     * Opens a confirmation popup warning that the settings of ALL subscribed markets
     * will be overwritten. On confirm, {@code settings} is sent to every subscribed
     * market ({@link #sendCustomSettingsToAllMarkets}); on cancel nothing happens and
     * the previous screen is shown again.
     *
     * @param settings the settings read from the form at click time
     */
    protected final void confirmApplyToAllMarkets(TSettings settings) {
        if (pluginSyncData == null || settings == null) return;
        int count = pluginSyncData.getSubscribedMarkets().size();
        ClientCompat.setScreen(new QuestionScreen(ClientCompat.screen(), ApplyAllTexts.CONFIRM_TITLE.getString(),
                Component.translatable("gui." + StockMarketMod.MOD_ID + ".plugin_gui.apply_all_confirm_message",
                        pluginSyncData.getName(), String.valueOf(count)).getString(),
                ApplyAllTexts.APPLY_ALL.getString(), () -> sendCustomSettingsToAllMarkets(settings)));
    }

    /**
     * Returns the plugin's default custom settings (what a newly subscribed market gets), shown by the
     * "Defaults" button. Override in plugins that have custom settings.
     *
     * @return the default settings, or null if this plugin has none (no "Defaults" button)
     */
    protected @Nullable TSettings defaultSettings() {
        return null;
    }

    /**
     * Fills the settings form with the given values without sending them. Called by the "Defaults"
     * button; the user then resets a market with Apply (or all markets with Apply to all).
     *
     * @param settings the values to show in the form
     */
    protected void showSettings(TSettings settings) {
        // Default: no-op. Subclasses with a settings form override.
    }

    /**
     * Creates the "Defaults" button: it fills the form with {@link #defaultSettings()} via
     * {@link #showSettings(Object)} and sends nothing. Subclasses add it to their layout.
     *
     * @return the button, or null if {@link #defaultSettings()} is null (button hidden)
     */
    protected final @Nullable Button createDefaultsButton() {
        if (defaultSettings() == null) return null;
        Button button = new Button(ApplyAllTexts.DEFAULTS.getString(), () -> {
            TSettings defaults = defaultSettings();
            if (defaults != null) showSettings(defaults);
        });
        setSettingTooltip(ApplyAllTexts.DEFAULTS_TOOLTIP, button);
        return button;
    }

    /**
     * Attaches a hover tooltip to setting controls (typically a label and its input).
     * The tooltip is right-anchored (expands leftwards) because plugin settings are
     * shown at the right side of their screens.
     *
     * @param tooltip  the translated tooltip text (line breaks separate lines)
     * @param elements the elements that show the tooltip on hover
     */
    public static void setSettingTooltip(Component tooltip, GuiElement... elements) {
        for (GuiElement element : elements) {
            element.setHoverTooltipSupplier(tooltip::getString);
        }
    }

    /**
     * Called when the server responds to a custom settings update request.
     * Override to handle confirmation or rejection of settings changes.
     *
     * @param success           true if the settings were applied on the server
     * @param confirmedSettings the server's confirmed decoded settings, or null on failure
     */
    protected void onCustomSettingsResponse(boolean success, @Nullable ItemID marketID, @Nullable TSettings confirmedSettings) {
        // Default: no-op. Subclasses override to react to settings confirmation.
    }

    /**
     * Decodes custom settings bytes using this element's settings codec.
     *
     * @param data the raw settings bytes, or null
     * @return the decoded settings, or null if codec is null or data is null
     */
    private @Nullable TSettings decodeSettings(byte[] data) {
        StreamCodec<ByteBuf, TSettings> codec = customSettingsCodec();
        if (codec == null || data == null) return null;
        ByteBuf buf = Unpooled.wrappedBuffer(data);
        try {
            return codec.decode(buf);
        } finally {
            buf.release();
        }
    }

    /**
     * Decodes per-market custom settings from a map of raw bytes.
     */
    private @Nullable Map<ItemID, TSettings> decodeAllSettings(@Nullable Map<ItemID, byte[]> data) {
        if (data == null) return null;
        StreamCodec<ByteBuf, TSettings> codec = customSettingsCodec();
        if (codec == null) return null;
        Map<ItemID, TSettings> result = new HashMap<>();
        for (Map.Entry<ItemID, byte[]> entry : data.entrySet()) {
            TSettings settings = decodeSettings(entry.getValue());
            if (settings != null) {
                result.put(entry.getKey(), settings);
            }
        }
        return result.isEmpty() ? null : result;
    }


    /**
     * Called by the screen to provide a reference to the shared candlestick chart.
     * Subclasses can override to register overlays on the chart.
     *
     * @param chart the chart widget, or null to clear
     */
    public void setCandlestickChart(@Nullable CandlestickChart chart) {
        // no-op by default
    }

    /**
     * Called by the screen to provide a reference to the shared orderbook volume histogram.
     * Subclasses can override to register overlays or use the histogram for visualization.
     *
     * @param histogram the histogram widget, or null to clear
     */
    public void setOrderbookVolumeHistogram(@Nullable OrderbookVolumeHistogram histogram) {
        // no-op by default
    }

    @Override
    protected void render() {

    }

    @Override
    protected void layoutChanged() {

    }
}
