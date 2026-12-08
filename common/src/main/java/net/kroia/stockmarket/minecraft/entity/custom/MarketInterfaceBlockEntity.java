package net.kroia.stockmarket.minecraft.entity.custom;

import net.kroia.banksystem.integration.computercraft.settings.InterfaceLimit;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsHolder;
import net.kroia.modutilities.NbtCompat;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceHost;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceLogic;
import net.kroia.stockmarket.minecraft.entity.StockMarketEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * The Market Interface block: stores its owner (the player who placed it) and the owner's settings (which accounts and rights the scripts get, a max order size; default none, edited in the screen that right-click opens). The Lua API ({@link MarketInterfaceLogic})
 * is reached through the CC: Tweaked peripheral, which the loader glue registers only when CC is installed. No stored account.
 */
public class MarketInterfaceBlockEntity extends BlockEntity implements MarketInterfaceHost, InterfaceSettingsHolder {

    private final MarketInterfaceLogic logic = new MarketInterfaceLogic(this);
    private @Nullable UUID owner = null;
    private InterfaceSettings settings = new InterfaceSettings();

    public MarketInterfaceBlockEntity(BlockPos pos, BlockState state) {
        super(StockMarketEntities.MARKET_INTERFACE_BLOCK_ENTITY.get(), pos, state);
    }

    public MarketInterfaceLogic getLogic() {
        return logic;
    }

    @Override
    public @Nullable UUID owner() {
        return owner;
    }

    // ---------------------------------------------------------------- InterfaceSettingsHolder

    @Override public InterfaceSettings settings() { return settings; }
    @Override public void setSettings(InterfaceSettings settings) { this.settings = settings; setChanged(); }
    /** Only trading: no items move through this block, so DEPOSIT / WITHDRAW would gate nothing (READ is implied). */
    @Override public List<InterfaceRight> offeredRights() { return List.of(InterfaceRight.TRADE); }
    @Override public List<InterfaceLimit> offeredLimits() { return List.of(new InterfaceLimit(MarketInterfaceLogic.LIMIT_MAX_ORDER_SIZE, "gui.stockmarket.interface_settings.max_order_size")); }
    @Override public net.minecraft.network.chat.Component settingsTitle() { return net.minecraft.network.chat.Component.translatable("gui.stockmarket.interface_settings.title.market_interface"); }

    /** Set when the block is placed: the placing player, or null (a machine, /setblock) which leaves the block without an owner. */
    public void setOwner(@Nullable UUID owner) {
        this.owner = owner;
        setChanged();
    }

    @Override // mc<=1.21.5
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider pRegistries) { super.loadAdditional(tag, pRegistries); loadState(tag); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void loadAdditional(net.minecraft.world.level.storage.ValueInput input) { super.loadAdditional(input); loadState(net.kroia.modutilities.NbtCompat.readAll(input)); } // mc>=1.21.6

    private void loadState(CompoundTag tag) {
        owner = tag.contains("Owner") ? NbtCompat.getUUID(tag, "Owner") : null;
        settings = tag.contains("Settings") ? InterfaceSettings.load(NbtCompat.getCompound(tag, "Settings")) : new InterfaceSettings();
    }

    @Override // mc<=1.21.5
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider pRegistries) { super.saveAdditional(tag, pRegistries); saveState(tag); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput output) { super.saveAdditional(output); CompoundTag tag = new CompoundTag(); saveState(tag); net.kroia.modutilities.NbtCompat.writeAll(output, tag); } // mc>=1.21.6

    private void saveState(CompoundTag tag) {
        if (owner != null)
            NbtCompat.putUUID(tag, "Owner", owner);
        tag.put("Settings", settings.save());
    }
}
