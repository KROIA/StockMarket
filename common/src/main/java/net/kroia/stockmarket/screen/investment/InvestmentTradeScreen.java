package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * SM-440: a screen that hosts the investment views: {@link InvestmentTradeView} and (SM-441)
 * {@link InvestmentPortfolioView}, switched by two buttons. Temporary host until the root tabs (SM-439) take the views
 * over; opened from the dev test screen.
 */
public class InvestmentTradeScreen extends StockMarketGuiScreen
{
    private static final int SWITCH_H = 14, SWITCH_W = 60;

    private final InvestmentTradeView view = new InvestmentTradeView();
    private final InvestmentPortfolioView portfolio = new InvestmentPortfolioView(view);
    private final Button portfolioBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("tab.portfolio"), () -> showPortfolio(true)), "tab_portfolio");
    private final Button tradeBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("tab.trade"), () -> showPortfolio(false)), "tab_trade");

    /**
     * @param preselect the market to show, or null for the first listed one
     * @param accountNr the investment account, or -1 for the player's personal account
     */
    public InvestmentTradeScreen(@Nullable ItemID preselect, int accountNr)
    {
        this(preselect, accountNr, false);
    }

    /**
     * @param preselect     the market to show, or null for the first listed one
     * @param accountNr     the investment account, or -1 for the player's personal account
     * @param showPortfolio SM-441: start on the Portfolio view instead of the Trade view
     */
    public InvestmentTradeScreen(@Nullable ItemID preselect, int accountNr, boolean showPortfolio)
    {
        super(Component.translatable(InvestmentUi.KEY + "title"));
        addElement(view);
        addElement(portfolio);
        addElement(portfolioBtn);
        addElement(tradeBtn);
        portfolio.setOnTrade(id -> {
            showPortfolio(false);
            view.showMarket(id);
        });
        showPortfolio(showPortfolio);
        view.start(preselect, accountNr);
    }

    /** SM-441: shows the Portfolio (true) or the Trade view. */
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

    /**
     * Opens the screen.
     *
     * @param preselect the market to show, or null for the first listed one
     * @param accountNr the investment account, or -1 for the player's personal account
     */
    public static void openScreen(@Nullable ItemID preselect, int accountNr)
    {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentTradeScreen(preselect, accountNr));
    }

    /**
     * SM-441: opens the screen on the Portfolio view.
     *
     * @param accountNr the investment account, or -1 for the player's personal account
     */
    public static void openPortfolio(int accountNr)
    {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentTradeScreen(null, accountNr, true));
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

    @Override
    public void onMarketRemoved(ItemID marketID)
    {
        view.getMarketList().rebuild();
    }

    @Override
    public void onMarketsChanged(MarketChangedPacket.Kind kind, @Nullable ItemID marketID)
    {
        view.getMarketList().rebuild();
    }

    @Override
    protected void updateLayout(Gui gui)
    {
        portfolioBtn.setBounds(4, 2, SWITCH_W, SWITCH_H);
        tradeBtn.setBounds(portfolioBtn.getRight() + 2, 2, SWITCH_W, SWITCH_H);
        int top = SWITCH_H + 2;
        view.setBounds(0, top, getWidth(), getHeight() - top);
        portfolio.setBounds(0, top, getWidth(), getHeight() - top);
    }

    @Override
    public void onClose()
    {
        view.stop();
        super.onClose();
    }
}
