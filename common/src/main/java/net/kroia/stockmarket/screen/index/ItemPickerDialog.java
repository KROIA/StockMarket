package net.kroia.stockmarket.screen.index;

import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.ItemSelectionView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.world.item.ItemStack;

import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * SM-465 (frame 4.2): item picker of "+ Add item" in the Create Index tab. Same picker as the market creation screen
 * (search field and item grid). An item that is already a leg is refused with a note; items without a market can be
 * added, the editor marks them as "missing".
 */
public class ItemPickerDialog extends IndexDialog {
    private final ItemSelectionView picker;
    private final Label note;
    private final Button close;

    /**
     * @param parent    the screen to return to
     * @param alreadyIn tells whether this exact stack (item + components, SM-506) is already in the index
     * @param onPick    called on the render thread with the chosen item; the dialog closes first
     */
    public ItemPickerDialog(StockMarketGuiScreen parent, Predicate<ItemStack> alreadyIn, Consumer<ItemStack> onPick) {
        this(parent, alreadyIn, onPick, IndexClient.tr("picker.title"), IndexClient.tr("picker.note"), IndexClient.tr("picker.already"));
    }

    /**
     * SM-504: same picker with its own texts (the Create Markets tab reuses it to pick an item for "Create manually").
     *
     * @param title      dialog title
     * @param noteText   hint under the picker
     * @param alreadyText shown instead of picking when {@code alreadyIn} refuses the item
     */
    public ItemPickerDialog(StockMarketGuiScreen parent, Predicate<ItemStack> alreadyIn, Consumer<ItemStack> onPick,
                            String title, String noteText, String alreadyText) {
        super(title, parent, 640, 460);
        note = new Label(noteText);
        picker = IndexClient.tip(new ItemSelectionView(stack -> {
            if (alreadyIn.test(stack)) { note.setText(alreadyText); return; }
            onClose();
            onPick.accept(stack);
        }), "picker.search.tooltip");
        close = IndexClient.tip(new Button(IndexClient.tr("close"), this::onClose), "picker.close.tooltip");
        panel.addChild(picker);
        panel.addChild(note);
        panel.addChild(close);
    }

    @Override
    protected String helpAnchor() { return "add-item"; }

    @Override
    protected void layoutContent(int w, int h) {
        int y = contentTop();
        picker.setBounds(P, y, w - 2 * P, h - y - 2 * EH - 3 * S);
        note.setBounds(P, picker.getBottom() + S, w - 2 * P, EH);
        close.setBounds(w - P - 120, h - P - EH, 120, EH);
    }
}
