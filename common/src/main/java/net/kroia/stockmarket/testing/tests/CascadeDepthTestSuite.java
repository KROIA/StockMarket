package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.plugin.interaction.IVolumeDistributionCalculator;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentManager.TransferKind;
import net.kroia.stockmarket.pluginsystem.interaction.MarketInterface;
import net.kroia.stockmarket.pluginsystem.plugin.core.cache.MarketCache;
import net.kroia.stockmarket.pluginsystem.plugins.CascadeDepthCalculator;
import net.kroia.stockmarket.pluginsystem.plugins.DefaultOrderbookVolumeDistributionPlugin;
import net.kroia.stockmarket.pluginsystem.plugins.NetFlowPlugin;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SM-437: cascade depth on a fixture market. Open interest from investment accounts reaches the plugins, the
 * default volume plugin's layer adds book depth in the drawn shape (area to the cover limit = open interest), the
 * setting off adds nothing, and NetFlowPlugin measures the deeper book at once instead of after its 1200-tick
 * refresh. Positions are set on scratch accounts inside one test and removed before it returns, so the investment
 * engine never ticks them.
 */
public class CascadeDepthTestSuite extends TestSuite
{
    private static final long BANK_MONEY = 10_000_000;
    private static final double OI_LONG = 32_000, OI_SHORT = 4_500;

