package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceHost;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceLogic;
import net.kroia.stockmarket.networking.request.CreateOrderRequest;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * SM-375: the Market Interface block, tested through its plain logic class (no CC: Tweaked needed): no owner, the
 * StockMarket CC setting, the account list filter, the error texts, and orders()/cancel() on a real order placed
 * through CreateOrderRequest. Run with {@code --only stockmarket/sm_market_interface}.
 */
public class MarketInterfaceLogicTestSuite extends TestSuite {

    private static StockMarketModBackend.ServerInstances backend;

    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        MarketInterfaceLogicTestSuite.backend = backend;
    }

    private final TestFixture fixture = new TestFixture("MarketInterface");
    private IServerMarket market;
    private ItemID itemID;
    private ItemID moneyID;
    private boolean settingBefore;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.MARKET_INTERFACE;
    }

    @Override
    public void registerTests() {
        addTest("no_owner_answers_nil", () -> guard(this::noOwner));
        addTest("setting_off_refuses", () -> guard(this::settingOff));
        addTest("accounts_lists_only_tradeable", () -> guard(this::accountsFilter));
        addTest("unknown_item_and_money_refused", () -> guard(this::unknownItem));
        addTest("error_texts_do_not_probe_accounts", this::errorTexts);
        addTest("list_open_follows_trading_state", () -> guard(this::listOpen));
        addTest("list_rows_and_item_by_number", () -> guard(this::rowsAndNumbers));
        addTest("orders_and_cancel", () -> guard(this::ordersAndCancel));
        addTest("book_volume_price_and_range", () -> guard(this::bookVolume));
        addTest("volume_rounds_to_candles", () -> guard(this::tradedVolume));
        addTest("new_block_exposes_nothing", () -> guard(this::exposesNothing));
        addTest("rights_gate_each_call", () -> guard(this::rightsGate));
        addTest("max_order_size_refuses_larger_order", () -> guard(this::maxOrderSize));
        addTest("settings_survive_save_load", this::settingsRoundTrip);
    }

    @Override
    public void setup() {
        if (backend == null)
            throw new RuntimeException("MarketInterfaceLogicTestSuite requires backend to be set");
        fixture.setBackend(backend);
        settingBefore = backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        moneyID = ItemID.getOrRegisterFromItemStackServerSide_direct(BankSystemItems.MONEY.get().getDefaultInstance());
        market = fixture.createMarket("main");
        itemID = market.getItemID();
        // The price is raw: convert the real price 100.0 the way CreateOrderRequest converts order prices.
        market.test_setCurrentMarketPrice(backend.BANK_SYSTEM_API.getServerBankManager().getSync().convertToRawAmount(100.0));
        // No virtual liquidity, so nothing can fill the resting test order.
        market.getOrderbook().setVirtualDisabled(true);
        market.getSettings().virtualOrderbookEnabled = false;
        market.getSettings().maintenance = false;
    }

    @Override
    public void teardown() {
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(settingBefore);
        if (market != null) {
            market.test_clearOrderbook();
            market.test_clearIncomingOrderBuffers();
        }
        market = null;
        fixture.cleanup();
    }

    private interface Body { TestResult run() throws Exception; }

    private TestResult guard(Body body) {
        try {
            return body.run();
        } catch (Exception e) {
            return fail("Exception: " + e);
        }
    }

    /** A host with the given owner and settings; the settings object stays editable by the test while the logic uses it. */
    public static MarketInterfaceHost hostOf(UUID owner, InterfaceSettings settings) {
        return new MarketInterfaceHost() {
            @Override public UUID owner() { return owner; }
            @Override public InterfaceSettings settings() { return settings; }
        };
    }

    /** A logic whose settings expose every account with the TRADE right, so tests of other behaviour need not set rights. */
    private MarketInterfaceLogic logicOf(UUID owner) {
        return new MarketInterfaceLogic(hostOf(owner, tradeAll));
    }

    /** Exposes every account the tests create (the numbers are not known before setup). */
    private final InterfaceSettings tradeAll = new InterfaceSettings();

    private void expose(InterfaceSettings settings, int account, InterfaceRight... rights) {
        settings.set(account, java.util.List.of(rights));
    }

    private static Object[] await(CompletableFuture<Object[]> future) throws Exception {
        return future.get(10, TimeUnit.SECONDS);
    }

    private static boolean isError(Object[] result, String text) {
        return result.length == 2 && result[0] == null && text.equals(result[1]);
    }

    private TestResult noOwner() throws Exception {
        MarketInterfaceLogic logic = logicOf(null);
        Object[][] results = {await(logic.accounts()), await(logic.list()), await(logic.price("minecraft:stone")),
                await(logic.buy(1, "minecraft:stone", 1)), await(logic.sell(1, "minecraft:stone", 1)),
                await(logic.limit(1, "minecraft:stone", 1, 1)), await(logic.orders(1)), await(logic.cancel(1))};
        for (Object[] r : results)
            if (!isError(r, "no owner"))
                return fail("expected nil, \"no owner\"");
        return pass("every method answers nil, no owner");
    }

    private TestResult settingOff() throws Exception {
        UUID owner = fixture.createUser("off");
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(false);
        Object[] r = await(logicOf(owner).accounts());
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        return isError(r, "disabled on this server") ? pass("refused while the setting is off") : fail("expected nil, disabled on this server");
    }

    @SuppressWarnings("unchecked")
    private TestResult accountsFilter() throws Exception {
        UUID owner = fixture.createUser("acc");
        IServerBankAccount full = fixture.createBankAccount("full");
        IServerBankAccount depositOnly = fixture.createBankAccount("deposit");
        IServerBankAccount stranger = fixture.createBankAccount("stranger");
        for (IServerBankAccount a : new IServerBankAccount[]{full, depositOnly, stranger})
            expose(tradeAll, a.getAccountNumber(), InterfaceRight.TRADE);
        full.addUser(new User(owner, "MiOwner"), BankPermission.getAllPermissions());
        depositOnly.addUser(new User(owner, "MiOwner"), BankPermission.DEPOSIT.getValue());
        Object[] r = await(logicOf(owner).accounts());
        Map<Integer, Object> rows = (Map<Integer, Object>) r[0];
        boolean hasFull = false;
        for (Object row : rows.values()) {
            int nr = (Integer) ((Map<String, Object>) row).get("nr");
            if (nr == depositOnly.getAccountNumber() || nr == stranger.getAccountNumber())
                return fail("listed an account the owner cannot trade on: " + nr);
            hasFull |= nr == full.getAccountNumber();
        }
        return hasFull ? pass("only the tradeable account is listed") : fail("the full-permission account is missing");
    }

    private TestResult unknownItem() throws Exception {
        UUID owner = fixture.createUser("item");
        MarketInterfaceLogic logic = logicOf(owner);
        if (!isError(await(logic.price("minecraft:no_such_item_375")), "unknown item minecraft:no_such_item_375"))
            return fail("unknown item not refused");
        if (!isError(await(logic.price("money")), "no market for money"))
            return fail("money is not a market item");
        return pass("unknown items and money refused");
    }

    private TestResult errorTexts() {
        CreateOrderRequest.Status[] noAccess = {CreateOrderRequest.Status.NO_BANK_ACCOUNT, CreateOrderRequest.Status.NO_BANK_USER};
        for (CreateOrderRequest.Status status : noAccess) {
            String text = MarketInterfaceLogic.describe(new CreateOrderRequest.OutputData(status, null), "minecraft:stone", 42);
            if (!text.equals("no access to account 42"))
                return fail(status + " -> " + text);
        }
        String frozen = MarketInterfaceLogic.describe(new CreateOrderRequest.OutputData(CreateOrderRequest.Status.ACCOUNT_FROZEN, null), "x", 7);
        return frozen.equals("account 7 is frozen") ? pass("texts ok") : fail(frozen);
    }

    /** Temporary diagnostics for a failing orders() listing (SM-375 TR-0254). */
    private String diagnostics(int accountNr, UUID owner, long id) {
        try {
            var book = market.getLimitOrders();
            boolean inBook = book.stream().anyMatch(o -> o.getOrderID() == id);
            var raw = new net.kroia.stockmarket.networking.request.ActiveOrdersRequest().handleOnMasterServer(
                    new net.kroia.stockmarket.networking.request.ActiveOrdersRequest.InputData(null, accountNr, null, 0, Long.MAX_VALUE),
                    "", owner).get(10, TimeUnit.SECONDS).orders();
            long sameItem = raw.stream().filter(o -> o.getItemID().equals(itemID)).count();
            var server = net.kroia.modutilities.UtilitiesPlatform.getServer();
            return " [book=" + book.size() + " hasPlaced=" + inBook + ", raw=" + raw.size() + " sameItem=" + sameItem
                    + ", resolvable=" + net.kroia.banksystem.util.ItemIDManager.isResolvableOnThisServer(itemID)
                    + ", serverThread=" + (server != null && server.isSameThread()) + "]";
        } catch (Exception e) {
            return " [diagnostics failed: " + e + "]";
        }
    }

    @SuppressWarnings("unchecked")
    private Object openOf(UUID owner) throws Exception {
        Map<Integer, Object> rows = (Map<Integer, Object>) await(logicOf(owner).list())[0];
        for (Object row : rows.values())
            if (itemID.getName().equals(((Map<String, Object>) row).get("item")))
                return ((Map<String, Object>) row).get("open");
        return null;
    }

    /** list() -> {id, item, label, price, open}; price() takes the ItemID number as well as the name. */
    @SuppressWarnings("unchecked")
    private TestResult rowsAndNumbers() throws Exception {
        UUID owner = fixture.createUser("rows");
        MarketInterfaceLogic logic = logicOf(owner);
        Map<Integer, Object> rows = (Map<Integer, Object>) await(logic.list())[0];
        Map<String, Object> mine = null;
        for (Object row : rows.values())
            if (itemID.getName().equals(((Map<String, Object>) row).get("item")))
                mine = (Map<String, Object>) row;
        if (mine == null)
            return fail("the test market is not listed");
        if (!mine.keySet().containsAll(java.util.List.of("id", "item", "label", "price", "open")))
            return fail("row lacks a field: " + mine.keySet());
        if (!(mine.get("id") instanceof Integer nr) || nr != (int) itemID.getShort())
            return fail("id is not the ItemID number: " + mine.get("id"));
        Object[] byNumber = await(logic.price(mine.get("id")));
        Object[] byName = await(logic.price(itemID.getName()));
        if (byNumber.length != 1 || !(byNumber[0] instanceof Double p) || Math.abs(p - 100.0) > 1e-6)
            return fail("price by number: " + java.util.Arrays.toString(byNumber));
        if (byName.length == 1 && !byNumber[0].equals(byName[0]))
            return fail("price by name differs from price by number");
        if (!isError(await(logic.price(30000)), "unknown item 30000"))
            return fail("unknown number not refused");
        return pass("rows carry id/item/label/price/open and numbers work as items");
    }

    /** list() reports open only while the market accepts orders, i.e. the same TradingState the order path checks. */
    private TestResult listOpen() throws Exception {
        UUID owner = fixture.createUser("open");
        market.setTradingHours(600, 601); // 10:00-10:01
        market.updateTradingHours(0);      // outside the window
        Object closed = openOf(owner);
        market.setTradingHours(0, 1440);
        market.updateTradingHours(0);
        Object open = openOf(owner);
        return Boolean.FALSE.equals(closed) && Boolean.TRUE.equals(open)
                ? pass("open=false outside the trading hours, open=true inside")
                : fail("expected open=false then true, got " + closed + " then " + open);
    }

    @SuppressWarnings("unchecked")
    private TestResult ordersAndCancel() throws Exception {
        UUID owner = fixture.createUser("orders");
        IServerBankAccount account = fixture.createBankAccount("trader");
        account.addUser(new User(owner, "MiOwner"), BankPermission.getAllPermissions());
        account.createBank(itemID, 0);
        account.createBank(moneyID, 10000000);
        expose(tradeAll, account.getAccountNumber(), InterfaceRight.TRADE);
        // a limit buy far below the price of 100 rests in the book
        CreateOrderRequest.OutputData placed = backend.NETWORKING.CREATE_ORDER_REQUEST.placeOrder(
                new CreateOrderRequest.InputData(itemID, account.getAccountNumber(), Order.Type.LIMIT, 2.0, 10.0), owner, "").get(10, TimeUnit.SECONDS);
        if (placed.status != CreateOrderRequest.Status.CREATED || placed.orderEcho == null)
            return fail("setup order refused: " + placed.status);
        long id = placed.orderEcho.getOrderID();
        market.update(); // move it from the input buffer into the book

        MarketInterfaceLogic logic = logicOf(owner);
        Object[] listed = await(logic.orders(account.getAccountNumber()));
        Map<Integer, Object> rows = (Map<Integer, Object>) listed[0];
        if (rows.size() != 1)
            return fail("expected 1 open order, got " + rows.size() + diagnostics(account.getAccountNumber(), owner, id));
        Map<String, Object> row = (Map<String, Object>) rows.get(1);
        if (((Double) row.get("id")).longValue() != id || !"buy".equals(row.get("type")))
            return fail("wrong order row: " + row);
        if (Math.abs((Double) row.get("price") - 10.0) > 1e-6 || Math.abs((Double) row.get("amount") - 2.0) > 1e-6)
            return fail("price/amount are not the real values: " + row);

        if (!isError(await(logic.cancel(id + 1000000L)), "no open order " + (id + 1000000L)))
            return fail("unknown order ID not refused");
        Object[] cancelled = await(logic.cancel(id));
        if (cancelled.length != 1 || !Boolean.TRUE.equals(cancelled[0]))
            return fail("cancel did not return true");
        Map<Integer, Object> after = (Map<Integer, Object>) await(logic.orders(account.getAccountNumber()))[0];
        return after.isEmpty() ? pass("order listed with real values, then cancelled") : fail("order still open");
    }

    /** A trading account of {@code owner} with money, so limit orders far below the price of 100 are accepted. */
    private IServerBankAccount tradingAccount(UUID owner, String name) {
        IServerBankAccount account = fixture.createBankAccount(name);
        account.addUser(new User(owner, "MiOwner"), BankPermission.getAllPermissions());
        account.createBank(itemID, 0);
        account.createBank(moneyID, 10000000);
        return account;
    }

    private static boolean isRefusal(Object[] r, String text) {
        return isError(r, text);
    }

    /** bookVolume(): one price, a range, both sides added as positive numbers, swapped ends, an unknown item. */
    private TestResult bookVolume() throws Exception {
        UUID buyer = fixture.createUser("bookbuy");
        IServerBankAccount buyAccount = tradingAccount(buyer, "bookbuy");
        UUID seller = fixture.createUser("booksell");
        IServerBankAccount sellAccount = fixture.createBankAccount("booksell");
        sellAccount.addUser(new User(seller, "MiOwner"), BankPermission.getAllPermissions());
        // 100 real items as raw, converted like CreateOrderRequest converts order amounts
        long rawItems = backend.BANK_SYSTEM_API.getServerBankManager().getSync().convertToRawAmount(100.0);
        sellAccount.createBank(itemID, rawItems);
        sellAccount.createBank(moneyID, 10000000);
        CreateOrderRequest.OutputData bid = backend.NETWORKING.CREATE_ORDER_REQUEST.placeOrder(
                new CreateOrderRequest.InputData(itemID, buyAccount.getAccountNumber(), Order.Type.LIMIT, 2.0, 90.0), buyer, "").get(10, TimeUnit.SECONDS);
        CreateOrderRequest.OutputData ask = backend.NETWORKING.CREATE_ORDER_REQUEST.placeOrder(
                new CreateOrderRequest.InputData(itemID, sellAccount.getAccountNumber(), Order.Type.LIMIT, -3.0, 110.0), seller, "").get(10, TimeUnit.SECONDS);
        if (bid.status != CreateOrderRequest.Status.CREATED || ask.status != CreateOrderRequest.Status.CREATED)
            return fail("setup orders refused: " + bid.status + ", " + ask.status + ", seller items raw "
                    + sellAccount.getBank(itemID).getBalance() + " (requested raw " + rawItems + " = 100 real), item scale "
                    + backend.BANK_SYSTEM_API.getServerBankManager().getSync().convertToRawAmount(1.0));
        market.update();
        MarketInterfaceLogic logic = logicOf(buyer);
        double[][] cases = {{90, 90, 2}, {110, 110, 3}, {80, 120, 5}, {120, 80, 5}, {95, 105, 0}, {90, 110, 5}};
        for (double[] c : cases) {
            Object[] r = c[0] == c[1] ? await(logic.bookVolume(itemID.getShort(), c[0], null)) : await(logic.bookVolume(itemID.getShort(), c[0], c[1]));
            if (r.length != 1 || !(r[0] instanceof Double v) || Math.abs(v - c[2]) > 1e-3)
                return fail("bookVolume " + c[0] + ".." + c[1] + " expected " + c[2] + ", got " + java.util.Arrays.deepToString(r));
        }
        if (!isError(await(logic.bookVolume(30000, 90, null)), "unknown item 30000"))
            return fail("unknown item not refused");
        if (!isError(await(logic.bookVolume(itemID.getShort(), -1, null)), "invalid price"))
            return fail("negative price not refused");
        return pass("book volume at a price and over a range, both sides positive, ends in either order");
    }

    /** volume(): the range widens to whole candles (start down, end up), swapped times give the same range, an unknown item is refused. */
    private TestResult tradedVolume() throws Exception {
        MarketInterfaceLogic logic = logicOf(fixture.createUser("vol"));
        long candle = backend.SERVER_SETTINGS.MARKET.CANDLE_TIME.get();
        long now = System.currentTimeMillis();
        Object[] r = await(logic.volume(itemID.getShort(), (double) now - 1, (double) now));
        if (r.length != 3 || !(r[0] instanceof Double v) || v < 0 || !(r[1] instanceof Double from) || !(r[2] instanceof Double to))
            return fail("volume answered " + java.util.Arrays.deepToString(r));
        if (from % candle != 0 || to - from != candle || from > now - 1 || to < now)
            return fail("range is not whole candles: " + from + ".." + to + " for candle " + candle);
        Object[] wide = await(logic.volume(itemID.getShort(), (double) now, (double) now - 3 * candle));
        if (wide.length != 3 || (Double) wide[2] - (Double) wide[1] != 4 * candle)
            return fail("swapped range answered " + java.util.Arrays.deepToString(wide));
        if (!isError(await(logic.volume(30000, 0, 1)), "unknown item 30000"))
            return fail("unknown item not refused");
        return pass("volume widens to whole candles and returns volume, from, to");
    }

    /** A new block's settings expose no account: accounts() is empty, every account call is refused as not exposed. */
    private TestResult exposesNothing() throws Exception {
        UUID owner = fixture.createUser("none");
        IServerBankAccount account = tradingAccount(owner, "hidden");
        int nr = account.getAccountNumber();
        MarketInterfaceLogic logic = new MarketInterfaceLogic(hostOf(owner, new InterfaceSettings()));
        Object[] list = await(logic.accounts());
        if (list.length != 1 || !(list[0] instanceof Map<?, ?> t) || !t.isEmpty())
            return fail("accounts() answered " + java.util.Arrays.deepToString(list));
        String text = InterfaceSettings.notExposedText(nr);
        if (!isRefusal(await(logic.orders(nr)), text)) return fail("orders on a hidden account");
        if (!isRefusal(await(logic.buy(nr, (double) itemID.getShort(), 1)), text)) return fail("buy on a hidden account");
        if (!isRefusal(await(logic.sell(nr, (double) itemID.getShort(), 1)), text)) return fail("sell on a hidden account");
        if (!isRefusal(await(logic.limit(nr, (double) itemID.getShort(), 1, 10)), text)) return fail("limit on a hidden account");
        Object[] open = await(logic.list());
        return open.length == 1 && open[0] instanceof Map<?, ?> m && !m.isEmpty()
                ? pass("a new block exposes no account, market-only list() still works") : fail("list() needs no account");
    }

    /** READ-only: reads work, placing and cancelling are refused; with TRADE both work. */
    private TestResult rightsGate() throws Exception {
        UUID owner = fixture.createUser("gate");
        IServerBankAccount account = tradingAccount(owner, "gate");
        int nr = account.getAccountNumber();
        InterfaceSettings settings = new InterfaceSettings();
        MarketInterfaceLogic logic = new MarketInterfaceLogic(hostOf(owner, settings));
        expose(settings, nr, InterfaceRight.READ);
        Object[] listed = await(logic.accounts());
        if (listed.length != 1 || !(listed[0] instanceof Map<?, ?> t) || t.size() != 1)
            return fail("read-only accounts() answered " + java.util.Arrays.deepToString(listed));
        Object[] orders = await(logic.orders(nr));
        if (orders.length != 1 || !(orders[0] instanceof Map<?, ?>))
            return fail("read-only orders() answered " + java.util.Arrays.deepToString(orders));
        String text = InterfaceSettings.notAllowedText(InterfaceRight.TRADE, nr);
        if (!isRefusal(await(logic.limit(nr, (double) itemID.getShort(), 1, 10)), text)) return fail("limit without TRADE");
        if (!isRefusal(await(logic.buy(nr, (double) itemID.getShort(), 1)), text)) return fail("buy without TRADE");
        if (!isRefusal(await(logic.sell(nr, (double) itemID.getShort(), 1)), text)) return fail("sell without TRADE");

        // an order placed with TRADE cannot be cancelled once the right is taken away again
        expose(settings, nr, InterfaceRight.TRADE);
        Object[] placed = await(logic.limit(nr, (double) itemID.getShort(), 1, 10));
        if (placed.length != 1 || !(placed[0] instanceof Double id))
            return fail("limit with TRADE answered " + java.util.Arrays.deepToString(placed));
        market.update();
        expose(settings, nr, InterfaceRight.READ);
        if (!isRefusal(await(logic.cancel(id.longValue())), text)) return fail("cancel without TRADE");
        expose(settings, nr, InterfaceRight.TRADE);
        Object[] cancelled = await(logic.cancel(id.longValue()));
        return cancelled.length == 1 && Boolean.TRUE.equals(cancelled[0])
                ? pass("READ-only reads, TRADE places and cancels") : fail("cancel with TRADE answered " + java.util.Arrays.deepToString(cancelled));
    }

    /** max_order_size refuses a larger order with a clear text; 0 (or unset) means no limit. */
    private TestResult maxOrderSize() throws Exception {
        UUID owner = fixture.createUser("size");
        IServerBankAccount account = tradingAccount(owner, "size");
        int nr = account.getAccountNumber();
        InterfaceSettings settings = new InterfaceSettings();
        expose(settings, nr, InterfaceRight.TRADE);
        MarketInterfaceLogic logic = new MarketInterfaceLogic(hostOf(owner, settings));
        settings.setLimit(MarketInterfaceLogic.LIMIT_MAX_ORDER_SIZE, 5);
        String text = "order too large for this block (max 5)";
        if (!isRefusal(await(logic.limit(nr, (double) itemID.getShort(), 6, 10)), text)) return fail("amount 6 over max 5 not refused");
        if (!isRefusal(await(logic.limit(nr, (double) itemID.getShort(), -6, 10)), text)) return fail("sell amount -6 over max 5 not refused");
        if (!isRefusal(await(logic.buy(nr, (double) itemID.getShort(), 6)), text)) return fail("market buy 6 over max 5 not refused");
        Object[] ok = await(logic.limit(nr, (double) itemID.getShort(), 5, 10));
        if (ok.length != 1 || !(ok[0] instanceof Double)) return fail("amount 5 at the limit refused: " + java.util.Arrays.deepToString(ok));
        // second user: the per-player order cooldown (CreateOrderRequest) would refuse a second order by the same owner
        UUID owner2 = fixture.createUser("size2");
        IServerBankAccount account2 = tradingAccount(owner2, "size2");
        int nr2 = account2.getAccountNumber();
        InterfaceSettings settings2 = new InterfaceSettings();
        expose(settings2, nr2, InterfaceRight.TRADE);
        settings2.setLimit(MarketInterfaceLogic.LIMIT_MAX_ORDER_SIZE, 0);
        MarketInterfaceLogic logic2 = new MarketInterfaceLogic(hostOf(owner2, settings2));
        Object[] unlimited = await(logic2.limit(nr2, (double) itemID.getShort(), 6, 10));
        return unlimited.length == 1 && unlimited[0] instanceof Double
                ? pass("larger orders refused, 0 = no limit") : fail("limit 0 refused: " + java.util.Arrays.deepToString(unlimited));
    }

    /** The settings a block entity stores (rights and the max order size) survive the NBT round trip. */
    private TestResult settingsRoundTrip() {
        InterfaceSettings settings = new InterfaceSettings();
        settings.set(11, java.util.List.of(InterfaceRight.TRADE));
        settings.set(12, java.util.List.of(InterfaceRight.READ));
        settings.setLimit(MarketInterfaceLogic.LIMIT_MAX_ORDER_SIZE, 250);
        InterfaceSettings loaded = InterfaceSettings.load(settings.save());
        if (!loaded.allows(11, InterfaceRight.TRADE)) return fail("TRADE lost");
        if (!loaded.isExposed(12) || loaded.allows(12, InterfaceRight.TRADE)) return fail("read-only account changed");
        if (loaded.isExposed(13)) return fail("hidden account appeared");
        if (loaded.limit(MarketInterfaceLogic.LIMIT_MAX_ORDER_SIZE, 0) != 250) return fail("max order size lost");
        return pass("NBT round trip keeps rights and the max order size");
    }
}
