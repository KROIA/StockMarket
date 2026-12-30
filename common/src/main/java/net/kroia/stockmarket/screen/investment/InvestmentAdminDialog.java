package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.function.LongConsumer;

/**
 * SM-443: the amount dialog of the investment admin screen (design frame 11): sets a balance and says how much money
 * the edit creates or removes. Returns to the parent screen when closed. The confirmation and the notices of that screen
 * are ModUtilities question and info windows.
 */
public class InvestmentAdminDialog extends StockMarketGuiScreen
{
    private static final int ROW = 12, BUTTON_W = 80;

    private final Frame frame = new Frame();
    private final Label titleLabel = InvestmentUi.label("");
    private final Label currentLabel = InvestmentUi.label("");
    private final Button cancelBtn, okBtn;
    private final TextBox amountBox = new TextBox();
    private final Label effect = InvestmentUi.label("");
    private final long current;

    private InvestmentAdminDialog(Screen parent, String title, long current, LongConsumer onSet)
    {
        super(Component.literal(title), parent);
        this.current = current;
        titleLabel.setText(title);
        currentLabel.setText(InvestmentUi.tr("admin.amount_current", InvestmentUi.money(current)));
        amountBox.setTextFontScale(InvestmentUi.FONT);
        amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        amountBox.setText(MoneyFormat.format(current).replace("'", ""));
        amountBox.setOnTextChanged(t -> refresh());
        cancelBtn = InvestmentUi.button(QuestionWindow.word("cancel"), () -> Minecraft.getInstance().execute(this::onClose));
        okBtn = InvestmentUi.button(InvestmentUi.tr("admin.set"), () -> {
            Minecraft.getInstance().execute(this::onClose);
            onSet.accept(amount());
        });
        frame.setEnableBackground(true);
        frame.setBackgroundColor(0xEE303030);
        frame.setEnableOutline(true);
        addElement(frame);
        for (GuiElement e : new GuiElement[]{titleLabel, currentLabel, amountBox, effect, cancelBtn, okBtn}) frame.addChild(e);
        refresh();
    }

    /**
     * Sets a balance.
     *
     * @param current the balance now (raw money)
     * @param onSet   called with the new balance (raw money)
     */
    public static InvestmentAdminDialog amount(Screen parent, String title, long current, LongConsumer onSet)
    {
        return new InvestmentAdminDialog(parent, title, current, onSet);
    }

    private long amount()
    {
        return Math.max(0, MoneyFormat.parseToRaw(amountBox.getText()));
    }

    private void refresh()
    {
        long delta = amount() - current;
        effect.setText(delta == 0 ? "" : InvestmentUi.tr(delta > 0 ? "admin.eff_creates" : "admin.eff_removes", InvestmentUi.money(Math.abs(delta))));
        effect.setTextColor(delta > 0 ? InvestmentUi.TEXT_GOOD : InvestmentUi.TEXT_WARN);
    }

    /** @return the Set button (GUI tests) */
    public Button getOkButton() { return okBtn; }

    /** @return the amount box (GUI tests) */
    public TextBox getAmountBox() { return amountBox; }

    @Override
    protected void updateLayout(Gui gui)
    {
        int p = StockMarketGuiElement.padding, s = StockMarketGuiElement.spacing;
        int fw = Math.min(getWidth() - 20, 440);
        int fh = p + ROW + s + ROW + s + (ROW + 2) + 6 + (ROW + 4) + 4 + p;
        frame.setBounds((getWidth() - fw) / 2, (getHeight() - fh) / 2, fw, fh);
        int w = fw - 2 * p, y = p;
        titleLabel.setBounds(p, y, w, ROW);
        y += ROW + s;
        currentLabel.setBounds(p, y, w, ROW);
        y += ROW + s;
        amountBox.setBounds(p, y, w / 2, ROW + 2);
        effect.setBounds(p + w / 2 + s, y, w / 2 - s, ROW + 2);
        int by = fh - p - ROW - 4;
        cancelBtn.setBounds(fw - p - BUTTON_W, by, BUTTON_W, ROW + 4); // R2: action left, Cancel right
        okBtn.setBounds(cancelBtn.getLeft() - s - BUTTON_W, by, BUTTON_W, ROW + 4);
    }
}
