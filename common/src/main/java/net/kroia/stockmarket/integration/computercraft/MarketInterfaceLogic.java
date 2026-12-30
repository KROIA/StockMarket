package net.kroia.stockmarket.integration.computercraft;

import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.bankmanager.BankManager;
import net.kroia.banksystem.banking.clientdata.BankAccountData;
import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.LuaAccounts;
import net.kroia.banksystem.integration.computercraft.LuaFailure;
import net.kroia.banksystem.integration.computercraft.LuaItems;
import net.kroia.banksystem.integration.computercraft.LuaResult;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IAsyncMarket;
import net.kroia.stockmarket.api.marketmanager.IAsyncMarketManager;
import net.kroia.stockmarket.networking.request.ActiveOrdersRequest;
import net.kroia.stockmarket.networking.request.CancelOrderRequest;
import net.kroia.stockmarket.networking.request.CreateOrderRequest;
import net.kroia.stockmarket.networking.request.MarketPriceHistoryRequest;
import net.kroia.stockmarket.networking.request.MarketsRequest;
import net.kroia.stockmarket.networking.request.OrderbookVolumeRequest;
import net.kroia.stockmarket.util.PriceHistoryData;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * The Lua API of the Market Interface block as plain Java, so it runs (and is tested) without CC: Tweaked. Every method
 * is one Lua call: the owner and the StockMarket CC setting are checked per call, and the future completes with the Lua
 * return values ({@link LuaResult}: the value, or {@code nil, errorText}).
 * <p>
 * Orders are only ever placed through {@link CreateOrderRequest#placeOrder} (membership, permissions, frozen account,
 * limits, cooldown, fund lock). On a slave the call is forwarded to the master with the owner's UUID, which is the same
 * path a player's own order takes. Prices and amounts are real (decimal) numbers, items are the market's item names.
 */
public final class MarketInterfaceLogic {

    public static final String ERR_NO_MASTER = "no connection to the master server";

    /** The InterfaceSettings limit key for the largest order amount a script may place (0 or unset = no limit). */
    public static final String LIMIT_MAX_ORDER_SIZE = "max_order_size";

    private final MarketInterfaceHost host;

    public MarketInterfaceLogic(MarketInterfaceHost host) {
        this.host = host;
    }

    // ---------------------------------------------------------------- reads

    /** accounts() -> { {nr, name, type}, ... }: only the accounts the owner may trade on (member with WITHDRAW and DEPOSIT, or personal owner). */
    @SuppressWarnings("unchecked")
    public CompletableFuture<Object[]> accounts() {
        return run(() -> {
            UUID owner = host.owner();
            return LuaAccounts.list(owner, host.settings()::isExposed).thenCombine(bankManager().getBankAccountsDataAsync(owner), (rows, data) -> {
                Set<Integer> tradeable = new HashSet<>();
                for (BankAccountData account : data)
                    if (canTrade(account, owner))
                        tradeable.add(account.accountNumber);
                List<Object> kept = new ArrayList<>();
                for (Object row : ((Map<Integer, Object>) rows).values())
                    if (tradeable.contains((Integer) ((Map<String, Object>) row).get("nr")))
                        kept.add(row);
                return LuaResult.array(kept);
            });
        });
    }

    /**
     * list() -> { {id, item, label, price, open}, ... } for every market this server can see. {@code id} is the item's
     * ItemID number (usable as the item argument), {@code item} its name, {@code label} its display name. {@code open} is true when orders are
     * accepted: the market's trading state is OPEN (not under maintenance, inside its trading hours or forced open).
     */
    public CompletableFuture<Object[]> list() {
        return run(() -> scale().thenCompose(scale -> markets().getAvailableMarketIDsAsync().thenCompose(ids -> {
            // ponytail: one request per market on a slave (answers on the master are inline), a bulk request if that is ever too slow
            List<CompletableFuture<Map<String, Object>>> rows = new ArrayList<>();
            for (ItemID id : ids)
                if (ItemIDManager.isResolvableOnThisServer(id))
                    rows.add(row(id, scale));
            return CompletableFuture.allOf(rows.toArray(new CompletableFuture[0])).thenApply(v -> {
                List<Object> out = new ArrayList<>();
                for (CompletableFuture<Map<String, Object>> row : rows)
                    if (row.join() != null)
                        out.add(row.join());
                return LuaResult.array(out);
            });
        })));
    }

