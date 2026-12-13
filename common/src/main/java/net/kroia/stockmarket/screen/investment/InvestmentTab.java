package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import org.jetbrains.annotations.Nullable;

/**
 * SM-486: content of the "Investments" root tab of the trade screen: the {@link InvestmentTradeView} (market list,
 * chart, order panel) and the {@link InvestmentPortfolioView}, switched by two buttons. Replaces the standalone
 * investment screen. Its account stream and price subscription run only between {@link #activate} and
 * {@link #deactivate}; the host calls them when the root tab is selected / left / the screen closes.
 */
public class InvestmentTab extends StockMarketGuiElement
{
    private static final int SWITCH_H = 14, SWITCH_W = 60;

    private final InvestmentTradeView view = new InvestmentTradeView();
    private final InvestmentPortfolioView portfolio = new InvestmentPortfolioView(view);
    private final Button portfolioBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("tab.portfolio"), () -> pick(true)), "tab_portfolio");
    private final Button tradeBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("tab.trade"), () -> pick(false)), "tab_trade");
    /** SM-497: the reason of the last refused request, shown for a few seconds next to the sub-tab buttons. */
    private final Label status = InvestmentUi.label("");
    /** SM-497: the sub-tab the player last picked with the buttons, kept while the client runs. */
    private static boolean rememberedPortfolio = false;
    private boolean active = false;

    public InvestmentTab()
    {
        super();
        addChild(view);
        addChild(portfolio);
        addChild(portfolioBtn);
        addChild(tradeBtn);
        status.setTextColor(InvestmentUi.TEXT_WARN);
        addChild(status);
        portfolio.setOnTrade(id -> {
            showPortfolio(false);
            view.showMarket(id);
        });
        showPortfolio(rememberedPortfolio);
    }

    private void pick(boolean portfolio)
    {
        rememberedPortfolio = portfolio;
        showPortfolio(portfolio);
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
        portfolio.setEnabled(show);
        view.setEnabled(!show);
        InvestmentUi.select(portfolioBtn, show);
        InvestmentUi.select(tradeBtn, !show);
    }

    /** @return true while the Portfolio view is shown (GUI tests) */
    public boolean isPortfolioShown()
    {
        return portfolio.isEnabled();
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
        String m = InvestmentUi.activeMessage();
        if (!m.equals(status.getText())) status.setText(m);
    }

    @Override
    protected void layoutChanged()
    {
        portfolioBtn.setBounds(4, 2, SWITCH_W, SWITCH_H);
        tradeBtn.setBounds(portfolioBtn.getRight() + 2, 2, SWITCH_W, SWITCH_H);
        status.setBounds(tradeBtn.getRight() + 6, 2, Math.max(0, getWidth() - tradeBtn.getRight() - 10), SWITCH_H);
        int top = SWITCH_H + 2;
        view.setBounds(0, top, getWidth(), getHeight() - top);
        portfolio.setBounds(0, top, getWidth(), getHeight() - top);
    }
}
