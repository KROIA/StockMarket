package net.kroia.stockmarket.integration.computercraft;

import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.LuaFailure;
import net.kroia.banksystem.integration.computercraft.LuaItems;
import net.kroia.banksystem.integration.computercraft.LuaResult;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * SM-447: the Lua API of the StockMarket display block (view control only) as plain Java, so it runs and is tested
 * without CC: Tweaked. Same rules as {@link MarketInterfaceLogic}: the StockMarket CC setting is checked per
 * call (any script may control any display, there is no owner), the future completes with the Lua values ({@link LuaResult}: value, or {@code nil, errorText}).
 * <p>
 * The calls offer what a player has at the display: the market ("I want" item), the pair item ("I have" / currency),
 * the chart view and the Y auto-scale. The chart view is in candles, like a player's zoom and drag: x counts candles
 * back from the newest one, y is the real price. Time-to-candle mapping for drawing is {@code CandlestickChart#asChartSpaceMapper}.
 */
public final class DisplayViewLogic {

    /** Smallest view width in candles (the chart's own zoom floor, CandlestickChart.MIN_ZOOM_CANDLES). */
    public static final double MIN_VISIBLE_CANDLES = 5.0;

    private final DisplayViewHost host;

    public DisplayViewLogic(DisplayViewHost host) {
        this.host = host;
    }

    /**
     * getMarket() -> {item, id, pairItem, pairId, autoScale}; item and id are nil while the display shows nothing.
     * SM-500: while it shows an index, item and id are nil and {@code index} is the index number instead.
     */
    public CompletableFuture<Object[]> getMarket() {
        return run(() -> MarketInterfaceLogic.wrongItemMarkets().thenApply(wrong -> {
            Map<String, Object> row = new LinkedHashMap<>();
            ItemID market = host.market(), pair = host.pair();
            if (market != null && IndexTrading.isIndexKey(market)) {
                row.put("index", IndexTrading.indexIdOf(market));
            } else if (market != null) {
                row.put("item", MarketInterfaceLogic.itemName(market, wrong)); // SM-256
                row.put("id", (int) market.getShort());
            }
            if (pair != null) {
                row.put("pairItem", MarketInterfaceLogic.itemName(pair, wrong));
                row.put("pairId", (int) pair.getShort());
            }
            row.put("autoScale", host.autoScale());
            return row;
        }));
    }

    /** setMarket(item): shows the market of the item ("I want"); the pair item stays. Drops the stored view. */
    public CompletableFuture<Object[]> setMarket(Object item) {
        return run(() -> withMarket(item, id -> host.applyMarket(id, host.pair())));
    }

    /**
     * SM-488: setPair(item, pairItem) sets the market ("I want" = item) and the pair item ("I have" = pairItem) in one call, an
     * item/item chart. Both need a market, and they must differ (the Configure Display window clears the pair when it
     * equals the market). Like setMarket this drops the stored view (host.applyMarket), once for both items.
     */
    public CompletableFuture<Object[]> setPair(Object item, Object pairItem) {
        return run(() -> {
            ItemID market = marketItem(item), pair = marketItem(pairItem);
            if (market.getShort() == pair.getShort())
                throw new LuaFailure("pair item must differ from the market item");
            return withMarkets(java.util.List.of(market, pair), () -> host.applyMarket(market, pair));
        });
    }

    /**
     * SM-500: setIndex(nameOrId) shows an investment index (its candles are built from its legs) instead of an item
     * market. The argument is the index number (Lua number) or its name (string, case-insensitive). There is no pair
     * mode for an index. Like setMarket this drops the stored view. Works on a slave (the list comes from the master).
     */
    public CompletableFuture<Object[]> setIndex(Object nameOrId) {
        return run(() -> {
            if (!(nameOrId instanceof Number) && !(nameOrId instanceof String))
                throw new LuaFailure("index number or name expected");
            var request = StockMarketModBackend.getServerInstances().NETWORKING.INDEX_LIST_REQUEST;
            return request.sendRequestToMaster(ItemID.INVALID_ID).thenApply(list -> {
                for (IndexTrading.Info info : list) {
                    boolean match = nameOrId instanceof Number n ? info.def().id == n.intValue() : info.def().name.equalsIgnoreCase((String) nameOrId);
                    if (match) {
                        host.applyMarket(IndexTrading.key(info.def().id), null);
                        return true;
                    }
                }
                throw new LuaFailure("no index " + nameOrId);
            });
        });
    }

    /** clearPair(): back to the item/money chart. */
    public CompletableFuture<Object[]> clearPair() {
        return run(() -> {
            ItemID market = host.market();
            if (market == null)
                throw new LuaFailure("no market set");
            host.applyMarket(market, null);
            return CompletableFuture.completedFuture(true);
        });
    }

    /** setAutoScale(on): the Y axis follows the visible candles (on) or stays where the view puts it. */
    public CompletableFuture<Object[]> setAutoScale(boolean on) {
        return run(() -> {
            host.applyAutoScale(on);
            return CompletableFuture.completedFuture(true);
        });
    }

    /**
     * setView(candles, back, minPrice, maxPrice [, timeframeMs]): shows {@code candles} candles ending {@code back} candles
     * before the newest, between the two real prices. The timeframe is optional (a candle delta in ms; one the chart does
     * not know falls back to its first). Without a stored view the timeframe stays the chart's own.
     */
    public CompletableFuture<Object[]> setView(double candles, double back, double minPrice, double maxPrice, @Nullable Long timeframeMs) {
        return run(() -> {
            ItemID market = host.market();
            CompoundTag tag = viewTag(host.view(), candles, back, minPrice, maxPrice, timeframeMs,
                    market != null && IndexTrading.isIndexKey(market));
            host.applyView(tag);
            return CompletableFuture.completedFuture(true);
        });
    }

    /** getView() -> {candles, back, minPrice, maxPrice, timeframeMs, autoScale}, or nothing while no view is stored (the chart fits itself). */
    public CompletableFuture<Object[]> getView() {
        return run(() -> {
            CompoundTag v = host.view();
            if (v == null)
                return CompletableFuture.completedFuture(null);
            Map<String, Object> row = new LinkedHashMap<>();
            double w = NbtCompat.getDouble(v, "viewW");
            row.put("candles", w);
            row.put("back", NbtCompat.getDouble(v, "viewX") - w);
            row.put("minPrice", NbtCompat.getDouble(v, "viewY"));
            row.put("maxPrice", NbtCompat.getDouble(v, "viewY") + NbtCompat.getDouble(v, "viewH"));
            if (v.contains("candleDeltaMs"))
                row.put("timeframeMs", NbtCompat.getLong(v, "candleDeltaMs"));
            row.put("autoScale", host.autoScale());
            return CompletableFuture.completedFuture(row);
        });
    }

    /**
     * The chart view tag for a script's view, in the format of CandlestickChart.serializeViewport. Keeps the timeframe and
     * auto-scale entries of {@code old}. Throws {@link LuaFailure} for a view the chart cannot show. Only an index
     * can have prices below zero ({@code negativePrices}).
     */
    public static CompoundTag viewTag(@Nullable CompoundTag old, double candles, double back, double minPrice, double maxPrice, @Nullable Long timeframeMs,
                                      boolean negativePrices) {
        if (!(candles >= MIN_VISIBLE_CANDLES) || Double.isInfinite(candles))
            throw new LuaFailure("candles must be at least " + (int) MIN_VISIBLE_CANDLES);
        if (!(back >= 0) || Double.isInfinite(back))
            throw new LuaFailure("back must be 0 or more");
        if (!(maxPrice > minPrice) || Double.isInfinite(minPrice) || Double.isInfinite(maxPrice) || (!negativePrices && minPrice < 0))
            throw new LuaFailure(negativePrices ? "price range must be minPrice < maxPrice" : "price range must be 0 <= minPrice < maxPrice");
        if (timeframeMs != null && timeframeMs <= 0)
            throw new LuaFailure("timeframe must be positive");
        CompoundTag tag = old == null ? new CompoundTag() : old.copy();
        tag.putDouble("viewX", candles + back); // left (older) edge, candle index back from the newest
        tag.putDouble("viewW", candles);
        tag.putDouble("viewY", minPrice);
        tag.putDouble("viewH", maxPrice - minPrice);
        tag.putDouble("zoom", candles);
        if (timeframeMs != null)
            tag.putLong("candleDeltaMs", timeframeMs);
        if (CandlestickChart.checkedViewport(tag) == null) // SM-539
            throw new LuaFailure("view out of range");
        return tag;
    }

    // ---------------------------------------------------------------- plumbing

    /** Resolves the item (exact, no money), checks the market exists on this server's view, then applies. */
    private CompletableFuture<Object> withMarket(Object item, java.util.function.Consumer<ItemID> apply) {
        ItemID id = marketItem(item);
        return withMarkets(java.util.List.of(id), () -> apply.accept(id));
    }

    /** SM-488: the item exact, money refused. */
    private static ItemID marketItem(Object item) {
        ItemID id = LuaItems.exact(item);
        if (MoneyItem.isMoney(id))
            throw new LuaFailure("no market for " + LuaItems.MONEY);
        return id;
    }

    /** SM-488: one market-ID fetch checks every item has a market, then applies once. */
    private CompletableFuture<Object> withMarkets(java.util.List<ItemID> items, Runnable apply) {
        return StockMarketModBackend.getServerInstances().MARKET_MANAGER.getAsync().getAvailableMarketIDsAsync().thenApply(ids -> {
            for (ItemID id : items)
                if (ids.stream().noneMatch(m -> m.getShort() == id.getShort()))
                    throw new LuaFailure("no market for " + LuaItems.name(id));
            apply.run();
            return true;
        });
    }

    /**
     * The StockMarket CC setting (read live), then the body. A {@link LuaFailure} anywhere becomes {@code nil, message},
     * any other exception {@code nil, "internal error"}. No owner check: any script may control any display.
     */
    private CompletableFuture<Object[]> run(Supplier<CompletableFuture<?>> body) {
        if (!MarketInterfaceLogic.isEnabled())
            return CompletableFuture.completedFuture(LuaResult.error(ComputerCraftSupport.ERR_DISABLED));
        CompletableFuture<?> future;
        try {
            future = body.get();
        } catch (LuaFailure e) {
            return CompletableFuture.completedFuture(LuaResult.error(e.getMessage()));
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(LuaResult.error("internal error"));
        }
        return future.handle((value, ex) -> {
            if (ex == null)
                return LuaResult.ok(value);
            Throwable cause = ex instanceof java.util.concurrent.CompletionException && ex.getCause() != null ? ex.getCause() : ex;
            return cause instanceof LuaFailure ? LuaResult.error(cause.getMessage()) : LuaResult.error("internal error");
        });
    }
}
