package net.kroia.stockmarket.networking.entity;

import dev.architectury.networking.NetworkManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;
import net.kroia.stockmarket.util.StockMarketNetworkPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.NotNull;

public class UpdateStockMarketDisplayConfigPacket extends StockMarketNetworkPacket {

    public static final Type<UpdateStockMarketDisplayConfigPacket> TYPE =
            //new Type<>(ResourceLocation.fromNamespaceAndPath(StockMarketMod.MOD_ID, "update_stockmarket_display_config_packet")); // mc<=1.21.10
            new Type<>(Identifier.fromNamespaceAndPath(StockMarketMod.MOD_ID, "update_stockmarket_display_config_packet")); // mc>=1.21.11

    public static final StreamCodec<RegistryFriendlyByteBuf, UpdateStockMarketDisplayConfigPacket> STREAM_CODEC =
            StreamCodec.composite(
                    BlockPos.STREAM_CODEC, p -> p.pos,
                    ByteBufCodecs.STRING_UTF8, p -> p.displayType,
                    ByteBufCodecs.SHORT, p -> p.itemIdShort,
                    ByteBufCodecs.SHORT, p -> p.secondItemIdShort,
                    UpdateStockMarketDisplayConfigPacket::new
            );

    private final BlockPos pos;
    private final String displayType;
    private final short itemIdShort;
    private final short secondItemIdShort;

    public UpdateStockMarketDisplayConfigPacket(BlockPos pos, String displayType, short itemIdShort, short secondItemIdShort) {
        super();
        this.pos = pos;
        this.displayType = displayType;
        this.itemIdShort = itemIdShort;
        this.secondItemIdShort = secondItemIdShort;
    }

    @Override
    protected boolean needsRoutingToMaster() { return false; }

    public static void sendToServer(BlockPos pos, String displayType, short itemIdShort, short secondItemIdShort) {
        new UpdateStockMarketDisplayConfigPacket(pos, displayType, itemIdShort, secondItemIdShort).sendToServer();
    }

    @Override
    protected void handleOnServer(NetworkManager.PacketContext context) {
        ServerPlayer player = (ServerPlayer) context.getPlayer();
        if (!player.level().isLoaded(this.pos)) return; // never load a chunk for a client-sent position

        BlockEntity blockEntity = player.level().getBlockEntity(this.pos);
        // SM-376: reach is measured to the whole screen, not only its top-left block
        if (blockEntity instanceof StockMarketDisplayBlockEntity displayEntity
                && displayEntity.isWithinReach(player.position())) {
            StockMarketDisplayBlockEntity.DisplayType type =
                    StockMarketDisplayBlockEntity.DisplayType.fromId(this.displayType);
            // SM-500: a negative short is an index key; 0 = none (the second item keeps -1 = none, an index is never a pair item)
            ItemID itemID = (this.itemIdShort != 0) ? StockMarketDisplayBlockEntity.idFromShort(this.itemIdShort) : null;
            ItemID secondItemID = (this.secondItemIdShort >= 0) ? new ItemID(this.secondItemIdShort) : null;
            if (type != StockMarketDisplayBlockEntity.DisplayType.NONE && itemID != null) {
                displayEntity.setConfig(type, itemID, secondItemID);
            }
        }
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
