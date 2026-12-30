package net.kroia.stockmarket.screen.investment;

import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Frame;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.SortableListHeader;
import net.kroia.modutilities.gui.elements.SortableListHeader.Column;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.InvestmentManager.AffectedAccount;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * SM-442: the warning that opens before investment trading is switched off (or the trading currency is changed).
 * Both close every position at the last price and pay every investment account back, so the dialog lists what each
 * affected account holds and what it gets paid. Cancel keeps everything; the confirm button runs the given action.
 * <p>
 * The list is the answer of {@code InvestmentSettingsRequest} (GET): the accounts with money, a position or an order.
 */
public class InvestmentSwitchOffDialog extends StockMarketGuiScreen
{
    private static final int PANEL_BACKGROUND = 0xFF3B3B3B;
    private static final int TOTAL_BACKGROUND = 0x40FFFFFF;

    private final Frame panel = new Frame();
    private final Label titleLabel;
    private final List<Label> messageLines = new ArrayList<>();
    /** SM-508: the message as given; re-wrapped to the panel width on every layout. */
    private final String message;
    private int wrappedFor = -1;
    private final SortableListHeader<AffectedAccount> header = new SortableListHeader<>();
    private final VerticalListView list = InvestmentTable.listView();
    private final GuiElement totalRow;
    private final Button confirmButton;
    private final Button cancelButton;
    private final List<AffectedAccount> accounts;
    private final Runnable onConfirm;

    /**
     * Opens the dialog over {@code parent}.
     *
     * @param parent    the screen to return to on Cancel and after the confirmation
     * @param title     the dialog title
     * @param message   the explanation; line breaks separate paragraphs, each is word-wrapped to the dialog width (SM-508)
     * @param confirm   the label of the confirm button
     * @param accounts  the accounts that will be settled
     * @param onConfirm runs after the dialog closed when the admin confirmed
     */
    public static void open(@Nullable Screen parent, String title, String message, String confirm,
                            List<AffectedAccount> accounts, Runnable onConfirm)
    {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(
                new InvestmentSwitchOffDialog(parent, title, message, confirm, accounts, onConfirm));
    }

    private InvestmentSwitchOffDialog(@Nullable Screen parent, String title, String message, String confirm,
                                      List<AffectedAccount> accounts, Runnable onConfirm)
    {
        super(net.minecraft.network.chat.Component.literal(title), parent);
        this.accounts = List.copyOf(accounts);
        this.onConfirm = onConfirm;
        titleLabel = new Label(title);
        titleLabel.setAlignment(Label.Alignment.CENTER);
        this.message = message;

        header.setColumns(List.of(
                // SM-508: headers and values centered; short header texts (the full names are in the tooltips)
                col("settings.col.account", 1.0f, Comparator.comparingInt(AffectedAccount::accountNr), null),
                col("settings.col.positions", 1.0f, Comparator.comparingInt(AffectedAccount::positions), null),
                col("settings.col.orders", 0.9f, Comparator.comparingInt(AffectedAccount::orders), null),
                col("settings.col.money_short", 1.2f, Comparator.comparingLong(AffectedAccount::balance), "settings.tip.money"),
                col("unrealized", 1.4f, Comparator.comparingLong(AffectedAccount::unrealized), "tip.unreal"),
                col("settings.col.payout", 1.2f, Comparator.comparingLong(InvestmentSwitchOffDialog::payout), "settings.tip.payout")));
        header.setSort(0, true);
        header.setOnSortChanged(this::refill);
        totalRow = buildTotalRow();

        confirmButton = new Button(confirm, this::onConfirmPressed);
        cancelButton = new Button(QuestionWindow.word("cancel"), this::onClose);
        GuiColors.setButtonColor(confirmButton, GuiColors.DANGER); // R6
        panel.setBackgroundColor(PANEL_BACKGROUND);
        panel.addChild(titleLabel);
        panel.addChild(header);
        panel.addChild(list);
        panel.addChild(totalRow);
        panel.addChild(confirmButton);
        panel.addChild(cancelButton);
        addElement(panel);
        refill();
    }

    /** What an account is paid: its balance plus the unrealized result, never below zero. */
    private static long payout(AffectedAccount a)
    {
        return Math.max(0, a.balance() + a.unrealized());
    }

    private static Column<AffectedAccount> col(String key, float weight,
                                               Comparator<AffectedAccount> comparator, @Nullable String tip)
    {
        Column<AffectedAccount> c = Column.flexible(InvestmentUi.tr(key), weight, GuiElement.Alignment.CENTER, comparator);
        return tip == null ? c : c.tooltip(InvestmentUi.tr(tip));
    }

    private void refill()
    {
        InvestmentTable.refill(header, list, accounts, a -> List.of(
                (GuiElement) centered(InvestmentUi.label("#" + a.accountNr())),
                centered(InvestmentTable.num(String.valueOf(a.positions()), 0, false)),
                centered(InvestmentTable.num(String.valueOf(a.orders()), 0, false)),
                centered(InvestmentTable.num(InvestmentUi.money(a.balance()), 0, false)),
                centered(InvestmentTable.num(InvestmentUi.signedMoney(a.unrealized()), a.unrealized(), true)),
                centered(InvestmentTable.num(InvestmentUi.money(payout(a)), 0, false))));
    }

