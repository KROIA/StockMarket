package net.kroia.stockmarket.stockmarket.market.preset;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.kroia.stockmarket.StockMarketMod;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * SM-465 (I25): reads and writes the preset indices, one JSON file each, in {@code <market presets>/indices/}.
 * A sub folder, so the market preset loader (which reads {@code *.json} of the folder above) never sees them.
 * Stateless: every call goes to the files (a handful of small files, only the admin screen calls it).
 * First use creates the shipped defaults (Metals, Gems, Farming, Foods, Wood, Mob drops, design 17.6).
 */
public final class IndexPresetManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String SUB_DIR = "indices";

    private IndexPresetManager() {}

    private static Path dir(Path presetDir) { return presetDir.resolve(SUB_DIR); }

    /** @return the file name of a preset: the name with everything but letters, digits, space, - and _ replaced */
    static String fileName(String name) {
        return name.trim().replaceAll("[^A-Za-z0-9 _-]", "_") + ".json";
    }

    /**
     * Loads every preset index; writes the defaults first when the folder does not exist yet.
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
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, "*.json")) {
                for (Path file : stream) {
                    try {
                        IndexPreset p = GSON.fromJson(Files.readString(file), IndexPreset.class);
                        if (p != null && p.name != null && !p.name.isBlank() && p.legs != null) {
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
     * Writes a preset (replaces the file of the same name).
     *
     * @param presetDir the market preset folder
     * @param preset    the preset
     * @return true if written
     */
    public static boolean save(Path presetDir, IndexPreset preset) {
        if (preset.name == null || preset.name.isBlank()) return false;
        try {
            Files.createDirectories(dir(presetDir));
            Files.writeString(dir(presetDir).resolve(fileName(preset.name)), GSON.toJson(preset));
            return true;
        } catch (IOException e) {
            StockMarketMod.LOGGER.error("Failed to save index preset {}", preset.name, e);
            return false;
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
            return Files.deleteIfExists(dir(presetDir).resolve(fileName(name)));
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

    private static IndexPreset preset(String name, String icon, Object... legs) {
        IndexPreset p = new IndexPreset();
        p.name = name;
        p.icon = icon;
        for (int i = 0; i < legs.length; i += 2) p.legs.add(new IndexPreset.Leg("minecraft:" + legs[i], (Integer) legs[i + 1]));
        return p;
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
