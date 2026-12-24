package net.kroia.stockmarket.testing.tests;

import net.kroia.stockmarket.news.DefaultNewsEvents;
import net.kroia.stockmarket.news.NewsEventLibrary;
import net.kroia.stockmarket.news.ValidationReport;
import net.kroia.stockmarket.stockmarket.market.preset.DefaultPresets;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPreset;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPresetManager;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.registries.BuiltInRegistries;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * SM-523: the shipped Create content against the real mod (TK-18: skipped where Create is not installed).
 */
public class CreateContentTestSuite extends TestSuite {

    private static final Pattern CREATE_ID = Pattern.compile("create:[a-z0-9_]+");

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.MARKET_PRESET;
    }

    @Override
    public List<String> requiredMods() {
        return List.of("create");
    }

    @Override
    public void registerTests() {
        addTest("create_item_ids_exist", this::test_itemIdsExist);
        addTest("create_events_load_clean", this::test_eventsLoadClean);
    }

    /** Every {@code create:} id of the market presets, index presets and news events is a registered item. */
    private TestResult test_itemIdsExist() {
        Set<String> ids = new TreeSet<>();
        for (DefaultPresets.ModCategory mod : DefaultPresets.modCategories()) {
            if (!mod.modId().equals("create")) continue;
            for (MarketPreset preset : mod.category().getPresets()) ids.add(preset.getItemId());
        }
        for (IndexPreset index : IndexPresetManager.modDefaults()) {
            for (IndexPreset.Leg leg : index.legs) ids.add(leg.item);
            ids.add(index.icon.substring("item:".length()));
        }
        for (String id : DefaultNewsEvents.DEFAULT_EVENT_IDS) {
            if (!id.startsWith("create_")) continue;
            // item ids only: the pattern needs the ':' that event ids and record keys don't have
            Matcher m = CREATE_ID.matcher(DefaultNewsEvents.getDefaultEventText(id));
            while (m.find()) ids.add(m.group());
        }
        // Strings instead of ResourceLocation: the same source compiles on every Minecraft version.
        Set<String> registered = BuiltInRegistries.ITEM.keySet().stream().map(Object::toString).collect(Collectors.toSet());
        Set<String> unknown = ids.stream().filter(id -> id.startsWith("create:") && !registered.contains(id))
                .collect(Collectors.toCollection(TreeSet::new));
        return assertTrue("unknown Create items: " + unknown, !ids.isEmpty() && unknown.isEmpty());
    }

    /** A fresh news folder loads every shipped event with neither errors nor warnings. */
    private TestResult test_eventsLoadClean() {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_create_news_test");
            NewsEventLibrary library = new NewsEventLibrary();
            ValidationReport report = library.reload(dir);
            TestResult r = assertTrue("clean: " + report, report.getEntries().isEmpty());
            if (!r.passed()) return r;
            return assertEquals("all shipped events loaded",
                    DefaultNewsEvents.DEFAULT_EVENT_IDS.size(), library.getDefinitionCount());
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            if (dir != null) {
                try (Stream<Path> paths = Files.walk(dir)) {
                    paths.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                } catch (IOException ignored) {
                }
            }
        }
    }
}
