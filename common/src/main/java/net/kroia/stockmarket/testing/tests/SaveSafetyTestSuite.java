package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.data.DataManager;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.RemovedItemReport;
import net.kroia.stockmarket.news.NewsHistory;
import net.kroia.stockmarket.news.NewsRecord;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPreset;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPresetManager;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetManager;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * BS-378: an unreadable save file is never overwritten, and nothing that depends on it changes. SM-541: preset
 * category names are file names. Every test works on a temporary save folder.
 */
public class SaveSafetyTestSuite extends TestSuite {

    private static StockMarketModBackend.ServerInstances backend;

    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        SaveSafetyTestSuite.backend = backend;
    }

    private static final byte[] GARBAGE = "this is not a save file".getBytes();

    private final TestFixture fixture = new TestFixture("SaveSafety");

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.SAVE_SAFETY;
    }

    @Override
    public void registerTests() {
        addTest("damagedMarkets_filesKept_locksKept_investmentsFrozen", () -> guard(this::test_damagedMarkets));
        addTest("damagedPlugins_filesKept", () -> guard(this::test_damagedPlugins));
        addTest("damagedInvestments_fileKept", () -> guard(this::test_damagedInvestments));
        addTest("damagedSettings_fileKept_noMarkets", () -> guard(this::test_damagedSettings));
        addTest("damagedNewsRegistry_fileKept", () -> guard(this::test_damagedRegistry));
        addTest("damagedNewsHistoryChunk_notOverwritten", () -> guard(this::test_damagedHistory));
        addTest("missingFolder_loadsAndSaves", () -> guard(this::test_missingFolder));
        addTest("unreadablePresetFiles_notOverwritten", () -> guard(this::test_unreadablePresets));
        addTest("categoryName_badRefused_normalWorks", () -> guard(this::test_categoryNames));
        addTest("categoryName_oddExisting_staysInFolder", () -> guard(this::test_oddExistingName));
    }

    @Override
    public void setup() {
        fixture.setBackend(backend);
    }

    @Override
    public void teardown() {
        fixture.cleanup();
    }

    private interface Test {
        TestResult run() throws Exception;
    }

    private TestResult guard(Test test) {
        try {
            return test.run();
        } catch (Exception e) {
            backend.LOGGER.error("SaveSafety test failed", e);
            return fail(e.toString());
        }
    }

    private interface Body {
        TestResult run(DataManager temp, Path root, MinecraftServer server) throws Exception;
    }

    /**
     * Runs a test with the backend's DataManager replaced by one that saves into a temp folder, which starts with a
     * copy of the live state. Markets and investments are put back afterwards.
     */
    private TestResult onTempSave(boolean saveLive, Body body) throws Exception {
        MinecraftServer server = UtilitiesPlatform.getServer();
        ServerMarketManager markets = backend.MARKET_MANAGER.getServerMarketManager();
        DataManager real = backend.DATA_MANAGER;
        if (!real.save(server)) return fail("live save failed");
        Map<ItemID, ServerMarket> live = markets.test_getMarkets();
        Path root = Files.createTempDirectory("sm_save_safety");
        try {
            DataManager temp = new DataManager();
            temp.setRelativeSavePath(root); // absolute, so it replaces the world path
            temp.setLevelSavePath(server.getWorldPath(LevelResource.ROOT));
            backend.DATA_MANAGER = temp;
            if (saveLive && !temp.save(server)) return fail("temp save failed");
            return body.run(temp, root, server);
        } finally {
            backend.DATA_MANAGER = real;
            markets.test_setMarkets(live);
            backend.INVESTMENT_MANAGER.test_reload();
            delete(root);
        }
    }

    private TestResult test_damagedMarkets() throws Exception {
        ServerMarket market = (ServerMarket) fixture.createMarket("damaged");
        ItemID id = market.getItemID();
        IServerBankAccount account = fixture.createBankAccount("seller");
        IServerBank bank = account.createBank(id, 500);
        bank.lockAmount(200);
        market.test_setCurrentMarketPrice(100);
        market.getOrderbook().putOrder(new Order(id, Order.Type.LIMIT, -200, 100_000, 0, UUID.randomUUID(), account.getAccountNumber()));
        ServerMarketManager markets = backend.MARKET_MANAGER.getServerMarketManager();
        InvestmentManager investments = backend.INVESTMENT_MANAGER;
        int nr = account.getAccountNumber();

        return onTempSave(true, (temp, root, server) -> {
            Path chunk = root.resolve("MarketManager/markets/chunk_0.nbt");
            byte[] good = Files.readAllBytes(chunk);
            Files.write(chunk, GARBAGE);
            Map<String, String> before = snapshot(root, "MarketManager", "PluginManager", "Investments");

            if (temp.loadTradingData()) return fail("damaged chunk not reported (needs the fixed ModUtilities)");
            if (!temp.isMarketsBlocked() || !investments.isLoadBlocked()) return fail("not blocked");
            if (temp.loadFailureNotice() == null) return fail("no admin notice");
            if (markets.getServerMarket(id) != null) return fail("a market is still loaded");
            if (markets.createMarket(id) != null) return fail("a market was created");
            if (temp.loadPluginManager()) return fail("plugins loaded without markets");

            markets.cancelOrdersOfBankAccount(nr);
            markets.cancelAllPlayerOrders();
            markets.cancelBufferedPlayerOrders();
            if (bank.getLockedBalance() != 200) return fail("lock released: " + bank.getLockedBalance());

            if (investments.transfer(nr, InvestmentManager.TransferKind.BANK_TO_MAIN, null, 100, null)
                    != InvestmentManager.Result.DISABLED) return fail("deposit not refused");
            investments.closeAllAccounts("test");
            investments.closeMarketPositions(id, "test");
            investments.tick();
            if (!temp.save(server)) return fail("save failed");
            if (!before.equals(snapshot(root, "MarketManager", "PluginManager", "Investments")))
                return fail("files changed");

            Files.write(chunk, good);
            if (!temp.loadTradingData()) return fail("repaired load failed");
            if (temp.isMarketsBlocked() || investments.isLoadBlocked()) return fail("still blocked");
            ServerMarket loaded = markets.getServerMarket(id);
            if (loaded == null || loaded.getLimitOrders().size() != 1 || bank.getLockedBalance() != 200)
                return fail("order or lock lost");
            Files.delete(chunk);
            if (!temp.save(server) || !Files.exists(chunk)) return fail("not saved after the good load");
            Path world = root.resolve("world");
            Path damaged = Files.createDirectories(world.resolve(DataManager.BASE_PATH).resolve("MarketManager/markets"));
            Files.write(damaged.resolve("chunk_0.nbt"), GARBAGE);
            if (!RemovedItemReport.savedPrices(world).isEmpty()) return fail("prices from a damaged folder");
            return pass("unreadable markets: files, orders and locks kept, saved again after the repair");
        });
    }

    private TestResult test_damagedPlugins() throws Exception {
        return onTempSave(true, (temp, root, server) -> {
            Files.write(root.resolve("PluginManager/plugins/chunk_0.nbt"), GARBAGE);
            Map<String, String> before = snapshot(root, "PluginManager");
            if (temp.loadPluginManager()) return fail("damaged chunk not reported (needs the fixed ModUtilities)");
            if (!temp.save(server)) return fail("save failed");
            return assertTrue("plugin files unchanged", before.equals(snapshot(root, "PluginManager")));
        });
    }

    private TestResult test_damagedInvestments() throws Exception {
        return onTempSave(true, (temp, root, server) -> {
            List<Path> files;
            try (Stream<Path> stream = Files.list(root.resolve("Investments"))) {
                files = stream.toList();
            }
            for (Path file : files) Files.write(file, GARBAGE);
            Map<String, String> before = snapshot(root, "Investments");
            if (temp.loadTradingData()) return fail("load not reported as failed");
            if (temp.isMarketsBlocked() || !backend.INVESTMENT_MANAGER.isLoadBlocked()) return fail("wrong part blocked");
            backend.INVESTMENT_MANAGER.markDirty();
            backend.INVESTMENT_MANAGER.tick();
            if (!temp.save(server)) return fail("save failed");
            return assertTrue("investment file unchanged", before.equals(snapshot(root, "Investments")));
        });
    }

    private TestResult test_damagedSettings() throws Exception {
        return onTempSave(true, (temp, root, server) -> {
            Path settings = root.resolve("settings.json");
            Files.write(settings, "{ broken".getBytes());
            if (temp.loadSettings()) return fail("load not reported as failed");
            if (temp.loadTradingData()) return fail("markets loaded with unknown currency");
            temp.save(server);
            temp.saveSettingsToFile(server);
            return assertEquals("settings file unchanged", "{ broken", Files.readString(settings));
        });
    }

    private TestResult test_damagedRegistry() throws Exception {
        return onTempSave(true, (temp, root, server) -> {
            Path registry = root.resolve("News/registry.nbt");
            Files.write(registry, GARBAGE);
            temp.loadNews();
            temp.save(server);
            return assertEquals("registry unchanged", new String(GARBAGE), Files.readString(registry));
        });
    }

    private TestResult test_damagedHistory() throws Exception {
        Path dir = Files.createTempDirectory("sm_save_safety_history");
        try {
            Path chunk = dir.resolve("000.nbt");
            Files.write(chunk, GARBAGE);
            NewsHistory history = new NewsHistory();
            history.setDirectory(dir, null);
            history.append(new NewsRecord(1, "event", 1L, 1, Map.of(), Map.of(), List.of(), "shock", 0.1f, "ramp", 1));
            if (!history.isDamaged()) return fail("not reported");
            return assertEquals("chunk unchanged", new String(GARBAGE), Files.readString(chunk));
        } finally {
            delete(dir);
        }
    }

    private TestResult test_missingFolder() throws Exception {
        return onTempSave(false, (temp, root, server) -> {
            if (!temp.loadTradingData()) return fail("fresh world not loaded");
            if (temp.isTradingDataBlocked()) return fail("fresh world blocked");
            if (!temp.save(server)) return fail("save failed");
            return assertTrue("saved", Files.isDirectory(root.resolve("MarketManager/markets")));
        });
    }

    private TestResult test_unreadablePresets() throws Exception {
        Path dir = Files.createTempDirectory("sm_save_safety_presets");
        try {
            Path broken = dir.resolve("Broken.json");
            Files.write(broken, GARBAGE);
            MarketPresetManager presets = new MarketPresetManager();
            presets.loadOrGenerate(dir, null);
            presets.addOrReplaceCategory(category("Broken"), dir);
            presets.addOrReplaceCategory(category("Good"), dir);
            presets.renameCategory("Good", "Broken", dir);
            presets.saveAll(dir);
            if (!presets.getUnreadableFiles().contains("broken.json")) return fail("not listed");

            Path index = Files.createDirectories(dir.resolve("indices")).resolve("Broken.json");
            Files.write(index, GARBAGE);
            IndexPreset preset = new IndexPreset();
            preset.name = "Broken";
            if (IndexPresetManager.save(dir, preset)) return fail("index preset overwrote an unreadable file");
            return assertTrue("files unchanged", new String(GARBAGE).equals(Files.readString(broken))
                    && new String(GARBAGE).equals(Files.readString(index)));
        } finally {
            delete(dir);
        }
    }

    private static MarketPresetCategory category(String name) {
        return new MarketPresetCategory(name, new ArrayList<>());
    }

    private TestResult test_categoryNames() throws Exception {
        Path root = Files.createTempDirectory("sm_save_safety_names");
        try {
            Path dir = Files.createDirectory(root.resolve("presets"));
            MarketPresetManager presets = new MarketPresetManager();
            if (!presets.addOrReplaceCategory(category("Ores"), dir)) return fail("normal name refused");
            for (String bad : new String[]{"../x", "a?b", "a/b", "a\\b", "CON", "com1.x", ".x", "x.", " ", "x".repeat(65)}) {
                if (presets.addOrReplaceCategory(category(bad), dir)) return fail("saved: " + bad);
                if (presets.renameCategory("Ores", bad, dir)) return fail("renamed to: " + bad);
                if (presets.getCategory(bad) != null) return fail("listed: " + bad);
            }
            if (!presets.saveAll(dir)) return fail("save failed");
            try (Stream<Path> files = Files.walk(root)) {
                if (files.filter(Files::isRegularFile).count() != 1) return fail("unexpected files");
            }
            if (!presets.addOrReplaceCategory(category("Erze \u00e4\u00f6\u00fc"), dir)
                    || !presets.renameCategory("Ores", "\u77ff\u77f3", dir)
                    || !presets.renameCategory("\u77ff\u77f3", "\u77ff\u77f3 2", dir)) return fail("unicode name refused");
            return assertTrue("unicode files", Files.exists(dir.resolve("\u77ff\u77f3 2.json"))
                    && Files.exists(dir.resolve("Erze \u00e4\u00f6\u00fc.json")) && !Files.exists(dir.resolve("Ores.json")));
        } finally {
            delete(root);
        }
    }

    /** A loaded file whose JSON name points out of the folder: it can be removed, and nothing outside is touched. */
    private TestResult test_oddExistingName() throws Exception {
        Path root = Files.createTempDirectory("sm_save_safety_odd");
        try {
            Path dir = Files.createDirectory(root.resolve("presets"));
            Path outside = root.resolve("escape.json");
            Files.writeString(outside, "outside");
            Files.writeString(dir.resolve("odd.json"), "{\"category\":\"../escape\",\"presets\":[]}");
            MarketPresetManager presets = new MarketPresetManager();
            presets.loadOrGenerate(dir, null);
            presets.saveAll(dir);
            if (!presets.removeCategory("../escape", dir)) return fail("odd category not removable");
            return assertEquals("outside file", "outside", Files.readString(outside));
        } finally {
            delete(root);
        }
    }

    /** Relative path to content of every file below the given folders. */
    private static Map<String, String> snapshot(Path root, String... folders) throws IOException {
        Map<String, String> out = new TreeMap<>();
        for (String folder : folders) {
            if (!Files.exists(root.resolve(folder))) continue;
            try (Stream<Path> files = Files.walk(root.resolve(folder))) {
                for (Path file : files.filter(Files::isRegularFile).toList())
                    out.put(root.relativize(file).toString(), java.util.Arrays.toString(Files.readAllBytes(file)));
            }
        }
        return out;
    }

    private static void delete(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }
}
