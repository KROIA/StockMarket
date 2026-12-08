package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.screen.uiElements.MarketItemButton;
import net.kroia.stockmarket.util.StockMarketGuiElement;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SM-440: the market list of the investment trade view: a search box and an icon grid of every market that can be
 * traded with an investment account (company shares are not listed). An orange corner marks items the account holds
 * something in, a red cross marks markets learned to be close-only.
 */
public class InvestmentMarketList extends StockMarketGuiElement
{
    private final InvestmentTradeView view;
    private final TextBox search = new TextBox();
    private final VerticalListView grid = new VerticalListView();
    private final LayoutGrid gridLayout = new LayoutGrid(0, 0, false, false, 0, 1, Alignment.TOP);
    private final Label hint = InvestmentUi.label(InvestmentUi.tr("market_list.no_shares"));
    private final List<Marked> buttons = new ArrayList<>();

    InvestmentMarketList(InvestmentTradeView view)
    {
        this.view = view;
        setEnableBackground(true);
        search.setTextFontScale(0.7f);
        search.setMaxChars(40);
        search.setOnTextChanged(t -> applyFilter());
        InvestmentUi.tip(search, "search");
        grid.setLayout(gridLayout);
        hint.setTextFontScale(0.6f);
        hint.setTextColor(InvestmentUi.TEXT_DIM);
        addChild(search);
        addChild(grid);
        addChild(hint);
    }

    /** @return the markets of the list, in display order */
    List<ItemID> listedMarkets()
    {
        List<ItemID> out = new ArrayList<>();
        for (Marked b : buttons) out.add(b.getMarketID());
        return out;
    }

    /** Rebuilds the icons from the client's market list. */
    void rebuild()
    {
        buttons.clear();
        List<ItemID> ids = new ArrayList<>();
        for (ItemID id : getAvailableMarkets())
            if (view.isListed(id)) ids.add(id);
        ids.sort(MARKET_TYPE_COMPARATOR);
        for (ItemID id : ids)
            buttons.add(new Marked(id));
        applyFilter();
        refreshMarkers();
    }

    /** Updates the selection, position and close-only markers. */
    void refreshMarkers()
    {
        ItemID selected = view.itemID();
        for (Marked b : buttons)
        {
            b.setSelected(b.getMarketID().equals(selected));
            InvestmentSnapshot.Item i = view.itemOf(b.getMarketID());
            b.held = i != null && (i.size() != 0 || !i.orders().isEmpty() || i.isolatedBalance() > 0);
            b.closeOnly = view.isCloseOnly(b.getMarketID());
        }
    }

    private void applyFilter()
    {
        grid.removeChilds();
        String filter = search.getText().toLowerCase(Locale.ROOT).trim();
        for (Marked b : buttons)
            if (filter.isEmpty()
                    || b.getItemStack().getHoverName().getString().toLowerCase(Locale.ROOT).contains(filter)
                    || ClientPlayerUtilities.getItemDisplayText(b.getItemStack()).toLowerCase(Locale.ROOT).contains(filter))
                grid.addChild(b);
    }

    @Override
    protected void render() {}

    @Override
    protected void layoutChanged()
    {
        int p = 2, w = getWidth();
        search.setBounds(p, p, w - 2 * p, 12);
        int hintH = 9;
        grid.setBounds(p, search.getBottom() + p, w - 2 * p, Math.max(0, getHeight() - search.getBottom() - 2 * p - hintH));
        hint.setBounds(p, grid.getBottom(), w - 2 * p, hintH);
        int cw = grid.getContainerWidth();
        if (cw > 0) gridLayout.columns = Math.max(1, cw / ItemView.DEFAULT_WIDTH);
    }

    /** The reused market icon with the two markers of the design. */
    private final class Marked extends MarketItemButton
    {
        boolean held, closeOnly;

        Marked(ItemID id)
        {
            super(id.getStack(), id, view::showMarket, null);
            setHoverTooltipSupplier(() -> getItemStack().getHoverName().getString()
                    + (held ? "\n" + InvestmentUi.tr("market_list.held") : "")
                    + (closeOnly ? "\n" + InvestmentUi.tr("market_list.close_only") : ""));
            setHoverTooltipFontScale(hoverToolTipFontSize);
        }

        @Override
        protected void render()
        {
            super.render();
            int w = getWidth(), h = getHeight();
            var graphics = getGraphics();
            graphics.pushPose();
            graphics.translate(0, 0, 200); // above the item icon, like the close button of MarketItemButton
            if (held) // orange corner, top left
                for (int k = 0; k < 5; k++) drawRect(0, k, 5 - k, 1, InvestmentChartOverlay.MARGIN_CALL);
            if (closeOnly)
                StockMarketGuiElement.drawXMark(this, w - 7, h - 7, 7, 7, 1, 1.0f, InvestmentChartOverlay.LIQUIDATION);
            graphics.popPose();
        }
    }
}
