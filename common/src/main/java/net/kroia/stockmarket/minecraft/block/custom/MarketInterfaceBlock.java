package net.kroia.stockmarket.minecraft.block.custom;

import net.kroia.modutilities.RegistryCompat;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.minecraft.entity.custom.MarketInterfaceBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Market Interface: lets a CC: Tweaked computer next to it read prices and trade with the accounts of the player who
 * placed it. Always registered; without CC: Tweaked it does nothing, which the tooltip says.
 */
public class MarketInterfaceBlock extends Block implements EntityBlock {

    public static final String NAME = "market_interface_block";
    public static final EnumProperty<Direction> FACING = BlockStateProperties.HORIZONTAL_FACING;

    public MarketInterfaceBlock() {
        super(RegistryCompat.blockProperties(Properties.ofFullCopy(net.minecraft.world.level.block.Blocks.CHEST).isRedstoneConductor((state, level, pos) -> false),
                //ResourceLocation.fromNamespaceAndPath(StockMarketMod.MOD_ID, NAME))); // mc<=1.21.10
                Identifier.fromNamespaceAndPath(StockMarketMod.MOD_ID, NAME))); // mc>=1.21.11
        this.registerDefaultState(this.defaultBlockState().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    /** The front (screen) faces the player. */
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return this.defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new MarketInterfaceBlockEntity(pos, state);
    }

    /** The placer becomes the owner; a placement without a player leaves the block without one. */
    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (!level.isClientSide() && level.getBlockEntity(pos) instanceof MarketInterfaceBlockEntity be)
            be.setOwner(placer instanceof ServerPlayer player ? player.getUUID() : null);
    }

    /** Right-click opens the settings screen (owner and admins; anybody else gets a message). */
    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.getBlockEntity(pos) instanceof MarketInterfaceBlockEntity be)
            return net.kroia.banksystem.integration.computercraft.settings.InterfaceSettingsAccess.open(level, player, pos, be);
        return InteractionResult.PASS;
    }

    /** The block's item: since 1.21.5 only items have a tooltip method, so the tooltip lives here for every version. */
    public static class TooltipItem extends net.minecraft.world.item.BlockItem {
        public TooltipItem(Block block, Item.Properties properties) {
            super(block, properties);
        }

        //@Override // mc<=1.21.4
        //public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip, TooltipFlag flag) { addLines(tooltip::add); super.appendHoverText(stack, context, tooltip, flag); } // mc<=1.21.4
        @Override // mc>=1.21.5
        public void appendHoverText(ItemStack stack, Item.TooltipContext context, net.minecraft.world.item.component.TooltipDisplay display, java.util.function.Consumer<Component> tooltip, TooltipFlag flag) { addLines(tooltip); super.appendHoverText(stack, context, display, tooltip, flag); } // mc>=1.21.5

        private static void addLines(java.util.function.Consumer<Component> tooltip) {
            tooltip.accept(Component.translatable("block." + StockMarketMod.MOD_ID + "." + NAME + ".tooltip").withStyle(net.minecraft.ChatFormatting.GOLD));
            tooltip.accept(Component.translatable("block." + StockMarketMod.MOD_ID + "." + NAME + ".tooltip.owner").withStyle(net.minecraft.ChatFormatting.GRAY));
        }
    }
}
