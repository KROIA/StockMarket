package net.kroia.stockmarket.minecraft.item.custom;

import net.kroia.modutilities.RegistryCompat;
import net.kroia.stockmarket.StockMarketMod;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.world.item.Item;

import net.minecraft.resources.Identifier; // mc>=1.21.11

/**
 * SM-465 (design I18): the item that stands for an investment index. An empty white square without creative tab,
 * recipe or function; its look (symbol layers) is the ModUtilities {@code LayeredLook} data component, set by the
 * client when it draws an index icon (see {@code IndexIcons}). Registered as a layered base in
 * {@code StockMarketItems}.
 */
public class IndexItem extends Item {

    /** Registry name of the item ({@code stockmarket:index}). */
    public static final String NAME = "index";

    public IndexItem() {
        // no creative tab: the item is an icon carrier only
        super(RegistryCompat.itemProperties(new Properties(),
                //ResourceLocation.fromNamespaceAndPath(StockMarketMod.MOD_ID, NAME))); // mc<=1.21.10
                Identifier.fromNamespaceAndPath(StockMarketMod.MOD_ID, NAME))); // mc>=1.21.11
    }
}
