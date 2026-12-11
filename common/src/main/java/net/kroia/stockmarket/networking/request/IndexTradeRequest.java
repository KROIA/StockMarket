package net.kroia.stockmarket.networking.request;

import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-462: a player's actions on an index position: market order, close, stop loss, and money between the main balance
 * and the index's isolated pool. Runs on the master (slaves forward it); refused for untrusted slaves like orders.
 * Same account right as {@link InvestmentTransferRequest}. The answer is the usual {@link InvestmentManager.Result}.
 */
public class IndexTradeRequest extends StockMarketGenericRequest<IndexTradeRequest.InputData, InvestmentManager.Result>
{
    /** What to do. */
    public enum Kind { MARKET, CLOSE, SET_STOP_LOSS, CLEAR_STOP_LOSS, TO_ISOLATED, FROM_ISOLATED }

    /**
     * @param accountNr bank / investment account number
     * @param indexId   the index
     * @param kind      the action
     * @param amount    MARKET: raw signed index units (+ buy, − sell); SET_STOP_LOSS: the trigger index price (signed);
     *                  TO / FROM_ISOLATED: raw money &gt; 0; ignored otherwise
     * @param isolated  MARKET: margin mode of an opening order
     * @param leverage  MARKET: leverage of an opening order
     */
    public record InputData(int accountNr, int indexId, Kind kind, long amount, boolean isolated, int leverage)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, InputData::accountNr,
                ByteBufCodecs.VAR_INT, InputData::indexId,
                ExtraCodecUtils.enumStreamCodec(Kind.class), InputData::kind,
                ByteBufCodecs.VAR_LONG, InputData::amount,
                ByteBufCodecs.BOOL, InputData::isolated,
                ByteBufCodecs.VAR_INT, InputData::leverage,
                InputData::new);
    }

    @Override
    public String getRequestTypeID() { return IndexTradeRequest.class.getName(); }

    @Override
    protected InvestmentManager.Result getDefaultResponse() { return InvestmentManager.Result.NO_PERMISSION; }

    @Override
    public CompletableFuture<InvestmentManager.Result> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        InvestmentManager.Result result = InvestmentTransferRequest.gate(this, slaveID, playerSender, in.accountNr, "IndexTradeRequest");
        if (result == InvestmentManager.Result.SUCCESS)
        {
            var indices = BACKEND_INSTANCES.INVESTMENT_MANAGER.indices();
            result = switch (in.kind)
            {
                case MARKET -> indices.placeMarketOrder(in.accountNr, in.indexId, in.amount, in.isolated, in.leverage, playerSender);
                case CLOSE -> indices.closePosition(in.accountNr, in.indexId, playerSender);
                case SET_STOP_LOSS -> indices.setStopLoss(in.accountNr, in.indexId, in.amount, false);
                case CLEAR_STOP_LOSS -> indices.setStopLoss(in.accountNr, in.indexId, 0, true);
                case TO_ISOLATED -> indices.transferIsolated(in.accountNr, in.indexId, true, in.amount);
                case FROM_ISOLATED -> indices.transferIsolated(in.accountNr, in.indexId, false, in.amount);
            };
        }
        return CompletableFuture.completedFuture(result);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) { InputData.STREAM_CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, InvestmentManager.Result output) { InvestmentTransferRequest.RESULT_CODEC.encode(buf, output); }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) { return InputData.STREAM_CODEC.decode(buf); }

    @Override
    public InvestmentManager.Result decodeOutput(RegistryFriendlyByteBuf buf) { return InvestmentTransferRequest.RESULT_CODEC.decode(buf); }
}
