package net.kroia.stockmarket.minecraft.item;

import com.google.common.base.Suppliers;
import dev.architectury.registry.registries.Registrar;
import dev.architectury.registry.registries.RegistrarManager;
import dev.architectury.registry.registries.RegistrySupplier;
import net.kroia.modutilities.RegistryCompat;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.minecraft.item.custom.IndexItem;
import net.kroia.stockmarket.minecraft.item.custom.NewspaperItem;
import net.kroia.stockmarket.minecraft.item.custom.software.TradingSoftware;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
//import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

import java.util.function.Supplier;

public class StockMarketItems {
    // 1.19.4
    public static final Supplier<RegistrarManager> MANAGER = Suppliers.memoize(() -> RegistrarManager.get(StockMarketMod.MOD_ID));
    public static final Registrar<Item> ITEMS = MANAGER.get().get(Registries.ITEM);

    // 1.19.3 or below
    //public static final Supplier<Registries> REGISTRIES = Suppliers.memoize(() -> Registries.get(BankSystemMod.MOD_ID));
    //public static final Registrar<Item> ITEMS = REGISTRIES.get().get(Registry.ITEM_KEY);

    private static boolean initialized = false;
    public static void init(){
        // Force the class to be loaded to initialize static fields
        if(initialized) return;
        initialized = true;
        registerIndexLook();
    }

    /** Names of the index icon symbols (textures/item/index_symbols/&lt;name&gt;.png), in the order of the icon editor grid. */
    public static final java.util.List<String> INDEX_SYMBOLS = java.util.List.of(
            "arrow_up", "arrow_down", "arrow_left", "arrow_right", "chart_line", "bars", "star", "circle", "square", "diamond",
            "cross", "plus", "coin", "gem", "leaf", "wheat", "pickaxe", "flame",
            // SM-474: appended, never reorder (looks store the symbol id, the order is only the grid order)
            "ingot", "apple", "log", "dust", "bone", "potion", "sword", "fish", "skull", "eye",
            "brick", "bag", "crown", "shield", "bell", "house", "chest", "anchor", "book", "key");

    /** SM-465: registers the index item as a layered base (empty white card) and the symbols its layers can use. */
    private static void registerIndexLook() {
        // SM-517: one toggle line per variant (a toggled continuation line would break the statement)
        ResourceLocation base = ResourceLocation.fromNamespaceAndPath(StockMarketMod.MOD_ID, "item/index_card"); // mc<=1.21.10
        //Identifier base = Identifier.fromNamespaceAndPath(StockMarketMod.MOD_ID, "item/index_card"); // mc>=1.21.11
        net.kroia.modutilities.layered.LayeredLookRegistry.registerBase(INDEX_ITEM::get, base);
        net.kroia.modutilities.layered.LayeredLookRegistry.registerSymbols(StockMarketMod.MOD_ID, "index_symbols", INDEX_SYMBOLS);
    }

    // Software
    public static final RegistrySupplier<Item> TRADING_SOFTWARE = registerItem(TradingSoftware.NAME, TradingSoftware::new);

    /** Newspaper (T-074): right-click opens the news screen. */
    public static final RegistrySupplier<Item> NEWSPAPER = registerItem(NewspaperItem.NAME, NewspaperItem::new);


    /** Index icon carrier (SM-465): empty white square, no creative tab, no recipe. */
    public static final RegistrySupplier<Item> INDEX_ITEM = registerItem(IndexItem.NAME, IndexItem::new);

    public static <T extends Item> RegistrySupplier<T> registerItem(String name, Supplier<T> item)
    {
        //BankSystemMod.LOGGER.info("Registering Item: " + name);
        return ITEMS.register(ResourceLocation.fromNamespaceAndPath(StockMarketMod.MOD_ID, name), item); // mc<=1.21.10
        //return ITEMS.register(Identifier.fromNamespaceAndPath(StockMarketMod.MOD_ID, name), item); // mc>=1.21.11
    }
    public static <T extends Block> RegistrySupplier<Item> registerBlockItem(String name, RegistrySupplier<T> block)
    {
        //return registerItem(name, () -> new BlockItem(block.get(), new Item.Properties().tab(BankSystemCreativeModeTab.BANK_SYSTEM_TAB))); // 1.19.3 or below
        // RegistryCompat: no-op on 1.21.1, applies setId + block description prefix on 1.21.2+
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(StockMarketMod.MOD_ID, name); // mc<=1.21.10
        //Identifier id = Identifier.fromNamespaceAndPath(StockMarketMod.MOD_ID, name); // mc>=1.21.11
        return registerItem(name, () -> new BlockItem(block.get(),
                RegistryCompat.blockItemProperties(new Item.Properties().arch$tab(StockMarketCreativeModeTab.STOCK_MARKET_TAB), id)));
    }
}
