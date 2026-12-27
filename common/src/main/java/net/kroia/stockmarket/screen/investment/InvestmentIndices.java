package net.kroia.stockmarket.screen.investment;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.screen.index.IndexIcons;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * SM-466: the client side of the indices for the investment screens. Keeps the index list (definitions, state, price)
 * loaded with {@code IndexListRequest}, and adapts an index position to the item position the panels already show:
 * the panels see an {@link InvestmentSnapshot.Item} keyed by {@link IndexTrading#key} (the key is not a valid item,
 * so names and icons come from here, never from {@code ItemID.getStack()}).
 * <p>
 * Only static helpers; the class extends {@link StockMarketGuiElement} just to reach its backend instances.
 */
public abstract class InvestmentIndices extends StockMarketGuiElement
{
    /** The list is reloaded at most this often. */
    private static final long RELOAD_MS = 4000;

    private static List<IndexTrading.Info> infos = List.of();
    private static long loadedAt;
    /** Counts every change of the list, so screens can rebuild what shows names. */
    private static int version;
    /** SM-500: true once a list answer arrived (an empty {@link #list()} before that does not mean "no indices"). */
    private static boolean loaded;

    private InvestmentIndices() {}

    // ── the list ─────────────────────────────────────────────────────────────

    /** @return the indices as the server last reported them */
    static List<IndexTrading.Info> list() { return infos; }

    /** SM-500: @return true once the server answered the list request at least once */
    public static boolean loaded() { return loaded; }

    /** @return a counter that grows with every change of the list */
    public static int version() { return version; }

    /** Reloads the list when the last load is older than {@link #RELOAD_MS}. */
    public static void refreshIfStale()
    {
        if (System.currentTimeMillis() - loadedAt < RELOAD_MS) return;
        refresh();
    }

    /** Reloads the list now. */
    static void refresh()
    {
        loadedAt = System.currentTimeMillis();
        BACKEND_INSTANCES.NETWORKING.INDEX_LIST_REQUEST.sendRequestToServer(ItemID.INVALID_ID)
                .thenAccept(list -> Minecraft.getInstance().execute(() -> {
                    if (list == null) return;
                    loaded = true;
                    if (list.equals(infos)) return;
                    infos = List.copyOf(list);
                    version++;
                }));
    }

    /** @return the index with this number, or null */
    static @Nullable IndexTrading.Info info(int indexId)
    {
        for (IndexTrading.Info i : infos)
            if (i.def().id == indexId) return i;
        return null;
    }

    /** @return the index of a position / history key, or null when it is not an index key or unknown */
    public static @Nullable IndexTrading.Info infoOf(@Nullable ItemID key)
    {
        return key != null && IndexTrading.isIndexKey(key) ? info(IndexTrading.indexIdOf(key)) : null;
    }

    /** @return true if the id is an index key (history rows, positions) and not an item */
    static boolean isIndex(@Nullable ItemID id)
    {
        return id != null && IndexTrading.isIndexKey(id);
    }

    // ── names and icons ──────────────────────────────────────────────────────

    /** @return the display name of an item or an index key */
    public static String name(ItemID id)
    {
        if (!isIndex(id)) return ClientMarketManager.marketStack(id).getHoverName().getString();
        IndexTrading.Info i = infoOf(id);
        return i != null ? i.def().name : InvestmentUi.tr("index.unknown", IndexTrading.indexIdOf(id));
    }

    /** @return the icon stack of an item or an index key (see {@link #iconStack}) */
    public static ItemStack stack(ItemID id)
    {
        if (!isIndex(id)) return ClientMarketManager.marketStack(id);
        IndexTrading.Info i = infoOf(id);
        return i != null ? iconStack(i.def()) : ItemStack.EMPTY;
    }

    /**
     * The one place that decides how an index looks as an item icon: the layered icon or game item of the index
     * (SM-465, {@link IndexIcons}), with the index name and legs as tooltip.
     *
     * @param def the index
     * @return the stack to draw in an {@code ItemView}
     */
    public static ItemStack iconStack(IndexDefinition def)
    {
        return IndexIcons.namedStackFor(def);
    }

    /** @return true if a leg of the index has a negative quantity (its price can be negative, I3) */
    static boolean hasShortLeg(@Nullable ItemID key)
    {
        IndexTrading.Info i = infoOf(key);
        if (i == null) return false;
        for (IndexDefinition.Leg l : i.def().legs()) if (l.quantity() < 0) return true;
        return false;
    }

    /** @return one signed leg line, e.g. {@code -2 × Copper Ingot} */
    static String legLine(IndexDefinition.Leg leg)
    {
        return (leg.quantity() > 0 ? "+" : "−") + Math.abs(leg.quantity()) + " × " + ClientMarketManager.marketStack(leg.item()).getHoverName().getString();
    }

    /** @return the tooltip of an index in the list: its name and one line per leg */
    static String legsTooltip(IndexDefinition def)
    {
        StringBuilder sb = new StringBuilder(def.name);
        for (IndexDefinition.Leg l : def.legs()) sb.append('\n').append(legLine(l));
        return sb.toString();
    }

