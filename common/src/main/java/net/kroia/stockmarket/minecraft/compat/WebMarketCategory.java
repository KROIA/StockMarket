package net.kroia.stockmarket.minecraft.compat;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * SM-407: the fixed item categories of the web interface's market list, declared in their default display order.
 * <p>
 * {@link #of} puts an item into the category of the first matching rule ({@link Rules#RULES}: item checks, then the
 * shared {@code c:} tags and vanilla tags), else into the category of the creative tab it first appears in, else
 * {@link #OTHER}. The tag rules sort other mods' items too when they use the common tags, e.g. Create's zinc ore
 * ({@code c:ores}) into ores and its zinc ingot ({@code c:ingots}) into ingots. The admin's display order is the
 * setting {@code Integrations.WEB_INTERFACE_CATEGORY_ORDER} ({@link #parseOrder}).
 * <p>
 * Ports: the Mojang-sensitive calls sit in {@link #tag} (ResourceLocation, Identifier from 1.21.11), {@link #isIn}
 * and {@link #hasComponent}; the creative tab IDs come from {@code StockMarketWebInterface#tabId}.
 */
public enum WebMarketCategory {
    ORES("Ores and raw materials"),
    INGOTS("Ingots, gems and nuggets"),
    STORAGE_BLOCKS("Storage blocks"),
    WOOD("Wood"),
    BUILDING_BLOCKS("Building blocks"),
    COLORED_BLOCKS("Colored blocks"),
    NATURAL("Natural blocks and plants"),
    FARMING("Farming and crops"),
    FOOD("Food"),
    POTIONS("Potions"),
    ENCHANTMENTS("Enchantments"),
    TOOLS("Tools"),
    COMBAT("Weapons and armor"),
    REDSTONE("Redstone"),
    OTHER("Other");

    /** Default of the order setting: every ID in declaration order, comma-separated. */
    public static final String DEFAULT_ORDER = toSetting(List.of(values()));

    private final String englishName;

    WebMarketCategory(String englishName) {
        this.englishName = englishName;
    }

    /** @return the stable ID used in the setting and the web API, e.g. {@code storage_blocks} */
    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * The name in the current language (lang key {@code gui.stockmarket.web_category.<id>}), English when the key is
     * missing (a dedicated server without the mod's lang file). The client shows it in the Mod Settings screen, the
     * server sends it to the web page.
     *
     * @return the display name, never null
     */
    public String displayName() {
        return Component.translatableWithFallback("gui.stockmarket.web_category." + id(), englishName).getString();
    }

    /**
     * Parses the order setting leniently: IDs are trimmed and case-insensitive, unknown and repeated IDs are dropped,
     * missing ones are appended in default order. Game-free.
     *
     * @param csv comma-separated category IDs, or null
     * @return every category exactly once, in the admin's order
     */
    public static List<WebMarketCategory> parseOrder(@Nullable String csv) {
        Set<WebMarketCategory> order = new LinkedHashSet<>();
        if (csv != null)
            for (String part : csv.split(","))
                for (WebMarketCategory c : values())
                    if (c.id().equals(part.trim().toLowerCase(Locale.ROOT)))
                        order.add(c);
        order.addAll(List.of(values()));
        return new ArrayList<>(order);
    }

    /**
     * @param order categories in display order
     * @return the setting value: their IDs, comma-separated
     */
    public static String toSetting(List<WebMarketCategory> order) {
        return order.stream().map(WebMarketCategory::id).collect(Collectors.joining(","));
    }

    /**
     * The item's category: the first matching rule, else its first creative tab's category, else {@link #OTHER}.
     * Decided by the item type and its default components (one result per item, cached by the caller). Needs the
     * server's tags; server thread.
     *
     * @param item     the item
     * @param firstTab registry ID of the first {@code CATEGORY} creative tab listing the item, or null
     * @return its category, never null
     */
    public static WebMarketCategory of(Item item, @Nullable String firstTab) {
        for (Rules.Rule rule : Rules.RULES)
            if (rule.test().test(item))
                return rule.category();
        return firstTab == null ? OTHER : Rules.TAB_CATEGORIES.getOrDefault(firstTab, OTHER);
    }

    /**
     * Lazy holder: the tag keys are only made when the first item is categorized, not when the settings class reads
     * {@link #DEFAULT_ORDER} at startup.
     * <p>
     * First match wins, so the order matters: an enchanted book is not "other", potions (tipped arrows too) are not
     * combat, edible crops (carrots, potatoes) are food, axes are tools before the {@code c:tools/melee_weapon} tag
     * would make them weapons, swords and armor are weapons before {@code c:tools} would make them tools, and
     * wooden stairs and slabs are wood before the generic stairs / slabs tags. Deliberate choices: raw ore blocks
     * (raw iron block) are only in {@code c:storage_blocks} (Fabric's {@code c:raw_blocks} is not used), so they are
     * storage blocks; redstone and glowstone dust are in {@code c:dusts}, so they are ingots, gems and nuggets.
     * {@code c:seeds} exists on NeoForge only; {@code minecraft:villager_plantable_seeds} covers the vanilla seeds on
     * both loaders. All tags exist in 1.21.1 vanilla data or in both loaders' convention tags.
     */
    private static final class Rules {
        private record Rule(WebMarketCategory category, Predicate<Item> test) {}

        static final List<Rule> RULES = List.of(
                new Rule(ENCHANTMENTS, i -> i == Items.ENCHANTED_BOOK || hasComponent(i, DataComponents.STORED_ENCHANTMENTS)),
                new Rule(POTIONS, i -> hasComponent(i, DataComponents.POTION_CONTENTS)), // potion, splash, lingering, tipped arrow
                new Rule(FOOD, i -> hasComponent(i, DataComponents.FOOD)),
                tags(ORES, "c:ores", "c:raw_materials"),
                tags(INGOTS, "c:ingots", "c:gems", "c:nuggets", "c:dusts", "minecraft:coals"),
                tags(STORAGE_BLOCKS, "c:storage_blocks"),
                tags(WOOD, "minecraft:logs", "minecraft:planks", "minecraft:wooden_stairs", "minecraft:wooden_slabs",
                        "minecraft:wooden_fences", "minecraft:fence_gates", "minecraft:wooden_doors", "minecraft:wooden_trapdoors",
                        "minecraft:wooden_buttons", "minecraft:wooden_pressure_plates", "minecraft:signs", "minecraft:hanging_signs",
                        "minecraft:bamboo_blocks", "c:stripped_logs", "c:stripped_woods"),
                tags(TOOLS, "minecraft:pickaxes", "minecraft:axes", "minecraft:shovels", "minecraft:hoes"),
                tags(COMBAT, "minecraft:swords", "c:armors", "minecraft:arrows", "c:tools/melee_weapon",
                        "c:tools/ranged_weapon", "c:tools/shield"),
                tags(TOOLS, "c:tools"),
                tags(COLORED_BLOCKS, "c:dyed", "minecraft:wool", "minecraft:wool_carpets", "minecraft:terracotta",
                        "c:concretes", "c:concrete_powders", "c:glazed_terracottas"),
                tags(BUILDING_BLOCKS, "minecraft:stone_bricks", "minecraft:stairs", "minecraft:slabs", "minecraft:walls",
                        "c:stones", "c:cobblestones", "c:glass_blocks", "c:glass_panes"),
                tags(NATURAL, "minecraft:leaves", "minecraft:saplings", "minecraft:flowers", "minecraft:dirt", "minecraft:sand"),
                tags(FARMING, "c:crops", "c:seeds", "minecraft:villager_plantable_seeds", "c:fertilizers"));

        /**
         * Vanilla creative tab -> category, for items no rule matched. Functional blocks, ingredients, spawn eggs and
         * mod tabs are {@link #OTHER}.
         */
        static final Map<String, WebMarketCategory> TAB_CATEGORIES = Map.of(
                "minecraft:building_blocks", BUILDING_BLOCKS,
                "minecraft:colored_blocks", COLORED_BLOCKS,
                "minecraft:natural_blocks", NATURAL,
                "minecraft:redstone_blocks", REDSTONE,
                "minecraft:tools_and_utilities", TOOLS,
                "minecraft:combat", COMBAT,
                "minecraft:food_and_drinks", FOOD);

        private static Rule tags(WebMarketCategory category, String... ids) {
            List<TagKey<Item>> keys = new ArrayList<>();
            for (String id : ids)
                keys.add(tag(id));
            return new Rule(category, item -> keys.stream().anyMatch(k -> isIn(item, k)));
        }
    }

    // ------------------------------------------------------------------ version-sensitive calls (ports)

    /** @param id a tag ID such as {@code c:ores} */
    private static TagKey<Item> tag(String id) {
        return TagKey.create(Registries.ITEM, ResourceLocation.parse(id)); // mc<=1.21.10
        //return TagKey.create(Registries.ITEM, Identifier.parse(id)); // mc>=1.21.11
    }

    @SuppressWarnings("deprecation") // builtInRegistryHolder: Mojang's hint to prefer stacks; fine for the item type
    private static boolean isIn(Item item, TagKey<Item> tag) {
        return item.builtInRegistryHolder().is(tag);
    }

    /** Whether the item's default components (every stack of it, unless changed) carry {@code type}. */
    private static boolean hasComponent(Item item, DataComponentType<?> type) {
        return item.components().has(type);
    }
}
