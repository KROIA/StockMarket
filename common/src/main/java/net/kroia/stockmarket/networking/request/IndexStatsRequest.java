package net.kroia.stockmarket.networking.request;

import net.kroia.modutilities.networking.ExtraCodecUtils;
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
 * SM-470: position count, queued order count and open interest of the indices, for the admin screens (delete
 * warnings, open interest row of the index settings). Right: StockMarket admin; read only, so untrusted slaves may ask.
 * Input: an index number, or -1 for all indices.
 */
public class IndexStatsRequest extends StockMarketGenericRequest<Integer, List<IndexTrading.Stats>>
{
    private static final StreamCodec<RegistryFriendlyByteBuf, List<IndexTrading.Stats>> LIST_CODEC =
            ExtraCodecUtils.listStreamCodec(IndexTrading.Stats.STREAM_CODEC);

    @Override
    public String getRequestTypeID() { return IndexStatsRequest.class.getName(); }

    @Override
    protected List<IndexTrading.Stats> getDefaultResponse() { return List.of(); }

    @Override
    public CompletableFuture<List<IndexTrading.Stats>> handleOnMasterServer(Integer indexId, String slaveID, @Nullable UUID playerSender)
    {
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        if (manager == null || playerSender == null || !playerIsAdmin(playerSender))
            return CompletableFuture.completedFuture(List.of());
        IndexTrading indices = manager.indices();
        List<IndexTrading.Stats> out = new ArrayList<>();
        for (var d : indices.all())
            if (indexId < 0 || d.id == indexId) out.add(indices.stats(d));
        return CompletableFuture.completedFuture(out);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Integer input) { buf.writeInt(input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, List<IndexTrading.Stats> output) { LIST_CODEC.encode(buf, output); }

    @Override
    public Integer decodeInput(RegistryFriendlyByteBuf buf) { return buf.readInt(); }

    @Override
    public List<IndexTrading.Stats> decodeOutput(RegistryFriendlyByteBuf buf) { return LIST_CODEC.decode(buf); }
}
