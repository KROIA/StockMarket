package net.kroia.stockmarket.screen;

import com.google.gson.JsonParser;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.FeatureToggleSection;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.SettingsList;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.gui.elements.base.ListView;
import net.kroia.modutilities.gui.screens.CreativeModeItemSelectionScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.modutilities.setting.Setting;
import net.kroia.modutilities.setting.SettingsGroup;
import net.kroia.modutilities.setting.SettingsStore;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.minecraft.compat.WebMarketCategory;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest;
import net.kroia.stockmarket.networking.request.ModSettingsRequest;
import net.kroia.stockmarket.screen.investment.InvestmentSettingsScreen;
import net.kroia.stockmarket.screen.investment.InvestmentSwitchOffDialog;
import net.kroia.stockmarket.screen.uiElements.ApplyButton;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.kroia.stockmarket.util.StockMarketPermissions;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Master-only admin screen for editing the server's {@code settings.json} in-game.
 * Opened from the ManagementScreen's Overview tab via the "Mod Settings" button
 * (visible only when {@link #canOpen()} holds; the server additionally enforces
 * operator level 2 + StockMarket admin + master status in {@link ModSettingsRequest}).
 * <p>
 * The screen never reads client-side settings — on open it fetches the current
 * values from the master (GET), and "Apply" sends the edited values (SET); the
 * server validates/clamps, persists to settings.json and returns the confirmed
 * state, which is re-displayed.
 * <p>
 * Fields are built generically from {@link StockMarketModSettings#getEditableGroups()}:
 * Booleans become checkboxes, Integer/Long/Float become numeric text boxes and the
 * ItemStack currency gets an item view + creative-inventory item picker.
 * Exception: the Integrations group is laid out by hand as collapsible on/off
 * sections ({@link #buildIntegrationSections}); new settings there must be added
 * explicitly.
 * <p>
 * <b>DEVELOPER NOTE — when adding a new setting:</b>
 * <ol>
 *   <li>You MUST also add a matching editing field to this screen. Settings of a
 *       supported type (Boolean/Integer/Long/Float/ItemStack) inside a registered
 *       group appear automatically via the generic row builder — still add the
 *       label/tooltip lang keys ({@code gui.stockmarket.mod_settings_screen.setting.<Group>.<NAME>})
 *       and verify the field renders and applies correctly. Unsupported types need
 *       a dedicated editor row.</li>
 *   <li>If the new setting is only read ONCE at startup (cached for the server
 *       lifetime), mark the field as restart-required by adding
 *       {@code "<Group>.<NAME>"} to {@link #RESTART_REQUIRED_SETTINGS}.</li>
 *   <li>Consider whether the value must be propagated to slave servers after a
 *       change — see the per-group propagation decision documented in
 *       {@link ModSettingsRequest#handleOnMasterServer}.</li>
 * </ol>
 */
public class ModSettingsScreen extends StockMarketGuiScreen {

    private static class Texts {
        private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".mod_settings_screen.";
        public static final Component TITLE = Component.translatable(PREFIX + "title");
        public static final Component APPLY = Component.translatable(PREFIX + "apply");
        public static final Component RELOAD = Component.translatable(PREFIX + "reload");
        public static final Component DEFAULTS = Component.translatable(PREFIX + "defaults");
        public static final Component DEFAULTS_TOOLTIP = Component.translatable(PREFIX + "defaults.tooltip");
        public static final Component SELECT_ITEM = Component.translatable(PREFIX + "select_item");
        public static final Component RESTART_REQUIRED = Component.translatable(PREFIX + "restart_required");
        public static final Component RESTART_REQUIRED_TOOLTIP = Component.translatable(PREFIX + "restart_required.tooltip");
        public static final Component STATUS_LOADING = Component.translatable(PREFIX + "status.loading");
        public static final Component STATUS_LOADED = Component.translatable(PREFIX + "status.loaded");
        public static final Component STATUS_SAVED = Component.translatable(PREFIX + "status.saved");
        public static final Component STATUS_FAILED = Component.translatable(PREFIX + "status.failed");
        public static final Component STATUS_UNREADABLE = Component.translatable(PREFIX + "status.unreadable");
        /** T-227: a GET got no answer (timeout or connection lost); nothing was changed. */
        public static final Component STATUS_NO_RESPONSE = Component.translatable(PREFIX + "status.no_response");
        /** T-227: a SET / apply-to-all got no answer; the master may still have applied it. */
        public static final Component STATUS_OUTCOME_UNKNOWN = Component.translatable(PREFIX + "status.outcome_unknown");
        /** T-179: "Apply to all markets" button next to MAX_ORDER_VOLUME_FACTOR (also the confirm label). */
        public static final Component APPLY_ALL_MAX_ORDER = Component.translatable(PREFIX + "apply_all_max_order");
        public static final Component APPLY_ALL_MAX_ORDER_TOOLTIP = Component.translatable(PREFIX + "apply_all_max_order.tooltip");
        public static final Component APPLY_ALL_MAX_ORDER_CONFIRM_TITLE = Component.translatable(PREFIX + "apply_all_max_order.confirm_title");
        /** Args: market count, saved factor. Line breaks separate dialog lines. */
        public static final String APPLY_ALL_MAX_ORDER_CONFIRM_MESSAGE = PREFIX + "apply_all_max_order.confirm_message";
        /** Args: updated market count, factor. */
        public static final String APPLY_ALL_MAX_ORDER_DONE = PREFIX + "apply_all_max_order.done";

        /** SM-442: the button of the Investment group that opens {@link InvestmentSettingsScreen}. */
        public static final Component INVESTMENT_BUTTON = Component.translatable(PREFIX + "setting.Investment.button");
        public static final Component INVESTMENT_BUTTON_TOOLTIP = Component.translatable(PREFIX + "setting.Investment.button.tooltip");
        private static final String INVEST_KEY = "gui." + StockMarketMod.MOD_ID + ".investment.";

        /** Heading label of a settings group ("Utilities", "ServerMarket", "VillagerTrading"). */
        public static Component group(String groupName) {
            return Component.translatable(PREFIX + "group." + groupName);
        }
        /** Display label of one setting. */
        public static Component setting(String groupName, String settingName) {
            return Component.translatable(PREFIX + "setting." + groupName + "." + settingName);
        }
        /** Hover tooltip of one setting. */
        public static Component settingTooltip(String groupName, String settingName) {
            return Component.translatable(PREFIX + "setting." + groupName + "." + settingName + ".tooltip");
        }
        /** T-217: description text of an Integrations section (one label per line of the lang text). */
        public static Component settingDescription(String groupName, String settingName) {
            return Component.translatable(PREFIX + "setting." + groupName + "." + settingName + ".description");
        }
    }

    private static final int ELEMENT_HEIGHT = 20;
    private static final int STATUS_COLOR_OK = GuiColors.SUCCESS_TEXT;
    private static final int STATUS_COLOR_ERROR = GuiColors.ERROR_TEXT;
    private static final int STATUS_COLOR_NEUTRAL = GuiColors.SECONDARY_TEXT;

    /**
     * Settings ("&lt;GroupName&gt;.&lt;SETTING_NAME&gt;") whose value is only read once at
     * startup and cached for the server lifetime — editing them requires a server
     * restart to take effect. Verified consumption points:
     * <ul>
     *   <li>{@code ServerMarket.VIRTUAL_ORDERBOOK_DEFAULT_ARRAY_SIZE}: read once per
     *       market in the VirtualOrderbook constructor — only NEWLY created markets
     *       pick up a changed value.</li>
     *   <li>{@code ServerMarket.CURRENCY}: the trading currency ItemID is resolved
     *       lazily once and cached in ServerMarketManager ({@code tradingCurrencyID})
     *       and pushed to BankSystem at startup. (The villager-trade price table
     *       does pick it up on recompute, but market settlement does not.)</li>
     *   <li>{@code ServerMarket.CANDLE_USE_GAME_TIME} (T-218): cached once by
     *       ServerMarketManager.isCandleUseGameTime() and sent to clients on join.</li>
     *   <li>{@code Integrations.PLACEHOLDERS_ENABLED} (T-217): checked once at server start
     *       (placeholder registration is skipped when off).</li>
     *   <li>{@code Integrations.SYNC_ADMIN_FLAG_WITH_PERMISSION} (T-217): the LuckPerms listener
     *       is registered at server start only while it is on.</li>
     * </ul>
     * All other registered settings are read live at their point of use
     * (autosave interval and logging flags per call/tick, candle time per tick,
     * villager settings per table recompute).
     */
    private static final Set<String> RESTART_REQUIRED_SETTINGS = Set.of(
            "ServerMarket.VIRTUAL_ORDERBOOK_DEFAULT_ARRAY_SIZE",
            "ServerMarket.CURRENCY",
            "ServerMarket.CANDLE_USE_GAME_TIME",
            "Integrations.PLACEHOLDERS_ENABLED",
            "Integrations.SYNC_ADMIN_FLAG_WITH_PERMISSION"
    );

    /**
     * Binds one GUI editor widget to one {@link Setting} of the local working copy.
     * {@link #loadFromSetting()} writes setting → widget, {@link #storeToSetting()}
     * writes widget → setting (invalid input keeps the current setting value).
     */
    private interface FieldBinding {
        void loadFromSetting();
        void storeToSetting();
    }

    /**
     * Local working copy of the server settings. Populated from the master's GET
     * response, edited through the field bindings and serialized as the SET payload.
     * Never persisted locally — the master remains the single source of truth.
     */
    private final StockMarketModSettings workingCopy = new StockMarketModSettings();
    /**
     * T-179: MAX_ORDER_VOLUME_FACTOR as last confirmed by the master (GET/SET response); -1 until
     * loaded. "Apply to all markets" always uses this SAVED value, never an unsaved edit.
     */
    private long savedMaxOrderVolumeFactor = -1;
    private final List<FieldBinding> bindings = new ArrayList<>();
    /**
     * T-219: the current editor value of every field ({@link SettingRow#editorValue()}, and the header
     * check box of each Integrations section, T-217), in the same order as {@link #savedEditorValues}.
     */
    private final List<Supplier<Object>> editorValues = new ArrayList<>();
    /**
     * T-219: editor values ({@link #editorValues}) as last loaded from / confirmed by
     * the master. Empty until the first GET response, so nothing counts as unsaved before that.
     */
    private final List<Object> savedEditorValues = new ArrayList<>();

    private final Label titleLabel;
    private final CloseButton closeButton;
    /** SM-551: the settings, one collapsible category per group, with a search box on top. */
    private final SettingsList settingsList = new SettingsList();
    /** The editor rows by "Group.SETTING_NAME". */
    private final Map<String, SettingRow> rows = new HashMap<>();
    /** SM-550: "Save" was chosen in the unsaved-changes question while closing: close once the master confirmed. */
    private boolean closeAfterSave = false;
    private final Label statusLabel;
    private final Button defaultsButton;
    private final Button reloadButton;
    /** T-219: turns orange while any field differs from {@link #savedEditorValues}. */
    private final ApplyButton applyButton;
    /** T-243: check box of VillagerTrading.REPLACE_EMERALDS_FOR_UNLISTED; drives {@link #usePresetPricesCheckBox}. */
    private CheckBox replaceEmeraldsCheckBox = null;
    /**
     * T-243: check box of VillagerTrading.USE_PRESET_PRICES_FOR_VILLAGERS; greyed out (not editable)
     * while the emerald replacement is off, because the server only uses it then.
     */
    private CheckBox usePresetPricesCheckBox = null;
    /** SM-442: the Investment section (check box = Investment.ENABLED). */
    private FeatureToggleSection investmentSection = null;
    /** SM-442: the "Investment settings" button inside {@link #investmentSection}. */
    private Button investmentButton = null;
    /** SM-442: Investment.ENABLED as last loaded from the master; the warning dialog compares against it. */
    private boolean loadedInvestmentEnabled = false;
    /** SM-442: the trading currency as last loaded from the master (null until loaded). */
    private ItemStack loadedCurrency = null;

    /**
     * SM-300: client-side gate for the Mod Settings button and for opening this screen.
     * True only on the master server when the local player has vanilla operator level 2.
     * The StockMarket admin flag is not stored on the client: the only way to reach this
     * screen is the ManagementScreen, which the server opens only for admins
     * ({@code /stockmarket manage} checks the flag). This is UI convenience only;
     * {@link ModSettingsRequest} enforces op level 2 + admin flag + master server.
     *
     * @return true if the Mod Settings screen may be shown
     */
    public static boolean canOpen() {
        return isMasterServer()
                && Minecraft.getInstance().player != null
                && PermissionCompat.hasPermission(Minecraft.getInstance().player, StockMarketPermissions.FALLBACK_LEVEL);
    }

    /**
     * Opens the screen if {@link #canOpen()} holds; otherwise the parent stays open
     * (same refuse-to-open pattern as {@code ManagementScreen.openScreen()}).
     *
     * @param parent the screen to return to when this screen is closed
     *               (normally the ManagementScreen)
     */
    public static void open(StockMarketGuiScreen parent) {
        if (canOpen())
            ClientCompat.setScreen(new ModSettingsScreen(parent));
    }

    /**
     * Creates the screen and immediately fetches the current settings from the master.
     * Use {@link #open} so the {@link #canOpen()} gate is applied.
     *
     * @param parent the screen to return to when this screen is closed
     *               (normally the ManagementScreen)
     */
    private ModSettingsScreen(StockMarketGuiScreen parent) {
        super(Texts.TITLE, parent);

        titleLabel = new Label(Texts.TITLE.getString());
        titleLabel.setAlignment(Label.Alignment.LEFT);

        closeButton = new CloseButton(this::onClose);

        statusLabel = new Label("");
        statusLabel.setAlignment(Label.Alignment.LEFT);

        defaultsButton = new Button(Texts.DEFAULTS.getString(), this::onDefaults);
        defaultsButton.setHoverTooltipSupplier(Texts.DEFAULTS_TOOLTIP::getString);

        reloadButton = new Button(Texts.RELOAD.getString(), this::onReload);
        applyButton = new ApplyButton(Texts.APPLY.getString(), () -> save(false));
        applyButton.setHoverTooltipSupplier(() -> applyButton.isClickable() ? ""
                : Component.translatable("gui.stockmarket.mod_settings_screen.apply.unavailable").getString());

        buildRows();
        showLoaded(); // nothing to edit until the master's values are here

        addElement(titleLabel);
        addElement(closeButton);
        addElement(settingsList);
        addElement(statusLabel);
        addElement(defaultsButton);
        addElement(reloadButton);
        addElement(applyButton);

        loadFromServer();
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = StockMarketGuiElement.padding;
        int s = StockMarketGuiElement.spacing;
        int w = getWidth() - 2 * p;

        closeButton.setBounds(getWidth() - p - 20, p, 20, 20);
        titleLabel.setBounds(p, p, w - 20 - s, ELEMENT_HEIGHT);

        int bottomY = getHeight() - p - ELEMENT_HEIGHT;
        int buttonW = Math.max(60, w / 8);
        applyButton.setBounds(getWidth() - p - buttonW, bottomY, buttonW, ELEMENT_HEIGHT);
        reloadButton.setBounds(applyButton.getLeft() - s - buttonW, bottomY, buttonW, ELEMENT_HEIGHT);
        defaultsButton.setBounds(reloadButton.getLeft() - s - buttonW, bottomY, buttonW, ELEMENT_HEIGHT);
        statusLabel.setBounds(p, bottomY, defaultsButton.getLeft() - s - p, ELEMENT_HEIGHT);

        int listTop = titleLabel.getBottom() + s;
        settingsList.setBounds(p, listTop, w, bottomY - s - listTop);
    }

    // ------------------------------------------------------------------
    // Unsaved changes (SM-550)
    // ------------------------------------------------------------------

    @Override
    public void onClose() {
        if (hasUnsavedChanges()) {
            askUnsaved(ModSettingsScreen.super::onClose, () -> save(true));
            return;
        }
        super.onClose();
    }

    private void onReload() {
        if (hasUnsavedChanges())
            askUnsaved(this::loadFromServer, () -> save(false));
        else
            loadFromServer();
    }

    private void askUnsaved(Runnable onDiscard, Runnable onSave) {
        QuestionScreen question = QuestionScreen.unsavedChanges(this, onDiscard, onSave);
        if (!applyButton.isClickable()) // a request is still running
            question.disableAction(Component.translatable("gui.stockmarket.mod_settings_screen.apply.unavailable").getString());
        ClientCompat.setScreen(question);
    }

    private void save(boolean thenClose) {
        closeAfterSave = thenClose;
        onApply();
    }

    // ------------------------------------------------------------------
    // Row construction
    // ------------------------------------------------------------------

    /**
     * Builds one category per group and one editor row per setting, generically
     * from the working copy's editable groups.
     */
    private void buildRows() {
        for (SettingsGroup group : workingCopy.getEditableGroups()) {
            GuiElement category = settingsList.addCategory(Texts.group(group.getName()).getString());
            if (group == workingCopy.INTEGRATIONS) {
                buildIntegrationSections(category, workingCopy.INTEGRATIONS);
                continue;
            }
            if (group == workingCopy.INVESTMENT) {
                buildInvestmentSection(category, workingCopy.INVESTMENT);
                continue;
            }
            for (Setting<?> setting : group.getAllSettings())
                addRow(category, group, setting);
        }
    }

    private void addRow(GuiElement container, SettingsGroup group, Setting<?> setting) {
        SettingRow row = new SettingRow(group, setting);
        rows.put(group.getName() + "." + setting.getName(), row);
        editorValues.add(row::editorValue);
        settingsList.addRow(container, row, row::searchText);
    }

    /**
     * T-217: the Integrations group is laid out by hand as one collapsible {@link FeatureToggleSection}
     * per integration (same layout as BankSystem); the header check box is the integration's on/off setting.
     */
    private void buildIntegrationSections(GuiElement category, StockMarketModSettings.Integrations group) {
        addSection(category, group, group.PLACEHOLDERS_ENABLED);
        addSection(category, group, group.SYNC_ADMIN_FLAG_WITH_PERMISSION);
        if (net.kroia.stockmarket.integration.computercraft.ComputerCraftBuild.INCLUDED)
            addSection(category, group, group.COMPUTERCRAFT_ENABLED); // read live per Lua call, not restart-required
        // Text only: the webhook routing lives in config/modutilities/discord/stockmarket.json (secrets), not here.
        addSection(category, group, group.DISCORD_ENABLED);
        // SM-347: applied live by the SET (port checked there), so not restart-required.
        FeatureToggleSection web = addSection(category, group, group.WEB_INTERFACE_ENABLED);
        addRow(web, group, group.WEB_INTERFACE_PORT);
        // SM-363: read by every apply (this SET included), so not restart-required either.
        addRow(web, group, group.WEB_INTERFACE_DOWNLOAD_TEXTURES);
        // SM-407: read on every web request, so not restart-required.
        CategoryOrderEditor categoryOrder = new CategoryOrderEditor(group, group.WEB_INTERFACE_CATEGORY_ORDER);
        editorValues.add(categoryOrder::editorValue);
        settingsList.addRow(web, categoryOrder, categoryOrder::searchText);
    }

    /**
     * SM-442: the Investment group is laid out by hand as one section: the on/off check box in the header, its
     * explanation and the button to {@link InvestmentSettingsScreen}. The other Investment values (leverages, limits,
     * percentages) are edited there, in one place, so they are not repeated as rows here. They stay in the working
     * copy and are sent back unchanged by Apply. The button is greyed out while the check box is off (the section
     * greys its content then).
     */
    private void buildInvestmentSection(GuiElement category, StockMarketModSettings.Investment group) {
        investmentSection = addSection(category, group, group.ENABLED);
        investmentButton = new Button(Texts.INVESTMENT_BUTTON.getString(), () -> InvestmentSettingsScreen.open(this));
        investmentButton.setHoverTooltipSupplier(Texts.INVESTMENT_BUTTON_TOOLTIP::getString);
        // The section sums the heights of its children: a button without an explicit height has none and is
        // invisible (the user saw only the two text lines).
        investmentButton.setHeight(ELEMENT_HEIGHT);
        investmentSection.addChild(investmentButton);
        investmentSection.setExpanded(true); // after the children, so the first layout counts all of them
    }

    /**
     * T-217: adds one section titled with the toggle's setting label, its description lines as children,
     * a {@link FieldBinding} for the toggle and its dirty tracking. The header shows the static
     * restart marker when the toggle is in {@link #RESTART_REQUIRED_SETTINGS}.
     *
     * @param category the group's category
     * @param group  the settings group (for the lang keys)
     * @param toggle the Boolean setting the header check box edits
     * @return the section, so callers can add further child rows
     */
    private FeatureToggleSection addSection(GuiElement category, SettingsGroup group, Setting<Boolean> toggle) {
        FeatureToggleSection section = new FeatureToggleSection(Texts.setting(group.getName(), toggle.getName()).getString());
        section.setRestartRequired(RESTART_REQUIRED_SETTINGS.contains(group.getName() + "." + toggle.getName()));
        // Labels do not wrap: the lang text carries its own line breaks.
        for (String line : Texts.settingDescription(group.getName(), toggle.getName()).getString().split("\n")) {
            Label label = new Label(line);
            label.setAlignment(Label.Alignment.LEFT);
            label.setTextColor(STATUS_COLOR_NEUTRAL);
            section.addChild(label);
        }
        bindings.add(new FieldBinding() {
            @Override public void loadFromSetting() {
                section.setFeatureEnabled(Boolean.TRUE.equals(toggle.get()));
            }
            @Override public void storeToSetting() {
                toggle.set(section.isFeatureEnabled());
            }
        });
        editorValues.add(section::isFeatureEnabled);
        String title = Texts.setting(group.getName(), toggle.getName()).getString();
        String description = Texts.settingDescription(group.getName(), toggle.getName()).getString();
        String extra = group == workingCopy.INVESTMENT
                ? Texts.INVESTMENT_BUTTON.getString() + " " + Texts.INVESTMENT_BUTTON_TOOLTIP.getString() : "";
        settingsList.addRow(category, section,
                () -> title + " " + description + " " + extra + " " + onOff(section.isFeatureEnabled()));
        return section;
    }

    private static String onOff(boolean on) {
        return (on ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF).getString();
    }

    /** SM-551: a large whole number with apostrophes, shown beside its box only (the box keeps plain digits). */
    private static String grouped(String digits) {
        try {
            long value = Long.parseLong(digits);
            return value < 10_000 ? "" : String.format(Locale.ROOT, "%,d", value).replace(',', '\'');
        } catch (NumberFormatException e) {
            return "";
        }
    }

    /**
     * A single "label | editor [| restart marker]" row for one setting.
     * Creates the appropriate editor widget for the setting's value type and
     * registers a {@link FieldBinding} for it.
     */
    private final class SettingRow extends StockMarketGuiElement {
        private final Label nameLabel;
        private CheckBox checkBox = null;
        private TextBox textBox = null;
        private ItemView itemView = null;
        private Button selectItemButton = null;
        private Label unsupportedLabel = null;
        private Label restartMarker = null;
        /** SM-551: grouped display of a large whole number, beside its box. */
        private Label groupedLabel = null;
        private final String searchLabels;
        /** T-179: "Apply to all markets" button, only on the MAX_ORDER_VOLUME_FACTOR row. */
        private Button applyAllButton = null;

        /**
         * T-219: the value currently shown in this row's editor, used to detect unsaved changes.
         * Text boxes report their raw text, so retyping "0.8" as "0.80" counts as a change.
         *
         * @return the checkbox state, the text box text, the selected item stack, or null for a
         *         read-only (unsupported type) row
         */
        Object editorValue() {
            if (checkBox != null) return checkBox.isChecked();
            if (textBox != null) return textBox.getText();
            if (itemView != null) return itemView.getItemStack();
            return null;
        }

        /** @return label, description and current value: what the search box finds this row by */
        String searchText() {
            String value = "";
            if (checkBox != null) value = onOff(checkBox.isChecked());
            else if (textBox != null) value = textBox.getText() + " " + grouped(textBox.getText());
            else if (itemView != null && itemView.getItemStack() != null) // none before the values are loaded
                value = itemView.getItemStack().getHoverName().getString();
            return searchLabels + " " + value;
        }

        /** Updates the grouped display after the box text changed. */
        private void refreshGrouped() {
            if (groupedLabel != null) groupedLabel.setText(grouped(textBox.getText()));
        }

        SettingRow(SettingsGroup group, Setting<?> setting) {
            setEnableBackground(false);
            setHeight(ELEMENT_HEIGHT + spacing);

            String tooltip = Texts.settingTooltip(group.getName(), setting.getName()).getString();
            searchLabels = Texts.setting(group.getName(), setting.getName()).getString() + " " + tooltip;

            nameLabel = new Label(Texts.setting(group.getName(), setting.getName()).getString());
            nameLabel.setAlignment(Label.Alignment.LEFT);
            nameLabel.setHoverTooltipSupplier(() -> tooltip);
            addChild(nameLabel);

            createEditor(setting, tooltip);

            if (RESTART_REQUIRED_SETTINGS.contains(group.getName() + "." + setting.getName())) {
                // Clearly visible warning-colored marker + explanatory hover tooltip
                // (the "restart" symbol is part of the lang string).
                restartMarker = new Label(Texts.RESTART_REQUIRED.getString());
                restartMarker.setAlignment(Label.Alignment.RIGHT);
                restartMarker.setTextColor(GuiColors.RESTART_REQUIRED);
                restartMarker.setHoverTooltipSupplier(Texts.RESTART_REQUIRED_TOOLTIP::getString);
                addChild(restartMarker);
            }

            if (setting == workingCopy.MARKET.MAX_ORDER_VOLUME_FACTOR) {
                applyAllButton = new Button(Texts.APPLY_ALL_MAX_ORDER.getString(), ModSettingsScreen.this::onApplyMaxOrderVolumeToAll);
                applyAllButton.setHoverTooltipSupplier(Texts.APPLY_ALL_MAX_ORDER_TOOLTIP::getString);
                addChild(applyAllButton);
            }
        }

        /**
         * Creates the editor widget matching the setting's value type and registers
         * the corresponding {@link FieldBinding} (unchecked casts are safe because
         * the widget was chosen from {@code setting.getType()}).
         */
        @SuppressWarnings("unchecked")
        private void createEditor(Setting<?> setting, String tooltip) {
            java.lang.reflect.Type type = setting.getType();

            if (type == Boolean.class) {
                Setting<Boolean> boolSetting = (Setting<Boolean>) setting;
                checkBox = new CheckBox("");
                checkBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(checkBox);
                // T-243: remember the two dependent villager check boxes (see tick()).
                if (setting == workingCopy.VILLAGER_TRADING.REPLACE_EMERALDS_FOR_UNLISTED)
                    replaceEmeraldsCheckBox = checkBox;
                else if (setting == workingCopy.VILLAGER_TRADING.USE_PRESET_PRICES_FOR_VILLAGERS)
                    usePresetPricesCheckBox = checkBox;
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        checkBox.setChecked(Boolean.TRUE.equals(boolSetting.get()));
                    }
                    @Override public void storeToSetting() {
                        boolSetting.set(checkBox.isChecked());
                    }
                });
            }
            else if (type == Integer.class || type == Long.class) {
                textBox = new TextBox();
                // Positive whole numbers only (all current int/long settings are positive).
                textBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 0));
                textBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(textBox);
                groupedLabel = new Label("");
                groupedLabel.setTextColor(STATUS_COLOR_NEUTRAL);
                addChild(groupedLabel);
                textBox.setOnTextChanged(text -> refreshGrouped());
                if (type == Integer.class) {
                    Setting<Integer> intSetting = (Setting<Integer>) setting;
                    bindings.add(new FieldBinding() {
                        @Override public void loadFromSetting() {
                            textBox.setText(intSetting.get() != null ? intSetting.get() : 0);
                            refreshGrouped();
                        }
                        @Override public void storeToSetting() {
                            try { intSetting.set(textBox.getInt()); }
                            catch (Exception e) { /* invalid input — keep the current value */ }
                        }
                    });
                } else {
                    Setting<Long> longSetting = (Setting<Long>) setting;
                    bindings.add(new FieldBinding() {
                        @Override public void loadFromSetting() {
                            textBox.setText(longSetting.get() != null ? longSetting.get() : 0L);
                            refreshGrouped();
                        }
                        @Override public void storeToSetting() {
                            try { longSetting.set(textBox.getLong()); }
                            catch (Exception e) { /* invalid input — keep the current value */ }
                        }
                    });
                }
            }
            else if (type == Float.class) {
                Setting<Float> floatSetting = (Setting<Float>) setting;
                textBox = new TextBox();
                // Positive decimals with up to 4 decimal digits (margins etc.).
                textBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 4));
                textBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(textBox);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        float v = floatSetting.get() != null ? floatSetting.get() : 0f;
                        textBox.setText(formatFloat(v));
                    }
                    @Override public void storeToSetting() {
                        try { floatSetting.set((float) textBox.getDouble()); }
                        catch (Exception e) { /* invalid input — keep the current value */ }
                    }
                });
            }
            else if (type == ItemStack.class) {
                Setting<ItemStack> stackSetting = (Setting<ItemStack>) setting;
                itemView = new ItemView();
                itemView.setShowTooltip(true);
                addChild(itemView);
                // Opens the vanilla creative inventory as an item picker; clicking an
                // item selects it (count forced to 1) and returns to this screen.
                selectItemButton = new Button(Texts.SELECT_ITEM.getString(), () -> {
                    CreativeModeItemSelectionScreen selectionScreen = new CreativeModeItemSelectionScreen(
                            clickedStack -> {
                                ItemStack copy = clickedStack.copy();
                                copy.setCount(1);
                                stackSetting.set(copy);
                                itemView.setItemStack(copy);
                                net.kroia.modutilities.gui.client.ClientCompat.setScreen(ModSettingsScreen.this);
                            },
                            () -> net.kroia.modutilities.gui.client.ClientCompat.setScreen(ModSettingsScreen.this));
                    net.kroia.modutilities.gui.client.ClientCompat.setScreen(selectionScreen);
                });
                selectItemButton.setHoverTooltipSupplier(() -> tooltip);
                addChild(selectItemButton);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        ItemStack v = stackSetting.get();
                        itemView.setItemStack(v != null ? v : ItemStack.EMPTY);
                    }
                    @Override public void storeToSetting() {
                        // The setting is already updated on selection; re-assert from the
                        // displayed stack for robustness.
                        ItemStack shown = itemView.getItemStack();
                        if (shown != null && !shown.isEmpty()) stackSetting.set(shown);
                    }
                });
            }
            else if (type == String.class) {
                // SM-433: free text (e.g. Investment.LEVERAGE_LIST); the master sanitizes the value.
                Setting<String> stringSetting = (Setting<String>) setting;
                textBox = new TextBox();
                textBox.setHoverTooltipSupplier(() -> tooltip);
                addChild(textBox);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        textBox.setText(stringSetting.get() != null ? stringSetting.get() : "");
                    }
                    @Override public void storeToSetting() {
                        stringSetting.set(textBox.getText());
                    }
                });
            }
            else {
                // Defensive fallback for future settings with unsupported types:
                // show the raw value read-only instead of hiding the setting.
                unsupportedLabel = new Label(String.valueOf(setting.get()));
                unsupportedLabel.setAlignment(Label.Alignment.LEFT);
                unsupportedLabel.setTextColor(STATUS_COLOR_NEUTRAL);
                addChild(unsupportedLabel);
                bindings.add(new FieldBinding() {
                    @Override public void loadFromSetting() {
                        unsupportedLabel.setText(String.valueOf(setting.get()));
                    }
                    @Override public void storeToSetting() { /* read-only */ }
                });
            }
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            int w = getWidth() - 2 * padding;
            int labelW = (int) (w * 0.45);
            int markerW = restartMarker != null || applyAllButton != null ? (int) (w * 0.2) : 0;
            int editorX = padding + labelW + spacing;
            int editorW = w - labelW - spacing - (markerW > 0 ? markerW + spacing : 0);

            nameLabel.setBounds(padding, padding / 2, labelW, ELEMENT_HEIGHT);

            if (checkBox != null)
                checkBox.setBounds(editorX, padding / 2, editorW, ELEMENT_HEIGHT);
            if (textBox != null) {
                int groupedW = groupedLabel != null ? editorW / 5 : 0;
                textBox.setBounds(editorX, padding / 2, editorW - groupedW, ELEMENT_HEIGHT);
                if (groupedLabel != null)
                    groupedLabel.setBounds(textBox.getRight(), padding / 2, groupedW, ELEMENT_HEIGHT);
            }
            if (itemView != null) {
                itemView.setBounds(editorX, padding / 2, ELEMENT_HEIGHT, ELEMENT_HEIGHT);
                selectItemButton.setBounds(itemView.getRight() + spacing, padding / 2,
                        editorW - ELEMENT_HEIGHT - spacing, ELEMENT_HEIGHT);
            }
            if (unsupportedLabel != null)
                unsupportedLabel.setBounds(editorX, padding / 2, editorW, ELEMENT_HEIGHT);
            if (restartMarker != null)
                restartMarker.setBounds(padding + w - markerW, padding / 2, markerW, ELEMENT_HEIGHT);
            if (applyAllButton != null)
                applyAllButton.setBounds(padding + w - markerW, padding / 2, markerW, ELEMENT_HEIGHT);
        }
    }

    /**
     * SM-407: editor of the web interface's category order: the setting's label on the left, one row per category on
     * the right with its name and ▲/▼ buttons that swap it with its neighbour. Edits a local list; the binding writes
     * it to the setting as comma-separated IDs.
     */
    private final class CategoryOrderEditor extends StockMarketGuiElement {
        private final Label nameLabel;
        private final Label[] names = new Label[WebMarketCategory.values().length];
        private final Button[] upButtons = new Button[names.length];
        private final Button[] downButtons = new Button[names.length];
        private List<WebMarketCategory> order = WebMarketCategory.parseOrder(null);

        CategoryOrderEditor(SettingsGroup group, Setting<String> setting) {
            setEnableBackground(false);
            setHeight(names.length * (ELEMENT_HEIGHT + spacing) + padding);
            String tooltip = Texts.settingTooltip(group.getName(), setting.getName()).getString();
            nameLabel = new Label(Texts.setting(group.getName(), setting.getName()).getString());
            nameLabel.setAlignment(Label.Alignment.LEFT);
            nameLabel.setHoverTooltipSupplier(() -> tooltip);
            addChild(nameLabel);
            for (int i = 0; i < names.length; i++) {
                int row = i;
                names[i] = new Label("");
                names[i].setAlignment(Label.Alignment.LEFT);
                upButtons[i] = new Button("▲", () -> swap(row, row - 1));
                downButtons[i] = new Button("▼", () -> swap(row, row + 1));
                addChild(names[i]);
                addChild(upButtons[i]);
                addChild(downButtons[i]);
            }
            bindings.add(new FieldBinding() {
                @Override public void loadFromSetting() {
                    order = WebMarketCategory.parseOrder(setting.get());
                    refreshNames();
                }
                @Override public void storeToSetting() {
                    setting.set(WebMarketCategory.toSetting(order));
                }
            });
            refreshNames();
        }

        /** @return label, description and the category names, for the search box */
        String searchText() {
            StringBuilder text = new StringBuilder(nameLabel.getText()).append(' ')
                    .append(Texts.settingTooltip("Integrations", "WEB_INTERFACE_CATEGORY_ORDER").getString());
            for (WebMarketCategory category : order)
                text.append(' ').append(category.displayName());
            return text.toString();
        }

        /** @return the order shown, as the setting value (for the unsaved-changes check) */
        Object editorValue() {
            return WebMarketCategory.toSetting(order);
        }

        private void swap(int a, int b) {
            if (b < 0 || b >= order.size())
                return;
            order.set(a, order.set(b, order.get(a)));
            refreshNames();
        }

        private void refreshNames() {
            for (int i = 0; i < names.length; i++)
                names[i].setText(order.get(i).displayName());
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged() {
            int w = getWidth() - 2 * padding;
            int labelW = (int) (w * 0.45);
            int editorX = padding + labelW + spacing;
            int buttonW = ELEMENT_HEIGHT;
            nameLabel.setBounds(padding, padding / 2, labelW, ELEMENT_HEIGHT);
            for (int i = 0; i < names.length; i++) {
                int y = padding / 2 + i * (ELEMENT_HEIGHT + spacing);
                downButtons[i].setBounds(padding + w - buttonW, y, buttonW, ELEMENT_HEIGHT);
                upButtons[i].setBounds(downButtons[i].getLeft() - spacing - buttonW, y, buttonW, ELEMENT_HEIGHT);
                names[i].setBounds(editorX, y, upButtons[i].getLeft() - spacing - editorX, ELEMENT_HEIGHT);
            }
        }
    }

    // ------------------------------------------------------------------
    // Server communication
    // ------------------------------------------------------------------

    /**
     * Fetches the current settings from the master server (GET) and fills all
     * editor fields with the response.
     */
    private void loadFromServer() {
        closeAfterSave = false;
        setStatus(Texts.STATUS_LOADING.getString(), STATUS_COLOR_NEUTRAL);
        setApplyEnabled(false);
        ModSettingsRequest.InputData input = new ModSettingsRequest.InputData(ModSettingsRequest.Action.GET, "");
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.MOD_SETTINGS_REQUEST, input)
                .whenComplete((output, error) -> Minecraft.getInstance().execute(() -> {
                    if (error != null || output == null) {
                        // Apply stays disabled: the fields do not hold the server state, applying them
                        // would overwrite it. Reopening the screen loads again.
                        setStatus(Texts.STATUS_NO_RESPONSE.getString(), STATUS_COLOR_ERROR);
                        return;
                    }
                    handleResponse(output, Texts.STATUS_LOADED.getString());
                }));
    }

    /**
     * Sends all edited values to the master server (SET). The server validates,
     * clamps, persists to settings.json and returns the confirmed state, which is
     * re-displayed (so any clamped value becomes immediately visible).
     */
    private void onApply() {
        for (FieldBinding binding : bindings)
            binding.storeToSetting();

        // SM-442: switching investment trading off, or changing the trading currency, closes every position and pays
        // every investment account out. Ask the master who is affected and let the admin confirm first.
        boolean switchOff = loadedInvestmentEnabled && !Boolean.TRUE.equals(workingCopy.INVESTMENT.ENABLED.get());
        ItemStack currency = workingCopy.MARKET.CURRENCY.get();
        boolean currencyChanged = loadedCurrency != null && currency != null
                && !ItemStack.isSameItemSameComponents(loadedCurrency, currency);
        if (!switchOff && !currencyChanged) {
            sendApply();
            return;
        }
        setStatus(Texts.STATUS_LOADING.getString(), STATUS_COLOR_NEUTRAL);
        setApplyEnabled(false);
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.INVESTMENT_SETTINGS_REQUEST,
                InvestmentSettingsRequest.InputData.get()).whenComplete((output, error) -> Minecraft.getInstance().execute(() -> {
            setApplyEnabled(true);
            if (error != null || output == null || !output.success()) {
                setStatus(Texts.STATUS_NO_RESPONSE.getString(), STATUS_COLOR_ERROR); // nothing was changed
                return;
            }
            if (output.affected().isEmpty()) {
                sendApply();
                return;
            }
            setStatus("", STATUS_COLOR_NEUTRAL);
            if (ClientCompat.screen() != this) return; // the admin left: no dialog over another screen, nothing sent
            String key = switchOff ? "switch_off" : "currency";
            InvestmentSwitchOffDialog.open(this,
                    Component.translatable(Texts.INVEST_KEY + key + ".title").getString(),
                    Component.translatable(Texts.INVEST_KEY + key + ".message", output.affected().size()).getString(),
                    Component.translatable(Texts.INVEST_KEY + key + ".confirm").getString(),
                    output.affected(), this::sendApply);
        }));
    }

    /** Sends all edited values (SET) and shows the confirmed state. */
    private void sendApply() {
        String payload = new SettingsStore().toJsonString(workingCopy.getEditableGroups());
        setStatus(Texts.STATUS_LOADING.getString(), STATUS_COLOR_NEUTRAL);
        setApplyEnabled(false);
        ModSettingsRequest.InputData input = new ModSettingsRequest.InputData(ModSettingsRequest.Action.SET, payload);
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.MOD_SETTINGS_REQUEST, input)
                .whenComplete((output, error) -> Minecraft.getInstance().execute(() -> {
                    if (error != null || output == null) {
                        // May have been saved; nothing is resent. Apply is usable again: SET carries the
                        // full state, so pressing it again gives the same result.
                        setApplyEnabled(true);
                        closeAfterSave = false;
                        setStatus(Texts.STATUS_OUTCOME_UNKNOWN.getString(), STATUS_COLOR_ERROR);
                        return;
                    }
                    handleResponse(output, Texts.STATUS_SAVED.getString());
                }));
    }

    /**
     * Resets all FIELDS to the compile-time default values. Nothing is sent to the
     * server until the admin presses Apply.
     */
    private void onDefaults() {
        for (SettingsGroup group : workingCopy.getEditableGroups())
            group.setToDefaultValue();
        refreshFields();
        setStatus("", STATUS_COLOR_NEUTRAL);
    }

    /**
     * Applies a GET/SET response: loads the confirmed server state into the working
     * copy, refreshes all fields and updates the status label.
     *
     * @param output        the server response
     * @param successStatus status text shown when the response reports success
     */
    private void handleResponse(ModSettingsRequest.OutputData output, String successStatus) {
        showLoaded();
        if (output.settingsJson() != null && !output.settingsJson().isEmpty()) {
            try {
                new SettingsStore().fromJson(workingCopy.getEditableGroups(),
                        JsonParser.parseString(output.settingsJson()));
                loadedInvestmentEnabled = Boolean.TRUE.equals(workingCopy.INVESTMENT.ENABLED.get());
                ItemStack currency = workingCopy.MARKET.CURRENCY.get();
                loadedCurrency = currency == null ? null : currency.copy();
                Long factor = workingCopy.MARKET.MAX_ORDER_VOLUME_FACTOR.get();
                savedMaxOrderVolumeFactor = factor != null ? factor : -1;
                refreshFields();
                // T-219: the fields now show the master's confirmed state — that is the new baseline.
                savedEditorValues.clear();
                for (Supplier<Object> value : editorValues)
                    savedEditorValues.add(value.get());
                showLoaded();
            } catch (Exception e) {
                error("Failed to parse mod settings response", e);
                closeAfterSave = false;
                setStatus(Texts.STATUS_UNREADABLE.getString(), STATUS_COLOR_ERROR);
                return;
            }
        }
        boolean close = closeAfterSave;
        closeAfterSave = false;
        if (output.success()) {
            setStatus(successStatus, STATUS_COLOR_OK);
            if (close && ClientCompat.screen() == this) super.onClose();
        } else {
            setStatus(failureText(output.message()), STATUS_COLOR_ERROR);
        }
    }

    /**
     * T-179: asks for confirmation, then lets the master recompute the max order size of EVERY
     * market from its abundance and the SAVED factor (see {@link #savedMaxOrderVolumeFactor}).
     * The popup warns that per-market custom limits are overwritten and that unsaved edits are not used.
     */
    private void onApplyMaxOrderVolumeToAll() {
        if (savedMaxOrderVolumeFactor < 1) return; // settings not loaded yet
        ClientCompat.setScreen(new QuestionScreen(this, Texts.APPLY_ALL_MAX_ORDER_CONFIRM_TITLE.getString(),
                Component.translatable(Texts.APPLY_ALL_MAX_ORDER_CONFIRM_MESSAGE,
                        String.valueOf(getAvailableMarkets().size()), String.valueOf(savedMaxOrderVolumeFactor)).getString(),
                Texts.APPLY_ALL_MAX_ORDER.getString(), this::sendApplyMaxOrderVolumeToAll));
    }

    /**
     * T-179: sends {@link ModSettingsRequest.Action#APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS} and shows the
     * updated market count. Does not reload the fields, so unsaved edits stay in the editors.
     */
    private void sendApplyMaxOrderVolumeToAll() {
        long factor = savedMaxOrderVolumeFactor;
        setStatus(Texts.STATUS_LOADING.getString(), STATUS_COLOR_NEUTRAL);
        ModSettingsRequest.InputData input = new ModSettingsRequest.InputData(
                ModSettingsRequest.Action.APPLY_MAX_ORDER_VOLUME_TO_ALL_MARKETS, "");
        AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.MOD_SETTINGS_REQUEST, input)
                .whenComplete((output, error) -> Minecraft.getInstance().execute(() -> {
                    if (error != null || output == null)
                        setStatus(Texts.STATUS_OUTCOME_UNKNOWN.getString(), STATUS_COLOR_ERROR); // nothing resent
                    else if (output.success())
                        setStatus(Component.translatable(Texts.APPLY_ALL_MAX_ORDER_DONE, output.message(),
                                String.valueOf(factor)).getString(), STATUS_COLOR_OK);
                    else
                        setStatus(failureText(output.message()), STATUS_COLOR_ERROR);
                }));
    }

    /** The server's failure reasons ({@link ModSettingsRequest#REASON}) in the client's language. */
    private static String failureText(String message) {
        if (message == null || message.isEmpty()) return Texts.STATUS_FAILED.getString();
        List<String> reasons = new ArrayList<>();
        for (String line : message.split("\n")) {
            String[] parts = line.split(String.valueOf(ModSettingsRequest.ARGUMENT));
            reasons.add(parts[0].startsWith(ModSettingsRequest.REASON)
                    ? Component.translatable(parts[0], (Object[]) java.util.Arrays.copyOfRange(parts, 1, parts.length)).getString()
                    : line);
        }
        return String.join("; ", reasons);
    }

    /** Writes all working-copy values into their editor widgets. */
    private void refreshFields() {
        for (FieldBinding binding : bindings)
            binding.loadFromSetting();
    }

    /** T-219: polls the fields every tick (catches typing, Defaults and the item picker alike). */
    @Override
    public void tick() {
        super.tick();
        applyButton.setUnsaved(hasUnsavedChanges());
        // T-243: "use preset prices" only applies while the emerald replacement is on. Greyed out
        // otherwise; its value is kept and the tooltip still explains it.
        if (replaceEmeraldsCheckBox != null && usePresetPricesCheckBox != null)
            usePresetPricesCheckBox.setInteractive(replaceEmeraldsCheckBox.isChecked());
    }

    /**
     * T-219: whether any editor differs from the last loaded/applied value. Reverting every
     * field by hand makes this false again.
     *
     * @return true if Apply would send something that is not saved on the master yet
     */
    private boolean hasUnsavedChanges() {
        if (savedEditorValues.size() != editorValues.size())
            return false; // not loaded yet
        for (int i = 0; i < editorValues.size(); i++) {
            Object current = editorValues.get(i).get();
            Object saved = savedEditorValues.get(i);
            boolean same = current instanceof ItemStack a && saved instanceof ItemStack b
                    ? ItemStack.isSameItemSameComponents(a, b) // ItemStack has no equals()
                    : Objects.equals(current, saved);
            if (!same)
                return true;
        }
        return false;
    }

    /** @return true once the settings of the master are shown (GUI tests) */
    public boolean isLoaded() {
        return loadedCurrency != null && applyButton.isClickable();
    }

    /** @return the status line (GUI tests) */
    public String getStatusText() {
        return statusLabel.getText();
    }

    /** @return the "Defaults" button (GUI tests) */
    public Button getDefaultsButton() {
        return defaultsButton;
    }

    /** @return the Investment section; its check box is Investment.ENABLED (GUI tests) */
    public FeatureToggleSection getInvestmentSection() {
        return investmentSection;
    }

    /** @return the "Investment settings" button (GUI tests) */
    public Button getInvestmentButton() {
        return investmentButton;
    }

    /** @return the scrolling list of all settings (GUI tests) */
    public ListView getSettingsList() {
        return settingsList.getListView();
    }

    /** @return the settings list with its search box (GUI tests) */
    public SettingsList getSettings() {
        return settingsList;
    }

    /** @return the row of "Group.SETTING_NAME" (GUI tests) */
    public GuiElement getRow(String key) {
        return rows.get(key);
    }

    /** @return the text box of "Group.SETTING_NAME", or null if it has none (GUI tests) */
    public TextBox getTextBox(String key) {
        SettingRow row = rows.get(key);
        return row == null ? null : row.textBox;
    }

    /** @return true if Save would send something that is not saved on the master yet */
    public boolean isDirty() {
        return hasUnsavedChanges();
    }

    /** @return the Apply button (GUI tests) */
    public ApplyButton getApplyButton() {
        return applyButton;
    }

    /**
     * The settings can be edited and saved only once the master's values are shown. Before that (still loading, or
     * the request refused or unanswered) the list is hidden: empty boxes must not look like settings, and saving
     * them would overwrite the real ones. The status line says why.
     */
    private void showLoaded() {
        boolean loaded = !savedEditorValues.isEmpty();
        settingsList.setEnabled(loaded);
        defaultsButton.setClickable(loaded);
        defaultsButton.setInteractive(loaded);
        setApplyEnabled(loaded);
    }

    private void setApplyEnabled(boolean enabled) {
        applyButton.setClickable(enabled);
        applyButton.setInteractive(enabled); // SM-550: greyed, with the reason
    }

    private void setStatus(String text, int color) {
        statusLabel.setText(text);
        statusLabel.setTextColor(color);
    }

    /** Formats a float without trailing zeros ("0.8" instead of "0.8000"). */
    private static String formatFloat(float value) {
        String s = String.format(Locale.ROOT, "%.4f", value);
        s = s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
        return s;
    }
}
