package net.kroia.stockmarket.screen.custom;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;
import net.kroia.stockmarket.networking.entity.UpdateDisplayViewportPacket;
import net.kroia.stockmarket.screen.widgets.DisplayCandlestickChart;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
//import net.minecraft.client.gui.GuiGraphics; // mc<=1.21.11
import net.minecraft.client.gui.GuiGraphicsExtractor; // mc>=26.1
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Fullscreen chart screen opened from a configured display block.
 * Creates its own chart connected to the same market and using the same
 * display-specific viewport key. On close, writes the viewport state
 * back to the block entity so the display surface reflects the changes.
 * SM-360: a "Configure Display" button (top right) opens the display's setup
 * to change its market.
 */
public class DisplayChartScreen extends StockMarketGuiScreen {

    private final BlockPos controllerPos;
    private final ItemID itemID;
    private final ItemID secondItemID;
    private final long blockKey;
    private DisplayCandlestickChart chart;
    /** SM-360: opens the display's setup (DisplayConfigScreen) with the current market preselected. */
    private final Button configureButton;
    /** SM-420: auto-scale Y toggle; only exists in this opened view, never on the block face. */
    private final CheckBox autoScaleBox;

    public DisplayChartScreen(BlockPos controllerPos, ItemID itemID, ItemID secondItemID, long blockKey, CompoundTag initialViewport) {
        super(Component.translatable("gui.stockmarket.display_config_screen.price_chart"));
        this.controllerPos = controllerPos;
        this.itemID = itemID;
        this.secondItemID = secondItemID;
        this.blockKey = blockKey;

        chart = new DisplayCandlestickChart(itemID, secondItemID, blockKey);
        if (initialViewport != null && !initialViewport.isEmpty()) {
            chart.setInitialViewport(initialViewport);
        }
        addElement(chart);

        // SM-420: the setting rides in the viewport tag, so it is saved/synced with the existing viewport path
        autoScaleBox = new CheckBox(Component.translatable("gui.stockmarket.display_chart_screen.auto_scale_y").getString());
        // the chart applies the tag only once connected, so read the stored flag from the tag
        StockMarketDisplayBlockEntity be0 = displayShowingThisMarket();
        boolean startAutoScale = be0 != null ? be0.isAutoScaleY() : initialViewport != null && initialViewport.contains("autoScaleY")
                && net.kroia.modutilities.NbtCompat.getBoolean(initialViewport, "autoScaleY");
        autoScaleBox.setChecked(startAutoScale);
        chart.setAutoScaleY(startAutoScale);
        autoScaleBox.setHoverTooltipSupplier(() -> Component.translatable("gui.stockmarket.display_chart_screen.auto_scale_y.tooltip").getString());
        autoScaleBox.setOnStateChanged(on -> {
            chart.setAutoScaleY(on);
            // apply to the block now (client copy + server) so its face follows the toggle
            syncViewportToDisplay();
            if (displayShowingThisMarket() != null)
                UpdateDisplayViewportPacket.sendToServer(controllerPos, chart.getViewportState());
        });
        addElement(autoScaleBox);

        configureButton = new Button(Component.translatable("gui.stockmarket.display_config_screen.title").getString(), () -> {
            saveViewAndDisconnect();
            ClientCompat.setScreen(new DisplayConfigScreen(controllerPos,
                    StockMarketDisplayBlockEntity.DisplayType.PRICE_CHART, itemID, secondItemID));
        });
        addElement(configureButton);
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = 4;
        int buttonH = 18;
        int buttonW = configureButton.getTextWidth(configureButton.getText()) + 16;
        // top-right strip for the button, chart below it
        configureButton.setBounds(getWidth() - p - buttonW, p, buttonW, buttonH);
        autoScaleBox.setBounds(p, p, Math.max(120, autoScaleBox.getTextWidth(autoScaleBox.getText()) + 24), buttonH);
        int chartY = p + buttonH + p;
        chart.setBounds(p, chartY, getWidth() - p * 2, getHeight() - chartY - p);
    }

    @Override
    //public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) { // mc<=1.21.11
    public void render(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) { // mc>=26.1
        super.render(guiGraphics, mouseX, mouseY, partialTick);
        syncViewportToDisplay();
    }

    @Override
    public void onClose() {
        saveViewAndDisconnect();
        super.onClose();
    }

    /**
     * Writes this chart's view back to the display (client copy and server) and disconnects the chart. Used on
     * close and before switching to the setup screen (setScreen to another screen skips onClose).
     */
    private void saveViewAndDisconnect() {
        if (chart != null) {
            // SM-364: skip the write-back once the display shows another market (re-pointed meanwhile,
            // e.g. by another player), or this market's view would hide the new market's candles.
            if (displayShowingThisMarket() != null) {
                syncViewportToDisplay();
                // Send viewport to server for NBT persistence
                UpdateDisplayViewportPacket.sendToServer(controllerPos, chart.getViewportState());
            }
            chart.disconnect();
        }
    }

    private void syncViewportToDisplay() {
        StockMarketDisplayBlockEntity entity = displayShowingThisMarket();
        if (entity != null) {
            entity.applyViewport(chart.getViewportState());
        }
    }

    /**
     * @return the client's display controller at {@link #controllerPos} if it still shows this screen's
     *         market (and pair), else null (no chart, no world, no display there, or another market)
     */
    private @Nullable StockMarketDisplayBlockEntity displayShowingThisMarket() {
        if (chart == null) return null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        BlockEntity be = mc.level.getBlockEntity(controllerPos);
        if (be instanceof StockMarketDisplayBlockEntity entity
                && Objects.equals(entity.getSelectedItemID(), itemID)
                && Objects.equals(entity.getSecondItemID(), secondItemID)) {
            return entity;
        }
        return null;
    }
}
