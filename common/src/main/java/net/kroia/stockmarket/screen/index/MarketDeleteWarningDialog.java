package net.kroia.stockmarket.screen.index;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.util.StockMarketGuiScreen;

import java.util.List;

/**
 * SM-465 (frame 4.5, I13): shown instead of the normal confirmation when the market to delete is a leg of indices.
 * Lists them; Yes deletes the market (the server then closes their positions at the last prices, cancels their orders
 * and retires them), No leaves everything as it is.
 */
public class MarketDeleteWarningDialog extends IndexDialog {
    private final ItemID market;
    private final Runnable onDeleted;
    private final List<IndexTrading.Info> indices;
    private final Label[] lines = new Label[3];
    private final List<ItemView> icons = new java.util.ArrayList<>();
    private final List<Label> names = new java.util.ArrayList<>();
    private final Label status = new Label("");
    private final Button yes, no;

    /**
     * @param parent    the screen to return to
     * @param market    the market to delete
     * @param indices   the indices that contain the market's item
     * @param onDeleted called on the render thread after the market was deleted
     */
    public MarketDeleteWarningDialog(StockMarketGuiScreen parent, ItemID market, List<IndexTrading.Info> indices, Runnable onDeleted) {
        super(IndexClient.tr("market_delete.title", market.getStack().getHoverName().getString()), parent, 520, 130 + indices.size() * 20 + 70);
        this.market = market;
        this.onDeleted = onDeleted;
        this.indices = indices;
        lines[0] = new Label(IndexClient.tr("market_delete.contained"));
        lines[1] = new Label(IndexClient.tr("market_delete.effect1"));
        lines[2] = new Label(IndexClient.tr("market_delete.effect2"));
        for (Label l : lines) panel.addChild(l);
        status.setTextColor(0xFFFF6060);
        panel.addChild(status);
        for (IndexTrading.Info i : indices) {
            icons.add(new ItemView(IndexIcons.stackFor(i.def())));
            names.add(new Label(i.def().name));
            panel.addChild(icons.get(icons.size() - 1));
            panel.addChild(names.get(names.size() - 1));
        }
        yes = IndexClient.tip(new Button(IndexClient.tr("yes"), this::onYes), "market_delete.yes.tooltip");
        yes.setBackgroundColor(0xFFe8711c);
        yes.setHoverColor(0xFFe04c12);
        yes.setPressedColor(0xFFe04c12);
        no = IndexClient.tip(new Button(IndexClient.tr("no"), this::onClose), "market_delete.no.tooltip");
        panel.addChild(yes);
        panel.addChild(no);
    }

    @Override
    protected void layoutContent(int w, int h) {
        int y = contentTop();
        lines[0].setBounds(P, y, w - 2 * P, EH);
        y += EH + S;
        for (int i = 0; i < indices.size(); i++, y += 20) {
            ItemView icon = icons.get(i);
            Label name = names.get(i);
            icon.setBounds(2 * P, y, ItemView.DEFAULT_WIDTH, ItemView.DEFAULT_WIDTH);
            name.setBounds(2 * P + ItemView.DEFAULT_WIDTH + S, y, w - 4 * P - ItemView.DEFAULT_WIDTH, EH);
        }
        y += S;
        lines[1].setBounds(P, y, w - 2 * P, EH);
        lines[2].setBounds(P, y + EH, w - 2 * P, EH);
        status.setBounds(P, y + 2 * EH + S, w - 2 * P, EH);
        int bw = (w - 2 * P - S) / 2;
        yes.setBounds(P, h - P - EH, bw, EH);
        no.setBounds(P + bw + S, h - P - EH, bw, EH);
    }

    private void onYes() {
        yes.setClickable(false);
        getMarketManager().requestDeleteMarket(market).whenComplete((ok, err) -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
            if (err == null && Boolean.TRUE.equals(ok)) { onClose(); onDeleted.run(); }
            else { yes.setClickable(true); status.setText(IndexClient.tr("no_answer")); }
        }));
    }
}
