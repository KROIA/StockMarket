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
import net.kroia.banksystem.banking.ledger.TransactionLedger;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.DepthSimulation;
import net.kroia.stockmarket.stockmarket.market.core.IInvestmentFillListener;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.data.DataManager;
import net.kroia.modutilities.NbtCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.*;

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
 */
public final class InvestmentManager implements IInvestmentFillListener
{
    /** Outcome of a request-level operation. */
    public enum Result
    {
        SUCCESS, DISABLED, NO_ACCOUNT, NO_PERMISSION, BANK_LOCKED, ACCOUNT_LOCKED, ITEM_LOCKED, NO_MARKET,
        MARKET_CLOSED, NOT_ALLOWED, INVALID_AMOUNT, NOT_ENOUGH_MONEY, LEVERAGE_NOT_ALLOWED, SETTINGS_LOCKED,
        ORDER_PENDING, LIQUIDATING, ORDER_TOO_LARGE, TRADING_TOO_FAST, BANK_FAILED, NO_POSITION
    }

    /** Direction of a money transfer. */
    public enum TransferKind { BANK_TO_MAIN, MAIN_TO_BANK, MAIN_TO_ISOLATED, ISOLATED_TO_MAIN }

    static final long SAVE_DELAY_MS = 2000;
    private static final String FOLDER = "Investments";
    private static final String FILE = "accounts.nbt";

    private final StockMarketModBackend.ServerInstances backend;
    private final Map<Integer, InvestmentAccount> accounts = new HashMap<>();
    /** Losses that exceeded a pool's balance, per market: the virtual bank's shortfall (design section 4.4). */
    private final Map<ItemID, Long> shortfalls = new HashMap<>();
    /** Last price the engine step saw per market, to detect a price change. Not saved. */
    private final Map<ItemID, Long> lastPrices = new HashMap<>();
    /** Accounts whose cross pool must be checked again in the next step (a cross liquidation finished). */
    private final Set<Integer> crossRecheck = new HashSet<>();
    private boolean dirty;
    private long dirtySinceMs;

    public InvestmentManager(StockMarketModBackend.ServerInstances backend)
    {
        this.backend = backend;
    }

    // ── Settings and rules ───────────────────────────────────────────────────

    private StockMarketModSettings.Investment settings()
    {
        return backend.SERVER_SETTINGS.INVESTMENT;
    }

    private ServerMarketManager markets()
    {
        return backend.MARKET_MANAGER.getServerMarketManager();
    }

    private ISyncServerBankManager banks()
    {
        return backend.BANK_SYSTEM_API.getServerBankManager().getSync();
    }

    private long scale()
    {
        return banks().getItemFractionScaleFactor();
    }

    /** @return true while the feature is on and no currency change waits for the restart */
    public boolean isEnabled()
    {
        return Boolean.TRUE.equals(settings().ENABLED.get()) && !markets().isCurrencyChangePendingRestart();
    }

    private double liquidationThreshold()
    {
        return -settings().LIQUIDATION_LOSS_PERCENT.get() / 100.0;
    }

