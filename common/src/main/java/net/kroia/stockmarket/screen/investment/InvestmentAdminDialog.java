package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

/**
 * SM-443: the small dialogs of the investment admin screen (design frame 11): the confirmation that lists every queued
 * action with its effect in money, a notice (the account changed, a save was refused) and the amount dialog that sets a
 * balance and says how much money the edit creates or removes. Returns to the parent screen when closed.
 */
public class InvestmentAdminDialog extends StockMarketGuiScreen
{
    private static final int ROW = 12, P = 6;

    private final List<Label> lines = new ArrayList<>();
    private final Label warn = InvestmentUi.label("");
    /** SM-503: the warning is two sentences, shown on two lines. */
    private final Label warn2 = InvestmentUi.label("");
    private final Frame frame = new Frame();
    private final Label titleLabel = InvestmentUi.label("");
    private final Button cancelBtn, okBtn;
    @Nullable private final TextBox amountBox;
    private final Label effect = InvestmentUi.label("");
    private final long current;

    private InvestmentAdminDialog(Screen parent, String title, List<String> text, @Nullable String warning, @Nullable Runnable onOk,
                                  @Nullable LongConsumer onAmount, long current, String okText)
    {
        super(Component.literal(title), parent);
        this.current = current;
        titleLabel.setText(title);
        for (String t : text)
        {
            Label l = InvestmentUi.label(t);
            lines.add(l);
            frame.addChild(l);
        }
        // SM-503: break after the first sentence, else at the space nearest the middle
        String w1 = warning == null ? "" : warning, w2 = "";
        int cut = w1.indexOf(". ");
        if (cut < 0) cut = w1.lastIndexOf(' ', w1.length() / 2);
        else cut++;
        if (cut > 0)
        {
            w2 = w1.substring(cut).trim();
            w1 = w1.substring(0, cut).trim();
        }
        warn.setText(w1);
        warn2.setText(w2);
        warn.setTextColor(InvestmentUi.TEXT_DIM);
        warn2.setTextColor(InvestmentUi.TEXT_DIM);
        amountBox = onAmount == null ? null : new TextBox();
        if (amountBox != null)
        {
            amountBox.setTextFontScale(InvestmentUi.FONT);
            amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
            amountBox.setText(MoneyFormat.format(current).replace("'", ""));
            amountBox.setOnTextChanged(t -> refresh());
            frame.addChild(amountBox);
            frame.addChild(effect);
        }
        cancelBtn = InvestmentUi.button(InvestmentUi.tr("admin.cancel"), () -> Minecraft.getInstance().execute(this::onClose));
        okBtn = InvestmentUi.button(okText, () -> {
            Minecraft.getInstance().execute(this::onClose);
            if (onOk != null) onOk.run();
            if (onAmount != null) onAmount.accept(amount());
        });
        if (onOk == null && onAmount == null) cancelBtn.setEnabled(false);
        frame.setEnableBackground(true);
        frame.setBackgroundColor(0xEE303030);
        frame.setEnableOutline(true);
        addElement(frame);
        for (var e : new net.kroia.modutilities.gui.elements.base.GuiElement[]{titleLabel, warn, warn2, cancelBtn, okBtn}) frame.addChild(e);
        refresh();
    }

    /**
     * The confirmation of the queued actions.
     *
     * @param lines one line per action with its effect
     */
    public static InvestmentAdminDialog confirm(Screen parent, String title, List<String> lines, String warning, Runnable onApply)
    {
        return new InvestmentAdminDialog(parent, title, lines, warning, onApply, null, 0, InvestmentUi.tr("admin.apply"));
    }

    /** A message with an OK button. */
    public static InvestmentAdminDialog notice(Screen parent, String title, String text)
    {
        return new InvestmentAdminDialog(parent, title, List.of(text), null, null, null, 0, InvestmentUi.tr("admin.ok"));
    }

    /**
     * Sets a balance.
     *
     * @param current the balance now (raw money)
     * @param onSet   called with the new balance (raw money)
     */
    public static InvestmentAdminDialog amount(Screen parent, String title, long current, LongConsumer onSet)
    {
        return new InvestmentAdminDialog(parent, title, List.of(InvestmentUi.tr("admin.amount_current", InvestmentUi.money(current))),
                null, null, onSet, current, InvestmentUi.tr("admin.set"));
    }

    private long amount()
    {
        return amountBox == null ? 0 : Math.max(0, MoneyFormat.parseToRaw(amountBox.getText()));
    }

    private void refresh()
    {
        if (amountBox == null) return;
        long delta = amount() - current;
        effect.setText(delta == 0 ? "" : InvestmentUi.tr(delta > 0 ? "admin.eff_creates" : "admin.eff_removes", InvestmentUi.money(Math.abs(delta))));
        effect.setTextColor(delta > 0 ? InvestmentUi.TEXT_GOOD : InvestmentUi.TEXT_WARN);
    }

    /** @return the OK / Apply button (GUI tests) */
    public Button getOkButton() { return okBtn; }

    /** @return the amount box, null for the other dialogs (GUI tests) */
    public @Nullable TextBox getAmountBox() { return amountBox; }

    @Override
    protected void updateLayout(Gui gui)
    {
        int fw = Math.min(getWidth() - 20, 440);
        int fh = P + ROW + 4 + lines.size() * ROW + (amountBox != null ? 2 * ROW + 8 : 0)
                + (warn.getText().isEmpty() ? 0 : ROW + 6 + (warn2.getText().isEmpty() ? 0 : ROW)) + 6 + ROW + 4 + P;
        frame.setBounds((getWidth() - fw) / 2, (getHeight() - fh) / 2, fw, fh);
        int w = fw - 2 * P, half = w / 2, y = P;
        titleLabel.setBounds(P, y, w, ROW);
        y += ROW + 4;
        for (Label l : lines)
        {
            l.setBounds(P, y, w, ROW);
            y += ROW;
        }
        if (amountBox != null)
        {
            y += 4;
            amountBox.setBounds(P, y, w / 2, ROW + 2);
            effect.setBounds(P + w / 2 + 4, y, w / 2 - 4, ROW + 2);
            y += ROW + 4;
        }
        if (!warn.getText().isEmpty()) warn.setBounds(P, y + 4, w, ROW);
        if (!warn2.getText().isEmpty()) warn2.setBounds(P, y + 4 + ROW, w, ROW);
        int by = fh - P - ROW - 4;
        if (cancelBtn.isEnabled())
        {
            cancelBtn.setBounds(P, by, half - 2, ROW + 4);
            okBtn.setBounds(P + half + 2, by, half - 2, ROW + 4);
        }
        else okBtn.setBounds(P + w / 4, by, w / 2, ROW + 4);
    }
}
