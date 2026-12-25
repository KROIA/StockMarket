package net.kroia.stockmarket.stockmarket.market.preset;

import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.news.NewsTranslations;
import net.minecraft.locale.Language;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

// One JSON file's worth of presets, representing a category of items
public class MarketPresetCategory {
    /** Lang key prefix of the shipped category names, followed by the lower-case category name. */
    static final String LANG_KEY_PREFIX = "gui.stockmarket.preset_category.";

    private String category;
    /** Optional translated names, language code to text; null if the file has none. */
    private @Nullable Map<String, String> displayName;
    private List<MarketPreset> presets;

    public static final StreamCodec<RegistryFriendlyByteBuf, MarketPresetCategory> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, MarketPresetCategory::getCategory,
            ByteBufCodecs.<RegistryFriendlyByteBuf, String, String, Map<String, String>>map(
                    LinkedHashMap::new, ByteBufCodecs.STRING_UTF8, ByteBufCodecs.STRING_UTF8), MarketPresetCategory::getDisplayName,
            ExtraCodecUtils.listStreamCodec(MarketPreset.STREAM_CODEC), MarketPresetCategory::getPresets,
            MarketPresetCategory::new
    );

    public MarketPresetCategory() {
        this.category = "";
        this.presets = new ArrayList<>();
    }

    public MarketPresetCategory(String category, List<MarketPreset> presets) {
        this.category = category;
        this.presets = new ArrayList<>(presets);
    }

    public MarketPresetCategory(String category, Map<String, String> displayName, List<MarketPreset> presets) {
        this(category, presets);
        setDisplayName(displayName);
    }

    public String getCategory() { return category; }

    /** @return the translated names, language code to text; empty if there are none, never null */
    public Map<String, String> getDisplayName() { return displayName == null ? Map.of() : displayName; }

    public void setDisplayName(Map<String, String> names) {
        this.displayName = names.isEmpty() ? null : new LinkedHashMap<>(names);
    }

    /**
     * Name to show for this category in the GUI. The stored name stays the identifier (file name, network,
     * commands). Order: {@code displayName} of the language, the lang key
     * {@code gui.stockmarket.preset_category.<lowercase name>}, {@code displayName} of en_us, its first
     * entry, the stored name. Blank entries are skipped.
     *
     * @param languageCode the client's language code ({@code Minecraft.getInstance().options.languageCode});
     *                     a parameter so this class needs no client classes
     * @return the name to show
     */
    public String displayName(@Nullable String languageCode) {
        Map<String, String> names = new LinkedHashMap<>(getDisplayName());
        names.values().removeIf(name -> name == null || name.isBlank());
        String exact = names.get(languageCode);
        if (exact != null) return exact;
        String key = LANG_KEY_PREFIX + category.toLowerCase(Locale.ROOT);
        if (Language.getInstance().has(key)) return Language.getInstance().getOrDefault(key, category);
        return names.isEmpty() ? category : NewsTranslations.resolve(names, null);
    }

    /** Renaming drops the translated names, so the typed name is shown. */
    public void setCategory(String name) {
        if (!name.equals(this.category)) this.displayName = null;
        this.category = name;
    }
    public List<MarketPreset> getPresets() { return presets; }

    public @Nullable MarketPreset findPreset(String itemId) {
        for (MarketPreset preset : presets) {
            if (preset.getItemId().equals(itemId)) return preset;
        }
        return null;
    }

    public @Nullable MarketPreset findPresetByKey(String uniqueKey) {
        for (MarketPreset preset : presets) {
            if (preset.getUniqueKey().equals(uniqueKey)) return preset;
        }
        return null;
    }
}