    private CompletableFuture<Map<String, Object>> row(ItemID id, int scale) {
        return markets().getMarketAsync(id).thenCompose(market -> {
            if (market == null)
                return CompletableFuture.completedFuture(null);
            return market.getCurrentMarketPriceAsync().thenCombine(market.getTradingStateAsync(), (price, state) -> {
                Map<String, Object> row = LuaItems.row(id);
                row.put("price", real(price, scale));
                row.put("open", state == MarketSettings.TradingState.OPEN);
                return row;
            });
        });
    }

    /** price(item) -> the current market price; the item is an ItemID number or a name */
    public CompletableFuture<Object[]> price(Object item) {
        return run(() -> {
            ItemID id = item(item);
            return market(id).thenCompose(market -> {
                if (market == null)
                    return CompletableFuture.<Double>failedFuture(new LuaFailure(noMarket(String.valueOf(item))));
                return market.getCurrentMarketPriceAsync().thenCombine(scale(), MarketInterfaceLogic::real);
            });
        });
    }

    /**
     * bookVolume(item, price [, endPrice]) -> the order book volume at one price, or summed over [price, endPrice] with both
     * ends included (given in either order). Always positive: the absolute volumes of the bid side (below the market price)
     * and the ask side (from the market price up) are added, read from the same book the order book screen shows (resting
     * orders plus virtual depth, {@link OrderbookVolumeRequest}). Prices are rounded to the raw price unit of the market.
     * ponytail: a level exactly at the market price counts as ask side, and a range spanning many raw units is sampled
     * by the book the way the screen does; split the call if exact sums are needed.
     */
    public CompletableFuture<Object[]> bookVolume(Object item, double price, @Nullable Double endPrice) {
        return run(() -> {
            ItemID id = item(item);
            double end = endPrice == null ? price : endPrice;
            if (!(price >= 0) || !(end >= 0) || Double.isInfinite(price) || Double.isInfinite(end))
                throw new LuaFailure("invalid price");
            return market(id).thenCompose(market -> {
                if (market == null)
                    return CompletableFuture.<Double>failedFuture(new LuaFailure(noMarket(String.valueOf(item))));
                return market.getCurrentMarketPriceAsync().thenCombine(scale(), (current, scale) -> {
                    long lo = BankManager.convertToRawAmountStatic(Math.min(price, end), scale);
                    long hi = BankManager.convertToRawAmountStatic(Math.max(price, end), scale);
                    return new CompletableFuture[]{
                            sideVolume(id, lo, Math.min(hi, current - 1), scale),
                            sideVolume(id, Math.max(lo, current), hi, scale)};
                }).thenCompose(parts -> {
                    @SuppressWarnings("unchecked")
                    CompletableFuture<Double> bids = parts[0], asks = parts[1];
                    return bids.thenCombine(asks, Double::sum);
                });
            });
        });
    }

    /** The absolute book volume over the raw prices [from, to] (0 when empty), as one single-chunk volume request. */
    private CompletableFuture<Double> sideVolume(ItemID id, long from, long to, int scale) {
        if (from > to)
            return CompletableFuture.completedFuture(0.0);
        // the request's end is exclusive, so ask up to to + 1
        return send(StockMarketModBackend.getServerInstances().NETWORKING.ORDERBOOK_VOLUME_REQUEST,
                new OrderbookVolumeRequest.InputData(id, real(from, scale), real(to + 1, scale), 1))
                .thenApply(out -> out.volumes().length == 0 ? 0.0 : Math.abs((double) out.volumes()[0]));
    }

