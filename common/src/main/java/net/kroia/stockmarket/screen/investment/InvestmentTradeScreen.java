package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.stockmarket.networking.packet.MarketChangedPacket;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * SM-440: a screen that shows only the investment {@link InvestmentTradeView}. Temporary host until the root tabs
 * (SM-439) take the view over; opened from the dev test screen.
 */
public class InvestmentTradeScreen extends StockMarketGuiScreen
{
    private final InvestmentTradeView view = new InvestmentTradeView();

    /**
     * @param preselect the market to show, or null for the first listed one
     * @param accountNr the investment account, or -1 for the player's personal account
     */
    public InvestmentTradeScreen(@Nullable ItemID preselect, int accountNr)
    {
        super(Component.translatable(InvestmentUi.KEY + "title"));
        addElement(view);
        view.start(preselect, accountNr);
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

    /** @return the hosted view (GUI tests) */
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
        view.setBounds(0, 0, getWidth(), getHeight());
    }

    @Override
    public void onClose()
    {
        view.stop();
        super.onClose();
    }
}
