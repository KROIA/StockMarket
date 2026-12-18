package net.kroia.stockmarket.fabric;

import dan200.computercraft.api.peripheral.IPeripheral;
import net.kroia.stockmarket.integration.computercraft.cc.MarketInterfacePeripheral;
import net.kroia.stockmarket.minecraft.entity.StockMarketEntities;
import net.kroia.stockmarket.minecraft.entity.custom.MarketInterfaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** CC: Tweaked peripheral registration. Call only when CC is installed (ComputerCraftSupport.isInstalled()). */
public final class FabricComputerCraft {

    private FabricComputerCraft() {}

    public static void register() {
        // CC's PeripheralLookup.get() is exactly this lookup; opening it here needs only the plain core-api jar, not CC's
        // remapped fabric-api jar (whose Loom version 1.21.11's Loom refuses).
        net.fabricmc.fabric.api.lookup.v1.block.BlockApiLookup.get(
                //net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("computercraft", "peripheral"), // mc<=1.21.10
                net.minecraft.resources.Identifier.fromNamespaceAndPath("computercraft", "peripheral"), // mc>=1.21.11
                IPeripheral.class, net.minecraft.core.Direction.class).registerForBlockEntity(
                (be, direction) -> new MarketInterfacePeripheral(be),
                (BlockEntityType<MarketInterfaceBlockEntity>) (BlockEntityType<?>) StockMarketEntities.MARKET_INTERFACE_BLOCK_ENTITY.get());
        // SM-447: the display block's view control
        net.fabricmc.fabric.api.lookup.v1.block.BlockApiLookup.get(
                //net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("computercraft", "peripheral"), // mc<=1.21.10
                net.minecraft.resources.Identifier.fromNamespaceAndPath("computercraft", "peripheral"), // mc>=1.21.11
                IPeripheral.class, net.minecraft.core.Direction.class).registerForBlockEntity(
                (be, direction) -> new net.kroia.stockmarket.integration.computercraft.cc.MarketDisplayPeripheral(be),
                (BlockEntityType<net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity>) (BlockEntityType<?>) StockMarketEntities.STOCKMARKET_DISPLAY_BLOCK_ENTITY.get());
        net.kroia.stockmarket.StockMarketMod.LOGGER.info("[ComputerCraft] integration active: Market Interface and Market Display peripherals registered");
    }
}
