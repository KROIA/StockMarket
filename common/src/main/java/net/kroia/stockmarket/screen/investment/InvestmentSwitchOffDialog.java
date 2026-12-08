package net.kroia.stockmarket.screen.investment;

import net.kroia.modutilities.gui.Gui;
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
     * @param message   the explanation; line breaks separate lines (labels do not wrap)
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
        for (String line : message.split("\n"))
        {
            Label l = new Label(line);
            l.setAlignment(Label.Alignment.LEFT);
            l.setTextFontScale(InvestmentUi.FONT);
            messageLines.add(l);
        }

        header.setColumns(List.of(
                col("settings.col.account", 1.4f, GuiElement.Alignment.LEFT, Comparator.comparingInt(AffectedAccount::accountNr), null),
                col("settings.col.positions", 0.7f, GuiElement.Alignment.RIGHT, Comparator.comparingInt(AffectedAccount::positions), null),
                col("settings.col.orders", 0.7f, GuiElement.Alignment.RIGHT, Comparator.comparingInt(AffectedAccount::orders), null),
                col("settings.col.money", 1.2f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(AffectedAccount::balance), "settings.tip.money"),
                col("unrealized", 1.4f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(AffectedAccount::unrealized), "tip.unreal"),
                col("settings.col.payout", 1.2f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(InvestmentSwitchOffDialog::payout), "settings.tip.payout")));
        header.setSort(0, true);
        header.setOnSortChanged(this::refill);
        totalRow = buildTotalRow();

        confirmButton = new Button(confirm, this::onConfirmPressed);
        cancelButton = new Button(InvestmentUi.tr("dialog.cancel"), this::onClose);
        panel.setBackgroundColor(PANEL_BACKGROUND);
        panel.addChild(titleLabel);
        for (Label l : messageLines) panel.addChild(l);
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

    private static Column<AffectedAccount> col(String key, float weight, GuiElement.Alignment alignment,
                                               Comparator<AffectedAccount> comparator, @Nullable String tip)
    {
        Column<AffectedAccount> c = Column.flexible(InvestmentUi.tr(key), weight, alignment, comparator);
        return tip == null ? c : c.tooltip(InvestmentUi.tr(tip));
    }

    private void refill()
    {
        InvestmentTable.refill(header, list, accounts, a -> List.of(
                (GuiElement) InvestmentUi.label("#" + a.accountNr()),
                InvestmentTable.num(String.valueOf(a.positions()), 0, false),
                InvestmentTable.num(String.valueOf(a.orders()), 0, false),
                InvestmentTable.num(InvestmentUi.money(a.balance()), 0, false),
                InvestmentTable.num(InvestmentUi.signedMoney(a.unrealized()), a.unrealized(), true),
                InvestmentTable.num(InvestmentUi.money(payout(a)), 0, false)));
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
                name,
                InvestmentTable.num(String.valueOf(positions), 0, false),
                InvestmentTable.num(String.valueOf(orders), 0, false),
                InvestmentTable.num(InvestmentUi.money(balance), 0, false),
                InvestmentTable.num(InvestmentUi.signedMoney(unrealized), unrealized, true),
                InvestmentTable.num(InvestmentUi.money(pay), 0, false)));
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

    @Override
    protected void updateLayout(Gui gui)
    {
        int p = StockMarketGuiElement.padding, s = StockMarketGuiElement.spacing, eh = StockMarketGuiElement.defaultElementHeight;
        int w = getWidth(), h = getHeight();
        int panelW = Math.min(Math.max(320, w * 70 / 100), Math.max(80, w - 2 * p));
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
        int half = (panelW - 2 * p - s) / 2;
        confirmButton.setBounds(p, buttonsY, half, eh);
        cancelButton.setBounds(p + half + s, buttonsY, panelW - 2 * p - half - s, eh);
    }
}
