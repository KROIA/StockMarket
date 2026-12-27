package net.kroia.stockmarket.screen.investment;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ClientPlayerUtilities;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.layout.LayoutGrid;
import net.kroia.stockmarket.investment.IndexTrading;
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
    /** SM-466: the icons of the Indices side; {@link #buttons} are the items. */
    private final List<Marked> indexButtons = new ArrayList<>();
    private final Button itemsBtn, indicesBtn;
    /** SM-466: the Indices side is shown. */
    private boolean indices;

    InvestmentMarketList(InvestmentTradeView view)
    {
        this.view = view;
        setEnableBackground(true);
        itemsBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("index.switch_items"), () -> setIndices(false)), "switch_items");
        indicesBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("index.switch_indices"), () -> setIndices(true)), "switch_indices");
        InvestmentUi.select(itemsBtn, true);
        InvestmentUi.select(indicesBtn, false);
        addChild(itemsBtn);
        addChild(indicesBtn);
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

    /** SM-466: switches between the item markets and the indices. */
    private void setIndices(boolean indices)
    {
        this.indices = indices;
        InvestmentUi.select(itemsBtn, !indices);
        InvestmentUi.select(indicesBtn, indices);
        applyFilter();
    }

    /** @return the item markets of the list, in display order (indices are not part of it) */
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
        indexButtons.clear();
        for (IndexTrading.Info info : InvestmentIndices.list())
            indexButtons.add(new Marked(IndexTrading.key(info.def().id), InvestmentIndices.iconStack(info.def()), info.def().name,
                    () -> InvestmentIndices.legsTooltip(info.def())));
        applyFilter();
        refreshMarkers();
    }

    /** Updates the selection, position and close-only markers. */
    void refreshMarkers()
    {
        ItemID selected = view.itemID();
        List<Marked> all = new ArrayList<>(buttons);
        all.addAll(indexButtons);
        for (Marked b : all)
        {
            b.setSelected(b.getMarketID().equals(selected));
            InvestmentSnapshot.Item i = view.itemOf(b.getMarketID());
            b.held = i != null && (i.size() != 0 || !i.orders().isEmpty() || i.isolatedBalance() > 0);
            b.closeOnly = view.isCloseOnly(b.getMarketID());
        }
    }

    private void applyFilter()
    {
        // SM-528: "no indices" only when there are none (a filter without a match is not that)
        hint.setText(!indices ? InvestmentUi.tr("market_list.no_shares")
                : indexButtons.isEmpty() ? InvestmentUi.tr("index.list_hint") : "");
        grid.removeChilds();
        String filter = search.getText().toLowerCase(Locale.ROOT).trim();
        for (Marked b : indices ? indexButtons : buttons)
            if (filter.isEmpty()
                    || b.label.toLowerCase(Locale.ROOT).contains(filter)
                    || (!indices && ClientPlayerUtilities.getItemDisplayText(b.getItemStack()).toLowerCase(Locale.ROOT).contains(filter)))
                grid.addChild(b);
    }

    @Override
    protected void render() {}

    @Override
    protected void layoutChanged()
    {
        int p = 2, w = getWidth();
        itemsBtn.setBounds(p, p, (w - 3 * p) / 2, 11);
        indicesBtn.setBounds(itemsBtn.getRight() + p, p, w - 3 * p - itemsBtn.getWidth(), 11);
        search.setBounds(p, itemsBtn.getBottom() + p, w - 2 * p, 12);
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
        /** Name used by the search box. */
        final String label;

        Marked(ItemID id)
        {
            this(id, ClientMarketManager.marketStack(id), ClientMarketManager.marketStack(id).getHoverName().getString(), () -> ClientMarketManager.marketStack(id).getHoverName().getString());
        }

        /** SM-466: an index icon; {@code tip} gives the name (items) or the name and one line per leg (indices). */
        Marked(ItemID id, net.minecraft.world.item.ItemStack stack, String label, java.util.function.Supplier<String> tip)
        {
            super(stack, id, view::showMarket, null);
            this.label = label;
            if (InvestmentIndices.isIndex(id)) setShowTooltip(false); // an index icon is only a stand-in for the hover text below
            setHoverTooltipSupplier(() -> tip.get()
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