    /**
     * volume(item, startTime, endTime) -> volume, fromTime, toTime: the traded volume over whole candles of the market's base
     * candle interval (the CANDLE_TIME setting). Times are epoch milliseconds (given in either order); the range is widened
     * to the candle containing the start and the candle containing the end, so both ends are included. fromTime and toTime
     * are the range actually used: from is the start of the first candle, to the end (exclusive) of the last one.
     * ponytail: the interval is read from this server's setting; a range longer than the server's per-response candle cap is refused.
     */
    public CompletableFuture<Object[]> volume(Object item, double startTime, double endTime) {
        return run(() -> {
            ItemID id = item(item);
            if (!(startTime >= 0) || !(endTime >= 0) || Double.isInfinite(startTime) || Double.isInfinite(endTime))
                throw new LuaFailure("invalid time");
            long candleMs = Math.max(1L, StockMarketModBackend.getServerInstances().SERVER_SETTINGS.MARKET.CANDLE_TIME.get());
            long from = PriceHistoryData.floorTime((long) Math.min(startTime, endTime), candleMs);
            long to = PriceHistoryData.floorTime((long) Math.max(startTime, endTime), candleMs) + candleMs;
            return market(id).thenCompose(market -> {
                if (market == null)
                    return CompletableFuture.<PriceHistoryData>failedFuture(new LuaFailure(noMarket(String.valueOf(item))));
                return send(StockMarketModBackend.getServerInstances().NETWORKING.MARKET_PRICE_HISTORY_REQUEST,
                        new MarketPriceHistoryRequest.InputData(id, candleMs, from, to, 0, false));
            }).thenApply(data -> {
                if (data.isTruncated())
                    throw new LuaFailure("time range too long");
                double sum = 0;
                for (PriceHistoryData.Candle candle : data.getCandles())
                    if (candle.openTimestamp >= from && candle.openTimestamp < to)
                        sum += candle.tradedVolume;
                return new double[]{sum, from, to};
            });
        }).thenApply(r -> r.length == 1 && r[0] instanceof double[] d ? new Object[]{d[0], d[1], d[2]} : r);
    }

    /** orders(account) -> { {id, item, type = "buy"|"sell", amount, filled, price}, ... }: the open limit orders of the account */
    public CompletableFuture<Object[]> orders(int account) {
        return run(() -> {
            host.settings().check(account, InterfaceRight.READ);
            return LuaAccounts.member(host.owner(), account).thenCompose(acc -> wrongItemMarkets()).thenCompose(wrong ->
                send(StockMarketModBackend.getServerInstances().NETWORKING.ACTIVE_ORDERS_REQUEST,
                        new ActiveOrdersRequest.InputData(null, account, null, 0, Long.MAX_VALUE))
                        .thenCombine(scale(), (out, scale) -> {
                            List<Object> rows = new ArrayList<>();
                            for (Order order : out.orders())
                                if (ItemIDManager.isResolvableOnThisServer(order.getItemID()))
                                    rows.add(orderRow(order, scale, wrong));
                            return LuaResult.array(rows);
                        }));
        });
    }

