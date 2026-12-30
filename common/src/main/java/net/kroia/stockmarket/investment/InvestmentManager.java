package net.kroia.stockmarket.investment;

import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.ISyncServerBankAccount;
import net.kroia.banksystem.api.bankmanager.ISyncServerBankManager;
import net.kroia.banksystem.api.ledger.LedgerActor;
import net.kroia.banksystem.api.ledger.LedgerType;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.clientdata.BankUserData;
import net.kroia.banksystem.banking.clientdata.UserData;
import net.kroia.banksystem.banking.ledger.AdminAudit;
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.data.MarketSeriesStore;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.DepthSimulation;
import net.kroia.stockmarket.stockmarket.market.core.IInvestmentFillListener;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.data.DataManager;
import net.kroia.stockmarket.util.ProfitAlerts;
import net.kroia.stockmarket.util.TradeAlerts;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * SM-433: leveraged investment accounts (design SM-426, sections 3, 4 and 8). Master only, server thread only.
 * <p>
 * Owns the accounts, their pools and positions, moves money between bank accounts and main balances, places the
 * investment market orders (SM-432 engine path) and books their fills, values the pools at the last traded price and
 * runs margin calls and liquidations once per server tick, after the markets updated ({@link #tick()}).
 * <p>
 * Callers (requests) check the sender's membership with {@link #checkAccess} first; the operations themselves check
 * the feature switch, the locks and the market rules. Persistence: one NBT file in {@code data/StockMarket/Investments},
 * saved {@value #SAVE_DELAY_MS} ms after a change and at once after every bank ↔ main balance transfer.
 * <p>
 * SM-434: also holds the resting limit entries, take profits and stop losses. Its list is the source of truth; the
 * orders in the book are copies that the engine step places again after a restart or maintenance (design 2.3).
 */
public final class InvestmentManager implements IInvestmentFillListener
{
    /** Outcome of a request-level operation. */
    public enum Result
    {
        SUCCESS, DISABLED, NO_ACCOUNT, NO_PERMISSION, BANK_LOCKED, ACCOUNT_LOCKED, ITEM_LOCKED, NO_MARKET,
        MARKET_CLOSED, NOT_ALLOWED, INVALID_AMOUNT, NOT_ENOUGH_MONEY, LEVERAGE_NOT_ALLOWED, SETTINGS_LOCKED,
        ORDER_PENDING, LIQUIDATING, ORDER_TOO_LARGE, TRADING_TOO_FAST, BANK_FAILED, NO_POSITION,
        /** SM-434: against the position (only take profits reduce) or against the pending entries of a flat item. */
        WRONG_DIRECTION,
        /** SM-434: the take profits together would be larger than the position. */
        EXCEEDS_POSITION,
        /** SM-434: no resting order with that number. */
        NO_ORDER,
        /** SM-434: limit price ≤ 0, or a stop loss not between the liquidation price and the current price. */
        INVALID_PRICE,
        /** SM-436: the market's open-interest cap of this side is reached. */
        OPEN_INTEREST_LIMIT
    }

    /** Direction of a money transfer. */
    public enum TransferKind { BANK_TO_MAIN, MAIN_TO_BANK, MAIN_TO_ISOLATED, ISOLATED_TO_MAIN }

    static final long SAVE_DELAY_MS = 2000;
    /** SM-435: profit snapshot timer (BankSystem's balance history: every minute). */
    public static final long PROFIT_SNAPSHOT_INTERVAL_MS = 60_000;
    private static final String FOLDER = "Investments";
    private static final String FILE = "accounts.nbt";
    /** SM-435: the database's profit rows are thinned this often. */
    private static final long PROFIT_THIN_INTERVAL_MS = 3_600_000;

    final StockMarketModBackend.ServerInstances backend;
    /** SM-462: indices (definitions, walk, positions of the accounts). */
    private final IndexTrading indices;
    private final Map<Integer, InvestmentAccount> accounts = new HashMap<>();
    /** SM-435: history per account number; outlives a paid-out account, dropped with its bank account. */
    private final Map<Integer, InvestmentHistory> histories = new HashMap<>();
    /** SM-435: the history rows in stockdata.db. */
    final InvestmentHistoryStore store;
    private long lastProfitSnapshotMs, lastProfitThinMs;
    /** SM-450: values per market over time (open interest, net flow, bank result), in stockdata.db. */
    private final MarketSeriesStore series;
    private long lastSeriesSampleMs;
    private static final long[] NO_INTEREST = {0, 0};
    /** SM-450: open interest {long, short} per market, computed in one pass over the accounts at the start of a sample. */
    private Map<ItemID, long[]> sampledOpenInterest = Map.of();
    /** SM-450: series keys. Raw units: items for the open interest and the flow, money for the bank result. */
    public static final String SERIES_OI_LONG = "oi_long", SERIES_OI_SHORT = "oi_short",
            SERIES_NET_FLOW = "net_flow", SERIES_BANK_RESULT = "bank_result";
    /** SM-450: how often the series are sampled (a candle period is never shorter than a second). */
    private static final long SERIES_SAMPLE_INTERVAL_MS = 1000;
    /** Losses that exceeded a pool's balance, per market: the virtual bank's shortfall (design section 4.4). */
    final Map<ItemID, Long> shortfalls = new HashMap<>();
    /** SM-436: realized player profit (negative = loss) per market, for the virtual bank result. Saved. */
    final Map<ItemID, Long> realizedByMarket = new HashMap<>();
    /** Last price the engine step saw per market, to detect a price change. Not saved. */
    private final Map<ItemID, Long> lastPrices = new HashMap<>();

    /**
     * SM-505: saved last prices of items that are being removed (their markets are not loaded), so the confirmed
     * close-out values them at the last price instead of the entry price. Empty outside that call.
     */
    private volatile Map<ItemID, Long> removedPrices = Map.of();

    /** SM-505: sets the saved last prices used for markets that are gone; pass an empty map to clear. */
    public void setRemovedPrices(Map<ItemID, Long> prices) { removedPrices = prices; }

    /** @return the saved last price of a removed item, or null */
    @Nullable Long removedPrice(ItemID id) { return removedPrices.get(id); }
    /** Accounts whose cross pool must be checked again in the next step (a cross liquidation finished). */
    final Set<Integer> crossRecheck = new HashSet<>();
    private boolean dirty;
    private long dirtySinceMs;
    /** BS-378: the file (or the markets) could not be read: nothing is held, changed or saved. */
    private boolean loadBlocked;

    public boolean isLoadBlocked() { return loadBlocked; }

    public InvestmentManager(StockMarketModBackend.ServerInstances backend)
    {
        this.backend = backend;
        this.indices = new IndexTrading(this, backend);
        this.store = new InvestmentHistoryStore(backend.DATABASE_MANAGER);
        this.series = new MarketSeriesStore(backend.DATABASE_MANAGER);
        // SM-450: one line per series. A new series is one more line here.
        series.register(SERIES_OI_LONG, id -> sampledOpenInterest.getOrDefault(id, NO_INTEREST)[0]);
        series.register(SERIES_OI_SHORT, id -> sampledOpenInterest.getOrDefault(id, NO_INTEREST)[1]);
        series.register(SERIES_NET_FLOW, id -> { ServerMarket m = market(id); return m == null ? 0 : m.getNetPlayerItemFlow(); });
        series.register(SERIES_BANK_RESULT, this::getVirtualBankResult);
    }

    /** @return SM-462: the index part of the investment system */
    public IndexTrading indices() { return indices; }

    // ── Settings and rules ───────────────────────────────────────────────────

    StockMarketModSettings.Investment settings()
    {
        return backend.SERVER_SETTINGS.INVESTMENT;
    }

    ServerMarketManager markets()
    {
        return backend.MARKET_MANAGER.getServerMarketManager();
    }

    ISyncServerBankManager banks()
    {
        return backend.BANK_SYSTEM_API.getServerBankManager().getSync();
    }

    long scale()
    {
        return banks().getItemFractionScaleFactor();
    }

    /** @return true while the feature is on and no currency change waits for the restart */
    public boolean isEnabled()
    {
        return !loadBlocked && Boolean.TRUE.equals(settings().ENABLED.get()) && !markets().isCurrencyChangePendingRestart();
    }

    double liquidationThreshold()
    {
        return -settings().LIQUIDATION_LOSS_PERCENT.get() / 100.0;
    }

    double marginCallThreshold()
    {
        return -settings().MARGIN_CALL_LOSS_PERCENT.get() / 100.0;
    }

    /**
     * Whether new or larger positions may be opened on a market (design sections 3.1, 5, 6): item for money only,
     * never a company share, only while the market's virtual order book is on. A market that fails this is
     * close-only: reducing orders still work.
     */
    public boolean isTradable(ServerMarket market)
    {
        ItemID id = market.getItemID();
        return !loadBlocked // no new index either
                && market.isVirtualOrderbookEnabled()
                && !Boolean.FALSE.equals(market.getSettings().investmentAllowed) // SM-436: per-market switch
                && !id.equals(markets().getTradingCurrencyID())
                && id.getStackTemplate().getItem() != BankSystemItems.STAMPED_SHARE.get();
    }

    /**
     * SM-436: the leverages a new or larger position on the market may use: the market's own list, else the global
     * one. A position keeps a leverage that was removed later, but cannot grow with it.
     */
    public int[] getLeverages(ServerMarket market)
    {
        int[] own = market.getSettings().investmentLeverages;
        return own != null && own.length > 0 ? own : settings().getLeverages();
    }

    /**
     * SM-436: open-interest cap of one side of the market (design section 5): the market's absolute amount, else
     * {@code MAX_OPEN_INTEREST_FACTOR} × its max order volume.
     *
     * @return raw item units; {@link Long#MAX_VALUE} = unlimited
     */
    public long getOpenInterestCap(ServerMarket market)
    {
        Long factor = settings().MAX_OPEN_INTEREST_FACTOR.get();
        return InvestmentMath.openInterestCap(market.getSettings().investmentMaxOpenInterest, factor == null ? 0 : factor,
                market.getSettings().maxOrderVolume, scale());
    }

    /**
     * SM-436: what one side of a market holds and has asked for: open positions, resting limit entries and pending
     * opening market orders of every account.
     *
     * @param longSide true = buys / longs, false = sells / shorts
     * @param except   a resting order left out (the one being changed), may be null
     * @return raw item units, ≥ 0
     */
    private long openInterestUsed(ItemID id, boolean longSide, @Nullable InvestmentAccount.RestingOrder except)
    {
        int sign = longSide ? 1 : -1;
        long used = 0;
        for (InvestmentAccount a : accounts.values())
        {
            InvestmentAccount.ItemState s = a.items.get(id);
            if (s == null) continue;
            if (Long.signum(s.size) == sign) used += Math.abs(s.size);
            for (InvestmentAccount.RestingOrder r : s.orders)
                if (r != except && !r.takeProfit && Long.signum(r.volume) == sign) used += Math.abs(r.volume);
            Order p = s.pendingOrder;
            if (p != null && Long.signum(p.getTargetVolume()) == sign && (s.size == 0 || Long.signum(s.size) == sign))
                used += Math.abs(p.getRemainingVolume());
        }
        return used + indices.openInterestUsed(id, longSide); // SM-462: index legs count in their own market (I9)
    }

    /** SM-436: how much an opening order on the side may still add (raw units, {@link Long#MAX_VALUE} = unlimited). */
    long openInterestRoom(ServerMarket m, boolean longSide, @Nullable InvestmentAccount.RestingOrder except)
    {
        return InvestmentMath.openInterestRoom(getOpenInterestCap(m), openInterestUsed(m.getItemID(), longSide, except));
    }

    @Nullable ServerMarket market(ItemID id)
    {
        return markets().getServerMarket(id);
    }

    // ── Access ───────────────────────────────────────────────────────────────

    /** SM-462: every account (read only view; do not add or remove accounts while iterating). */
    Collection<InvestmentAccount> allAccounts() { return Collections.unmodifiableCollection(accounts.values()); }

    /** @return the account, or null before the first transfer into it */
    public @Nullable InvestmentAccount getAccount(int accountNr)
    {
        return accounts.get(accountNr);
    }

    /** @return the shortfall recorded for a market's virtual bank (raw money, ≥ 0) */
    public long getShortfall(ItemID market)
    {
        return shortfalls.getOrDefault(market, 0L);
    }

    /**
     * Same right as trading today: the personal owner, or a member with deposit and withdraw permission.
     *
     * @return SUCCESS, NO_ACCOUNT (no such bank account) or NO_PERMISSION
     */
    public Result checkAccess(int accountNr, UUID player)
    {
        ISyncServerBankAccount account = banks().getBankAccount(accountNr);
        if (account == null) return Result.NO_ACCOUNT;
        return canUse(account, player) ? Result.SUCCESS : Result.NO_PERMISSION;
    }

    private static boolean canUse(ISyncServerBankAccount account, UUID player)
    {
        BankUserData member = account.getUserData(player);
        if (member == null)
        {
            UserData owner = account.getPersonalBankOwnerData();
            return owner != null && player.equals(owner.userUUID());
        }
        return BankPermission.hasPermission(member.permissions, BankPermission.WITHDRAW)
                && BankPermission.hasPermission(member.permissions, BankPermission.DEPOSIT);
    }

    /** @return BANK_LOCKED / ACCOUNT_LOCKED when a lock blocks the player, else SUCCESS */
    Result checkLocks(int accountNr, @Nullable InvestmentAccount account)
    {
        if (banks().isAccountFrozen(accountNr)) return Result.BANK_LOCKED;
        if (account != null && account.locked) return Result.ACCOUNT_LOCKED;
        return Result.SUCCESS;
    }

    // ── Pools ────────────────────────────────────────────────────────────────

    /** Valuation of one pool at the last prices. */
    record Pool(long balance, long unrealized, long required)
    {
        long available() { return InvestmentMath.available(balance, balance + unrealized, required); }
        double loss() { return InvestmentMath.lossFraction(unrealized, balance); }
    }

    private long priceOf(ItemID id, InvestmentAccount.ItemState s)
    {
        ServerMarket m = market(id);
        if (m != null) return m.getCurrentMarketPrice();
        Long saved = removedPrice(id); // SM-505
        if (saved != null) return saved;
        // No market: value at the entry price (no unrealized profit).
        return s.size == 0 ? 0 : InvestmentMath.mulDiv(s.entryValue, scale(), Math.abs(s.size));
    }

    /** SM-434: margin reserved by the item's resting limit entries (take profits reserve nothing). */
    private long reserve(InvestmentAccount.ItemState s)
    {
        long sum = 0;
        for (InvestmentAccount.RestingOrder r : s.orders)
            if (!r.takeProfit) sum += InvestmentMath.entryReserve(r.volume, r.price, s.leverage, scale());
        return sum;
    }

    private Pool isolatedPool(ItemID id, InvestmentAccount.ItemState s)
    {
        return new Pool(s.isolatedBalance, InvestmentMath.unrealized(s.size, s.entryValue, priceOf(id, s), scale()),
                InvestmentMath.requiredMargin(s.entryValue, s.leverage) + reserve(s));
    }

    Pool crossPool(InvestmentAccount a)
    {
        long unrealized = 0, required = 0;
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
        {
            InvestmentAccount.ItemState s = e.getValue();
            if (s.isolated) continue;
            required += reserve(s);
            if (s.size == 0) continue;
            unrealized += InvestmentMath.unrealized(s.size, s.entryValue, priceOf(e.getKey(), s), scale());
            required += InvestmentMath.requiredMargin(s.entryValue, s.leverage);
        }
        return new Pool(a.mainBalance, unrealized + indices.crossUnrealized(a), required + indices.crossRequired(a));
    }

    /**
     * SM-434: liquidation price of a position; for a cross position at the current prices of the other cross
     * positions (design section 3.3).
     */
    private long liquidationPriceOf(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s)
    {
        if (s.isolated)
            return InvestmentMath.liquidationPrice(s.size, s.entryValue, s.isolatedBalance, liquidationThreshold(), scale());
        long own = InvestmentMath.unrealized(s.size, s.entryValue, priceOf(id, s), scale());
        return InvestmentMath.liquidationPrice(s.size, s.entryValue, a.mainBalance, crossPool(a).unrealized() - own,
                liquidationThreshold(), scale());
    }

    private Pool poolOf(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s)
    {
        return s.isolated ? isolatedPool(id, s) : crossPool(a);
    }

    /**
     * Books a realized profit (or loss) into the item's pool; a loss beyond the balance becomes shortfall.
     *
     * @return the shortfall of this booking (≥ 0)
     */
    private long addToPool(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s, long delta)
    {
        long[] r = settleDelta(a, id, poolBalance(a, s), delta);
        if (s.isolated) s.isolatedBalance = r[0];
        else a.mainBalance = r[0];
        return r[1];
    }

    /**
     * SM-462: the money part of {@link #addToPool}, shared with the index positions: adds a realized profit or loss
     * to a pool balance; a loss beyond the balance becomes the virtual bank's shortfall of the market.
     *
     * @return {@code {new balance, shortfall}}
     */
    long[] settleDelta(InvestmentAccount a, ItemID id, long poolBalance, long delta)
    {
        long balance = poolBalance + delta;
        long shortfall = 0;
        if (balance < 0)
        {
            shortfall = -balance;
            shortfalls.merge(id, shortfall, Long::sum);
            backend.LOGGER.warn("[Investment] account " + a.accountNr + ": loss exceeds the pool by " + (-balance)
                    + " on " + id + ", recorded as shortfall");
            // SM-436: every shortfall is an admin alert
            String amount = String.format(Locale.ROOT, "%.2f", (double) shortfall / scale());
            Component original = ServerMarket.originalItemNameOf(id); // SM-256
            TradeAlerts.raise(new TradeAlerts.Row(TradeAlerts.Row.KIND_INVESTMENT_SHORTFALL, null, a.accountNr, id,
                            shortfall, null, null, null),
                    "Investment account " + a.accountNr + ": liquidation loss on " + id.getName() + " exceeded the pool by "
                            + amount + " (covered by the virtual bank)",
                    Component.translatable("message.stockmarket.alert.investment_shortfall", a.accountNr,
                            original != null ? original : id.getName(), amount));
            balance = 0;
        }
        return new long[]{balance, shortfall};
    }

    /** @return the balance of the pool that covers the item: its isolated balance or the main balance */
    private static long poolBalance(InvestmentAccount a, InvestmentAccount.ItemState s)
    {
        return s.isolated ? s.isolatedBalance : a.mainBalance;
    }

    void changed(InvestmentAccount a)
    {
        a.revision++;
        markDirty();
    }

    // ── Transfers ────────────────────────────────────────────────────────────

    /**
     * Moves money: bank ↔ main balance (BankSystem ledger types BANK_TO_INVESTMENT / INVESTMENT_TO_BANK, saved at
     * once) or main balance ↔ the isolated pool of an item. Only the free part of a pool can leave it.
     *
     * @param accountNr bank / investment account number
     * @param kind      the direction
     * @param itemID    the item for the isolated transfers, ignored otherwise
     * @param amount    raw money, > 0
     * @param actor     the player for the ledger; null = system
     */
    public Result transfer(int accountNr, TransferKind kind, @Nullable ItemID itemID, long amount, @Nullable UUID actor)
    {
        if (amount <= 0) return Result.INVALID_AMOUNT;
        InvestmentAccount a = accounts.get(accountNr);
        Result lock = checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        if (kind != TransferKind.MAIN_TO_BANK && !isEnabled()) return Result.DISABLED;
        switch (kind)
        {
            case BANK_TO_MAIN -> {
                ISyncServerBankAccount account = banks().getBankAccount(accountNr);
                if (account == null) return Result.NO_ACCOUNT;
                if (account.getBank(markets().getTradingCurrencyID()) == null) return Result.NOT_ENOUGH_MONEY;
                BankStatus status = bankMove(accountNr, LedgerType.BANK_TO_INVESTMENT, amount, actor);
                if (status != BankStatus.SUCCESS)
                    return status == BankStatus.FAILED_ACCOUNT_FROZEN ? Result.BANK_LOCKED : Result.NOT_ENOUGH_MONEY;
                if (a == null) accounts.put(accountNr, a = new InvestmentAccount(accountNr));
                a.mainBalance += amount;
                a.paidIn += amount;
                changed(a);
                notify(accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.DEPOSIT, null, 0, 0, amount, Double.NaN, 0, null), actor);
                save();
            }
            case MAIN_TO_BANK -> {
                if (a == null) return Result.NOT_ENOUGH_MONEY;
                if (amount > crossPool(a).available()) return Result.NOT_ENOUGH_MONEY;
                BankStatus status = bankMove(accountNr, LedgerType.INVESTMENT_TO_BANK, amount, actor);
                if (status != BankStatus.SUCCESS)
                    return status == BankStatus.FAILED_ACCOUNT_FROZEN ? Result.BANK_LOCKED : Result.BANK_FAILED;
                a.mainBalance -= amount;
                a.paidIn -= amount;
                if (a.mainBalance == 0) a.payoutFailed = false; // SM-436: the stuck money left
                changed(a);
                notify(accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.WITHDRAW, null, 0, 0, amount, Double.NaN, 0, null), actor);
                save();
            }
            case MAIN_TO_ISOLATED -> {
                if (a == null || itemID == null) return a == null ? Result.NOT_ENOUGH_MONEY : Result.NO_MARKET;
                InvestmentAccount.ItemState s = a.items.get(itemID);
                if (s != null && s.locked) return Result.ITEM_LOCKED;
                if (s != null && !s.isolated && (s.size != 0 || s.pendingOrder != null || !s.orders.isEmpty())) return Result.SETTINGS_LOCKED;
                if (amount > crossPool(a).available()) return Result.NOT_ENOUGH_MONEY;
                s = a.getOrCreate(itemID, settings().getLeverages()[0]);
                s.isolated = true;
                a.mainBalance -= amount;
                s.isolatedBalance += amount;
                changed(a);
                notify(accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.TO_ISOLATED, itemID, 0, 0, amount, Double.NaN, 0, null), actor);
            }
            case ISOLATED_TO_MAIN -> {
                InvestmentAccount.ItemState s = a == null || itemID == null ? null : a.items.get(itemID);
                if (s == null || !s.isolated) return Result.NOT_ENOUGH_MONEY;
                if (s.locked) return Result.ITEM_LOCKED;
                if (s.liquidating) return Result.LIQUIDATING;
                if (amount > isolatedPool(itemID, s).available()) return Result.NOT_ENOUGH_MONEY;
                s.isolatedBalance -= amount;
                a.mainBalance += amount;
                if (s.isEmpty()) a.items.remove(itemID);
                changed(a);
                notify(accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.FROM_ISOLATED, itemID, 0, 0, amount, Double.NaN, 0, null), actor);
            }
        }
        return Result.SUCCESS;
    }

    /**
     * Moves money between the bank account's currency bank and the investment account (master only). The ledger tag
     * makes BankSystem refuse a locked account; on the master the tag writes no row, so the row is written here after
     * a success.
     *
     * @param type  BANK_TO_INVESTMENT (withdraw from the bank) or INVESTMENT_TO_BANK (deposit into it)
     * @param actor the player who caused the move; null = system (liquidation, closes, feature off)
     */
    private BankStatus bankMove(int accountNr, LedgerType type, long amount, @Nullable UUID actor)
    {
        ISyncServerBankAccount account = banks().getBankAccount(accountNr);
        if (account == null) return BankStatus.FAILED_NO_BANK;
        ItemID currency = markets().getTradingCurrencyID();
        IServerBank bank = type == LedgerType.BANK_TO_INVESTMENT ? account.getBank(currency) : account.getOrCreateBank(currency);
        if (bank == null) return BankStatus.FAILED_NO_BANK;
        // SM-457: an admin payout names the admin; other system moves stay "system"
        LedgerActor who = actor != null ? TransactionLedger.player(actor) : adminActor != null ? adminActor : LedgerActor.system();
        if (actor == null && adminActor != null) actor = adminActor.uuid();
        BankStatus status = TransactionLedger.tagged(type, actor, null,
                () -> type == LedgerType.BANK_TO_INVESTMENT ? bank.withdraw(amount) : bank.deposit(amount));
        if (status == BankStatus.SUCCESS)
            TransactionLedger.INSTANCE.log(accountNr, type, currency, amount,
                    who, null, null);
        return status;
    }

    /**
     * SM-454/457: the admin while {@link #applyAdminActions} runs (null otherwise). Events, fills and the payout's
     * ledger row of an admin action name him. The engine causes (liquidation, settlement, stop loss, take profit,
     * resting limit fills) have no actor: no player acted at that moment.
     */
    @Nullable private LedgerActor adminActor;

    @Nullable private UUID currentActor()
    {
        return adminActor == null ? null : adminActor.uuid();
    }

    // ── Market orders ────────────────────────────────────────────────────────

    /**
     * Places an investment market order (design section 4.1/4.2). An order against the position only reduces it and
     * stops at flat (no flip). An opening order is capped at available money × leverage: a buy by walking the book
     * with that budget, a sell by volume at the current price. The cut-off part is not placed.
     * <p>
     * The margin mode and leverage are set by the first order of a flat item without pending order (switching an
     * isolated item to cross moves its isolated balance to the main balance) and are fixed afterwards.
     *
     * @param volume   raw signed volume (+ buy / long, − sell / short)
     * @param isolated margin mode for an opening order
     * @param leverage leverage for an opening order, one of the allowed values
     * @param player   the player (trade cooldown and max order volume apply); null = system, no limits
     */
    public Result placeMarketOrder(int accountNr, ItemID itemID, long volume, boolean isolated, int leverage, @Nullable UUID player)
    {
        if (!isEnabled()) return Result.DISABLED;
        if (volume == 0) return Result.INVALID_AMOUNT;
        InvestmentAccount a = accounts.get(accountNr);
        Result lock = checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        ServerMarket m = market(itemID);
        if (m == null) return Result.NO_MARKET;
        if (a == null) return Result.NOT_ENOUGH_MONEY;
        InvestmentAccount.ItemState s = a.items.get(itemID);
        if (s != null)
        {
            if (s.locked) return Result.ITEM_LOCKED;
            if (s.liquidating) return Result.LIQUIDATING;
            if (s.pendingOrder != null) return Result.ORDER_PENDING;
        }
        if (m.getTradingState() != MarketSettings.TradingState.OPEN) return Result.MARKET_CLOSED;

        long size = s == null ? 0 : s.size;
        long price = m.getCurrentMarketPrice();
        boolean reducing = size != 0 && Long.signum(volume) != Long.signum(size);
        if (reducing)
            volume = Long.signum(volume) * Math.min(Math.abs(volume), Math.abs(size)); // reduce only, no flip
        else
        {
            if (!isTradable(m)) return Result.NOT_ALLOWED;
            if (Arrays.stream(getLeverages(m)).noneMatch(l -> l == leverage)) return Result.LEVERAGE_NOT_ALLOWED;
            if (s != null && size == 0 && hasEntryAgainst(s, volume, null)) return Result.WRONG_DIRECTION;
            if (s != null && (size != 0 || !s.orders.isEmpty()) && (s.isolated != isolated || s.leverage != leverage))
                return Result.SETTINGS_LOCKED;
            // SM-436: open-interest cap per side; the order is cut to the room left
            long room = openInterestRoom(m, volume > 0, null);
            if (room == 0) return Result.OPEN_INTEREST_LIMIT;
            volume = Long.signum(volume) * Math.min(Math.abs(volume), room);
            if (s == null) s = a.getOrCreate(itemID, leverage);
            if (size == 0 && (s.isolated != isolated || s.leverage != leverage))
            {
                if (s.isolated && !isolated)
                {
                    a.mainBalance += s.isolatedBalance;
                    s.isolatedBalance = 0;
                }
                s.isolated = isolated;
                s.leverage = leverage;
                changed(a);
            }
            if (price <= 0) return Result.MARKET_CLOSED;
            long maxValue = InvestmentMath.maxOpenValue(poolOf(a, itemID, s).available(), leverage);
            long cap = volume > 0
                    ? DepthSimulation.simulateBuy(m.getOrderbook(), maxValue, price).volumeFilled()
                    : InvestmentMath.mulDiv(maxValue, scale(), price);
            volume = Long.signum(volume) * Math.min(Math.abs(volume), cap);
            if (volume == 0) return Result.NOT_ENOUGH_MONEY;
        }

        Order order = Order.createInvestmentOrder(itemID, Order.Type.MARKET, volume, price, System.currentTimeMillis(), accountNr);
        m.setInvestmentFillListener(this);
        Result placed = toResult(m.placeInvestmentOrder(order, player, player == null));
        if (placed == Result.SUCCESS)
        {
            s.pendingOrder = order;
            s.pendingCause = InvestmentHistory.Cause.PLAYER;
            s.pendingActor = player;
            // SM-434 reduce-only: the take profits may cover only what this close leaves of the position
            if (reducing) trimTakeProfits(itemID, s, Math.abs(size) - Math.abs(volume));
            changed(a);
        }
        else if (s.isEmpty()) a.items.remove(itemID);
        return placed;
    }

    static Result toResult(ServerMarket.InvestmentPlacement placement)
    {
        return switch (placement)
        {
            case PLACED -> Result.SUCCESS;
            case MARKET_CLOSED -> Result.MARKET_CLOSED;
            case ORDER_TOO_LARGE -> Result.ORDER_TOO_LARGE;
            case TRADING_TOO_FAST -> Result.TRADING_TOO_FAST;
            case REJECTED -> Result.NOT_ALLOWED;
        };
    }

    // ── Resting orders: limit entries, take profits, stop loss (SM-434) ──────

    /** @return true if a limit entry of the item (other than {@code except}) points against {@code volume} */
    private static boolean hasEntryAgainst(InvestmentAccount.ItemState s, long volume, @Nullable InvestmentAccount.RestingOrder except)
    {
        for (InvestmentAccount.RestingOrder r : s.orders)
            if (r != except && !r.takeProfit && Long.signum(r.volume) != Long.signum(volume)) return true;
        return false;
    }

    private static @Nullable InvestmentAccount.RestingOrder findOrder(InvestmentAccount.ItemState s, long orderId)
    {
        for (InvestmentAccount.RestingOrder r : s.orders)
            if (r.id == orderId) return r;
        return null;
    }

    /**
     * Places a resting limit entry (design section 4.1): opens or enlarges a position when filled and reserves
     * volume × limit price ÷ leverage of the pool until then. Not against the position (that is a take profit), and
     * on a flat item all entries point the same way. Refused on a close-only market. The margin mode and leverage
     * are set and fixed like for a market order.
     *
     * @param volume   raw signed volume (+ buy / long, − sell / short)
     * @param price    raw limit price, &gt; 0
     * @param isolated margin mode
     * @param leverage leverage, one of the allowed values
     * @param player   the player (trade cooldown and max order volume apply); null = system, no limits
     */
    public Result placeLimitOrder(int accountNr, ItemID itemID, long volume, long price, boolean isolated, int leverage, @Nullable UUID player)
    {
        return placeResting(accountNr, itemID, null, false, volume, price, isolated, leverage, player);
    }

    /**
     * Places a take profit (design sections 4.1, 4.3): a reduce-only limit order against the position. All take
     * profits of the position together are at most its size. Allowed on a close-only market.
     *
     * @param amount raw volume to close, &gt; 0 (the direction follows from the position)
     * @param price  raw limit price, &gt; 0
     * @param player the player (trade cooldown and max order volume apply); null = system, no limits
     */
    public Result placeTakeProfit(int accountNr, ItemID itemID, long amount, long price, @Nullable UUID player)
    {
        InvestmentAccount a = accounts.get(accountNr);
        InvestmentAccount.ItemState s = a == null ? null : a.items.get(itemID);
        if (hasPendingEntry(s)) // SM-498: kept with the pending entry, placed when it fills
        {
            Result r = checkPendingAttach(accountNr, a, s);
            if (r != Result.SUCCESS) return r;
            if (price <= 0) return Result.INVALID_PRICE;
            s.entryTp = price;
            s.entryTpAmount = Math.abs(amount);
            changed(a);
            return Result.SUCCESS;
        }
        return placeResting(accountNr, itemID, null, true, -Math.abs(amount), price, false, 0, player);
    }

    /**
     * Changes the price and amount of a resting order (limit entry or take profit, e.g. a line dragged in the chart).
     * Checked like a new order of the same kind and direction; on failure the order stays as it was.
     *
     * @param orderId the order's number ({@link InvestmentAccount.RestingOrder#id})
     * @param amount  new raw volume, &gt; 0 (the direction stays)
     * @param price   new raw limit price, &gt; 0
     */
    public Result changeOrder(int accountNr, ItemID itemID, long orderId, long amount, long price, @Nullable UUID player)
    {
        InvestmentAccount a = accounts.get(accountNr);
        InvestmentAccount.ItemState s = a == null ? null : a.items.get(itemID);
        InvestmentAccount.RestingOrder r = s == null ? null : findOrder(s, orderId);
        if (r == null) return Result.NO_ORDER;
        return placeResting(accountNr, itemID, r, r.takeProfit, Long.signum(r.volume) * Math.abs(amount), price,
                s.isolated, s.leverage, player);
    }

    /**
     * Shared checks and placement of limit entries and take profits.
     *
     * @param old the order being changed, or null for a new one
     */
    private Result placeResting(int accountNr, ItemID itemID, @Nullable InvestmentAccount.RestingOrder old, boolean takeProfit,
                                long volume, long price, boolean isolated, int leverage, @Nullable UUID player)
    {
        if (!isEnabled()) return Result.DISABLED;
        if (volume == 0) return Result.INVALID_AMOUNT;
        if (price <= 0) return Result.INVALID_PRICE;
        InvestmentAccount a = accounts.get(accountNr);
        Result lock = checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        ServerMarket m = market(itemID);
        if (m == null) return Result.NO_MARKET;
        if (a == null) return takeProfit ? Result.NO_POSITION : Result.NOT_ENOUGH_MONEY;
        InvestmentAccount.ItemState s = a.items.get(itemID);
        if (s != null)
        {
            if (s.locked) return Result.ITEM_LOCKED;
            if (s.liquidating) return Result.LIQUIDATING;
        }
        if (m.getTradingState() != MarketSettings.TradingState.OPEN) return Result.MARKET_CLOSED;
        long size = s == null ? 0 : s.size;
        if (takeProfit)
        {
            if (size == 0) return Result.NO_POSITION;
            // SM-554: a pending close and a take profit would both fill and flip the position
            if (s.pendingOrder != null) return Result.ORDER_PENDING;
            volume = -Long.signum(size) * Math.abs(volume);
            long total = Math.abs(volume);
            for (InvestmentAccount.RestingOrder r : s.orders)
                if (r != old && r.takeProfit) total += Math.abs(r.volume);
            if (total > Math.abs(size)) return Result.EXCEEDS_POSITION;
        }
        else
        {
            if (size != 0 && Long.signum(volume) != Long.signum(size)) return Result.WRONG_DIRECTION;
            if (s != null && size == 0 && hasEntryAgainst(s, volume, old)) return Result.WRONG_DIRECTION;
            if (!isTradable(m)) return Result.NOT_ALLOWED;
            if (Arrays.stream(getLeverages(m)).noneMatch(l -> l == leverage)) return Result.LEVERAGE_NOT_ALLOWED;
            // SM-436: a limit entry is not cut, it is refused when it does not fit under the open-interest cap
            if (Math.abs(volume) > openInterestRoom(m, volume > 0, old)) return Result.OPEN_INTEREST_LIMIT;
            boolean fixed = s != null && (size != 0 || s.pendingOrder != null || s.orders.stream().anyMatch(r -> r != old));
            if (fixed && (s.isolated != isolated || s.leverage != leverage)) return Result.SETTINGS_LOCKED;
            if (s == null) s = a.getOrCreate(itemID, leverage);
            if (s.isolated != isolated || s.leverage != leverage)
            {
                if (s.isolated && !isolated)
                {
                    a.mainBalance += s.isolatedBalance;
                    s.isolatedBalance = 0;
                }
                s.isolated = isolated;
                s.leverage = leverage;
                changed(a);
            }
            long freed = old == null ? 0 : InvestmentMath.entryReserve(old.volume, old.price, s.leverage, scale());
            if (InvestmentMath.entryReserve(volume, price, s.leverage, scale()) > poolOf(a, itemID, s).available() + freed)
            {
                if (s.isEmpty()) a.items.remove(itemID);
                return Result.NOT_ENOUGH_MONEY;
            }
        }

        Order order = Order.createInvestmentOrder(itemID, Order.Type.LIMIT, volume, price, System.currentTimeMillis(), accountNr);
        m.setInvestmentFillListener(this);
        // SM-513: a take profit is placed right after the market order that opened the position, which just started the
        // player's trade cooldown; it would be refused TRADING_TOO_FAST. It only reduces the position, so no cooldown (owner null).
        Result placed = toResult(m.placeInvestmentOrder(order, takeProfit ? null : player, player == null));
        if (placed != Result.SUCCESS)
        {
            if (s.isEmpty()) a.items.remove(itemID);
            return placed;
        }
        if (old != null)
        {
            removeCopy(m, old);
            old.price = price;
            old.volume = volume;
            old.book = order;
        }
        else
        {
            InvestmentAccount.RestingOrder r = new InvestmentAccount.RestingOrder(++a.lastOrderId, takeProfit, price, volume);
            r.book = order;
            s.orders.add(r);
        }
        changed(a);
        return Result.SUCCESS;
    }

    /** SM-498: true for a flat item with a limit entry waiting (its stop loss and take profit are held as pending). */
    private static boolean hasPendingEntry(@Nullable InvestmentAccount.ItemState s)
    {
        return s != null && s.size == 0 && s.orders.stream().anyMatch(r -> !r.takeProfit);
    }

    private Result checkPendingAttach(int accountNr, InvestmentAccount a, InvestmentAccount.ItemState s)
    {
        if (!isEnabled()) return Result.DISABLED;
        Result lock = checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        return s.locked ? Result.ITEM_LOCKED : Result.SUCCESS;
    }

    /** SM-498: forgets the pending stop loss / take profit once no limit entry is left to carry them. */
    private static void dropPendingAttachments(InvestmentAccount.ItemState s)
    {
        if (s.orders.stream().noneMatch(r -> !r.takeProfit)) s.entrySl = s.entryTp = s.entryTpAmount = 0;
    }

    /** SM-498: a limit entry opened the position: places the pending take profit (next sync) and sets the pending stop loss. */
    private void applyPendingAttachments(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s)
    {
        long size = Math.abs(s.size);
        if (s.entryTp > 0)
        {
            long amount = Math.min(s.entryTpAmount > 0 ? s.entryTpAmount : size, size);
            s.orders.add(new InvestmentAccount.RestingOrder(++a.lastOrderId, true, s.entryTp, -Long.signum(s.size) * amount));
        }
        if (s.entrySl > 0 && (InvestmentMath.stopLossTriggered(s.size, s.entrySl, priceOf(id, s))
                || InvestmentMath.stopLossValid(s.size, s.entrySl, liquidationPriceOf(a, id, s), priceOf(id, s))))
            s.stopLoss = s.entrySl;
        s.entrySl = s.entryTp = s.entryTpAmount = 0;
    }

    /** Cancels a resting limit entry or take profit; an entry's reserve is released. Allowed while the market is closed. */
    public Result cancelOrder(int accountNr, ItemID itemID, long orderId)
    {
        InvestmentAccount a = accounts.get(accountNr);
        Result lock = checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        InvestmentAccount.ItemState s = a == null ? null : a.items.get(itemID);
        InvestmentAccount.RestingOrder r = s == null ? null : findOrder(s, orderId);
        if (r == null) return Result.NO_ORDER;
        if (s.locked) return Result.ITEM_LOCKED;
        removeCopy(market(itemID), r);
        s.orders.remove(r);
        dropPendingAttachments(s);
        if (s.isEmpty()) a.items.remove(itemID);
        changed(a);
        return Result.SUCCESS;
    }

    /**
     * Sets or removes the stop loss of a position (design section 4.1). The trigger must lie strictly between the
     * liquidation price and the current price; when the price reaches it, the engine closes the whole position with a
     * market order. Cleared when the position is flat. A trigger already past the price is accepted (SM-498), but only
     * on an open market (SM-538): a closed one would close the position at the frozen price without an order.
     *
     * @param price raw trigger price; 0 = off
     */
    public Result setStopLoss(int accountNr, ItemID itemID, long price)
    {
        if (price < 0) return Result.INVALID_PRICE;
        InvestmentAccount a = accounts.get(accountNr);
        Result lock = checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        InvestmentAccount.ItemState s = a == null ? null : a.items.get(itemID);
        if (hasPendingEntry(s)) // SM-498: kept with the pending entry, set when it fills
        {
            Result r = checkPendingAttach(accountNr, a, s);
            if (r != Result.SUCCESS) return r;
            long entry = s.orders.stream().filter(o -> !o.takeProfit).findFirst().orElseThrow().price;
            boolean buy = s.orders.stream().filter(o -> !o.takeProfit).findFirst().orElseThrow().volume > 0;
            if (price != 0 && (buy ? price >= entry : price <= entry)) return Result.INVALID_PRICE;
            s.entrySl = price;
            changed(a);
            return Result.SUCCESS;
        }
        if (s == null || s.size == 0) return Result.NO_POSITION;
        if (s.locked) return Result.ITEM_LOCKED;
        if (s.liquidating) return Result.LIQUIDATING;
        if (price != 0)
        {
            if (!isEnabled()) return Result.DISABLED;
            ServerMarket m = market(itemID);
            if (m == null) return Result.NO_MARKET;
            // SM-498: a trigger already past the price (above it for a long, below for a short) is accepted; the next step closes the position
            boolean triggered = InvestmentMath.stopLossTriggered(s.size, price, m.getCurrentMarketPrice());
            if (triggered && closedBook(m)) return Result.MARKET_CLOSED; // SM-538
            if (!triggered
                    && !InvestmentMath.stopLossValid(s.size, price, liquidationPriceOf(a, itemID, s), m.getCurrentMarketPrice()))
                return Result.INVALID_PRICE;
        }
        s.stopLoss = price;
        changed(a);
        return Result.SUCCESS;
    }

    /** Takes the book copy of a resting order out of the market (book and input buffers). */
    private static void removeCopy(@Nullable ServerMarket m, InvestmentAccount.RestingOrder r)
    {
        if (r.book == null) return;
        if (m != null)
        {
            m.getOrderbook().removeOrder(r.book);
            removeFromBuffers(m, r.book);
        }
        r.book = null;
    }

    /** Cancels every resting order of an item (liquidation, stop loss, flat position, closing without an order). */
    private void cancelResting(ItemID id, InvestmentAccount.ItemState s)
    {
        if (s.orders.isEmpty()) return;
        ServerMarket m = market(id);
        for (InvestmentAccount.RestingOrder r : s.orders) removeCopy(m, r);
        s.orders.clear();
        dropPendingAttachments(s);
    }

    /**
     * Reduce-only (design section 4.3): cuts the take profits so their total is at most {@code max}; the newest
     * shrink first. Cut orders lose their book copy at once and are placed again with the new amount by the next
     * {@link #syncResting} (same tick). A flat position ({@code max} 0) loses all its orders and its stop loss.
     */
    private void trimTakeProfits(ItemID id, InvestmentAccount.ItemState s, long max)
    {
        if (max <= 0 && s.size == 0)
        {
            cancelResting(id, s);
            s.stopLoss = 0;
            return;
        }
        List<InvestmentAccount.RestingOrder> tps = s.orders.stream().filter(r -> r.takeProfit).toList();
        long[] trimmed = InvestmentMath.trimToTotal(tps.stream().mapToLong(r -> Math.abs(r.volume)).toArray(), max);
        ServerMarket m = market(id);
        for (int i = 0; i < trimmed.length; i++)
        {
            InvestmentAccount.RestingOrder r = tps.get(i);
            if (trimmed[i] == Math.abs(r.volume)) continue;
            removeCopy(m, r);
            if (trimmed[i] == 0) s.orders.remove(r);
            else r.volume = Long.signum(r.volume) * trimmed[i];
        }
    }

    /**
     * Keeps the book copies in line with the resting orders (design section 2.3). A copy that left the book without
     * being filled (maintenance, restart, a crossed rest the engine cancelled) is placed again with what is left of
     * it, once the market is open. Entries of a close-only market are dropped and their reserve released.
     */
    private void syncResting()
    {
        for (InvestmentAccount a : accounts.values())
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                InvestmentAccount.ItemState s = e.getValue();
                if (s.orders.isEmpty()) continue;
                ServerMarket m = market(e.getKey());
                if (m == null || m.hasWrongItem()) continue; // SM-256: the entries and take profits stay
                for (Iterator<InvestmentAccount.RestingOrder> it = s.orders.iterator(); it.hasNext(); )
                {
                    InvestmentAccount.RestingOrder r = it.next();
                    if (!r.takeProfit && !isTradable(m))
                    {
                        removeCopy(m, r);
                        it.remove();
                        dropPendingAttachments(s);
                        changed(a);
                        continue;
                    }
                    if (r.book != null)
                    {
                        if (isInMarket(m, r.book)) continue;
                        // The copy left the book: what it did not fill is still open (a late fill report books itself)
                        r.volume = r.book.getRemainingVolume();
                        r.book = null;
                        changed(a);
                        if (r.volume == 0)
                        {
                            it.remove();
                            continue;
                        }
                    }
                    if (m.getTradingState() != MarketSettings.TradingState.OPEN) continue;
                    Order order = Order.createInvestmentOrder(e.getKey(), Order.Type.LIMIT, r.volume, r.price,
                            System.currentTimeMillis(), a.accountNr);
                    m.setInvestmentFillListener(this);
                    if (m.placeInvestmentOrder(order, null, true) == ServerMarket.InvestmentPlacement.PLACED)
                        r.book = order;
                }
            }
    }

    // ponytail: linear scan of the book per resting order and tick; index the copies if books get large
    private static boolean isInMarket(ServerMarket m, Order order)
    {
        return (order.isBuyOrder() ? m.getOrderbook().getBuyLimitOrders() : m.getOrderbook().getSellLimitOrders()).contains(order)
                || m.getIncomingBuyLimitOrders().contains(order) || m.getIncomingSellLimitOrders().contains(order);
    }

    /** SM-499: true while the market takes no orders (maintenance or closed by trading hours). */
    private static boolean closedBook(ServerMarket m)
    {
        return m.getTradingState() != MarketSettings.TradingState.OPEN;
    }

    /** Closes a position whose stop loss was reached with an engine market order (no volume limit, no cooldown). */
    private void stopOut(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s, ServerMarket m)
    {
        if (closedBook(m)) // SM-499: closed at the current price without an order
        {
            closeAtLastPrice(a, id, s, InvestmentHistory.Cause.STOP_LOSS, "stop loss, market closed");
            if (!s.isolated) crossRecheck.add(a.accountNr);
            return;
        }
        cancelResting(id, s);
        Order order = Order.createInvestmentOrder(id, Order.Type.MARKET, -s.size, m.getCurrentMarketPrice(),
                System.currentTimeMillis(), a.accountNr);
        m.setInvestmentFillListener(this);
        if (m.placeInvestmentOrder(order, null, true) == ServerMarket.InvestmentPlacement.PLACED)
        {
            s.pendingOrder = order;
            s.pendingCause = InvestmentHistory.Cause.STOP_LOSS;
            backend.LOGGER.info("[Investment] account " + a.accountNr + ": stop loss of " + id + " reached at "
                    + m.getCurrentMarketPrice() + " (size " + s.size + ")");
        }
        changed(a);
    }

    /** Stop losses, after the liquidations (design section 4.4); retried while the position is not flat. */
    private void checkStopLosses(InvestmentAccount a)
    {
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
        {
            InvestmentAccount.ItemState s = e.getValue();
            if (s.stopLoss == 0 || s.size == 0 || s.liquidating) continue;
            ServerMarket m = market(e.getKey());
            if (m == null || m.hasWrongItem() || (s.pendingOrder != null && !closedBook(m))) continue;
            if (InvestmentMath.stopLossTriggered(s.size, s.stopLoss, m.getCurrentMarketPrice()))
                stopOut(a, e.getKey(), s, m);
        }
    }

    /**
     * Closes the position of an item with a market order. A player's close is cut to the market's max order volume
     * (the rest stays open for the next close).
     */
    public Result closePosition(int accountNr, ItemID itemID, @Nullable UUID player)
    {
        InvestmentAccount a = accounts.get(accountNr);
        InvestmentAccount.ItemState s = a == null ? null : a.items.get(itemID);
        if (s == null || s.size == 0) return Result.NO_POSITION;
        long volume = -s.size;
        ServerMarket m = market(itemID);
        if (player != null && m != null && m.getSettings().maxOrderVolume > 0)
            volume = Long.signum(volume) * Math.min(Math.abs(volume), m.getSettings().maxOrderVolume * scale());
        return placeMarketOrder(accountNr, itemID, volume, s.isolated, s.leverage, player);
    }

    /** SM-432 fill report: books the fill into the position and the realized profit into its pool. */
    @Override
    public void onInvestmentFill(Order order, long filledVolume, long money)
    {
        if (order.getInvestmentIndexId() != 0) // SM-462: a leg of an index position
        {
            indices.onFill(order, filledVolume, money);
            return;
        }
        InvestmentAccount a = accounts.get(order.getInvestmentAccountNr());
        if (a == null)
        {
            backend.LOGGER.warn("[Investment] fill for unknown account " + order.getInvestmentAccountNr() + " ignored");
            return;
        }
        InvestmentAccount.ItemState s = a.getOrCreate(order.getItemID(), settings().getLeverages()[0]);
        long sizeBefore = s.size;
        // SM-435: what the order is: the pending market order (player, stop loss, liquidation) or a resting copy
        InvestmentHistory.Cause cause = order == s.pendingOrder ? (s.liquidating ? InvestmentHistory.Cause.LIQUIDATION : s.pendingCause)
                : sizeBefore != 0 && Long.signum(filledVolume) != Long.signum(sizeBefore) ? InvestmentHistory.Cause.TAKE_PROFIT
                : InvestmentHistory.Cause.LIMIT;
        long balanceBefore = poolBalance(a, s);
        long realized = book(a, order.getItemID(), s, filledVolume, money, cause, null);
        if (cause == InvestmentHistory.Cause.TAKE_PROFIT || cause == InvestmentHistory.Cause.LIMIT)
            notify(a.accountNr, InvestmentHistory.Event.of(cause == InvestmentHistory.Cause.LIMIT
                            ? InvestmentHistory.EventKind.LIMIT_FILLED : InvestmentHistory.EventKind.TAKE_PROFIT_FILLED,
                    order.getItemID(), filledVolume, InvestmentMath.averagePrice(filledVolume, money, scale()), realized,
                    InvestmentMath.fractionOf(realized, balanceBefore), 0, null));
        // SM-434: a resting order follows its copy; a filled one is done
        for (Iterator<InvestmentAccount.RestingOrder> it = s.orders.iterator(); it.hasNext(); )
        {
            InvestmentAccount.RestingOrder r = it.next();
            if (r.book != order) continue;
            r.volume = order.getRemainingVolume();
            if (r.volume == 0) it.remove();
            break;
        }
        if (sizeBefore == 0 && s.size != 0 && cause == InvestmentHistory.Cause.LIMIT) applyPendingAttachments(a, order.getItemID(), s); // SM-498
        dropPendingAttachments(s);
        // Reduce-only: a shrinking position trims its take profits, a flat one loses all its orders
        if (Math.abs(s.size) < Math.abs(sizeBefore))
            trimTakeProfits(order.getItemID(), s, Math.abs(s.size));
        changed(a);
    }

    /**
     * SM-435: books one fill (or a close without an order) into the position, its pool, the open trade and the
     * history. When the position becomes flat, the trade is written as a closed position with a profit snapshot, and
     * a close by stop loss, liquidation, admin or settlement adds its event.
     *
     * @param filledVolume signed raw volume (+ bought, − sold)
     * @param money        raw money of the fill, any sign (only its amount is used)
     * @param text         event text of a close by admin (the admin's name) or settlement (the reason); may be null
     * @return the realized profit of this fill
     */
    private long book(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s, long filledVolume, long money,
                      InvestmentHistory.Cause cause, @Nullable String text)
    {
        long now = System.currentTimeMillis();
        long sizeBefore = s.size;
        long balanceBefore = poolBalance(a, s);
        InvestmentMath.Fill f = InvestmentMath.applyFill(s.size, s.entryValue, filledVolume, money);
        s.size = f.size();
        s.entryValue = f.entryValue();
        s.realizedProfit += f.realized();
        long shortfall = addToPool(a, id, s, f.realized());
        if (f.realized() != 0) // SM-436: virtual bank result and the investment profit alert
        {
            realizedByMarket.merge(id, f.realized(), Long::sum);
            Float threshold = backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_THRESHOLD.get();
            Long window = backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_WINDOW_MINUTES.get();
            if (threshold != null && window != null)
                ProfitAlerts.onInvestmentProfit(a.accountNr, id, (double) f.realized() / scale(), threshold, window);
        }

        if (sizeBefore == 0) startTrade(s, now);
        if (sizeBefore == 0 || Long.signum(sizeBefore) == Long.signum(filledVolume))
        {
            s.tradeEntryVolume += Math.abs(filledVolume);
            s.tradeEntryMoney += Math.abs(money);
        }
        else
        {
            s.tradeExitVolume += Math.min(Math.abs(filledVolume), Math.abs(sizeBefore));
            s.tradeExitMoney += Math.abs(money);
        }
        if (Math.abs(s.size) > Math.abs(s.tradeLargestSize)) s.tradeLargestSize = s.size;
        s.tradeProfit += f.realized();
        s.tradeShortfall += shortfall;

        InvestmentHistory h = history(a.accountNr);
        h.totals(id).realized += f.realized();
        store.insertFill(a.accountNr, new InvestmentHistory.Fill(now, id, filledVolume,
                InvestmentMath.averagePrice(filledVolume, money, scale()), f.realized(), cause),
                cause == InvestmentHistory.Cause.PLAYER ? s.pendingActor : currentActor());
        if (sizeBefore != 0 && Long.signum(s.size) != Long.signum(sizeBefore))
        {
            closeTrade(a, h, id, s, cause, balanceBefore, text, now);
            if (s.size != 0) // defensive flip (orders never flip): the rest is a new trade
            {
                startTrade(s, now);
                s.tradeEntryVolume = Math.abs(s.size);
                s.tradeEntryMoney = s.entryValue;
                s.tradeLargestSize = s.size;
            }
        }
        return f.realized();
    }

    private static void startTrade(InvestmentAccount.ItemState s, long now)
    {
        s.tradeOpenedMs = now;
        s.tradeLargestSize = s.tradeEntryVolume = s.tradeEntryMoney = s.tradeExitVolume = s.tradeExitMoney = 0;
        s.tradeProfit = s.tradeShortfall = 0;
    }

    /** SM-435: writes the finished trade as a closed position, a profit snapshot at once and the close event. */
    private void closeTrade(InvestmentAccount a, InvestmentHistory h, ItemID id, InvestmentAccount.ItemState s,
                            InvestmentHistory.Cause cause, long balanceBefore, @Nullable String text, long now)
    {
        InvestmentHistory.ClosedPosition c = new InvestmentHistory.ClosedPosition(s.tradeOpenedMs, now, id, s.tradeLargestSize,
                InvestmentMath.averagePrice(s.tradeEntryVolume, s.tradeEntryMoney, scale()),
                InvestmentMath.averagePrice(s.tradeExitVolume, s.tradeExitMoney, scale()), s.tradeProfit,
                InvestmentMath.fractionOf(s.tradeProfit, balanceBefore), cause, s.tradeShortfall);
        h.addClosed(c);
        store.insertClosed(a.accountNr, c, s.leverage, s.isolated); // SM-455: fixed while the trade is open
        recordProfitPoint(a, h, id, now);
        InvestmentHistory.EventKind kind = switch (cause)
        {
            case STOP_LOSS -> InvestmentHistory.EventKind.STOP_LOSS;
            case LIQUIDATION -> InvestmentHistory.EventKind.LIQUIDATED;
            case ADMIN -> InvestmentHistory.EventKind.ADMIN_CLOSE;
            case SETTLEMENT -> InvestmentHistory.EventKind.SETTLEMENT;
            default -> null; // player and take profit: their fill is the event
        };
        if (kind != null)
            notify(a.accountNr, InvestmentHistory.Event.of(kind, id, Long.signum(c.largestSize()) * s.tradeExitVolume,
                    c.exitPrice(), c.profit(), c.fraction(), poolBalance(a, s), text));
        startTrade(s, 0);
    }

    /**
     * SM-435: writes an event to the account's list and, for the kinds a player did not cause himself, sends it as a
     * chat line to every online member who may use the account (also on slave servers).
     */
    void notify(int accountNr, InvestmentHistory.Event event)
    {
        notify(accountNr, event, currentActor());
    }

    /** @param actor SM-454: the player or admin whose request caused the event; null = the engine */
    void notify(int accountNr, InvestmentHistory.Event event, @Nullable UUID actor)
    {
        InvestmentHistory.Event e = history(accountNr).number(event, System.currentTimeMillis());
        store.insertEvent(accountNr, e, actor);
        markDirty(); // the event number and read mark are saved with the state
        switch (e.kind())
        {
            case DEPOSIT, WITHDRAW, TO_ISOLATED, FROM_ISOLATED, ORDER_FILLED -> {}
            default -> notifyMembers(accountNr, e.describe());
        }
    }

    /**
     * SM-435 (admin tools, SM-443): adds an admin action to the account's event list and tells its members.
     *
     * @param text the action as it should read, with the admin's name
     */
    public void addAdminEvent(int accountNr, String text)
    {
        addAdminEvent(accountNr, text, 0, 0);
    }

    /**
     * SM-456: {@link #addAdminEvent(int, String)} with the change as numbers.
     *
     * @param amount signed change of the money the action made (raw), 0 when it moves none
     * @param extra  the new value (raw), 0 when there is none
     */
    public void addAdminEvent(int accountNr, String text, long amount, long extra)
    {
        notify(accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.ADMIN, null, 0, 0, amount, Double.NaN, extra, text));
    }

    static void removeFromBuffers(ServerMarket m, Order order)
    {
        m.getIncomingBuyMarketOrders().remove(order);
        m.getIncomingSellMarketOrders().remove(order);
        m.getIncomingBuyLimitOrders().remove(order);
        m.getIncomingSellLimitOrders().remove(order);
    }

    private void cancelPending(ItemID id, InvestmentAccount.ItemState s)
    {
        if (s.pendingOrder == null) return;
        ServerMarket m = market(id);
        if (m != null) removeFromBuffers(m, s.pendingOrder);
        s.pendingOrder = null;
    }

    // ── Closing without an order (section 4.5) ───────────────────────────────

    /**
     * Closes a position at the last market price directly in the account: no order, the price does not move. Used
     * for feature off, currency change, market deleted, account deleted, admin and an empty book.
     *
     * @param cause  SM-435: how the position ended for the history: SETTLEMENT, ADMIN or LIQUIDATION
     * @param reason log text; for ADMIN the admin's name, shown in the event
     */
    public void closeAtLastPrice(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s, InvestmentHistory.Cause cause, String reason)
    {
        cancelPending(id, s);
        cancelResting(id, s);
        s.stopLoss = 0;
        if (s.size != 0)
        {
            long size = s.size;
            long realized = book(a, id, s, -size, InvestmentMath.marketValue(size, priceOf(id, s), scale()), cause, reason);
            backend.LOGGER.info("[Investment] account " + a.accountNr + ": " + id + " closed at the last price ("
                    + reason + "), size " + size + ", profit " + realized);
        }
        s.size = 0;
        s.entryValue = 0;
        s.liquidating = false;
        s.marginCalled = false;
        changed(a);
    }

    /**
     * Closes every position of an account at the last price, moves the isolated balances to the main balance and
     * pays the main balance into the bank account. If the payout fails (e.g. the bank account is locked) the money
     * stays in the main balance and a warning is logged; it is never dropped.
     *
     * @return true when the account was paid out completely (and removed)
     */
    public boolean closeAccount(int accountNr, String reason)
    {
        return closeAccount(accountNr, reason, InvestmentHistory.Cause.SETTLEMENT, false);
    }

    /**
     * {@link #closeAccount(int, String)} with the cause of the closes (SM-443: ADMIN) and the option to keep the account
     * record while it carries an admin lock (the lock outlives a payout).
     */
    private boolean closeAccount(int accountNr, String reason, InvestmentHistory.Cause cause, boolean keepLocked)
    {
        InvestmentAccount a = accounts.get(accountNr);
        if (a == null) return true;
        indices.closeAllAtLastPrice(a, cause, reason); // SM-462
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            closeAtLastPrice(a, e.getKey(), e.getValue(), cause, reason);
        for (InvestmentAccount.ItemState s : a.items.values())
        {
            a.mainBalance += s.isolatedBalance;
            s.isolatedBalance = 0;
        }
        if (a.mainBalance > 0)
        {
            BankStatus status = bankMove(accountNr, LedgerType.INVESTMENT_TO_BANK, a.mainBalance, null);
            if (status == BankStatus.SUCCESS)
            {
                notify(accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.WITHDRAW, null, 0, 0, a.mainBalance,
                        Double.NaN, 0, reason));
                a.paidIn -= a.mainBalance;
                a.mainBalance = 0;
            }
            else
            {
                backend.LOGGER.warn("[Investment] account " + accountNr + ": payout of " + a.mainBalance + " ("
                        + reason + ") failed with " + status + "; the money stays in the main balance");
                // SM-436: flagged for the admin (snapshot, settings request, alert)
                if (!a.payoutFailed)
                {
                    a.payoutFailed = true;
                    String amount = String.format(Locale.ROOT, "%.2f", (double) a.mainBalance / scale());
                    TradeAlerts.raise(new TradeAlerts.Row(TradeAlerts.Row.KIND_INVESTMENT_PAYOUT_FAILED, null, accountNr,
                                    null, a.mainBalance, null, null, null),
                            "Investment account " + accountNr + ": payout of " + amount + " (" + reason + ") failed with "
                                    + status + "; the money stays in the investment account",
                            Component.translatable("message.stockmarket.alert.investment_payout_failed", accountNr, amount));
                }
            }
        }
        boolean paidOut = a.mainBalance == 0;
        if (paidOut) a.payoutFailed = false;
        if (paidOut && keepLocked && a.locked) // SM-462: index positions were closed above, the record can go
            a.items.values().removeIf(InvestmentAccount.ItemState::isEmpty);
        else if (paidOut) accounts.remove(accountNr);
        changed(a);
        save();
        return paidOut;
    }

    /** Closes every account ({@link #closeAccount}): feature switched off or trading currency changed. */
    public void closeAllAccounts(String reason)
    {
        for (Integer nr : new ArrayList<>(accounts.keySet()))
            closeAccount(nr, reason);
    }

    // ── Admin actions (SM-443) ───────────────────────────────────────────────

    /** Outcome of {@link #applyAdminActions}. */
    public enum AdminResult
    {
        /** All actions applied. */
        OK,
        /** No such bank account. */
        NO_ACCOUNT,
        /** The account changed since the admin loaded it: nothing was applied. */
        REVISION_CHANGED,
        /** An action refers to something that does not exist or has an invalid value: nothing was applied. */
        INVALID
    }

    /**
     * SM-443: applies a list of admin actions to an account, all or nothing. Rejected as a whole when the account's
     * revision is not {@code revision} or an action does not fit the current state. Each applied action is written to
     * the account's events and to BankSystem's audit file with the admin's name. Admin actions ignore the locks (they
     * are what sets them). The permission check is the caller's.
     *
     * @param revision  the account's revision the admin looked at (0 for an account without state)
     * @param adminUuid the admin
     * @param adminName the admin's name for events and audit
     */
    public AdminResult applyAdminActions(int accountNr, long revision, List<InvestmentAdminAction> actions, UUID adminUuid,
                                         String adminName)
    {
        if (loadBlocked) return AdminResult.INVALID;
        if (banks().getBankAccount(accountNr) == null) return AdminResult.NO_ACCOUNT;
        InvestmentAccount a = accounts.get(accountNr);
        if (revision != (a == null ? 0 : a.revision)) return AdminResult.REVISION_CHANGED;
        for (InvestmentAdminAction act : actions)
            if (!adminActionFits(a, act)) return AdminResult.INVALID;
        LedgerActor actor = LedgerActor.admin(adminUuid, adminName);
        adminActor = actor;
        try {
        for (InvestmentAdminAction act : actions)
        {
            a = accounts.get(accountNr);
            if (a == null && act.kind() != InvestmentAdminAction.Kind.PAY_OUT && act.kind() != InvestmentAdminAction.Kind.CLEAR_ACCOUNT)
                accounts.put(accountNr, a = new InvestmentAccount(accountNr));
            if (a == null) continue; // an earlier action removed the account
            applyAdminAction(a, act, adminName, actor);
            a = accounts.get(accountNr);
            if (a != null) a.items.values().removeIf(InvestmentAccount.ItemState::isEmpty);
            if (a != null) a.indices.values().removeIf(IndexPosition::isEmpty); // SM-467
        }
        } finally { adminActor = null; }
        save();
        return AdminResult.OK;
    }

    /** Whether the action refers to something that exists now, with a valid value. */
    private boolean adminActionFits(@Nullable InvestmentAccount a, InvestmentAdminAction act)
    {
        if (IndexTrading.isIndexKey(act.item())) return a != null && indices.adminFits(a, act); // SM-467
        InvestmentAccount.ItemState s = a == null || !act.item().isValid() ? null : a.items.get(act.item());
        return switch (act.kind())
        {
            case CLOSE_POSITION -> s != null && s.size != 0;
            case CANCEL_ORDER -> s != null && (act.orderId() < 0 ? s.stopLoss > 0 : findOrder(s, act.orderId()) != null);
            case LOCK_ITEM -> act.item().isValid();
            case LOCK_ACCOUNT -> true;
            case SET_MAIN_BALANCE -> act.amount() >= 0;
            case SET_ISOLATED_BALANCE -> act.amount() >= 0 && act.item().isValid()
                    && (s == null || s.isolated || (s.size == 0 && s.orders.isEmpty()));
            case PAY_OUT, CLEAR_ACCOUNT -> a != null;
        };
    }

    private void applyAdminAction(InvestmentAccount a, InvestmentAdminAction act, String adminName, LedgerActor actor)
    {
        int nr = a.accountNr;
        ItemID id = act.item();
        String item = id.isValid() ? id.getName() : "";
        InvestmentAccount.ItemState s = id.isValid() ? a.items.get(id) : null;
        String type = "investment_" + act.kind().name().toLowerCase(Locale.ROOT);
        String state;
        String event = null; // null = the action writes its own event
        long eventAmount = 0, eventExtra = 0; // SM-456: balance edits: signed change and new value
        if (IndexTrading.isIndexKey(id)) // SM-467: an index position; same tail (event, audit) below
        {
            String[] r = indices.applyAdmin(a, act, adminName);
            if (r == null) return;
            state = r[0];
            event = r[1];
            item = r[2];
        }
        else switch (act.kind())
        {
            case CLOSE_POSITION -> {
                if (s == null || s.size == 0) return;
                closeAtLastPrice(a, id, s, InvestmentHistory.Cause.ADMIN, adminName); // writes the ADMIN_CLOSE event
                state = "closed_at_last_price";
            }
            case CANCEL_ORDER -> {
                if (s == null) return;
                if (act.orderId() < 0) s.stopLoss = 0;
                else
                {
                    InvestmentAccount.RestingOrder r = findOrder(s, act.orderId());
                    if (r == null) return;
                    removeCopy(market(id), r);
                    s.orders.remove(r);
                }
                changed(a);
                state = "cancelled_" + (act.orderId() < 0 ? "stop_loss" : "order_" + act.orderId());
                event = adminName + ": cancelled " + (act.orderId() < 0 ? "the stop loss" : "an order") + " of " + item;
            }
            case LOCK_ITEM -> {
                if (s == null) s = a.getOrCreate(id, settings().getLeverages()[0]);
                s.locked = act.flag();
                changed(a);
                state = act.flag() ? "locked" : "unlocked";
                event = adminName + ": " + (act.flag() ? "locked " : "unlocked ") + item;
            }
            case LOCK_ACCOUNT -> {
                a.locked = act.flag();
                changed(a);
                state = act.flag() ? "locked" : "unlocked";
                event = adminName + ": " + (act.flag() ? "locked" : "unlocked") + " the investment account";
            }
            case SET_MAIN_BALANCE -> {
                long delta = act.amount() - a.mainBalance;
                state = "main_balance " + a.mainBalance + "->" + act.amount();
                a.mainBalance = act.amount();
                eventAmount = delta;
                eventExtra = act.amount();
                a.paidIn += delta; // the edit counts as paid in / out, so the profit percentage is not distorted
                if (a.mainBalance == 0) a.payoutFailed = false;
                changed(a);
                event = adminName + ": set the main balance to " + MoneyFormat.format(act.amount())
                        + (delta >= 0 ? " (created " : " (removed ") + MoneyFormat.format(Math.abs(delta)) + ")";
            }
            case SET_ISOLATED_BALANCE -> {
                if (s == null) s = a.getOrCreate(id, settings().getLeverages()[0]);
                long delta = act.amount() - s.isolatedBalance;
                state = "isolated_balance " + s.isolatedBalance + "->" + act.amount();
                s.isolated = true;
                s.isolatedBalance = act.amount();
                eventAmount = delta;
                eventExtra = act.amount();
                a.paidIn += delta;
                changed(a);
                event = adminName + ": set the isolated balance of " + item + " to " + MoneyFormat.format(act.amount())
                        + (delta >= 0 ? " (created " : " (removed ") + MoneyFormat.format(Math.abs(delta)) + ")";
            }
            case PAY_OUT -> {
                boolean paidOut = closeAccount(nr, "admin " + adminName, InvestmentHistory.Cause.ADMIN, true);
                state = paidOut ? "paid_out" : "payout_failed";
            }
            case CLEAR_ACCOUNT -> {
                long money = a.mainBalance + indices.clear(a); // SM-462
                for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
                {
                    InvestmentAccount.ItemState t = e.getValue();
                    money += t.isolatedBalance;
                    cancelPending(e.getKey(), t);
                    cancelResting(e.getKey(), t);
                    t.size = t.entryValue = t.isolatedBalance = t.stopLoss = 0;
                    t.liquidating = t.marginCalled = false;
                }
                a.mainBalance = a.paidIn = 0;
                a.payoutFailed = a.crossMarginCalled = false;
                a.items.values().removeIf(InvestmentAccount.ItemState::isEmpty);
                changed(a);
                state = "cleared money " + money;
                eventAmount = -money;
                event = adminName + ": cleared the account (deleted " + MoneyFormat.format(money) + " and all positions and orders)";
            }
            default -> { return; }
        }
        if (event != null) addAdminEvent(nr, event, eventAmount, eventExtra);
        AdminAudit.adminChange(type, "account " + nr + (item.isEmpty() ? "" : " item " + AdminAudit.quote(item)), state, actor);
        InvestmentAccount now = accounts.get(nr);
        if (now != null && now.items.isEmpty() && !now.locked && now.mainBalance == 0 && !now.payoutFailed
                && act.kind() == InvestmentAdminAction.Kind.CLEAR_ACCOUNT)
            accounts.remove(nr);
    }

    /** Market deleted: closes its positions at the last price before the market is removed; isolated money returns to the main balance. */
    public void closeMarketPositions(ItemID id, String reason)
    {
        indices.onMarketRemoved(id, reason + ", index retired"); // SM-462: I13, while the market still exists
        for (InvestmentAccount a : accounts.values())
        {
            InvestmentAccount.ItemState s = a.items.get(id);
            if (s == null) continue;
            closeAtLastPrice(a, id, s, InvestmentHistory.Cause.SETTLEMENT, reason);
            a.mainBalance += s.isolatedBalance;
            a.items.remove(id);
        }
        lastPrices.remove(id);
    }

    /**
     * SM-436: BankSystem merged ItemIDs (alias → canonical). Call before the alias markets are deleted. A position
     * follows the merge to the canonical market when that market exists and the account has nothing there yet; its
     * book copies are taken out and placed again under the canonical item by the next step. Otherwise (no canonical
     * market, or the account already holds the canonical item) the alias position is closed at the last price and its
     * isolated balance returns to the main balance. The virtual bank figures move to the canonical item.
     * <p>
     * Two positions of one account are never combined (SM-449): closing is the safer choice. The canonical position is
     * left alone and the alias position is realized at the alias market's last price, whatever the canonical price is.
     * A moved position keeps its size, entry value, stop loss and resting order prices but is valued at the canonical
     * price from now on: if the two prices differ, its unrealized profit jumps by size times the difference, and stop
     * loss, take profit or liquidation may trigger in the next step.
     * <p>
     * Also run at every start with the whole alias table ({@code DataManager.loadTradingData}). A position left on an
     * alias without a market is moved the same way, or closed at its entry price.
     *
     * @param aliasToCanonical the merge map of the BankSystem event
     */
    public void onItemIDsMerged(Map<ItemID, ItemID> aliasToCanonical)
    {
        for (Map.Entry<ItemID, ItemID> merge : aliasToCanonical.entrySet())
        {
            ItemID alias = merge.getKey(), canonical = merge.getValue();
            if (alias == null || canonical == null || alias.equals(canonical)) continue;
            boolean target = market(canonical) != null;
            for (InvestmentAccount a : accounts.values())
            {
                InvestmentAccount.ItemState s = a.items.get(alias);
                if (s == null) continue;
                InvestmentAccount.ItemState there = a.items.get(canonical);
                if (target && (there == null || there.isEmpty()))
                {
                    cancelPending(alias, s);
                    ServerMarket old = market(alias);
                    for (InvestmentAccount.RestingOrder r : s.orders) removeCopy(old, r);
                    s.liquidating = false;
                    a.items.remove(alias);
                    a.items.put(canonical, s);
                    backend.LOGGER.info("[Investment] account " + a.accountNr + ": position of " + alias
                            + " moved to " + canonical + " (ItemID merge), size " + s.size);
                }
                else
                {
                    closeAtLastPrice(a, alias, s, InvestmentHistory.Cause.SETTLEMENT, "item merged");
                    a.mainBalance += s.isolatedBalance;
                    a.items.remove(alias);
                }
                changed(a);
            }
            Long sf = shortfalls.remove(alias);
            if (sf != null) shortfalls.merge(canonical, sf, Long::sum);
            Long rz = realizedByMarket.remove(alias);
            if (rz != null) realizedByMarket.merge(canonical, rz, Long::sum);
            lastPrices.remove(alias);
        }
        indices.onItemIDsMerged(aliasToCanonical); // SM-462: I15
    }

    /**
     * SM-436: the accounts a switch-off (or currency change) would settle, for the warning dialog.
     *
     * @param accountNr  the account
     * @param positions  open positions
     * @param orders     resting orders
     * @param balance    main balance plus isolated balances (raw money, before the positions are closed)
     * @param unrealized unrealized profit of all positions at the last prices
     */
    public record AffectedAccount(int accountNr, int positions, int orders, long balance, long unrealized) {}

    /** SM-436: every account with money, a position or an order, ascending by number. */
    public List<AffectedAccount> getAffectedAccounts()
    {
        List<AffectedAccount> list = new ArrayList<>();
        for (InvestmentAccount a : accounts.values())
        {
            int positions = 0, orders = 0;
            long balance = a.mainBalance, unrealized = 0;
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                InvestmentAccount.ItemState s = e.getValue();
                if (s.size != 0) positions++;
                orders += s.orders.size();
                balance += s.isolatedBalance;
                unrealized += InvestmentMath.unrealized(s.size, s.entryValue, priceOf(e.getKey(), s), scale());
            }
            for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet()) // SM-462
            {
                IndexPosition ip = e.getValue();
                IndexDefinition def = indices.get(e.getKey());
                if (ip.units != 0) positions++;
                balance += ip.isolatedBalance;
                if (def != null) unrealized += indices.unrealized(def, ip);
            }
            if (balance != 0 || positions != 0 || orders != 0)
                list.add(new AffectedAccount(a.accountNr, positions, orders, balance, unrealized));
        }
        list.sort(Comparator.comparingInt(AffectedAccount::accountNr));
        return list;
    }

    /** SM-436: accounts whose settlement payout failed; their money waits in the main balance. */
    public List<Integer> getPayoutFailedAccounts()
    {
        return accounts.values().stream().filter(a -> a.payoutFailed).map(a -> a.accountNr).sorted().toList();
    }

    /** SM-436: realized player profit on a market (raw money, negative = the players lost). */
    public long getRealizedProfit(ItemID market)
    {
        return realizedByMarket.getOrDefault(market, 0L);
    }

    /**
     * SM-436: virtual bank result of a market (design section 2.4) = realized player profit and loss + liquidation
     * shortfalls. Positive = the virtual bank paid out more than it took in. This is the stored and sent value;
     * screens show {@link #bankGain}.
     */
    public long getVirtualBankResult(ItemID market)
    {
        return getRealizedProfit(market) + getShortfall(market);
    }

    /**
     * SM-528: the virtual bank result as the screens show it: positive = the bank gained, i.e.
     * {@code -realized player profit - shortfall}. Applied on display only, stored series keep their sign.
     *
     * @param virtualBankResult a value of {@link #getVirtualBankResult} (live, sent or from the series)
     * @return the bank's gain in raw money
     */
    public static long bankGain(long virtualBankResult)
    {
        return -virtualBankResult;
    }

    /**
     * SM-436: sets the investment overrides of a market (null / -1 = use the default). Leverages are cleaned like the
     * global list. Entries of a market switched to close-only are dropped by the next step.
     *
     * @param allowed         null = allowed (default), false = close-only
     * @param leverages       null or empty = the global list
     * @param maxOpenInterest cap per side in real items; -1 = the global factor, 0 = unlimited
     * @return false when there is no such market
     */
    public boolean setMarketSettings(ItemID id, @Nullable Boolean allowed, @Nullable int[] leverages, long maxOpenInterest)
    {
        ServerMarket m = market(id);
        if (m == null) return false;
        MarketSettings ms = m.getSettings();
        ms.investmentAllowed = Boolean.FALSE.equals(allowed) ? Boolean.FALSE : null;
        ms.investmentLeverages = leverages == null || leverages.length == 0 ? null
                : StockMarketModSettings.Investment.parseLeverages(Arrays.stream(leverages).mapToObj(Integer::toString)
                        .collect(java.util.stream.Collectors.joining(",")));
        ms.investmentMaxOpenInterest = Math.max(-1, maxOpenInterest);
        return true;
    }

    // ── Engine step ──────────────────────────────────────────────────────────

    /**
     * One engine step; master server thread, every tick after the markets updated. Finishes the market orders that
     * left the book's input buffers, then revalues the pools of open markets whose price changed (plus positions under
     * liquidation and cross pools to check again): liquidations first, then margin calls. Saves when due.
     */
    public void tick()
    {
        if (loadBlocked) return;
        if (!accounts.isEmpty())
        {
            finishOrders();
            for (InvestmentAccount a : accounts.values()) indices.finishOrders(a); // SM-462
            Set<ItemID> changedMarkets = new HashSet<>();
            Set<ItemID> watched = new LinkedHashSet<>();
            for (InvestmentAccount a : accounts.values())
            {
                for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
                    if (e.getValue().size != 0) watched.add(e.getKey());
                indices.legMarkets(a, watched); // SM-462: the legs of the index positions
            }
            for (ItemID id : watched)
            {
                ServerMarket m = market(id);
                // SM-499: closed markets (maintenance, trading hours) are checked too: stop losses and liquidations still trigger
                if (m == null) continue;
                long price = m.getCurrentMarketPrice();
                Long last = lastPrices.get(id);
                if (last == null || last != price)
                {
                    lastPrices.put(id, price);
                    changedMarkets.add(id);
                }
            }
            for (InvestmentAccount a : new ArrayList<>(accounts.values()))
            {
                evaluate(a, changedMarkets);
                checkStopLosses(a); // SM-434: after the liquidations
                indices.checkStopLosses(a); // SM-462
                indices.checkResting(a); // SM-463
            }
            syncResting(); // SM-434: (re)place the book copies of the resting orders
        }
        long now = System.currentTimeMillis();
        if (now - lastSeriesSampleMs >= SERIES_SAMPLE_INTERVAL_MS) sampleSeries(now);
        series.flush();
        if (now - lastProfitSnapshotMs >= PROFIT_SNAPSHOT_INTERVAL_MS)
            recordProfits(now);
        store.flush(); // SM-435: this tick's history rows, one db-worker job
        if (dirty && now - dirtySinceMs >= SAVE_DELAY_MS)
            save();
    }

    /** A market order is finished once it left the market's input buffers (filled, or its rest cancelled). */
    private void finishOrders()
    {
        for (InvestmentAccount a : accounts.values())
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                InvestmentAccount.ItemState s = e.getValue();
                Order o = s.pendingOrder;
                if (o == null) continue;
                ServerMarket m = market(e.getKey());
                if (m != null && m.getIncomingOrders().contains(o)) continue;
                s.pendingOrder = null;
                if (s.pendingCause == InvestmentHistory.Cause.PLAYER && !s.liquidating && o.getFilledVolume() != 0)
                    notify(a.accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.ORDER_FILLED, e.getKey(),
                            o.getFilledVolume(), InvestmentMath.averagePrice(o.getFilledVolume(), o.getTransferredMoney(), scale()),
                            0, Double.NaN, 0, null), s.pendingActor);
                if (s.liquidating && s.size != 0 && o.getFilledVolume() == 0)
                    closeAtLastPrice(a, e.getKey(), s, InvestmentHistory.Cause.LIQUIDATION, "liquidation, empty book");
                if (s.size == 0 && s.liquidating)
                {
                    s.liquidating = false;
                    if (!s.isolated) crossRecheck.add(a.accountNr);
                }
                changed(a);
            }
    }

    private void evaluate(InvestmentAccount a, Set<ItemID> changedMarkets)
    {
        boolean crossDue = crossRecheck.remove(a.accountNr);
        boolean crossLiquidating = false;
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
        {
            InvestmentAccount.ItemState s = e.getValue();
            if (s.size == 0) continue;
            boolean due = changedMarkets.contains(e.getKey()) || s.liquidating;
            if (s.isolated)
            {
                if (due) evaluateIsolated(a, e.getKey(), s);
            }
            else
            {
                crossDue |= due;
                crossLiquidating |= s.liquidating;
            }
        }
        int bits = indices.evaluate(a, changedMarkets); // SM-462
        crossDue |= (bits & 1) != 0;
        crossLiquidating |= (bits & 2) != 0;
        if (crossDue) evaluateCross(a, crossLiquidating);
    }

    private void evaluateIsolated(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s)
    {
        ServerMarket m = market(id);
        if (m == null || m.hasWrongItem()) return; // SM-256
        double loss = isolatedPool(id, s).loss();
        if (s.liquidating || loss <= liquidationThreshold())
        {
            liquidate(a, id, s, m);
            return;
        }
        s.marginCalled = marginCall(a, id, s.marginCalled, loss);
    }

    private void evaluateCross(InvestmentAccount a, boolean liquidating)
    {
        if (liquidating)
        {
            // Keep closing the position under liquidation; the pool is checked again once it is closed.
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                InvestmentAccount.ItemState s = e.getValue();
                ServerMarket m = market(e.getKey());
                if (!s.isolated && s.liquidating && m != null && !m.hasWrongItem())
                    liquidate(a, e.getKey(), s, m);
            }
            indices.continueCrossLiquidation(a); // SM-462
            return;
        }
        double loss = crossPool(a).loss();
        if (loss <= liquidationThreshold())
        {
            // Largest unrealized loss first, on an open market.
            ItemID worst = null;
            long worstProfit = Long.MAX_VALUE;
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                InvestmentAccount.ItemState s = e.getValue();
                ServerMarket m = market(e.getKey());
                if (s.isolated || s.size == 0 || m == null || m.hasWrongItem()) continue;
                long profit = InvestmentMath.unrealized(s.size, s.entryValue, m.getCurrentMarketPrice(), scale());
                if (profit < worstProfit)
                {
                    worstProfit = profit;
                    worst = e.getKey();
                }
            }
            long[] worstIndex = indices.worstCross(a); // SM-462: an index position may be the worst one
            if (worstIndex != null && (worst == null || worstIndex[1] < worstProfit))
            {
                indices.cancelCrossPending(a);
                for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
                    if (!e.getValue().isolated)
                    {
                        cancelPending(e.getKey(), e.getValue());
                        cancelResting(e.getKey(), e.getValue());
                    }
                indices.liquidateCross(a, (int) worstIndex[0]);
                return;
            }
            if (worst != null)
            {
                // Pending player orders of the pool are cancelled first.
                for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
                    if (!e.getValue().isolated)
                    {
                        cancelPending(e.getKey(), e.getValue());
                        cancelResting(e.getKey(), e.getValue());
                    }
                liquidate(a, worst, a.items.get(worst), market(worst));
            }
            return;
        }
        a.crossMarginCalled = marginCall(a, null, a.crossMarginCalled, loss);
    }

    /** Places (or re-places after a partial fill) the closing market order of a position under liquidation. */
    private void liquidate(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s, ServerMarket m)
    {
        if (!s.liquidating)
        {
            cancelPending(id, s);
            cancelResting(id, s);
            s.liquidating = true;
            backend.LOGGER.info("[Investment] account " + a.accountNr + ": liquidating " + id + " (size " + s.size + ")");
            changed(a); // SM-435: the players learn of it by the LIQUIDATED event once the position is closed
        }
        if (closedBook(m)) // SM-499: no order book to close in: close at the current price, like the switch-off pay-out
        {
            closeAtLastPrice(a, id, s, InvestmentHistory.Cause.LIQUIDATION, "liquidation, market closed");
            if (!s.isolated) crossRecheck.add(a.accountNr);
            return;
        }
        if (s.pendingOrder != null || s.size == 0) return;
        Order order = Order.createInvestmentOrder(id, Order.Type.MARKET, -s.size, m.getCurrentMarketPrice(),
                System.currentTimeMillis(), a.accountNr);
        m.setInvestmentFillListener(this);
        if (m.placeInvestmentOrder(order, null, true) == ServerMarket.InvestmentPlacement.PLACED)
        {
            s.pendingOrder = order;
            s.pendingCause = InvestmentHistory.Cause.LIQUIDATION;
        }
    }

    /**
     * Margin call once per crossing.
     *
     * @param called whether the call for this pool is already sent
     * @return the new flag
     */
    boolean marginCall(InvestmentAccount a, @Nullable ItemID id, boolean called, double loss)
    {
        boolean below = loss <= marginCallThreshold();
        if (below && !called)
        {
            notify(a.accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.MARGIN_CALL, id, 0, 0, 0, loss, 0, null));
            markDirty();
        }
        else if (!below && called) markDirty();
        return below;
    }

    /**
     * Chat line to every online player who may use the account: on this server directly, on slave servers through
     * {@link InvestmentMessagePacket} (SM-435).
     */
    void notifyMembers(int accountNr, Component message)
    {
        ISyncServerBankAccount account = banks().getBankAccount(accountNr);
        if (account == null) return;
        Set<UUID> members = new HashSet<>();
        UserData owner = account.getPersonalBankOwnerData();
        if (owner != null) members.add(owner.userUUID());
        for (BankUserData u : account.getUserData())
            if (canUse(account, u.userUUID)) members.add(u.userUUID);
        if (members.isEmpty()) return;
        InvestmentMessagePacket.send(new ArrayList<>(members), message);
    }

    // ── History (SM-435) ─────────────────────────────────────────────────────

    InvestmentHistory history(int accountNr)
    {
        return histories.computeIfAbsent(accountNr, InvestmentHistory::new);
    }

    /** @return the account's history, or null before anything happened on it */
    public @Nullable InvestmentHistory getHistory(int accountNr)
    {
        return histories.get(accountNr);
    }

    /** Profit point of one item: realized so far and the open position at the current price (skipped if unchanged). */
    void recordProfitPoint(InvestmentAccount a, InvestmentHistory h, ItemID id, long now)
    {
        InvestmentAccount.ItemState s = a.items.get(id);
        long unrealized = IndexTrading.isIndexKey(id) ? indices.unrealizedByKey(a, id) : s == null ? 0 : InvestmentMath.unrealized(s.size, s.entryValue, priceOf(id, s), scale());
        InvestmentMath.ProfitPoint p = new InvestmentMath.ProfitPoint(now, h.totals(id).realized, unrealized);
        if (h.takeProfitPoint(id, p))
        {
            store.insertProfit(a.accountNr, id, p);
            markDirty();
        }
    }

    /**
     * The profit snapshot timer (design section 12, BankSystem's balance-history method): per account and item the
     * realized profit and the open position at the market price; unchanged rows are skipped, old rows are thinned in
     * tiers. Also drops the history of accounts whose bank account is gone. Called by {@link #tick()} every
     * {@value #PROFIT_SNAPSHOT_INTERVAL_MS} ms; public for the tests.
     *
     * @param now epoch milliseconds of the snapshot
     */
    public void recordProfits(long now)
    {
        lastProfitSnapshotMs = now;
        for (InvestmentAccount a : accounts.values()) recordProfits(a, now);
        // the summary of a deleted bank account goes; its rows stay in the database for the audit
        if (histories.keySet().removeIf(nr -> !accounts.containsKey(nr) && banks().getBankAccount(nr) == null)) markDirty();
        if (now - lastProfitThinMs >= PROFIT_THIN_INTERVAL_MS)
        {
            lastProfitThinMs = now;
            store.thinProfits(null, now);
            series.thin(null, now);
        }
    }

    /** Profit points of one account: every item with an open position or a history. */
    private void recordProfits(InvestmentAccount a, long now)
    {
        InvestmentHistory h = histories.get(a.accountNr);
        Set<ItemID> items = new LinkedHashSet<>();
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            if (e.getValue().size != 0) items.add(e.getKey());
        items.addAll(indices.openKeys(a)); // SM-467
        if (h == null && items.isEmpty()) return;
        if (h == null) h = history(a.accountNr);
        items.addAll(h.totals.keySet());
        for (ItemID id : items) recordProfitPoint(a, h, id, now);
    }

    /**
     * Test hook: the profit snapshot and thinning of one account at a chosen time (the timer's time and the other
     * accounts stay untouched, so a test may use times in the future).
     */
    public void test_recordProfits(int accountNr, long now)
    {
        InvestmentAccount a = accounts.get(accountNr);
        if (a != null) recordProfits(a, now);
        store.thinProfits(accountNr, now);
    }

    /**
     * One page of the account's history, newest first.
     *
     * @param kind     closed positions, fills or events
     * @param offset   rows to skip from the newest
     * @param limit    rows at most (capped at 200)
     * @param markRead events only: mark every event read after the page was built (the page still shows them unread)
     */
    public CompletableFuture<InvestmentHistory.Page> historyPage(int accountNr, InvestmentHistory.PageKind kind, int offset,
                                                                 int limit, boolean markRead)
    {
        return historyPage(accountNr, kind, offset, limit, markRead, null);
    }

    /**
     * SM-436: {@link #historyPage(int, InvestmentHistory.PageKind, int, int, boolean)} of one item.
     *
     * @param item closed positions and fills only: just this item (total counts it alone); null = all items. Ignored
     *             for events.
     */
    public CompletableFuture<InvestmentHistory.Page> historyPage(int accountNr, InvestmentHistory.PageKind kind, int offset,
                                                                 int limit, boolean markRead, @Nullable ItemID item)
    {
        InvestmentHistory h = histories.get(accountNr);
        long readUpTo = h == null ? 0 : h.readUpTo;
        int unread = h == null ? 0 : h.unreadCount();
        if (h != null && markRead && kind == InvestmentHistory.PageKind.EVENTS && h.readUpTo != h.lastEventId)
        {
            h.readUpTo = h.lastEventId;
            markDirty();
        }
        return store.page(accountNr, kind, offset, limit, readUpTo, unread,
                kind == InvestmentHistory.PageKind.EVENTS ? null : item);
    }

    /**
     * The statistics of an account (design section 10): totals, one row per item and the profit series of the
     * profit chart. Open positions are valued at the current market price (on the calling thread); the series come
     * from the database.
     *
     * @param fromMs start of the series range (the last point before it is included, so the lines start at the left edge)
     * @param toMs   end of the series range
     */
    public CompletableFuture<InvestmentStatistics> statistics(int accountNr, long fromMs, long toMs)
    {
        InvestmentHistory h = histories.get(accountNr);
        if (h == null) h = new InvestmentHistory(accountNr);
        InvestmentAccount a = accounts.get(accountNr);
        Set<ItemID> items = new LinkedHashSet<>(h.totals.keySet());
        if (a != null)
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
                if (e.getValue().size != 0) items.add(e.getKey());
        if (a != null) items.addAll(indices.openKeys(a)); // SM-467
        List<InvestmentStatistics.ItemRow> rows = new ArrayList<>();
        for (ItemID id : items)
        {
            InvestmentHistory.ItemTotals t = h.totals.getOrDefault(id, new InvestmentHistory.ItemTotals());
            InvestmentAccount.ItemState s = a == null ? null : a.items.get(id);
            long open = IndexTrading.isIndexKey(id) ? (a == null ? 0 : indices.unrealizedByKey(a, id))
                    : s == null ? 0 : InvestmentMath.unrealized(s.size, s.entryValue, priceOf(id, s), scale());
            rows.add(new InvestmentStatistics.ItemRow(id, t.trades, t.won, t.lost, t.liquidations, t.realized, open, t.fractionSum));
        }
        long paidIn = a == null ? 0 : a.paidIn;
        InvestmentHistory.ClosedPosition best = h.best, worst = h.worst;
        return store.series(accountNr, fromMs, toMs).thenApply(series -> new InvestmentStatistics(accountNr, paidIn, best,
                worst, rows, InvestmentMath.sumSeries(new ArrayList<>(series.values())), series, lastProfitSnapshotMs));
    }

    // ── Snapshot ─────────────────────────────────────────────────────────────

    /** @return the account valued at the last prices; an empty snapshot before the first transfer */
    public InvestmentSnapshot snapshot(int accountNr)
    {
        InvestmentAccount a = accounts.get(accountNr);
        if (a == null) a = new InvestmentAccount(accountNr);
        Pool cross = crossPool(a);
        double liq = liquidationThreshold();
        List<InvestmentSnapshot.Item> items = new ArrayList<>();
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
        {
            ItemID id = e.getKey();
            InvestmentAccount.ItemState s = e.getValue();
            long price = priceOf(id, s);
            Pool pool = s.isolated ? isolatedPool(id, s) : cross;
            items.add(new InvestmentSnapshot.Item(id, s.isolated, s.leverage, s.isolatedBalance, s.size, s.entryValue,
                    price, InvestmentMath.unrealized(s.size, s.entryValue, price, scale()),
                    InvestmentMath.requiredMargin(s.entryValue, s.leverage), pool.available(), pool.loss(),
                    liquidationPriceOf(a, id, s), s.realizedProfit, s.liquidating, s.pendingOrder != null, s.locked,
                    s.stopLoss, s.orders.stream().map(r -> new InvestmentSnapshot.Resting(r.id, r.takeProfit, r.price, r.volume)).toList()));
        }
        List<Integer> leverages = Arrays.stream(settings().getLeverages()).boxed().toList();
        InvestmentHistory h = histories.get(accountNr);
        return new InvestmentSnapshot(accountNr, a.revision, isEnabled(), a.mainBalance, a.paidIn, a.locked,
                banks().isAccountFrozen(accountNr), cross.unrealized(), cross.required(), cross.available(),
                cross.loss(), marginCallThreshold(), liq, leverages, items, h == null ? 0 : h.unreadCount(),
                marketRules(), a.payoutFailed, indices.snapshot(a));
    }

    /** SM-436: the investment rules of every market, for the snapshot. */
    // ponytail: rebuilt per snapshot (one pass over the markets); cache per tick if snapshots get frequent
    private List<InvestmentSnapshot.MarketRule> marketRules()
    {
        List<InvestmentSnapshot.MarketRule> list = new ArrayList<>();
        for (ItemID id : markets().getAvailableMarketIDs())
        {
            ServerMarket m = market(id);
            if (m != null) list.add(new InvestmentSnapshot.MarketRule(m.getItemID(), isTradable(m), Arrays.stream(getLeverages(m)).boxed().toList()));
        }
        return list;
    }

    // ── Persistence ──────────────────────────────────────────────────────────

    /** Marks the data changed; {@link #tick()} saves it within {@value #SAVE_DELAY_MS} ms. */
    public void markDirty()
    {
        if (!dirty)
        {
            dirty = true;
            dirtySinceMs = System.currentTimeMillis();
        }
    }

    /** Saves the accounts and shortfalls now. Called by the timer, after bank transfers and by DataManager.save. */
    public boolean save()
    {
        if (loadBlocked) return true; // BS-378: keep the file as it is
        DataManager dm = backend.DATA_MANAGER;
        if (dm == null || dm.getLevelSavePath() == null) return false;
        Path folder = dm.getAbsoluteSavePath(FOLDER);
        dm.createFolder(folder);
        CompoundTag tag = new CompoundTag();
        ListTag list = new ListTag();
        for (InvestmentAccount a : accounts.values()) list.add(a.save());
        tag.put("accounts", list);
        ListTag sf = new ListTag();
        for (Map.Entry<ItemID, Long> e : shortfalls.entrySet())
        {
            CompoundTag t = new CompoundTag();
            t.putShort("ItemID", e.getKey().getShort());
            t.putLong("amount", e.getValue());
            sf.add(t);
        }
        tag.put("shortfalls", sf);
        ListTag rz = new ListTag(); // SM-436: realized profit per market (virtual bank result)
        for (Map.Entry<ItemID, Long> e : realizedByMarket.entrySet())
        {
            CompoundTag t = new CompoundTag();
            t.putShort("ItemID", e.getKey().getShort());
            t.putLong("amount", e.getValue());
            rz.add(t);
        }
        tag.put("realized", rz);
        ListTag hl = new ListTag(); // SM-435: statistics, event numbering and read marks; the rows are in the database
        for (InvestmentHistory h : histories.values()) hl.add(h.save());
        tag.put("histories", hl);
        indices.save(tag); // SM-462: the index definitions
        store.flush();
        boolean ok = dm.saveDataCompound(folder.resolve(FILE), tag);
        if (ok) dirty = false;
        else backend.LOGGER.error("[Investment] saving the investment accounts failed");
        return ok;
    }

    /** Loads the accounts (called by DataManager.load). A missing file means no accounts yet. */
    public boolean load()
    {
        clear();
        loadBlocked = false;
        try {
            if (read()) return true;
        } catch (RuntimeException e) {
            backend.LOGGER.error("[Investment] loading the investment accounts failed", e);
        }
        block();
        return false;
    }

    /** BS-378: drops everything held in memory and stops all changes and saving until a good {@link #load}. */
    public void block()
    {
        clear();
        loadBlocked = true;
    }

    private void clear()
    {
        accounts.clear();
        shortfalls.clear();
        realizedByMarket.clear();
        histories.clear();
        indices.load(new CompoundTag()); // SM-462: no definitions until the file says otherwise
        dirty = false;
    }

    private boolean read()
    {
        DataManager dm = backend.DATA_MANAGER;
        Path file = dm.getAbsoluteSavePath(FOLDER).resolve(FILE);
        if (!dm.fileExists(file)) return true;
        CompoundTag tag = dm.readDataCompound(file);
        if (tag == null) return false;
        ListTag list = NbtCompat.getList(tag, "accounts", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++)
        {
            InvestmentAccount a = InvestmentAccount.load(NbtCompat.getCompound(list, i));
            accounts.put(a.accountNr, a);
        }
        ListTag sf = NbtCompat.getList(tag, "shortfalls", Tag.TAG_COMPOUND);
        for (int i = 0; i < sf.size(); i++)
        {
            CompoundTag t = NbtCompat.getCompound(sf, i);
            shortfalls.put(new ItemID(NbtCompat.getShort(t, "ItemID")), NbtCompat.getLong(t, "amount"));
        }
        ListTag rz = NbtCompat.getList(tag, "realized", Tag.TAG_COMPOUND);
        for (int i = 0; i < rz.size(); i++)
        {
            CompoundTag t = NbtCompat.getCompound(rz, i);
            realizedByMarket.put(new ItemID(NbtCompat.getShort(t, "ItemID")), NbtCompat.getLong(t, "amount"));
        }
        ListTag hl = NbtCompat.getList(tag, "histories", Tag.TAG_COMPOUND);
        for (int i = 0; i < hl.size(); i++)
        {
            InvestmentHistory h = InvestmentHistory.load(NbtCompat.getCompound(hl, i));
            histories.put(h.accountNr, h);
        }
        indices.load(tag);
        return true;
    }

    /** Test helper: the database rows of an account in an Investment* table (column name to value). */
    public CompletableFuture<List<Map<String, Object>>> test_rows(String table, int accountNr)
    {
        return store.test_rows(table, accountNr);
    }

    /**
     * Test helper (SM-434): a restart without a restart. Takes every book copy out of the markets (the book does not
     * save them) and loads the investment file again, dropping what changed since the last save.
     */
    public boolean test_reload()
    {
        for (InvestmentAccount a : accounts.values())
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                ServerMarket m = market(e.getKey());
                for (InvestmentAccount.RestingOrder r : e.getValue().orders) removeCopy(m, r);
            }
        lastPrices.clear();
        crossRecheck.clear();
        return load();
    }

    /** Test helper: drops an account without payout (scratch accounts of the in-game suite). */
    public void test_removeAccount(int accountNr)
    {
        InvestmentAccount a = accounts.get(accountNr);
        if (a != null)
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                cancelPending(e.getKey(), e.getValue());
                cancelResting(e.getKey(), e.getValue());
            }
        if (a != null) indices.clear(a); // SM-462
        accounts.remove(accountNr);
        crossRecheck.remove(accountNr);
        histories.remove(accountNr);
        store.deleteAccount(accountNr);
        markDirty();
    }

    /** SM-443: number of accounts holding an open position in the market, directly or as a leg of an index position. */
    public int getAccountsWithPosition(ItemID market)
    {
        int n = 0;
        for (InvestmentAccount a : accounts.values())
        {
            InvestmentAccount.ItemState s = a.items.get(market);
            if (s != null && s.size != 0 || indices.holdsLeg(a, market)) n++;
        }
        return n;
    }

    /**
     * SM-437: open interest of one market, summed over the open positions of all accounts (read only).
     *
     * @param market the market's item
     * @return {@code {long, short}} in raw item units, both &ge; 0
     */
    public long[] getOpenInterest(ItemID market)
    {
        long lng = 0, sht = 0;
        for (InvestmentAccount a : accounts.values())
        {
            InvestmentAccount.ItemState s = a.items.get(market);
            if (s == null) continue;
            if (s.size > 0) lng += s.size;
            else sht -= s.size;
        }
        Map<ItemID, long[]> viaIndices = new HashMap<>(); // SM-462: the legs of index positions (I9)
        indices.addOpenInterest(viaIndices);
        long[] extra = viaIndices.get(market);
        if (extra != null) { lng += extra[0]; sht += extra[1]; }
        return new long[]{lng, sht};
    }

    // ── SM-450: series per market ────────────────────────────────────────────

    /** @return the series of values per market over time */
    public MarketSeriesStore series() { return series; }

    /** @return the smallest candle period in milliseconds: a series keeps one point per such period */
    public long seriesPeriodMs()
    {
        Long t = backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.get();
        return Math.max(1000L, t == null ? 60_000L : t);
    }

    /**
     * Records every series of every market (rules: {@link MarketSeriesStore}). Called by {@link #tick()} once per
     * {@value #SERIES_SAMPLE_INTERVAL_MS} ms; public for the tests.
     *
     * @param now epoch milliseconds
     */
    public void sampleSeries(long now)
    {
        lastSeriesSampleMs = now;
        sampleSeries(markets().getAvailableMarketIDs(), now);
    }

    /**
     * Records every series of the given markets. The open interest of all markets is summed in one pass over the
     * accounts; the bank result is a map lookup, the net flow a field read. Public for the tests.
     */
    public void sampleSeries(Collection<ItemID> ids, long now)
    {
        Map<ItemID, long[]> oi = new HashMap<>();
        for (InvestmentAccount a : accounts.values())
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                long size = e.getValue().size;
                if (size == 0) continue;
                long[] v = oi.computeIfAbsent(e.getKey(), k -> new long[2]);
                if (size > 0) v[0] += size;
                else v[1] -= size;
            }
        indices.addOpenInterest(oi); // SM-462
        sampledOpenInterest = oi;
        series.sample(ids, now, seriesPeriodMs());
    }
}
