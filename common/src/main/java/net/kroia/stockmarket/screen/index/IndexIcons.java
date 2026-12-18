package net.kroia.stockmarket.screen.index;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.kroia.modutilities.layered.LayeredLook;
import net.kroia.modutilities.layered.LayeredLookRegistry;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.minecraft.item.StockMarketItems;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * SM-465 (design I18): turns the opaque icon text of an {@link IndexDefinition} into an item stack the GUI can draw,
 * and back. One place for everything that knows the format.
 * <h3>Icon string format ({@value IndexDefinition#MAX_ICON} characters at most)</h3>
 * <ul>
 *   <li>empty: the plain white index square;</li>
 *   <li>{@code item:<registry name>} (e.g. {@code item:minecraft:diamond}): the icon of that game item;</li>
 *   <li>otherwise the {@code LayeredLook} of ModUtilities as JSON text: a list of layers, bottom first,
 *       e.g. {@code [{"symbol":"stockmarket:bars","tint":-1}]}; drawn on the index item.</li>
 * </ul>
 * Client side only (it uses the item registry and the layered look component). Parsed icons are cached by their text.
 */
public final class IndexIcons {
    /** Prefix of a game item icon. */
    public static final String ITEM_PREFIX = "item:";

    private static final Map<String, ItemStack> CACHE = new HashMap<>();

    private IndexIcons() {}

    /**
     * @param def the index
     * @return a stack to draw as the index's icon (a fresh copy, never empty)
     */
    public static ItemStack stackFor(IndexDefinition def) { return stackFor(def.icon); }

    /**
     * Like {@link #stackFor(IndexDefinition)}, with the index name as the item name and one tooltip line per leg
     * ("2 x Iron Ingot", short legs with a minus), as shown in the index lists (I19).
     *
     * @param def the index
     * @return a fresh stack with a custom name and lore
     */
    public static ItemStack namedStackFor(IndexDefinition def) {
        ItemStack stack = stackFor(def);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(def.name).withStyle(st -> st.withItalic(false)));
        List<Component> lines = new ArrayList<>();
        for (IndexDefinition.Leg leg : def.legs()) {
            ItemStack legStack = leg.item().getStack();
            String name = legStack.isEmpty() ? leg.item().getName() : legStack.getHoverName().getString();
            lines.add(Component.literal(leg.quantity() + " x " + name).withStyle(st -> st.withItalic(false)));
        }
        stack.set(DataComponents.LORE, new ItemLore(lines));
        return stack;
    }

    /**
     * @param icon icon text, may be null or empty
     * @return a stack to draw as that icon (a fresh copy, never empty); bad text gives the plain index square
     */
    public static ItemStack stackFor(@Nullable String icon) {
        String key = icon == null ? "" : icon;
        ItemStack cached = CACHE.get(key);
        if (cached == null) {
            cached = build(key);
            if (CACHE.size() > 256) CACHE.clear(); // ponytail: crude bound; icons are few
            CACHE.put(key, cached);
        }
        return cached.copy();
    }

    private static ItemStack build(String icon) {
        if (icon.startsWith(ITEM_PREFIX)) {
            ResourceLocation id = ResourceLocation.tryParse(icon.substring(ITEM_PREFIX.length()));
            Item item = id == null ? Items.AIR : BuiltInRegistries.ITEM.get(id);
            if (item != Items.AIR) return new ItemStack(item);
        }
        ItemStack stack = new ItemStack(StockMarketItems.INDEX_ITEM.get());
        if (icon.startsWith("[")) {
            try {
                LayeredLook.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(icon)).result()
                        .ifPresent(look -> LayeredLookRegistry.setLook(stack, look));
            } catch (RuntimeException ignored) { /* bad text: plain square */ }
        }
        return stack;
    }

    /**
     * @param look the edited look
     * @return the icon text for it (empty look = empty text); at most {@value IndexDefinition#MAX_ICON} characters
     */
    public static String encode(LayeredLook look) {
        if (look.layers().isEmpty()) return "";
        String s = LayeredLook.CODEC.encodeStart(JsonOps.INSTANCE, look).result().map(Object::toString).orElse("");
        return s.length() > IndexDefinition.MAX_ICON ? "" : s;
    }

    /**
     * @param item a game item
     * @return the icon text for the item's icon
     */
    public static String encode(Item item) { return ITEM_PREFIX + BuiltInRegistries.ITEM.getKey(item); }

    /**
     * @param icon icon text
     * @return the layers of a layered icon (so the editor can continue them), empty look for anything else
     */
    public static LayeredLook lookOf(@Nullable String icon) {
        if (icon == null || !icon.startsWith("[")) return LayeredLook.EMPTY;
        try {
            return LayeredLook.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(icon)).result().orElse(LayeredLook.EMPTY);
        } catch (RuntimeException e) {
            return LayeredLook.EMPTY;
        }
    }
}
