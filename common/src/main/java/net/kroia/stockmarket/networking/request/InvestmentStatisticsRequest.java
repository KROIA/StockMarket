package net.kroia.stockmarket.networking.request;

import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentStatistics;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-435: the statistics of an investment account with the profit series of a time range ({@link InvestmentStatistics}).
 * Runs on the master (slaves forward it); refused for untrusted slaves like the other investment requests. Answers
 * null when the sender may not use the account.
 */
public class InvestmentStatisticsRequest extends StockMarketGenericRequest<InvestmentStatisticsRequest.InputData, @Nullable InvestmentStatistics>
{
    /**
     * @param accountNr bank / investment account number
     * @param fromMs    start of the profit series range (epoch milliseconds)
     * @param toMs      end of the range
     */
    public record InputData(int accountNr, long fromMs, long toMs)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, InputData::accountNr,
                ByteBufCodecs.VAR_LONG, InputData::fromMs,
                ByteBufCodecs.VAR_LONG, InputData::toMs,
                InputData::new);
    }

    private static final StreamCodec<RegistryFriendlyByteBuf, InvestmentStatistics> OUTPUT_CODEC =
            ExtraCodecUtils.nullable(InvestmentStatistics.STREAM_CODEC);

    @Override
    public String getRequestTypeID() { return InvestmentStatisticsRequest.class.getName(); }

    @Override
    protected @Nullable InvestmentStatistics getDefaultResponse() { return null; }

    @Override
    public CompletableFuture<@Nullable InvestmentStatistics> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        if (InvestmentTransferRequest.gate(this, slaveID, playerSender, in.accountNr, "InvestmentStatisticsRequest") != InvestmentManager.Result.SUCCESS)
            return CompletableFuture.completedFuture(null);
        return BACKEND_INSTANCES.INVESTMENT_MANAGER.statistics(in.accountNr, in.fromMs, in.toMs);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) { InputData.STREAM_CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, @Nullable InvestmentStatistics output) { OUTPUT_CODEC.encode(buf, output); }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) { return InputData.STREAM_CODEC.decode(buf); }

    @Override
    public @Nullable InvestmentStatistics decodeOutput(RegistryFriendlyByteBuf buf) { return OUTPUT_CODEC.decode(buf); }
}
