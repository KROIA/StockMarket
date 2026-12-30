package net.kroia.stockmarket.screen.index;

import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.ItemSelectionView;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.layered.LayeredLookRegistry;
import net.kroia.modutilities.layered.client.LayeredLookEditor;
import net.kroia.modutilities.layered.client.LayeredLookEditorScreen;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.minecraft.item.StockMarketItems;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;

import java.util.function.Consumer;

/**
 * SM-465 (frame 4.3, I18): opens the shared layered icon editor of ModUtilities for an index icon, with the extra tab
 * "Game item" (use the icon of any game item instead). OK of the layer tab stores the layered look; "Use as icon" of the
 * game item tab stores {@code item:<name>}. Both go to the callback as icon text (see {@link IndexIcons}).
 */
public final class IndexIconEditor {
    private IndexIconEditor() {}

    /**
     * Opens the editor.
     *
     * @param parent  screen to return to
     * @param current the current icon text (the layers start from it)
     * @param onIcon  receives the new icon text after the editor closed
     */
    public static void open(Screen parent, String current, Consumer<String> onIcon) {
        ItemStack[] picked = {ItemStack.EMPTY};
        Frame tab = new Frame() {
            private final ItemView shown = new ItemView();
            private final ItemSelectionView picker = new ItemSelectionView(s -> { picked[0] = s; shown.setItemStack(s); });
            private final Label label = new Label(IndexClient.tr("icon.game_item"));
            private final Button use = IndexClient.tip(new Button(IndexClient.tr("icon.use_item"), () -> {
                if (picked[0].isEmpty()) return;
                onIcon.accept(IndexIcons.encode(picked[0].getItem()));
                ClientCompat.setScreen(parent);
            }), "icon.use_item.tooltip");
            {
                setEnableBackground(false);
                addChild(picker);
                addChild(shown);
                addChild(label);
                addChild(use);
            }

            @Override
            protected void layoutChanged() {
                int w = getWidth(), h = getHeight();
                label.setBounds(2, 2, 100, 14);
                shown.setBounds(w - 90 - 18, 2, 16, 16);
                use.setBounds(w - 88, 2, 86, 16);
                picker.setBounds(2, 20, w - 4, h - 22);
            }
        };
        tab.setSize(LayeredLookEditor.WIDTH, LayeredLookEditor.HEIGHT);
        ClientCompat.setScreen(new LayeredLookEditorScreen(parent, StockMarketItems.INDEX_ITEM.get(), IndexIcons.lookOf(current),
                LayeredLookRegistry.symbols(StockMarketMod.MOD_ID),
                new LayeredLookEditor.ExtraTab(IndexClient.tr("icon.tab_game_item"), tab, true /* own Use button, no OK */),
                false, look -> onIcon.accept(IndexIcons.encode(look))));
    }
}
