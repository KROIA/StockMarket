package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * SM-462: indices on the investment accounts (design section 17). Master only, server thread only; owned by the
 * {@link InvestmentManager}, which calls into it from its engine step and persistence.
 * <p>
 * What it holds: the definitions ({@link IndexDefinition}, saved with the investment file) and the logic of the index
 * positions ({@link IndexPosition}, saved with their account):
 * <ul>
 *   <li>Market orders: {@link IndexWalk} over the legs' books, then one investment market order per leg in the same
 *       tick, each in its own market (so every leg counts in that market's open interest, I9). The fills are collected
 *       per order; once every leg order is done the smallest common number of units is booked and the excess of the
 *       other legs is closed again (safety rule, 17.1), so the position always keeps exact proportions.</li>
 *   <li>Margin and buying cap on the gross value (I4), profit and loss on the legs (so the sum equals
 *       {@code units × (price − entry price)} and splits across the leg markets for the virtual bank, 17.3).</li>
 *   <li>Liquidation, stop loss and close of all legs together; state and trading hours as the intersection of the
 *       legs (I10, I11); retire, market removal and ItemID merge (I12, I13, I15).</li>
 * </ul>
 * The index logic reuses the investment manager's pools, locks, persistence and engine step; it never touches the
 * matching engine, price formation stays in the orders and book depth.
 */
public final class IndexTrading
{
    /** Effective state of an index, the intersection of its legs and its own switches (I11). */
    public enum State { OPEN, CLOSED, MAINTENANCE }

    /**
     * An index as clients see it.
     *
     * @param def         the definition (name, icon, leverages, legs, own switches)
     * @param state       OPEN, CLOSED (a leg is outside its trading hours) or MAINTENANCE (own or a leg's)
     * @param openAllowed new or larger positions may be opened (own switch on, every leg tradable and open)
     * @param price       index price {@code Σ quantity × leg price}, raw, may be negative; meaningful when priceKnown
     * @param priceKnown  every leg has a market with a price
     */
    public record Info(IndexDefinition def, State state, boolean openAllowed, long price, boolean priceKnown)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Info> STREAM_CODEC = StreamCodec.of(
                (buf, i) -> {
                    IndexDefinition.STREAM_CODEC.encode(buf, i.def);
                    ExtraCodecUtils.enumStreamCodec(State.class).encode(buf, i.state);
                    buf.writeBoolean(i.openAllowed);
                    buf.writeLong(i.price);
                    buf.writeBoolean(i.priceKnown);
                },
                buf -> new Info(IndexDefinition.STREAM_CODEC.decode(buf), ExtraCodecUtils.enumStreamCodec(State.class).decode(buf),
                        buf.readBoolean(), buf.readLong(), buf.readBoolean()));
    }

    /**
     * Outcome of creating an index.
     *
     * @param problem {@link IndexDefinition.Problem#OK} or what is wrong
     * @param def     the new definition when OK
     */
    public record CreateResult(IndexDefinition.Problem problem, @Nullable IndexDefinition def) {}

    private final InvestmentManager im;
    private final StockMarketModBackend.ServerInstances backend;
    private final Map<Integer, IndexDefinition> defs = new LinkedHashMap<>();
    private int lastId;

    IndexTrading(InvestmentManager im, StockMarketModBackend.ServerInstances backend)
    {
        this.im = im;
        this.backend = backend;
    }

    private long scale() { return im.scale(); }

    // ── Definitions (I1, I10, I12, I22) ──────────────────────────────────────

    /** @return the index, or null */
    public @Nullable IndexDefinition get(int id) { return defs.get(id); }

    /** @return every index, in creation order (read only) */
    public Collection<IndexDefinition> all() { return Collections.unmodifiableCollection(defs.values()); }

    /**
     * The indices that have the item as a leg: the warning list before a market is removed (I13), the item for the
     * "indices containing this item" dialog.
     *
     * @param item the item
     * @return the definitions, in creation order
     */
    public List<IndexDefinition> containing(ItemID item)
    {
        List<IndexDefinition> list = new ArrayList<>();
        for (IndexDefinition d : defs.values())
            if (d.legOf(item) >= 0) list.add(d);
        return list;
    }

    /**
     * Creates an index (admin right is the caller's check, I21). Checks the shape (I1), the unique name, that every
     * leg has a market that allows investments with a virtual order book and is no share market (I10, section 6) and
     * that the legs share trading hours (I22).
     *
     * @param name      the name, trimmed
     * @param icon      opaque icon data, may be empty
     * @param leverages the index's own leverage list: ascending, 1..100, no duplicates
     * @param legs      the legs
     */
    public CreateResult create(String name, @Nullable String icon, int[] leverages, List<IndexDefinition.Leg> legs)
    {
        name = name == null ? "" : name.trim();
        icon = icon == null ? "" : icon;
        IndexDefinition.Problem p = IndexDefinition.checkShape(name, icon, legs, leverages);
        if (p != IndexDefinition.Problem.OK) return new CreateResult(p, null);
        if (nameTaken(name, -1)) return new CreateResult(IndexDefinition.Problem.NAME_TAKEN, null);
        List<int[]> windows = new ArrayList<>();
        for (IndexDefinition.Leg l : legs)
        {
            ServerMarket m = im.market(l.item());
            if (m == null || !im.isTradable(m)) return new CreateResult(IndexDefinition.Problem.LEG_NOT_TRADABLE, null);
            windows.add(new int[]{m.getSettings().tradingOpenMinute, m.getSettings().tradingCloseMinute});
        }
        if (!IndexDefinition.haveCommonHours(windows)) return new CreateResult(IndexDefinition.Problem.NO_COMMON_HOURS, null);
        IndexDefinition d = new IndexDefinition(++lastId, name, icon, leverages, legs, System.currentTimeMillis());
        defs.put(d.id, d);
        im.markDirty();
        backend.LOGGER.debug("[Index] created " + d.id + " \"" + name + "\" with " + legs.size() + " legs");
        return new CreateResult(IndexDefinition.Problem.OK, d);
    }

    private boolean nameTaken(String name, int exceptId)
    {
        for (IndexDefinition d : defs.values())
            if (d.id != exceptId && IndexDefinition.sameName(d.name, name)) return true;
        return false;
    }

    /**
     * Changes name and icon, the only editable parts of a definition (I1).
     *
     * @return OK, or the problem; false for an unknown index is reported as {@link IndexDefinition.Problem#NO_LEGS}
     */
    public IndexDefinition.Problem edit(int id, String name, @Nullable String icon)
    {
        IndexDefinition d = defs.get(id);
        if (d == null) return IndexDefinition.Problem.NO_LEGS;
        name = name == null ? "" : name.trim();
        icon = icon == null ? "" : icon;
        if (name.isEmpty()) return IndexDefinition.Problem.NAME_EMPTY;
        if (name.length() > IndexDefinition.MAX_NAME) return IndexDefinition.Problem.NAME_TOO_LONG;
        if (icon.length() > IndexDefinition.MAX_ICON) return IndexDefinition.Problem.ICON_TOO_LONG;
        if (nameTaken(name, id)) return IndexDefinition.Problem.NAME_TAKEN;
        d.name = name;
        d.icon = icon;
        im.markDirty();
        return IndexDefinition.Problem.OK;
    }

    /**
     * The index's own close-only switch ("investment allowed", I11).
     *
     * @return false when there is no such index
     */
    public boolean setAllowed(int id, boolean allowed)
    {
        IndexDefinition d = defs.get(id);
        if (d == null) return false;
        d.allowed = allowed;
        im.markDirty();
        return true;
    }

    /**
     * The index's own maintenance: no investment change possible (I11).
     *
     * @return false when there is no such index
     */
    public boolean setMaintenance(int id, boolean maintenance)
    {
        IndexDefinition d = defs.get(id);
        if (d == null) return false;
        d.maintenance = maintenance;
        im.markDirty();
        return true;
    }

    /**
     * Retires an index (I12): its resting work is cancelled and every position is closed at the last prices
     * (design 4.5, no order); the isolated money returns to the main balance. The definition is removed.
     *
     * @param reason log text
     * @return false when there is no such index
     */
    public boolean retire(int id, String reason)
    {
        IndexDefinition d = defs.get(id);
        if (d == null) return false;
        for (InvestmentAccount a : im.allAccounts())
        {
            IndexPosition p = a.indices.get(id);
            if (p == null) continue;
            closeAtLastPrice(a, d, p, InvestmentHistory.Cause.SETTLEMENT, reason);
            a.mainBalance += p.isolatedBalance;
            a.indices.remove(id);
            im.changed(a);
        }
        defs.remove(id);
        im.markDirty();
        backend.LOGGER.info("Index \"" + d.name + "\" retired (" + reason + ")");
        return true;
    }

    // ── State and price (I3, I10, I11) ───────────────────────────────────────

    /** @return the index's effective state; a leg without market counts as maintenance */
    public State stateOf(IndexDefinition d)
    {
        if (d.maintenance) return State.MAINTENANCE;
        boolean closed = false;
        for (IndexDefinition.Leg l : d.legs())
        {
            ServerMarket m = im.market(l.item());
            if (m == null) return State.MAINTENANCE;
            switch (m.getTradingState())
            {
                case MAINTENANCE -> { return State.MAINTENANCE; }
                case CLOSED -> closed = true;
                default -> {}
            }
        }
        return closed ? State.CLOSED : State.OPEN;
    }

    /**
     * Whether new or larger positions may be opened: the index is open, its own switch is on and every leg is
     * tradable (a leg that is close-only, has no virtual order book or is no longer allowed makes the index close-only).
     */
    public boolean openAllowed(IndexDefinition d)
    {
        if (!d.allowed || stateOf(d) != State.OPEN) return false;
        for (IndexDefinition.Leg l : d.legs())
            if (!im.isTradable(im.market(l.item()))) return false;
        return true;
    }

    /** @return the index price {@code Σ quantity × leg price} (raw, may be negative), or null when a leg has no market */
    public @Nullable Long price(IndexDefinition d)
    {
        long sum = 0;
        for (IndexDefinition.Leg l : d.legs())
        {
            ServerMarket m = im.market(l.item());
            if (m == null) return null;
            sum += (long) l.quantity() * m.getCurrentMarketPrice();
        }
        return sum;
    }

    /** @return the index as clients see it */
    public Info info(IndexDefinition d)
    {
        Long price = price(d);
        return new Info(d, stateOf(d), openAllowed(d), price == null ? 0 : price, price != null);
    }

    /** @return every index as clients see it */
    public List<Info> infos()
    {
        List<Info> list = new ArrayList<>();
        for (IndexDefinition d : defs.values()) list.add(info(d));
        return list;
    }

    private long legPrice(IndexDefinition d, int leg, IndexPosition p)
    {
        ServerMarket m = im.market(d.legs().get(leg).item());
        if (m != null) return m.getCurrentMarketPrice();
        Long saved = im.removedPrice(d.legs().get(leg).item()); // SM-505: removed item, saved last price
        if (saved != null) return saved;
        // no market: valued at the entry price (no unrealized profit)
        return p.legSize[leg] == 0 ? 0 : InvestmentMath.mulDiv(p.legEntry[leg], scale(), Math.abs(p.legSize[leg]));
    }

    /** @return the position's unrealized profit at the last leg prices */
    long unrealized(IndexDefinition d, IndexPosition p)
    {
        long sum = 0;
        for (int i = 0; i < p.legSize.length; i++)
            sum += InvestmentMath.unrealized(p.legSize[i], p.legEntry[i], legPrice(d, i, p), scale());
        return sum;
    }

    /** @return required margin on the gross value of the entry (I4) */
    long required(IndexPosition p)
    {
        long reserve = 0;
        for (IndexPosition.Resting r : p.orders) reserve += r.reserve; // SM-463: queued entries reserve margin
        return InvestmentMath.requiredMargin(p.grossEntry(), p.leverage) + reserve;
    }

    private InvestmentManager.Pool isolatedPool(IndexDefinition d, IndexPosition p)
    {
        return new InvestmentManager.Pool(p.isolatedBalance, unrealized(d, p), required(p));
    }

    private InvestmentManager.Pool poolOf(InvestmentAccount a, IndexDefinition d, IndexPosition p)
    {
        return p.isolated ? isolatedPool(d, p) : im.crossPool(a);
    }

    private long poolBalance(InvestmentAccount a, IndexPosition p) { return p.isolated ? p.isolatedBalance : a.mainBalance; }

    /** Cross-pool part of the index positions: their unrealized profit. */
    long crossUnrealized(InvestmentAccount a)
    {
        long sum = 0;
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexDefinition d = defs.get(e.getKey());
            if (d != null && !e.getValue().isolated && e.getValue().units != 0) sum += unrealized(d, e.getValue());
        }
        return sum;
    }

    /** Cross-pool part of the index positions: their required margin. */
    long crossRequired(InvestmentAccount a)
    {
        long sum = 0;
        for (IndexPosition p : a.indices.values())
            if (!p.isolated && p.units != 0) sum += required(p);
        return sum;
    }

    /**
     * Index price of the entry: the price at which {@code units × (price − entry) = unrealized}.
     *
     * @return raw, may be negative; 0 for a flat position
     */
    long entryPrice(IndexDefinition d, IndexPosition p)
    {
        if (p.units == 0) return 0;
        Long price = price(d);
        if (price == null) return 0;
        return Math.round(price - (double) unrealized(d, p) * scale() / p.units);
    }

    /**
     * Liquidation price on the index price (isolated; cross at the current prices of the other positions): entry price
     * + (threshold × balance − others) × scale ÷ units. Signed, may be negative.
     */
    long liquidationPrice(InvestmentAccount a, IndexDefinition d, IndexPosition p)
    {
        if (p.units == 0) return 0;
        double others = p.isolated ? 0 : im.crossPool(a).unrealized() - unrealized(d, p);
        double balance = poolBalance(a, p);
        return Math.round(entryPrice(d, p) + (im.liquidationThreshold() * balance - others) * scale() / p.units);
    }

    // ── The walk on the real books (17.1) ────────────────────────────────────

    /**
     * Walks the legs' real books without changing them.
     *
     * @param buy        buy (true) or sell the index
     * @param limitPrice raw index price the walk may not cross, null = none
     * @param maxUnits   most raw index units
     * @param maxGross   gross money budget, {@link Long#MAX_VALUE} = none
     */
    public IndexWalk.Result walk(IndexDefinition d, boolean buy, @Nullable Long limitPrice, long maxUnits, long maxGross)
    {
        int n = d.legs().size();
        IndexWalk.Depth[] depths = new IndexWalk.Depth[n];
        for (int i = 0; i < n; i++)
        {
            IndexDefinition.Leg l = d.legs().get(i);
            ServerMarket m = im.market(l.item());
            long need = maxUnits >= Long.MAX_VALUE / 128 ? Long.MAX_VALUE / 2 : Math.abs(l.quantity()) * maxUnits;
            depths[i] = m == null ? new IndexWalk.Depth(new long[0], new long[0])
                    : IndexDepth.collect(m.getOrderbook(), m.getCurrentMarketPrice(), IndexWalk.sideIsAsk(l.quantity(), buy), need);
        }
        return IndexWalk.walk(d.quantities(), depths, buy, limitPrice, maxUnits, maxGross, scale());
    }

    // ── Market orders (I6, I7) ───────────────────────────────────────────────

    private IndexPosition getOrCreate(InvestmentAccount a, IndexDefinition d)
    {
        return a.indices.computeIfAbsent(d.id, k -> {
            IndexPosition p = new IndexPosition(d.legs().size());
            p.leverage = d.leverages[0];
            return p;
        });
    }

    /**
     * Places a market order on an index (design 17.1): a buy (positive units) or sell. An order against the position
     * only reduces it and stops at flat (no flip). An opening order is capped by the free money × leverage on the gross
     * value, by the open-interest room of every leg and, for a player, by the max order volume of every leg; the
     * margin mode and leverage are set by the first order of a flat index and fixed afterwards. The walk decides how
     * many units fill; the rest is not placed.
     *
     * @param units    raw signed index units (+ buy / long, − sell / short); rounded down to 0.01 units
     * @param isolated margin mode for an opening order
     * @param leverage leverage for an opening order, one of the index's own
     * @param player   the player (trade cooldown and max order volume apply); null = system, no limits
     */
    public Result placeMarketOrder(int accountNr, int indexId, long units, boolean isolated, int leverage, @Nullable UUID player)
    {
        if (!im.isEnabled()) return Result.DISABLED;
        long step = IndexWalk.step(scale());
        units = Long.signum(units) * (Math.abs(units) / step * step);
        if (units == 0) return Result.INVALID_AMOUNT;
        InvestmentAccount a = im.getAccount(accountNr);
        Result lock = im.checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        IndexDefinition d = defs.get(indexId);
        if (d == null) return Result.NO_MARKET;
        if (a == null) return Result.NOT_ENOUGH_MONEY;
        IndexPosition pos = a.indices.get(indexId);
        if (pos != null)
        {
            if (pos.locked) return Result.ITEM_LOCKED;
            if (pos.liquidating) return Result.LIQUIDATING;
            if (pos.pending != null) return Result.ORDER_PENDING;
        }
        if (stateOf(d) != State.OPEN) return Result.MARKET_CLOSED;
        if (player != null && im.markets().getTradeCooldownRemainingMs(player) > 0) return Result.TRADING_TOO_FAST;

        long size = pos == null ? 0 : pos.units;
        boolean reducing = size != 0 && Long.signum(units) != Long.signum(size);
        long maxUnits = Math.abs(units);
        long maxGross = Long.MAX_VALUE;
        if (reducing)
            maxUnits = Math.min(maxUnits, Math.abs(size)); // reduce only, no flip
        else
        {
            if (!openAllowed(d)) return Result.NOT_ALLOWED;
            if (Arrays.stream(d.leverages).noneMatch(l -> l == leverage)) return Result.LEVERAGE_NOT_ALLOWED;
            if (pos != null && size != 0 && (pos.isolated != isolated || pos.leverage != leverage)) return Result.SETTINGS_LOCKED;
            // open-interest room and max order volume of every leg limit the units
            for (int i = 0; i < d.legs().size(); i++)
            {
                IndexDefinition.Leg l = d.legs().get(i);
                ServerMarket m = im.market(l.item());
                boolean legLong = (units > 0) == (l.quantity() > 0);
                long room = im.openInterestRoom(m, legLong, null);
                if (room != Long.MAX_VALUE) maxUnits = Math.min(maxUnits, room / Math.abs(l.quantity()));
            }
            if (maxUnits < step) return Result.OPEN_INTEREST_LIMIT;
        }
        if (player != null)
            for (IndexDefinition.Leg l : d.legs())
            {
                long max = im.market(l.item()).getSettings().maxOrderVolume;
                if (max > 0) maxUnits = Math.min(maxUnits, max * scale() / Math.abs(l.quantity()));
            }
        maxUnits = maxUnits / step * step;
        if (maxUnits < step) return Result.ORDER_TOO_LARGE;
        Long price = price(d);
        if (price == null) return Result.MARKET_CLOSED;
        for (IndexDefinition.Leg l : d.legs())
            if (im.market(l.item()).getCurrentMarketPrice() <= 0) return Result.MARKET_CLOSED;
        if (!reducing)
        {
            if (pos == null) pos = getOrCreate(a, d);
            if (size == 0 && (pos.isolated != isolated || pos.leverage != leverage))
            {
                if (pos.isolated && !isolated)
                {
                    a.mainBalance += pos.isolatedBalance;
                    pos.isolatedBalance = 0;
                }
                pos.isolated = isolated;
                pos.leverage = leverage;
                im.changed(a);
            }
            // buying cap: free money × leverage on the gross value (I4)
            maxGross = InvestmentMath.maxOpenValue(poolOf(a, d, pos).available(), leverage);
        }
        IndexWalk.Result walk = walk(d, units > 0, null, maxUnits, maxGross);
        if (walk.units() == 0)
        {
            if (pos != null && pos.isEmpty()) a.indices.remove(indexId);
            return reducing ? Result.MARKET_CLOSED : Result.NOT_ENOUGH_MONEY;
        }
        Result placed = placeLegs(a, d, pos, Long.signum(units), walk.legVolume(), InvestmentHistory.Cause.PLAYER, player, false);
        if (placed == Result.SUCCESS && player != null) im.markets().markPlayerOrderAccepted(player);
        else if (placed != Result.SUCCESS && pos != null && pos.isEmpty()) a.indices.remove(indexId);
        return placed;
    }

    /**
     * Places one market order per leg, all in this tick. On a refusal the legs placed before are taken back (nothing
     * has matched yet).
     *
     * @param dir       +1 buys the index (positive legs bought), -1 sells it
     * @param legVolume absolute raw volume per leg
     * @param closing   true = engine close (liquidation, stop loss): leg volumes follow the position, no limits
     */
    private Result placeLegs(InvestmentAccount a, IndexDefinition d, IndexPosition pos, int dir, long[] legVolume,
                             InvestmentHistory.Cause cause, @Nullable UUID actor, boolean closing)
    {
        int n = d.legs().size();
        IndexPosition.PendingOrder pend = new IndexPosition.PendingOrder(n, cause, actor);
        long now = System.currentTimeMillis();
        for (int i = 0; i < n; i++)
        {
            IndexDefinition.Leg l = d.legs().get(i);
            if (legVolume[i] == 0) continue;
            ServerMarket m = im.market(l.item());
            long signed = (long) dir * Long.signum(l.quantity()) * legVolume[i];
            Order order = Order.createInvestmentOrder(l.item(), Order.Type.MARKET, signed, m.getCurrentMarketPrice(), now,
                    a.accountNr, d.id);
            m.setInvestmentFillListener(im);
            ServerMarket.InvestmentPlacement placed = m.placeInvestmentOrder(order, null, true);
            if (placed != ServerMarket.InvestmentPlacement.PLACED)
            {
                for (int k = 0; k < i; k++)
                    if (pend.legOrders[k] != null)
                        InvestmentManager.removeFromBuffers(im.market(d.legs().get(k).item()), pend.legOrders[k]);
                return InvestmentManager.toResult(placed);
            }
            pend.legOrders[i] = order;
        }
        pos.pending = pend;
        im.changed(a);
        return Result.SUCCESS;
    }

    /**
     * Closes the whole position with market orders (a player's close, cut to the legs' max order volume).
     *
     * @param player the player; null = system
     */
    public Result closePosition(int accountNr, int indexId, @Nullable UUID player)
    {
        InvestmentAccount a = im.getAccount(accountNr);
        IndexPosition p = a == null ? null : a.indices.get(indexId);
        if (p == null || p.units == 0) return Result.NO_POSITION;
        return placeMarketOrder(accountNr, indexId, -p.units, p.isolated, p.leverage, player);
    }

    /** The engine closes a position: every leg at its exact size, no walk, no limits (liquidation, stop loss). */
    private void placeEngineClose(InvestmentAccount a, IndexDefinition d, IndexPosition p, InvestmentHistory.Cause cause)
    {
        long[] vol = new long[p.legSize.length];
        for (int i = 0; i < vol.length; i++) vol[i] = Math.abs(p.legSize[i]);
        Result r = placeLegs(a, d, p, -Long.signum(p.units), vol, cause, null, true);
        if (r != Result.SUCCESS)
            backend.LOGGER.warn("[Index] account " + a.accountNr + ": the close of " + d.name + " was refused (" + r + "), retried next step");
    }

    // ── Fills and settlement (I7, safety rule of 17.1) ───────────────────────

    /** Fill report of a leg order or of an excess order (called by the investment manager). */
    void onFill(Order order, long filledVolume, long money)
    {
        InvestmentAccount a = im.getAccount(order.getInvestmentAccountNr());
        IndexDefinition d = defs.get(order.getInvestmentIndexId());
        IndexPosition pos = a == null ? null : a.indices.get(order.getInvestmentIndexId());
        IndexPosition.PendingOrder pend = pos == null ? null : pos.pending;
        if (d == null || pend == null)
        {
            backend.LOGGER.warn("[Index] fill for unknown index order ignored (index " + order.getInvestmentIndexId() + ")");
            return;
        }
        for (int i = 0; i < pend.legOrders.length; i++)
            if (pend.legOrders[i] == order)
            {
                pend.filled[i] += filledVolume;
                pend.money[i] += money;
                return;
            }
        for (IndexPosition.Excess e : pend.excess)
            if (e.order() == order)
            {
                // the undoing fill closes (part of) the excess: realized = what it brought + its share of the opening money
                long target = Math.abs(order.getTargetVolume());
                long open = target == 0 ? 0 : InvestmentMath.mulDiv(e.openMoney(), Math.abs(filledVolume), target);
                long[] realized = new long[pend.legOrders.length];
                realized[e.leg()] = money + open;
                book(a, d, pos, realized);
                return;
            }
    }

    /** Settles the market orders whose legs left the markets' input buffers. Called by the engine step. */
    void finishOrders(InvestmentAccount a)
    {
        for (Map.Entry<Integer, IndexPosition> e : new ArrayList<>(a.indices.entrySet()))
        {
            IndexPosition pos = e.getValue();
            IndexDefinition d = defs.get(e.getKey());
            IndexPosition.PendingOrder pend = pos.pending;
            if (pend == null || d == null) continue;
            if (!pend.settled)
            {
                if (anyInMarket(d, pend.legOrders)) continue;
                settle(a, d, pos, pend);
            }
            else
            {
                Order[] ex = pend.excess.stream().map(IndexPosition.Excess::order).toArray(Order[]::new);
                if (anyInMarket(d, ex, pend.excess)) continue;
                closeExcessRest(a, d, pos, pend);
                pos.pending = null;
                afterSettle(a, d, pos, pend, 0);
            }
        }
    }

    private boolean anyInMarket(IndexDefinition d, Order[] orders)
    {
        for (int i = 0; i < orders.length; i++)
        {
            if (orders[i] == null) continue;
            ServerMarket m = im.market(d.legs().get(i).item());
            if (m != null && m.getIncomingOrders().contains(orders[i])) return true;
        }
        return false;
    }

    private boolean anyInMarket(IndexDefinition d, Order[] orders, List<IndexPosition.Excess> excess)
    {
        for (int k = 0; k < orders.length; k++)
        {
            ServerMarket m = im.market(d.legs().get(excess.get(k).leg()).item());
            if (m != null && m.getIncomingOrders().contains(orders[k])) return true;
        }
        return false;
    }

    /**
     * All leg orders are done: books the smallest common number of units and undoes the excess of the other legs
     * (design 17.1, step 3), so the position keeps exact proportions.
     */
    private void settle(InvestmentAccount a, IndexDefinition d, IndexPosition pos, IndexPosition.PendingOrder pend)
    {
        int n = d.legs().size();
        int[] q = d.quantities();
        long units = Long.MAX_VALUE;
        int dir = 0;
        for (int i = 0; i < n; i++)
        {
            if (pend.legOrders[i] == null) continue;
            units = Math.min(units, Math.abs(pend.filled[i]) / Math.abs(q[i]));
            dir = Long.signum(pend.legOrders[i].getTargetVolume()) * Long.signum(q[i]);
        }
        if (units == Long.MAX_VALUE) units = 0;
        long[] realized = new long[n];
        long now = System.currentTimeMillis();
        long unitsBefore = pos.units;
        long balanceBefore = poolBalance(a, pos);
        double netMoney = 0; // Σ sign(quantity) × |money| of the booked part: what the index fill paid (buy) or brought (sell)
        for (int i = 0; i < n; i++)
        {
            long absFilled = Math.abs(pend.filled[i]);
            if (absFilled == 0) continue;
            long used = units * Math.abs(q[i]);
            long usedMoney = absFilled == used ? pend.money[i] : InvestmentMath.mulDiv(pend.money[i], used, absFilled);
            if (used > 0)
            {
                netMoney += Integer.signum(q[i]) * (double) Math.abs(usedMoney);
                InvestmentMath.Fill f = InvestmentMath.applyFill(pos.legSize[i], pos.legEntry[i],
                        Long.signum(pend.filled[i]) * used, usedMoney);
                pos.legSize[i] = f.size();
                pos.legEntry[i] = f.entryValue();
                realized[i] = f.realized();
            }
            long excess = absFilled - used;
            if (excess > 0)
            {
                IndexDefinition.Leg l = d.legs().get(i);
                ServerMarket m = im.market(l.item());
                long closeVolume = -Long.signum(pend.filled[i]) * excess;
                long excessMoney = pend.money[i] - usedMoney;
                Order o = Order.createInvestmentOrder(l.item(), Order.Type.MARKET, closeVolume,
                        m == null ? 0 : m.getCurrentMarketPrice(), now, a.accountNr, d.id);
                if (m != null)
                    m.setInvestmentFillListener(im);
                if (m != null && m.placeInvestmentOrder(o, null, true) == ServerMarket.InvestmentPlacement.PLACED)
                    pend.excess.add(new IndexPosition.Excess(i, o, excessMoney));
                else // cannot undo it by order: undone at the last price
                    realized[i] += excessMoney + valueAtLast(l.item(), closeVolume);
            }
        }
        pos.units += (long) dir * units;
        if (pos.units == 0) Arrays.fill(pos.legSize, 0);
        long shortfall = book(a, d, pos, realized);
        if (units > 0) // SM-467: fill row, trade, events
            recordFill(a, d, pos, unitsBefore, (long) dir * units, Math.round(netMoney * scale() / units),
                    Arrays.stream(realized).sum(), pend.cause, pend.actor, null, balanceBefore);
        if (pend.restingId != 0) applyResting(pos, pend, units);
        if (Math.abs(pos.units) < Math.abs(unitsBefore)) trimTakeProfits(pos); // reduce-only (design 4.3)
        if (pend.excess.isEmpty())
        {
            pos.pending = null;
            afterSettle(a, d, pos, pend, units);
        }
        else pend.settled = true;
        im.changed(a);
    }

    /** Money of closing a signed raw volume at the market's last price: a sell (negative volume) brings money. */
    private long valueAtLast(ItemID item, long closeVolume)
    {
        ServerMarket m = im.market(item);
        long price = m == null ? 0 : m.getCurrentMarketPrice();
        long value = InvestmentMath.marketValue(closeVolume, price, scale());
        return closeVolume < 0 ? value : -value;
    }

    /** What the excess orders did not fill is closed at the last price. */
    private void closeExcessRest(InvestmentAccount a, IndexDefinition d, IndexPosition pos, IndexPosition.PendingOrder pend)
    {
        long[] realized = new long[d.legs().size()];
        boolean any = false;
        for (IndexPosition.Excess e : pend.excess)
        {
            long rest = e.order().getRemainingVolume();
            long target = Math.abs(e.order().getTargetVolume());
            if (rest == 0 || target == 0) continue;
            ServerMarket m = im.market(d.legs().get(e.leg()).item());
            if (m != null) InvestmentManager.removeFromBuffers(m, e.order());
            realized[e.leg()] += valueAtLast(d.legs().get(e.leg()).item(), rest)
                    + InvestmentMath.mulDiv(e.openMoney(), Math.abs(rest), target);
            any = true;
        }
        if (any) book(a, d, pos, realized);
    }

    /** Books realized profit per leg: into the pool, the virtual bank figures of the leg markets and the position. */
    private long book(InvestmentAccount a, IndexDefinition d, IndexPosition pos, long[] perLeg)
    {
        long total = 0;
        int worst = 0;
        for (int i = 0; i < perLeg.length; i++)
        {
            total += perLeg[i];
            if (perLeg[i] < perLeg[worst]) worst = i;
            if (perLeg[i] != 0)
            {
                im.realizedByMarket.merge(d.legs().get(i).item(), perLeg[i], Long::sum);
                Float threshold = backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_THRESHOLD.get(); // SM-467
                Long window = backend.SERVER_SETTINGS.MARKET.PROFIT_ALERT_WINDOW_MINUTES.get();
                if (threshold != null && window != null)
                    net.kroia.stockmarket.util.ProfitAlerts.onInvestmentProfit(a.accountNr, d.legs().get(i).item(),
                            (double) perLeg[i] / scale(), threshold, window);
            }
        }
        if (total == 0) return 0;
        long[] r = im.settleDelta(a, d.legs().get(worst).item(), poolBalance(a, pos), total);
        if (pos.isolated) pos.isolatedBalance = r[0];
        else a.mainBalance = r[0];
        pos.realizedProfit += total;
        pos.tradeProfit += total;
        pos.tradeShortfall += r[1];
        im.history(a.accountNr).totals(key(d.id)).realized += total;
        im.markDirty();
        return r[1];
    }

    // ── History: fill rows, closed positions, events, profit points (SM-467) ─

    /**
     * History key of an index: a negative {@link ItemID} number ({@code -indexId}), so the history tables, the totals
     * and the profit series (all keyed by ItemID) hold index rows next to item rows without a schema change. It is no
     * valid item: screens must resolve it through {@link IndexTrading#get} (SM-466). Index events carry the index name
     * in their text ({@code name} or {@code name|admin}).
     */
    public static ItemID key(int indexId) { return new ItemID((short) -indexId, null); }

    /** @return true for a history key made by {@link #key} */
    public static boolean isIndexKey(ItemID id) { return id.getShort() < 0; }

    /** @return the index number of a history key */
    public static int indexIdOf(ItemID key) { return -key.getShort(); }

    /** @return unrealized profit of the index position behind a history key; 0 without one */
    long unrealizedByKey(InvestmentAccount a, ItemID key)
    {
        IndexPosition p = a.indices.get(indexIdOf(key));
        IndexDefinition d = defs.get(indexIdOf(key));
        return p == null || d == null || p.units == 0 ? 0 : unrealized(d, p);
    }

    /** @return the history keys of the account's open index positions */
    List<ItemID> openKeys(InvestmentAccount a)
    {
        List<ItemID> list = new ArrayList<>();
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
            if (e.getValue().units != 0) list.add(key(e.getKey()));
        return list;
    }

    /**
     * Writes one fill of an index (volume in index units, price = index price) into the history, runs the trade
     * bookkeeping and, when the position became flat, writes the closed-position row, a profit point and the close
     * event. The kinds a player did not cause himself reach the members as chat lines (translated event texts).
     *
     * @param unitsBefore the position's units before the fill
     * @param fillUnits   signed units of the fill
     * @param text        reason for a close (admin: the admin's name), may be null
     */
    private void recordFill(InvestmentAccount a, IndexDefinition d, IndexPosition pos, long unitsBefore, long fillUnits,
                            long avgPrice, long realized, InvestmentHistory.Cause cause, @Nullable UUID actor,
                            @Nullable String text, long balanceBefore)
    {
        long now = System.currentTimeMillis();
        ItemID key = key(d.id);
        InvestmentHistory h = im.history(a.accountNr);
        if (unitsBefore == 0) startTrade(pos, now);
        long value = InvestmentMath.mulDiv(avgPrice, Math.abs(fillUnits), scale());
        if (unitsBefore == 0 || Long.signum(unitsBefore) == Long.signum(fillUnits))
        {
            pos.tradeEntryUnits += Math.abs(fillUnits);
            pos.tradeEntryValue += value;
        }
        else
        {
            pos.tradeExitUnits += Math.min(Math.abs(fillUnits), Math.abs(unitsBefore));
            pos.tradeExitValue += value;
        }
        if (Math.abs(pos.units) > Math.abs(pos.tradeLargestUnits)) pos.tradeLargestUnits = pos.units;
        im.store.insertFill(a.accountNr, new InvestmentHistory.Fill(now, key, fillUnits, avgPrice, realized, cause), actor);
        boolean flat = unitsBefore != 0 && pos.units == 0;
        if (!flat)
        {
            InvestmentHistory.EventKind kind = switch (cause)
            {
                case LIMIT -> InvestmentHistory.EventKind.LIMIT_FILLED;
                case TAKE_PROFIT -> InvestmentHistory.EventKind.TAKE_PROFIT_FILLED;
                case PLAYER -> InvestmentHistory.EventKind.ORDER_FILLED;
                default -> null;
            };
            if (kind != null)
                im.notify(a.accountNr, InvestmentHistory.Event.of(kind, key, fillUnits, avgPrice, realized,
                        InvestmentMath.fractionOf(realized, balanceBefore), 0, d.name), actor);
            return;
        }
        long entry = pos.tradeEntryUnits == 0 ? 0 : InvestmentMath.mulDiv(pos.tradeEntryValue, scale(), pos.tradeEntryUnits);
        long exit = pos.tradeExitUnits == 0 ? 0 : InvestmentMath.mulDiv(pos.tradeExitValue, scale(), pos.tradeExitUnits);
        InvestmentHistory.ClosedPosition c = new InvestmentHistory.ClosedPosition(pos.tradeOpenedMs, now, key,
                pos.tradeLargestUnits, entry, exit, pos.tradeProfit, InvestmentMath.fractionOf(pos.tradeProfit, balanceBefore),
                cause, pos.tradeShortfall);
        h.addClosed(c);
        im.store.insertClosed(a.accountNr, c, pos.leverage, pos.isolated);
        im.recordProfitPoint(a, h, key, now);
        InvestmentHistory.EventKind kind = switch (cause)
        {
            case STOP_LOSS -> InvestmentHistory.EventKind.STOP_LOSS;
            case LIQUIDATION -> InvestmentHistory.EventKind.LIQUIDATED;
            case ADMIN -> InvestmentHistory.EventKind.ADMIN_CLOSE;
            case SETTLEMENT -> InvestmentHistory.EventKind.SETTLEMENT;
            case TAKE_PROFIT -> InvestmentHistory.EventKind.TAKE_PROFIT_FILLED;
            case LIMIT -> InvestmentHistory.EventKind.LIMIT_FILLED;
            default -> null; // a player's close: the fill is the event
        };
        if (kind == null && cause == InvestmentHistory.Cause.PLAYER) kind = InvestmentHistory.EventKind.ORDER_FILLED;
        if (kind != null)
        {
            String eventText = d.name + (cause == InvestmentHistory.Cause.ADMIN && text != null ? "|" + text : "");
            boolean closing = kind != InvestmentHistory.EventKind.ORDER_FILLED && kind != InvestmentHistory.EventKind.LIMIT_FILLED
                    && kind != InvestmentHistory.EventKind.TAKE_PROFIT_FILLED;
            im.notify(a.accountNr, InvestmentHistory.Event.of(kind, key, closing ? Long.signum(pos.tradeLargestUnits) * pos.tradeExitUnits : fillUnits,
                    closing ? exit : avgPrice, closing ? pos.tradeProfit : realized,
                    InvestmentMath.fractionOf(closing ? pos.tradeProfit : realized, balanceBefore), closing ? poolBalance(a, pos) : 0, eventText),
                    cause == InvestmentHistory.Cause.PLAYER ? actor : null);
        }
        startTrade(pos, 0);
    }

    private static void startTrade(IndexPosition p, long now)
    {
        p.tradeOpenedMs = now;
        p.tradeLargestUnits = p.tradeEntryUnits = p.tradeEntryValue = p.tradeExitUnits = p.tradeExitValue = 0;
        p.tradeProfit = p.tradeShortfall = 0;
    }

    private void afterSettle(InvestmentAccount a, IndexDefinition d, IndexPosition pos, IndexPosition.PendingOrder pend, long unitsDone)
    {
        if (pos.units == 0)
        {
            Arrays.fill(pos.legSize, 0);
            Arrays.fill(pos.legEntry, 0);
            pos.stopLossSet = false;
            pos.stopLoss = 0;
            boolean wasLiquidating = pos.liquidating;
            pos.liquidating = false;
            pos.marginCalled = false;
            if (wasLiquidating && !pos.isolated) im.crossRecheck.add(a.accountNr);
        }
        else if (pos.liquidating && unitsDone == 0)
            closeAtLastPrice(a, d, pos, InvestmentHistory.Cause.LIQUIDATION, "liquidation, empty book");
        if (pos.isEmpty()) a.indices.remove(d.id);
        im.changed(a);
    }

    // ── Closing without an order (4.5) ───────────────────────────────────────

    /** Takes a pending market order back (its legs leave the input buffers; nothing already filled is undone). */
    void cancelPending(IndexDefinition d, IndexPosition p)
    {
        IndexPosition.PendingOrder pend = p.pending;
        if (pend == null) return;
        for (int i = 0; i < pend.legOrders.length; i++)
        {
            ServerMarket m = im.market(d.legs().get(i).item());
            if (m == null) continue;
            if (pend.legOrders[i] != null) InvestmentManager.removeFromBuffers(m, pend.legOrders[i]);
        }
        for (IndexPosition.Excess e : pend.excess)
        {
            ServerMarket m = im.market(d.legs().get(e.leg()).item());
            if (m != null) InvestmentManager.removeFromBuffers(m, e.order());
        }
        p.pending = null;
    }

    /**
     * Closes the position of an index at the last leg prices directly in the account: no order, the price does not
     * move. Used for retire, market removal, ItemID merge, feature off, admin and an empty book.
     */
    void closeAtLastPrice(InvestmentAccount a, IndexDefinition d, IndexPosition p, InvestmentHistory.Cause cause, String reason)
    {
        cancelPending(d, p);
        if (p.units != 0)
        {
            long[] realized = new long[p.legSize.length];
            for (int i = 0; i < realized.length; i++)
            {
                if (p.legSize[i] == 0) continue;
                long value = InvestmentMath.marketValue(p.legSize[i], legPrice(d, i, p), scale());
                realized[i] = InvestmentMath.applyFill(p.legSize[i], p.legEntry[i], -p.legSize[i], value).realized();
            }
            long balanceBefore = poolBalance(a, p);
            long unitsBefore = p.units;
            book(a, d, p, realized);
            backend.LOGGER.info("[Index] account " + a.accountNr + ": " + d.name + " closed at the last prices (" + reason
                    + "), units " + net.kroia.banksystem.api.MoneyFormat.formatMoney(p.units, "%s") + ", profit "
                    + net.kroia.banksystem.api.MoneyFormat.formatMoney(Arrays.stream(realized).sum()));
            long exitPrice = 0; // SM-505: from the leg prices used above (price(d) is null when a leg market is gone)
            for (int i = 0; i < d.legs().size(); i++) exitPrice += (long) d.legs().get(i).quantity() * legPrice(d, i, p);
            p.units = 0;
            recordFill(a, d, p, unitsBefore, -unitsBefore, exitPrice, Arrays.stream(realized).sum(),
                    cause, null, reason, balanceBefore);
        }
        p.units = 0;
        p.orders.clear(); // SM-463
        Arrays.fill(p.legSize, 0);
        Arrays.fill(p.legEntry, 0);
        p.stopLossSet = false;
        p.stopLoss = 0;
        p.liquidating = false;
        p.marginCalled = false;
        im.changed(a);
    }

    /** Closes every index position of an account at the last prices; the isolated money goes to the main balance. */
    void closeAllAtLastPrice(InvestmentAccount a, InvestmentHistory.Cause cause, String reason)
    {
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexDefinition d = defs.get(e.getKey());
            IndexPosition p = e.getValue();
            if (d != null) closeAtLastPrice(a, d, p, cause, reason);
            a.mainBalance += p.isolatedBalance;
            p.isolatedBalance = 0;
        }
        a.indices.clear();
    }

    /** Admin "clear account": positions and balances vanish without payout (the caller adds the money up). */
    long clear(InvestmentAccount a)
    {
        long money = 0;
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexDefinition d = defs.get(e.getKey());
            if (d != null) cancelPending(d, e.getValue());
            money += e.getValue().isolatedBalance;
        }
        a.indices.clear();
        return money;
    }

    // ── Engine step: evaluation, liquidation, stop loss ──────────────────────

    /** @return true when a leg of the index is in the set of markets whose price changed */
    boolean legChanged(IndexDefinition d, Set<ItemID> changed)
    {
        for (IndexDefinition.Leg l : d.legs())
            if (changed.contains(l.item())) return true;
        return false;
    }

    /** The leg markets of the open index positions of an account, for the engine step's price-change detection. */
    void legMarkets(InvestmentAccount a, Set<ItemID> out)
    {
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexDefinition d = defs.get(e.getKey());
            if (d == null || e.getValue().units == 0) continue;
            for (IndexDefinition.Leg l : d.legs()) out.add(l.item());
        }
    }

    /** @return true when every leg has a market (SM-499: liquidations and stop losses also run while a market is closed) */
    private boolean hasMarkets(IndexDefinition d)
    {
        for (IndexDefinition.Leg l : d.legs())
        {
            ServerMarket m = im.market(l.item());
            if (m == null || m.hasWrongItem()) return false; // SM-256: no automatic closes on a wrong-item leg
        }
        return true;
    }

    /** @return true when every leg market is open (otherwise a liquidation / stop loss closes at the last prices) */
    private boolean allOpen(IndexDefinition d)
    {
        for (IndexDefinition.Leg l : d.legs())
        {
            ServerMarket m = im.market(l.item());
            if (m == null || m.getTradingState() != MarketSettings.TradingState.OPEN) return false;
        }
        return true;
    }

    /**
     * Evaluates the index positions of an account for the engine step: isolated pools are liquidated or margin-called
     * here; cross ones are reported to the caller, which values the cross pool.
     *
     * @param changed the markets whose price changed this step
     * @return {@code {crossDue, crossLiquidating}} as bits 1 and 2
     */
    int evaluate(InvestmentAccount a, Set<ItemID> changed)
    {
        int bits = 0;
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexPosition p = e.getValue();
            IndexDefinition d = defs.get(e.getKey());
            if (p.units == 0 || d == null) continue;
            boolean due = legChanged(d, changed) || p.liquidating;
            if (p.isolated)
            {
                if (due && hasMarkets(d)) evaluateIsolated(a, d, p);
            }
            else
            {
                if (due) bits |= 1;
                if (p.liquidating) bits |= 2;
            }
        }
        return bits;
    }

    private void evaluateIsolated(InvestmentAccount a, IndexDefinition d, IndexPosition p)
    {
        double loss = isolatedPool(d, p).loss();
        if (p.liquidating || loss <= im.liquidationThreshold())
        {
            liquidate(a, d, p);
            return;
        }
        boolean below = loss <= im.marginCallThreshold();
        if (below && !p.marginCalled) // SM-467: a translated MARGIN_CALL event (history and chat)
            im.notify(a.accountNr, InvestmentHistory.Event.of(InvestmentHistory.EventKind.MARGIN_CALL, key(d.id), 0, 0, 0,
                    loss, 0, d.name), null);
        if (below != p.marginCalled) im.markDirty();
        p.marginCalled = below;
    }

    /** Cross: keeps closing the index positions under liquidation. */
    void continueCrossLiquidation(InvestmentAccount a)
    {
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexPosition p = e.getValue();
            IndexDefinition d = defs.get(e.getKey());
            if (d != null && !p.isolated && p.liquidating && hasMarkets(d)) liquidate(a, d, p);
        }
    }

    /**
     * Cross: the cross index position with the largest unrealized loss on open markets.
     *
     * @return {@code {index id, profit}}, or null when there is none
     */
    @Nullable long[] worstCross(InvestmentAccount a)
    {
        long[] worst = null;
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexPosition p = e.getValue();
            IndexDefinition d = defs.get(e.getKey());
            if (d == null || p.isolated || p.units == 0 || !hasMarkets(d)) continue;
            long profit = unrealized(d, p);
            if (worst == null || profit < worst[1]) worst = new long[]{e.getKey(), profit};
        }
        return worst;
    }

    /** Cross liquidation of one index position: its pending order is cancelled, then it is closed. */
    void liquidateCross(InvestmentAccount a, int indexId)
    {
        IndexDefinition d = defs.get(indexId);
        IndexPosition p = a.indices.get(indexId);
        if (d != null && p != null) liquidate(a, d, p);
    }

    /** Cancels the pending orders of the cross index positions (a cross liquidation starts). */
    void cancelCrossPending(InvestmentAccount a)
    {
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexDefinition d = defs.get(e.getKey());
            if (d != null && !e.getValue().isolated) cancelPending(d, e.getValue());
        }
    }

    /** Places (or re-places after a partial fill) the closing orders of a position under liquidation (all legs together). */
    private void liquidate(InvestmentAccount a, IndexDefinition d, IndexPosition p)
    {
        if (!p.liquidating)
        {
            cancelPending(d, p);
            p.orders.clear(); // SM-463: queued orders go, their reserve is free again
            p.liquidating = true;
            backend.LOGGER.info("[Index] account " + a.accountNr + ": liquidating " + d.name + " (units " + p.units + ")");
            im.changed(a);
        }
        if (!allOpen(d)) // SM-499: no order book to close in: close at the last prices
        {
            closeAtLastPrice(a, d, p, InvestmentHistory.Cause.LIQUIDATION, "liquidation, market closed");
            if (!p.isolated) im.crossRecheck.add(a.accountNr);
            return;
        }
        if (p.pending != null || p.units == 0) return;
        placeEngineClose(a, d, p, InvestmentHistory.Cause.LIQUIDATION);
    }

    /** Stop losses, after the liquidations; retried while the position is not flat. */
    void checkStopLosses(InvestmentAccount a)
    {
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexPosition p = e.getValue();
            IndexDefinition d = defs.get(e.getKey());
            if (d == null || !p.stopLossSet || p.units == 0 || p.liquidating || !hasMarkets(d)) continue;
            boolean open = allOpen(d);
            if (p.pending != null && open) continue;
            Long price = price(d);
            if (price == null) continue;
            if (p.units > 0 ? price <= p.stopLoss : price >= p.stopLoss)
            {
                if (!open) // SM-499: closed at the last prices without an order
                {
                    closeAtLastPrice(a, d, p, InvestmentHistory.Cause.STOP_LOSS, "stop loss, market closed");
                    if (!p.isolated) im.crossRecheck.add(a.accountNr);
                    continue;
                }
                p.orders.clear(); // SM-463
                // the stop loss stays set until the position is flat: an unfilled rest is closed again next step
                placeEngineClose(a, d, p, InvestmentHistory.Cause.STOP_LOSS); // market order, no price guarantee
                im.changed(a);
            }
        }
    }

    /**
     * Sets or removes the stop loss of an index position: the trigger lies strictly between the liquidation price
     * and the current index price (long: liquidation &lt; stop &lt; price). The index price can be negative, so
     * "off" is its own flag. A stop loss can only be set or changed while every leg market is open (SM-538): the index
     * price moves with the open legs, and a stop on it would close the closed ones at their frozen prices. Removing
     * is always allowed; a stop set before stays and works.
     *
     * @param price raw index price trigger; ignored when {@code off}
     * @param off   true = remove the stop loss
     */
    public Result setStopLoss(int accountNr, int indexId, long price, boolean off)
    {
        InvestmentAccount a = im.getAccount(accountNr);
        Result lock = im.checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        IndexPosition p = a == null ? null : a.indices.get(indexId);
        IndexDefinition d = defs.get(indexId);
        if (p == null || d == null || p.units == 0) return Result.NO_POSITION;
        if (p.locked) return Result.ITEM_LOCKED;
        if (p.liquidating) return Result.LIQUIDATING;
        if (!off)
        {
            if (!im.isEnabled()) return Result.DISABLED;
            Long current = price(d);
            if (current == null) return Result.NO_MARKET;
            if (!allOpen(d)) return Result.MARKET_CLOSED; // SM-538
            long liq = liquidationPrice(a, d, p);
            boolean triggered = p.units > 0 ? current <= price : current >= price; // SM-498: already past the price, closes at the next step
            boolean ok = triggered || (p.units > 0 ? price > liq && price < current : price > current && price < liq);
            if (!ok) return Result.INVALID_PRICE;
        }
        p.stopLossSet = !off;
        p.stopLoss = off ? 0 : price;
        im.changed(a);
        return Result.SUCCESS;
    }

    // ── Queued limit entries and take profits (I6, I7, I23) ──────────────────

    /**
     * Queues a limit entry: opens or enlarges the position when the walk reaches {@code price}. Reserves
     * {@code units × gross value at the current leg prices ÷ leverage} of the pool (I23). Not against the position, and
     * on a flat index all entries point the same way. Refused on a close-only index. Margin mode and leverage are set
     * and fixed like for a market order.
     *
     * @param units    raw signed index units (+ buy, - sell), rounded down to 0.01
     * @param price    limit on the index price (signed)
     * @param isolated margin mode
     * @param leverage one of the index's own leverages
     */
    public Result placeLimitEntry(int accountNr, int indexId, long units, long price, boolean isolated, int leverage)
    {
        return placeResting(accountNr, indexId, false, units, price, isolated, leverage);
    }

    /**
     * Queues a take profit: a reduce-only order against the position that fills when the walk reaches {@code price}.
     * All take profits together are at most the position.
     *
     * @param units raw index units to close, &gt; 0 (the direction follows from the position)
     * @param price limit on the index price (signed): a long sells at this price or higher
     */
    public Result placeTakeProfit(int accountNr, int indexId, long units, long price)
    {
        return placeResting(accountNr, indexId, true, Math.abs(units), price, false, 0);
    }

    private Result placeResting(int accountNr, int indexId, boolean takeProfit, long units, long price, boolean isolated, int leverage)
    {
        if (!im.isEnabled()) return Result.DISABLED;
        long step = IndexWalk.step(scale());
        units = Long.signum(units) * (Math.abs(units) / step * step);
        if (units == 0) return Result.INVALID_AMOUNT;
        InvestmentAccount a = im.getAccount(accountNr);
        Result lock = im.checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        IndexDefinition d = defs.get(indexId);
        if (d == null) return Result.NO_MARKET;
        if (a == null) return takeProfit ? Result.NO_POSITION : Result.NOT_ENOUGH_MONEY;
        IndexPosition pos = a.indices.get(indexId);
        if (pos != null)
        {
            if (pos.locked) return Result.ITEM_LOCKED;
            if (pos.liquidating) return Result.LIQUIDATING;
        }
        if (stateOf(d) != State.OPEN) return Result.MARKET_CLOSED;
        long size = pos == null ? 0 : pos.units;
        long reserve = 0;
        if (takeProfit)
        {
            if (size == 0) return Result.NO_POSITION;
            units = -Long.signum(size) * Math.abs(units);
            long total = Math.abs(units);
            for (IndexPosition.Resting r : pos.orders) if (r.takeProfit) total += Math.abs(r.units);
            if (total > Math.abs(size)) return Result.EXCEEDS_POSITION;
        }
        else
        {
            if (size != 0 && Long.signum(units) != Long.signum(size)) return Result.WRONG_DIRECTION;
            if (pos != null && size == 0)
                for (IndexPosition.Resting r : pos.orders)
                    if (!r.takeProfit && Long.signum(r.units) != Long.signum(units)) return Result.WRONG_DIRECTION;
            if (!openAllowed(d)) return Result.NOT_ALLOWED;
            if (Arrays.stream(d.leverages).noneMatch(l -> l == leverage)) return Result.LEVERAGE_NOT_ALLOWED;
            for (int i = 0; i < d.legs().size(); i++)
            {
                IndexDefinition.Leg l = d.legs().get(i);
                boolean legLong = (units > 0) == (l.quantity() > 0);
                if (Math.abs(units) * Math.abs(l.quantity()) > im.openInterestRoom(im.market(l.item()), legLong, null))
                    return Result.OPEN_INTEREST_LIMIT;
            }
            boolean fixed = pos != null && (size != 0 || pos.pending != null || !pos.orders.isEmpty());
            if (fixed && (pos.isolated != isolated || pos.leverage != leverage)) return Result.SETTINGS_LOCKED;
            if (pos == null) pos = getOrCreate(a, d);
            if (pos.isolated != isolated || pos.leverage != leverage)
            {
                if (pos.isolated && !isolated)
                {
                    a.mainBalance += pos.isolatedBalance;
                    pos.isolatedBalance = 0;
                }
                pos.isolated = isolated;
                pos.leverage = leverage;
            }
            reserve = InvestmentMath.requiredMargin(grossAtCurrent(d, Math.abs(units)), leverage);
            if (reserve > poolOf(a, d, pos).available())
            {
                if (pos.isEmpty()) a.indices.remove(indexId);
                return Result.NOT_ENOUGH_MONEY;
            }
        }
        pos.orders.add(new IndexPosition.Resting(++a.lastOrderId, takeProfit, price, units, reserve));
        im.changed(a);
        return Result.SUCCESS;
    }

    /**
     * SM-502: changes the amount and price of a queued order (limit entry or take profit, e.g. a line dragged in
     * the chart). Checked like a new order of the same kind: the old one is taken out, the new one placed, and on a
     * refusal the old one is put back as it was.
     *
     * @param units new raw index units, &gt; 0 (the direction stays)
     * @param price new limit on the index price (signed)
     */
    public Result changeOrder(int accountNr, int indexId, long orderId, long units, long price)
    {
        InvestmentAccount a = im.getAccount(accountNr);
        IndexPosition pos = a == null ? null : a.indices.get(indexId);
        IndexPosition.Resting old = pos == null ? null : pos.orders.stream().filter(o -> o.id == orderId).findFirst().orElse(null);
        if (old == null) return Result.NO_ORDER;
        if (pos.pending != null) return Result.ORDER_PENDING; // the order is being filled right now
        int at = pos.orders.indexOf(old);
        pos.orders.remove(old);
        Result r = placeResting(accountNr, indexId, old.takeProfit, Long.signum(old.units) * Math.abs(units), price, pos.isolated, pos.leverage);
        if (r != Result.SUCCESS)
        {
            a.indices.putIfAbsent(indexId, pos); // a refused entry may have dropped the then empty position
            pos.orders.add(at, old);
        }
        return r;
    }

    /** Gross value {@code Σ |quantity| × leg price × units} at the current leg prices (raw money). */
    private long grossAtCurrent(IndexDefinition d, long units)
    {
        long perUnit = 0;
        for (IndexDefinition.Leg l : d.legs())
            perUnit += (long) Math.abs(l.quantity()) * im.market(l.item()).getCurrentMarketPrice();
        return InvestmentMath.mulDiv(perUnit, units, scale());
    }

    /** Cancels a queued limit entry or take profit; the entry's reserve is free again. Allowed while the index is closed. */
    public Result cancelOrder(int accountNr, int indexId, long orderId)
    {
        InvestmentAccount a = im.getAccount(accountNr);
        Result lock = im.checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        IndexPosition p = a == null ? null : a.indices.get(indexId);
        IndexPosition.Resting r = p == null ? null : p.orders.stream().filter(o -> o.id == orderId).findFirst().orElse(null);
        if (r == null) return Result.NO_ORDER;
        if (p.locked) return Result.ITEM_LOCKED;
        p.orders.remove(r);
        if (p.pending != null && p.pending.restingId == orderId) p.pending.restingId = 0;
        if (p.isEmpty()) a.indices.remove(indexId);
        im.changed(a);
        return Result.SUCCESS;
    }

    /** Reduce-only: cuts the take profits so their total is at most the position; a flat position loses all orders. */
    private void trimTakeProfits(IndexPosition p)
    {
        if (p.units == 0)
        {
            p.orders.clear();
            return;
        }
        List<IndexPosition.Resting> tps = p.orders.stream().filter(r -> r.takeProfit).toList();
        long[] cut = InvestmentMath.trimToTotal(tps.stream().mapToLong(r -> Math.abs(r.units)).toArray(), Math.abs(p.units));
        for (int i = 0; i < cut.length; i++)
        {
            IndexPosition.Resting r = tps.get(i);
            if (cut[i] == 0) p.orders.remove(r);
            else r.units = Long.signum(r.units) * cut[i];
        }
    }

    /** The queued order filled {@code units}: its rest shrinks (and its reserve with it) or it is done. */
    private void applyResting(IndexPosition pos, IndexPosition.PendingOrder pend, long units)
    {
        for (Iterator<IndexPosition.Resting> it = pos.orders.iterator(); it.hasNext(); )
        {
            IndexPosition.Resting r = it.next();
            if (r.id != pend.restingId) continue;
            long before = Math.abs(r.units), left = Math.max(0, before - units);
            r.units = Long.signum(r.units) * left;
            r.reserve = before == 0 ? 0 : InvestmentMath.mulDiv(r.reserve, left, before);
            if (left == 0 || pend.cancelRest) it.remove(); // I23: the free money covered only part of it
            return;
        }
    }

    /**
     * The per-tick check of the queued orders (design I6): the walk runs with the order's limit price; when it fills,
     * the legs are placed as market orders in this tick, so the price is guaranteed by the walk. The rest of a
     * partial fill stays queued (I7). A limit entry re-checks the free money at fill; what the money does not cover is
     * cancelled (I23). One order per position per step.
     */
    void checkResting(InvestmentAccount a)
    {
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexPosition pos = e.getValue();
            IndexDefinition d = defs.get(e.getKey());
            if (d == null || pos.orders.isEmpty() || pos.pending != null || pos.liquidating) continue;
            if (!openAllowed(d) && pos.orders.removeIf(r -> !r.takeProfit)) im.changed(a); // close-only: entries are dropped
            if (stateOf(d) != State.OPEN) continue;
            for (IndexPosition.Resting r : new ArrayList<>(pos.orders))
            {
                boolean buy = r.units > 0;
                long maxUnits = Math.abs(r.units), maxGross = Long.MAX_VALUE;
                boolean moneyShort = false;
                if (r.takeProfit)
                {
                    if (pos.units == 0) { pos.orders.remove(r); continue; }
                    maxUnits = Math.min(maxUnits, Math.abs(pos.units));
                }
                else
                {
                    for (int i = 0; i < d.legs().size(); i++)
                    {
                        IndexDefinition.Leg l = d.legs().get(i);
                        long room = im.openInterestRoom(im.market(l.item()), (r.units > 0) == (l.quantity() > 0), null);
                        if (room != Long.MAX_VALUE) maxUnits = Math.min(maxUnits, room / Math.abs(l.quantity()));
                    }
                    maxGross = InvestmentMath.maxOpenValue(poolOf(a, d, pos).available() + r.reserve, pos.leverage);
                }
                IndexWalk.Result w = walk(d, buy, r.price, maxUnits, maxGross);
                if (!r.takeProfit && w.units() < maxUnits)
                    moneyShort = walk(d, buy, r.price, maxUnits, Long.MAX_VALUE).units() > w.units();
                if (w.units() == 0)
                {
                    if (moneyShort) { pos.orders.remove(r); im.changed(a); }
                    continue;
                }
                InvestmentHistory.Cause cause = r.takeProfit ? InvestmentHistory.Cause.TAKE_PROFIT : InvestmentHistory.Cause.LIMIT;
                if (placeLegs(a, d, pos, buy ? 1 : -1, w.legVolume(), cause, null, true) == Result.SUCCESS)
                {
                    pos.pending.restingId = r.id;
                    pos.pending.cancelRest = moneyShort;
                    break;
                }
            }
        }
    }

    // ── Admin actions on index positions (SM-443 paths, SM-467) ──────────────

    /**
     * Whether an admin action on an index position fits the current state (all or nothing, like the item actions).
     * The action's item is the index's history key ({@link #key}). Supported: CLOSE_POSITION, CANCEL_ORDER (orderId -1
     * = the stop loss), LOCK_ITEM (locks the index position); the account-wide actions have no item and use the
     * normal path.
     */
    boolean adminFits(InvestmentAccount a, InvestmentAdminAction act)
    {
        IndexPosition p = a.indices.get(indexIdOf(act.item()));
        return switch (act.kind())
        {
            case CLOSE_POSITION -> p != null && p.units != 0 && defs.containsKey(indexIdOf(act.item()));
            case CANCEL_ORDER -> p != null && (act.orderId() < 0 ? p.stopLossSet : p.orders.stream().anyMatch(r -> r.id == act.orderId()));
            case LOCK_ITEM -> defs.containsKey(indexIdOf(act.item()));
            default -> false;
        };
    }

    /**
     * Applies an admin action on an index position (the caller writes the event and the audit row).
     *
     * @return {@code {state, event text, item label}} for the audit and the event list; null when nothing was done
     */
    @Nullable String[] applyAdmin(InvestmentAccount a, InvestmentAdminAction act, String adminName)
    {
        int id = indexIdOf(act.item());
        IndexDefinition d = defs.get(id);
        IndexPosition p = a.indices.get(id);
        if (d == null) return null;
        String label = "index " + d.name;
        switch (act.kind())
        {
            case CLOSE_POSITION -> {
                if (p == null || p.units == 0) return null;
                closeAtLastPrice(a, d, p, InvestmentHistory.Cause.ADMIN, adminName); // writes the ADMIN_CLOSE event
                return new String[]{"closed_at_last_price", null, label};
            }
            case CANCEL_ORDER -> {
                if (p == null) return null;
                if (act.orderId() < 0) p.stopLossSet = false;
                else if (!p.orders.removeIf(r -> r.id == act.orderId())) return null;
                else if (p.pending != null && p.pending.restingId == act.orderId()) p.pending.restingId = 0;
                im.changed(a);
                return new String[]{"cancelled_" + (act.orderId() < 0 ? "stop_loss" : "order_" + act.orderId()),
                        adminName + ": cancelled " + (act.orderId() < 0 ? "the stop loss" : "an order") + " of " + label, label};
            }
            case LOCK_ITEM -> {
                if (p == null) p = getOrCreate(a, d);
                p.locked = act.flag();
                im.changed(a);
                return new String[]{act.flag() ? "locked" : "unlocked", adminName + ": " + (act.flag() ? "locked " : "unlocked ") + label, label};
            }
            default -> { return null; }
        }
    }

    // ── Money (isolated pool of an index) ────────────────────────────────────

    /**
     * Moves money between the main balance and the isolated pool of an index. Only the free part of a pool can leave.
     *
     * @param toIsolated true = main balance to the pool, false = back
     * @param amount     raw money, &gt; 0
     */
    public Result transferIsolated(int accountNr, int indexId, boolean toIsolated, long amount)
    {
        if (amount <= 0) return Result.INVALID_AMOUNT;
        InvestmentAccount a = im.getAccount(accountNr);
        Result lock = im.checkLocks(accountNr, a);
        if (lock != Result.SUCCESS) return lock;
        IndexDefinition d = defs.get(indexId);
        if (d == null) return Result.NO_MARKET;
        if (a == null) return Result.NOT_ENOUGH_MONEY;
        IndexPosition p = a.indices.get(indexId);
        if (toIsolated)
        {
            if (!im.isEnabled()) return Result.DISABLED;
            if (p != null && p.locked) return Result.ITEM_LOCKED;
            if (p != null && !p.isolated && (p.units != 0 || p.pending != null)) return Result.SETTINGS_LOCKED;
            if (amount > im.crossPool(a).available()) return Result.NOT_ENOUGH_MONEY;
            p = getOrCreate(a, d);
            p.isolated = true;
            a.mainBalance -= amount;
            p.isolatedBalance += amount;
        }
        else
        {
            if (p == null || !p.isolated) return Result.NOT_ENOUGH_MONEY;
            if (p.locked) return Result.ITEM_LOCKED;
            if (p.liquidating) return Result.LIQUIDATING;
            if (amount > isolatedPool(d, p).available()) return Result.NOT_ENOUGH_MONEY;
            p.isolatedBalance -= amount;
            a.mainBalance += amount;
            if (p.isEmpty()) a.indices.remove(indexId);
        }
        im.changed(a);
        return Result.SUCCESS;
    }

    // ── Open interest (I9) ───────────────────────────────────────────────────

    /**
     * What the index positions and their pending opening orders hold of one side of a market (added to the market's
     * open-interest use, so the cap and the cascade depth cover them).
     *
     * @param longSide true = long side
     * @return raw item units, ≥ 0
     */
    long openInterestUsed(ItemID item, boolean longSide)
    {
        int sign = longSide ? 1 : -1;
        long used = 0;
        for (InvestmentAccount a : im.allAccounts())
            for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
            {
                IndexDefinition d = defs.get(e.getKey());
                int leg = d == null ? -1 : d.legOf(item);
                if (leg < 0) continue;
                IndexPosition p = e.getValue();
                if (Long.signum(p.legSize[leg]) == sign) used += Math.abs(p.legSize[leg]);
                IndexPosition.PendingOrder pend = p.pending;
                for (IndexPosition.Resting r : p.orders) // SM-463: queued entries count like item entries
                    if (!r.takeProfit && Long.signum(r.units) * Long.signum(d.legs().get(leg).quantity()) == sign)
                        used += Math.abs(r.units) * Math.abs(d.legs().get(leg).quantity());
                if (pend != null && !pend.settled && pend.legOrders[leg] != null)
                {
                    Order o = pend.legOrders[leg];
                    boolean opening = p.legSize[leg] == 0 || Long.signum(p.legSize[leg]) == Long.signum(o.getTargetVolume());
                    if (opening && Long.signum(o.getTargetVolume()) == sign) used += Math.abs(o.getRemainingVolume());
                }
            }
        return used;
    }

    /**
     * SM-470: what an index holds, for the admin screens (delete warnings, open interest row).
     *
     * @param indexId    the index
     * @param positions  accounts with an open position (or a pending opening order) in it
     * @param orders     queued limit entries and take profits of all accounts
     * @param longUnits  raw index units held long
     * @param shortUnits raw index units held short (positive number)
     */
    public record Stats(int indexId, int positions, int orders, long longUnits, long shortUnits)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Stats> STREAM_CODEC = StreamCodec.of(
                (buf, s) -> { buf.writeVarInt(s.indexId); buf.writeVarInt(s.positions); buf.writeVarInt(s.orders); buf.writeLong(s.longUnits); buf.writeLong(s.shortUnits); },
                buf -> new Stats(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readLong(), buf.readLong()));
    }

    /**
     * @param d the index
     * @return its position and order counts and open interest over all investment accounts
     */
    public Stats stats(IndexDefinition d)
    {
        int positions = 0, orders = 0;
        long lng = 0, sht = 0;
        for (InvestmentAccount a : im.allAccounts())
        {
            IndexPosition p = a.indices.get(d.id);
            if (p == null) continue;
            if (p.units != 0 || p.hasPending()) positions++;
            orders += p.orders.size();
            if (p.units > 0) lng += p.units;
            else sht -= p.units;
        }
        return new Stats(d.id, positions, orders, lng, sht);
    }

    /** SM-528: @return true when an index position of the account holds the market in one of its legs */
    boolean holdsLeg(InvestmentAccount a, ItemID market)
    {
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexDefinition d = defs.get(e.getKey());
            if (d == null) continue;
            long[] size = e.getValue().legSize;
            for (int i = 0; i < size.length; i++)
                if (size[i] != 0 && d.legs().get(i).item().equals(market)) return true;
        }
        return false;
    }

    /** Adds the open index positions' legs to a per-market open-interest map ({@code {long, short}}). */
    void addOpenInterest(Map<ItemID, long[]> oi)
    {
        for (InvestmentAccount a : im.allAccounts())
            for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
            {
                IndexDefinition d = defs.get(e.getKey());
                if (d == null) continue;
                IndexPosition p = e.getValue();
                for (int i = 0; i < p.legSize.length; i++)
                {
                    if (p.legSize[i] == 0) continue;
                    long[] v = oi.computeIfAbsent(d.legs().get(i).item(), k -> new long[2]);
                    if (p.legSize[i] > 0) v[0] += p.legSize[i];
                    else v[1] -= p.legSize[i];
                }
            }
    }

    // ── Market removal, ItemID merge (I13, I15) ──────────────────────────────

    /**
     * A market is being removed (call while it still exists): every index that has the item as a leg is retired, its
     * positions closed at the last prices (I13). The warning list is {@link #containing}.
     *
     * @return the retired indices' names
     */
    List<String> onMarketRemoved(ItemID item, String reason)
    {
        List<String> names = new ArrayList<>();
        for (IndexDefinition d : containing(item))
        {
            names.add(d.name);
            retire(d.id, reason);
        }
        return names;
    }

    /**
     * BankSystem merged ItemIDs (alias → canonical); call before the alias markets are deleted (I15). Legs follow the
     * merge: two legs that merge into one item add their quantities; a sum of 0 removes the leg (the opposite leg
     * positions net each other and the result is realized); an index left without a positive leg, or whose canonical
     * item has no market, is retired.
     */
    void onItemIDsMerged(Map<ItemID, ItemID> aliasToCanonical)
    {
        for (IndexDefinition d : new ArrayList<>(defs.values()))
        {
            boolean touched = false;
            for (IndexDefinition.Leg l : d.legs())
                if (aliasToCanonical.containsKey(l.item()) && !aliasToCanonical.get(l.item()).equals(l.item())) touched = true;
            if (!touched) continue;
            // new leg list: merged legs add their quantities
            LinkedHashMap<ItemID, Integer> qty = new LinkedHashMap<>();
            for (IndexDefinition.Leg l : d.legs())
                qty.merge(aliasToCanonical.getOrDefault(l.item(), l.item()), l.quantity(), Integer::sum);
            qty.values().removeIf(v -> v == 0);
            boolean positive = qty.values().stream().anyMatch(v -> v > 0);
            boolean markets = qty.keySet().stream().allMatch(i -> im.market(i) != null);
            if (!positive || !markets)
            {
                retire(d.id, "item merged");
                continue;
            }
            List<IndexDefinition.Leg> newLegs = new ArrayList<>();
            for (Map.Entry<ItemID, Integer> e : qty.entrySet()) newLegs.add(new IndexDefinition.Leg(e.getKey(), e.getValue()));
            for (InvestmentAccount a : im.allAccounts())
            {
                IndexPosition p = a.indices.get(d.id);
                if (p == null) continue;
                cancelPending(d, p);
                p.orders.clear(); // SM-463: queued orders were priced on the old legs
                p.liquidating = false;
                mergeLegs(a, d, p, newLegs, aliasToCanonical);
                im.changed(a);
            }
            for (InvestmentAccount acc : im.allAccounts()) // SM-467: the netting is in the event list
                if (acc.indices.containsKey(d.id))
                    im.addAdminEvent(acc.accountNr, "Index " + d.name + ": the legs follow the item merge");
            d.legs = List.copyOf(newLegs);
            im.markDirty();
            backend.LOGGER.info("[Index] " + d.name + ": legs follow the ItemID merge");
        }
    }

    /**
     * Rebuilds the leg arrays of a position for the merged leg list. Legs that merge into one item are applied to each
     * other like fills, so opposite legs net: the netted part is realized. An item whose quantity sums to 0 leaves the
     * list; its (netted) result is still booked on its market.
     */
    private void mergeLegs(InvestmentAccount a, IndexDefinition old, IndexPosition p, List<IndexDefinition.Leg> newLegs,
                           Map<ItemID, ItemID> aliasToCanonical)
    {
        LinkedHashMap<ItemID, long[]> acc = new LinkedHashMap<>(); // canonical item -> {size, entry, realized}
        for (int i = 0; i < old.legs().size(); i++)
        {
            ItemID canonical = aliasToCanonical.getOrDefault(old.legs().get(i).item(), old.legs().get(i).item());
            long[] v = acc.computeIfAbsent(canonical, k -> new long[3]);
            InvestmentMath.Fill f = InvestmentMath.applyFill(v[0], v[1], p.legSize[i], p.legEntry[i]);
            v[0] = f.size();
            v[1] = f.entryValue();
            v[2] += f.realized();
        }
        int n = newLegs.size();
        long[] size = new long[n], entry = new long[n];
        for (int j = 0; j < n; j++)
        {
            long[] v = acc.get(newLegs.get(j).item());
            size[j] = v[0];
            entry[j] = v[1];
        }
        // book on a probe definition that lists every canonical item, also the ones that left the leg list
        List<IndexDefinition.Leg> all = new ArrayList<>();
        long[] realized = new long[acc.size()];
        int k = 0;
        for (Map.Entry<ItemID, long[]> e : acc.entrySet())
        {
            all.add(new IndexDefinition.Leg(e.getKey(), 1));
            realized[k++] = e.getValue()[2];
        }
        p.legSize = size;
        p.legEntry = entry;
        book(a, new IndexDefinition(old.id, old.name, old.icon, old.leverages, all, old.createdMs), p, realized);
    }

    // ── Snapshot ─────────────────────────────────────────────────────────────

    /**
     * One index position as the client sees it.
     *
     * @param indexId        the index number
     * @param isolated       isolated (true) or cross margin
     * @param leverage       the position's leverage
     * @param isolatedBalance isolated pool balance
     * @param units          signed raw index units
     * @param entryPrice     entry index price (raw, may be negative)
     * @param price          current index price
     * @param unrealized     unrealized profit
     * @param requiredMargin required margin on the gross entry value
     * @param available      free money of the pool
     * @param lossFraction   loss of the pool as a fraction
     * @param liquidationPrice liquidation index price
     * @param realizedProfit profit realized on the index so far
     * @param liquidating    the engine is closing the position
     * @param orderPending   a market order is under way
     * @param locked         admin lock
     * @param stopLossSet    a stop loss is set
     * @param stopLoss       the stop loss trigger (index price)
     * @param legSize        signed raw size per leg, in leg order
     * @param legEntry       entry value per leg, in leg order
     * @param orders         SM-463: queued limit entries and take profits ({@code volume} = signed raw index units)
     */
    public record Position(int indexId, boolean isolated, int leverage, long isolatedBalance, long units, long entryPrice,
                           long price, long unrealized, long requiredMargin, long available, double lossFraction,
                           long liquidationPrice, long realizedProfit, boolean liquidating, boolean orderPending,
                           boolean locked, boolean stopLossSet, long stopLoss, List<Long> legSize, List<Long> legEntry,
                           List<InvestmentSnapshot.Resting> orders)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Position> STREAM_CODEC = StreamCodec.of(
                (buf, p) -> {
                    buf.writeVarInt(p.indexId);
                    buf.writeBoolean(p.isolated);
                    buf.writeVarInt(p.leverage);
                    buf.writeLong(p.isolatedBalance);
                    buf.writeLong(p.units);
                    buf.writeLong(p.entryPrice);
                    buf.writeLong(p.price);
                    buf.writeLong(p.unrealized);
                    buf.writeLong(p.requiredMargin);
                    buf.writeLong(p.available);
                    buf.writeDouble(p.lossFraction);
                    buf.writeLong(p.liquidationPrice);
                    buf.writeLong(p.realizedProfit);
                    buf.writeBoolean(p.liquidating);
                    buf.writeBoolean(p.orderPending);
                    buf.writeBoolean(p.locked);
                    buf.writeBoolean(p.stopLossSet);
                    buf.writeLong(p.stopLoss);
                    buf.writeVarInt(p.legSize.size());
                    for (int i = 0; i < p.legSize.size(); i++)
                    {
                        buf.writeLong(p.legSize.get(i));
                        buf.writeLong(p.legEntry.get(i));
                    }
                    buf.writeVarInt(p.orders.size());
                    for (InvestmentSnapshot.Resting r : p.orders) InvestmentSnapshot.Resting.STREAM_CODEC.encode(buf, r);
                },
                buf -> {
                    int indexId = buf.readVarInt();
                    boolean isolated = buf.readBoolean();
                    int leverage = buf.readVarInt();
                    long iso = buf.readLong(), units = buf.readLong(), entry = buf.readLong(), price = buf.readLong(),
                            unrealized = buf.readLong(), required = buf.readLong(), available = buf.readLong();
                    double loss = buf.readDouble();
                    long liq = buf.readLong(), realized = buf.readLong();
                    boolean liquidating = buf.readBoolean(), pending = buf.readBoolean(), locked = buf.readBoolean(),
                            stopSet = buf.readBoolean();
                    long stop = buf.readLong();
                    int n = buf.readVarInt();
                    List<Long> sizes = new ArrayList<>(n), entries = new ArrayList<>(n);
                    for (int i = 0; i < n; i++)
                    {
                        sizes.add(buf.readLong());
                        entries.add(buf.readLong());
                    }
                    int on = buf.readVarInt();
                    List<InvestmentSnapshot.Resting> orders = new ArrayList<>(on);
                    for (int i = 0; i < on; i++) orders.add(InvestmentSnapshot.Resting.STREAM_CODEC.decode(buf));
                    return new Position(indexId, isolated, leverage, iso, units, entry, price, unrealized, required, available,
                            loss, liq, realized, liquidating, pending, locked, stopSet, stop, sizes, entries, orders);
                });
    }

    /** @return the account's index positions valued at the last prices, for the snapshot */
    List<Position> snapshot(InvestmentAccount a)
    {
        List<Position> list = new ArrayList<>();
        for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
        {
            IndexDefinition d = defs.get(e.getKey());
            IndexPosition p = e.getValue();
            if (d == null) continue;
            InvestmentManager.Pool pool = poolOf(a, d, p);
            Long price = price(d);
            long unrealized = unrealized(d, p);
            list.add(new Position(d.id, p.isolated, p.leverage, p.isolatedBalance, p.units, entryPrice(d, p),
                    price == null ? 0 : price, unrealized, required(p), pool.available(), pool.loss(),
                    liquidationPrice(a, d, p), p.realizedProfit, p.liquidating, p.pending != null, p.locked, p.stopLossSet,
                    p.stopLoss, Arrays.stream(p.legSize).boxed().toList(), Arrays.stream(p.legEntry).boxed().toList(),
                    p.orders.stream().map(r -> new InvestmentSnapshot.Resting(r.id, r.takeProfit, r.price, r.units)).toList()));
        }
        return list;
    }

    // ── Persistence (inside the investment file) ─────────────────────────────

    /** Writes the definitions into the investment file's tag. */
    void save(CompoundTag tag)
    {
        ListTag list = new ListTag();
        for (IndexDefinition d : defs.values()) list.add(d.save());
        tag.put("indexDefs", list);
        tag.putInt("lastIndexId", lastId);
    }

    /** Reads the definitions; a file without them means no indices. */
    void load(CompoundTag tag)
    {
        defs.clear();
        ListTag list = NbtCompat.getList(tag, "indexDefs", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++)
        {
            IndexDefinition d = IndexDefinition.load(NbtCompat.getCompound(list, i));
            defs.put(d.id, d);
            lastId = Math.max(lastId, d.id);
        }
        lastId = Math.max(lastId, NbtCompat.getInt(tag, "lastIndexId"));
    }
}
