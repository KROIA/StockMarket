package net.kroia.stockmarket.minecraft.compat;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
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
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

/**
 * SM-407: the fixed item categories of the web interface's market list, declared in their default display order.
 * <p>
 * {@link #of} puts an item into the category of the first matching rule ({@link Rules#RULES}: item checks, then the
 * shared {@code c:} tags, vanilla tags and the redstone creative tab), else into the category of the creative tab it
 * first appears in, else {@link #OTHER}. The tag rules sort other mods' items too when they use the common tags, e.g.
 * Create's zinc ore ({@code c:ores}) into ores and its zinc ingot ({@code c:ingots}) into ingots. The admin's display
 * order is the setting {@code Integrations.WEB_INTERFACE_CATEGORY_ORDER} ({@link #parseOrder}).
 * <p>
 * Ports: the Mojang-sensitive calls sit in {@link #tag} (ResourceLocation, Identifier from 1.21.11), {@link #isIn},
 * {@link #hasComponent} and {@link #itemPath}; the creative tab IDs come from {@code StockMarketWebInterface#tabId}.
 */
public enum WebMarketCategory {
    ORES("Ores and raw materials"),
    INGOTS("Ingots, gems and nuggets"),
    MATERIALS("Materials"),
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
    FUNCTIONAL("Functional blocks"),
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
     * Parses the order setting leniently: IDs are trimmed and case-insensitive, unknown and repeated IDs are dropped.
     * A missing category (e.g. one added in a later version, absent from a saved order) is inserted right after the
     * nearest category before it in the default order that is present, or at the front if there is none. Game-free.
     *
     * @param csv comma-separated category IDs, or null
     * @return every category exactly once, in the admin's order
     */
    public static List<WebMarketCategory> parseOrder(@Nullable String csv) {
        Set<WebMarketCategory> given = new LinkedHashSet<>();
        if (csv != null)
            for (String part : csv.split(","))
                for (WebMarketCategory c : values())
                    if (c.id().equals(part.trim().toLowerCase(Locale.ROOT)))
                        given.add(c);
        List<WebMarketCategory> order = new ArrayList<>(given);
        WebMarketCategory[] all = values();
        // in default order, so the one before a missing category is always in the list already (given or inserted)
        for (int d = 0; d < all.length; d++)
            if (!order.contains(all[d]))
                order.add(d == 0 ? 0 : order.indexOf(all[d - 1]) + 1, all[d]);
        return order;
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
     * Decided by the item type, its default components and the creative tabs listing it (one result per item, cached
     * by the caller). Needs the server's tags; server thread.
     *
     * @param item the item
     * @param tabs registry IDs of the {@code CATEGORY} creative tabs listing the item, in tab order (empty: none)
     * @return its category, never null
     */
    public static WebMarketCategory of(Item item, Set<String> tabs) {
        for (Rules.Rule rule : Rules.RULES)
            if (rule.match().apply(item, tabs) != null)
                return rule.category();
        return tabs.isEmpty() ? OTHER : Rules.TAB_CATEGORIES.getOrDefault(tabs.iterator().next(), OTHER);
    }

    /**
     * Why {@link #of} picks the item's category, for reviewing the rules: the matched tag ID (e.g. {@code c:ingots}),
     * an item check ({@code component:food}, {@code item:enchanted_book}, {@code id:*copper_bulb}), {@code redstone_tab},
     * {@code tab:<id>} for the creative tab fallback, or {@code none} for {@link #OTHER}. Server thread.
     *
     * @param item the item
     * @param tabs as for {@link #of}
     * @return the label of the rule that decided {@link #of}'s result, never null
     */
    public static String explain(Item item, Set<String> tabs) {
        for (Rules.Rule rule : Rules.RULES) {
            String label = rule.match().apply(item, tabs);
            if (label != null)
                return label;
        }
        return of(item, tabs) == OTHER ? "none" : "tab:" + tabs.iterator().next();
    }

    /**
     * Lazy holder: the tag keys are only made when the first item is categorized, not when the settings class reads
     * {@link #DEFAULT_ORDER} at startup.
     * <p>
     * First match wins, so the order matters: an enchanted book is not "other", potions (tipped arrows too) are not
     * combat, edible crops (carrots, potatoes) are food. Ores (redstone ore too) and crafting materials (string,
     * leather, sticks, dyes) come before the redstone tab, which lists string and redstone ore. Families that the
     * redstone tab lists only partly stay together: wooden buttons, pressure plates, doors, trapdoors and fence gates
     * stay with their wood, white wool with the other wool, the oak chest boat and bamboo chest raft with the other
     * boats, iron doors and trapdoors and the waxed copper bulbs with the copper doors, trapdoors and bulbs in building
     * blocks (Mojang lists them all there), and the polished blackstone button and pressure plate join the stone ones
     * in redstone. Everything else listed in the redstone tab is redstone (dust, block, torch, repeater, rails,
     * chests, furnaces, TNT, minecarts, amethyst, slime and honey blocks), also mod items added to that tab. After
     * that: axes are tools before {@code c:tools/melee_weapon} would make them weapons, swords and armor are weapons
     * before {@code c:tools} would make them tools, wooden stairs and slabs are wood before the generic stairs /
     * slabs. Raw ore blocks (raw iron block) are only in {@code c:storage_blocks} (Fabric's {@code c:raw_blocks} is
     * not used), so they are storage blocks; glowstone dust is in {@code c:dusts}, so it is ingots, gems and nuggets.
     * <p>
     * Tags that exist on one loader only: {@code c:feathers}, {@code c:bones}, {@code c:gunpowders},
     * {@code c:nether_stars} and {@code c:seeds} (NeoForge). Their vanilla items are in the same category on Fabric
     * anyway (ingredients tab = materials; {@code minecraft:villager_plantable_seeds} for the seeds). All other tags
     * exist in 1.21.1 vanilla data or in both loaders' convention tags.
     */
    private static final class Rules {
        /** @param match item + creative tab IDs -> the label of what matched ({@link #explain}), null = no match */
        private record Rule(WebMarketCategory category, BiFunction<Item, Set<String>, String> match) {}

        static final List<Rule> RULES = List.of(
                or(check(ENCHANTMENTS, "item:enchanted_book", (i, t) -> i == Items.ENCHANTED_BOOK),
                        "component:stored_enchantments", (i, t) -> hasComponent(i, DataComponents.STORED_ENCHANTMENTS)),
                check(POTIONS, "component:potion_contents", (i, t) -> hasComponent(i, DataComponents.POTION_CONTENTS)), // potion, splash, lingering, tipped arrow
                check(FOOD, "component:food", (i, t) -> hasComponent(i, DataComponents.FOOD)),
                tags(ORES, "c:ores", "c:raw_materials"),
                tags(MATERIALS, "c:strings", "c:leathers", "c:slime_balls", "c:dyes", "c:rods", "c:bricks",
                        "c:feathers", "c:bones", "c:gunpowders", "c:nether_stars"),
                tags(WOOD, "minecraft:logs", "minecraft:planks", "minecraft:wooden_stairs", "minecraft:wooden_slabs",
                        "minecraft:wooden_fences", "minecraft:fence_gates", "minecraft:wooden_doors", "minecraft:wooden_trapdoors",
                        "minecraft:wooden_buttons", "minecraft:wooden_pressure_plates", "minecraft:signs", "minecraft:hanging_signs",
                        "minecraft:bamboo_blocks", "c:stripped_logs", "c:stripped_woods"),
                tags(COLORED_BLOCKS, "c:dyed", "minecraft:wool", "minecraft:wool_carpets", "minecraft:terracotta",
                        "c:concretes", "c:concrete_powders", "c:glazed_terracottas"),
                tags(TOOLS, "minecraft:boats"), // chest boats included
                or(tags(BUILDING_BLOCKS, "minecraft:doors", "minecraft:trapdoors"),
                        // ponytail: no tag for copper bulbs (Items fields change in 26.x); a mod's "*copper_bulb" joins them
                        "id:*copper_bulb", (i, t) -> itemPath(i).endsWith("copper_bulb")),
                or(or(tags(REDSTONE, "minecraft:buttons"), "redstone_tab", (i, t) -> t.contains("minecraft:redstone_blocks")),
                        "item:polished_blackstone_pressure_plate", (i, t) -> i == Items.POLISHED_BLACKSTONE_PRESSURE_PLATE),
                tags(INGOTS, "c:ingots", "c:gems", "c:nuggets", "c:dusts", "minecraft:coals"),
                tags(STORAGE_BLOCKS, "c:storage_blocks"),
                tags(TOOLS, "minecraft:pickaxes", "minecraft:axes", "minecraft:shovels", "minecraft:hoes"),
                tags(COMBAT, "minecraft:swords", "c:armors", "minecraft:arrows", "c:tools/melee_weapon",
                        "c:tools/ranged_weapon", "c:tools/shield"),
                tags(TOOLS, "c:tools"),
                tags(BUILDING_BLOCKS, "minecraft:stone_bricks", "minecraft:stairs", "minecraft:slabs", "minecraft:walls",
                        "c:stones", "c:cobblestones", "c:glass_blocks", "c:glass_panes"),
                tags(NATURAL, "minecraft:leaves", "minecraft:saplings", "minecraft:flowers", "minecraft:dirt", "minecraft:sand"),
                tags(FARMING, "c:crops", "c:seeds", "minecraft:villager_plantable_seeds", "c:fertilizers"));

        /**
         * Vanilla creative tab -> category, for items no rule matched (the redstone tab is a rule). Spawn eggs, the
         * operator tab and mod tabs are {@link #OTHER}.
         */
        static final Map<String, WebMarketCategory> TAB_CATEGORIES = Map.of(
                "minecraft:building_blocks", BUILDING_BLOCKS,
                "minecraft:colored_blocks", COLORED_BLOCKS,
                "minecraft:natural_blocks", NATURAL,
                "minecraft:functional_blocks", FUNCTIONAL,
                "minecraft:tools_and_utilities", TOOLS,
                "minecraft:combat", COMBAT,
                "minecraft:food_and_drinks", FOOD,
                "minecraft:ingredients", MATERIALS);

        /** @return a rule matching items in any of the tags, labelled with the first matching tag's ID */
        private static Rule tags(WebMarketCategory category, String... ids) {
            List<TagKey<Item>> keys = new ArrayList<>();
            for (String id : ids)
                keys.add(tag(id));
            return new Rule(category, (item, tabs) -> {
                for (int n = 0; n < keys.size(); n++)
                    if (isIn(item, keys.get(n)))
                        return ids[n];
                return null;
            });
        }

        /** @return a rule matching what {@code test} matches, labelled {@code label} */
        private static Rule check(WebMarketCategory category, String label, BiPredicate<Item, Set<String>> test) {
            return new Rule(category, (i, t) -> test.test(i, t) ? label : null);
        }

        /** @return the rule, also matching what {@code extra} matches (labelled {@code label} when only that does) */
        private static Rule or(Rule rule, String label, BiPredicate<Item, Set<String>> extra) {
            return new Rule(rule.category(), (i, t) -> {
                String first = rule.match().apply(i, t);
                return first != null ? first : extra.test(i, t) ? label : null;
            });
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

    /** @return the path of the item's registry ID, e.g. {@code waxed_copper_bulb} */
    private static String itemPath(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).getPath();
    }
}