    /** SM-508: a value label centered below its (centered) column header. */
    private static Label centered(Label l)
    {
        l.setAlignment(GuiElement.Alignment.CENTER);
        return l;
    }

    /** The Total line below the list, in the column geometry of the header. */
    private GuiElement buildTotalRow()
    {
        long balance = 0, unrealized = 0, pay = 0;
        int positions = 0, orders = 0;
        for (AffectedAccount a : accounts)
        {
            positions += a.positions();
            orders += a.orders();
            balance += a.balance();
            unrealized += a.unrealized();
            pay += payout(a);
        }
        Label name = InvestmentUi.label(InvestmentUi.tr("stats.total"));
        name.setTextColor(InvestmentUi.TOTAL_COLOR);
        InvestmentTable.Row<AffectedAccount> row = new InvestmentTable.Row<>(header, null, List.of(
                centered(name),
                centered(InvestmentTable.num(String.valueOf(positions), 0, false)),
                centered(InvestmentTable.num(String.valueOf(orders), 0, false)),
                centered(InvestmentTable.num(InvestmentUi.money(balance), 0, false)),
                centered(InvestmentTable.num(InvestmentUi.signedMoney(unrealized), unrealized, true)),
                centered(InvestmentTable.num(InvestmentUi.money(pay), 0, false))));
        row.setBackgroundColor(TOTAL_BACKGROUND);
        row.setEnableBackground(true);
        return row;
    }

    /** Confirm: close first (back to the parent screen), then run the action. */
    private void onConfirmPressed()
    {
        onClose();
        onConfirm.run();
    }

    /** @return the confirm button (GUI tests) */
    public Button getConfirmButton() { return confirmButton; }

    /** @return the cancel button (GUI tests) */
    public Button getCancelButton() { return cancelButton; }

    /** @return the accounts shown, in the order of the list (GUI tests) */
    public List<AffectedAccount> getShownAccounts() { return InvestmentTable.shown(list); }

    /**
     * SM-508: breaks every paragraph of the message (separated by line breaks) at word boundaries so it fits
     * {@code width} pixels; the labels are rebuilt only when the width changed.
     */
    private void rewrap(int width)
    {
        if (width == wrappedFor) return;
        wrappedFor = width;
        for (Label l : messageLines) panel.removeChild(l);
        messageLines.clear();
        for (String paragraph : message.split("\n"))
            for (String line : GuiElement.wrapText(paragraph, Math.max(1, width),
                    t -> Math.round(titleLabel.getTextWidth(t) * InvestmentUi.FONT)).split("\n"))
            {
                Label l = new Label(line);
                l.setAlignment(Label.Alignment.LEFT);
                l.setTextFontScale(InvestmentUi.FONT);
                messageLines.add(l);
                panel.addChild(l);
            }
    }

    @Override
    protected void updateLayout(Gui gui)
    {
        int p = StockMarketGuiElement.padding, s = StockMarketGuiElement.spacing, eh = StockMarketGuiElement.defaultElementHeight;
        int w = getWidth(), h = getHeight();
        // wide enough for the six centered columns (SM-508: headers overlapped on narrow panels)
        int panelW = Math.min(Math.max(420, w * 70 / 100), Math.max(80, w - 2 * p));
        rewrap(panelW - 2 * p);
        int lineH = Math.round(titleLabel.getTextHeight() * InvestmentUi.FONT) + 2;
        int messageH = messageLines.size() * lineH;
        int tableH = SortableListHeader.DEFAULT_HEIGHT + Math.min(accounts.size(), 8) * InvestmentTable.ROW + 2;
        int panelH = Math.min(eh + s + messageH + s + tableH + InvestmentTable.ROW + s + eh + 3 * p, Math.max(100, h - 2 * p));
        panel.setBounds((w - panelW) / 2, (h - panelH) / 2, panelW, panelH);

        titleLabel.setBounds(p, p, panelW - 2 * p, eh);
        int y = titleLabel.getBottom() + s;
        for (Label l : messageLines)
        {
            l.setBounds(p, y, panelW - 2 * p, lineH);
            y += lineH;
        }
        int buttonsY = panelH - p - eh;
        int totalY = buttonsY - s - InvestmentTable.ROW;
        InvestmentTable.place(header, list, p, y + s, panelW - 2 * p, totalY - y - s);
        totalRow.setBounds(p, totalY, header.getWidth(), InvestmentTable.ROW);
        // R2: action left, Cancel right, both right-aligned
        int cancelW = Math.max(50, cancelButton.getTextWidth(cancelButton.getText()) + 10);
        int confirmW = Math.min(Math.max(50, confirmButton.getTextWidth(confirmButton.getText()) + 10), panelW - 2 * p - s - cancelW);
        cancelButton.setBounds(panelW - p - cancelW, buttonsY, cancelW, eh);
        confirmButton.setBounds(cancelButton.getLeft() - s - confirmW, buttonsY, confirmW, eh);
    }
}
