package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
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

    private static MarketInterfaceLogic logicOf(UUID owner) {
        MarketInterfaceHost host = () -> owner;
        return new MarketInterfaceLogic(host);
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
}
