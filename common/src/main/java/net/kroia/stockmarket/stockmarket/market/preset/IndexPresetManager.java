package net.kroia.stockmarket.stockmarket.market.preset;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.util.ModPresence;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * SM-465 (I25): reads and writes the preset indices, one JSON file each, in {@code <market presets>/indices/}.
 * A sub folder, so the market preset loader (which reads {@code *.json} of the folder above) never sees them.
 * Stateless: every call goes to the files (a handful of small files, only the admin screen calls it).
 * First use creates the shipped defaults (Metals, Gems, Farming, Foods, Wood, Mob drops, design 17.6).
 * SM-523: presets of other mods are added once their mod is loaded and are only listed while it is.
 */
public final class IndexPresetManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String SUB_DIR = "indices";
    /** SM-523: file in the index folder listing the mod presets already generated, one name per line. */
    public static final String MOD_PRESET_MARKER = "generated_mod_presets.txt";

    private IndexPresetManager() {}

    private static Path dir(Path presetDir) { return presetDir.resolve(SUB_DIR); }

    /** @return the usual file name of a preset: the name with everything but letters, digits, space, - and _ replaced */
    static String fileName(String name) {
        return name.trim().replaceAll("[^A-Za-z0-9 _-]", "_") + ".json";
    }

    /**
     * SM-546: the file of a preset. Different names can give the same {@link #fileName} (two Chinese names, or on
     * Windows "Metals" and "metals"), so the name stored in the file decides whose file it is.
     *
     * @param dir  the index preset folder
     * @param name the preset's name
     * @return the file that holds this preset; for a new preset the usual file name, or one with a unique suffix if
     *         another preset has that file. An unreadable file at the usual name is returned as it is.
     */
    private static Path fileOf(Path dir, String name) throws IOException {
        Path usual = dir.resolve(fileName(name));
        if (!Files.exists(dir) || name.equals(nameIn(usual))) return usual;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
            for (Path file : stream) if (name.equals(nameIn(file))) return file;
        }
        if (!Files.exists(usual) || !isReadable(usual)) return usual;
        String base = fileName(name).replace(".json", "");
        return dir.resolve(base + "-" + UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)) + ".json");
    }

    /** @return the preset name stored in a file; null if there is no such file or it cannot be read */
    private static @Nullable String nameIn(Path file) {
        if (!Files.exists(file)) return null;
        try {
            IndexPreset p = GSON.fromJson(Files.readString(file), IndexPreset.class);
            return p == null ? null : p.name;
        } catch (IOException | RuntimeException e) {
            return null; // logged by load and isReadable
        }
    }

    /**
     * Loads every preset index whose {@code requiredMods} are loaded; writes the defaults first when the folder does
     * not exist yet, and the defaults of newly installed mods once.
     *
     * @param presetDir the market preset folder
     * @return the presets sorted by name (case ignored); unreadable files are skipped and logged
     */
    public static List<IndexPreset> load(Path presetDir) {
        List<IndexPreset> out = new ArrayList<>();
        try {
            Path dir = dir(presetDir);
            if (!Files.exists(dir)) {
                Files.createDirectories(dir);
                for (IndexPreset p : defaults()) Files.writeString(dir.resolve(fileName(p.name)), GSON.toJson(p));
            }
            MarketPresetManager.addOnce(dir.resolve(MOD_PRESET_MARKER), modDefaults(), p -> p.name,
                    p -> ModPresence.allLoaded(p.requiredMods), p -> {
                        Path file = fileOf(dir, p.name); // SM-546: another preset may have the usual file
                        if (!Files.exists(file)) Files.writeString(file, GSON.toJson(p));
                    });
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
                for (Path file : stream) {
                    try {
                        IndexPreset p = GSON.fromJson(Files.readString(file), IndexPreset.class);
                        if (p != null && p.name != null && !p.name.isBlank() && p.legs != null) {
                            if (p.requiredMods == null) p.requiredMods = new ArrayList<>();
                            if (!ModPresence.allLoaded(p.requiredMods)) continue;
                            if (p.icon == null) p.icon = "";
                            migrateIcon(dir, file, p);
                            if (p.leverages == null) p.leverages = new ArrayList<>();
                            out.add(p);
                        }
                    } catch (Exception e) {
                        StockMarketMod.LOGGER.error("Failed to load index preset file: {}", file.getFileName(), e);
                    }
                }
            }
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("Failed to read the index preset folder", e);
        }
        out.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    /**
     * Writes a preset (replaces the preset of the same name). SM-523: the editor does not know {@code requiredMods},
     * so those of the replaced file are kept, unless its mods are absent: then the new preset is the admin's own and
     * stays listed.
     *
     * @param presetDir the market preset folder
     * @param preset    the preset
     * @return true if written
     */
    public static boolean save(Path presetDir, IndexPreset preset) {
        if (preset.name == null || preset.name.isBlank()) return false;
        try {
            Files.createDirectories(dir(presetDir));
            Path file = fileOf(dir(presetDir), preset.name);
            if (Files.exists(file) && !isReadable(file)) return false; // BS-378: never overwrite an unreadable file
            List<String> kept = requiredModsOf(file);
            if (!kept.isEmpty() && ModPresence.allLoaded(kept)) preset.requiredMods = kept;
            Files.writeString(file, GSON.toJson(preset));
            return true;
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("Failed to save index preset {}", preset.name, e);
            return false;
        }
    }

    private static boolean isReadable(Path file) {
        try {
            return GSON.fromJson(Files.readString(file), IndexPreset.class) != null;
        } catch (IOException | RuntimeException e) {
            StockMarketMod.LOGGER.error("Index preset file {} could not be read and is not overwritten; fix or restore it",
                    file.toAbsolutePath(), e);
            return false;
        }
    }

    /** @return the {@code requiredMods} of an existing preset file; empty if there is none or it cannot be read */
    private static List<String> requiredModsOf(Path file) {
        if (!Files.exists(file)) return List.of();
        try {
            IndexPreset p = GSON.fromJson(Files.readString(file), IndexPreset.class);
            return p == null || p.requiredMods == null ? List.of() : p.requiredMods;
        } catch (Exception e) {
            StockMarketMod.LOGGER.warn("Could not read index preset file {}", file.getFileName(), e);
            return List.of();
        }
    }

    /**
     * Deletes a preset's file.
     *
     * @param presetDir the market preset folder
     * @param name      the preset's name
     * @return true if a file was deleted
     */
    public static boolean delete(Path presetDir, @Nullable String name) {
        if (name == null || name.isBlank()) return false;
        try {
            Path file = fileOf(dir(presetDir), name);
            if (Files.exists(file) && !isReadable(file)) return false; // may be another preset's damaged file
            return Files.deleteIfExists(file);
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("Failed to delete index preset {}", name, e);
            return false;
        }
    }

    // ---- shipped defaults (design 17.6) ----

    // SM-516: the old default icons (layered symbols); a stored preset that still has one gets the new item icon.
    private static final java.util.Map<String, String> OLD_DEFAULT_ICONS = java.util.Map.of(
            "Metals", oldIcon("square", 0xFF8A94A0, "bars", 0xFFFFF4C0),
            "Gems", oldIcon("square", 0xFF3A6FD8, "gem", 0xFFB8F4F0),
            "Farming", oldIcon("square", 0xFF4E9A3A, "wheat", 0xFFF0E070),
            "Foods", oldIcon("square", 0xFFD86A3A, "chart_line", 0xFFFFF4C0, "circle", 0xFF2A2A2A),
            "Wood", oldIcon("square", 0xFF7A5230, "leaf", 0xFFA8E070),
            "Mob drops", oldIcon("square", 0xFF5A3A6A, "flame", 0xFFE8901C));

    private static String oldIcon(Object... symbolTint) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < symbolTint.length; i += 2) {
            if (i > 0) sb.append(',');
            sb.append("{\"symbol\":\"stockmarket:").append(symbolTint[i]).append("\",\"tint\":").append((int) (long) (Integer) symbolTint[i + 1]).append('}');
        }
        return sb.append(']').toString();
    }

    /** SM-516: replaces an untouched old default icon of a shipped preset by the new default and rewrites the file. */
    private static void migrateIcon(Path dir, Path file, IndexPreset p) {
        if (!p.icon.equals(OLD_DEFAULT_ICONS.get(p.name))) return;
        for (IndexPreset d : defaults()) {
            if (!d.name.equals(p.name)) continue;
            p.icon = d.icon;
            try { Files.writeString(file, GSON.toJson(p)); }
            catch (IOException e) { StockMarketMod.LOGGER.error("Failed to migrate index preset icon {}", p.name, e); }
        }
    }

    static IndexPreset preset(String name, String icon, Object... legs) {
        IndexPreset p = new IndexPreset();
        p.name = name;
        p.icon = icon;
        for (int i = 0; i < legs.length; i += 2) {
            String item = (String) legs[i];
            p.legs.add(new IndexPreset.Leg(item.contains(":") ? item : "minecraft:" + item, (Integer) legs[i + 1]));
        }
        return p;
    }

    /** SM-523: the shipped presets of other mods; quantities keep one item from dominating the value. */
    public static List<IndexPreset> modDefaults() {
        List<IndexPreset> l = new ArrayList<>();
        l.add(preset("Create Metals", "item:create:brass_ingot",
                "create:zinc_ingot", 1, "create:brass_ingot", 1, "create:andesite_alloy", 3));
        l.add(preset("Create Mechanics", "item:create:cogwheel",
                "create:shaft", 8, "create:cogwheel", 3, "create:large_cogwheel", 2, "create:belt_connector", 1));
        l.add(preset("Create Machines", "item:create:mechanical_press",
                "create:mechanical_press", 1, "create:mechanical_mixer", 2, "create:mechanical_drill", 4, "create:mechanical_saw", 2, "create:deployer", 1));
        l.add(preset("Create Power", "item:create:steam_engine",
                "create:water_wheel", 10, "create:large_water_wheel", 5, "create:windmill_bearing", 20, "create:steam_engine", 1));
        l.add(preset("Create Precision", "item:create:precision_mechanism",
                "create:rose_quartz", 2, "create:electron_tube", 2, "create:precision_mechanism", 1));
        l.add(preset("Create Railways", "item:create:track",
                "create:track", 10, "create:track_station", 1, "create:track_signal", 2, "create:railway_casing", 1));
        l.add(preset("Create Treats", "item:create:bar_of_chocolate",
                "create:bar_of_chocolate", 3, "create:builders_tea", 3, "create:sweet_roll", 2, "create:blaze_cake", 3));
        for (IndexPreset p : l) p.requiredMods = List.of("create");
        l.addAll(ModContentPresets.indexes());
        return l;
    }

    private static List<IndexPreset> defaults() {
        List<IndexPreset> l = new ArrayList<>();
        l.add(preset("Metals", "item:minecraft:iron_ingot", "iron_ingot", 1, "gold_ingot", 1, "copper_ingot", 1));
        l.add(preset("Gems", "item:minecraft:diamond", "diamond", 1, "emerald", 1, "lapis_lazuli", 4));
        l.add(preset("Farming", "item:minecraft:wheat", "wheat", 1, "carrot", 1, "potato", 1, "beetroot", 1));
        l.add(preset("Foods", "item:minecraft:bread",
                "bread", 1, "cooked_beef", 1, "cooked_porkchop", 1, "baked_potato", 1, "cooked_chicken", 1));
        l.add(preset("Wood", "item:minecraft:oak_log",
                "oak_log", 1, "spruce_log", 1, "birch_log", 1, "jungle_log", 1, "acacia_log", 1, "dark_oak_log", 1, "mangrove_log", 1, "cherry_log", 1));
        l.add(preset("Mob drops", "item:minecraft:bone", "bone", 1, "string", 1, "gunpowder", 1, "rotten_flesh", 1));
        return l;
    }
}