    /**
     * Tooltip of an index position (portfolio row): the legs with their amount, entry and current price.
     *
     * @param key the index key of the position
     * @param s   the snapshot holding the position, or null
     * @return the text, or null when the index or the position is unknown
     */
    static @Nullable String positionTooltip(ItemID key, @Nullable InvestmentSnapshot s)
    {
        IndexTrading.Info info = infoOf(key);
        if (info == null || s == null) return null;
        IndexTrading.Position p = null;
        for (IndexTrading.Position q : s.indexPositions())
            if (q.indexId() == info.def().id) p = q;
        if (p == null) return null;
        long scale = InvestmentTradeView.scale();
        StringBuilder sb = new StringBuilder(info.def().name).append(" · ")
                .append(InvestmentUi.amount(Math.abs(p.units()))).append(' ')
                .append(InvestmentUi.tr("index.units_" + (p.units() >= 0 ? "long" : "short")));
        for (int k = 0; k < info.def().legs().size() && k < p.legSize().size(); k++)
        {
            IndexDefinition.Leg leg = info.def().legs().get(k);
            long size = p.legSize().get(k), entry = p.legEntry().get(k);
            long entryPrice = size == 0 ? 0 : InvestmentMath.mulDiv(entry, scale, Math.abs(size));
            net.kroia.stockmarket.stockmarket.market.ClientMarket m = BACKEND_INSTANCES.MARKET_MANAGER.getMarket(leg.item());
            String now = m == null ? "--" : InvestmentUi.money(m.getCurrentMarketPrice());
            sb.append('\n').append(size > 0 ? "+" : size < 0 ? "−" : "").append(InvestmentUi.amount(Math.abs(size))).append(' ')
                    .append(ClientMarketManager.marketStack(leg.item()).getHoverName().getString())
                    .append(" · ").append(InvestmentUi.tr("index.leg_entry", InvestmentUi.money(entryPrice), now));
        }
        sb.append('\n').append(InvestmentUi.tr("index.entry_now", InvestmentUi.money(p.entryPrice()), InvestmentUi.money(p.price())));
        if (hasShortLeg(key)) sb.append(" · ").append(InvestmentUi.tr("index.margin_gross", InvestmentUi.money(p.requiredMargin() == 0 ? 0 : p.requiredMargin() * p.leverage())));
        return sb.toString();
    }

    /**
     * Gross value of an index position at the current leg prices: {@code Σ |leg size| × leg price} (a short leg counts
     * with its value, like item shorts in the pie). Falls back to the entry value of a leg whose market is unknown.
     *
     * @param s   the snapshot
     * @param key the index key
     * @return raw money, 0 when the position is unknown
     */
    static long grossValue(InvestmentSnapshot s, ItemID key)
    {
        IndexTrading.Info info = infoOf(key);
        if (info == null) return 0;
        for (IndexTrading.Position p : s.indexPositions())
        {
            if (p.indexId() != info.def().id) continue;
            long sum = 0;
            for (int k = 0; k < info.def().legs().size() && k < p.legSize().size(); k++)
            {
                net.kroia.stockmarket.stockmarket.market.ClientMarket m = BACKEND_INSTANCES.MARKET_MANAGER.getMarket(info.def().legs().get(k).item());
                sum += m == null || m.getCurrentMarketPrice() <= 0 ? Math.abs(p.legEntry().get(k))
                        : InvestmentMath.marketValue(p.legSize().get(k), m.getCurrentMarketPrice(), InvestmentTradeView.scale());
            }
            return sum;
        }
        return 0;
    }

    // ── positions as items ───────────────────────────────────────────────────

    /**
     * Adapts an index position to an item position for the panels: keyed by the index key, size = units, entry value
     * = {@code |units| × entry price} (signed, so the panels' entry price works with negative prices).
     *
     * @param p the index position of the snapshot
     * @return the same position as an {@link InvestmentSnapshot.Item}
     */
    static InvestmentSnapshot.Item asItem(IndexTrading.Position p)
    {
        long entryValue = InvestmentMath.mulDiv(Math.abs(p.units()), p.entryPrice(), InvestmentTradeView.scale());
        return new InvestmentSnapshot.Item(IndexTrading.key(p.indexId()), p.isolated(), p.leverage(), p.isolatedBalance(),
                p.units(), entryValue, p.price(), p.unrealized(), p.requiredMargin(), p.available(), p.lossFraction(),
                p.liquidationPrice(), p.realizedProfit(), p.liquidating(), p.orderPending(), p.locked(),
                p.stopLossSet() ? p.stopLoss() : 0, p.orders());
    }

    /**
     * Applies one fill to an index position like {@code InvestmentMath.applyFill}, but with signed values: the entry
     * value of an index with a negative price is negative, so the fill's value keeps its sign.
     *
     * @param size       current signed units
     * @param entryValue current entry value ({@code |units| × entry price}, signed)
     * @param fillVolume signed filled units
     * @param fillValue  value of the fill ({@code |units| × price}, signed)
     */
    static InvestmentMath.Fill applyIndexFill(long size, long entryValue, long fillVolume, long fillValue)
    {
        if (fillVolume == 0) return new InvestmentMath.Fill(size, entryValue, 0);
        if (size == 0 || Long.signum(size) == Long.signum(fillVolume))
            return new InvestmentMath.Fill(size + fillVolume, entryValue + fillValue, 0);
        long absSize = Math.abs(size), absFill = Math.abs(fillVolume);
        long closed = Math.min(absSize, absFill);
        long entryPart = closed == absSize ? entryValue : InvestmentMath.mulDiv(entryValue, closed, absSize);
        long valuePart = closed == absFill ? fillValue : InvestmentMath.mulDiv(fillValue, closed, absFill);
        long realized = size > 0 ? valuePart - entryPart : entryPart - valuePart;
        long newSize = size + Long.signum(fillVolume) * closed;
        return new InvestmentMath.Fill(newSize, newSize == 0 ? 0 : entryValue - entryPart, realized);
    }

    /** @return the account's item positions followed by its index positions (as items) */
    static List<InvestmentSnapshot.Item> allItems(InvestmentSnapshot s)
    {
        if (s.indexPositions().isEmpty()) return s.items();
        List<InvestmentSnapshot.Item> out = new ArrayList<>(s.items());
        for (IndexTrading.Position p : s.indexPositions()) out.add(asItem(p));
        return out;
    }
}