    private final TestFixture fixture = new TestFixture("cascade");
    private ServerMarket market;
    private ItemID item;
    private InvestmentManager manager;
    private Boolean enabledBefore;
    private final List<Integer> scratch = new ArrayList<>();

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.CASCADE_DEPTH; }

    @Override
    public void registerTests()
    {
        addTest("openInterest_reachesPlugins", () -> guarded(this::test_openInterest));
        addTest("layer_addsDepthPerShape_centredOnTarget", () -> guarded(this::test_layerShape));
        addTest("settingOff_noExtraDepth", () -> guarded(this::test_settingOff));
        addTest("netFlow_bookMeasureRefreshedOnLayerChange", () -> guarded(this::test_bookRefresh));
    }

    @Override
    public void setup()
    {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend == null || backend.INVESTMENT_MANAGER == null)
            throw new RuntimeException("CascadeDepthTestSuite requires the master backend");
        fixture.setBackend(backend);
        manager = backend.INVESTMENT_MANAGER;
        enabledBefore = backend.SERVER_SETTINGS.INVESTMENT.ENABLED.get();
        backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
        market = (ServerMarket) fixture.createMarket("cascade");
        item = market.getItemID();
    }

    @Override
    public void teardown()
    {
        if (market != null)
        {
            market.test_clearOrderbook();
            market.test_clearIncomingOrderBuffers();
        }
        fixture.cleanup();
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend != null && enabledBefore != null) backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(enabledBefore);
        market = null;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private interface Body { TestResult run() throws Exception; }

    /** Runs a test and always removes the scratch positions, so no open interest leaks into other suites. */
    private TestResult guarded(Body body)
    {
        try { return body.run(); }
        catch (Exception e) { return fail("Exception: " + e); }
        finally { clearPositions(); }
    }

    /** Opens a scratch position of {@code realSize} items (+ long, − short) on the fixture market. */
    private void position(double realSize)
    {
        IServerBankAccount account = fixture.createBankAccount("oi");
        ItemID currency = StockMarketModBackend.getServerInstances().MARKET_MANAGER.getServerMarketManager().getTradingCurrencyID();
        account.createBank(currency, BANK_MONEY);
        int nr = account.getAccountNumber();
        if (manager.transfer(nr, TransferKind.BANK_TO_MAIN, null, 1000, null) != Result.SUCCESS)
            throw new IllegalStateException("deposit failed");
        manager.getAccount(nr).getOrCreate(item, 1).size = MarketManager.convertToRawAmountStatic(realSize);
        scratch.add(nr);
    }

    private void clearPositions()
    {
        for (int nr : scratch)
        {
            var a = manager.getAccount(nr);
            if (a != null && a.items.get(item) != null) a.items.get(item).size = 0;
            manager.test_removeAccount(nr);
        }
        scratch.clear();
    }

    private record Env(MarketCache cache, List<MarketInterface> markets, DefaultOrderbookVolumeDistributionPlugin plugin,
                       CascadeDepthCalculator layer) {}

    /** A plugin cache whose default book holds only the cascade layer of a fresh volume plugin (settings {@code s}). */
    private Env env(DefaultOrderbookVolumeDistributionPlugin.Settings s)
    {
        MarketCache cache = new MarketCache(market);
        List<MarketInterface> markets = List.of(new MarketInterface(cache.getPluginMarket(), cache.getPluginOrderBook()));
        DefaultOrderbookVolumeDistributionPlugin p = new DefaultOrderbookVolumeDistributionPlugin();
        p.setLoggerEnabled(false);
        p.onMarketSubscribed(item);
        p.replaceCustomSettings(item, s);
        // standalone plugins have no market interface, so the layer is registered on the test's book by hand
        CascadeDepthCalculator layer = p.test_getCascadeCalculator(item);
        cache.getPluginOrderBook().registerDefaultVolumeDistributionCalculator(layer);
        return new Env(cache, markets, p, layer);
    }

    private static DefaultOrderbookVolumeDistributionPlugin.Settings defaults()
    {
        return DefaultOrderbookVolumeDistributionPlugin.Settings.createDefault();
    }

    // ── tests ────────────────────────────────────────────────────────────────

    private TestResult test_openInterest()
    {
        MarketCache cache = new MarketCache(market);
        var pm = cache.getPluginMarket();
        if (pm.getOpenInterestLong() != 0 || pm.getOpenInterestShort() != 0)
            return fail("fresh market must have no open interest: " + pm.getOpenInterestLong() + " / " + pm.getOpenInterestShort());
        position(20_000);
        position(12_000);
        position(-OI_SHORT);
        if (Math.abs(pm.getOpenInterestLong() - 32_000) > 1e-6 || Math.abs(pm.getOpenInterestShort() - OI_SHORT) > 1e-6)
            return fail("open interest " + pm.getOpenInterestLong() + " / " + pm.getOpenInterestShort() + ", expected 32000 / 4500");
        clearPositions();
        if (pm.getOpenInterestLong() != 0 || pm.getOpenInterestShort() != 0) return fail("closed positions must drop out");
        return pass("long 32000 (two accounts), short 4500, 0 after closing");
    }

    /**
     * The book's default volume equals density · weight · tick / price at every sampled level, and the summed
     * volume from the centre to the cover limit (−50 %) is the larger open interest.
     */
    private TestResult test_layerShape()
    {
        Env e = env(defaults());
        position(OI_LONG);
        position(-OI_SHORT);
        e.plugin.update(e.markets);
        CascadeDepthCalculator.Shape shape = e.layer.getShape();
        double c = CascadeDepthCalculator.density(OI_LONG, OI_SHORT, shape);
        if (Math.abs(e.layer.getDensity() - c) > c * 1e-9) return fail("density " + e.layer.getDensity() + " != " + c);
        var pm = e.cache.getPluginMarket();
        double expectedCentre = pm.getTargetPrice() > 0 ? pm.getTargetPrice() : pm.getEquilibriumPrice();
        double centre = e.layer.getCentre();
        if (Math.abs(centre - expectedCentre) > 1e-9) return fail("centre " + centre + " != target " + expectedCentre);

        double tick = MarketManager.convertToRealAmountStatic(1);
        for (double f : new double[]{1.0, 0.95, 0.85, 0.7, 0.5, 0.45, 0.3, 1.05, 1.2, 1.6, 2.0, 2.2, 3.0})
        {
            double p = centre * f;
            double want = c * CascadeDepthCalculator.weight(Math.abs(Math.log(f)), shape) * tick / p;
            double got = Math.abs(e.cache.getPluginOrderBook().getDefaultRealVolume(p));
            if (Math.abs(got - want) > Math.max(want * 1e-3, 1e-6))
                return fail(String.format(Locale.ROOT, "at %.2f x centre: book %.6f, shape %.6f", f, got, want));
        }
        long hi = MarketManager.convertToRawAmountStatic(centre), lo = MarketManager.convertToRawAmountStatic(centre / 2);
        double sum = 0;
        for (long raw = hi; raw > lo; raw--)
            sum += Math.abs(e.cache.getPluginOrderBook().getDefaultRealVolume(MarketManager.convertToRealAmountStatic(raw)));
        if (Math.abs(sum - OI_LONG) > OI_LONG * 0.02) return fail("depth from the centre to -50 % is " + sum + ", expected " + OI_LONG);
        return pass(String.format(Locale.ROOT, "centre %.2f, plateau %.0f items per ln, %.0f items to -50 %%", centre, c, sum));
    }

    private TestResult test_settingOff()
    {
        Env e = env(defaults().withCascade(false, 50, 10, 10));
        position(OI_LONG);
        e.plugin.update(e.markets);
        if (e.layer.getDensity() != 0) return fail("off must leave the layer empty, density " + e.layer.getDensity());
        double centre = e.layer.getCentre() > 0 ? e.layer.getCentre() : e.cache.getPluginMarket().getEquilibriumPrice();
        for (double f : new double[]{0.7, 0.5, 1.5, 2.0})
        {
            float v = e.cache.getPluginOrderBook().getDefaultRealVolume(centre * f);
            if (v != 0) return fail("off: book volume " + v + " at " + f + " x centre");
        }
        e.plugin.replaceCustomSettings(item, defaults());
        e.plugin.update(e.markets);
        if (!(e.layer.getDensity() > 0)) return fail("switching on again must build the layer");
        return pass("off -> no depth; on -> layer back");
    }

    /** NetFlowPlugin's book measure follows the layer within one update, not after 1200 ticks. */
    private TestResult test_bookRefresh()
    {
        long originalPrice = market.getCurrentMarketPrice();
        try
        {
            Env e = env(defaults());
            // a flat base book so the measure is positive before the layer exists
            IVolumeDistributionCalculator base = (mp, pick) -> (float) (100 * MarketManager.convertToRealAmountStatic(1) / pick);
            e.cache.getPluginOrderBook().registerDefaultVolumeDistributionCalculator(base);
            NetFlowPlugin flow = new NetFlowPlugin();
            flow.setLoggerEnabled(false);
            flow.onMarketSubscribed(item);
            e.plugin.update(e.markets);
            flow.update(e.markets);
            double before = flow.getBookEFold(item);
            if (!(before > 0)) return fail("no book measure without the layer: " + before);
            position(OI_LONG);
            e.plugin.update(e.markets);
            flow.update(e.markets);
            double with = flow.getBookEFold(item);
            double c = e.layer.getDensity();
            if (!(with > before + c * 0.9)) return fail(String.format(Locale.ROOT,
                    "measure %.0f -> %.0f, the plateau %.0f must show at once", before, with, c));
            clearPositions();
            e.plugin.update(e.markets);
            flow.update(e.markets);
            double after = flow.getBookEFold(item);
            if (Math.abs(after - before) > before * 1e-6) return fail("layer gone, measure " + after + " != " + before);
            return pass(String.format(Locale.ROOT, "measure %.0f -> %.0f -> %.0f items per ln", before, with, after));
        }
        finally
        {
            market.test_setCurrentMarketPrice(originalPrice);
            market.resetNetPlayerItemFlow();
        }
    }
}
