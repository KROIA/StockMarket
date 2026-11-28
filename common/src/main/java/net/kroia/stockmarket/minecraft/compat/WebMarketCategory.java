package net.kroia.stockmarket.minecraft.compat;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MinecartItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BrushableBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.InfestedBlock;
import net.minecraft.world.level.block.StemBlock;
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
 * shared {@code c:} tags, vanilla tags and the redstone creative tab), else into the category of the creative tab it
 * first appears in, else {@link #OTHER}. The tag rules sort other mods' items too when they use the common tags, e.g.
 * Create's zinc ore ({@code c:ores}) into ores and its zinc ingot ({@code c:ingots}) into ingots. The admin's display
 * order is the setting {@code Integrations.WEB_INTERFACE_CATEGORY_ORDER} ({@link #parseOrder}).
 * <p>
 * Ports: the Mojang-sensitive calls sit in {@link #tag} (ResourceLocation, Identifier from 1.21.11), {@link #isIn},
 * {@link #hasComponent}, {@link #itemPath} and {@link #blockOf}; the creative tab IDs come from
 * {@code StockMarketWebInterface#tabId}.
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
            if (rule.matcher().match(item, tabs) != null)
                return rule.category();
        return tabs.isEmpty() ? OTHER : Rules.TAB_CATEGORIES.getOrDefault(tabs.iterator().next(), OTHER);
    }

    /**
     * Why {@link #of} picks the item's category, for reviewing the rules: the matched tag ID (e.g. {@code c:ingots}),
     * an item check ({@code component:food}, {@code item:enchanted_book}, {@code block:InfestedBlock},
     * {@code id:*copper_bulb}), a creative tab check ({@code redstone_tab}, {@code tabs:redstone+functional}),
     * {@code tab:<id>} for the creative tab fallback, or {@code none} for {@link #OTHER}. Server thread.
     *
     * @param item the item
     * @param tabs as for {@link #of}
     * @return the label of the rule that decided {@link #of}'s result, never null
     */
    public static String explain(Item item, Set<String> tabs) {
        for (Rules.Rule rule : Rules.RULES) {
            String label = rule.matcher().match(item, tabs);
            if (label != null)
                return label;
        }
        return of(item, tabs) == OTHER ? "none" : "tab:" + tabs.iterator().next();
    }

    /**
     * Lazy holder: the tag keys are only made when the first item is categorized, not when the settings class reads
     * {@link #DEFAULT_ORDER} at startup.
     * <p>
     * First match wins, so the order matters: an enchanted book is not "other", potions (tipped arrows too) and the
     * ominous bottle are not food, edible crops (carrots, potatoes) are food. Ores (redstone ore too) and crafting
     * materials (string, leather, sticks, dyes, ender pearls and eyes) come before the redstone tab, which lists string
     * and redstone ore. Families that the redstone tab lists only partly stay together: wooden buttons, pressure
     * plates, doors, trapdoors and fence gates stay with their wood, white wool with the other wool, minecarts and the
     * oak chest boat and bamboo chest raft with the boats, iron doors and trapdoors and the waxed copper bulbs with
     * the copper doors, trapdoors and bulbs in building blocks (Mojang lists them all there), the amethyst block and
     * big dripleaf with the amethyst buds and small dripleaf in natural, and the polished blackstone button and
     * pressure plate join the stone ones in redstone. What both the redstone and the functional tab list is functional
     * (furnace, chest, barrel, cauldron, lectern, jukebox, bell, armor stand, ...), except items named "redstone"
     * (torch, lamp). Everything else listed in the redstone tab is redstone (dust, block, torch, repeater, rails,
     * hoppers, droppers, pistons, TNT, slime and honey blocks, sculk sensors), also mod items added to that tab.
     * After that: music discs are other, axes are tools before {@code c:tools/melee_weapon} would make them weapons,
     * swords and armor are weapons before {@code c:tools} would make them tools, wooden stairs and slabs are wood
     * before the generic stairs / slabs. Raw ore blocks (raw iron block) are only in {@code c:storage_blocks}
     * (Fabric's {@code c:raw_blocks} is not used), so they are storage blocks; glowstone dust is in {@code c:dusts},
     * so it is ingots, gems and nuggets.
     * <p>
     * Tags that exist on one loader only: {@code c:feathers}, {@code c:bones}, {@code c:gunpowders},
     * {@code c:nether_stars}, {@code c:eggs} and {@code c:seeds} (NeoForge). Their vanilla items are in the same
     * category on Fabric anyway (ingredients tab = materials; the egg is listed; seeds by their crop or stem block).
     * All other tags exist in 1.21.1 vanilla data or in both loaders' convention tags. Single items are listed only
     * where no tag, block class or tab covers them.
     */
    private static final class Rules {
        /** One check of a rule. */
        private interface Matcher {
            /**
             * @param item the item
             * @param tabs as for {@link #of}
             * @return the label of what matched ({@link #explain}), null = no match
             */
            @Nullable String match(Item item, Set<String> tabs);
        }

        private record Rule(WebMarketCategory category, Matcher matcher) {}

        private static final String REDSTONE_TAB = "minecraft:redstone_blocks";

        static final List<Rule> RULES = List.of(
                rule(ENCHANTMENTS, items(Items.ENCHANTED_BOOK),
                        when("component:stored_enchantments", i -> hasComponent(i, DataComponents.STORED_ENCHANTMENTS))),
                rule(POTIONS, when("component:potion_contents", i -> hasComponent(i, DataComponents.POTION_CONTENTS)), // potion, splash, lingering, tipped arrow
                        when("component:ominous_bottle_amplifier", i -> hasComponent(i, DataComponents.OMINOUS_BOTTLE_AMPLIFIER))),
                rule(FOOD, when("component:food", i -> hasComponent(i, DataComponents.FOOD))),
                rule(ORES, tags("c:ores", "c:raw_materials")),
                rule(MATERIALS, tags("c:strings", "c:leathers", "c:slime_balls", "c:dyes", "c:rods", "c:bricks",
                        "c:feathers", "c:bones", "c:gunpowders", "c:nether_stars", "c:ender_pearls"), items(Items.ENDER_EYE)),
                rule(WOOD, tags("minecraft:logs", "minecraft:planks", "minecraft:wooden_stairs", "minecraft:wooden_slabs",
                        "minecraft:wooden_fences", "minecraft:fence_gates", "minecraft:wooden_doors", "minecraft:wooden_trapdoors",
                        "minecraft:wooden_buttons", "minecraft:wooden_pressure_plates", "minecraft:signs", "minecraft:hanging_signs",
                        "minecraft:bamboo_blocks", "c:stripped_logs", "c:stripped_woods"),
                        // ponytail: no tag holds bamboo mosaic and its stairs / slab; matched by name like the copper bulbs
                        when("id:bamboo_mosaic*", i -> itemPath(i).startsWith("bamboo_mosaic"))),
                rule(COLORED_BLOCKS, tags("c:dyed", "minecraft:wool", "minecraft:wool_carpets", "minecraft:terracotta",
                        "c:concretes", "c:concrete_powders", "c:glazed_terracottas")),
                rule(TOOLS, tags("minecraft:boats"), // chest boats included
                        when("class:MinecartItem", i -> i instanceof MinecartItem && i != Items.COMMAND_BLOCK_MINECART)),
                rule(BUILDING_BLOCKS, tags("minecraft:doors", "minecraft:trapdoors"),
                        // ponytail: no tag for copper bulbs (Items fields change in 26.x); a mod's "*copper_bulb" joins them
                        when("id:*copper_bulb", i -> itemPath(i).endsWith("copper_bulb")),
                        when("block:InfestedBlock", i -> blockOf(i) instanceof InfestedBlock)),
                // no tag or tab tells them from the sculk sensor and the slime / honey blocks (also natural + redstone)
                rule(NATURAL, items(Items.AMETHYST_BLOCK, Items.BIG_DRIPLEAF)),
                rule(FUNCTIONAL, (i, t) -> t.contains(REDSTONE_TAB) && t.contains("minecraft:functional_blocks")
                        && !itemPath(i).contains("redstone") ? "tabs:redstone+functional" : null),
                rule(REDSTONE, tags("minecraft:buttons"), (i, t) -> t.contains(REDSTONE_TAB) ? "redstone_tab" : null,
                        items(Items.POLISHED_BLACKSTONE_PRESSURE_PLATE)),
                rule(OTHER, tags("c:music_discs")),
                rule(INGOTS, tags("c:ingots", "c:gems", "c:nuggets", "c:dusts", "minecraft:coals"), items(Items.NETHERITE_SCRAP)),
                rule(STORAGE_BLOCKS, tags("c:storage_blocks")),
                rule(TOOLS, tags("minecraft:pickaxes", "minecraft:axes", "minecraft:shovels", "minecraft:hoes")),
                rule(COMBAT, tags("minecraft:swords", "c:armors", "minecraft:arrows", "c:tools/melee_weapon",
                        "c:tools/ranged_weapon", "c:tools/shield")),
                rule(TOOLS, tags("c:tools"), items(Items.BUNDLE, Items.FILLED_MAP, Items.WRITTEN_BOOK)), // in no creative tab
                rule(BUILDING_BLOCKS, tags("minecraft:stone_bricks", "minecraft:stairs", "minecraft:slabs", "minecraft:walls",
                        "c:stones", "c:cobblestones", "c:glass_blocks", "c:glass_panes")),
                rule(NATURAL, tags("minecraft:leaves", "minecraft:saplings", "minecraft:flowers", "minecraft:dirt", "minecraft:sand"),
                        when("block:BrushableBlock", i -> blockOf(i) instanceof BrushableBlock), items(Items.SNOWBALL)),
                rule(FARMING, tags("c:crops", "c:seeds", "minecraft:villager_plantable_seeds", "c:fertilizers", "c:eggs"),
                        items(Items.EGG),
                        when("block:CropBlock/StemBlock", i -> blockOf(i) instanceof CropBlock || blockOf(i) instanceof StemBlock)));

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

        /** @return a rule of {@code category}, labelled by its first matcher that matches */
        private static Rule rule(WebMarketCategory category, Matcher... matchers) {
            return new Rule(category, (item, tabs) -> {
                for (Matcher m : matchers) {
                    String label = m.match(item, tabs);
                    if (label != null)
                        return label;
                }
                return null;
            });
        }

        /** @return matches items in any of the tags, labelled with the first matching tag's ID */
        private static Matcher tags(String... ids) {
            List<TagKey<Item>> keys = new ArrayList<>();
            for (String id : ids)
                keys.add(tag(id));
            return (item, tabs) -> {
                for (int n = 0; n < keys.size(); n++)
                    if (isIn(item, keys.get(n)))
                        return ids[n];
                return null;
            };
        }

        /** @return matches exactly these items, labelled {@code item:<path>} */
        private static Matcher items(Item... items) {
            List<Item> list = List.of(items);
            return (item, tabs) -> list.contains(item) ? "item:" + itemPath(item) : null;
        }

        /** @return matches what {@code test} accepts, labelled {@code label} */
        private static Matcher when(String label, Predicate<Item> test) {
            return (item, tabs) -> test.test(item) ? label : null;
        }
    }

    // ------------------------------------------------------------------ version-sensitive calls (ports)

    /** @param id a tag ID such as {@code c:ores} */
    private static TagKey<Item> tag(String id) {
        //return TagKey.create(Registries.ITEM, ResourceLocation.parse(id)); // mc<=1.21.10
        return TagKey.create(Registries.ITEM, Identifier.parse(id)); // mc>=1.21.11
    }

    @SuppressWarnings("deprecation") // builtInRegistryHolder: Mojang's hint to prefer stacks; fine for the item type
    private static boolean isIn(Item item, TagKey<Item> tag) {
        return item.builtInRegistryHolder().is(tag);
    }

    /** Whether the item's default components (every stack of it, unless changed) carry {@code type}. */
    private static boolean hasComponent(Item item, DataComponentType<?> type) {
        return item.components().has(type);
    }

    /** @return the block a block item places, null for other items */
    private static @Nullable Block blockOf(Item item) {
        return item instanceof BlockItem blockItem ? blockItem.getBlock() : null;
    }

    /** @return the path of the item's registry ID, e.g. {@code waxed_copper_bulb} */
    private static String itemPath(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).getPath();
    }
}