    private double marginCallThreshold()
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
        return market.isVirtualOrderbookEnabled()
                && !id.equals(markets().getTradingCurrencyID())
                && id.getStackTemplate().getItem() != BankSystemItems.STAMPED_SHARE.get();
    }

    private @Nullable ServerMarket market(ItemID id)
    {
        return markets().getServerMarket(id);
    }

    // ── Access ───────────────────────────────────────────────────────────────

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
    private Result checkLocks(int accountNr, @Nullable InvestmentAccount account)
    {
        if (banks().isAccountFrozen(accountNr)) return Result.BANK_LOCKED;
        if (account != null && account.locked) return Result.ACCOUNT_LOCKED;
        return Result.SUCCESS;
    }

    // ── Pools ────────────────────────────────────────────────────────────────

    /** Valuation of one pool at the last prices. */
    private record Pool(long balance, long unrealized, long required)
    {
        long available() { return InvestmentMath.available(balance, balance + unrealized, required); }
        double loss() { return InvestmentMath.lossFraction(unrealized, balance); }
    }

    private long priceOf(ItemID id, InvestmentAccount.ItemState s)
    {
        ServerMarket m = market(id);
        if (m != null) return m.getCurrentMarketPrice();
        // No market: value at the entry price (no unrealized profit).
        return s.size == 0 ? 0 : InvestmentMath.mulDiv(s.entryValue, scale(), Math.abs(s.size));
    }

    private Pool isolatedPool(ItemID id, InvestmentAccount.ItemState s)
    {
        return new Pool(s.isolatedBalance, InvestmentMath.unrealized(s.size, s.entryValue, priceOf(id, s), scale()),
                InvestmentMath.requiredMargin(s.entryValue, s.leverage));
    }

    private Pool crossPool(InvestmentAccount a)
    {
        long unrealized = 0, required = 0;
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
        {
            InvestmentAccount.ItemState s = e.getValue();
            if (s.isolated || s.size == 0) continue;
            unrealized += InvestmentMath.unrealized(s.size, s.entryValue, priceOf(e.getKey(), s), scale());
            required += InvestmentMath.requiredMargin(s.entryValue, s.leverage);
        }
        return new Pool(a.mainBalance, unrealized, required);
    }

    private Pool poolOf(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s)
    {
        return s.isolated ? isolatedPool(id, s) : crossPool(a);
    }

    /** Books a realized profit (or loss) into the item's pool; a loss beyond the balance becomes shortfall. */
    private void addToPool(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s, long delta)
    {
        long balance = (s.isolated ? s.isolatedBalance : a.mainBalance) + delta;
        if (balance < 0)
        {
            shortfalls.merge(id, -balance, Long::sum);
            backend.LOGGER.warn("[Investment] account " + a.accountNr + ": loss exceeds the pool by " + (-balance)
                    + " on " + id + ", recorded as shortfall");
            balance = 0;
        }
        if (s.isolated) s.isolatedBalance = balance;
        else a.mainBalance = balance;
    }

    private void changed(InvestmentAccount a)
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
                changed(a);
                save();
            }
            case MAIN_TO_ISOLATED -> {
                if (a == null || itemID == null) return a == null ? Result.NOT_ENOUGH_MONEY : Result.NO_MARKET;
                InvestmentAccount.ItemState s = a.items.get(itemID);
                if (s != null && s.locked) return Result.ITEM_LOCKED;
                if (s != null && !s.isolated && (s.size != 0 || s.pendingOrder != null)) return Result.SETTINGS_LOCKED;
                if (amount > crossPool(a).available()) return Result.NOT_ENOUGH_MONEY;
                s = a.getOrCreate(itemID, settings().getLeverages()[0]);
                s.isolated = true;
                a.mainBalance -= amount;
                s.isolatedBalance += amount;
                changed(a);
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
        BankStatus status = TransactionLedger.tagged(type, actor, null,
                () -> type == LedgerType.BANK_TO_INVESTMENT ? bank.withdraw(amount) : bank.deposit(amount));
        if (status == BankStatus.SUCCESS)
            TransactionLedger.INSTANCE.log(accountNr, type, currency, amount,
                    actor != null ? TransactionLedger.player(actor) : LedgerActor.system(), null, null);
        return status;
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
        if (size != 0 && Long.signum(volume) != Long.signum(size))
            volume = Long.signum(volume) * Math.min(Math.abs(volume), Math.abs(size)); // reduce only, no flip
        else
        {
            if (!isTradable(m)) return Result.NOT_ALLOWED;
            if (Arrays.stream(settings().getLeverages()).noneMatch(l -> l == leverage)) return Result.LEVERAGE_NOT_ALLOWED;
            if (s != null && size != 0 && (s.isolated != isolated || s.leverage != leverage)) return Result.SETTINGS_LOCKED;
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
        Result placed = switch (m.placeInvestmentOrder(order, player, player == null))
        {
            case PLACED -> Result.SUCCESS;
            case MARKET_CLOSED -> Result.MARKET_CLOSED;
            case ORDER_TOO_LARGE -> Result.ORDER_TOO_LARGE;
            case TRADING_TOO_FAST -> Result.TRADING_TOO_FAST;
            case REJECTED -> Result.NOT_ALLOWED;
        };
        if (placed == Result.SUCCESS)
        {
            s.pendingOrder = order;
            changed(a);
        }
        else if (s.isEmpty()) a.items.remove(itemID);
        return placed;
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
        InvestmentAccount a = accounts.get(order.getInvestmentAccountNr());
        if (a == null)
        {
            backend.LOGGER.warn("[Investment] fill for unknown account " + order.getInvestmentAccountNr() + " ignored");
            return;
        }
        InvestmentAccount.ItemState s = a.getOrCreate(order.getItemID(), settings().getLeverages()[0]);
        InvestmentMath.Fill f = InvestmentMath.applyFill(s.size, s.entryValue, filledVolume, money);
        s.size = f.size();
        s.entryValue = f.entryValue();
        s.realizedProfit += f.realized();
        addToPool(a, order.getItemID(), s, f.realized());
        changed(a);
    }

    private static void removeFromBuffers(ServerMarket m, Order order)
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
     */
    public void closeAtLastPrice(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s, String reason)
    {
        cancelPending(id, s);
        if (s.size != 0)
        {
            long realized = InvestmentMath.unrealized(s.size, s.entryValue, priceOf(id, s), scale());
            s.realizedProfit += realized;
            addToPool(a, id, s, realized);
            backend.LOGGER.info("[Investment] account " + a.accountNr + ": " + id + " closed at the last price ("
                    + reason + "), size " + s.size + ", profit " + realized);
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
        InvestmentAccount a = accounts.get(accountNr);
        if (a == null) return true;
        for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            closeAtLastPrice(a, e.getKey(), e.getValue(), reason);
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
                a.paidIn -= a.mainBalance;
                a.mainBalance = 0;
            }
            else
                backend.LOGGER.warn("[Investment] account " + accountNr + ": payout of " + a.mainBalance + " ("
                        + reason + ") failed with " + status + "; the money stays in the main balance");
        }
        boolean paidOut = a.mainBalance == 0;
        if (paidOut) accounts.remove(accountNr);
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

    /** Market deleted: closes its positions at the last price before the market is removed; isolated money returns to the main balance. */
    public void closeMarketPositions(ItemID id, String reason)
    {
        for (InvestmentAccount a : accounts.values())
        {
            InvestmentAccount.ItemState s = a.items.get(id);
            if (s == null) continue;
            closeAtLastPrice(a, id, s, reason);
            a.mainBalance += s.isolatedBalance;
            a.items.remove(id);
        }
        lastPrices.remove(id);
    }

    // ── Engine step ──────────────────────────────────────────────────────────

    /**
     * One engine step; master server thread, every tick after the markets updated. Finishes the market orders that
     * left the book's input buffers, then revalues the pools of open markets whose price changed (plus positions under
     * liquidation and cross pools to check again): liquidations first, then margin calls. Saves when due.
     */
    public void tick()
    {
        if (!accounts.isEmpty())
        {
            finishOrders();
            Set<ItemID> changedMarkets = new HashSet<>();
            for (InvestmentAccount a : accounts.values())
                for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
                {
                    if (e.getValue().size == 0 || changedMarkets.contains(e.getKey())) continue;
                    ServerMarket m = market(e.getKey());
                    if (m == null) continue;
                    long price = m.getCurrentMarketPrice();
                    Long last = lastPrices.get(e.getKey());
                    if (last == null || last != price)
                    {
                        lastPrices.put(e.getKey(), price);
                        changedMarkets.add(e.getKey());
                    }
                }
            for (InvestmentAccount a : new ArrayList<>(accounts.values()))
                evaluate(a, changedMarkets);
        }
        if (dirty && System.currentTimeMillis() - dirtySinceMs >= SAVE_DELAY_MS)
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
                if (s.liquidating && s.size != 0 && o.getFilledVolume() == 0)
                    closeAtLastPrice(a, e.getKey(), s, "liquidation, empty book");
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
        if (crossDue) evaluateCross(a, crossLiquidating);
    }

    private void evaluateIsolated(InvestmentAccount a, ItemID id, InvestmentAccount.ItemState s)
    {
        ServerMarket m = market(id);
        if (m == null || m.getTradingState() != MarketSettings.TradingState.OPEN) return;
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
                if (!s.isolated && s.liquidating && m != null && m.getTradingState() == MarketSettings.TradingState.OPEN)
                    liquidate(a, e.getKey(), s, m);
            }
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
                if (s.isolated || s.size == 0 || m == null || m.getTradingState() != MarketSettings.TradingState.OPEN) continue;
                long profit = InvestmentMath.unrealized(s.size, s.entryValue, m.getCurrentMarketPrice(), scale());
                if (profit < worstProfit)
                {
                    worstProfit = profit;
                    worst = e.getKey();
                }
            }
            if (worst != null)
            {
                // Pending player orders of the pool are cancelled first.
                for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
                    if (!e.getValue().isolated) cancelPending(e.getKey(), e.getValue());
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
            s.liquidating = true;
            backend.LOGGER.info("[Investment] account " + a.accountNr + ": liquidating " + id + " (size " + s.size + ")");
            notifyMembers(a.accountNr, Component.translatable("message.stockmarket.investment.liquidation",
                    id.getStackTemplate().getHoverName()));
            changed(a);
        }
        if (s.pendingOrder != null || s.size == 0) return;
        Order order = Order.createInvestmentOrder(id, Order.Type.MARKET, -s.size, m.getCurrentMarketPrice(),
                System.currentTimeMillis(), a.accountNr);
        m.setInvestmentFillListener(this);
        if (m.placeInvestmentOrder(order, null, true) == ServerMarket.InvestmentPlacement.PLACED)
            s.pendingOrder = order;
    }

    /**
     * Margin call once per crossing.
     *
     * @param called whether the call for this pool is already sent
     * @return the new flag
     */
    private boolean marginCall(InvestmentAccount a, @Nullable ItemID id, boolean called, double loss)
    {
        boolean below = loss <= marginCallThreshold();
        if (below && !called)
        {
            Component pool = id == null ? Component.translatable("message.stockmarket.investment.cross_pool")
                    : id.getStackTemplate().getHoverName();
            notifyMembers(a.accountNr, Component.translatable("message.stockmarket.investment.margin_call", pool,
                    String.format(Locale.ROOT, "%.1f", loss * 100)));
            markDirty();
        }
        else if (!below && called) markDirty();
        return below;
    }

    /** Chat line to every online player on this server who may use the account. */
    private void notifyMembers(int accountNr, Component message)
    {
        MinecraftServer server = UtilitiesPlatform.getServer();
        ISyncServerBankAccount account = banks().getBankAccount(accountNr);
        if (server == null || account == null) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers())
            if (canUse(account, p.getUUID())) p.sendSystemMessage(message);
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
                    s.isolated ? InvestmentMath.liquidationPrice(s.size, s.entryValue, s.isolatedBalance, liq, scale()) : 0,
                    s.realizedProfit, s.liquidating, s.pendingOrder != null, s.locked));
        }
        List<Integer> leverages = Arrays.stream(settings().getLeverages()).boxed().toList();
        return new InvestmentSnapshot(accountNr, a.revision, isEnabled(), a.mainBalance, a.paidIn, a.locked,
                banks().isAccountFrozen(accountNr), cross.unrealized(), cross.required(), cross.available(),
                cross.loss(), marginCallThreshold(), liq, leverages, items);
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
        boolean ok = dm.saveDataCompound(folder.resolve(FILE), tag);
        if (ok) dirty = false;
        else backend.LOGGER.error("[Investment] saving the investment accounts failed");
        return ok;
    }

    /** Loads the accounts (called by DataManager.load). A missing file means no accounts yet. */
    public boolean load()
    {
        DataManager dm = backend.DATA_MANAGER;
        accounts.clear();
        shortfalls.clear();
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
        return true;
    }

    /** Test helper: drops an account without payout (scratch accounts of the in-game suite). */
    public void test_removeAccount(int accountNr)
    {
        accounts.remove(accountNr);
        crossRecheck.remove(accountNr);
        markDirty();
    }
}
