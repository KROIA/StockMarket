package net.kroia.stockmarket.screen.index;

import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.networking.request.IndexAdminRequest;
import net.kroia.stockmarket.screen.uiElements.WrappedText;
import net.kroia.stockmarket.util.StockMarketGuiScreen;

import java.util.List;

/**
 * SM-465 (frame 4.4, I12): confirmation before an index is retired. The server closes its positions at the last
 * prices without an order and cancels its orders; the index cannot be restored.
 */
public class IndexDeleteDialog extends IndexDialog {
    private final IndexTrading.Info info;
    private final Runnable onDeleted;
    private final ItemView icon;
    private final WrappedText effect = new WrappedText(IndexClient.tr("delete.line1") + " " + IndexClient.tr("delete.line2"));
    private final WrappedText irreversible = new WrappedText(IndexClient.tr("delete.line3"));
    private final Label counts = new Label("");
    private final Label status = new Label("");
    private final Button yes, no;

    /**
     * @param parent    the screen to return to
     * @param info      the index to retire
     * @param onDeleted called on the render thread after the server retired the index
     */
    public IndexDeleteDialog(StockMarketGuiScreen parent, IndexTrading.Info info, Runnable onDeleted) {
        super(IndexClient.tr("delete.title", info.def().name), parent, 460, 195);
        this.info = info;
        this.onDeleted = onDeleted;
        icon = new ItemView(IndexIcons.stackFor(info.def()));
        panel.addChild(icon);
        panel.addChild(effect);
        panel.addChild(irreversible);
        counts.setTextColor(GuiColors.WARNING_TEXT);
        panel.addChild(counts);
        IndexClient.onMain(IndexClient.stats(info.def().id), list -> {
            if (list != null && !list.isEmpty())
                counts.setText(IndexClient.tr("delete.counts", list.get(0).positions(), list.get(0).orders()));
        });
        status.setTextColor(GuiColors.ERROR_TEXT);
        panel.addChild(status);
        yes = IndexClient.tip(new Button(IndexClient.tr("delete.action"), this::onYes), "delete.action.tooltip");
        GuiColors.setButtonColor(yes, GuiColors.DANGER);
        no = new Button(IndexClient.tr("cancel"), this::onClose);
        panel.addChild(yes);
        panel.addChild(no);
    }

    @Override
    protected String helpAnchor() { return "retire-index"; }

    @Override
    protected void layoutContent(int w, int h) {
        int y = contentTop();
        icon.setBounds(P, y, ItemView.DEFAULT_WIDTH, ItemView.DEFAULT_WIDTH);
        int textX = P + ItemView.DEFAULT_WIDTH + S;
        y += effect.place(textX, y, w - textX - P);
        y += irreversible.place(textX, y, w - textX - P);
        counts.setBounds(P, y + S, w - 2 * P, EH);
        status.setBounds(P, counts.getBottom(), w - 2 * P, EH);
        // SM-550: action left, Cancel right, both right-aligned
        int bw = Math.max(60, Math.max(yes.getTextWidth(yes.getText()), no.getTextWidth(no.getText())) + 10);
        no.setBounds(w - P - bw, h - P - EH, bw, EH);
        yes.setBounds(w - P - 2 * bw - S, h - P - EH, bw, EH);
    }

    private void onYes() {
        yes.setClickable(false);
        IndexClient.onMain(IndexClient.admin(new IndexAdminRequest.InputData(IndexAdminRequest.Kind.RETIRE, info.def().id, "", "",
                List.of(), List.of(), false)), out -> {
            if (out != null && out.success()) { onClose(); onDeleted.run(); }
            else {
                yes.setClickable(true);
                status.setText(out == null ? IndexClient.tr("no_answer") : IndexClient.problemText(out.problem()) + " " + out.message());
            }
        });
    }
}
