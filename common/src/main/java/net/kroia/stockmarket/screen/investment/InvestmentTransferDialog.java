package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.banking.clientdata.BankData;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * SM-440: the money dialogs of the investment trade view (design frame 5): deposit (bank → main balance), withdraw
 * (main balance → bank) and "Move margin" between the main balance and the isolated balance of the shown item, with
 * two direction buttons. Each shows the balances, an amount with Max and a preview of the balances after the move;
 * Move margin also shows how the liquidation price moves. Returns to the parent screen when done.
 */
public class InvestmentTransferDialog extends StockMarketGuiScreen
{
    /** Which dialog. */
    public enum Mode { DEPOSIT, WITHDRAW, MOVE_MARGIN }

    private static final int ROW = 12;

    private final InvestmentTradeView view;
    private final Mode mode;
    /** Move margin: main → isolated (true) or isolated → main (false). */
    private boolean toIsolated;
    /** Deposit: the bank account's currency balance, -1 until loaded. */
    private long bankBalance = -1;
    /** Reason of the last refused transfer; cleared when the amount changes. */
    private String errorText = "";
    /** A transfer is under way: no second click. */
    private boolean busy;

    private final Frame frame = new Frame();
    private final Label titleLabel = InvestmentUi.label("");
    private final Button toIsoBtn, toMainBtn;
    private final Label[] infoKeys = new Label[3], infoValues = new Label[3];
    private final Label amountLabel = InvestmentUi.label(InvestmentUi.tr("amount_money"));
    private final TextBox amountBox = new TextBox();
    private final Button maxBtn;
    private final Label[] previewKeys = new Label[2], previewValues = new Label[2];
    private final Label hint = InvestmentUi.label("");
    private final Button cancelBtn, okBtn;

