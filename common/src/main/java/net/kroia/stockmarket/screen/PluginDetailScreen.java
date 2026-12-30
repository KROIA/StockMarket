package net.kroia.stockmarket.screen;

import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.pluginsystem.plugin.core.PluginSyncData;
import net.kroia.stockmarket.pluginsystem.screen.PluginGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.network.chat.Component;


/**
 * Dedicated screen for a single plugin that needs a full custom view.
 * Shows the plugin name and description at the top, with the
 * PluginGuiElement filling the remaining space below.
 */
public class PluginDetailScreen extends StockMarketGuiScreen {

    private static class Texts {
        private static final String PREFIX = "gui." + StockMarketMod.MOD_ID + ".plugin_detail_screen.";
        private static final Component TITLE = Component.translatable(PREFIX + "title");
    }

    private final PluginSyncData pluginData;
    private final Label titleLabel;
    private final CloseButton closeButton;
    private final Label descriptionLabel;
    @SuppressWarnings("rawtypes")
    private final PluginGuiElement pluginGuiElement;

    /**
     * Creates a plugin detail screen for the given plugin.
     *
     * @param parent          the parent screen to return to on close
     * @param pluginData      the plugin sync data containing name and description
     * @param pluginGuiElement the plugin's GUI element to display
     */
    @SuppressWarnings("rawtypes")
    public PluginDetailScreen(StockMarketGuiScreen parent, PluginSyncData pluginData, PluginGuiElement pluginGuiElement) {
        // Parent goes to the GuiScreen base so its onClose() returns to it and restores
        // the cursor. Closing with a null parent and then calling setScreen(parent)
        // re-grabs/releases the mouse, which re-centers the cursor.
        super(Texts.TITLE, parent);
        this.pluginData = pluginData;
        this.pluginGuiElement = pluginGuiElement;

        // SM-550: title top left, close button top right
        titleLabel = new Label(Texts.TITLE.getString() + " - " + pluginData.getName());
        titleLabel.setAlignment(Label.Alignment.LEFT);
        closeButton = new CloseButton(this::onClose);

        descriptionLabel = new Label(net.kroia.stockmarket.pluginsystem.registry.PluginRegistry.displayDescription(
                pluginData.getPluginTypeID(), pluginData.getDescription())); // SM-377

        addElement(titleLabel);
        addElement(closeButton);
        addElement(descriptionLabel);
        addElement(pluginGuiElement);
    }

    @Override
    public void onClose() {
        PluginGuiElement.guardUnsaved(this, java.util.Collections.singletonList((PluginGuiElement<?, ?>) pluginGuiElement), this::closeNow); // SM-550
    }

    private void closeNow() {
        if (pluginGuiElement != null) {
            pluginGuiElement.stopDataStream();
        }
        super.onClose(); // returns to the parent (base class) with the cursor preserved
    }

    @Override
    protected void updateLayout(Gui gui) {
        int p = StockMarketGuiElement.padding;
        int s = StockMarketGuiElement.spacing;
        int w = getWidth() - 2 * p;
        int eh = StockMarketGuiElement.defaultElementHeight;

        closeButton.setBounds(p + w - eh, p, eh, eh);
        titleLabel.setBounds(p, p, w - eh - s, eh);
        descriptionLabel.setBounds(p, titleLabel.getBottom() + s, w, eh);
        // PluginGuiElement fills remaining space
        int guiTop = descriptionLabel.getBottom() + s;
        pluginGuiElement.setBounds(p, guiTop, w, getHeight() - guiTop - p);
    }
}
