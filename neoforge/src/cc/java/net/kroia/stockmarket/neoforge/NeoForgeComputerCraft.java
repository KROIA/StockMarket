package net.kroia.stockmarket.neoforge;

import dan200.computercraft.api.peripheral.PeripheralCapability;
import net.kroia.stockmarket.integration.computercraft.cc.MarketInterfacePeripheral;
import net.kroia.stockmarket.minecraft.entity.StockMarketEntities;
import net.kroia.stockmarket.minecraft.entity.custom.MarketInterfaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

/** CC: Tweaked peripheral registration. Call only when CC is installed (ComputerCraftSupport.isInstalled()). */
public final class NeoForgeComputerCraft {

    private NeoForgeComputerCraft() {}

    public static void register(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(
                PeripheralCapability.get(),
                (BlockEntityType<MarketInterfaceBlockEntity>) (BlockEntityType<?>) StockMarketEntities.MARKET_INTERFACE_BLOCK_ENTITY.get(),
                (be, side) -> new MarketInterfacePeripheral(be));
        // SM-447: the display block's view control
        event.registerBlockEntity(
                PeripheralCapability.get(),
                (BlockEntityType<net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity>) (BlockEntityType<?>) StockMarketEntities.STOCKMARKET_DISPLAY_BLOCK_ENTITY.get(),
                (be, side) -> new net.kroia.stockmarket.integration.computercraft.cc.MarketDisplayPeripheral(be));
        net.kroia.stockmarket.StockMarketMod.LOGGER.info("[ComputerCraft] integration active: Market Interface and Market Display peripherals registered");
    }
}