    /**
     * @param parent     the screen to return to
     * @param view       the trade view: account, snapshot, item and the transfer request
     * @param mode       which dialog
     * @param toIsolated Move margin: initial direction main → isolated
     */
    public InvestmentTransferDialog(Screen parent, InvestmentTradeView view, Mode mode, boolean toIsolated)
    {
        super(Component.translatable(InvestmentUi.KEY + "dialog." + mode.name().toLowerCase(java.util.Locale.ROOT)), parent);
        this.view = view;
        this.mode = mode;
        this.toIsolated = toIsolated;

        String item = view.itemID() == null ? "" : InvestmentIndices.name(view.itemID());
        toIsoBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("dialog.to_isolated", item), () -> { this.toIsolated = true; refresh(); }), "add");
        toMainBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("dialog.to_main", item), () -> { this.toIsolated = false; refresh(); }), "rem");
        for (int k = 0; k < 3; k++)
        {
            infoKeys[k] = InvestmentUi.label("");
            infoValues[k] = InvestmentUi.value();
        }
        for (int k = 0; k < 2; k++)
        {
            previewKeys[k] = InvestmentUi.label("");
            previewValues[k] = InvestmentUi.value();
        }
        amountBox.setTextFontScale(InvestmentUi.FONT);
        amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        amountBox.setOnTextChanged(t -> { errorText = ""; refresh(); });
        maxBtn = InvestmentUi.button(InvestmentUi.tr("max"), () -> { amountBox.setText(MoneyFormat.format(max()).replace("'", "")); refresh(); });
        hint.setTextColor(InvestmentUi.TEXT_WARN);
        cancelBtn = InvestmentUi.button(QuestionWindow.word("cancel"), () -> Minecraft.getInstance().execute(this::onClose));
        okBtn = InvestmentUi.button(InvestmentUi.tr("dialog.ok." + mode.name().toLowerCase(java.util.Locale.ROOT)), this::confirm);
        if (mode == Mode.DEPOSIT) InvestmentUi.tip(okBtn, "deposit");
        if (mode == Mode.WITHDRAW) InvestmentUi.tip(okBtn, "withdraw");

        frame.setEnableBackground(true);
        frame.setBackgroundColor(0xEE303030);
        frame.setEnableOutline(true);
        addElement(frame);
        frame.addChild(titleLabel);
        if (mode == Mode.MOVE_MARGIN)
        {
            frame.addChild(toIsoBtn);
            frame.addChild(toMainBtn);
        }
        for (int k = 0; k < 3; k++) { frame.addChild(infoKeys[k]); frame.addChild(infoValues[k]); }
        for (GuiElement e : new GuiElement[]{amountLabel, amountBox, maxBtn, hint, cancelBtn, okBtn}) frame.addChild(e);
        for (int k = 0; k < 2; k++) { frame.addChild(previewKeys[k]); frame.addChild(previewValues[k]); }

        if (mode == Mode.DEPOSIT) loadBankBalance();
        refresh();
    }

    private void loadBankBalance()
    {
        int nr = view.accountNr();
        getMarketManager().getTradingCurrencyIDAsync().thenAccept(currency -> {
            if (currency == null) return;
            getBankManager().getBankAccountDataAsync(nr).thenAccept(d -> Minecraft.getInstance().execute(() -> {
                BankData b = d == null ? null : d.bankData.get(currency);
                bankBalance = b == null ? 0 : b.balance();
                refresh();
            }));
        });
    }

    private long amount()
    {
        long raw = MoneyFormat.parseToRaw(amountBox.getText());
        return Math.max(0, raw);
    }

    private TransferKind kind()
    {
        return switch (mode)
        {
            case DEPOSIT -> TransferKind.BANK_TO_MAIN;
            case WITHDRAW -> TransferKind.MAIN_TO_BANK;
            case MOVE_MARGIN -> toIsolated ? TransferKind.MAIN_TO_ISOLATED : TransferKind.ISOLATED_TO_MAIN;
        };
    }

    /** Largest amount the move allows. */
    private long max()
    {
        InvestmentSnapshot s = view.snapshot();
        InvestmentSnapshot.Item i = view.item();
        if (s == null) return 0;
        return switch (kind())
        {
            case BANK_TO_MAIN -> Math.max(0, bankBalance);
            case MAIN_TO_BANK, MAIN_TO_ISOLATED -> s.crossAvailable();
            case ISOLATED_TO_MAIN -> i != null && i.isolated() ? i.available() : 0;
        };
    }

    private void confirm()
    {
        long amount = amount();
        if (amount <= 0 || amount > max()) return;
        busy = true;
        view.transfer(kind(), amount).thenAccept(r -> Minecraft.getInstance().execute(() -> {
            busy = false;
            if (r == Result.SUCCESS) onClose();
            else
            {
                errorText = InvestmentUi.resultText(r);
                refresh();
            }
        }));
    }

    /** Updates info rows, preview and the enabled state from the snapshot and the amount. */
    private void refresh()
    {
        InvestmentSnapshot s = view.snapshot();
        InvestmentSnapshot.Item i = view.item();
        BankAccountData account = view.accountData();
        String name = account == null ? String.valueOf(view.accountNr()) : account.accountName;
        long main = s == null ? 0 : s.mainBalance(), free = s == null ? 0 : s.crossAvailable();
        long iso = i != null && i.isolated() ? i.isolatedBalance() : 0;
        long isoFree = i != null && i.isolated() ? i.available() : 0;
        long amount = amount();
        String item = view.itemID() == null ? "" : InvestmentIndices.name(view.itemID());
        titleLabel.setText(getTitle().getString());
        InvestmentUi.select(toIsoBtn, toIsolated);
        InvestmentUi.select(toMainBtn, !toIsolated);
        switch (mode)
        {
            case DEPOSIT -> {
                set(0, "dialog.from", name);
                set(1, "dialog.bank_balance", bankBalance < 0 ? "--" : InvestmentUi.money(bankBalance));
                set(2, "main_balance", InvestmentUi.money(main));
                preview(0, "dialog.bank_after", bankBalance < 0 ? "--" : InvestmentUi.money(bankBalance - amount));
                preview(1, "dialog.main_after", InvestmentUi.money(main + amount));
            }
            case WITHDRAW -> {
                set(0, "dialog.to", name);
                set(1, "main_balance", InvestmentUi.money(main));
                set(2, "dialog.free_to_withdraw", InvestmentUi.money(free));
                preview(0, "dialog.main_after", InvestmentUi.money(main - amount));
                preview(1, "dialog.free_after", InvestmentUi.money(free - amount));
            }
            case MOVE_MARGIN -> {
                set(0, "main_balance", InvestmentUi.tr("value_free", InvestmentUi.money(main), InvestmentUi.money(free)));
                infoKeys[1].setText(InvestmentUi.tr("dialog.isolated_of", item));
                infoValues[1].setText(InvestmentUi.money(iso));
                set(2, "dialog.free_to_move_back", InvestmentUi.money(isoFree));
                long isoAfter = toIsolated ? iso + amount : iso - amount;
                preview(0, "dialog.isolated_after", InvestmentUi.money(isoAfter));
                String liq = "--";
                if (i != null && i.size() != 0 && i.isolated() && s != null)
                {
                    long after = view.thresholdPrice(i.size(), i.entryValue(), true, isoAfter, s.liquidationFraction());
                    liq = InvestmentUi.money(i.liquidationPrice()) + " → " + (after > 0 ? InvestmentUi.money(after) : "--");
                }
                preview(1, "liquidation_at", liq);
            }
        }
        long max = max();
        boolean blocked = view.isLocked() || s == null || (!s.enabled() && mode != Mode.WITHDRAW);
        hint.setText(amount > max ? InvestmentUi.tr("dialog.too_much", InvestmentUi.money(max))
                : blocked ? view.bannerText() : errorText);
        okBtn.setInteractive(!busy && !blocked && amount > 0 && amount <= max);
    }

    private void set(int k, String key, String value)
    {
        infoKeys[k].setText(InvestmentUi.tr(key));
        infoValues[k].setText(value);
    }

    private void preview(int k, String key, String value)
    {
        previewKeys[k].setText(InvestmentUi.tr(key));
        previewValues[k].setText(value);
    }

    /** @return the OK button (Deposit / Withdraw / Move) (GUI tests) */
    public Button getOkButton() { return okBtn; }
    /** @return the amount box (GUI tests) */
    public TextBox getAmountBox() { return amountBox; }
    /** @return the preview value of row {@code k} (GUI tests) */
    public String getPreview(int k) { return previewValues[k].getText(); }

    @Override
    public void tick()
    {
        super.tick();
        refresh(); // the snapshot keeps arriving over the account stream
    }

    @Override
    protected void updateLayout(Gui gui)
    {
        int fw = 280, fh = mode == Mode.MOVE_MARGIN ? 168 : 150;
        frame.setBounds((getWidth() - fw) / 2, (getHeight() - fh) / 2, fw, fh);
        int p = StockMarketGuiElement.padding, w = fw - 2 * p, half = w / 2;
        int y = p;
        titleLabel.setBounds(p, y, w, ROW);
        y += ROW + 4;
        if (mode == Mode.MOVE_MARGIN)
        {
            toIsoBtn.setBounds(p, y, half - 2, ROW + 2);
            toMainBtn.setBounds(p + half + 2, y, half - 2, ROW + 2);
            y += ROW + 6;
        }
        for (int k = 0; k < 3; k++, y += ROW)
        {
            infoKeys[k].setBounds(p, y, half, ROW);
            infoValues[k].setBounds(p + half, y, half, ROW);
        }
        y += 4;
        amountLabel.setBounds(p, y, w / 4, ROW + 2);
        amountBox.setBounds(p + w / 4, y, w / 2, ROW + 2);
        maxBtn.setBounds(amountBox.getRight() + 4, y, w - (amountBox.getRight() + 4 - p), ROW + 2);
        y += ROW + 6;
        for (int k = 0; k < 2; k++, y += ROW)
        {
            previewKeys[k].setBounds(p, y, half, ROW);
            previewValues[k].setBounds(p + half, y, half, ROW);
        }
        hint.setBounds(p, y + 2, w, ROW);
        int by = fh - p - ROW - 4;
        int bw = 80; // R2: action left, Cancel right, both right-aligned
        cancelBtn.setBounds(fw - p - bw, by, bw, ROW + 4);
        okBtn.setBounds(cancelBtn.getLeft() - StockMarketGuiElement.spacing - bw, by, bw, ROW + 4);
    }

    /** @return the dialog's mode (GUI tests) */
    public Mode getMode() { return mode; }

    /** @return true for "main → isolated" in the Move margin dialog (GUI tests) */
    public boolean isToIsolated() { return toIsolated; }
}
