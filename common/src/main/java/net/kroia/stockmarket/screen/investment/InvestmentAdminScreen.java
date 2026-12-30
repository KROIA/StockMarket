package net.kroia.stockmarket.screen.investment;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.GuiColors;
import net.kroia.modutilities.gui.client.ClientCompat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CloseButton;
import net.kroia.modutilities.gui.elements.QuestionWindow;
import net.kroia.modutilities.gui.screens.InfoScreen;
import net.kroia.modutilities.gui.screens.QuestionScreen;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.SortableListHeader;
import net.kroia.modutilities.gui.elements.SortableListHeader.Column;
import net.kroia.modutilities.gui.elements.TabElement;
import net.kroia.modutilities.gui.elements.VerticalListView;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentAdminAction;
import net.kroia.stockmarket.investment.InvestmentAdminAction.Kind;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentHistory.ClosedPosition;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.networking.request.InvestmentAdminRequest;
import net.kroia.stockmarket.networking.request.InvestmentAdminRequest.Status;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * SM-443: the investment admin screen (design section 11, mockup frames 10 and 11), opened from BankSystem's account
 * management screen. It shows the investment account of any bank account as the player sees it (money, open positions,
 * pending orders, History and Events), both locks, and the virtual bank per market over all accounts.
 * <p>
 * Admin actions are not applied at once: each click adds an entry to the "Pending changes" list, where it can be
 * removed again. The orange save button counts them and opens a confirmation that lists every action with its effect
 * in money; the save sends the action list (not a copy of the screen) with the revision the admin loaded. If the account
 * changed in the meantime the master rejects the whole list and the screen reloads with a notice.
 * <p>
 * The state is polled every {@link #POLL_TICKS} ticks. The loaded revision stays fixed while the admin edits, so a change
 * of the account shows as a hint and makes the save fail instead of being merged silently.
 */
public class InvestmentAdminScreen extends StockMarketGuiScreen
{
    private static final int POLL_TICKS = 40, P = 4, ROW = 12, BTN_H = 13;

    // ── row data (records: a list is rebuilt only when its rows changed) ────

    /** One open position; {@code locked} and {@code closeQueued} include the queued actions. */
    record PositionRow(ItemID item, String name, boolean isolated, int leverage, long size, long entry, long price, long pl,
                       long base, long liquidation, boolean locked, boolean closeQueued) {}

    /** One pending order; {@code orderId} -1 is the stop loss. */
    record OrderRow(ItemID item, String name, long orderId, String kind, boolean buy, long amount, boolean all, long price,
                    long reserved, boolean cancelQueued) {}

    /** The main balance ({@code item == null}) or the isolated balance of an item. */
    record MoneyRow(@Nullable ItemID item, String name, long balance) {}

    /** One market of the virtual bank; {@code item == null} is the "All markets" row. */
    record BankRow(@Nullable ItemID item, String name, long openLong, long openShort, long realized, long shortfall, long result) {}

    /** One event line. */
    record EventRow(long id, long time, String text) {}

    /** A queued action with its one-line text and its text with the effect in money. */
    record Pending(InvestmentAdminAction action, String text, String effect) {}

    private final int accountNr;
    private String accountName = "";
    private @Nullable InvestmentAdminRequest.OutputData data;
    /** The revision the admin loaded; -1 until the first answer. */
    private long baseRevision = -1;
    private boolean changedSinceLoad;
    private boolean requestRunning;
    private int pollTicks;
    private final List<Pending> queue = new ArrayList<>();

    private final CloseButton closeButton = new CloseButton(this::onClose);
    private final Label titleLabel = InvestmentUi.label("");
    private final Button saveBtn = InvestmentUi.tip(InvestmentUi.button("", () -> save(false)), "admin_save");
    private final Label bankLockLabel = InvestmentUi.tip(InvestmentUi.label(""), "admin_bank_lock");
    private final Label invLockLabel = InvestmentUi.tip(InvestmentUi.label(""), "admin_inv_lock");
    private final Label revisionLabel = InvestmentUi.tip(InvestmentUi.label(""), "admin_revision");
    private final Label hintLabel = InvestmentUi.label("");
    /** SM-503: shown next to the "account changed" notice: drops the queued actions and loads the account again. */
    private final Button reloadBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("admin.reload"), this::reload), "admin_reload");

    private final Label moneyTitle = InvestmentUi.label(InvestmentUi.tr("admin.money"));
    private final SortableListHeader<MoneyRow> moneyHeader = new SortableListHeader<>();
    private final VerticalListView moneyList = InvestmentTable.listView();
    private final Label unrealLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("portfolio.unrealized_pl")), "unreal");
    private final Label unrealValue = InvestmentUi.value();
    private final Label equityLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("equity")), "equity");
    private final Label equityValue = InvestmentUi.value();

    private final Button lockBtn = InvestmentUi.tip(InvestmentUi.button("", this::toggleAccountLock), "admin_lock_account");
    private final Button payOutBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("admin.pay_out"), () -> queueSingle(Kind.PAY_OUT)), "admin_pay_out");
    private final Button clearBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("admin.clear"), () -> queueSingle(Kind.CLEAR_ACCOUNT)), "admin_clear");

    private final Label pendingTitle = InvestmentUi.tip(InvestmentUi.label(""), "admin_pending");
    private final VerticalListView pendingList = InvestmentTable.listView();

    private final TabElement tabs = new TabElement();
    private final SortableListHeader<PositionRow> positionsHeader = new SortableListHeader<>();
    private final VerticalListView positionsList = InvestmentTable.listView();
    private final SortableListHeader<OrderRow> ordersHeader = new SortableListHeader<>();
    private final VerticalListView ordersList = InvestmentTable.listView();
    private final SortableListHeader<ClosedPosition> historyHeader = new SortableListHeader<>();
    private final VerticalListView historyList = InvestmentTable.listView();
    private final SortableListHeader<EventRow> eventsHeader = new SortableListHeader<>();
    private final VerticalListView eventsList = InvestmentTable.listView();

    /** SM-450: opens the market statistics (open interest and its history). */
    private final Button statsBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("stats.open"),
            () -> InvestmentMarketStatsScreen.open(this)), "stats_open");
    private final Label bankTitle = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("admin.bank_title")), "admin_bank_table");
    private final SortableListHeader<BankRow> bankHeader = new SortableListHeader<>();
    private final VerticalListView bankList = InvestmentTable.listView();

    private List<MoneyRow> moneyRows = List.of();
    private List<PositionRow> positionRows = List.of();
    private List<OrderRow> orderRows = List.of();
    private List<ClosedPosition> historyRows = List.of();
    private List<EventRow> eventRows = List.of();
    private List<BankRow> bankRows = List.of();
    private List<Pending> shownQueue = List.of();

    /**
     * @param accountNr the bank account whose investment account is shown
     * @param parent    the screen to return to (BankSystem's account management screen)
     */
    public InvestmentAdminScreen(int accountNr, Screen parent)
    {
        super(Component.translatable(InvestmentUi.KEY + "admin.screen_title"), parent);
        this.accountNr = accountNr;
        hintLabel.setTextColor(GuiColors.WARNING_TEXT);
        for (Label l : new Label[]{bankLockLabel, invLockLabel, revisionLabel}) l.setTextColor(InvestmentUi.TEXT_DIM);

        moneyHeader.setColumns(List.of(
                col("admin.col_pool", 2f, GuiElement.Alignment.LEFT, Comparator.comparing(MoneyRow::name), null),
                col("admin.col_balance", 1.5f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(MoneyRow::balance), null),
                Column.<MoneyRow>fixed("", 36, GuiElement.Alignment.CENTER, null)));
        moneyHeader.setOnSortChanged(this::refillMoney);
        positionColumns();
        positionsHeader.setSort(6, false);
        positionsHeader.setOnSortChanged(this::refillPositions);
        ordersHeader.setColumns(List.of(
                col("col.item", 1.4f, GuiElement.Alignment.LEFT, Comparator.comparing(OrderRow::name), null),
                col("col.kind", 1.2f, GuiElement.Alignment.LEFT, Comparator.comparing(OrderRow::kind), "tip.kind"),
                col("col.side", 0.6f, GuiElement.Alignment.LEFT, Comparator.comparing(OrderRow::buy), "tip.side"),
                col("col.amount", 1f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(OrderRow::amount), "tip.amount"),
                col("col.price", 1.4f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(OrderRow::price), "tip.orders_price"),
                col("col.reserved", 1.1f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(OrderRow::reserved), "tip.reserved"),
                Column.<OrderRow>fixed("", 50, GuiElement.Alignment.CENTER, null)));
        ordersHeader.setSort(0, true);
        ordersHeader.setOnSortChanged(this::refillOrders);
        historyHeader.setColumns(List.of(
                col("col.item", 1.4f, GuiElement.Alignment.LEFT, Comparator.comparing((ClosedPosition c) -> InvestmentIndices.name(c.item())), null),
                col("col.side", 0.6f, GuiElement.Alignment.LEFT, Comparator.comparing((ClosedPosition c) -> c.largestSize() > 0), "tip.side"),
                col("size", 0.6f, GuiElement.Alignment.RIGHT, Comparator.comparingLong((ClosedPosition c) -> Math.abs(c.largestSize())), "tip.size"),
                col("col.entry", 0.8f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::entryPrice), "tip.entry"),
                col("col.exit", 0.8f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::exitPrice), "tip.exit"),
                col("pl", 1.6f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::profit), "tip.history_pl"),
                col("col.ended_by", 1.2f, GuiElement.Alignment.LEFT, Comparator.comparing((ClosedPosition c) -> InvestmentUi.cause(c.endedBy())), "tip.ended_by"),
                col("col.closed", 1.3f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(ClosedPosition::closedMs), null)));
        historyHeader.setSort(7, false);
        historyHeader.setOnSortChanged(this::refillHistory);
        eventsHeader.setColumns(List.of(
                col("col.time", 1f, GuiElement.Alignment.LEFT, Comparator.comparingLong(EventRow::id), null),
                col("col.event", 6f, GuiElement.Alignment.LEFT, Comparator.comparing(EventRow::text), null)));
        eventsHeader.setSort(0, false);
        eventsHeader.setOnSortChanged(this::refillEvents);
        bankHeader.setColumns(List.of(
                col("admin.col_market", 1.6f, GuiElement.Alignment.LEFT, Comparator.comparing(BankRow::name), null),
                col("admin.col_oi_long", 1f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(BankRow::openLong), "tip.admin_oi"),
                col("admin.col_oi_short", 1f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(BankRow::openShort), "tip.admin_oi"),
                col("admin.col_net", 1f, GuiElement.Alignment.RIGHT, Comparator.comparingLong((BankRow r) -> r.openLong() - r.openShort()), "tip.admin_oi"),
                col("admin.col_realized", 1.2f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(BankRow::realized), "tip.admin_realized"),
                col("admin.col_shortfall", 1f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(BankRow::shortfall), "tip.admin_shortfall"),
                col("admin.col_result", 1.2f, GuiElement.Alignment.RIGHT, Comparator.comparingLong(BankRow::result), "tip.admin_result")));
        bankHeader.setSort(6, true);
        bankHeader.setOnSortChanged(this::refillBank);

        tabs.setTextFontScale(InvestmentUi.FONT);
        tabs.addTab(InvestmentUi.tr("admin.tab_positions"), new ListTab(positionsHeader, positionsList));
        tabs.addTab(InvestmentUi.tr("admin.tab_orders"), new ListTab(ordersHeader, ordersList));
        tabs.addTab(InvestmentUi.tr("tab.history"), new ListTab(historyHeader, historyList));
        tabs.addTab(InvestmentUi.tr("tab.events"), new ListTab(eventsHeader, eventsList));

        for (GuiElement e : new GuiElement[]{closeButton, titleLabel, saveBtn, bankLockLabel, invLockLabel, revisionLabel, hintLabel, reloadBtn,
                moneyTitle, moneyHeader, moneyList, unrealLabel, unrealValue, equityLabel, equityValue,
                lockBtn, payOutBtn, clearBtn, pendingTitle, pendingList, tabs, bankTitle, statsBtn, bankHeader, bankList})
            addElement(e);
        refreshAll();

        BACKEND_INSTANCES.BANK_SYSTEM_API.getClientBankManager().getBankAccountDataAsync(accountNr)
                .thenAccept(d -> Minecraft.getInstance().execute(() -> {
                    if (d != null) accountName = d.accountName;
                    refreshHeader();
                }));
        poll();
    }

    private static <T> Column<T> col(String key, float weight, GuiElement.Alignment alignment, Comparator<T> comparator, @Nullable String tip)
    {
        return InvestmentTable.col(key, weight, alignment, comparator, tip);
    }

    /**
     * Opens the screen.
     *
     * @param accountNr the bank account
     * @param parent    the screen to return to
     */
    public static void open(int accountNr, Screen parent)
    {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(new InvestmentAdminScreen(accountNr, parent));
    }

    /** SM-550: X, Esc and the close key ask while changes are queued. */
    @Override
    public void onClose()
    {
        if (queue.isEmpty()) leave();
        else askUnsaved(() -> {
            queue.clear();
            leave();
        }, true);
    }

    private void leave()
    {
        super.onClose();
    }

    /** SM-550: "Reload" asks before it drops the queued changes. */
    private void reload()
    {
        if (queue.isEmpty()) poll(true);
        else askUnsaved(() -> {
            queue.clear();
            poll(true);
        }, false);
    }

    /**
     * SM-550: the unsaved-changes question. "Save" is greyed out once the account changed: the master would refuse it
     * and the queued actions would be lost.
     *
     * @param closeAfter leave the screen once the master confirmed the save
     */
    private void askUnsaved(Runnable onDiscard, boolean closeAfter)
    {
        QuestionScreen question = QuestionScreen.unsavedChanges(this, onDiscard, () -> save(closeAfter));
        if (changedSinceLoad) question.disableAction(InvestmentUi.tr("admin.changed_hint"));
        ClientCompat.setScreen(question);
    }

    // ── loading ──────────────────────────────────────────────────────────────

    @Override
    public void tick()
    {
        super.tick();
        InvestmentIndices.refreshIfStale(); // SM-468: names of the index rows
        if (InvestmentIndices.version() != seenIndexVersion)
        {
            seenIndexVersion = InvestmentIndices.version();
            refreshAll();
        }
        if (++pollTicks >= POLL_TICKS) poll();
    }

    /** Loads the account; the answer is shown on the client thread. */
    private void poll()
    {
        poll(false);
    }

    /** @param reload true = take the loaded revision as the new base (the Reload button) */
    private void poll(boolean reload)
    {
        pollTicks = 0;
        if (requestRunning) return;
        requestRunning = true;
        BACKEND_INSTANCES.NETWORKING.INVESTMENT_ADMIN_REQUEST.sendRequestToServer(InvestmentAdminRequest.InputData.get(accountNr))
                .thenAccept(out -> Minecraft.getInstance().execute(() -> {
                    requestRunning = false;
                    onData(out, reload);
                }));
    }

    /**
     * Takes a loaded state.
     *
     * @param reload true = take its revision as the new base (after a save or a rejected one)
     */
    private void onData(@Nullable InvestmentAdminRequest.OutputData out, boolean reload)
    {
        if (out == null || out.snapshot() == null) return;
        data = out;
        long revision = out.snapshot().revision();
        if (reload || baseRevision < 0)
        {
            baseRevision = revision;
            changedSinceLoad = false;
        }
        else if (revision != baseRevision) changedSinceLoad = true;
        refreshAll();
    }

    // ── queue ────────────────────────────────────────────────────────────────

    private static boolean sameTarget(InvestmentAdminAction a, InvestmentAdminAction b)
    {
        return a.kind() == b.kind() && a.item().equals(b.item()) && a.orderId() == b.orderId();
    }

    /** Adds an action; a queued action on the same target (same kind, item, order) is replaced. */
    private void queue(InvestmentAdminAction action)
    {
        queue.removeIf(p -> sameTarget(p.action(), action));
        queue.add(new Pending(action, describe(action, false), describe(action, true)));
        refreshAll();
    }

    private void unqueue(Pending p)
    {
        queue.remove(p);
        refreshAll();
    }

    private void queueSingle(Kind kind)
    {
        if (queue.stream().anyMatch(p -> p.action().kind() == kind)) return;
        queue(InvestmentAdminAction.of(kind));
    }

    private boolean isQueued(Kind kind, ItemID item, long orderId)
    {
        return queue.stream().anyMatch(p -> p.action().kind() == kind && p.action().item().equals(item) && p.action().orderId() == orderId);
    }

    /** The lock state after the queued actions: the queued flag if there is one, else the current state. */
    private boolean effectiveLock(Kind kind, ItemID item, boolean current)
    {
        for (Pending p : queue)
            if (p.action().kind() == kind && p.action().item().equals(item)) return p.action().flag();
        return current;
    }

    /** Queues the opposite of the lock state after the queued actions; a toggle back to the current state just unqueues. */
    private void toggleLock(Kind kind, ItemID item, boolean current)
    {
        boolean target = !effectiveLock(kind, item, current);
        queue.removeIf(p -> p.action().kind() == kind && p.action().item().equals(item));
        if (target != current)
        {
            InvestmentAdminAction a = InvestmentAdminAction.of(kind, item, 0, 0, target);
            queue.add(new Pending(a, describe(a, false), describe(a, true)));
        }
        refreshAll();
    }

    private void toggleAccountLock()
    {
        InvestmentSnapshot s = snapshot();
        if (s != null) toggleLock(Kind.LOCK_ACCOUNT, ItemID.INVALID_ID, s.locked());
    }

    /** One line for an action; with the effect in money behind it when {@code withEffect}. */
    private String describe(InvestmentAdminAction a, boolean withEffect)
    {
        InvestmentSnapshot s = snapshot();
        String item = a.item().isValid() ? InvestmentIndices.name(a.item()) : "";
        InvestmentSnapshot.Item i = s == null || !a.item().isValid() ? null : find(s, a.item());
        String text;
        String effect = InvestmentUi.tr("admin.eff_none");
        switch (a.kind())
        {
            case CLOSE_POSITION -> {
                long size = i == null ? 0 : i.size();
                text = InvestmentUi.tr("admin.act_close", item, InvestmentUi.tr(size >= 0 ? "long" : "short"),
                        InvestmentUi.amount(Math.abs(size)), i == null ? "--" : InvestmentUi.money(i.price()));
                if (i != null) effect = InvestmentUi.tr("admin.eff_realizes",
                        InvestmentUi.profit(i.unrealized(), i.isolated() ? i.isolatedBalance() : s.mainBalance()));
            }
            case CANCEL_ORDER -> {
                text = a.orderId() < 0 ? InvestmentUi.tr("admin.act_cancel_stop", item) : InvestmentUi.tr("admin.act_cancel", item, a.orderId());
                if (i != null && a.orderId() >= 0)
                    for (InvestmentSnapshot.Resting r : i.orders())
                        if (r.id() == a.orderId() && !r.takeProfit())
                            effect = InvestmentUi.tr("admin.eff_releases", InvestmentUi.money(
                                    InvestmentMath.entryReserve(r.volume(), r.price(), i.leverage(), InvestmentTradeView.scale())));
            }
            case LOCK_ITEM -> text = InvestmentUi.tr(a.flag() ? "admin.act_lock_item" : "admin.act_unlock_item", item);
            case LOCK_ACCOUNT -> text = InvestmentUi.tr(a.flag() ? "admin.act_lock_account" : "admin.act_unlock_account");
            case SET_MAIN_BALANCE -> {
                long now = s == null ? 0 : s.mainBalance();
                text = InvestmentUi.tr("admin.act_set_main", InvestmentUi.money(now), InvestmentUi.money(a.amount()));
                effect = moneyEffect(a.amount() - now);
            }
            case SET_ISOLATED_BALANCE -> {
                long now = i == null ? 0 : i.isolatedBalance();
                text = InvestmentUi.tr("admin.act_set_isolated", item, InvestmentUi.money(now), InvestmentUi.money(a.amount()));
                effect = moneyEffect(a.amount() - now);
            }
            case PAY_OUT -> {
                text = InvestmentUi.tr("admin.act_pay_out");
                effect = InvestmentUi.tr("admin.eff_pays", InvestmentUi.money(s == null ? 0 : InvestmentTradeView.equity(s)));
            }
            case CLEAR_ACCOUNT -> {
                text = InvestmentUi.tr("admin.act_clear");
                effect = InvestmentUi.tr("admin.eff_removes", InvestmentUi.money(s == null ? 0 : s.mainBalance() + InvestmentTradeView.isolatedTotal(s)));
            }
            default -> text = a.kind().name();
        }
        return withEffect ? text + ": " + effect : text;
    }

    private static String moneyEffect(long delta)
    {
        return delta == 0 ? InvestmentUi.tr("admin.eff_none")
                : InvestmentUi.tr(delta > 0 ? "admin.eff_creates" : "admin.eff_removes", InvestmentUi.money(Math.abs(delta)));
    }

    private static @Nullable InvestmentSnapshot.Item find(InvestmentSnapshot s, ItemID id)
    {
        for (InvestmentSnapshot.Item i : InvestmentIndices.allItems(s)) // SM-468: index positions too
            if (i.itemID().equals(id)) return i;
        return null;
    }

    // ── save ─────────────────────────────────────────────────────────────────

    /** @param closeAfter leave the screen once the master confirmed the save */
    private void save(boolean closeAfter)
    {
        if (queue.isEmpty()) return;
        List<String> lines = new ArrayList<>();
        for (int k = 0; k < queue.size(); k++) lines.add((k + 1) + " - " + queue.get(k).effect());
        QuestionScreen question = new QuestionScreen(this, InvestmentUi.tr("admin.confirm_title", queue.size(), accountNr),
                String.join("\n", lines) + "\n\n" + InvestmentUi.tr("admin.confirm_warn"), QuestionWindow.word("save"), () -> send(closeAfter))
                .width(440);
        // R2: red for actions that pay out or clear an account
        if (queue.stream().anyMatch(p -> p.action().kind() == Kind.PAY_OUT || p.action().kind() == Kind.CLEAR_ACCOUNT))
            question.danger();
        ClientCompat.setScreen(question);
    }

    private void send(boolean closeAfter)
    {
        List<InvestmentAdminAction> actions = queue.stream().map(Pending::action).toList();
        requestRunning = true;
        BACKEND_INSTANCES.NETWORKING.INVESTMENT_ADMIN_REQUEST
                .sendRequestToServer(new InvestmentAdminRequest.InputData(accountNr, true, baseRevision, actions))
                .whenComplete((out, err) -> Minecraft.getInstance().execute(() -> {
                    requestRunning = false;
                    onSaved(err == null ? out : null, closeAfter);
                }));
    }

    private void onSaved(@Nullable InvestmentAdminRequest.OutputData out, boolean closeAfter)
    {
        Status status = out == null ? Status.FAILED : out.status();
        if (status == Status.OK || status == Status.REVISION_CHANGED || status == Status.INVALID)
        {
            queue.clear();
            onData(out, true);
        }
        if (status == Status.OK)
        {
            if (closeAfter && ClientCompat.screen() == this) leave();
            return;
        }
        // a late answer must not reopen a screen the player has left (a question over this screen still counts as open)
        if (ClientCompat.screen() != this && !(ClientCompat.screen() instanceof QuestionScreen)) return;
        String key = status == Status.REVISION_CHANGED ? "changed" : "status_" + status.name().toLowerCase(Locale.ROOT);
        ClientCompat.setScreen(new InfoScreen(this, InvestmentUi.tr("admin." + key + "_title"),
                InvestmentUi.tr("admin." + key + "_text")));
    }

    // ── display ──────────────────────────────────────────────────────────────

    private @Nullable InvestmentSnapshot snapshot()
    {
        return data == null ? null : data.snapshot();
    }

    private int seenIndexVersion = 0;

    private void refreshAll()
    {
        refreshHeader();
        refreshMoney();
        refreshPositionsAndOrders();
        refreshHistory();
        refreshBank();
        refreshQueue();
    }

    private void refreshHeader()
    {
        InvestmentSnapshot s = snapshot();
        titleLabel.setText(InvestmentUi.tr("admin.title", accountName, accountNr));
        saveBtn.setText(queue.isEmpty() ? InvestmentUi.tr("admin.save") : InvestmentUi.tr("admin.save_n", queue.size()));
        saveBtn.setInteractive(!queue.isEmpty());
        GuiColors.setButtonColor(saveBtn, queue.isEmpty() ? 0 : GuiColors.UNSAVED);
        hintLabel.setText(changedSinceLoad ? InvestmentUi.tr("admin.changed_hint") : "");
        reloadBtn.setEnabled(changedSinceLoad);
        if (s == null)
        {
            bankLockLabel.setText("");
            invLockLabel.setText("");
            revisionLabel.setText("");
            lockBtn.setText(InvestmentUi.tr("admin.lock_account"));
            return;
        }
        bankLockLabel.setText(InvestmentUi.tr(s.bankLocked() ? "admin.bank_locked" : "admin.bank_unlocked"));
        bankLockLabel.setTextColor(s.bankLocked() ? InvestmentUi.TEXT_WARN : InvestmentUi.TEXT_DIM);
        invLockLabel.setText(InvestmentUi.tr(s.locked() ? "admin.inv_locked" : "admin.inv_unlocked"));
        invLockLabel.setTextColor(s.locked() ? InvestmentUi.TEXT_WARN : InvestmentUi.TEXT_DIM);
        revisionLabel.setText(InvestmentUi.tr("admin.revision", s.revision()));
        boolean lock = effectiveLock(Kind.LOCK_ACCOUNT, ItemID.INVALID_ID, s.locked());
        lockBtn.setText(InvestmentUi.tr(lock ? "admin.unlock_account" : "admin.lock_account"));
        payOutBtn.setInteractive(!isQueued(Kind.PAY_OUT, ItemID.INVALID_ID, 0));
        clearBtn.setInteractive(!isQueued(Kind.CLEAR_ACCOUNT, ItemID.INVALID_ID, 0));
    }

    private void refreshMoney()
    {
        InvestmentSnapshot s = snapshot();
        List<MoneyRow> rows = new ArrayList<>();
        if (s != null)
        {
            rows.add(new MoneyRow(null, InvestmentUi.tr("admin.main_balance"), s.mainBalance()));
            for (InvestmentSnapshot.Item i : InvestmentIndices.allItems(s))
                if (i.isolated() && (i.isolatedBalance() != 0 || i.size() != 0))
                    rows.add(new MoneyRow(i.itemID(), InvestmentUi.tr("admin.isolated_of", InvestmentIndices.name(i.itemID())),
                            i.isolatedBalance()));
            long unreal = InvestmentTradeView.unrealized(s);
            unrealValue.setText(InvestmentUi.profit(unreal, s.paidIn()));
            unrealValue.setTextColor(unreal < 0 ? InvestmentUi.TEXT_WARN : unreal > 0 ? InvestmentUi.TEXT_GOOD : 0xFFFFFFFF);
            equityValue.setText(InvestmentUi.money(InvestmentTradeView.equity(s)));
        }
        else
        {
            unrealValue.setText("--");
            equityValue.setText("--");
        }
        if (rows.equals(moneyRows)) return;
        moneyRows = rows;
        refillMoney();
    }

    private void refreshPositionsAndOrders()
    {
        InvestmentSnapshot s = snapshot();
        List<PositionRow> positions = new ArrayList<>();
        List<OrderRow> orders = new ArrayList<>();
        long scale = InvestmentTradeView.scale();
        if (s != null)
            for (InvestmentSnapshot.Item i : InvestmentIndices.allItems(s))
            {
                String name = InvestmentIndices.name(i.itemID());
                boolean locked = effectiveLock(Kind.LOCK_ITEM, i.itemID(), i.locked());
                for (InvestmentSnapshot.Resting r : i.orders())
                    orders.add(new OrderRow(i.itemID(), name, r.id(), InvestmentUi.tr(r.takeProfit() ? "kind.take_profit" : "kind.limit_entry"),
                            r.volume() > 0, Math.abs(r.volume()), false, r.price(),
                            r.takeProfit() ? 0 : InvestmentMath.entryReserve(r.volume(), r.price(), i.leverage(), scale),
                            isQueued(Kind.CANCEL_ORDER, i.itemID(), r.id())));
                if (i.size() == 0) continue;
                if (i.stopLoss() > 0)
                    orders.add(new OrderRow(i.itemID(), name, -1, InvestmentUi.tr("kind.stop_loss"), i.size() < 0,
                            Math.abs(i.size()), true, i.stopLoss(), 0, isQueued(Kind.CANCEL_ORDER, i.itemID(), -1)));
                positions.add(new PositionRow(i.itemID(), name, i.isolated(), i.leverage(), i.size(),
                        InvestmentMath.mulDiv(i.entryValue(), scale, Math.abs(i.size())), i.price(), i.unrealized(),
                        i.isolated() ? i.isolatedBalance() : s.mainBalance(), i.liquidationPrice(), locked,
                        isQueued(Kind.CLOSE_POSITION, i.itemID(), 0)));
            }
        if (!positions.equals(positionRows))
        {
            positionRows = positions;
            refillPositions();
        }
        if (!orders.equals(orderRows))
        {
            orderRows = orders;
            refillOrders();
        }
    }

    private void refreshHistory()
    {
        List<ClosedPosition> closed = data == null || data.closed() == null ? List.of() : data.closed().closed();
        if (!closed.equals(historyRows))
        {
            historyRows = closed;
            refillHistory();
        }
        List<EventRow> events = new ArrayList<>();
        if (data != null && data.events() != null)
            for (InvestmentHistory.Event e : data.events().events())
                events.add(new EventRow(e.id(), e.time(), e.describe(id -> ClientMarketManager.marketStack(id).getHoverName()).getString()));
        if (!events.equals(eventRows))
        {
            eventRows = events;
            refillEvents();
        }
    }

    private void refreshBank()
    {
        List<BankRow> rows = new ArrayList<>();
        long lng = 0, sht = 0, realized = 0, shortfall = 0, result = 0;
        if (data != null)
            for (InvestmentSettingsRequest.MarketRow m : data.markets())
            {
                if (m.openLong() == 0 && m.openShort() == 0 && m.realizedProfit() == 0 && m.shortfall() == 0) continue;
                ItemID id = m.override().itemID();
                rows.add(new BankRow(id, ClientMarketManager.marketStack(id).getHoverName().getString(), m.openLong(), m.openShort(), m.realizedProfit(),
                        m.shortfall(), InvestmentManager.bankGain(m.virtualBankResult())));
                lng += m.openLong();
                sht += m.openShort();
                realized += m.realizedProfit();
                shortfall += m.shortfall();
                result += InvestmentManager.bankGain(m.virtualBankResult());
            }
        BankRow total = new BankRow(null, InvestmentUi.tr("admin.all_markets"), lng, sht, realized, shortfall, result);
        rows.add(total);
        bankHeader.setPinnedRow(total);
        // SM-503: the header removes its pinned row by identity: bankRows must hold the instance that is pinned now,
        // else a re-sort (or the next refill) lists the equal-but-old "All markets" row a second time.
        boolean same = rows.equals(bankRows);
        bankRows = rows;
        if (same) return;
        refillBank();
    }

    private void refreshQueue()
    {
        pendingTitle.setText(InvestmentUi.tr("admin.pending", queue.size()));
        if (queue.equals(shownQueue)) return;
        shownQueue = new ArrayList<>(queue);
        pendingList.removeChilds();
        for (Pending p : queue) pendingList.addChild(new PendingRowElement(p));
    }

    // ── list fills ───────────────────────────────────────────────────────────

    private void refillMoney()
    {
        InvestmentTable.refill(moneyHeader, moneyList, moneyRows, r -> List.of(
                InvestmentUi.label(r.name()),
                InvestmentTable.num(InvestmentUi.money(r.balance()), 0, false),
                editButton(r)));
    }

    /** The edit button of a balance row; off for an index's pool (the server refuses SET_ISOLATED_BALANCE on indices, SM-467). */
    private Button editButton(MoneyRow r)
    {
        Button b = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("admin.edit"), () -> editBalance(r)),
                r.item() == null ? "admin_edit_main" : "admin_edit_isolated");
        if (InvestmentIndices.isIndex(r.item())) b.setInteractive(false);
        return b;
    }

    private void editBalance(MoneyRow r)
    {
        net.kroia.modutilities.gui.client.ClientCompat.setScreen(InvestmentAdminDialog.amount(this, InvestmentUi.tr("admin.amount_title", r.name()), r.balance(),
                amount -> queue(r.item() == null ? InvestmentAdminAction.of(Kind.SET_MAIN_BALANCE, ItemID.INVALID_ID, 0, amount, false)
                        : InvestmentAdminAction.of(Kind.SET_ISOLATED_BALANCE, r.item(), 0, amount, false))));
    }

    private boolean isItemLocked(ItemID item)
    {
        InvestmentSnapshot s = snapshot();
        InvestmentSnapshot.Item i = s == null ? null : find(s, item);
        return i != null && i.locked();
    }

    /** The positions table; built again with the rows, the item column follows their names. */
    private void positionColumns()
    {
        InvestmentTable.columns(positionsHeader, List.of(
                col("col.item", InvestmentTable.needNames(positionRows.stream().map(PositionRow::name)), GuiElement.Alignment.LEFT, Comparator.comparing(PositionRow::name), null),
                col("margin", InvestmentTable.need("margin", InvestmentUi.tr("isolated")), GuiElement.Alignment.LEFT, Comparator.comparing(PositionRow::isolated), "tip.mode"),
                col("col.lev", InvestmentTable.need("col.lev", "10x"), GuiElement.Alignment.RIGHT, Comparator.comparingInt(PositionRow::leverage), "tip.lev"),
                col("size", InvestmentTable.need("size", "+20000"), GuiElement.Alignment.RIGHT, Comparator.comparingLong(PositionRow::size), "tip.size"),
                col("col.entry", InvestmentTable.need("col.entry", "1'000.00"), GuiElement.Alignment.RIGHT, Comparator.comparingLong(PositionRow::entry), "tip.entry"),
                col("price", InvestmentTable.need("price", "1'000.00"), GuiElement.Alignment.RIGHT, Comparator.comparingLong(PositionRow::price), "tip.price"),
                col("pl", InvestmentTable.need("pl", "+113.95 (+1.4 %)"), GuiElement.Alignment.RIGHT, Comparator.comparingLong(PositionRow::pl), "tip.pl"),
                col("col.liq_price", InvestmentTable.need("col.liq_price", "-1'349.26 *"), GuiElement.Alignment.RIGHT, Comparator.comparingLong(PositionRow::liquidation), "tip.liq_price"),
                Column.<PositionRow>fixed("", (int) ((Math.max(positionsHeader.getTextWidth(InvestmentUi.tr("admin.lock_item")), positionsHeader.getTextWidth(InvestmentUi.tr("admin.unlock_item")))
                        + positionsHeader.getTextWidth(InvestmentUi.tr("admin.close_position"))) * InvestmentUi.FONT) + 14, GuiElement.Alignment.CENTER, null)));
    }

    private void refillPositions()
    {
        positionColumns();
        InvestmentTable.refill(positionsHeader, positionsList, positionRows, r -> {
            Button lock = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr(r.locked() ? "admin.unlock_item" : "admin.lock_item"),
                    () -> toggleLock(Kind.LOCK_ITEM, r.item(), isItemLocked(r.item()))), "admin_lock_item");
            Button close = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("admin.close_position"),
                    () -> queue(InvestmentAdminAction.of(Kind.CLOSE_POSITION, r.item(), 0, 0, false))), "admin_close");
            close.setInteractive(!r.closeQueued());
            return List.of(
                    InvestmentIndices.isIndex(r.item())
                            ? InvestmentTable.itemCell(r.item(), () -> InvestmentIndices.positionTooltip(r.item(), snapshot())) // legs
                            : InvestmentTable.itemCell(r.item()),
                    InvestmentUi.label(InvestmentUi.tr(r.isolated() ? "isolated" : "cross")),
                    InvestmentTable.num(r.leverage() + "x", 0, false),
                    InvestmentTable.num((r.size() > 0 ? "+" : "") + InvestmentUi.amount(r.size()), 0, false),
                    InvestmentTable.num(InvestmentUi.money(r.entry()), 0, false),
                    InvestmentTable.num(InvestmentUi.money(r.price()), 0, false),
                    InvestmentTable.num(InvestmentUi.profit(r.pl(), r.base()), r.pl(), true),
                    InvestmentTable.num(r.liquidation() == 0 || (r.liquidation() < 0 && !InvestmentIndices.isIndex(r.item())) ? "--" : InvestmentUi.money(r.liquidation()) + (r.isolated() ? "" : " *"), 0, false),
                    new Pair(lock, close, InvestmentUi.tr("admin.lock_item"), InvestmentUi.tr("admin.unlock_item")));
        });
    }

    private void refillOrders()
    {
        InvestmentTable.refill(ordersHeader, ordersList, orderRows, r -> {
            Button cancel = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("admin.cancel_order"),
                    () -> queue(InvestmentAdminAction.of(Kind.CANCEL_ORDER, r.item(), r.orderId(), 0, false))), "admin_cancel");
            cancel.setInteractive(!r.cancelQueued());
            return List.of(
                    InvestmentTable.itemCell(r.item()),
                    InvestmentUi.label(r.kind()),
                    InvestmentUi.label(InvestmentUi.tr(r.buy() ? "side.buy" : "side.sell")),
                    InvestmentTable.num(r.all() ? InvestmentUi.tr("amount_all", InvestmentUi.amount(r.amount())) : InvestmentUi.amount(r.amount()), 0, false),
                    InvestmentTable.num(r.orderId() < 0 ? InvestmentUi.tr("price_trigger", InvestmentUi.money(r.price())) : InvestmentUi.money(r.price()), 0, false),
                    InvestmentTable.num(r.reserved() > 0 ? InvestmentUi.money(r.reserved()) : "-", 0, false),
                    cancel);
        });
    }

    private void refillHistory()
    {
        InvestmentTable.refill(historyHeader, historyList, historyRows, c -> {
            String pct = InvestmentUi.percent(c.fraction());
            return List.of(
                    InvestmentTable.itemCell(c.item()),
                    InvestmentUi.label(InvestmentUi.tr(c.largestSize() > 0 ? "long" : "short")),
                    InvestmentTable.num(InvestmentUi.amount(Math.abs(c.largestSize())), 0, false),
                    InvestmentTable.num(InvestmentUi.money(c.entryPrice()), 0, false),
                    InvestmentTable.num(InvestmentUi.money(c.exitPrice()), 0, false),
                    InvestmentTable.num(InvestmentUi.signedMoney(c.profit()) + (pct.isEmpty() ? "" : " (" + pct + ")"), c.profit(), true),
                    InvestmentUi.label(InvestmentUi.cause(c.endedBy())),
                    InvestmentTable.num(InvestmentUi.time(c.closedMs()), 0, false));
        });
    }

    private void refillEvents()
    {
        InvestmentTable.refill(eventsHeader, eventsList, eventRows, e -> List.of(
                InvestmentUi.label(InvestmentUi.time(e.time())), InvestmentUi.label(e.text())));
    }

    private void refillBank()
    {
        InvestmentTable.refill(bankHeader, bankList, bankRows, r -> {
            GuiElement name;
            if (r.item() == null)
            {
                Label total = InvestmentUi.label(r.name());
                total.setTextColor(InvestmentUi.TOTAL_COLOR);
                name = total;
            }
            else name = InvestmentTable.itemCell(r.item());
            long net = r.openLong() - r.openShort();
            return List.of(
                    name,
                    InvestmentTable.num(InvestmentUi.amount(r.openLong()), 0, false),
                    InvestmentTable.num(InvestmentUi.amount(r.openShort()), 0, false),
                    InvestmentTable.num((net > 0 ? "+" : "") + InvestmentUi.amount(net), 0, false),
                    InvestmentTable.num(InvestmentUi.signedMoney(r.realized()), r.realized(), true),
                    InvestmentTable.num(InvestmentUi.money(r.shortfall()), 0, false),
                    InvestmentTable.num(InvestmentUi.signedMoney(r.result()), r.result(), true)); // positive = bank gained
        });
    }

    // ── GUI test access ──────────────────────────────────────────────────────

    /** @return the queued actions (GUI tests) */
    public List<InvestmentAdminAction> getQueuedActions() { return queue.stream().map(Pending::action).toList(); }
    /** @return the save button (GUI tests) */
    public Button getSaveButton() { return saveBtn; }
    /** @return the virtual bank rows (GUI tests) */
    List<BankRow> getBankRows() { return bankRows; }
    /** @return true once the first answer arrived (GUI tests) */
    public boolean isLoaded() { return data != null; }

    // ── layout ───────────────────────────────────────────────────────────────

    @Override
    protected void updateLayout(Gui gui)
    {
        int w = getWidth(), h = getHeight();
        int y = P;
        closeButton.setBounds(w - P - 20, y, 20, 20);
        int saveW = 90;
        saveBtn.setBounds(closeButton.getLeft() - P - saveW, y, saveW, BTN_H + 1);
        // SM-503: the market statistics button sits in the top button row, left of Save
        statsBtn.setBounds(saveBtn.getX() - P - 110, y, 110, BTN_H + 1);
        titleLabel.setBounds(P, y, statsBtn.getX() - 2 * P, BTN_H + 1);
        y += 20 + 2;
        int third = (w - 2 * P) / 3;
        bankLockLabel.setBounds(P, y, third, ROW);
        invLockLabel.setBounds(P + third, y, third, ROW);
        revisionLabel.setBounds(P + 2 * third, y, third, ROW);
        y += ROW;
        int reloadW = 70;
        hintLabel.setBounds(P, y, w - 3 * P - reloadW, ROW);
        reloadBtn.setBounds(w - P - reloadW, y, reloadW, ROW);
        y += ROW + 2;

        int bankH = Math.max(70, h / 5);
        int midBottom = h - P - bankH - ROW;
        int leftW = Math.max(150, w < 800 ? w * 3 / 10 : (w - 3 * P) * 2 / 5); // small window: the tables need the room
        int x2 = P + leftW + P, rightW = w - x2 - P;

        // left: money, locks, pending changes
        int moneyH = Math.max(60, (midBottom - y) * 2 / 5);
        moneyTitle.setBounds(P, y, leftW, ROW);
        InvestmentTable.place(moneyHeader, moneyList, P, y + ROW, leftW, moneyH - 3 * ROW);
        int ly = y + moneyH - 2 * ROW;
        unrealLabel.setBounds(P, ly, leftW / 2, ROW);
        unrealValue.setBounds(P + leftW / 2, ly, leftW / 2, ROW);
        equityLabel.setBounds(P, ly + ROW, leftW / 2, ROW);
        equityValue.setBounds(P + leftW / 2, ly + ROW, leftW / 2, ROW);
        int by = y + moneyH + 2;
        int bw = (leftW - 2 * 2) / 3;
        lockBtn.setBounds(P, by, bw, BTN_H);
        payOutBtn.setBounds(P + bw + 2, by, bw, BTN_H);
        clearBtn.setBounds(P + 2 * (bw + 2), by, leftW - 2 * (bw + 2), BTN_H);
        int py = by + BTN_H + 4;
        pendingTitle.setBounds(P, py, leftW, ROW);
        pendingList.setBounds(P, py + ROW, leftW, Math.max(10, midBottom - py - ROW));

        // right: tabs
        tabs.setBounds(x2, y, rightW, midBottom - y);

        // bottom: virtual bank
        int by2 = midBottom + 2;
        bankTitle.setBounds(P, by2, w - 2 * P, ROW);
        InvestmentTable.place(bankHeader, bankList, P, by2 + ROW, w - 2 * P, h - P - by2 - ROW);
    }

    // ── small elements ───────────────────────────────────────────────────────

    /** One queued action: its text and a button that removes it again. */
    private final class PendingRowElement extends GuiElement
    {
        private final Label text;
        private final Button remove;

        PendingRowElement(Pending p)
        {
            text = InvestmentUi.label(p.text());
            remove = InvestmentUi.tip(InvestmentUi.button("x", () -> unqueue(p)), "admin_unqueue");
            setHeight(ROW);
            addChild(text);
            addChild(remove);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            remove.setBounds(getWidth() - 14, 0, 14, getHeight());
            text.setBounds(0, 0, Math.max(0, getWidth() - 16), getHeight());
        }
    }

    /** Content of one tab: a header and its list. */
    private static final class ListTab extends GuiElement
    {
        private final SortableListHeader<?> header;
        private final VerticalListView list;

        ListTab(SortableListHeader<?> header, VerticalListView list)
        {
            this.header = header;
            this.list = list;
            addChild(header);
            addChild(list);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            InvestmentTable.place(header, list, 3, 3, getWidth() - 6, getHeight() - 6);
        }
    }

    /** Two buttons side by side in one cell. */
    private static final class Pair extends GuiElement
    {
        private final Button a, b;

        private final String[] aTexts;

        /** @param aTexts every text {@code a} can show; it is sized for the longest, so rows stay aligned */
        Pair(Button a, Button b, String... aTexts)
        {
            this.aTexts = aTexts;
            this.a = a;
            this.b = b;
            addChild(a);
            addChild(b);
        }

        @Override
        protected void render() {}

        @Override
        protected void layoutChanged()
        {
            int ta = a.getTextWidth(a.getText()), tb = b.getTextWidth(b.getText());
            for (String t : aTexts) ta = Math.max(ta, a.getTextWidth(t));
            int wa = (getWidth() - 2) * ta / Math.max(1, ta + tb); // SM-550: by text width
            a.setBounds(0, 0, wa, getHeight());
            b.setBounds(wa + 2, 0, getWidth() - wa - 2, getHeight());
        }
    }
}
