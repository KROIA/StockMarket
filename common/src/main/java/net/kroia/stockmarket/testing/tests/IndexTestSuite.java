package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexDefinition.Leg;
import net.kroia.stockmarket.investment.IndexPosition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.investment.InvestmentAccount;
import net.kroia.stockmarket.investment.InvestmentAdminAction;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.networking.request.IndexAdminRequest;
import net.kroia.stockmarket.networking.request.IndexListRequest;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * SM-462: indices on three fixture markets A, B and C (price 100.00, symmetric virtual depth): creation rules and
 * persistence, market orders that keep the leg proportions exact, the safety rule when a leg fills less, margin on the
 * gross value, open interest per leg, isolated liquidation of all legs together, index state, retire, market removal,
 * ItemID merge, the virtual bank split and the list and admin requests. The engine is stepped by hand
 * ({@code market.update()} for every market, then {@link InvestmentManager#tick()}).
 */
public class IndexTestSuite extends TestSuite
{
    private static StockMarketModBackend.ServerInstances backend;

    /** Called by DevBootstrap on the master. */
    public static void setBackend(StockMarketModBackend.ServerInstances b) { backend = b; }

    private static final long PRICE = 10000; // raw, 100.00 per item
    private static final long BANK_MONEY = 10_000_000;

    private final TestFixture fixture = new TestFixture("index");
    private ServerMarket mA, mB, mC;
    private ItemID A, B, C;
    private InvestmentManager manager;
    private IndexTrading indices;
    private int scale;
    private Boolean enabledBefore;
    private String leveragesBefore;
    private Long oiFactorBefore;
    private final List<Integer> createdIndices = new ArrayList<>();

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INDEX; }

    @Override
    public void registerTests()
    {
        addTest("create_validation_andPersistence", () -> scratch(this::test_create));
        addTest("marketOrder_legsKeepExactProportions_oiPerLeg", () -> scratch(this::test_proportions));
        addTest("marketOrder_negativeLeg_shortsTheLeg", () -> scratch(this::test_negativeLeg));
        addTest("safetyRule_missingLeg_excessClosed", () -> scratch(this::test_safetyRule));
        addTest("margin_onGrossValue_capsTheOrder", () -> scratch(this::test_grossMargin));
        addTest("openInterest_capOfOneLeg_cutsTheUnits", () -> scratch(this::test_oiCap));
        addTest("liquidation_isolated_allLegsTogether", () -> scratch(this::test_liquidation));
        addTest("accountsWithPosition_countsIndexLegs_once", () -> scratch(this::test_accountsWithPosition)); // SM-528
        addTest("close_and_virtualBankSplit", () -> scratch(this::test_closeAndSplit));
        addTest("state_legMaintenanceAndCloseOnly", () -> scratch(this::test_state));
        addTest("retire_closesPositions_returnsIsolated", () -> scratch(this::test_retire));
        addTest("marketRemoved_retiresIndices", () -> scratch(this::test_marketRemoved));
        addTest("itemIdMerge_legsAddQuantities_netToZero_retire", () -> scratch(this::test_merge));
        addTest("stopLoss_closesAllLegs", () -> scratch(this::test_stopLoss));
        addTest("maintenance_stopLossClosesAtLastPrices_takeProfitWaits", () -> scratch(this::test_closedStopLoss)); // SM-499
        addTest("closedLeg_stopLossSetOrChangeRefused", () -> scratch(this::test_closedLegStopLoss)); // SM-538
        addTest("negativePrice_limitEntryWaits_takeProfitAndStopLossAccepted_stopLossFiresOnlyWhenReached", () -> scratch(this::test_negativePrice)); // SM-502
        addTest("limitEntry_queued_reserves_fillsPartially_cancelReleases", () -> scratch(this::test_limitEntry));
        addTest("limitEntry_moneyShortAtFill_restCancelled", () -> scratch(this::test_limitShort));
        addTest("takeProfit_fillsAtLimit_trimmedAfterClose", () -> scratch(this::test_takeProfit));
        addTest("queuedOrders_cancelledOnRetire_andPersist", () -> scratch(this::test_queuedLifecycle));
        addTest("history_closedRow_fills_events_profitSeries", () -> scratch(this::test_history));
        addTest("history_liquidation_eventNamesTheIndex", () -> scratch(this::test_historyLiquidation));
        addTest("admin_closeLockCancel_onIndexPosition", () -> scratch(this::test_adminActions));
        addTest("request_listAndAdminRights", () -> scratch(this::test_requests));
        addTest("wrongItemLeg_noAutomaticClose_closeRefused", () -> scratch(this::test_wrongItemLeg)); // SM-256
        addTest("openPositions_saveLoad_everyAmountKept", () -> scratch(this::test_positionsSaveLoad));
        addTest("retire_thenCloseAccount_paysExactResultToBank", () -> scratch(this::test_retireExact));
    }

    @Override
    public void setup()
    {
        if (backend == null || backend.INVESTMENT_MANAGER == null)
            throw new RuntimeException("IndexTestSuite requires the master backend");
        fixture.setBackend(backend);
        manager = backend.INVESTMENT_MANAGER;
        indices = manager.indices();
        scale = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        enabledBefore = backend.SERVER_SETTINGS.INVESTMENT.ENABLED.get();
        leveragesBefore = backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.get();
        oiFactorBefore = backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.get();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
        backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set("1,2,3,5,10");
        backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(1000L);
        mA = (ServerMarket) fixture.createMarket("a", new ItemStack(Items.STICK));
        mB = (ServerMarket) fixture.createMarket("b", new ItemStack(Items.PAPER));
        mC = (ServerMarket) fixture.createMarket("c", new ItemStack(Items.COAL));
        A = mA.getItemID();
        B = mB.getItemID();
        C = mC.getItemID();
    }

    @Override
    public void teardown()
    {
        for (ServerMarket m : new ServerMarket[]{mA, mB, mC})
            if (m != null)
            {
                m.test_clearOrderbook();
                m.test_clearIncomingOrderBuffers();
            }
        for (int id : createdIndices) indices.retire(id, "test cleanup");
        createdIndices.clear();
        fixture.cleanup();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(enabledBefore);
        backend.SERVER_SETTINGS.INVESTMENT.LEVERAGE_LIST.set(leveragesBefore);
        backend.SERVER_SETTINGS.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.set(oiFactorBefore);
        mA = mB = mC = null;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private interface Scratch { TestResult run(List<Integer> accounts) throws Exception; }

    private TestResult scratch(Scratch body)
    {
        List<Integer> accounts = new ArrayList<>();
        try {
            return body.run(accounts);
        } catch (Exception e) {
            return fail("Exception: " + e);
        } finally {
            for (int nr : accounts) manager.test_removeAccount(nr);
            for (int id : new ArrayList<>(createdIndices)) indices.retire(id, "test cleanup");
            createdIndices.clear();
            for (ServerMarket m : new ServerMarket[]{mA, mB, mC})
            {
                manager.setMarketSettings(m.getItemID(), null, null, -1);
                m.setMaintenance(false);
                m.setTradingHours(0, 1440);
            }
        }
    }

    private void resetMarkets(boolean depth)
    {
        for (ServerMarket m : new ServerMarket[]{mA, mB, mC})
        {
            m.test_setDefaultVolumeProviderFunction(depth ? p -> 50f / scale : p -> 0f);
            m.test_setCurrentMarketPrice(PRICE);
            m.test_clearOrderbook();
            m.test_clearIncomingOrderBuffers();
            m.test_resetVirtualOrderBookVolume();
        }
    }

    /** Moves the prices of A and B and rebuilds their virtual books around the new price (bids below, asks above). */
    private void movePrices(long price)
    {
        for (ServerMarket m : new ServerMarket[]{mA, mB})
        {
            m.test_setCurrentMarketPrice(price);
            m.test_resetVirtualOrderBookVolume();
        }
    }

    private void step(int times)
    {
        for (int i = 0; i < times; i++)
        {
            mA.update();
            mB.update();
            mC.update();
            manager.tick();
        }
    }

    private int account(List<Integer> accounts, long main)
    {
        IServerBankAccount account = fixture.createBankAccount("trader");
        account.createBank(backend.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID(), BANK_MONEY);
        int nr = account.getAccountNumber();
        accounts.add(nr);
        if (main > 0 && manager.transfer(nr, InvestmentManager.TransferKind.BANK_TO_MAIN, null, main, null) != Result.SUCCESS)
            throw new IllegalStateException("deposit failed");
        return nr;
    }

    private IndexDefinition create(String name, int[] leverages, Leg... legs)
    {
        IndexTrading.CreateResult r = indices.create(name, "", leverages, List.of(legs));
        if (r.def() == null) throw new IllegalStateException("create " + name + ": " + r.problem());
        createdIndices.add(r.def().id);
        return r.def();
    }

    private IndexPosition pos(int nr, IndexDefinition d)
    {
        InvestmentAccount a = manager.getAccount(nr);
        return a == null ? null : a.indices.get(d.id);
    }

    private static final int[] LEV = {1, 2, 3, 5, 10};

    // ── tests ────────────────────────────────────────────────────────────────

    private TestResult test_create(List<Integer> accounts) throws Exception
    {
        resetMarkets(true);
        ItemID noMarket = fixture.scratchItemID("nomarket");
        if (indices.create("x", "", LEV, List.of(new Leg(noMarket, 1))).problem() != IndexDefinition.Problem.LEG_NOT_TRADABLE)
            return fail("a leg without market was accepted");
        if (indices.create("x", "", LEV, List.of(new Leg(A, -1))).problem() != IndexDefinition.Problem.NO_POSITIVE_LEG)
            return fail("no positive leg was accepted");
        IndexDefinition d = create("Metals", LEV, new Leg(A, 1), new Leg(B, 2));
        if (indices.create(" metals ", "", LEV, List.of(new Leg(C, 1))).problem() != IndexDefinition.Problem.NAME_TAKEN)
            return fail("a name used twice (ignoring case) was accepted");
        manager.setMarketSettings(C, false, null, -1); // close-only market: not tradable
        if (indices.create("c", "", LEV, List.of(new Leg(C, 1))).problem() != IndexDefinition.Problem.LEG_NOT_TRADABLE)
            return fail("a close-only market was accepted as a leg");
        manager.setMarketSettings(C, null, null, -1);
        mA.setTradingHours(480, 720);
        mB.setTradingHours(780, 1020);
        boolean noHours = indices.create("h", "", LEV, List.of(new Leg(A, 1), new Leg(B, 1))).problem() == IndexDefinition.Problem.NO_COMMON_HOURS;
        mA.setTradingHours(0, 1440);
        mB.setTradingHours(0, 1440);
        if (!noHours) return fail("legs without common trading hours were accepted");
        // rename and icon are editable, legs and leverages are not
        if (indices.edit(d.id, "Metals 2", "icon-data") != IndexDefinition.Problem.OK) return fail("edit refused");
        // persistence: save, reload, same definition
        if (!manager.save()) return fail("save failed");
        if (!manager.test_reload()) return fail("reload failed");
        IndexDefinition back = indices.get(d.id);
        if (back == null || !back.name.equals("Metals 2") || !back.icon.equals("icon-data") || back.legs().size() != 2
                || back.legs().get(1).quantity() != 2 || back.leverages.length != 5)
            return fail("the definition did not survive save and load");
        return pass("shape, markets, unique name and trading hours are checked; name and icon edit; the file keeps the definition");
    }

    private TestResult test_proportions(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Props", LEV, new Leg(A, 1), new Leg(B, 2));
        int nr = account(accounts, 1_000_000);
        long units = 3L * scale;
        if (indices.placeMarketOrder(nr, d.id, units, false, 1, null) != Result.SUCCESS) return fail("order refused");
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        if (p.hasPending()) return fail("order still pending");
        if (p.legSize[0] != p.units || p.legSize[1] != 2 * p.units)
            return fail("legs " + p.legSize[0] + "/" + p.legSize[1] + " for " + p.units + " units: not 1:2");
        if (manager.getOpenInterest(A)[0] != p.legSize[0] || manager.getOpenInterest(B)[0] != p.legSize[1])
            return fail("the legs do not count in their own market's open interest");
        if (p.grossEntry() <= 0) return fail("no entry value");
        return pass("a market order fills every leg in the exact quantity proportion and each leg counts in its own market's open interest");
    }

    private TestResult test_negativeLeg(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Spread", LEV, new Leg(A, 1), new Leg(B, -1));
        int nr = account(accounts, 1_000_000);
        if (indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null) != Result.SUCCESS) return fail("order refused");
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        if (p.legSize[0] <= 0 || p.legSize[1] >= 0 || p.legSize[0] != -p.legSize[1]) return fail("legs " + p.legSize[0] + "/" + p.legSize[1]);
        if (manager.getOpenInterest(B)[1] != -p.legSize[1]) return fail("the short leg is not in the short open interest of B");
        // the order moved the leg prices (A up by its buy, B down by its short sale): the index price is A - B
        Long price = indices.price(d);
        if (price == null || price != mA.getCurrentMarketPrice() - mB.getCurrentMarketPrice())
            return fail("index price " + price + " is not price(A) - price(B)");
        mA.test_setCurrentMarketPrice(PRICE);
        mB.test_setCurrentMarketPrice(PRICE);
        price = indices.price(d);
        if (price == null || price != 0) return fail("index price " + price + " expected 0 for equal leg prices");
        return pass("buying an index with a negative leg shorts that leg; the index price is A - B and can be zero");
    }

    private TestResult test_safetyRule(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Safe", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        if (indices.placeMarketOrder(nr, d.id, 3L * scale, false, 1, null) != Result.SUCCESS) return fail("order refused");
        // the depth of B vanishes after the walk: A fills, B does not
        mB.test_setDefaultVolumeProviderFunction(p -> 0f);
        mB.test_clearOrderbook();
        mB.test_resetVirtualOrderBookVolume();
        step(8);
        IndexPosition p = pos(nr, d);
        long units = p == null ? 0 : p.units;
        long a = p == null ? 0 : p.legSize[0], b = p == null ? 0 : p.legSize[1];
        if (a != b) return fail("proportions broken: " + a + "/" + b);
        if (p != null && p.hasPending()) return fail("excess order still pending");
        if (manager.getOpenInterest(A)[0] != a) return fail("excess volume stayed in A's open interest: " + manager.getOpenInterest(A)[0] + " vs " + a);
        return pass("when a leg fills less the position keeps exact proportions (units " + units + ") and the excess is closed again");
    }

    private TestResult test_grossMargin(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Gross", LEV, new Leg(A, 1), new Leg(B, -1));
        int nr = account(accounts, 100_000);
        if (indices.transferIsolated(nr, d.id, true, 10_000) != Result.SUCCESS) return fail("isolated move refused");
        if (indices.placeMarketOrder(nr, d.id, 1000L * scale, true, 2, null) != Result.SUCCESS) return fail("order refused");
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        // the index price is 0, but the margin base is the gross value: at most balance x leverage
        if (p.grossEntry() > 20_000) return fail("gross entry " + p.grossEntry() + " > 10000 x 2");
        if (p.grossEntry() < 15_000) return fail("cap too strict: " + p.grossEntry());
        var snap = manager.snapshot(nr).indexPositions();
        if (snap.size() != 1 || snap.get(0).requiredMargin() != (p.grossEntry() + 1) / 2)
            return fail("snapshot margin " + (snap.isEmpty() ? -1 : snap.get(0).requiredMargin()) + " expected gross / leverage");
        return pass("the buying cap and the margin use the gross value of the legs, not the (zero) index price");
    }

    private TestResult test_oiCap(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Cap", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        manager.setMarketSettings(B, null, null, 2); // B: at most 2 items per side
        if (indices.placeMarketOrder(nr, d.id, 10L * scale, false, 1, null) != Result.SUCCESS) return fail("order refused");
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        if (p.legSize[1] > 2L * scale) return fail("B leg " + p.legSize[1] + " passed the cap of 2 items");
        if (p.legSize[0] != p.legSize[1]) return fail("proportions broken");
        manager.setMarketSettings(B, null, null, 1); // full now
        if (indices.placeMarketOrder(nr, d.id, scale, false, 1, null) != Result.OPEN_INTEREST_LIMIT) return fail("a full side accepted more");
        return pass("the open-interest room of one leg cuts the units of an opening order");
    }

    private TestResult test_liquidation(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Liq", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 100_000);
        indices.transferIsolated(nr, d.id, true, 10_000);
        if (indices.placeMarketOrder(nr, d.id, 1000L * scale, true, 10, null) != Result.SUCCESS) return fail("order refused");
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        long shortfallBefore = manager.getShortfall(A) + manager.getShortfall(B);
        mA.test_setCurrentMarketPrice(PRICE / 2);
        mB.test_setCurrentMarketPrice(PRICE / 2);
        manager.tick();
        if (!p.liquidating) return fail("not liquidating at a loss of ~5x the balance");
        step(12);
        p = pos(nr, d);
        if (p != null && p.units != 0) return fail("position not closed, units " + p.units);
        if (p != null && (p.isolatedBalance != 0 || p.liquidating)) return fail("balance " + p.isolatedBalance + " liquidating " + p.liquidating);
        if (manager.getShortfall(A) + manager.getShortfall(B) <= shortfallBefore) return fail("no shortfall recorded");
        if (manager.getAccount(nr).mainBalance != 90_000) return fail("the isolated liquidation touched the main balance");
        if (manager.getOpenInterest(A)[0] != 0 || manager.getOpenInterest(B)[0] != 0) return fail("open interest left behind");
        return pass("an isolated index position is liquidated in all legs together; the loss beyond the pool is a shortfall");
    }

    private TestResult test_accountsWithPosition(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Count", LEV, new Leg(A, 1), new Leg(B, 1));
        int beforeA = manager.getAccountsWithPosition(A), beforeB = manager.getAccountsWithPosition(B);
        int both = account(accounts, 100_000), indexOnly = account(accounts, 100_000);
        if (manager.placeMarketOrder(both, A, scale, false, 1, null) != Result.SUCCESS) return fail("direct order refused");
        step(4);
        if (indices.placeMarketOrder(both, d.id, scale, false, 1, null) != Result.SUCCESS
                || indices.placeMarketOrder(indexOnly, d.id, scale, false, 1, null) != Result.SUCCESS) return fail("index order refused");
        step(4);
        int a = manager.getAccountsWithPosition(A) - beforeA, b = manager.getAccountsWithPosition(B) - beforeB;
        if (a != 2 || b != 2) return fail("accounts with a position: A " + a + ", B " + b + ", expected 2 and 2");
        return pass("index legs count as positions, each account once");
    }

    private TestResult test_closeAndSplit(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Split", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        long beforeA = manager.getRealizedProfit(A), beforeB = manager.getRealizedProfit(B);
        indices.placeMarketOrder(nr, d.id, 3L * scale, false, 1, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        mA.test_setCurrentMarketPrice(PRICE * 11 / 10); // A +10 %
        step(1);
        if (indices.closePosition(nr, d.id, null) != Result.SUCCESS) return fail("close refused");
        step(6);
        p = pos(nr, d);
        if (p == null) return fail("the position record is gone before the check");
        if (p.units != 0 || p.legSize[0] != 0 || p.legSize[1] != 0) return fail("not flat: " + p.units);
        long dA = manager.getRealizedProfit(A) - beforeA, dB = manager.getRealizedProfit(B) - beforeB;
        if (dA + dB != p.realizedProfit) return fail("the leg markets' results " + dA + " + " + dB + " do not add up to " + p.realizedProfit);
        if (dA <= dB) return fail("the gain belongs to leg A: " + dA + " vs " + dB);
        return pass("closing realizes the result across the leg markets so the per-market numbers add up");
    }

    private TestResult test_state(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("State", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        if (indices.stateOf(d) != IndexTrading.State.OPEN || !indices.openAllowed(d)) return fail("not open at the start");
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        mB.setMaintenance(true);
        if (indices.stateOf(d) != IndexTrading.State.MAINTENANCE) return fail("a leg in maintenance must put the index in maintenance");
        if (indices.placeMarketOrder(nr, d.id, scale, false, 1, null) != Result.MARKET_CLOSED) return fail("order accepted in maintenance");
        mB.setMaintenance(false);
        manager.setMarketSettings(B, false, null, -1); // leg close-only
        if (indices.openAllowed(d)) return fail("a close-only leg must make the index close-only");
        if (indices.placeMarketOrder(nr, d.id, scale, false, 1, null) != Result.NOT_ALLOWED) return fail("opening accepted on a close-only index");
        if (indices.placeMarketOrder(nr, d.id, -scale, false, 1, null) != Result.SUCCESS) return fail("reducing refused on a close-only index");
        manager.setMarketSettings(B, null, null, -1);
        indices.setAllowed(d.id, false); // the index's own switch
        if (indices.openAllowed(d)) return fail("the own switch did not close the index");
        indices.setAllowed(d.id, true);
        indices.setMaintenance(d.id, true);
        if (indices.stateOf(d) != IndexTrading.State.MAINTENANCE) return fail("the own maintenance has no effect");
        indices.setMaintenance(d.id, false);
        return pass("any leg in maintenance or close-only puts the index there too; the index has its own switches");
    }

    private TestResult test_retire(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Gone", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 100_000);
        indices.transferIsolated(nr, d.id, true, 20_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, true, 2, null);
        step(4);
        if (pos(nr, d) == null || pos(nr, d).units <= 0) return fail("no position opened");
        if (!indices.retire(d.id, "test")) return fail("retire refused");
        createdIndices.remove((Integer) d.id);
        if (indices.get(d.id) != null) return fail("the definition is still there");
        InvestmentAccount a = manager.getAccount(nr);
        if (!a.indices.isEmpty()) return fail("the position is still there");
        if (a.mainBalance < 80_000 - 2000 || a.mainBalance > 100_000 + 2000) return fail("the isolated money did not return: main " + a.mainBalance);
        if (manager.getOpenInterest(A)[0] != 0) return fail("open interest left behind");
        // SM-506: the name of a retired index is free again
        IndexTrading.CreateResult again = indices.create("Gone", "", LEV, List.of(new Leg(A, 1), new Leg(B, 1)));
        if (again.problem() != IndexDefinition.Problem.OK) return fail("the name of a retired index is still taken: " + again.problem());
        createdIndices.add(again.def().id);
        // SM-506: a template leg without the "enabled" field (old file) loads as enabled; a saved false survives
        var gson = new com.google.gson.Gson();
        var oldLeg = gson.fromJson("{\"item\":\"minecraft:stone\",\"quantity\":2}", net.kroia.stockmarket.stockmarket.market.preset.IndexPreset.Leg.class);
        if (!oldLeg.enabled) return fail("an old template leg must load as enabled");
        var off = new net.kroia.stockmarket.stockmarket.market.preset.IndexPreset.Leg("minecraft:stone", 1);
        off.enabled = false;
        if (gson.fromJson(gson.toJson(off), net.kroia.stockmarket.stockmarket.market.preset.IndexPreset.Leg.class).enabled) return fail("enabled=false was not stored");
        return pass("retiring closes the positions at the last prices and returns the isolated money");
    }

    private TestResult test_marketRemoved(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d1 = create("R1", LEV, new Leg(A, 1), new Leg(B, 1));
        IndexDefinition d2 = create("R2", LEV, new Leg(B, 1), new Leg(C, 1));
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d1.id, 2L * scale, false, 1, null);
        step(4);
        if (indices.containing(A).size() != 1 || indices.containing(B).size() != 2) return fail("the warning list is wrong");
        manager.closeMarketPositions(A, "market deleted"); // the hook of ServerMarketManager.deleteMarket
        if (indices.get(d1.id) != null) return fail("the index with the removed leg was not retired");
        if (indices.get(d2.id) == null) return fail("an unrelated index was retired");
        if (!manager.getAccount(nr).indices.isEmpty()) return fail("position left");
        return pass("removing a market closes the positions of the indices that contain it and retires them");
    }

    private TestResult test_merge(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Merge", LEV, new Leg(A, 1), new Leg(B, 1), new Leg(C, 1));
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        long units = p.units;
        manager.onItemIDsMerged(Map.of(B, A)); // B merges into A: legs [2 A, 1 C]
        IndexDefinition now = indices.get(d.id);
        if (now == null || now.legs().size() != 2 || now.legOf(A) < 0 || now.legs().get(now.legOf(A)).quantity() != 2)
            return fail("quantities of merged legs must add up");
        p = pos(nr, d);
        if (p.units != units || p.legSize[now.legOf(A)] != 2 * units) return fail("the position does not follow: " + p.legSize[now.legOf(A)] + " for " + units);

        // quantities that sum to 0 remove the leg; opposite leg positions net each other
        IndexDefinition z = create("Zero", LEV, new Leg(A, 1), new Leg(B, -1), new Leg(C, 1));
        int nr2 = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr2, z.id, 2L * scale, false, 1, null);
        step(4);
        manager.onItemIDsMerged(Map.of(B, A));
        IndexDefinition zn = indices.get(z.id);
        if (zn == null || zn.legs().size() != 1 || zn.legOf(C) < 0) return fail("a leg whose quantity sums to 0 must go");
        IndexPosition zp = pos(nr2, z);
        if (zp.legSize.length != 1 || zp.legSize[0] != zp.units) return fail("the remaining leg does not match the position");

        // no positive leg left: retired
        IndexDefinition r = create("Retire", LEV, new Leg(A, 1), new Leg(B, -1));
        manager.onItemIDsMerged(Map.of(B, A));
        if (indices.get(r.id) != null) return fail("an index without a positive leg must be retired");
        return pass("legs follow the merge: quantities add up, a sum of 0 removes the leg, no positive leg retires the index");
    }

    private TestResult test_stopLoss(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Stop", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        long price = indices.price(d);
        if (indices.setStopLoss(nr, d.id, price - 1000000, false) != Result.INVALID_PRICE) return fail("a stop beyond the liquidation price was accepted");
        if (indices.setStopLoss(nr, d.id, price - 1000, false) != Result.SUCCESS) return fail("a valid stop was refused");
        mA.test_setCurrentMarketPrice(PRICE * 9 / 10);
        mB.test_setCurrentMarketPrice(PRICE * 9 / 10);
        step(8);
        p = pos(nr, d);
        if (p != null && p.units != 0) return fail("the stop loss did not close the position, units " + p.units);
        return pass("a stop loss on the index price closes all legs together");
    }

    /** SM-499 / SM-498: a leg in maintenance: the stop loss closes the index at the last prices, the take profit waits; a stop past the price closes at once. */
    private TestResult test_closedStopLoss(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("ClosedStop", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        long price = indices.price(d);
        if (indices.setStopLoss(nr, d.id, price + 100, false) != Result.SUCCESS) return fail("a stop past the price was refused");
        step(6);
        if (p.units != 0) return fail("a stop past the price did not close, units " + p.units);
        resetMarkets(true);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no second position opened");
        price = indices.price(d);
        if (indices.setStopLoss(nr, d.id, price - 1000, false) != Result.SUCCESS) return fail("stop loss refused");
        if (indices.placeTakeProfit(nr, d.id, p.units, price + 5000) != Result.SUCCESS) return fail("take profit refused");
        mB.setMaintenance(true);
        try
        {
            step(2);
            movePrices(PRICE * 13 / 10); // through the take profit: waits
            step(4);
            if (p.units <= 0 || p.orders.size() != 1) return fail("the take profit acted while closed, units " + p.units);
            movePrices(PRICE * 9 / 10); // through the stop loss: closed at the last prices, no order
            step(4);
            if (p.units != 0 || p.hasPending()) return fail("the stop loss did not close in maintenance, units " + p.units);
            if (!p.orders.isEmpty() || p.stopLossSet) return fail("orders / stop loss left after the close");
        }
        finally { mB.setMaintenance(false); }
        return pass("in maintenance a stop loss closes the index at the last prices without an order, a take profit waits");
    }

    /** SM-538: with one leg market closed no stop loss can be set or changed; an older one stays and can be removed. */
    private TestResult test_closedLegStopLoss(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("ClosedLeg", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        long units = p.units;
        long old = indices.price(d) - 2000;
        if (indices.setStopLoss(nr, d.id, old, false) != Result.SUCCESS) return fail("stop refused with all legs open");
        mB.setMaintenance(true);
        try
        {
            long price = indices.price(d);
            if (indices.setStopLoss(nr, d.id, price + 100, false) != Result.MARKET_CLOSED) return fail("a reached stop was accepted with a closed leg");
            if (indices.setStopLoss(nr, d.id, price - 1000, false) != Result.MARKET_CLOSED) return fail("a new stop was accepted with a closed leg");
            // push the open leg up, then a stop just below the new index price
            mA.test_setCurrentMarketPrice(PRICE * 11 / 10);
            mA.test_resetVirtualOrderBookVolume();
            if (indices.setStopLoss(nr, d.id, indices.price(d) - 1, false) != Result.MARKET_CLOSED) return fail("a stop under a pushed price was accepted");
            step(2);
            if (p.units != units || !p.stopLossSet || p.stopLoss != old) return fail("position or old stop changed: " + p.units + " / " + p.stopLoss);
            if (indices.setStopLoss(nr, d.id, 0, true) != Result.SUCCESS || p.stopLossSet) return fail("stop not removed with a closed leg");
        }
        finally { mB.setMaintenance(false); }
        if (indices.setStopLoss(nr, d.id, indices.price(d) - 1000, false) != Result.SUCCESS) return fail("stop refused after the leg opened again");
        return pass("with a closed leg a stop loss can only be removed; it is accepted again once all legs are open");
    }

    /**
     * SM-502: an index with a short leg (A - 3 x B) has a negative price. A buy limit below it waits, a take profit and a
     * stop loss at negative prices are accepted, a queued order can be changed to another negative price, and the stop
     * loss fires only once the price has fallen to it.
     */
    private TestResult test_negativePrice(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Negative", LEV, new Leg(A, 1), new Leg(B, -3));
        int nr = account(accounts, 1_000_000);
        long price = indices.price(d); // PRICE - 3 x PRICE = -2 x PRICE
        if (price >= 0) return fail("the index price " + price + " is not negative");
        // a buy limit below the price waits, it must not fill
        if (indices.placeLimitEntry(nr, d.id, scale, price - 5000, false, 1) != Result.SUCCESS) return fail("a negative limit entry was refused");
        step(6);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units != 0 || p.orders.size() != 1) return fail("the buy limit below the price did not wait, units " + (p == null ? -1 : p.units));
        // change it to a price above the index price: it fills
        if (indices.changeOrder(nr, d.id, p.orders.get(0).id, scale, price + 5000) != Result.SUCCESS) return fail("changing the entry was refused");
        step(6);
        p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("the buy limit above the price did not fill");
        price = indices.price(d);
        // take profit and stop loss at negative prices
        long tpPrice = price + 3000;
        if (indices.placeTakeProfit(nr, d.id, p.units, tpPrice) != Result.SUCCESS) return fail("a negative take profit was refused");
        IndexPosition.Resting tp = p.orders.get(0);
        if (indices.changeOrder(nr, d.id, tp.id, p.units, tpPrice + 1000) != Result.SUCCESS) return fail("changing the take profit was refused");
        if (p.orders.size() != 1 || p.orders.get(0).price != tpPrice + 1000 || p.orders.get(0).price >= 0) return fail("the take profit did not move to the new negative price");
        long sl = price - 1000;
        if (indices.setStopLoss(nr, d.id, sl, false) != Result.SUCCESS) return fail("a negative stop loss was refused");
        step(8);
        if (p.units <= 0 || !p.stopLossSet) return fail("the stop loss fired before the price reached it, units " + p.units);
        // the price falls through the stop loss (leg B up): it fires
        mB.test_setCurrentMarketPrice(PRICE * 11 / 10);
        mB.test_resetVirtualOrderBookVolume();
        step(8);
        if (p.units != 0) return fail("the stop loss did not fire once the price reached it, units " + p.units);
        return pass("an index with a negative price: a buy limit below waits, take profit and stop loss accept negative prices, the stop loss fires only when reached");
    }

    private TestResult test_limitEntry(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Lim", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        long price = indices.price(d); // 2 x PRICE
        long reserve = net.kroia.stockmarket.investment.InvestmentMath.requiredMargin(2L * PRICE * 2, 2);
        if (indices.placeLimitEntry(nr, d.id, 2L * scale, price - 1000, false, 2) != Result.SUCCESS) return fail("limit entry refused");
        IndexPosition p = pos(nr, d);
        if (p == null || p.orders.size() != 1 || p.orders.get(0).reserve != reserve) return fail("reserve " + (p == null ? -1 : p.orders.get(0).reserve) + " expected " + reserve);
        if (manager.snapshot(nr).indexPositions().get(0).orders().size() != 1) return fail("the order is not in the snapshot");
        if (indices.placeLimitEntry(nr, d.id, -scale, price, false, 2) != Result.WRONG_DIRECTION) return fail("an entry against the queued ones was accepted");
        step(3);
        if (p.units != 0) return fail("filled above the limit price");
        // queued entries count against the open-interest cap (getOpenInterest reports positions only)
        manager.setMarketSettings(A, null, null, 2); // A: at most 2 items per side, all taken by the queued entry
        if (indices.placeLimitEntry(nr, d.id, scale, price - 1000, false, 2) != Result.OPEN_INTEREST_LIMIT)
            return fail("the queued entry does not count against the open-interest cap");
        manager.setMarketSettings(A, null, null, -1);
        movePrices(PRICE * 9 / 10);
        step(6);
        if (p.units <= 0) return fail("the limit entry did not fill when the price was reached");
        if (p.legSize[0] != p.legSize[1]) return fail("proportions broken");
        if (p.grossEntry() > 2L * PRICE * 2) return fail("filled more than the order");
        if (p.orders.isEmpty()) { if (p.units != 2L * scale) return fail("order gone but not filled completely"); }
        else
        {
            if (p.orders.get(0).units != 2L * scale - p.units) return fail("the rest is not what was left: " + p.orders.get(0).units);
            long id = p.orders.get(0).id;
            if (indices.cancelOrder(nr, d.id, id) != Result.SUCCESS) return fail("cancel refused");
            if (!p.orders.isEmpty()) return fail("cancel left the order");
        }
        return pass("a queued entry reserves margin, waits above its limit, fills through the walk (partially keeps the rest) and cancels");
    }

    private TestResult test_limitShort(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Short", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 100_000);
        long price = indices.price(d);
        if (indices.placeLimitEntry(nr, d.id, 3L * scale, price + 100_000, true, 10) != Result.NOT_ENOUGH_MONEY) return fail("a reserve beyond the pool was accepted");
        if (indices.placeLimitEntry(nr, d.id, 3L * scale, price + 100_000, false, 10) != Result.SUCCESS) return fail("entry refused");
        IndexPosition p = pos(nr, d);
        manager.transfer(nr, InvestmentManager.TransferKind.MAIN_TO_BANK, null, 99_000, null); // free money is gone before the fill
        step(6);
        if (!p.orders.isEmpty()) return fail("the rest was not cancelled when the money was short");
        if (p.grossEntry() > 10_000 * 10) return fail("filled beyond the free money");
        return pass("at fill the free money is checked again: what it covers fills, the rest is cancelled");
    }

    private TestResult test_takeProfit(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("TP", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        long units = p.units;
        if (indices.placeTakeProfit(nr, d.id, units + scale, 2 * PRICE + 5000) != Result.EXCEEDS_POSITION) return fail("a take profit larger than the position was accepted");
        if (indices.placeTakeProfit(nr, d.id, units, 2 * PRICE + 5000) != Result.SUCCESS) return fail("take profit refused");
        if (indices.placeTakeProfit(nr, d.id, scale, 2 * PRICE + 6000) != Result.EXCEEDS_POSITION) return fail("take profits beyond the position together");
        step(2);
        if (p.units != units) return fail("filled below its limit");
        // a manual partial close trims the take profit to what is left
        indices.placeMarketOrder(nr, d.id, -units / 2, false, 1, null);
        step(4);
        if (p.orders.size() != 1 || Math.abs(p.orders.get(0).units) > p.units) return fail("the take profit was not trimmed to the position");
        movePrices(PRICE * 13 / 10);
        step(8);
        if (p.units != 0 || !p.orders.isEmpty()) return fail("the take profit did not close the position: units " + p.units + " orders " + p.orders.size());
        return pass("a take profit fills at its limit through the walk, is reduce-only and shrinks with the position");
    }

    private TestResult test_queuedLifecycle(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Life", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        long price = indices.price(d);
        indices.placeLimitEntry(nr, d.id, scale, price - 1000, false, 2);
        manager.save();
        manager.test_reload();
        IndexPosition p = pos(nr, d);
        if (p == null || p.orders.size() != 1 || p.orders.get(0).units != scale) return fail("the queued order did not survive save and load");
        manager.getAccount(nr).locked = true;
        boolean refused = indices.cancelOrder(nr, d.id, p.orders.get(0).id) == Result.ACCOUNT_LOCKED;
        manager.getAccount(nr).locked = false;
        if (!refused) return fail("the account lock was ignored");
        indices.retire(d.id, "test");
        createdIndices.remove((Integer) d.id);
        if (!manager.getAccount(nr).indices.isEmpty()) return fail("retire left the queued order");
        return pass("queued orders persist, follow the account lock and go with a retired index");
    }

    private InvestmentHistory.Page page(int nr, InvestmentHistory.PageKind kind) throws Exception
    {
        return manager.historyPage(nr, kind, 0, 100, false).get(30, TimeUnit.SECONDS);
    }

    private TestResult test_history(List<Integer> accounts) throws Exception
    {
        resetMarkets(true);
        IndexDefinition d = create("Hist", LEV, new Leg(A, 1), new Leg(B, 1));
        net.kroia.banksystem.util.ItemID key = IndexTrading.key(d.id);
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        if (pos(nr, d) == null || pos(nr, d).units <= 0) return fail("no position opened");
        mA.test_setCurrentMarketPrice(PRICE * 11 / 10);
        step(1);
        indices.closePosition(nr, d.id, null);
        step(6);
        manager.test_recordProfits(nr, System.currentTimeMillis() + 1000);
        var closed = page(nr, InvestmentHistory.PageKind.CLOSED).closed();
        if (closed.size() != 1 || !closed.get(0).item().equals(key)) return fail("closed rows: " + closed.size());
        if (closed.get(0).profit() != pos(nr, d).realizedProfit) return fail("closed profit " + closed.get(0).profit() + " vs " + pos(nr, d).realizedProfit);
        if (closed.get(0).largestSize() <= 0 || closed.get(0).endedBy() != InvestmentHistory.Cause.PLAYER) return fail("closed row content");
        var fills = page(nr, InvestmentHistory.PageKind.FILLS).fills();
        if (fills.size() < 2 || fills.stream().anyMatch(f -> !f.item().equals(key))) return fail("fill rows: " + fills.size());
        var events = page(nr, InvestmentHistory.PageKind.EVENTS).events();
        if (events.stream().noneMatch(e -> e.item().equals(key) && e.text().equals("Hist"))) return fail("no event names the index");
        events.forEach(e -> e.describe()); // every event must be describable (no crash on the index key)
        var stats = manager.statistics(nr, 0, Long.MAX_VALUE).get(30, TimeUnit.SECONDS);
        var row = stats.items().stream().filter(r -> r.item().equals(key)).findFirst().orElse(null);
        if (row == null || row.trades() != 1 || row.realized() != closed.get(0).profit()) return fail("statistics row of the index missing or wrong");
        if (!stats.series().containsKey(key) || stats.series().get(key).isEmpty()) return fail("no profit series for the index");
        return pass("an index trade writes fill rows, one closed row, events with the index name, statistics and a profit series under its key");
    }

    private TestResult test_historyLiquidation(List<Integer> accounts) throws Exception
    {
        resetMarkets(true);
        IndexDefinition d = create("HLiq", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 100_000);
        indices.transferIsolated(nr, d.id, true, 10_000);
        indices.placeMarketOrder(nr, d.id, 1000L * scale, true, 10, null);
        step(4);
        mA.test_setCurrentMarketPrice(PRICE / 2);
        mB.test_setCurrentMarketPrice(PRICE / 2);
        step(14);
        var closed = page(nr, InvestmentHistory.PageKind.CLOSED).closed();
        if (closed.isEmpty() || closed.get(0).endedBy() != InvestmentHistory.Cause.LIQUIDATION) return fail("no liquidation row");
        var events = page(nr, InvestmentHistory.PageKind.EVENTS).events();
        if (events.stream().noneMatch(e -> e.kind() == InvestmentHistory.EventKind.LIQUIDATED && e.text().equals("HLiq"))) return fail("no LIQUIDATED event of the index");
        return pass("a liquidated index writes the liquidation row and the translated event with its name");
    }

    private TestResult test_adminActions(List<Integer> accounts) throws Exception
    {
        resetMarkets(true);
        IndexDefinition d = create("Adm", LEV, new Leg(A, 1), new Leg(B, 1));
        net.kroia.banksystem.util.ItemID key = IndexTrading.key(d.id);
        int nr = account(accounts, 1_000_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, false, 1, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        indices.placeTakeProfit(nr, d.id, scale, 3 * PRICE);
        long orderId = p.orders.get(0).id;
        java.util.UUID admin = java.util.UUID.randomUUID();
        long rev = manager.getAccount(nr).revision;
        var lock = InvestmentAdminAction.of(InvestmentAdminAction.Kind.LOCK_ITEM, key, 0, 0, true);
        var cancel = InvestmentAdminAction.of(InvestmentAdminAction.Kind.CANCEL_ORDER, key, orderId, 0, false);
        if (manager.applyAdminActions(nr, rev, List.of(lock, cancel), admin, "adm467") != InvestmentManager.AdminResult.OK) return fail("lock and cancel refused");
        if (!p.locked || !p.orders.isEmpty()) return fail("lock or cancel did not apply");
        if (indices.placeMarketOrder(nr, d.id, scale, false, 1, null) != Result.ITEM_LOCKED) return fail("a locked index position accepted an order");
        var bad = InvestmentAdminAction.of(InvestmentAdminAction.Kind.CANCEL_ORDER, key, 999, 0, false);
        if (manager.applyAdminActions(nr, manager.getAccount(nr).revision, List.of(bad), admin, "adm467") != InvestmentManager.AdminResult.INVALID) return fail("an unknown order was accepted");
        var close = InvestmentAdminAction.of(InvestmentAdminAction.Kind.CLOSE_POSITION, key, 0, 0, false);
        if (manager.applyAdminActions(nr, manager.getAccount(nr).revision, List.of(close), admin, "adm467") != InvestmentManager.AdminResult.OK) return fail("close refused");
        if (pos(nr, d) != null && pos(nr, d).units != 0) return fail("the admin close left a position");
        var closed = page(nr, InvestmentHistory.PageKind.CLOSED).closed();
        if (closed.isEmpty() || closed.get(0).endedBy() != InvestmentHistory.Cause.ADMIN) return fail("no admin close row");
        var ev = page(nr, InvestmentHistory.PageKind.EVENTS).events();
        if (ev.stream().noneMatch(e -> e.kind() == InvestmentHistory.EventKind.ADMIN_CLOSE && e.text().equals("Adm|adm467"))) return fail("no ADMIN_CLOSE event naming index and admin");
        ev.forEach(e -> e.describe());
        return pass("admin lock, cancel and close work on an index position, ledgered like the item actions");
    }

    private TestResult test_requests(List<Integer> accounts) throws Exception
    {
        resetMarkets(true);
        IndexDefinition d = create("Req", LEV, new Leg(A, 1), new Leg(B, 1));
        var list = new IndexListRequest();
        var all = list.handleOnMasterServer(ItemID.INVALID_ID, "", null).get(30, TimeUnit.SECONDS);
        if (all.stream().noneMatch(i -> i.def().id == d.id && i.priceKnown() && i.price() == 2 * PRICE)) return fail("the list lacks the index or its price");
        var withC = list.handleOnMasterServer(C, "", null).get(30, TimeUnit.SECONDS);
        if (withC.stream().anyMatch(i -> i.def().id == d.id)) return fail("the containing filter returned an index without that item");
        var withA = list.handleOnMasterServer(A, "", null).get(30, TimeUnit.SECONDS);
        if (withA.stream().noneMatch(i -> i.def().id == d.id)) return fail("the containing filter lost the index");

        UUID player = fixture.createUser("idx462");
        var markets = backend.MARKET_MANAGER.getSync();
        var serverMarkets = backend.MARKET_MANAGER.getServerMarketManager();
        serverMarkets.onPlayerJoin(player, "idx462");
        var admin = new IndexAdminRequest();
        var create = new IndexAdminRequest.InputData(IndexAdminRequest.Kind.CREATE, 0, "ReqNew", "", List.of(1, 2),
                List.of(new Leg(A, 1), new Leg(C, 1)), false);
        try {
            markets.setStockmarketAdminMode(player, false);
            if (admin.handleOnMasterServer(create, "", player).get(30, TimeUnit.SECONDS).success()) return fail("a non-admin created an index");
            if (admin.handleOnMasterServer(create, "", null).get(30, TimeUnit.SECONDS).success()) return fail("no sender created an index");
            markets.setStockmarketAdminMode(player, true);
            var out = admin.handleOnMasterServer(create, "", player).get(30, TimeUnit.SECONDS);
            if (!out.success()) return fail("the admin was refused: " + out.problem());
            createdIndices.add(out.indexId());
            var edit = new IndexAdminRequest.InputData(IndexAdminRequest.Kind.EDIT, out.indexId(), "ReqNew2", "i", List.of(), List.of(), false);
            if (!admin.handleOnMasterServer(edit, "", player).get(30, TimeUnit.SECONDS).success()) return fail("edit refused");
            if (!"ReqNew2".equals(indices.get(out.indexId()).name)) return fail("the edit did not apply");
            var retire = new IndexAdminRequest.InputData(IndexAdminRequest.Kind.RETIRE, out.indexId(), "", "", List.of(), List.of(), false);
            if (!admin.handleOnMasterServer(retire, "", player).get(30, TimeUnit.SECONDS).success()) return fail("retire refused");
            createdIndices.remove((Integer) out.indexId());
            if (indices.get(out.indexId()) != null) return fail("retire did not apply");
        } finally {
            markets.setStockmarketAdminMode(player, false);
            serverMarkets.removeUser(player);
        }
        return pass("every player reads the list; only a StockMarket admin creates, edits and retires");
    }

    /** Money, sizes and margin settings of an account with a position in item A and in index {@code d}. */
    private String fingerprint(int nr, IndexDefinition d)
    {
        InvestmentAccount a = manager.getAccount(nr);
        InvestmentAccount.ItemState s = a.items.get(A);
        IndexPosition p = a.indices.get(d.id);
        return "main=" + a.mainBalance + " paidIn=" + a.paidIn
                + " item[size=" + s.size + " entry=" + s.entryValue + " pool=" + s.isolatedBalance + " lev=" + s.leverage
                + " iso=" + s.isolated + " sl=" + s.stopLoss + " realized=" + s.realizedProfit + "]"
                + " index[units=" + p.units + " legs=" + java.util.Arrays.toString(p.legSize) + " entry=" + java.util.Arrays.toString(p.legEntry)
                + " pool=" + p.isolatedBalance + " lev=" + p.leverage + " iso=" + p.isolated + " sl=" + p.stopLossSet + ":" + p.stopLoss
                + " realized=" + p.realizedProfit + "]"
                + " market[realized=" + manager.getRealizedProfit(A) + " shortfall=" + manager.getShortfall(A)
                + " oiA=" + java.util.Arrays.toString(manager.getOpenInterest(A)) + " oiB=" + java.util.Arrays.toString(manager.getOpenInterest(B)) + "]";
    }

    private TestResult test_positionsSaveLoad(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Persist", LEV, new Leg(A, 1), new Leg(B, 2));
        int nr = account(accounts, 1_000_000);
        manager.transfer(nr, InvestmentManager.TransferKind.MAIN_TO_ISOLATED, A, 50_000, null);
        manager.placeMarketOrder(nr, A, 4L * scale, true, 2, null);
        step(2);
        manager.placeMarketOrder(nr, A, -scale, true, 2, null); // realizes a part
        step(2);
        if (manager.setStopLoss(nr, A, 5000) != Result.SUCCESS) return fail("item stop loss refused");
        indices.transferIsolated(nr, d.id, true, 100_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, true, 3, null);
        step(4);
        if (indices.setStopLoss(nr, d.id, 1000, false) != Result.SUCCESS) return fail("index stop loss refused");
        InvestmentAccount a = manager.getAccount(nr);
        if (a.items.get(A) == null || a.items.get(A).size != 3L * scale || pos(nr, d) == null || pos(nr, d).units <= 0)
            return fail("setup: positions not opened");
        String before = fingerprint(nr, d);
        if (!manager.save()) return fail("save failed");
        a.mainBalance = 0; // whatever is not read from the file again stays wrong
        a.items.clear();
        a.indices.clear();
        if (!manager.test_reload()) return fail("load failed");
        return assertEquals("state after save and load", before, fingerprint(nr, d));
    }

    private TestResult test_wrongItemLeg(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Frozen", LEV, new Leg(A, 1), new Leg(B, 1));
        int nr = account(accounts, 1_000_000);
        indices.transferIsolated(nr, d.id, true, 50_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, true, 2, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        if (indices.setStopLoss(nr, d.id, 15_000, false) != Result.SUCCESS) return fail("stop loss refused");
        long units = p.units, pool = p.isolatedBalance, main = manager.getAccount(nr).mainBalance;
        var smm = backend.MARKET_MANAGER.getServerMarketManager();
        var live = smm.test_getMarkets();
        try {
            net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
            mB.save(tag);
            tag.put("item", net.kroia.banksystem.util.ItemStackNbt.save(new ItemStack(Items.STICK),
                    TestFixture.registryAccess(), new net.minecraft.nbt.CompoundTag()));
            ServerMarket wrong = new ServerMarket(B);
            wrong.load(tag);
            if (!wrong.hasWrongItem()) return fail("setup: leg B is not a wrong-item market");
            var swapped = new java.util.HashMap<>(live);
            swapped.put(B, wrong);
            smm.test_setMarkets(swapped);
            mA.test_setCurrentMarketPrice(PRICE * 4 / 10); // index at 14000: past the stop loss
            mA.test_resetVirtualOrderBookVolume();
            for (int i = 0; i < 4; i++) { mA.update(); manager.tick(); }
            p = pos(nr, d);
            if (p == null || p.units != units || p.isolatedBalance != pool || p.liquidating || manager.getAccount(nr).mainBalance != main)
                return fail("closed against a wrong-item leg: " + (p == null ? null : p.units + " / " + p.isolatedBalance));
            if (indices.closePosition(nr, d.id, null) != Result.MARKET_CLOSED) return fail("player close not refused");
        } finally {
            smm.test_setMarkets(live);
        }
        // control: with the item back the same price does close the position
        mA.test_setCurrentMarketPrice(PRICE * 4 / 10); // near 0 the book would have too few bids to close all
        mA.test_resetVirtualOrderBookVolume();
        step(6);
        p = pos(nr, d);
        if (p != null && p.units != 0) return fail("stop loss did not run once the item was back: " + p.units);
        return pass("no automatic or player close while a leg has the wrong item; the stop loss runs afterwards");
    }

    private TestResult test_retireExact(List<Integer> accounts)
    {
        resetMarkets(true);
        IndexDefinition d = create("Exact", LEV, new Leg(A, 1), new Leg(B, 2));
        var currency = backend.MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID();
        int nr = account(accounts, 500_000);
        indices.transferIsolated(nr, d.id, true, 200_000);
        indices.placeMarketOrder(nr, d.id, 2L * scale, true, 2, null);
        step(4);
        IndexPosition p = pos(nr, d);
        if (p == null || p.units <= 0) return fail("no position opened");
        long priceA = PRICE * 11 / 10, priceB = PRICE * 97 / 100;
        mA.test_setCurrentMarketPrice(priceA);
        mB.test_setCurrentMarketPrice(priceB);
        long gainA = net.kroia.stockmarket.investment.InvestmentMath.unrealized(p.legSize[d.legOf(A)], p.legEntry[d.legOf(A)], priceA, scale);
        long gainB = net.kroia.stockmarket.investment.InvestmentMath.unrealized(p.legSize[d.legOf(B)], p.legEntry[d.legOf(B)], priceB, scale);
        long expected = manager.getAccount(nr).mainBalance + p.isolatedBalance + gainA + gainB;
        long resultA = manager.getRealizedProfit(A), resultB = manager.getRealizedProfit(B);
        var account = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(nr);
        long bankBefore = account.getBank(currency).getTotalBalance();
        if (!indices.retire(d.id, "test")) return fail("retire refused");
        createdIndices.remove((Integer) d.id);
        long main = manager.getAccount(nr).mainBalance;
        if (main != expected) return fail("main " + main + " expected " + expected);
        if (manager.getRealizedProfit(A) - resultA != gainA || manager.getRealizedProfit(B) - resultB != gainB)
            return fail("leg markets booked " + (manager.getRealizedProfit(A) - resultA) + " / " + (manager.getRealizedProfit(B) - resultB)
                    + " instead of " + gainA + " / " + gainB);
        if (!manager.closeAccount(nr, "test")) return fail("payout refused");
        return assertEquals("bank after payout", bankBefore + expected, account.getBank(currency).getTotalBalance());
    }
}
