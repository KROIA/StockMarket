package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IAsyncMarket;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceHost;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceLogic;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SM-375: on a slave, the Market Interface's list() takes {@code open} from the master's trading state (asked through
 * {@code IAsyncMarket.getTradingStateAsync()}), not from maintenance alone. Reads only, so it runs on trusted and
 * untrusted slaves. The second test closes and reopens a market it creates, which needs a trusted slave (the
 * slave-trusted cell); the first one needs a market to exist already. Run with {@code --only stockmarket/sm_market_interface_slave} in a slave config.
 */
public class MarketInterfaceSlaveTestSuite extends TestSuite {

    private static final long WAIT_MS = 15_000;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.MARKET_INTERFACE_SLAVE;
    }

    @Override
    public void registerTests() {
        addTest("list_open_matches_master_trading_state", this::listOpen);
        addTest("list_open_false_when_trading_closed", this::listOpenClosed);
        addTest("wrongItem_market_notOffered_namedAfterOriginal", this::wrongItem); // SM-256
    }

    @SuppressWarnings("unchecked")
    private TestResult listOpen() {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend == null || getServer() == null) return skip("no server in this JVM");
        if (!backend.MARKET_MANAGER.isSlave()) return skip("slave only");
        if (!MultiServerUtils.canInteractWithStockMarket()) return skip("not connected to the master");
        boolean before = backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        try {
            MarketInterfaceHost host = MarketInterfaceLogicTestSuite.hostOf(UUID.randomUUID(), new net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings()); // list() only needs an owner to exist
            Object[] result = await(new MarketInterfaceLogic(host).list(), WAIT_MS);
            if (result.length != 1) return fail("list() refused: " + java.util.Arrays.toString(result));
            Map<Integer, Object> rows = (Map<Integer, Object>) result[0];
            List<ItemID> ids = await(backend.MARKET_MANAGER.getAsync().getAvailableMarketIDsAsync(), WAIT_MS);
            int checked = 0;
            for (ItemID id : ids) {
                if (!ItemIDManager.isResolvableOnThisServer(id)) continue;
                IAsyncMarket market = await(backend.MARKET_MANAGER.getAsync().getMarketAsync(id), WAIT_MS);
                if (market == null) continue;
                MarketSettings.TradingState state = await(market.getTradingStateAsync(), WAIT_MS);
                Boolean maintenance = await(market.isUnderMaintenanceAsync(), WAIT_MS);
                if (maintenance != (state == MarketSettings.TradingState.MAINTENANCE))
                    return fail(id + ": maintenance=" + maintenance + " but trading state " + state);
                for (Object row : rows.values()) {
                    Map<String, Object> r = (Map<String, Object>) row;
                    if (id.getName().equals(r.get("item"))) {
                        if (!Boolean.valueOf(state == MarketSettings.TradingState.OPEN).equals(r.get("open")))
                            return fail(id + ": state " + state + " but open=" + r.get("open"));
                        checked++;
                    }
                }
            }
            return checked > 0 ? pass("open matched the master's trading state for " + checked + " markets") : skip("no market to check");
        } finally {
            backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(before);
        }
    }

    /** The row of {@code item} in list(), or null. */
    @SuppressWarnings("unchecked")
    private Object openFlag(MarketInterfaceLogic logic, ItemID item) {
        Object[] result = await(logic.list(), WAIT_MS);
        if (result.length != 1) return null;
        for (Object row : ((Map<Integer, Object>) result[0]).values()) {
            Map<String, Object> r = (Map<String, Object>) row;
            if (item.getName().equals(r.get("item")))
                return r.get("open");
        }
        return null;
    }

    /** Waits until list() reports {@code expected} for the item (a trading-state change applies on the master's next tick). */
    private boolean waitForOpen(MarketInterfaceLogic logic, ItemID item, boolean expected) {
        for (long end = System.currentTimeMillis() + WAIT_MS; System.currentTimeMillis() < end; pump(250))
            if (Boolean.valueOf(expected).equals(openFlag(logic, item)))
                return true;
        return false;
    }

    /** A market closed by the master (trading override, applied at its next tick) lists open=false, and open=true once reopened. */
    private TestResult listOpenClosed() {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend == null || getServer() == null) return skip("no server in this JVM");
        if (!backend.MARKET_MANAGER.isSlave()) return skip("slave only");
        if (!MultiServerUtils.canInteractWithStockMarket()) return skip("not connected to the master");
        if (!Boolean.TRUE.equals(net.kroia.stockmarket.util.SlaveTrustCache.get()))
            return skip("this slave is not trusted (slave-trusted cell only)");
        boolean before = backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        ItemID item = null;
        boolean created = false;
        try {
            List<ItemID> markets = await(backend.MARKET_MANAGER.getAsync().getAvailableMarketIDsAsync(), WAIT_MS);
            // blacklisted items (e.g. command blocks) can't get a market: the master refuses createMarket
            item = FixtureHooksTestSuite.itemWithoutMarket(markets, id -> Boolean.TRUE.equals(
                    await(backend.BANK_SYSTEM_API.getServerBankManager().getAsync().isItemIDBlacklistedAsync(id), WAIT_MS)));
            if (item == null) return skip("every registered vanilla item already has a market");
            IAsyncMarket market = await(backend.MARKET_MANAGER.getAsync().createMarketAsync(item), WAIT_MS);
            TestResult r = assertNotNull("market created for " + item, market);
            if (!r.passed()) return r;
            created = true;
            MarketInterfaceHost host = MarketInterfaceLogicTestSuite.hostOf(UUID.randomUUID(), new net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings());
            MarketInterfaceLogic logic = new MarketInterfaceLogic(host);

            r = assertEquals("override accepted", Boolean.TRUE, await(market.setTradingOverrideAsync(false), WAIT_MS));
            if (!r.passed()) return r;
            if (!waitForOpen(logic, item, false))
                return fail("closed market did not list open=false (last: " + openFlag(logic, item) + ")");
            r = assertEquals("override accepted", Boolean.TRUE, await(market.setTradingOverrideAsync(true), WAIT_MS));
            if (!r.passed()) return r;
            return waitForOpen(logic, item, true) ? pass("open=false while closed, open=true once reopened")
                    : fail("reopened market did not list open=true (last: " + openFlag(logic, item) + ")");
        } finally {
            backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(before);
            if (created) {
                try {
                    await(backend.MARKET_MANAGER.getAsync().deleteMarketAsync(item), WAIT_MS);
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
        }
    }

    /** SM-256 as a slave sees it: not in the async market list, price refused, getMarket names the original item. */
    @SuppressWarnings("unchecked")
    private TestResult wrongItem() {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend == null || getServer() == null) return skip("no server in this JVM");
        if (!backend.MARKET_MANAGER.isSlave()) return skip("slave only");
        if (!MultiServerUtils.canInteractWithStockMarket()) return skip("not connected to the master");
        if (!Boolean.TRUE.equals(net.kroia.stockmarket.util.SlaveTrustCache.get()))
            return skip("this slave is not trusted (slave-trusted cell only)");
        boolean before = backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        ItemID item = null;
        boolean created = false;
        try {
            List<ItemID> markets = await(backend.MARKET_MANAGER.getAsync().getAvailableMarketIDsAsync(), WAIT_MS);
            item = FixtureHooksTestSuite.itemWithoutMarket(markets, id -> Boolean.TRUE.equals(
                    await(backend.BANK_SYSTEM_API.getServerBankManager().getAsync().isItemIDBlacklistedAsync(id), WAIT_MS)));
            if (item == null) return skip("every registered vanilla item already has a market");
            if (await(backend.MARKET_MANAGER.getAsync().createMarketAsync(item), WAIT_MS) == null) return fail("market not created");
            created = true;
            var originalStack = new net.minecraft.world.item.ItemStack("minecraft:stick".equals(item.getName())
                    ? net.minecraft.world.item.Items.PAPER : net.minecraft.world.item.Items.STICK);
            String originalId = originalStack.is(net.minecraft.world.item.Items.PAPER) ? "minecraft:paper" : "minecraft:stick";
            if (!Boolean.TRUE.equals(await(net.kroia.stockmarket.testing.FixtureTestRequest.makeWrongItem(item, originalId), WAIT_MS)))
                return fail("the master did not make it a wrong-item market");
            String closed = net.minecraft.network.chat.Component.translatableWithFallback(
                    "gui.stockmarket.market_closed_name", "%s (closed)", originalStack.getHoverName()).getString();

            List<ItemID> offered = await(backend.MARKET_MANAGER.getAsync().getAvailableMarketIDsAsync(), WAIT_MS);
            TestResult r = assertFalse("wrong-item market offered to the slave", offered.contains(item));
            if (!r.passed()) return r;
            MarketInterfaceLogic logic = new MarketInterfaceLogic(MarketInterfaceLogicTestSuite.hostOf(UUID.randomUUID(),
                    new net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings()));
            Object[] price = await(logic.price((int) item.getShort()), WAIT_MS);
            r = assertTrue("price: " + java.util.Arrays.toString(price), price.length == 2 && price[0] == null && closed.equals(price[1]));
            if (!r.passed()) return r;
            DisplayViewLogicTestSuite.StubHost host = new DisplayViewLogicTestSuite.StubHost();
            host.market = item;
            Object[] shown = await(new net.kroia.stockmarket.integration.computercraft.DisplayViewLogic(host).getMarket(), WAIT_MS);
            Map<String, Object> row = (Map<String, Object>) shown[0];
            return assertTrue("getMarket: " + row, closed.equals(row.get("item")) && Integer.valueOf(item.getShort()).equals(row.get("id")));
        } finally {
            backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(before);
            if (created) {
                try {
                    await(backend.MARKET_MANAGER.getAsync().deleteMarketAsync(item), WAIT_MS);
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
        }
    }
}
