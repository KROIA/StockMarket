package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-433: places an investment market order, or closes an item's position with one. Runs on the master (slaves
 * forward it); refused for untrusted slaves like orders. Same account right as {@link InvestmentTransferRequest}.
 * The player's trade cooldown and the market's max order volume apply.
 */
public class InvestmentOrderRequest extends StockMarketGenericRequest<InvestmentOrderRequest.InputData, InvestmentManager.Result>
{
    /**
     * @param accountNr bank / investment account number
     * @param itemID    the market item
     * @param volume    raw signed volume (+ long, − short); ignored for a close
     * @param isolated  margin mode of an opening order
     * @param leverage  leverage of an opening order
     * @param close     true = close the whole position (cut to the max order volume)
     */
    public record InputData(int accountNr, ItemID itemID, long volume, boolean isolated, int leverage, boolean close)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, InputData::accountNr,
                ItemID.STREAM_CODEC, InputData::itemID,
                ByteBufCodecs.VAR_LONG, InputData::volume,
                ByteBufCodecs.BOOL, InputData::isolated,
                ByteBufCodecs.VAR_INT, InputData::leverage,
                ByteBufCodecs.BOOL, InputData::close,
                InputData::new);
    }

    @Override
    public String getRequestTypeID() { return InvestmentOrderRequest.class.getName(); }

    @Override
    protected InvestmentManager.Result getDefaultResponse() { return InvestmentManager.Result.NO_PERMISSION; }

    @Override
    public CompletableFuture<InvestmentManager.Result> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender)
    {
        InvestmentManager.Result result = InvestmentTransferRequest.gate(this, slaveID, playerSender, input.accountNr, "InvestmentOrderRequest");
        if (result == InvestmentManager.Result.SUCCESS)
        {
            InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
            result = input.close
                    ? manager.closePosition(input.accountNr, input.itemID, playerSender)
                    : manager.placeMarketOrder(input.accountNr, input.itemID, input.volume, input.isolated, input.leverage, playerSender);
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
