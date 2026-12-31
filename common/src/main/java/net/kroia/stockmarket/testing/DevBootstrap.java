package net.kroia.stockmarket.testing;

import dev.architectury.event.events.common.CommandRegistrationEvent;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.testkit.TestCommandRegistration;
import net.kroia.testkit.TestRegistry;
import net.kroia.testkit.TestSuite;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.minecraft.command.StockMarketCommands;
import net.kroia.stockmarket.testing.tests.*;

/**
 * The only way release code reaches dev-only server code (unit tests, test commands).
 * <p>
 * Release builds ({@code enable_dev_features=false} in gradle.properties) do not compile the
 * {@code testing} package at all, so this class does not exist there. {@link StockMarketMod}
 * detects it and {@code StockMarketModBackend} calls it reflectively, which keeps release code
 * compiling without it. The client-only {@link DevTestScreen} is opened separately so this class
 * never touches client classes.
 */
public final class DevBootstrap {
    private DevBootstrap() {}

    /** Called once from {@code StockMarketModBackend} during mod setup: registers the test commands. */
    public static void init() {
        AsynchronousRequestResponseSystem.register(FixtureTestRequest.INSTANCE); // BS-269: test-only fixture steps from a trusted slave
        CommandRegistrationEvent.EVENT.register((dispatcher, registryAccess, environment) ->
                TestCommandRegistration.register(dispatcher, "stockmarket", "StockMarket", "stockmarket",
                        StockMarketCommands.isSlaveServer()));
        // TK-3: GUI suites run on the game client only; a dedicated server must never load their client classes.
        if (dev.architectury.platform.Platform.getEnvironment() == dev.architectury.utils.Env.CLIENT) {
            TestRegistry.register(new TradeScreenGuiTestSuite());
            TestRegistry.register(new InvestmentScreenGuiTestSuite()); // SM-440: investment trade view
            TestRegistry.register(new net.kroia.stockmarket.testing.tests.InvestmentQuestionGuiTestSuite()); // SM-550
            TestRegistry.register(new ScreenTradeClientScenarioSuite()); // SM-352: client part of the two-client trade scenario
            TestRegistry.register(new net.kroia.stockmarket.testing.tests.WrongItemMarketGuiTestSuite()); // SM-256
            TestRegistry.register(new net.kroia.stockmarket.testing.tests.SettingsScreensGuiTestSuite()); // SM-550/551
            TestRegistry.register(new SmallWindowGuiTestSuite()); // SM-559
            // documentation pictures (opt-in, --only); 1.21.1 only, see registerIfPresent
            registerIfPresent("DocsScreenshotSuite"); // SM-358: documentation screenshots
            registerIfPresent("DocsWorldShotsSuite"); // SM-361: in-world documentation shots
            registerIfPresent("DocsDiscordFeedSuite"); // SM-359: posts the Discord feed example of the docs
            registerIfPresent("DocsPluginShotSuite"); // SM-361: example plugin picture of the developer docs
            registerIfPresent("DocsInvestmentShotsSuite"); // SM-444: 2.4.0 documentation shots
        }
    }

    /**
     * SM-371: registers a suite of {@code net.kroia.stockmarket.testing.tests} by its class name. The documentation
     * picture suites ({@code Docs*Suite}) use 1.21.1 client APIs and are compiled only on 1.21.1 (common/build.gradle
     * leaves them out on the port branches), so a missing class is skipped.
     *
     * @param simpleName class name of the suite, without the package
     */
    private static void registerIfPresent(String simpleName) {
        try {
            TestRegistry.register((TestSuite) Class.forName("net.kroia.stockmarket.testing.tests." + simpleName)
                    .getDeclaredConstructor().newInstance());
        } catch (ClassNotFoundException e) {
            // not compiled on this branch
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot create test suite " + simpleName, e);
        }
    }

    /**
     * Called on every server setup (after BankSystem is ready): hands the server instances to the
     * test suites and registers them.
     *
     * @param instances the server instances of the starting server
     * @param isMaster  whether this server is the master; the master-only suites get the instances only then
     */
    public static void onServerSetup(StockMarketModBackend.ServerInstances instances, boolean isMaster) {
        if (!TestRegistry.ENABLE_TESTS) {
            return;
        }
        MarketIntegrationTestSuite.setBackend(instances);
        InterMarketExecutorTestSuite.setBackend(instances);
        MarketVisibilityTestSuite.setBackend(instances); // T-237: runs on master and slave
        WebInterfaceTestSuite.setBackend(instances); // SM-347: master tests + the slave check
        UserTestSuite.setBackend(instances); // SM-266/SM-287 admin command gate; master tests skip on a slave (no sync manager)
        net.kroia.stockmarket.testing.tests.StuckMoneyTestSuite.setBackend(instances); // SM-542: master tests + the slave check
        StockMarketTestRegistration.register();
        if (isMaster) {
            MatchingEngineTestSuite.setBackend(instances);
            net.kroia.stockmarket.testing.tests.InvestmentTestSuite.setBackend(instances); // SM-433
            net.kroia.stockmarket.testing.tests.IndexTestSuite.setBackend(instances); // SM-462
            net.kroia.stockmarket.testing.tests.ModContentTestSuite.setBackend(instances); // SM-524
            net.kroia.stockmarket.testing.tests.MarketSeriesTestSuite.setBackend(instances); // SM-450
            OrderbookTestSuite.setBackend(instances);
            CreateOrderRequestTestSuite.setBackend(instances);
            net.kroia.stockmarket.testing.tests.MarketInterfaceLogicTestSuite.setBackend(instances);
            net.kroia.stockmarket.testing.tests.DisplayViewLogicTestSuite.setBackend(instances); // SM-447
            ActiveOrdersRequestTestSuite.setBackend(instances);
            DatabaseTestSuite.setBackend(instances);
            MarketPriceManagerTestSuite.setBackend(instances);
            OrderRecordManagerTestSuite.setBackend(instances);
            ServerMarketTestSuite.setBackend(instances);
            net.kroia.stockmarket.testing.tests.WrongItemMarketTestSuite.setBackend(instances); // SM-256
            net.kroia.stockmarket.testing.tests.SaveSafetyTestSuite.setBackend(instances); // BS-378
            PluginTestSuite.setBackend(instances);
            MarketMergeConsolidationTestSuite.setBackend(instances);
            VillagerTradeRewriteTestSuite.setBackend(instances); // T-243 market-impact test
            NewsHistoryRequestTestSuite.setBackend(instances);
            DiscordIntegrationTestSuite.setBackend(instances);
            PumpDumpDetectorTestSuite.setBackend(instances); // T-192
            AdminFlagSyncLuckPermsTests.setBackend(instances);
            StockMarketLuckPermsRemovedTests.setBackend(instances);
        }
    }
}
