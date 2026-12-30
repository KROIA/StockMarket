package net.kroia.stockmarket.testing.tests;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kroia.banksystem.util.ItemID;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.news.DefaultNewsEvents;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.api.marketmanager.ISyncServerMarketManager;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.stockmarket.market.preset.DefaultPresets;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPreset;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPresetManager;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetManager;
import net.kroia.stockmarket.util.ModPresence;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MarketPresetTestSuite extends TestSuite {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.MARKET_PRESET;
    }

    @Override
    public boolean needsGame() {
        return false; // passes offline in gradlew :common:test
    }

    @Override
    public void registerTests() {
        addTest("preset_record_fields", this::test_presetRecordFields);
        addTest("category_find_existing", this::test_categoryFindExisting);
        addTest("category_find_missing", this::test_categoryFindMissing);
        addTest("default_presets_not_empty", this::test_defaultPresetsNotEmpty);
        addTest("default_presets_many_categories", this::test_defaultPresetsManyCategories);
        addTest("default_presets_no_duplicate_items_within_category", this::test_noDuplicatesWithinCategory);
        addTest("default_presets_all_prices_positive", this::test_allPricesPositive);
        addTest("default_presets_all_abundances_positive", this::test_allAbundancesPositive);
        addTest("default_presets_all_item_ids_valid_format", this::test_allItemIdsValidFormat);
        addTest("json_round_trip", this::test_jsonRoundTrip);
        addTest("mod_presets_and_indexes_consistent_without_the_mods", this::test_modPresetsAndIndexes);
        addTest("mod_news_events_consistent_without_the_mods", this::test_modEvents);
        addTest("json_round_trip_preserves_values", this::test_jsonRoundTripPreservesValues);
        addTest("category_names_unique", this::test_categoryNamesUnique);
        // SM-373: every default category name is translated in every shipped language
        addTest("default_categories_translated", this::test_defaultCategoriesTranslated);
        // SM-524: optional translated names in preset files
        addTest("category_names_round_trip", this::test_categoryNamesRoundTrip);
        addTest("category_names_filled_on_load", this::test_categoryNamesOnLoad);
        addTest("category_names_rename_and_replace", this::test_categoryNamesRenameAndReplace);
        addTest("preset_replacement_in_category", this::test_presetReplacementInCategory);
        addTest("preset_update_hits_the_variant_meant", this::test_presetUpdateVariant); // SM-554
        // SM-523: default categories of other mods
        addTest("mod_category_added_once", this::test_modCategoryAddedOnce);
        addTest("index_presets_with_similar_names", this::test_similarIndexPresetNames); // SM-546
        addTest("mod_index_preset_beside_a_similar_name", this::test_modIndexPresetBesideSimilarName); // SM-546
        addTest("mod_index_presets_follow_the_mod", this::test_modIndexPresets);
        // T-166 max order volume
        addTest("max_order_volume_derived_default", this::test_maxOrderVolume_derivedDefault);
        addTest("max_order_volume_forward_merge", this::test_maxOrderVolume_forwardMerge);
        // SM-279: a market created from a preset (in game, master only)
        addTest("market_from_preset_gets_abundance_and_max_volume", this::test_marketFromPreset);
        // SM-515: one default book per enchantment and level; the lookup matches item + components
        addTest("enchanted_book_presets_cover_every_level", this::test_enchantedBookLevels);
        addTest("preset_lookup_matches_enchanted_book", this::test_presetLookupEnchantedBook);
        // SM-526: only existing items in the vanilla defaults, and old files get the new id
        addTest("default_presets_vanilla_ids_exist", this::test_vanillaIdsExist);
        addTest("retired_item_id_migrated_on_load", this::test_retiredItemMigrated);
        addTest("chain_preset_follows_the_minecraft_version", this::test_chainRenamed);
        // SM-527: enchanted books are told apart by their data
        addTest("preset_save_keeps_other_item_variants", this::test_replaceSameItem);
        addTest("deleted_enchanted_book_stays_deleted", this::test_deletedBookStaysDeleted);
        addTest("enchantments_survive_either_registry", this::test_eitherRegistry);
    }

    /** The default EnchantedBook category holds sharpness 1..5 and one preset per enchantment level. */
    private TestResult test_enchantedBookLevels() {
        if (getServer() == null) return skip("needs the enchantment registry (in game)");
        var access = getServer().registryAccess();
        MarketPreset.setRegistryAccess(access);
        var presets = DefaultPresets.enchantedBooks(access).getPresets();
        var reg = access.lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
        int expected = 0;
        for (var ref : reg.listElements().toList()) expected += ref.value().getMaxLevel();
        TestResult r = assertEquals("one preset per enchantment x level", expected, presets.size());
        if (!r.passed()) return r;
        for (int level = 1; level <= 5; level++) {
            if (MarketPreset.findFor(presets, sharpnessBook(access, level, 1)) == null) return fail("no preset for sharpness " + level);
        }
        return pass("sharpness 1..5 and " + expected + " books in total");
    }

    /** Sharpness V (any count) finds exactly its own preset, not sharpness IV or a plain book. */
    private TestResult test_presetLookupEnchantedBook() {
        if (getServer() == null) return skip("needs the enchantment registry (in game)");
        var access = getServer().registryAccess();
        MarketPreset.setRegistryAccess(access);
        var presets = DefaultPresets.enchantedBooks(access).getPresets();
        MarketPreset five = MarketPreset.findFor(presets, sharpnessBook(access, 5, 3));
        if (five == null) return fail("sharpness V (count 3) found no preset");
        TestResult r = assertTrue("is the level 5 preset", net.minecraft.world.item.ItemStack.isSameItemSameComponents(five.toItemStack(), sharpnessBook(access, 5, 1)));
        if (!r.passed()) return r;
        return assertNull("plain enchanted book has no preset", MarketPreset.findFor(presets, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENCHANTED_BOOK)));
    }

    private TestResult test_vanillaIdsExist() {
        if (getServer() == null) return skip("needs the item registry (in game)");
        var registry = net.minecraft.core.registries.BuiltInRegistries.ITEM;
        Set<String> items = new java.util.HashSet<>();
        for (var item : registry) items.add(registry.getKey(item).toString());
        List<String> unknown = DefaultPresets.generate(getServer().registryAccess()).stream().flatMap(c -> c.getPresets().stream())
                .map(MarketPreset::getItemId).filter(id -> id.startsWith("minecraft:") && !items.contains(id)).distinct().toList();
        return assertEquals("vanilla preset ids without an item", List.of(), unknown);
    }

    /** SM-534: a saved chain preset gets the id of the running Minecraft version (iron_chain since 1.21.9) with its values. */
    private TestResult test_chainRenamed() {
        String file = "{\"category\":\"Old\",\"presets\":[{\"itemId\":\"minecraft:chain\",\"defaultPrice\":77.0,\"naturalAbundance\":3.0}]}";
        // the rename itself, on every version
        var root = com.google.gson.JsonParser.parseString(file).getAsJsonObject();
        TestResult r = assertTrue("renamed", MarketPresetManager.renameItem(root, "minecraft:chain", "minecraft:iron_chain")
                && root.toString().contains("\"minecraft:iron_chain\"") && root.toString().contains("77.0"));
        if (!r.passed()) return r;

        var previous = ModPresence.isLoaded;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_preset_chain_test");
            Files.writeString(dir.resolve("Old.json"), file);
            ModPresence.isLoaded = mod -> false;
            MarketPresetManager manager = new MarketPresetManager();
            manager.loadOrGenerate(dir, null);
            var presets = manager.getCategory("Old").getPresets();
            r = assertEquals("one entry", 1, presets.size());
            if (!r.passed()) return r;
            r = assertEquals("id of this version", DefaultPresets.CHAIN, presets.get(0).getItemId());
            if (!r.passed()) return r;
            r = assertEquals("price kept", 77.0f, presets.get(0).getDefaultPrice());
            if (!r.passed()) return r;
            r = assertTrue("file has the id", Files.readString(dir.resolve("Old.json")).contains("\"" + DefaultPresets.CHAIN + "\""));
            if (!r.passed()) return r;
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            ModPresence.isLoaded = previous;
            if (dir != null) deleteTree(dir.toFile());
        }
        if (getServer() == null) return pass("migrated (item not checked without a game)");
        return assertFalse("the item exists", new MarketPreset(DefaultPresets.CHAIN, 1, 1).toItemStack().isEmpty());
    }

    /** minecraft:scute becomes turtle_scute with the admin's values; next to an existing turtle_scute it is dropped. */
    private TestResult test_retiredItemMigrated() {
        var previous = ModPresence.isLoaded;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_preset_migrate_test");
            String old = "{\"itemId\":\"minecraft:scute\",\"defaultPrice\":77.0,\"naturalAbundance\":3.0}";
            Files.writeString(dir.resolve("Old.json"), "{\"category\":\"Old\",\"presets\":[" + old + "]}");
            Files.writeString(dir.resolve("Both.json"), "{\"category\":\"Both\",\"presets\":[" + old
                    + ",{\"itemId\":\"minecraft:turtle_scute\",\"defaultPrice\":5.0,\"naturalAbundance\":1.0}]}");
            ModPresence.isLoaded = mod -> false;
            MarketPresetManager manager = new MarketPresetManager();
            manager.loadOrGenerate(dir, null);

            MarketPreset renamed = manager.getCategory("Old").findPreset("minecraft:turtle_scute");
            TestResult r = assertNotNull("renamed", renamed);
            if (!r.passed()) return r;
            r = assertEquals("price kept", 77.0f, renamed.getDefaultPrice());
            if (!r.passed()) return r;
            r = assertFalse("file rewritten", Files.readString(dir.resolve("Old.json")).contains("minecraft:scute"));
            if (!r.passed()) return r;
            var both = manager.getCategory("Both").getPresets();
            r = assertEquals("no duplicate", 1, both.size());
            if (!r.passed()) return r;
            return assertEquals("the turtle_scute entry stays", 5.0f, both.get(0).getDefaultPrice());
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            ModPresence.isLoaded = previous;
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    /** Saving a preset for sharpness V replaces that book only. */
    private TestResult test_replaceSameItem() {
        if (getServer() == null) return skip("needs the enchantment registry (in game)");
        var access = getServer().registryAccess();
        MarketPreset.setRegistryAccess(access);
        var books = DefaultPresets.enchantedBooks(access).getPresets();
        var five = sharpnessBook(access, 5, 1);
        MarketPreset added = new MarketPreset("minecraft:enchanted_book",
                MarketPreset.serializeItemStack(five).getAsJsonObject("components"), 999f, 1f);
        var result = MarketPreset.replaceSameItem(books, added);
        TestResult r = assertEquals("one book replaced, the others kept", books.size(), result.size());
        if (!r.passed()) return r;
        r = assertTrue("sharpness V has the new values", MarketPreset.findFor(result, five) == added);
        if (!r.passed()) return r;
        return assertNotNull("sharpness IV kept", MarketPreset.findFor(result, sharpnessBook(access, 4, 1)));
    }

    /**
     * Singleplayer: a book of either side keeps its enchantment whichever registry is set, and the server thread
     * rebuilds a stack the server can save. Only Fabric tells the two registries' holders apart.
     */
    private TestResult test_eitherRegistry() {
        if (getServer() == null) return skip("needs the enchantment registry (in game)");
        var server = getServer().registryAccess();
        var client = net.kroia.modutilities.UtilitiesPlatform.isClient()
                ? net.kroia.modutilities.UtilitiesPlatform.getRegistryAccessClientSide() : null;
        if (client == null) return skip("needs the integrated server (singleplayer)");
        try {
            JsonObject expected = null;
            for (var set : List.of(server, client)) {
                MarketPreset.setRegistryAccess(set);
                for (var origin : List.of(server, client)) {
                    String which = (origin == server ? "server" : "client") + " book, " + (set == server ? "server" : "client") + " registry set";
                    JsonObject json = MarketPreset.serializeItemStack(sharpnessBook(origin, 5, 1));
                    TestResult r = assertNotNull("components of the " + which, json.getAsJsonObject("components"));
                    if (!r.passed()) return r;
                    if (expected == null) expected = json;
                    r = assertEquals(which, expected, json);
                    if (!r.passed()) return r;
                    var rebuilt = MarketPreset.deserializeItemStack(json);
                    r = assertTrue("rebuilt from the " + which, !rebuilt.isEmpty());
                    if (!r.passed()) return r;
                    try {
                        net.kroia.banksystem.util.ItemStackNbt.save(rebuilt, server);
                    } catch (RuntimeException e) {
                        return fail("server can't save the stack rebuilt from the " + which + ": " + e.getMessage());
                    }
                }
            }
            return pass("enchantment kept for both registries");
        } finally {
            MarketPreset.setRegistryAccess(client); // what the client set when joining
        }
    }

    /** A default book an admin deleted is not added again at the next load. */
    private TestResult test_deletedBookStaysDeleted() {
        if (getServer() == null) return skip("needs the enchantment registry (in game)");
        var access = getServer().registryAccess();
        MarketPreset.setRegistryAccess(access);
        var previous = ModPresence.isLoaded;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_preset_book_test");
            ModPresence.isLoaded = mod -> false;
            MarketPresetManager manager = new MarketPresetManager();
            manager.loadOrGenerate(dir, access);
            var category = manager.getCategory("EnchantedBook");
            int size = category.getPresets().size();
            category.getPresets().remove(0);
            manager.saveCategory(dir, category);

            MarketPresetManager reloaded = new MarketPresetManager();
            reloaded.loadOrGenerate(dir, access);
            return assertEquals("deleted book stays deleted", size - 1, reloaded.getCategory("EnchantedBook").getPresets().size());
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            ModPresence.isLoaded = previous;
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    private static net.minecraft.world.item.ItemStack sharpnessBook(net.minecraft.core.RegistryAccess access, int level, int count) {
        var holder = access.lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT).get(net.minecraft.world.item.enchantment.Enchantments.SHARPNESS).orElseThrow();
        var book = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.ENCHANTED_BOOK, count);
        var m = new net.minecraft.world.item.enchantment.ItemEnchantments.Mutable(net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
        m.set(holder, level);
        book.set(net.minecraft.core.component.DataComponents.STORED_ENCHANTMENTS, m.toImmutable());
        return book;
    }

    /** Presets (incl. all default presets) derive maxOrderVolume from their abundance. */
    private TestResult test_maxOrderVolume_derivedDefault() {
        TestResult r = assertEquals("abundance 5 -> 320", 320L, new MarketPreset("minecraft:diamond", 100f, 5f).getMaxOrderVolume());
        if (!r.passed()) return r;
        for (MarketPresetCategory cat : DefaultPresets.generate(null)) {
            for (MarketPreset p : cat.getPresets()) {
                long expected = net.kroia.stockmarket.stockmarket.market.MarketSettings.defaultMaxOrderVolume(p.getNaturalAbundance());
                r = assertEquals("default preset " + p.getItemId(), expected, p.getMaxOrderVolume());
                if (!r.passed()) return r;
            }
        }
        return pass("Preset maxOrderVolume derived from abundance");
    }

    /** Forward-merge fills a missing maxOrderVolume from the entry's abundance and keeps existing values. */
    private TestResult test_maxOrderVolume_forwardMerge() {
        com.google.gson.JsonObject root = com.google.gson.JsonParser.parseString(
                "{\"category\":\"Test\",\"presets\":["
                        + "{\"itemId\":\"minecraft:iron_ingot\",\"defaultPrice\":15.0,\"naturalAbundance\":30.0},"
                        + "{\"itemId\":\"minecraft:diamond\",\"defaultPrice\":100.0,\"naturalAbundance\":5.0,\"maxOrderVolume\":0}"
                        + "]}").getAsJsonObject();
        boolean changed = net.kroia.stockmarket.stockmarket.market.preset.MarketPresetManager
                .forwardMergeCategoryJson(root, new java.util.ArrayList<>());
        TestResult r = assertTrue("merge reports a change", changed);
        if (!r.passed()) return r;
        MarketPresetCategory cat = GSON.fromJson(root, MarketPresetCategory.class);
        r = assertEquals("missing field -> 64 x 30", 1920L, cat.findPreset("minecraft:iron_ingot").getMaxOrderVolume());
        if (!r.passed()) return r;
        r = assertEquals("existing 0 kept", 0L, cat.findPreset("minecraft:diamond").getMaxOrderVolume());
        if (!r.passed()) return r;
        return pass("Forward-merge fills maxOrderVolume from abundance");
    }

    private TestResult test_presetRecordFields() {
        MarketPreset preset = new MarketPreset("minecraft:iron_ingot", 15.0f, 30.0f);
        TestResult r = assertEquals("itemId", "minecraft:iron_ingot", preset.getItemId());
        if (!r.passed()) return r;
        r = assertEquals("defaultPrice", 15.0f, preset.getDefaultPrice());
        if (!r.passed()) return r;
        r = assertEquals("naturalAbundance", 30.0f, preset.getNaturalAbundance());
        if (!r.passed()) return r;
        return pass("MarketPreset record fields correct");
    }

    private TestResult test_categoryFindExisting() {
        MarketPresetCategory cat = new MarketPresetCategory("Test", List.of(
                new MarketPreset("minecraft:stone", 1.0f, 150.0f),
                new MarketPreset("minecraft:dirt", 0.3f, 200.0f)
        ));
        MarketPreset found = cat.findPreset("minecraft:dirt");
        TestResult r = assertNotNull("findPreset should return dirt", found);
        if (!r.passed()) return r;
        r = assertEquals("found price", 0.3f, found.getDefaultPrice());
        if (!r.passed()) return r;
        return pass("Category findPreset finds existing item");
    }

    private TestResult test_categoryFindMissing() {
        MarketPresetCategory cat = new MarketPresetCategory("Test", List.of(
                new MarketPreset("minecraft:stone", 1.0f, 150.0f)
        ));
        MarketPreset found = cat.findPreset("minecraft:diamond");
        return assertNull("findPreset should return null for missing item", found);
    }

    private TestResult test_defaultPresetsNotEmpty() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        TestResult r = assertFalse("Default presets should not be empty", categories.isEmpty());
        if (!r.passed()) return r;
        for (MarketPresetCategory cat : categories) {
            r = assertFalse("Category '" + cat.getCategory() + "' should not be empty",
                    cat.getPresets().isEmpty());
            if (!r.passed()) return r;
        }
        return pass("All default categories have presets");
    }

    private TestResult test_defaultPresetsManyCategories() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        if (categories.size() < 27) {
            return fail("Expected at least 27 default categories, got " + categories.size());
        }
        return pass("Default presets have " + categories.size() + " categories");
    }

    private TestResult test_noDuplicatesWithinCategory() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        for (MarketPresetCategory cat : categories) {
            Set<String> seen = new HashSet<>();
            for (MarketPreset preset : cat.getPresets()) {
                String key = preset.getUniqueKey();
                if (!seen.add(key)) {
                    return fail("Duplicate preset '" + key + "' in category '" + cat.getCategory() + "'");
                }
            }
        }
        return pass("No duplicate presets within any category");
    }

    private TestResult test_allPricesPositive() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        for (MarketPresetCategory cat : categories) {
            for (MarketPreset preset : cat.getPresets()) {
                if (preset.getDefaultPrice() <= 0) {
                    return fail("Non-positive price for '" + preset.getItemId() + "' in '" + cat.getCategory() + "': " + preset.getDefaultPrice());
                }
            }
        }
        return pass("All default prices are positive");
    }

    private TestResult test_allAbundancesPositive() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        for (MarketPresetCategory cat : categories) {
            for (MarketPreset preset : cat.getPresets()) {
                if (preset.getNaturalAbundance() <= 0) {
                    return fail("Non-positive abundance for '" + preset.getItemId() + "' in '" + cat.getCategory() + "': " + preset.getNaturalAbundance());
                }
            }
        }
        return pass("All default abundances are positive");
    }

    private TestResult test_allItemIdsValidFormat() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        for (MarketPresetCategory cat : categories) {
            for (MarketPreset preset : cat.getPresets()) {
                String id = preset.getItemId();
                if (id == null || !id.contains(":")) {
                    return fail("Invalid itemId format in '" + cat.getCategory() + "': " + id);
                }
            }
        }
        return pass("All item IDs have valid namespace:path format");
    }

    private TestResult test_jsonRoundTrip() {
        MarketPresetCategory original = new MarketPresetCategory("TestCat", List.of(
                new MarketPreset("minecraft:iron_ingot", 15.0f, 30.0f),
                new MarketPreset("minecraft:diamond", 160.0f, 5.0f)
        ));
        String json = GSON.toJson(original);
        MarketPresetCategory decoded = GSON.fromJson(json, MarketPresetCategory.class);

        TestResult r = assertNotNull("Decoded category should not be null", decoded);
        if (!r.passed()) return r;
        r = assertEquals("Category name preserved", "TestCat", decoded.getCategory());
        if (!r.passed()) return r;
        r = assertEquals("Preset count preserved", 2, decoded.getPresets().size());
        if (!r.passed()) return r;
        return pass("JSON round-trip preserves category structure");
    }

    private TestResult test_jsonRoundTripPreservesValues() {
        MarketPreset original = new MarketPreset("minecraft:gold_ingot", 40.0f, 15.0f);
        MarketPresetCategory cat = new MarketPresetCategory("Test", List.of(original));

        String json = GSON.toJson(cat);
        MarketPresetCategory decoded = GSON.fromJson(json, MarketPresetCategory.class);
        MarketPreset found = decoded.findPreset("minecraft:gold_ingot");

        TestResult r = assertNotNull("Should find gold_ingot after round-trip", found);
        if (!r.passed()) return r;
        r = assertEquals("defaultPrice preserved", 40.0f, found.getDefaultPrice());
        if (!r.passed()) return r;
        r = assertEquals("naturalAbundance preserved", 15.0f, found.getNaturalAbundance());
        if (!r.passed()) return r;
        return pass("JSON round-trip preserves preset values exactly");
    }

    /**
     * SM-523: a mod category is not generated without its mod, is added to a preset folder once the mod is
     * there, and does not come back after it was deleted.
     */
    private TestResult test_modCategoryAddedOnce() {
        var previous = ModPresence.isLoaded;
        List<DefaultPresets.ModCategory> mods = List.of(new DefaultPresets.ModCategory("fakemod",
                new MarketPresetCategory("FakeMod", List.of(new MarketPreset("fakemod:gear", 5f, 10f)))));
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_preset_test");
            Path file = dir.resolve("FakeMod.json");
            MarketPresetManager manager = new MarketPresetManager();

            ModPresence.isLoaded = mod -> false;
            manager.addModCategories(dir, mods);
            TestResult r = assertFalse("not generated without the mod", Files.exists(file));
            if (!r.passed()) return r;

            ModPresence.isLoaded = "fakemod"::equals;
            manager.addModCategories(dir, mods);
            r = assertTrue("generated with the mod", Files.exists(file) && manager.getCategory("FakeMod") != null);
            if (!r.passed()) return r;

            Files.delete(file);
            new MarketPresetManager().addModCategories(dir, mods);
            return assertFalse("deleted category stays deleted", Files.exists(file));
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            ModPresence.isLoaded = previous;
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    /**
     * SM-546: presets whose names give the same file name (Chinese names, upper and lower case) each keep their own
     * file: saved, saved again and deleted without touching the other. A file under the usual name still belongs to
     * its preset, and so does a file an admin named differently.
     */
    private TestResult test_similarIndexPresetNames() {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_index_names_test");
            Path indices = Files.createDirectories(dir.resolve("indices"));
            String first = "\u91d1\u5c5e", second = "\u5b9d\u77f3"; // "metal", "gems"
            Files.writeString(indices.resolve("__.json"), "{\"name\":\"" + first + "\",\"icon\":\"old\",\"legs\":[]}");
            Files.writeString(indices.resolve("mine.json"), "{\"name\":\"Own file\",\"icon\":\"old\",\"legs\":[]}");
            for (String name : List.of(second, "Alloys", "alloys", "Own file"))
                if (!IndexPresetManager.save(dir, new IndexPreset(name, "1", List.of()))) return fail("not saved: " + name);
            if (!IndexPresetManager.save(dir, new IndexPreset(second, "2", List.of()))) return fail("not saved again");

            TestResult r = assertEquals("icons after saving", "old 2 1 1 1", indexIcons(dir, first, second, "Alloys", "alloys", "Own file"));
            if (!r.passed()) return r;
            if (!IndexPresetManager.delete(dir, first)) return fail("not deleted");
            r = assertFalse("deleted once only", IndexPresetManager.delete(dir, first));
            if (!r.passed()) return r;
            // the usual file name is free again, the second preset still keeps its own file
            IndexPresetManager.save(dir, new IndexPreset(second, "3", List.of()));
            r = assertEquals("icons after deleting the first", "- 3 1 1 1", indexIcons(dir, first, second, "Alloys", "alloys", "Own file"));
            if (!r.passed()) return r;
            return assertEquals("no preset twice", 4L, IndexPresetManager.load(dir).stream().filter(p -> p.icon.length() == 1).count());
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    /**
     * SM-546: a shipped preset is still added when another preset has its usual file, and deleting a preset never
     * deletes an unreadable file.
     */
    private TestResult test_modIndexPresetBesideSimilarName() {
        var previous = ModPresence.isLoaded;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_index_similar_test");
            Path indices = Files.createDirectories(dir.resolve("indices"));
            Files.writeString(indices.resolve("Create Metals.json"), "{\"name\":\"Create Metals \",\"legs\":[]}");
            Path broken = Files.writeString(indices.resolve("Broken.json"), "not json");
            ModPresence.isLoaded = "create"::equals;
            List<IndexPreset> list = IndexPresetManager.load(dir);
            TestResult r = assertTrue("own preset kept", find(list, "Create Metals ") != null);
            if (!r.passed()) return r;
            r = assertTrue("shipped preset added beside it", find(list, "Create Metals") != null);
            if (!r.passed()) return r;
            r = assertFalse("unreadable file not deleted", IndexPresetManager.delete(dir, "Broken"));
            if (!r.passed()) return r;
            return assertTrue("unreadable file still there", Files.exists(broken));
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            ModPresence.isLoaded = previous;
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    private static String indexIcons(Path dir, String... names) {
        List<IndexPreset> list = IndexPresetManager.load(dir);
        return java.util.Arrays.stream(names).map(n -> find(list, n)).map(p -> p == null ? "-" : p.icon)
                .collect(java.util.stream.Collectors.joining(" "));
    }

    /**
     * SM-523: index presets of another mod are written once when it is loaded (also into an existing folder), listed
     * only while it is, stay deleted, and keep their requiredMods when saved from the editor. A file without the field
     * is always listed.
     */
    private TestResult test_modIndexPresets() {
        var previous = ModPresence.isLoaded;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_index_preset_test");
            Path indices = dir.resolve("indices");
            Path metals = indices.resolve("Create Metals.json");

            ModPresence.isLoaded = mod -> false;
            TestResult r = assertTrue("absent: not listed", find(IndexPresetManager.load(dir), "Create Metals") == null);
            if (!r.passed()) return r;
            r = assertFalse("absent: not written", Files.exists(metals));
            if (!r.passed()) return r;
            Files.writeString(indices.resolve("Old.json"), "{\"name\":\"Old\",\"legs\":[]}");

            ModPresence.isLoaded = "create"::equals;
            List<IndexPreset> list = IndexPresetManager.load(dir);
            r = assertEquals("present: all Create presets added to the existing folder", 7L,
                    list.stream().filter(p -> p.requiredMods.contains("create")).count());
            if (!r.passed()) return r;
            r = assertTrue("file without the field listed", find(list, "Old") != null);
            if (!r.passed()) return r;

            // the editor sends a preset without requiredMods
            IndexPresetManager.save(dir, new IndexPreset("Create Metals", "", List.of()));
            ModPresence.isLoaded = mod -> false;
            list = IndexPresetManager.load(dir);
            r = assertTrue("requiredMods kept on save", find(list, "Create Metals") == null && Files.exists(metals));
            if (!r.passed()) return r;
            r = assertTrue("old file still listed", find(list, "Old") != null);
            if (!r.passed()) return r;
            IndexPresetManager.save(dir, new IndexPreset("Create Metals", "", List.of()));
            r = assertTrue("saved without the mod: the admin's own preset",
                    find(IndexPresetManager.load(dir), "Create Metals") != null);
            if (!r.passed()) return r;

            ModPresence.isLoaded = "create"::equals;
            IndexPresetManager.delete(dir, "Create Metals");
            return assertTrue("deleted preset stays deleted",
                    find(IndexPresetManager.load(dir), "Create Metals") == null && !Files.exists(metals));
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            ModPresence.isLoaded = previous;
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    private static IndexPreset find(List<IndexPreset> presets, String name) {
        return presets.stream().filter(p -> p.name.equals(name)).findFirst().orElse(null);
    }

    private static void deleteTree(java.io.File file) {
        java.io.File[] children = file.listFiles();
        if (children != null) for (java.io.File child : children) deleteTree(child);
        file.delete();
    }

    private TestResult test_categoryNamesUnique() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        Set<String> names = new HashSet<>();
        for (MarketPresetCategory cat : categories) {
            if (!names.add(cat.getCategory())) {
                return fail("Duplicate category name: " + cat.getCategory());
            }
        }
        return pass("All default category names are unique");
    }

    /**
     * SM-373: each default category has the lang key {@link MarketPresetCategory#displayName} looks up,
     * with a non-empty value, in en_us, de_de, de_ch and zh_cn. Without it the GUI shows the stored
     * (English) name.
     */
    private TestResult test_defaultCategoriesTranslated() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        for (String lang : List.of("en_us", "de_de", "de_ch", "zh_cn")) {
            // classpath, like DiscordIntegrationTestSuite: works offline and in a Loom dev run
            try (var in = MarketPresetTestSuite.class.getResourceAsStream("/assets/stockmarket/lang/" + lang + ".json")) {
                if (in == null) return fail("missing lang file " + lang + ".json");
                JsonObject root = JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                for (MarketPresetCategory cat : categories) {
                    String key = "gui.stockmarket.preset_category." + cat.getCategory().toLowerCase(Locale.ROOT);
                    if (!root.has(key) || root.get(key).getAsString().isBlank())
                        return fail(lang + " lacks " + key);
                }
            } catch (Exception e) {
                return fail("cannot read " + lang + ".json: " + e);
            }
        }
        return pass(categories.size() + " default categories translated in 4 languages");
    }

    /** SM-524: translated names survive JSON and the network codec; without any the codec stays empty. */
    private TestResult test_categoryNamesRoundTrip() {
        Map<String, String> names = Map.of("en_us", "My Shop", "de_de", "Mein Laden");
        MarketPresetCategory original = new MarketPresetCategory("MyShop", names,
                List.of(new MarketPreset("minecraft:stone", 1.0f, 150.0f)));
        MarketPresetCategory json = GSON.fromJson(GSON.toJson(original), MarketPresetCategory.class);
        TestResult r = assertEquals("JSON keeps the names", names, json.getDisplayName());
        if (!r.passed()) return r;
        r = assertEquals("codec keeps the names", names, overWire(original).getDisplayName());
        if (!r.passed()) return r;
        r = assertEquals("codec without names", Map.of(), overWire(new MarketPresetCategory("MyShop", List.of())).getDisplayName());
        if (!r.passed()) return r;
        r = assertEquals("own language", "Mein Laden", original.displayName("de_de"));
        if (!r.passed()) return r;
        r = assertEquals("other language -> en_us", "My Shop", original.displayName("fr_fr"));
        if (!r.passed()) return r;
        return assertEquals("blank skipped", "MyShop",
                new MarketPresetCategory("MyShop", Map.of("en_us", " "), List.of()).displayName("en_us"));
    }

    private static MarketPresetCategory overWire(MarketPresetCategory category) {
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(
                io.netty.buffer.Unpooled.buffer(), net.minecraft.core.RegistryAccess.EMPTY);
        MarketPresetCategory.STREAM_CODEC.encode(buf, category);
        return MarketPresetCategory.STREAM_CODEC.decode(buf);
    }

    /**
     * SM-524: loading fills the shipped names into an old default category file (values and unknown fields
     * stay), keeps a category's own names, leaves an unknown category's file alone and survives a malformed
     * displayName.
     */
    private TestResult test_categoryNamesOnLoad() {
        var previous = ModPresence.isLoaded;
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_preset_names_test");
            Path ore = dir.resolve("Ore.json");
            Path shop = dir.resolve("MyShop.json");
            Files.writeString(ore, "{\"category\":\"Ore\",\"note\":\"mine\",\"presets\":"
                    + "[{\"itemId\":\"minecraft:iron_ingot\",\"defaultPrice\":1234.0,\"naturalAbundance\":30.0}]}");
            Files.writeString(dir.resolve("Wood.json"),
                    "{\"category\":\"Wood\",\"displayName\":{\"de_de\":\"Mein Holz\"},\"presets\":[]}");
            String untouched = "{\"category\":\"MyShop\",\"presets\":[]}";
            Files.writeString(shop, untouched);
            Files.writeString(dir.resolve("Broken.json"),
                    "{\"category\":\"Broken\",\"displayName\":\"oops\",\"presets\":[]}");

            ModPresence.isLoaded = mod -> false;
            MarketPresetManager manager = new MarketPresetManager();
            manager.loadOrGenerate(dir, null);

            MarketPresetCategory cat = manager.getCategory("Ore");
            TestResult r = assertNotNull("old file loaded", cat);
            if (!r.passed()) return r;
            r = assertEquals("four languages filled", 4, cat.getDisplayName().size());
            if (!r.passed()) return r;
            r = assertEquals("German name", "Erz", cat.displayName("de_de"));
            if (!r.passed()) return r;
            r = assertEquals("edited price kept", 1234.0f, cat.findPreset("minecraft:iron_ingot").getDefaultPrice());
            if (!r.passed()) return r;
            JsonObject written = JsonParser.parseString(Files.readString(ore)).getAsJsonObject();
            r = assertTrue("written to the file, unknown field kept", written.has("displayName") && written.has("note"));
            if (!r.passed()) return r;
            r = assertEquals("own name wins over the lang key", "Mein Holz", manager.getCategory("Wood").displayName("de_de"));
            if (!r.passed()) return r;
            r = assertEquals("own names not completed", 1, manager.getCategory("Wood").getDisplayName().size());
            if (!r.passed()) return r;
            r = assertEquals("custom file untouched", untouched, Files.readString(shop));
            if (!r.passed()) return r;
            r = assertEquals("custom shows the stored name", "MyShop", manager.getCategory("MyShop").displayName("de_de"));
            if (!r.passed()) return r;
            return assertNotNull("malformed displayName still loads", manager.getCategory("Broken"));
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            ModPresence.isLoaded = previous;
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    /** SM-524: a rename drops the translated names, a replacement without names keeps them. */
    private TestResult test_categoryNamesRenameAndReplace() {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("sm_preset_rename_test");
            Map<String, String> names = Map.of("en_us", "My Shop");
            MarketPresetManager manager = new MarketPresetManager();
            manager.addOrReplaceCategory(new MarketPresetCategory("MyShop", names, List.of()), dir);
            manager.addOrReplaceCategory(new MarketPresetCategory("MyShop", List.of()), dir);
            TestResult r = assertEquals("replacement keeps the names", names, manager.getCategory("MyShop").getDisplayName());
            if (!r.passed()) return r;
            manager.renameCategory("MyShop", "Other", dir);
            r = assertEquals("rename clears the names", Map.of(), manager.getCategory("Other").getDisplayName());
            if (!r.passed()) return r;
            return assertFalse("no names in the renamed file", Files.readString(dir.resolve("Other.json")).contains("displayName"));
        } catch (IOException e) {
            return fail("temp dir setup failed: " + e);
        } finally {
            if (dir != null) deleteTree(dir.toFile());
        }
    }

    /** SM-554: updating one of two books of a category leaves the other one alone and keeps the components. */
    private TestResult test_presetUpdateVariant() {
        if (getServer() == null) return skip("in game");
        var five = com.google.gson.JsonParser.parseString("{\"level\":5}").getAsJsonObject();
        var four = com.google.gson.JsonParser.parseString("{\"level\":4}").getAsJsonObject();
        var built = new com.google.gson.JsonObject();
        built.addProperty("level", 5); // an Integer, unlike the parsed number of the same value
        MarketPreset first = new MarketPreset("minecraft:enchanted_book", four, 1f, 1f);
        MarketPreset second = new MarketPreset("minecraft:enchanted_book", built, 1f, 1f);
        MarketPresetCategory cat = new MarketPresetCategory("Books", new java.util.ArrayList<>(List.of(first, second)));
        MarketPreset update = new MarketPreset("minecraft:enchanted_book", five, 9f, 1f, false, true);
        net.kroia.stockmarket.stockmarket.market.preset.AsyncPresetManager.applyUpdates(List.of(cat), List.of(update));
        TestResult r = assertTrue("first book unchanged", cat.getPresets().get(0) == first);
        if (!r.passed()) return r;
        return assertTrue("second book replaced by the update", cat.getPresets().get(1) == update);
    }

    /**
     * Verifies that the list returned by MarketPresetCategory.getPresets() is mutable,
     * allowing in-place replacement of presets (used by preset updates).
     */
    private TestResult test_presetReplacementInCategory() {
        List<MarketPresetCategory> categories = DefaultPresets.generate(null);
        MarketPresetCategory cat = categories.get(0);
        List<MarketPreset> presets = cat.getPresets();

        TestResult r = assertFalse("Category should have presets", presets.isEmpty());
        if (!r.passed()) return r;

        MarketPreset original = presets.get(0);
        float newPrice = original.getDefaultPrice() + 100f;
        MarketPreset replacement = new MarketPreset(original.getItemId(), newPrice, original.getNaturalAbundance());
        presets.set(0, replacement);

        // Read back through the category to confirm mutation is visible
        MarketPreset updated = cat.getPresets().get(0);
        r = assertEquals("Price should be updated", newPrice, updated.getDefaultPrice());
        if (!r.passed()) return r;
        r = assertEquals("ItemId should be unchanged", original.getItemId(), updated.getItemId());
        if (!r.passed()) return r;
        r = assertEquals("NaturalAbundance should be unchanged",
                original.getNaturalAbundance(), updated.getNaturalAbundance());
        if (!r.passed()) return r;
        return pass("Preset replacement in category works via list.set()");
    }

    /**
     * SM-279 (T-185): a market created on the master for an item with a preset gets that preset's natural abundance
     * and max order volume (the x10 preset abundances end up in the market, and with them the derived default max
     * order volume). Uses the first preset whose item has a registered ItemID and no market yet; the market is
     * deleted afterwards and the item filters are restored (createMarket allow-lists the item). In game on a master
     * only; skips offline and on a slave.
     */
    private TestResult test_marketFromPreset() {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend == null || backend.MARKET_MANAGER == null || backend.MARKET_MANAGER.isSlave() || backend.PRESET_MANAGER == null)
            return skip("master only (in game)");
        ISyncServerMarketManager manager = backend.MARKET_MANAGER.getSync();
        MarketPreset preset = null;
        ItemID itemID = null;
        for (MarketPresetCategory cat : backend.PRESET_MANAGER.getCategories()) {
            for (MarketPreset p : cat.getPresets()) {
                if (!p.hasRegisteredItemID())
                    continue;
                ItemID id = new ItemID(p.getRegisteredItemIDShort());
                if (!manager.marketExists(id) && backend.PRESET_MANAGER.getPreset(id) == p) {
                    preset = p;
                    itemID = id;
                    break;
                }
            }
            if (preset != null)
                break;
        }
        if (preset == null)
            return skip("every preset item already has a market (or none is registered)");

        TestFixture fixture = new TestFixture("PresetMarket");
        fixture.setBackend(backend); // snapshots the item filters createMarket changes
        try {
            IServerMarket market = manager.createMarket(itemID);
            TestResult r = assertNotNull("market created for preset " + preset.getItemId(), market);
            if (!r.passed()) return r;
            MarketSettings settings = market.getSettings();
            r = assertEquals("abundance of preset " + preset.getItemId(), preset.getNaturalAbundance(), settings.naturalAbundance);
            if (!r.passed()) return r;
            return assertEquals("max order volume of preset " + preset.getItemId(), preset.getMaxOrderVolume(), settings.maxOrderVolume);
        } finally {
            manager.deleteMarket(itemID);
            fixture.cleanup();
        }
    }

    private static Set<String> vanillaPresetItems() {
        Set<String> ids = new HashSet<>();
        for (MarketPresetCategory c : DefaultPresets.generate(null))
            for (MarketPreset p : c.getPresets()) ids.add(p.getItemId());
        return ids;
    }

    /** SM-524: what ModContentTestSuite can only check with the mods installed, as far as the data alone shows it. */
    private TestResult test_modPresetsAndIndexes() {
        List<String> problems = new java.util.ArrayList<>();
        Map<String, String> modItems = new java.util.HashMap<>(); // item -> category
        Set<String> vanilla = vanillaPresetItems();
        for (var mod : DefaultPresets.modCategories())
            for (MarketPreset p : mod.category().getPresets()) {
                String other = modItems.put(p.getItemId(), mod.category().getCategory());
                if (other != null || vanilla.contains(p.getItemId()))
                    problems.add(p.getItemId() + " has a second preset in " + mod.category().getCategory());
                if (!(p.getDefaultPrice() > 0) || !(p.getNaturalAbundance() > 0))
                    problems.add(p.getItemId() + " price " + p.getDefaultPrice() + " abundance " + p.getNaturalAbundance());
            }
        Set<String> names = new HashSet<>();
        for (IndexPreset index : IndexPresetManager.modDefaults()) {
            if (!names.add(index.name.toLowerCase(Locale.ROOT))) problems.add("index name twice: " + index.name);
            if (index.requiredMods.isEmpty() || index.legs.isEmpty()) problems.add("index without mods or legs: " + index.name);
            List<String> used = new java.util.ArrayList<>(index.legs.stream().map(l -> l.item).toList());
            used.add(index.icon.substring("item:".length()));
            for (String item : used)
                if (!modItems.containsKey(item) && !vanilla.contains(item)) problems.add("index " + index.name + ": no preset for " + item);
            if (index.legs.stream().anyMatch(l -> l.quantity == 0)) problems.add("index " + index.name + " has a leg of quantity 0");
        }
        return assertEquals("problems in the shipped mod presets", List.of(), problems);
    }

    /** Every shipped event of another mod, parsed from its resource: markets, picture, languages. */
    private TestResult test_modEvents() {
        Set<String> items = vanillaPresetItems();
        Set<String> mods = new HashSet<>(), modsWithNews = new HashSet<>();
        for (var mod : DefaultPresets.modCategories()) {
            mods.add(mod.modId());
            for (MarketPreset p : mod.category().getPresets()) items.add(p.getItemId());
        }
        List<String> problems = new java.util.ArrayList<>();
        for (String id : DefaultNewsEvents.DEFAULT_EVENT_IDS) {
            JsonObject e = JsonParser.parseString(DefaultNewsEvents.readResource(DefaultNewsEvents.RESOURCE_DIR
                    + DefaultNewsEvents.EVENTS_RESOURCE_DIR + id + ".json")).getAsJsonObject();
            if (!e.has("requiredMods")) continue;
            Set<String> allowed = new HashSet<>(Set.of("minecraft"));
            for (var m : e.getAsJsonArray("requiredMods")) {
                allowed.add(m.getAsString());
                modsWithNews.add(m.getAsString());
                // a mod can bring items of another one it bundles (Create Aeronautics: "simulated")
                if (!mods.contains(m.getAsString()) && items.stream().noneMatch(i -> i.startsWith(m.getAsString() + ":"))) problems.add(id + ": unknown mod " + m.getAsString());
                if (Set.of("createaddition", "aeronautics", "offroad").contains(m.getAsString())) allowed.add("create"); // Create addons
            }
            var markets = e.getAsJsonArray("markets");
            if (markets == null || markets.isEmpty()) problems.add(id + ": no markets");
            else
                for (var m : markets) {
                    String item = m.getAsJsonObject().get("item").getAsString();
                    if (!items.contains(item)) problems.add(id + ": no preset for " + item);
                    if (!allowed.contains(item.substring(0, item.indexOf(':')))) problems.add(id + ": " + item + " outside its mods");
                }
            String picture = "/news/pictures/" + (e.has("picture") ? e.get("picture").getAsString() : "none");
            if (MarketPresetTestSuite.class.getResource(picture) == null) problems.add(id + ": no picture " + picture);
            for (String key : List.of("headline", "text"))
                for (String lang : List.of("en_us", "de_de"))
                    if (!e.has(key) || !e.getAsJsonObject(key).has(lang) || e.getAsJsonObject(key).get(lang).getAsString().isBlank())
                        problems.add(id + ": no " + lang + " " + key);
        }
        Set<String> without = new java.util.TreeSet<>(mods);
        without.removeAll(modsWithNews);
        if (!without.isEmpty()) problems.add("mods with presets but no news: " + without);
        return assertEquals("problems in the shipped mod events", List.of(), problems);
    }
}
