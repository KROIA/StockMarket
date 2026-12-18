package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import org.jetbrains.annotations.Nullable;

/**
 * SM-486: content of the "Investments" root tab of the trade screen: the {@link InvestmentTradeView} (market list,
 * chart, order panel) and the {@link InvestmentPortfolioView}, switched by a {@link TabElement} (like the root tabs). Replaces the standalone
 * investment screen. Its account stream and price subscription run only between {@link #activate} and
 * {@link #deactivate}; the host calls them when the root tab is selected / left / the screen closes.
 */
public class InvestmentTab extends StockMarketGuiElement
{
    private static final int SWITCH_H = 16;

    private final InvestmentTradeView view = new InvestmentTradeView();
    private final InvestmentPortfolioView portfolio = new InvestmentPortfolioView(view);
    /** SM-507: tab 0 = Portfolio, tab 1 = Trade (a real tab element; the unselected view is removed from the tree). */
    private final TabElement tabs = new TabElement();
    /** SM-497: the reason of the last refused request, shown for a few seconds next to the sub-tab buttons. */
    private final Label status = InvestmentUi.label("");
    /** SM-497: the sub-tab the player last picked with the buttons, kept while the client runs. */
    private static Boolean rememberedPortfolio = null; // SM-514: null = none this session, the saved preference decides
    private boolean active = false;
    /** SM-507: the tab last seen by {@link #render}; a change not caused by {@link #showPortfolio} is the player's pick. */
    private int lastTab = -1;
    private boolean programmaticSelect = false;

    public InvestmentTab()
    {
        super();
        tabs.setTitleHeight(SWITCH_H);
        tabs.setSelectedTitleHeight(SWITCH_H);
        tabs.setUnselectedTitleHeight(SWITCH_H - 3);
        tabs.addTab(InvestmentUi.tip(new Label(InvestmentUi.tr("tab.portfolio")), "tab_portfolio"), portfolio);
        tabs.addTab(InvestmentUi.tip(new Label(InvestmentUi.tr("tab.trade")), "tab_trade"), view);
        addChild(tabs);
        status.setTextColor(InvestmentUi.TEXT_WARN);
        addChild(status);
        portfolio.setOnTrade(id -> {
            showPortfolio(false);
            view.showMarket(id);
        });
        showPortfolio(rememberedPortfolio != null ? rememberedPortfolio : getPlayerPreferences().isLastInvestmentPortfolio()); // SM-514
    }

    /**
     * Starts (or resumes) the streams. The first call selects the given market and account; later calls resume with
     * the market the view showed and the trading tab's account (if it is a numbered one).
     *
     * @param preselect the market to show on the first start, or null for the first listed one
     * @param accountNr the account of the trading tab, or -1 for the player's personal account
     */
    public void activate(@Nullable ItemID preselect, int accountNr)
    {
        if (active) return;
        active = true;
        var prefs = getPlayerPreferences();
        int remembered = prefs == null ? -1 : prefs.getLastInvestmentAccountNr(); // SM-497: the account chosen here wins
        int nr = remembered >= 0 ? remembered : accountNr >= 0 ? accountNr : view.getAccountNr(); // else follow the trading tab's account
        if (view.getAccountNr() >= 0) view.start(view.getShownMarket(), nr);
        else view.start(preselect, accountNr);
    }

    /** Stops the account stream and the price subscription. */
    public void deactivate()
    {
        if (!active) return;
        active = false;
        view.stop();
    }

    /** @return true while the streams run */
    public boolean isActive()
    {
        return active;
    }

    /** Shows the Portfolio (true) or the Trade view. */
    public void showPortfolio(boolean show)
    {
        programmaticSelect = true; // SM-497: only the player's own pick is remembered
        tabs.selectTab(show ? 0 : 1);
        lastTab = tabs.getSelectedTab();
        programmaticSelect = false;
    }

    /** @return true while the Portfolio view is shown (GUI tests) */
    public boolean isPortfolioShown()
    {
        return tabs.getSelectedTab() == 0;
    }

    /** @return the hosted portfolio view (GUI tests) */
    public InvestmentPortfolioView getPortfolio()
    {
        return portfolio;
    }

    /** @return the hosted trade view (GUI tests) */
    public InvestmentTradeView getView()
    {
        return view;
    }

    /** Forwarded from the host screen: the market list has to be rebuilt. */
    public void onMarketsChanged()
    {
        view.getMarketList().rebuild();
    }

    @Override
    protected void render()
    {
        int sel = tabs.getSelectedTab();
        if (sel != lastTab) // the player clicked a tab title
        {
            lastTab = sel;
            if (!programmaticSelect && sel >= 0)
            {
                rememberedPortfolio = sel == 0;
                var prefs = getPlayerPreferences(); // SM-514: survives a client restart
                if (prefs.isLastInvestmentPortfolio() != rememberedPortfolio)
                {
                    prefs.setLastInvestmentPortfolio(rememberedPortfolio);
                    updatePlayerPreferences(prefs);
                }
            }
        }
        String m = InvestmentUi.activeMessage();
        if (!m.equals(status.getText())) status.setText(m);
    }

    @Override
    protected void layoutChanged()
    {
        tabs.setBounds(0, 0, getWidth(), getHeight()); // the tab element sizes the shown view below its titles
        int statusX = tabs.getTabTitleElement(1).getRight() + 6; // the status line sits right of the titles
        status.setBounds(statusX, 2, Math.max(0, getWidth() - statusX - 4), SWITCH_H);
    }
}
