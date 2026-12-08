package net.kroia.stockmarket.screen.investment;

import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.SortableListHeader;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.networking.request.InvestmentHistoryRequest;
import net.kroia.stockmarket.networking.request.InvestmentLimitOrderRequest.Action;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * SM-440: the panel below the chart of the investment trade view, with the tabs Position | Pending orders | Fills
 * (design frame 4). Position: the numbers of the position, Close position, Add / Remove margin and the list of its
 * take profits and stop loss. Pending orders: limit entries, take profits and the stop loss. Every list is a
 * scrollable list view with sortable column headers.
 */
public class InvestmentPositionPanel extends StockMarketGuiElement
{
    private static final int ROW = 11;
    /** Fills page reloads at most this often while the Fills tab is open. */
    private static final long FILLS_RELOAD_MS = 1000;

    /**
     * One row of the order lists.
     *
     * @param kind     translated kind (Limit entry, Take profit, Stop loss)
     * @param price    raw limit or trigger price
     * @param amount   raw amount (positive)
     * @param third    raw money of the third column (Est. P/L or Reserved); {@code Long.MIN_VALUE} = none
     * @param thirdText the third column as shown
     * @param cancel   cancels the order
     */
    record OrderRow(String kind, long price, long amount, long third, String thirdText, Runnable cancel) {}

    /**
     * SM-441: one row of the Fills tab: an execution of an order of the shown item (SM-435 history).
     *
     * @param time     epoch milliseconds
     * @param volume   signed raw volume (+ bought, - sold)
     * @param price    raw price of the fill
     * @param realized profit realized by the fill
     * @param cause    translated cause (Player, Take profit ...)
     */
    public record FillRow(long time, long volume, long price, long realized, String cause) {}

    private final InvestmentTradeView view;
    private final TabElement tabs = new TabElement();
    private final Label pendingTitle;

    // Position tab
    private final GuiElement positionTab = new Tab();
    private final Label headLabel = InvestmentUi.label("");
    private final Label emptyLabel = InvestmentUi.label("");
    private final Label emptyHint = InvestmentUi.label(InvestmentUi.tr("hint.until_first_order"));
    private final Label[] keys = new Label[10];
    private final Label[] values = new Label[10];
    private final Button closeBtn, addBtn, removeBtn, addTpBtn;
    private final Label tpslTitle = InvestmentUi.label(InvestmentUi.tr("tpsl_title"));
    private final Label dragHint = InvestmentUi.label(InvestmentUi.tr("hint.drag_tags"));
    private final SortableListHeader<OrderRow> tpslHeader = new SortableListHeader<>();
    private final VerticalListView tpslList = InvestmentTable.listView();

    // Pending orders tab
    private final GuiElement pendingTab = new Tab();
    private final SortableListHeader<OrderRow> pendingHeader = new SortableListHeader<>();
    private final VerticalListView pendingList = InvestmentTable.listView();

    // Fills tab (SM-441: the fills of the shown item from the SM-435 history)
    private final GuiElement fillsTab = new Tab();
    private final SortableListHeader<FillRow> fillsHeader = new SortableListHeader<>();
    private final VerticalListView fillsList = InvestmentTable.listView();
    private List<FillRow> fillRows = new ArrayList<>();
    /** Item and account revision the fills were last loaded for; reloaded when either changes. */
    private @Nullable String fillsKey;
    private long fillsRequested;

    private @Nullable InvestmentSnapshot.Item shownItem;
    private List<OrderRow> tpslRows = new ArrayList<>(), pendingRows = new ArrayList<>();

