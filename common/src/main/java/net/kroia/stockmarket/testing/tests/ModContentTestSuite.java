package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.news.DefaultNewsEvents;
import net.kroia.stockmarket.news.NewsEventDefinition;
import net.kroia.stockmarket.news.NewsEventLibrary;
import net.kroia.stockmarket.news.ValidationReport;
import net.kroia.stockmarket.pluginsystem.plugins.NewsPlugin;
import net.kroia.stockmarket.stockmarket.market.preset.DefaultPresets;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPreset;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPresetManager;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.stockmarket.util.ModPresence;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * SM-523/SM-524: the shipped content of other mods (market presets, index presets, news events) against the real
 * mods. Checks whatever content mods are installed; skipped when there is none. The run with all of them installed
 * is the one that covers everything.
 */
public class ModContentTestSuite extends TestSuite {

    private static final Pattern ITEM_ID = Pattern.compile("\"item\"\\s*:\\s*\"([a-z0-9_]+:[a-z0-9_/]+)\"");

    private static StockMarketModBackend.ServerInstances backend;

    /** Called by DevBootstrap on the master. */
    public static void setBackend(StockMarketModBackend.ServerInstances b) { backend = b; }

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.MARKET_PRESET;
    }

    /** One installed content mod is enough; naming Create otherwise makes the suite report itself as skipped. */
    @Override
    public List<String> requiredMods() {
        return DefaultPresets.modCategories().stream().anyMatch(m -> ModPresence.isLoaded.test(m.modId()))
                ? List.of() : List.of("create");
    }

    @Override
    public void registerTests() {
        addTest("mod_item_ids_exist", this::test_itemIdsExist);
        addTest("mod_events_load_clean", this::test_eventsLoadClean);
        addTest("mod_markets_indexes_and_news_work", this::test_contentWorks);
        addTest("vinery_wine_sells_as_plain_item", requiresMod("vinery", this::test_vineryWine));
    }

    // ── the content of the installed mods ────────────────────────────────

    private static List<MarketPreset> presets() {
        return DefaultPresets.modCategories().stream().filter(m -> ModPresence.isLoaded.test(m.modId()))
                .flatMap(m -> m.category().getPresets().stream()).toList();
    }

    private static List<IndexPreset> indexes() {
        return IndexPresetManager.modDefaults().stream().filter(p -> ModPresence.allLoaded(p.requiredMods)).toList();
    }

    /** Items by id. Strings instead of ResourceLocation: the same source compiles on every Minecraft version. */
    private static Map<String, Item> registeredItems() {
        Map<String, Item> items = new TreeMap<>();
        for (Item item : BuiltInRegistries.ITEM) items.put(BuiltInRegistries.ITEM.getKey(item).toString(), item);
        return items;
    }

    private static Set<String> itemsOfEvent(String eventId) {
        Set<String> ids = new TreeSet<>();
        Matcher m = ITEM_ID.matcher(DefaultNewsEvents.getDefaultEventText(eventId));
        while (m.find()) ids.add(m.group(1));
        return ids;
    }

    // ── tests ────────────────────────────────────────────────────────────

    /** Every item of the market presets, index presets and news events of the installed mods is registered. */
    private TestResult test_itemIdsExist() {
        Set<String> ids = new TreeSet<>();
        for (MarketPreset preset : presets()) ids.add(preset.getItemId());
        for (IndexPreset index : indexes()) {
            for (IndexPreset.Leg leg : index.legs) ids.add(leg.item);
            ids.add(index.icon.substring("item:".length()));
        }
        for (String id : DefaultNewsEvents.availableEventIds()) ids.addAll(itemsOfEvent(id));
        ids.removeAll(registeredItems().keySet());
        return assertTrue("unknown items: " + ids, ids.isEmpty());
    }

    /** A fresh news folder loads every available event with neither errors nor warnings. */
    private TestResult test_eventsLoadClean() {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_mod_news_test");
            NewsEventLibrary library = new NewsEventLibrary();
            ValidationReport report = library.reload(dir);
            TestResult r = assertTrue("clean: " + report, report.getEntries().isEmpty());
            if (!r.passed()) return r;
            return assertEquals("all available events loaded",
                    DefaultNewsEvents.availableEventIds().size(), library.getDefinitionCount());
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            deleteRecursively(dir);
        }
    }

    /**
     * The whole path with the real mods: a market from every shipped preset (with the preset's price, so the server
     * did add the category), an index from every shipped index preset on these markets, and every shipped event of
     * these mods fires on them. Collects all problems instead of stopping at the first one.
     */
    private TestResult test_contentWorks() {
        if (backend == null || backend.INVESTMENT_MANAGER == null) return pass("checked on the master only");
        TestFixture fixture = new TestFixture("modcontent");
        fixture.setBackend(backend);
        IndexTrading indices = backend.INVESTMENT_MANAGER.indices();
        boolean investmentsBefore = backend.SERVER_SETTINGS.INVESTMENT.ENABLED.get();
        List<Integer> createdIndices = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Path dir = null;
        int fired = 0;
        try {
            backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(true);
            Map<String, Item> registered = registeredItems();
            Map<String, ItemID> markets = new LinkedHashMap<>();

            for (MarketPreset preset : presets()) {
                Item item = registered.get(preset.getItemId());
                MarketPreset active = backend.PRESET_MANAGER.getPreset(preset.getItemId());
                if (item == null || active == null) {
                    problems.add(preset.getItemId() + ": " + (item == null ? "no such item" : "category not added"));
                    continue;
                }
                IServerMarket market = fixture.createMarket(preset.getItemId(), new ItemStack(item));
                markets.put(preset.getItemId(), market.getItemID());
                long expected = MarketManager.convertToRawAmountStatic(active.getDefaultPrice());
                if (market.getCurrentMarketPrice() != expected) {
                    problems.add(preset.getItemId() + ": price " + market.getCurrentMarketPrice() + " instead of " + expected);
                }
            }

            for (IndexPreset index : indexes()) {
                List<IndexDefinition.Leg> legs = new ArrayList<>();
                for (IndexPreset.Leg leg : index.legs) {
                    ItemID id = markets.get(leg.item);
                    if (id == null) problems.add("index " + index.name + ": no market for " + leg.item);
                    else legs.add(new IndexDefinition.Leg(id, leg.quantity));
                }
                IndexTrading.CreateResult r = indices.create("~" + index.name.replace(" ", ""), index.icon, new int[]{1, 2}, legs);
                if (r.problem() != IndexDefinition.Problem.OK) problems.add("index " + index.name + ": " + r.problem());
                else createdIndices.add(r.def().id);
            }

            dir = Files.createTempDirectory("sm_mod_news_fire_test");
            NewsPlugin plugin = new NewsPlugin();
            plugin.test_setLibraryLoaded(true); // never touch the real config folder
            List<String> published = new ArrayList<>();
            plugin.setPublisher(record -> published.add(record.getEventId()));
            plugin.getLibrary().reload(dir);
            for (String id : DefaultNewsEvents.availableEventIds()) {
                if (!DefaultNewsEvents.getDefaultEventText(id).contains("\"requiredMods\"")) continue; // vanilla event
                NewsEventDefinition def = plugin.getLibrary().getDefinition(id);
                if (def == null) {
                    problems.add("event " + id + " not loaded");
                    continue;
                }
                if (def.getUndoesEventId() != null) continue; // a counterpart needs a market that still carries the shift
                Map<ItemID, Float> hit = def.resolveMarkets(markets.values());
                long wanted = itemsOfEvent(id).stream().filter(markets::containsKey).count();
                if (hit.size() != wanted || wanted == 0) problems.add("event " + id + " hits " + hit.size() + " of " + wanted + " markets");
                else if (plugin.activate(def, hit) == null) problems.add("event " + id + " did not fire");
                else fired++;
            }
            if (published.isEmpty()) problems.add("no event was published");
            if (!problems.isEmpty()) return fail(problems.size() + " problems: " + String.join("; ", problems));
            return pass(markets.size() + " markets, " + createdIndices.size() + " indexes, " + fired + " events");
        } catch (Exception e) {
            return fail("Exception: " + e + (problems.isEmpty() ? "" : ", before it: " + problems));
        } finally {
            for (int id : createdIndices) indices.retire(id, "test cleanup");
            backend.SERVER_SETTINGS.INVESTMENT.ENABLED.set(investmentsBefore);
            fixture.cleanup();
            deleteRecursively(dir);
        }
    }

    /**
     * BS-358: a wine that carries a date but has effect level 0 is the plain item of the preset's market and sells
     * there; a wine of a higher level is another item and stays in the bank.
     */
    private TestResult test_vineryWine() {
        if (backend == null) return pass("checked on the master only");
        TestFixture fixture = new TestFixture("vinerywine");
        fixture.setBackend(backend);
        try {
            ItemStack plain = registeredItems().get("vinery:red_wine").getDefaultInstance();
            IServerMarket market = fixture.createMarket("wine", plain);
            ItemID wine = market.getItemID();
            // the plain wine with the fixture's marker, so no live market is touched
            ItemStack bottle = ItemIDManager.getItemIDMap().get(wine).copy();

            ItemStack young = aged(bottle, 1);
            TestResult r = assertFalse("the young bottle carries a date", ItemStack.isSameItemSameComponents(bottle, young));
            if (!r.passed()) return r;
            ItemID youngID = ItemIDManager.getItemID(young);
            r = assertEquals("dated level 0 wine is the market's item", wine, youngID);
            if (!r.passed()) return r;
            // 2 * 144 days = effect level 2 with Vinery's default config
            ItemID oldID = ItemIDManager.registerItemStackServerSide_direct(aged(bottle, 288));
            r = assertTrue("level 2 wine is another item", oldID.isValid() && !oldID.equals(wine));
            if (!r.passed()) return r;

            ItemID money = ItemID.getOrRegisterFromItemStackServerSide_direct(BankSystemItems.MONEY.get().getDefaultInstance());
            long one = backend.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
            IServerBankAccount account = fixture.createBankAccount("seller");
            account.createBank(money, 0);
            account.createBank(youngID, one);
            // only allowed items get a bank; createMarket allowed the plain wine only
            backend.BANK_SYSTEM_API.getServerBankManager().getSync().allowItemID(oldID);
            r = assertTrue("level 2 wine has a bank", account.createBank(oldID, one) != null);
            if (!r.passed()) return r;

            market.test_setDefaultVolumeProviderFunction(price -> 5f);
            market.test_setCurrentMarketPrice(10);
            market.test_clearOrderbook();
            Order sell = new Order(wine, Order.Type.MARKET, -one, market.getCurrentMarketPrice(), 0, UUID.randomUUID(),
                    account.getAccountNumber());
            market.putOrder(sell);
            market.update();

            r = assertTrue("sell order filled: " + sell, sell.isFilled());
            if (!r.passed()) return r;
            r = assertEquals("young wine sold", 0L, account.getBank(wine).getTotalBalance());
            if (!r.passed()) return r;
            r = assertEquals("level 2 wine not sold", one, account.getBank(oldID).getTotalBalance());
            if (!r.passed()) return r;
            return pass("level 0 wine sells on the preset's item, level 2 wine is separate");
        } finally {
            fixture.cleanup();
        }
    }

    /** A copy of {@code wine} aged with Vinery's own setter (Vinery isn't on the compile path). */
    private ItemStack aged(ItemStack wine, int days) {
        ItemStack stack = wine.copy();
        try {
            Class.forName("net.satisfy.vinery.core.wine.WineYears")
                    .getMethod("setWineAgeDays", ItemStack.class, Level.class, int.class)
                    .invoke(null, stack, getServer().overworld(), days);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return stack;
    }

    private static void deleteRecursively(Path dir) {
        if (dir == null) return;
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
        }
    }
}
