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
 * untrusted slaves. Run with {@code --only stockmarket/sm_market_interface_slave} in a slave config.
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
            MarketInterfaceHost host = () -> UUID.randomUUID(); // list() only needs an owner to exist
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
}
