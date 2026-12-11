package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * SM-462: the index list as a slave sees it. The master owns the definitions; a slave reads them through
 * {@code IndexListRequest} (a request, not a packet). Read only, so it runs on trusted and untrusted slaves. Run with
 * {@code --only stockmarket/sm_index_slave} in a slave config.
 */
public class IndexSlaveTestSuite extends TestSuite
{
    private static final long WAIT_MS = 15_000;

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INDEX_SLAVE; }

    @Override
    public void registerTests()
    {
        addTest("list_comesFromTheMaster_filterMatches", this::list);
    }

    private TestResult list()
    {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend == null || getServer() == null) return skip("no server in this JVM");
        if (!backend.MARKET_MANAGER.isSlave()) return skip("slave only");
        if (!MultiServerUtils.canInteractWithStockMarket()) return skip("not connected to the master");
        List<IndexTrading.Info> all = await(backend.NETWORKING.INDEX_LIST_REQUEST.sendRequestToMaster(ItemID.INVALID_ID), WAIT_MS);
        if (all == null) return fail("no answer from the master");
        Set<Integer> ids = new HashSet<>();
        for (IndexTrading.Info i : all)
        {
            if (!ids.add(i.def().id)) return fail("index " + i.def().id + " listed twice");
            if (i.def().legs().isEmpty() || i.def().name.isBlank()) return fail("index " + i.def().id + " arrived incomplete");
        }
        if (all.isEmpty()) return pass("the master has no index; the request answered with an empty list");
        ItemID leg = all.get(0).def().legs().get(0).item();
        List<IndexTrading.Info> filtered = await(backend.NETWORKING.INDEX_LIST_REQUEST.sendRequestToMaster(leg), WAIT_MS);
        if (filtered == null || filtered.isEmpty()) return fail("the containing filter lost the index of its own leg");
        for (IndexTrading.Info i : filtered)
            if (i.def().legOf(leg) < 0) return fail("the filter returned index " + i.def().id + " without that item");
        return pass(all.size() + " indices read from the master, the containing filter is consistent");
    }
}
