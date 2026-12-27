package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.stockmarket.util.PriceHistoryData;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class MarketsRequest extends StockMarketGenericRequest<Integer, MarketsRequest.OutputData> {

    /**
     * @param markets   every market of the server
     * @param wrongItem SM-256: the markets closed because their item is missing or changed, with the name of the
     *                  item they were created for. Only the management screen shows them.
     */
    public record OutputData(List<ItemID> markets, Map<ItemID, Component> wrongItem) {
        /** @return whether the server has a market of this item */
        public boolean contains(ItemID marketID) {
            return markets.contains(marketID);
        }
    }


    @Override
    public String getRequestTypeID() {
        return MarketsRequest.class.getName();
    }

    @Override
    protected OutputData getDefaultResponse() {
        return new OutputData(List.of(), Map.of());
    }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(Integer input, String slaveID, UUID playerSender) {
        if(needsRoutingToMaster() && !MultiServerUtils.canInteractWithStockMarket(playerSender)) {
            // SM-256: the marks go out anyway, a display on such a slave must not show the wrong item either
            return CompletableFuture.completedFuture(new OutputData(List.of(), wrongItemMarkets()));
        }
        Map<ItemID, Component> wrongItem = wrongItemMarkets();
        return CompletableFuture.completedFuture(new OutputData(getServerMarketManager().getAvailableMarketIDs(), wrongItem));
    }

    private Map<ItemID, Component> wrongItemMarkets() {
        return getServerMarketManager() instanceof ServerMarketManager manager ? manager.getWrongItemMarkets() : Map.of();
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Integer input) {
        ByteBufCodecs.INT.encode(buf, input);
    }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, OutputData output) {
        ExtraCodecUtils.listStreamCodec(ItemID.STREAM_CODEC).encode(buf, output.markets());
        buf.writeVarInt(output.wrongItem().size());
        output.wrongItem().forEach((id, name) -> {
            ItemID.STREAM_CODEC.encode(buf, id);
            ComponentSerialization.STREAM_CODEC.encode(buf, name);
        });
    }

    @Override
    public Integer decodeInput(RegistryFriendlyByteBuf buf) {
        return ByteBufCodecs.INT.decode(buf);
    }

    @Override
    public OutputData decodeOutput(RegistryFriendlyByteBuf buf) {
        List<ItemID> markets = ExtraCodecUtils.listStreamCodec(ItemID.STREAM_CODEC).decode(buf);
        Map<ItemID, Component> wrongItem = new HashMap<>();
        for (int i = buf.readVarInt(); i > 0; i--)
            wrongItem.put(ItemID.STREAM_CODEC.decode(buf), ComponentSerialization.STREAM_CODEC.decode(buf));
        return new OutputData(markets, wrongItem);
    }
}
