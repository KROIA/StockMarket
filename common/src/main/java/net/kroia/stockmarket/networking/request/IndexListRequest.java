package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-462: the indices (definitions, effective state, price), read by clients and slaves. The master owns them;
 * slaves forward the request, so there is no separate sync. Every player may read them (the trade view lists them);
 * nothing here changes anything.
 * <p>
 * Input: an item to list only the indices that contain it (the warning list before a market is removed, I13), or
 * {@link ItemID#INVALID_ID} for all of them.
 */
public class IndexListRequest extends StockMarketGenericRequest<ItemID, List<IndexTrading.Info>>
{
    private static final StreamCodec<RegistryFriendlyByteBuf, List<IndexTrading.Info>> LIST_CODEC =
            ExtraCodecUtils.listStreamCodec(IndexTrading.Info.STREAM_CODEC);

    @Override
    public String getRequestTypeID() { return IndexListRequest.class.getName(); }

    @Override
    protected List<IndexTrading.Info> getDefaultResponse() { return List.of(); }

    @Override
    public CompletableFuture<List<IndexTrading.Info>> handleOnMasterServer(ItemID containing, String slaveID, @Nullable UUID playerSender)
    {
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        if (manager == null) return CompletableFuture.completedFuture(List.of());
        IndexTrading indices = manager.indices();
        List<IndexTrading.Info> list = new ArrayList<>();
        if (containing == null || !containing.isValid()) list.addAll(indices.infos());
        else for (IndexDefinition d : indices.containing(containing)) list.add(indices.info(d));
        return CompletableFuture.completedFuture(list);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, ItemID input) { ItemID.STREAM_CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, List<IndexTrading.Info> output) { LIST_CODEC.encode(buf, output); }

    @Override
    public ItemID decodeInput(RegistryFriendlyByteBuf buf) { return ItemID.STREAM_CODEC.decode(buf); }

    @Override
    public List<IndexTrading.Info> decodeOutput(RegistryFriendlyByteBuf buf) { return LIST_CODEC.decode(buf); }
}