    InvestmentPositionPanel(InvestmentTradeView view)
    {
        this.view = view;
        setEnableBackground(true);

        // Position tab
        String[] keyNames = {"size", "entry_price", "price", "pl", "position_value",
                "isolated_balance", "required_margin", "free_in_balance", "liquidation_at", "margin_call_at"};
        String[] tipNames = {"size", "entry", "price", "pl", "position_value", "iso", "required", "isofree", "liq_at", "mc_at"};
        for (int k = 0; k < keys.length; k++)
        {
            keys[k] = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr(keyNames[k])), tipNames[k]);
            values[k] = InvestmentUi.value();
            positionTab.addChild(keys[k]);
            positionTab.addChild(values[k]);
        }
        closeBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("close_position"), this::closePosition), "close_all");
        addBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("add_margin"),
                () -> view.openDialog(InvestmentTransferDialog.Mode.MOVE_MARGIN, true)), "add");
        removeBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("remove_margin"),
                () -> view.openDialog(InvestmentTransferDialog.Mode.MOVE_MARGIN, false)), "rem");
        addTpBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("add_take_profit"), this::addTakeProfit), "add_tp");
        emptyHint.setTextColor(InvestmentUi.TEXT_DIM);
        dragHint.setTextColor(InvestmentUi.TEXT_DIM);
        dragHint.setTextFontScale(0.6f);
        tpslHeader.setColumns(List.of(
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.kind"), 1.2f, Alignment.LEFT, Comparator.comparing(OrderRow::kind)).tooltip(InvestmentUi.tr("tip.kind")),
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.price"), 1f, Alignment.RIGHT, Comparator.comparingLong(OrderRow::price)).tooltip(InvestmentUi.tr("tip.orders_price")),
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.amount"), 1f, Alignment.RIGHT, Comparator.comparingLong(OrderRow::amount)).tooltip(InvestmentUi.tr("tip.amount")),
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.est_pl"), 1.4f, Alignment.RIGHT, Comparator.comparingLong(OrderRow::third)).tooltip(InvestmentUi.tr("tip.est_pl")),
                SortableListHeader.Column.<OrderRow>fixed("", 14, Alignment.CENTER, null)));
        tpslHeader.setOnSortChanged(this::refillLists);
        for (GuiElement e : new GuiElement[]{headLabel, emptyLabel, emptyHint, closeBtn, addBtn, removeBtn, tpslTitle,
                tpslHeader, tpslList, addTpBtn, dragHint})
            positionTab.addChild(e);

        // Pending orders tab
        pendingHeader.setColumns(List.of(
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.kind"), 1.2f, Alignment.LEFT, Comparator.comparing(OrderRow::kind)).tooltip(InvestmentUi.tr("tip.kind")),
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.price"), 1f, Alignment.RIGHT, Comparator.comparingLong(OrderRow::price)).tooltip(InvestmentUi.tr("tip.orders_price")),
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.amount"), 1f, Alignment.RIGHT, Comparator.comparingLong(OrderRow::amount)).tooltip(InvestmentUi.tr("tip.amount")),
                SortableListHeader.Column.<OrderRow>flexible(InvestmentUi.tr("col.reserved"), 1.2f, Alignment.RIGHT, Comparator.comparingLong(OrderRow::third)).tooltip(InvestmentUi.tr("tip.reserved")),
                SortableListHeader.Column.<OrderRow>fixed("", 14, Alignment.CENTER, null)));
        pendingHeader.setOnSortChanged(this::refillLists);
        pendingTab.addChild(pendingHeader);
        pendingTab.addChild(pendingList);

        fillsHeader.setColumns(List.of(
                SortableListHeader.Column.<FillRow>flexible(InvestmentUi.tr("col.time"), 1.2f, Alignment.LEFT, Comparator.comparingLong(FillRow::time)),
                SortableListHeader.Column.<FillRow>flexible(InvestmentUi.tr("col.side"), 0.7f, Alignment.LEFT, Comparator.comparingLong(FillRow::volume)).tooltip(InvestmentUi.tr("tip.side")),
                SortableListHeader.Column.<FillRow>flexible(InvestmentUi.tr("col.amount"), 1f, Alignment.RIGHT, Comparator.comparingLong(r -> Math.abs(r.volume()))).tooltip(InvestmentUi.tr("tip.amount")),
                SortableListHeader.Column.<FillRow>flexible(InvestmentUi.tr("col.price"), 1f, Alignment.RIGHT, Comparator.comparingLong(FillRow::price)),
                SortableListHeader.Column.<FillRow>flexible(InvestmentUi.tr("col.realized"), 1.2f, Alignment.RIGHT, Comparator.comparingLong(FillRow::realized)).tooltip(InvestmentUi.tr("tip.fill_realized")),
                SortableListHeader.Column.<FillRow>flexible(InvestmentUi.tr("col.by"), 1.1f, Alignment.LEFT, Comparator.comparing(FillRow::cause))));
        fillsHeader.setSort(0, false); // newest first
        fillsHeader.setOnSortChanged(this::refillFills);
        fillsTab.addChild(fillsHeader);
        fillsTab.addChild(fillsList);

        tabs.setTextFontScale(InvestmentUi.FONT);
        tabs.addTab(InvestmentUi.tr("tab.position"), positionTab);
        pendingTitle = new Label(InvestmentUi.tr("tab.pending", 0));
        pendingTitle.setEnableBackground(true);
        pendingTitle.setTextFontScale(InvestmentUi.FONT);
        pendingTitle.setAlignment(Alignment.CENTER);
        pendingTitle.setWidth(pendingTitle.getTextWidth(InvestmentUi.tr("tab.pending", 999)) + 16);
        tabs.addTab(pendingTitle, pendingTab);
        tabs.addTab(InvestmentUi.tr("tab.fills"), fillsTab);
        tabs.setTitleElementHoverTooltipSupplier(k -> InvestmentUi.tr(k == 0 ? "tip.tab_position" : k == 1 ? "tip.tab_pending" : "tip.tab_fills"));
        addChild(tabs);
    }

    // ── actions ──────────────────────────────────────────────────────────────

    private void closePosition()
    {
        InvestmentSnapshot.Item i = view.item();
        if (i == null || i.size() == 0) return;
        view.order(-i.size(), i.isolated(), i.leverage(), true);
    }

    /** Adds a take profit 5 % beyond the price for the part of the position no take profit covers yet. */
    private void addTakeProfit()
    {
        InvestmentSnapshot.Item i = view.item();
        if (i == null || i.size() == 0) return;
        long free = freeForTakeProfit(i);
        if (free <= 0) return;
        long price = view.price() * (i.size() > 0 ? 105 : 95) / 100;
        view.limit(Action.PLACE_TAKE_PROFIT, 0, free, price, false, 0);
    }

    private static long freeForTakeProfit(InvestmentSnapshot.Item i)
    {
        long covered = 0;
        for (InvestmentSnapshot.Resting r : i.orders())
            if (r.takeProfit()) covered += Math.abs(r.volume());
        return Math.abs(i.size()) - covered;
    }

    // ── refresh ──────────────────────────────────────────────────────────────

    /** Updates the numbers and, when the item changed, the order lists. */
    void refresh()
    {
        InvestmentSnapshot s = view.snapshot();
        InvestmentSnapshot.Item i = view.item();
        String name = view.itemID() == null ? "" : view.itemID().getStack().getHoverName().getString();
        boolean open = i != null && i.size() != 0;
        boolean locked = view.isLocked();
        emptyLabel.setText(InvestmentUi.tr("no_position", name));
        emptyLabel.setEnabled(!open);
        emptyHint.setEnabled(!open);
        headLabel.setEnabled(open);
        for (int k = 0; k < keys.length; k++)
        {
            keys[k].setEnabled(open);
            values[k].setEnabled(open);
        }
        closeBtn.setEnabled(open);
        addBtn.setEnabled(open && i.isolated());
        removeBtn.setEnabled(open && i.isolated());
        closeBtn.setInteractive(!locked && open && !i.orderPending() && !i.liquidating());
        addBtn.setInteractive(!locked);
        removeBtn.setInteractive(!locked && open && i.available() > 0);
        addTpBtn.setInteractive(!locked && open && freeForTakeProfit(i) > 0);

        if (open && s != null)
        {
            long scale = InvestmentTradeView.scale();
            long entryPrice = InvestmentMath.mulDiv(i.entryValue(), scale, Math.abs(i.size()));
            long base = i.isolated() ? i.isolatedBalance() : s.mainBalance();
            headLabel.setText(name + "  " + InvestmentUi.tr(i.size() > 0 ? "long" : "short") + " "
                    + (i.size() > 0 ? "+" : "") + InvestmentUi.amount(i.size()) + "  ·  "
                    + InvestmentUi.tr(i.isolated() ? "isolated" : "cross") + "  ·  " + i.leverage() + "x");
            values[0].setText((i.size() > 0 ? "+" : "") + InvestmentUi.amount(i.size()));
            values[1].setText(InvestmentUi.money(entryPrice));
            values[2].setText(InvestmentUi.money(i.price()));
            values[3].setText(InvestmentUi.profit(i.unrealized(), base));
            values[3].setTextColor(i.unrealized() < 0 ? InvestmentUi.TEXT_WARN : 0xFF7CFF9C);
            values[4].setText(InvestmentUi.money(InvestmentMath.marketValue(i.size(), i.price(), scale)));
            keys[5].setText(InvestmentUi.tr(i.isolated() ? "isolated_balance" : "main_balance"));
            values[5].setText(InvestmentUi.money(base));
            values[6].setText(InvestmentUi.money(i.requiredMargin()));
            values[7].setText(InvestmentUi.money(i.available()));
            values[8].setText(target(i.liquidationPrice(), i.price(), !i.isolated()));
            values[9].setText(target(view.thresholdPrice(i.size(), i.entryValue(), i.isolated(), i.isolatedBalance(),
                    s.marginCallFraction()), i.price(), !i.isolated()));
        }

        if (!java.util.Objects.equals(i, shownItem))
        {
            shownItem = i;
            buildRows(s, i);
            refillLists();
        }
        pendingTitle.setText(InvestmentUi.tr("tab.pending", pendingRows.size()));
    }

    private static String target(long target, long price, boolean cross)
    {
        if (target <= 0) return "--";
        String pct = price > 0 ? " (" + InvestmentUi.percent((double) (target - price) / price) + ")" : "";
        return InvestmentUi.money(target) + pct + (cross ? " *" : "");
    }

    private void buildRows(@Nullable InvestmentSnapshot s, @Nullable InvestmentSnapshot.Item i)
    {
        tpslRows = new ArrayList<>();
        pendingRows = new ArrayList<>();
        if (s == null || i == null) return;
        long scale = InvestmentTradeView.scale();
        long size = i.size();
        long entryPrice = size == 0 ? 0 : InvestmentMath.mulDiv(i.entryValue(), scale, Math.abs(size));
        long base = i.isolated() ? i.isolatedBalance() : s.mainBalance();
        for (InvestmentSnapshot.Resting r : i.orders())
        {
            long amount = Math.abs(r.volume());
            Runnable cancel = () -> view.limit(Action.CANCEL, r.id(), 0, 0, false, 0);
            if (r.takeProfit())
            {
                long pl = estimatedProfit(size, entryPrice, r.price(), amount, scale);
                OrderRow row = new OrderRow(InvestmentUi.tr("kind.take_profit"), r.price(), amount, pl, InvestmentUi.profit(pl, base), cancel);
                tpslRows.add(row);
                pendingRows.add(row);
            }
            else
            {
                long reserve = InvestmentMath.entryReserve(r.volume(), r.price(), i.leverage(), scale);
                pendingRows.add(new OrderRow(InvestmentUi.tr("kind.limit_entry"), r.price(), amount, reserve,
                        InvestmentUi.money(reserve), cancel));
            }
        }
        if (i.stopLoss() > 0 && size != 0)
        {
            long amount = Math.abs(size);
            long pl = estimatedProfit(size, entryPrice, i.stopLoss(), amount, scale);
            Runnable cancel = () -> view.limit(Action.SET_STOP_LOSS, 0, 0, 0, false, 0);
            tpslRows.add(new OrderRow(InvestmentUi.tr("kind.stop_loss"), i.stopLoss(), amount, pl, InvestmentUi.profit(pl, base), cancel));
            pendingRows.add(new OrderRow(InvestmentUi.tr("kind.stop_loss"), i.stopLoss(), amount, 0, "--", cancel));
        }
    }

    /** Profit realized by closing {@code amount} of the position at {@code price}. */
    private static long estimatedProfit(long size, long entryPrice, long price, long amount, long scale)
    {
        long diff = size > 0 ? price - entryPrice : entryPrice - price;
        return InvestmentMath.mulDiv(diff, amount, scale);
    }

    private void refillLists()
    {
        InvestmentTable.refill(tpslHeader, tpslList, tpslRows, InvestmentPositionPanel::orderCells);
        InvestmentTable.refill(pendingHeader, pendingList, pendingRows, InvestmentPositionPanel::orderCells);
    }

    private static List<GuiElement> orderCells(OrderRow row)
    {
        Label kind = InvestmentUi.label(row.kind());
        Label price = InvestmentTable.num(InvestmentUi.money(row.price()), 0, false);
        Label amount = InvestmentTable.num(InvestmentUi.amount(row.amount()), 0, false);
        Label third = InvestmentTable.num(row.thirdText(), row.third() < 0 ? -1 : 0, true);
        Button cancel = InvestmentUi.tip(InvestmentUi.button("x", row.cancel()), "cancel");
        return List.of(kind, price, amount, third, cancel);
    }

    // ── Fills tab (SM-441) ───────────────────────────────────────────────────

    /** Loads the fills while the Fills tab is open and the item or the account changed. */
    private void updateFills()
    {
        InvestmentSnapshot s = view.snapshot();
        net.kroia.banksystem.util.ItemID id = view.itemID();
        if (tabs.getSelectedTab() != 2 || s == null || id == null) return;
        String key = view.accountNr() + "/" + id + "/" + s.revision();
        long now = System.currentTimeMillis();
        if (key.equals(fillsKey) || now - fillsRequested < FILLS_RELOAD_MS) return;
        fillsKey = key;
        fillsRequested = now;
        int nr = view.accountNr();
        // SM-436: the server filters the fills to this item; the newest MAX_PAGE of them are shown
        BACKEND_INSTANCES.NETWORKING.INVESTMENT_HISTORY_REQUEST.sendRequestToServer(new InvestmentHistoryRequest.InputData(
                        nr, InvestmentHistory.PageKind.FILLS, 0, InvestmentHistory.MAX_PAGE, false, id))
                .thenAccept(page -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
                    if (page == null || nr != view.accountNr() || !id.equals(view.itemID())) return;
                    List<FillRow> rows = new ArrayList<>();
                    for (InvestmentHistory.Fill f : page.fills())
                        rows.add(new FillRow(f.time(), f.volume(), f.price(), f.realized(), InvestmentUi.cause(f.cause())));
                    fillRows = rows;
                    refillFills();
                }));
    }

    private void refillFills()
    {
        InvestmentTable.refill(fillsHeader, fillsList, fillRows, r -> List.of(
                InvestmentUi.label(InvestmentUi.time(r.time())),
                InvestmentUi.label(InvestmentUi.tr(r.volume() >= 0 ? "side.buy" : "side.sell")),
                InvestmentTable.num(InvestmentUi.amount(Math.abs(r.volume())), 0, false),
                InvestmentTable.num(InvestmentUi.money(r.price()), 0, false),
                InvestmentTable.num(r.realized() == 0 ? "--" : InvestmentUi.signedMoney(r.realized()), r.realized(), true),
                InvestmentUi.label(r.cause())));
    }

    /** @return the fill rows of the shown item (GUI tests) */
    public List<FillRow> getFillRows() { return fillRows; }

    /** @return the rows of the pending-orders list (GUI tests) */
    public List<OrderRow> getPendingRows() { return pendingRows; }
    /** @return the tabs (GUI tests) */
    public TabElement getTabs() { return tabs; }

    // ── layout ───────────────────────────────────────────────────────────────

    @Override
    protected void render()
    {
        updateFills();
    }

    @Override
    protected void layoutChanged()
    {
        tabs.setBounds(0, 0, getWidth(), getHeight());
    }

    /** Content of one tab; lays its children out when the tab element sizes it. */
    private final class Tab extends GuiElement
    {
        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            int p = 3, w = getWidth() - 2 * p, h = getHeight();
            if (this == positionTab) layoutPosition(p, w, h);
            else if (this == pendingTab) InvestmentTable.place(pendingHeader, pendingList, p, p, w, h - 2 * p);
            else InvestmentTable.place(fillsHeader, fillsList, p, p, w, h - 2 * p);
        }
    }

    private void layoutPosition(int p, int w, int h)
    {
        headLabel.setBounds(p, p, w, ROW);
        emptyLabel.setBounds(p, p, w, ROW);
        emptyHint.setBounds(p, p + ROW, w, ROW);
        int colW = Math.max(60, w * 2 / 5) / 2;
        int y0 = p + ROW + 2;
        for (int k = 0; k < keys.length; k++)
        {
            int col = k / 5, rowIdx = k % 5;
            int x = p + col * (2 * colW + 4);
            keys[k].setBounds(x, y0 + rowIdx * ROW, colW, ROW);
            values[k].setBounds(x + colW, y0 + rowIdx * ROW, colW, ROW);
        }
        int btnY = y0 + 5 * ROW + 3;
        int btnW = (4 * colW + 4 - 8) / 3;
        closeBtn.setBounds(p, btnY, btnW, ROW + 2);
        addBtn.setBounds(closeBtn.getRight() + 4, btnY, btnW, ROW + 2);
        removeBtn.setBounds(addBtn.getRight() + 4, btnY, btnW, ROW + 2);
        int listX = p + 4 * colW + 12;
        int listW = p + w - listX;
        tpslTitle.setBounds(listX, p, listW, ROW);
        int bottomH = ROW + 2;
        InvestmentTable.place(tpslHeader, tpslList, listX, tpslTitle.getBottom(), listW,
                Math.max(0, h - tpslTitle.getBottom() - bottomH - 9 - p));
        addTpBtn.setBounds(listX, tpslList.getBottom() + 1, listW / 3, bottomH);
        dragHint.setBounds(listX, addTpBtn.getBottom(), listW, 9);
    }
}
