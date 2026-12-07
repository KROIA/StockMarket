package net.kroia.stockmarket.fabric;

import dan200.computercraft.api.peripheral.PeripheralLookup;
import net.kroia.stockmarket.integration.computercraft.cc.MarketInterfacePeripheral;
import net.kroia.stockmarket.minecraft.entity.StockMarketEntities;
import net.kroia.stockmarket.minecraft.entity.custom.MarketInterfaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** CC: Tweaked peripheral registration. Call only when CC is installed (ComputerCraftSupport.isInstalled()). */
public final class FabricComputerCraft {

    private FabricComputerCraft() {}

    public static void register() {
        PeripheralLookup.get().registerForBlockEntity(
                (be, direction) -> new MarketInterfacePeripheral(be),
                (BlockEntityType<MarketInterfaceBlockEntity>) (BlockEntityType<?>) StockMarketEntities.MARKET_INTERFACE_BLOCK_ENTITY.get());
    }
}
