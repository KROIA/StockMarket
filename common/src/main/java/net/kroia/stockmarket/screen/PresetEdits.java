package net.kroia.stockmarket.screen;

import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;

import java.util.*;

/**
 * SM-552: the unsaved changes of the preset editor, kept per category, so switching the category neither
 * loses them nor applies them to another one. Items are matched by {@link MarketPreset#getUniqueKey()}.
 */
public class PresetEdits {

    /** What one save request carries, to settle it when the answer arrives. */
    public record Sent(String category, Map<String, MarketPreset> values, boolean itemsChanged) {}

    private final Map<String, Map<String, MarketPreset>> values = new HashMap<>();
    /** Categories with added or removed items. */
    private final Set<String> items = new HashSet<>();

    /** @return the edited preset of {@code preset} in {@code category}, or {@code preset} itself */
    public MarketPreset shown(String category, MarketPreset preset) {
        return values.getOrDefault(category, Map.of()).getOrDefault(preset.getUniqueKey(), preset);
    }

    /** Remembers an edited value of one item of {@code category}. */
    public void put(String category, String key, MarketPreset edited) {
        values.computeIfAbsent(category, c -> new HashMap<>()).put(key, edited);
    }

    /** Marks items of {@code category} as added or removed. */
    public void changed(String category) {
        items.add(category);
    }

    /** An item was removed from {@code category}: its edit is dropped. */
    public void remove(String category, String key) {
        Map<String, MarketPreset> edited = values.get(category);
        if (edited != null) edited.remove(key);
        items.add(category);
    }

    /** @return the names of the categories with something to save */
    public Set<String> pending() {
        Set<String> names = new TreeSet<>(items);
        values.forEach((name, edited) -> { if (!edited.isEmpty()) names.add(name); });
        return names;
    }

    /**
     * Writes the edits of this category's name into its preset list, ready to be saved.
     *
     * @param category the category about to be saved
     * @return the handle for {@link #saved} / {@link #failed}
     */
    public Sent send(MarketPresetCategory category) {
        String name = category.getCategory();
        category.getPresets().replaceAll(p -> shown(name, p));
        return new Sent(name, new HashMap<>(values.getOrDefault(name, Map.of())), items.remove(name));
    }

    /** The server stored it: forget what was sent, but not what was edited since. */
    public void saved(Sent sent) {
        Map<String, MarketPreset> edited = values.get(sent.category());
        if (edited != null) sent.values().forEach(edited::remove);
    }

    /** The server did not store it: everything stays unsaved. */
    public void failed(Sent sent) {
        if (sent.itemsChanged()) items.add(sent.category());
    }

    /** Moves the edits of a renamed category. */
    public void rename(String from, String to) {
        Map<String, MarketPreset> edited = values.remove(from);
        if (edited != null) values.put(to, edited);
        if (items.remove(from)) items.add(to);
    }

    /** Forgets a deleted category. */
    public void drop(String category) {
        values.remove(category);
        items.remove(category);
    }
}
