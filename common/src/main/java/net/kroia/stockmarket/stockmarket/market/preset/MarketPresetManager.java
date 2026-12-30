package net.kroia.stockmarket.stockmarket.market.preset;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.util.ModPresence;
import net.minecraft.core.RegistryAccess;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

public class MarketPresetManager {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** SM-523: file in the preset directory listing the mod categories already generated, one name per line. */
    public static final String MOD_CATEGORY_MARKER = "generated_mod_categories.txt";

    /** SM-527: file in the preset directory listing the default enchanted books already offered, one key per line. */
    public static final String BOOK_MARKER = "generated_enchanted_books.txt";

    private final List<MarketPresetCategory> categories = new ArrayList<>();

    /** BS-378: lower-case names of category files that could not be read; they are never written or deleted. */
    private final Set<String> unreadableFiles = new LinkedHashSet<>();

    public Set<String> getUnreadableFiles() {
        return unreadableFiles;
    }

    private static final Pattern FORBIDDEN_CHARS = Pattern.compile("[/\\\\:*?\"<>|\\p{Cntrl}]");
    private static final Pattern DEVICE_NAME = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])( *\\..*)?");

    /** SM-541: the category name is the file name, so a new name must be a plain file name on every system. */
    public static boolean isValidName(@Nullable String name) {
        return name != null && !name.isBlank() && name.length() <= 64 && !FORBIDDEN_CHARS.matcher(name).find()
                && !name.startsWith(".") && !name.startsWith(" ") && !name.endsWith(".") && !name.endsWith(" ")
                && !DEVICE_NAME.matcher(name).matches();
    }

    /** @return the category's file, or null if the name is no file name or leads out of the preset folder */
    private static @Nullable Path fileOf(Path presetDir, String name) {
        try {
            Path file = presetDir.resolve(name + ".json");
            return presetDir.normalize().equals(file.normalize().getParent()) ? file : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private boolean isUnreadable(Path file) {
        return unreadableFiles.contains(file.getFileName().toString().toLowerCase(Locale.ROOT));
    }

    /** The mod's own lang files (language code to texts), read on first use after each load. */
    private @Nullable Map<String, JsonObject> bundledLang;

    // Call on server startup
    public void loadOrGenerate(Path presetDir, @Nullable RegistryAccess registries) {
        categories.clear();
        unreadableFiles.clear();
        bundledLang = null;

        try {
            if (!Files.exists(presetDir)) {
                Files.createDirectories(presetDir);
            }

            // Check if any JSON files exist
            boolean hasFiles;
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(presetDir, "*.json")) {
                hasFiles = stream.iterator().hasNext();
            }

            if (!hasFiles) {
                // First startup: generate defaults and write to JSON
                Files.deleteIfExists(presetDir.resolve(MOD_CATEGORY_MARKER)); // SM-523: full regeneration
                Files.deleteIfExists(presetDir.resolve(BOOK_MARKER));
                List<MarketPresetCategory> defaults = DefaultPresets.generate(registries);
                for (MarketPresetCategory cat : defaults) {
                    fillDisplayName(cat);
                    saveCategory(presetDir, cat);
                }
                categories.addAll(defaults);
                if (registries != null) addMissingEnchantedBooks(presetDir, registries); // only marks them as offered
                StockMarketMod.LOGGER.info("Generated {} default market preset files", defaults.size());
            } else {
                // Load existing JSON files. Before deserializing, forward-merge any fields
                // that the current MarketPreset schema declares but the on-disk JSON lacks
                // (e.g. new preset flags added in a mod update). This keeps admin-authored
                // presets working across upgrades without them having to hand-edit every
                // file. See {@link #forwardMergeCategoryJson} for the merge policy.
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(presetDir, "*.json")) {
                    for (Path file : stream) {
                        try {
                            String json = Files.readString(file);
                            JsonElement rootEl = JsonParser.parseString(json);
                            if (rootEl == null || !rootEl.isJsonObject()) {
                                StockMarketMod.LOGGER.warn("Preset file {} is not a JSON object; skipping schema merge", file.getFileName());
                            } else {
                                JsonObject root = rootEl.getAsJsonObject();
                                List<String> filledFieldsPerPreset = new ArrayList<>();
                                boolean changed = forwardMergeCategoryJson(root, filledFieldsPerPreset);
                                List<String> renamed = renameRetiredItems(root);
                                if (!renamed.isEmpty()) {
                                    filledFieldsPerPreset.addAll(renamed);
                                    changed = true;
                                }
                                if (fillDisplayName(root)) {
                                    filledFieldsPerPreset.add("displayName");
                                    changed = true;
                                }
                                if (changed) {
                                    // Only rewrite when something was actually filled — avoids
                                    // touching the file's mtime on every load (file-watchers,
                                    // backup tooling, docker image layer churn).
                                    Files.writeString(file, GSON.toJson(root));
                                    StockMarketMod.LOGGER.info(
                                            "Auto-completed preset file {} with missing fields per entry: {}",
                                            file.getFileName(), filledFieldsPerPreset);
                                }
                                // A malformed displayName stays in the file, but must not fail the whole category
                                if (root.has("displayName") && !isNameMap(root.get("displayName"))) {
                                    StockMarketMod.LOGGER.warn("Preset file {}: displayName is not a map of language code to text; loaded without it",
                                            file.getFileName());
                                    root.remove("displayName");
                                }
                                json = GSON.toJson(root);
                            }
                            MarketPresetCategory cat = GSON.fromJson(json, MarketPresetCategory.class);
                            if (cat != null && cat.getCategory() != null) {
                                categories.add(cat);
                            } else {
                                unreadableFiles.add(file.getFileName().toString().toLowerCase(Locale.ROOT));
                                StockMarketMod.LOGGER.error("Market preset file {} has no category; it is left as it is", file.getFileName());
                            }
                        } catch (Exception e) {
                            unreadableFiles.add(file.getFileName().toString().toLowerCase(Locale.ROOT));
                            StockMarketMod.LOGGER.error("Failed to load market preset file: {}. It is not changed; fix it or restore "
                                    + "a backup, then restart", file.toAbsolutePath(), e);
                        }
                    }
                }
                StockMarketMod.LOGGER.info("Loaded {} market preset categories", categories.size());
                if (registries != null) addMissingEnchantedBooks(presetDir, registries);
            }
            addModCategories(presetDir, DefaultPresets.modCategories());
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("Failed to initialize market preset directory", e);
        }
    }

    /**
     * SM-523: adds the default categories of loaded mods, each one only once: its name is then listed in
     * {@link #MOD_CATEGORY_MARKER}, so a category an admin deleted, renamed or edited is never re-added or
     * overwritten. An existing category or file of the same name is kept as it is. A category of a mod that
     * is removed later stays; its presets have no item then and are skipped by the GUI.
     *
     * @param presetDir     the preset directory
     * @param modCategories the candidates, normally {@link DefaultPresets#modCategories()}
     */
    public void addModCategories(Path presetDir, List<DefaultPresets.ModCategory> modCategories) {
        try {
            addOnce(presetDir.resolve(MOD_CATEGORY_MARKER), modCategories, mod -> mod.category().getCategory(),
                    mod -> ModPresence.isLoaded.test(mod.modId()), mod -> {
                        String name = mod.category().getCategory();
                        if (getCategory(name) != null || Files.exists(presetDir.resolve(name + ".json"))) return;
                        fillDisplayName(mod.category());
                        saveCategory(presetDir, mod.category());
                        categories.add(mod.category());
                        StockMarketMod.LOGGER.info("Added the default market preset category {} for mod {}", name, mod.modId());
                    });
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("Failed to add mod market preset categories", e);
        }
    }

    /** Gives a category without translated names those of the bundled lang files, if they have its key. */
    private void fillDisplayName(MarketPresetCategory category) {
        if (category.getDisplayName().isEmpty()) category.setDisplayName(bundledNames(category.getCategory()));
    }

    /** Same for a preset file's JSON, keeping unknown fields; returns true if names were added. */
    private boolean fillDisplayName(JsonObject root) {
        JsonElement current = root.get("displayName");
        JsonElement category = root.get("category");
        if ((current != null && !current.isJsonNull()) || category == null || !category.isJsonPrimitive()) return false;
        Map<String, String> names = bundledNames(category.getAsString());
        if (names.isEmpty()) return false;
        JsonElement presets = root.remove("presets"); // re-added so the names stand above the presets
        root.add("displayName", GSON.toJsonTree(names));
        if (presets != null) root.add("presets", presets);
        return true;
    }

    private static boolean isNameMap(JsonElement element) {
        if (element.isJsonNull()) return true;
        if (!element.isJsonObject()) return false;
        for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet()) {
            if (!e.getValue().isJsonPrimitive()) return false;
        }
        return true;
    }

    private Map<String, String> bundledNames(String category) {
        if (bundledLang == null) {
            bundledLang = new LinkedHashMap<>();
            for (String lang : List.of("en_us", "de_de", "de_ch", "zh_cn")) {
                try (InputStream in = MarketPresetManager.class.getResourceAsStream("/assets/stockmarket/lang/" + lang + ".json")) {
                    if (in == null) throw new IOException("not on the classpath");
                    bundledLang.put(lang, JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject());
                } catch (Exception e) {
                    StockMarketMod.LOGGER.warn("Cannot read the lang file {}.json: {}", lang, e.toString());
                }
            }
        }
        String key = MarketPresetCategory.LANG_KEY_PREFIX + category.toLowerCase(Locale.ROOT);
        Map<String, String> names = new LinkedHashMap<>();
        bundledLang.forEach((lang, texts) -> {
            if (texts.has(key)) names.put(lang, texts.get(key).getAsString());
        });
        return names;
    }

    /** Writes one default of another mod; see {@link #addOnce}. */
    interface DefaultWriter<T> {
        void write(T value) throws IOException;
    }

    /**
     * SM-523: writes each available default whose name the marker file does not list yet, then lists it there,
     * so it is offered only once (deleting or editing it sticks).
     *
     * @param marker    text file, one name per line (created on demand)
     * @param all       the candidates
     * @param name      the name listed in the marker
     * @param available whether the candidate's mods are loaded
     * @param writer    writes one default; must keep an existing file
     * @throws IOException if the marker or a default cannot be written
     */
    static <T> void addOnce(Path marker, List<T> all, Function<T, String> name, Predicate<T> available,
                            DefaultWriter<T> writer) throws IOException {
        Set<String> done = new LinkedHashSet<>(Files.exists(marker) ? Files.readAllLines(marker) : List.of());
        for (T value : all) {
            if (done.contains(name.apply(value)) || !available.test(value)) continue;
            writer.write(value);
            done.add(name.apply(value));
            Files.write(marker, done);
        }
    }

    /**
     * SM-515: older preset files hold only the max-level book per enchantment. Appends the default single-enchantment
     * books (every level) that the loaded "EnchantedBook" category lacks; existing entries are never changed.
     * SM-527: each book is offered once ({@link #BOOK_MARKER}), so one an admin deletes stays deleted.
     */
    private void addMissingEnchantedBooks(Path presetDir, RegistryAccess registries) throws IOException {
        MarketPresetCategory cat = getCategory("EnchantedBook");
        if (cat == null) return;
        int before = cat.getPresets().size();
        addOnce(presetDir.resolve(BOOK_MARKER), DefaultPresets.enchantedBooks(registries).getPresets(),
                MarketPreset::getUniqueKey, d -> true, d -> {
                    for (MarketPreset p : cat.getPresets())
                        if (p.getItemId().equals(d.getItemId()) && java.util.Objects.equals(p.components(), d.components())) return;
                    cat.getPresets().add(d);
                });
        if (cat.getPresets().size() != before) saveCategory(presetDir, cat);
    }

    public void saveCategory(Path presetDir, MarketPresetCategory category) throws IOException {
        Path file = fileOf(presetDir, category.getCategory());
        if (file == null) throw new IOException("Category name is no file name: " + category.getCategory());
        if (isUnreadable(file)) throw new IOException("The file could not be read and is not overwritten: " + file);
        Files.writeString(file, GSON.toJson(category));
    }

    // Save all categories back to JSON (for when values are edited); one bad category never stops the others
    public boolean saveAll(Path presetDir) {
        boolean success = true;
        for (MarketPresetCategory cat : categories) {
            success &= trySave(presetDir, cat);
        }
        return success;
    }

    private boolean trySave(Path presetDir, MarketPresetCategory category) {
        try {
            saveCategory(presetDir, category);
            return true;
        } catch (IOException | RuntimeException e) {
            StockMarketMod.LOGGER.error("Failed to save market preset category: {}", category.getCategory(), e);
            return false;
        }
    }

    // Look up a preset by item ID string (e.g. "minecraft:iron_ingot") -- returns first match
    public @Nullable MarketPreset getPreset(String itemId) {
        for (MarketPresetCategory cat : categories) {
            MarketPreset preset = cat.findPreset(itemId);
            if (preset != null) return preset;
        }
        return null;
    }

    /**
     * Looks up a preset by its {@link ItemID}.
     * <p>
     * Presets are pre-registered with their ItemID short during server startup
     * (see {@code StockMarketModBackend.preRegisterPresetItemStacks}) and on the
     * client via the preset sync stream codec. Matching on that registered ID is
     * component-aware: two presets sharing the same registry name (e.g. enchanted
     * books with different enchantments, or items whose data components drift over
     * time) resolve to the correct entry, whereas a registry-name-only lookup would
     * return the first name match regardless of components.
     * <p>
     * Falls back to the registry-name lookup of {@link #getPreset(String)} for
     * presets that carry no registered ItemID (e.g. lookups performed before the
     * startup registration ran, or presets whose stack failed to register).
     *
     * @param itemId the market's ItemID
     * @return the matching preset, or {@code null} if none matches
     */
    public @Nullable MarketPreset getPreset(ItemID itemId) {
        // First pass: exact, component-aware match via the pre-registered ItemID short.
        for (MarketPresetCategory cat : categories) {
            for (MarketPreset preset : cat.getPresets()) {
                if (preset.hasRegisteredItemID() && preset.getRegisteredItemIDShort() == itemId.getShort()) {
                    return preset;
                }
            }
        }
        // Fallback: registry-name match (legacy behavior) for unregistered presets.
        return getPreset(itemId.getName());
    }

    public List<MarketPresetCategory> getCategories() {
        return categories;
    }

    public @Nullable MarketPresetCategory getCategory(String name) {
        for (MarketPresetCategory cat : categories) {
            if (cat.getCategory().equals(name)) return cat;
        }
        return null;
    }

    // Adds a new category or replaces existing with the same name, then saves.
    // A replacement without translated names keeps the old ones.
    // False: the name is refused for a new category, or the file could not be written (then nothing changed).
    public boolean addOrReplaceCategory(MarketPresetCategory category, Path presetDir) {
        for (int i = 0; i < categories.size(); i++) {
            if (categories.get(i).getCategory().equals(category.getCategory())) {
                if (category.getDisplayName().isEmpty()) category.setDisplayName(categories.get(i).getDisplayName());
                if (!trySave(presetDir, category)) return false;
                categories.set(i, category);
                return true;
            }
        }
        Path file = isValidName(category.getCategory()) ? fileOf(presetDir, category.getCategory()) : null;
        if (file == null || Files.exists(file) || !trySave(presetDir, category)) return false; // never overwrite a foreign file
        categories.add(category);
        return true;
    }

    // Removes a category by name and deletes its JSON file
    public boolean removeCategory(String name, Path presetDir) {
        boolean removed = categories.removeIf(c -> c.getCategory().equals(name));
        if (removed) deleteFile(presetDir, name);
        return removed;
    }

    private void deleteFile(Path presetDir, String name) {
        Path file = fileOf(presetDir, name);
        if (file == null || isUnreadable(file)) return;
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("Failed to delete category file: {}", name, e);
        }
    }

    /**
     * Forward-merges any fields present in a fresh {@link MarketPreset}'s serialized JSON
     * but absent from the preset entries in {@code categoryRoot["presets"]}. The default
     * value comes from a freshly-constructed {@link MarketPreset} run through the same
     * {@link #GSON} instance, so the "current schema" is derived purely from the POJO —
     * any new field added to {@code MarketPreset} auto-completes on next load with zero
     * changes here.
     * <p>
     * Merge policy:
     * <ul>
     *   <li>Per-preset-entry, not per-file: only entries missing keys are touched.</li>
     *   <li>Existing keys are never overwritten (admin-modified values are preserved).</li>
     *   <li>Only fields whose default serializes to a non-null JSON element are candidates
     *       — Gson's default behaviour skips null fields, so nullable fields like
     *       {@code components} do not spuriously appear on presets that lack them.</li>
     * </ul>
     *
     * @param categoryRoot         the parsed {@code MarketPresetCategory} JSON object
     * @param filledFieldsPerPreset out-param: appended one string per touched entry,
     *                              describing the entry and the fields filled
     * @return {@code true} iff at least one entry was mutated (caller should rewrite the file)
     */
    public static boolean forwardMergeCategoryJson(JsonObject categoryRoot, List<String> filledFieldsPerPreset) {
        JsonElement presetsEl = categoryRoot.get("presets");
        if (presetsEl == null || !presetsEl.isJsonArray()) return false;
        JsonArray presets = presetsEl.getAsJsonArray();

        // Serialize a fresh default MarketPreset to establish the "current schema" reference.
        // Gson skips null and transient fields, so this yields exactly the set of keys
        // present-by-default in a new-instance JSON (e.g. orderbookEnabled=true,
        // ignorePluginAutosubscribe=false, itemId="", defaultPrice=0, naturalAbundance=0).
        JsonElement defaultsEl = GSON.toJsonTree(new MarketPreset());
        if (!defaultsEl.isJsonObject()) return false;
        JsonObject defaults = defaultsEl.getAsJsonObject();

        boolean anyChanged = false;
        for (int i = 0; i < presets.size(); i++) {
            JsonElement entryEl = presets.get(i);
            if (entryEl == null || !entryEl.isJsonObject()) continue;
            JsonObject entry = entryEl.getAsJsonObject();

            List<String> filled = new ArrayList<>();
            // maxOrderVolume's default depends on the entry's own abundance, so it cannot come
            // from the fresh-instance defaults below (that would yield the 0-abundance value).
            if (!entry.has("maxOrderVolume")) {
                float abundance = entry.has("naturalAbundance") ? entry.get("naturalAbundance").getAsFloat() : 0f;
                entry.addProperty("maxOrderVolume", MarketSettings.defaultMaxOrderVolume(abundance));
                filled.add("maxOrderVolume");
            }
            for (Map.Entry<String, JsonElement> defField : defaults.entrySet()) {
                String key = defField.getKey();
                if (entry.has(key)) continue;
                entry.add(key, defField.getValue().deepCopy());
                filled.add(key);
            }
            if (!filled.isEmpty()) {
                String label = entry.has("itemId") ? entry.get("itemId").getAsString() : ("index " + i);
                filledFieldsPerPreset.add(label + " -> " + filled);
                anyChanged = true;
            }
        }
        return anyChanged;
    }

    /**
     * SM-526: gives entries of older preset files the item id that exists now: {@code minecraft:scute} (never
     * existed) and, from Minecraft 1.21.9 on, {@code minecraft:chain} (SM-534).
     *
     * @param categoryRoot the parsed {@code MarketPresetCategory} JSON object
     * @return the applied renames as "old -> new" (empty: nothing changed; else the caller should rewrite the file)
     */
    public static List<String> renameRetiredItems(JsonObject categoryRoot) {
        List<String> renamed = new ArrayList<>();
        for (String[] ids : new String[][]{{"minecraft:scute", "minecraft:turtle_scute"}, {"minecraft:chain", DefaultPresets.CHAIN}})
            if (renameItem(categoryRoot, ids[0], ids[1])) renamed.add(ids[0] + " -> " + ids[1]);
        return renamed;
    }

    /**
     * Renames the item of an entry and keeps its values; drops the entry instead if the category already lists
     * the new item.
     *
     * @param categoryRoot the parsed {@code MarketPresetCategory} JSON object
     * @param oldId        item id to replace
     * @param newId        its new id; the same as {@code oldId} changes nothing
     * @return {@code true} if an entry was renamed or dropped
     */
    public static boolean renameItem(JsonObject categoryRoot, String oldId, String newId) {
        JsonElement presetsEl = categoryRoot.get("presets");
        if (oldId.equals(newId) || presetsEl == null || !presetsEl.isJsonArray()) return false;
        JsonArray presets = presetsEl.getAsJsonArray();
        boolean present = false;
        for (JsonElement e : presets) present |= isItem(e, newId);
        boolean changed = false;
        for (int i = presets.size() - 1; i >= 0; i--) {
            if (!isItem(presets.get(i), oldId)) continue;
            if (present) presets.remove(i);
            else presets.get(i).getAsJsonObject().addProperty("itemId", newId);
            present = true;
            changed = true;
        }
        return changed;
    }

    private static boolean isItem(JsonElement preset, String itemId) {
        if (!preset.isJsonObject()) return false;
        JsonElement id = preset.getAsJsonObject().get("itemId");
        return id != null && id.isJsonPrimitive() && id.getAsString().equals(itemId);
    }

    // Renames a category and its JSON file
    public boolean renameCategory(String oldName, String newName, Path presetDir) {
        MarketPresetCategory cat = getCategory(oldName);
        if (cat == null) return false;
        if (oldName.equals(newName)) return true;
        Path target = isValidName(newName) && getCategory(newName) == null ? fileOf(presetDir, newName) : null;
        if (target == null) return false;
        Path oldFile = fileOf(presetDir, oldName);
        boolean sameFile; // a change of upper/lower case only, on Windows
        try {
            sameFile = Files.exists(target) && oldFile != null && Files.exists(oldFile) && Files.isSameFile(oldFile, target);
        } catch (IOException e) {
            return false;
        }
        if (Files.exists(target) && !sameFile) return false;
        if (sameFile) deleteFile(presetDir, oldName);
        cat.setCategory(newName);
        if (!trySave(presetDir, cat)) {
            cat.setCategory(oldName);
            if (sameFile) trySave(presetDir, cat);
            return false;
        }
        if (!sameFile) deleteFile(presetDir, oldName);
        return true;
    }
}
