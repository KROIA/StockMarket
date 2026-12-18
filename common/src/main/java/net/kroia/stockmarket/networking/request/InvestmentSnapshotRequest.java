package net.kroia.stockmarket.networking.request;

import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-433: one snapshot of an investment account ({@link InvestmentSnapshot}), valued at the last prices. Runs on the
 * master (slaves forward it); refused for untrusted slaves, like the order requests (the slave sets the sender).
 * Answers null when the sender may not use the account.
 */
public class InvestmentSnapshotRequest extends StockMarketGenericRequest<Integer, @Nullable InvestmentSnapshot>
{
    private static final StreamCodec<RegistryFriendlyByteBuf, InvestmentSnapshot> OUTPUT_CODEC =
            ExtraCodecUtils.nullable(InvestmentSnapshot.STREAM_CODEC);

    @Override
    public String getRequestTypeID() { return InvestmentSnapshotRequest.class.getName(); }

    @Override
    protected @Nullable InvestmentSnapshot getDefaultResponse() { return null; }

    /** @param accountNr the bank / investment account number */
    @Override
    public CompletableFuture<@Nullable InvestmentSnapshot> handleOnMasterServer(Integer accountNr, String slaveID, @Nullable UUID playerSender)
    {
        if (InvestmentTransferRequest.gate(this, slaveID, playerSender, accountNr, "InvestmentSnapshotRequest") != InvestmentManager.Result.SUCCESS)
            return CompletableFuture.completedFuture(null);
        return CompletableFuture.completedFuture(BACKEND_INSTANCES.INVESTMENT_MANAGER.snapshot(accountNr));
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, Integer input) { ByteBufCodecs.VAR_INT.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, @Nullable InvestmentSnapshot output) { OUTPUT_CODEC.encode(buf, output); }

    @Override
    public Integer decodeInput(RegistryFriendlyByteBuf buf) { return ByteBufCodecs.VAR_INT.decode(buf); }

    @Override
    public @Nullable InvestmentSnapshot decodeOutput(RegistryFriendlyByteBuf buf) { return OUTPUT_CODEC.decode(buf); }
}
