package net.kroia.stockmarket.screen.index;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * SM-465 (design frame 4): base of the admin dialogs of the index screens. A centered panel with a title and a "?"
 * button at the top right that opens the wiki page. Subclasses put their elements into {@link #panel} and place them in
 * {@link #layoutContent(int, int)}; {@link #onClose()} returns to the screen below.
 */
public abstract class IndexDialog extends StockMarketGuiScreen {
    protected static final int P = StockMarketGuiElement.padding;
    protected static final int S = StockMarketGuiElement.spacing;
    protected static final int EH = StockMarketGuiElement.defaultElementHeight;

    /** The dialog panel; children are placed relative to its top left corner. */
    protected final Frame panel = new Frame();
    protected final Label titleLabel;
    private final Button helpButton;
    private final StockMarketGuiScreen below;
    private final int panelWidth;
    private final int panelHeight;

    /**
     * @param title  dialog title
     * @param parent the screen to return to (it is also told about market changes while the dialog is open)
     * @param width  panel width in pixels
     * @param height panel height in pixels
     */
    protected IndexDialog(String title, StockMarketGuiScreen parent, int width, int height) {
        super(Component.literal(title), parent);
        this.below = parent;
        this.panelWidth = width;
        this.panelHeight = height;
        panel.setBackgroundColor(0xFF2B2B2B);
        panel.setOutlineColor(0xFF8A8A8A);
        panel.setEnableOutline(true);
        titleLabel = new Label(title);
        titleLabel.setAlignment(Label.Alignment.CENTER);
        helpButton = IndexClient.tip(new Button("?", () -> IndexClient.openWiki(helpAnchor())), "help.tooltip");
        panel.addChild(titleLabel);
        panel.addChild(helpButton);
        addElement(panel);
    }

    /**
     * Places the content below the title row.
     *
     * @param w panel width
     * @param h panel height
     */
    protected abstract void layoutContent(int w, int h);

    /** @return the anchor on the docs page of the index screens that explains this dialog */
    protected abstract String helpAnchor();

    /** @return the y where the content starts (below the title row) */
    protected int contentTop() { return P + EH + S; }

    @Override
    protected void updateLayout(Gui gui) {
        int w = Math.min(panelWidth, getWidth() - 2 * P);
        int h = Math.min(panelHeight, getHeight() - 2 * P);
        panel.setBounds((getWidth() - w) / 2, (getHeight() - h) / 2, w, h);
        titleLabel.setBounds(P + EH, P, w - 2 * (P + EH), EH);
        helpButton.setBounds(w - P - EH, P, EH, EH);
        layoutContent(w, h);
    }

    @Override
    public void onMarketRemoved(ItemID marketID) { below.onMarketRemoved(marketID); }

    @Override
    public void onMarketsChanged(MarketChangedPacket.Kind kind, @Nullable ItemID marketID) { below.onMarketsChanged(kind, marketID); }
}