    private static Map<String, Object> orderRow(Order order, int scale, Map<ItemID, Component> wrong) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", (double) order.getOrderID());
        row.put("item", itemName(order.getItemID(), wrong));
        row.put("type", order.isBuyOrder() ? "buy" : "sell");
        row.put("amount", Math.abs(real(order.getTargetVolume(), scale)));
        row.put("filled", Math.abs(real(order.getFilledVolume(), scale)));
        row.put("price", real(order.getStartPrice(), scale));
        return row;
    }

    // ---------------------------------------------------------------- orders

    /** buy(account, item, amount): a market buy order; returns true once the master accepted it. */
    public CompletableFuture<Object[]> buy(int account, Object item, double amount) {
        return run(() -> place(account, item, Order.Type.MARKET, amount, 0).thenApply(order -> true));
    }

    /** sell(account, item, amount): a market sell order; returns true once the master accepted it. */
    public CompletableFuture<Object[]> sell(int account, Object item, double amount) {
        return run(() -> place(account, item, Order.Type.MARKET, -amount, 0).thenApply(order -> true));
    }

    /** limit(account, item, amount, price): positive amount buys, negative sells; returns the order ID. */
    public CompletableFuture<Object[]> limit(int account, Object item, double amount, double price) {
        return run(() -> place(account, item, Order.Type.LIMIT, amount, price).thenApply(order -> (double) order.getOrderID()));
    }

    /** cancel(orderID): cancels one of the owner's open limit orders; true if it was cancelled. */
    public CompletableFuture<Object[]> cancel(long orderID) {
        return run(() -> send(StockMarketModBackend.getServerInstances().NETWORKING.ACTIVE_ORDERS_REQUEST,
                new ActiveOrdersRequest.InputData(null, -1, host.owner(), 0, Long.MAX_VALUE)).thenCompose(out -> {
            for (Order order : out.orders())
                if (order.getOrderID() == orderID) {
                    host.settings().check(order.getBankAccountNr(), InterfaceRight.TRADE);
                    return send(StockMarketModBackend.getServerInstances().NETWORKING.CANCEL_ORDER_REQUEST,
                            new CancelOrderRequest.InputData(order.getItemID(), order.getTime(), order.getType().ordinal(),
                                    order.getStartPrice(), order.getTargetVolume()));
                }
            return CompletableFuture.<Boolean>failedFuture(new LuaFailure("no open order " + (long) orderID));
        }));
    }

    /** Places one order for the owner through the one shared order path; completes with the placed order or a {@link LuaFailure}. */
    private CompletableFuture<Order> place(int account, Object item, Order.Type type, double volume, double price) {
        host.settings().check(account, InterfaceRight.TRADE);
        long maxSize = host.settings().limit(LIMIT_MAX_ORDER_SIZE, 0);
        if (maxSize > 0 && Math.abs(volume) > maxSize)
            throw new LuaFailure("order too large for this block (max " + maxSize + ")");
        ItemID id = item(item);
        CreateOrderRequest.InputData input = new CreateOrderRequest.InputData(id, account, type, volume, price);
        CreateOrderRequest request = StockMarketModBackend.getServerInstances().NETWORKING.CREATE_ORDER_REQUEST;
        CompletableFuture<CreateOrderRequest.OutputData> result;
        if (isSlave()) {
            result = request.sendRequestToMaster(host.owner(), input);
            if (result == null)
                return CompletableFuture.failedFuture(new LuaFailure(ERR_NO_MASTER));
        } else {
            result = request.placeOrder(input, host.owner(), "");
        }
        return result.thenApply(out -> {
            if (out == null)
                throw new LuaFailure(ERR_NO_MASTER);
            if (out.status != CreateOrderRequest.Status.CREATED || out.orderEcho == null)
                throw new LuaFailure(describe(out, String.valueOf(item), account));
            return out.orderEcho;
        });
    }

    /** The errorText for a refused order; account and permission failures read alike for non-members, so accounts cannot be probed. */
    public static String describe(CreateOrderRequest.OutputData out, String item, int account) {
        return switch (out.status) {
            case NO_SUCH_MARKET -> noMarket(item);
            case INVALID_VOLUME -> "invalid amount";
            case INVALID_PRICE -> "invalid price";
            case NO_BANK_ACCOUNT, NO_BANK_USER -> "no access to account " + account;
            case NO_PERMISSION_TO_DEPOSIT -> "no permission to deposit on account " + account;
            case NO_PERMISSION_TO_WITHDRAW -> "no permission to withdraw on account " + account;
            case NOT_ENOUGH_MONEY -> "not enough money";
            case NO_ITEM_BANK, NOT_ENOUGH_ITEM -> "not enough items";
            case MARKET_CLOSED -> "market closed";
            case ORDER_TOO_LARGE -> "order too large (max " + out.detail + ")";
            case TRADING_TOO_FAST -> "trading too fast, retry in " + out.detail + " ms";
            case ACCOUNT_FROZEN -> "account " + account + " is frozen";
            case CURRENCY_CHANGE_PENDING -> "trading paused until the server restarts (currency changed)"; // SM-430
            case ORDER_TOO_SMALL -> "order is worth less than 0.01"; // SM-554
            case NO_PLAYER_SENDER -> "refused by the master server";
            default -> "order refused (" + out.status.name().toLowerCase() + ")";
        };
    }

    // ---------------------------------------------------------------- plumbing

    /** SM-256: the wrong-item markets with the name of the item each was created for; a slave asks the master. */
    static CompletableFuture<Map<ItemID, Component>> wrongItemMarkets() {
        MarketsRequest request = StockMarketModBackend.getServerInstances().NETWORKING.MARKETS_REQUEST;
        CompletableFuture<MarketsRequest.OutputData> out = isSlave()
                ? request.sendRequestToMaster(0)
                : request.handleOnMasterServer(0, "", null);
        return out == null ? CompletableFuture.completedFuture(Map.of()) : out.thenApply(MarketsRequest.OutputData::wrongItem);
    }

    /** SM-256: the item's name for a script; a wrong-item market reads as its original item, marked closed. */
    static String itemName(ItemID id, Map<ItemID, Component> wrong) {
        Component original = wrong.get(id);
        return original == null ? LuaItems.name(id) : closedName(original);
    }

    /** With fallback: the server may not have the mod's language file. */
    private static String closedName(Component original) {
        return Component.translatableWithFallback("gui.stockmarket.market_closed_name", "%s (closed)", original).getString();
    }

    /** SM-256: the item's market; fails for a wrong-item market, whose data belongs to the original item. */
    private static CompletableFuture<IAsyncMarket> market(ItemID id) {
        return wrongItemMarkets().thenCompose(wrong -> {
            Component original = wrong.get(id);
            if (original != null)
                throw new LuaFailure(closedName(original));
            return markets().getMarketAsync(id);
        });
    }

    /** The StockMarket CC setting (read live) first, then BankSystem's refusal rules (its own setting, no owner). */
    private CompletableFuture<Object[]> run(Supplier<CompletableFuture<?>> body) {
        if (!isEnabled())
            return CompletableFuture.completedFuture(LuaResult.error(ComputerCraftSupport.ERR_DISABLED));
        return LuaResult.run(host.owner(), body);
    }

    /** The StockMarket admin setting Integrations.COMPUTERCRAFT_ENABLED. Read on every call, so no restart is needed. */
    public static boolean isEnabled() {
        StockMarketModBackend.ServerInstances s = StockMarketModBackend.getServerInstances();
        return s != null && s.SERVER_SETTINGS != null && s.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
    }

    private static boolean isSlave() {
        return StockMarketModBackend.getServerInstances().MARKET_MANAGER.isSlave();
    }

    private static IAsyncMarketManager markets() {
        return StockMarketModBackend.getServerInstances().MARKET_MANAGER.getAsync();
    }

    private static net.kroia.banksystem.api.bankmanager.IAsyncBankManager bankManager() {
        return StockMarketModBackend.getServerInstances().BANK_SYSTEM_API.getServerBankManager().getAsync();
    }

    private static CompletableFuture<Integer> scale() {
        return bankManager().getItemFractionScaleFactorAsync();
    }

    private static double real(long raw, int scale) {
        return BankManager.convertToRealAmountStatic(raw, scale);
    }

    /** Runs a request on the master directly, or forwards it there with the owner's UUID on a slave. */
    private <I, O> CompletableFuture<O> send(StockMarketGenericRequest<I, O> request, I input) {
        CompletableFuture<O> result = isSlave()
                ? request.sendRequestToMaster(host.owner(), input)
                : request.handleOnMasterServer(input, "", host.owner());
        if (result == null)
            return CompletableFuture.failedFuture(new LuaFailure(ERR_NO_MASTER));
        return result;
    }

    /** Member with WITHDRAW and DEPOSIT, or the personal owner: the same rule CreateOrderRequest enforces. */
    private static boolean canTrade(BankAccountData account, UUID owner) {
        if (account.personalBankOwnerData != null && owner.equals(account.personalBankOwnerData.userUUID()))
            return true;
        var user = account.users.get(owner);
        return user != null && BankPermission.hasPermission(user.permissions, BankPermission.WITHDRAW)
                && BankPermission.hasPermission(user.permissions, BankPermission.DEPOSIT);
    }

    /** The item argument (ItemID number or name) as an exact bank item; the currency is not a market item. */
    private static ItemID item(Object key) {
        ItemID id = LuaItems.exact(key);
        if (MoneyItem.isMoney(id))
            throw new LuaFailure(noMarket(LuaItems.MONEY));
        return id;
    }

    private static String noMarket(String item) {
        return "no market for " + item;
    }
}
