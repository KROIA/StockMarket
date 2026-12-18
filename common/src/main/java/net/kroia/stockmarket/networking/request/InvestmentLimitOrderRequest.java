package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-434: the resting investment orders of an item: place and cancel a limit entry, place, change and remove a take
 * profit, set, change and remove the stop loss. Runs on the master (slaves forward it); refused for untrusted slaves
 * like orders. Same account right as {@link InvestmentTransferRequest}.
 */
public class InvestmentLimitOrderRequest extends StockMarketGenericRequest<InvestmentLimitOrderRequest.InputData, InvestmentManager.Result>
{
    /** What the request does. */
    public enum Action
    {
        /** Limit entry: signed {@code volume}, {@code price}, {@code isolated}, {@code leverage}. */
        PLACE_LIMIT,
        /** Take profit: {@code volume} (amount), {@code price}. */
        PLACE_TAKE_PROFIT,
        /** New amount and price of order {@code orderId} (entry or take profit): {@code volume} (amount), {@code price}. */
        CHANGE,
        /** Cancels order {@code orderId}. */
        CANCEL,
        /** Stop loss at {@code price}; 0 removes it. */
        SET_STOP_LOSS
    }

    /**
     * @param accountNr bank / investment account number
     * @param itemID    the market item
     * @param action    what to do
     * @param orderId   the resting order for CHANGE and CANCEL, else ignored
     * @param volume    raw volume (see {@link Action})
     * @param price     raw limit or trigger price
     * @param isolated  margin mode of a limit entry
     * @param leverage  leverage of a limit entry
     */
    public record InputData(int accountNr, ItemID itemID, Action action, long orderId, long volume, long price,
                            boolean isolated, int leverage)
    {
        private static final StreamCodec<RegistryFriendlyByteBuf, Action> ACTION_CODEC = ExtraCodecUtils.enumStreamCodec(Action.class);

        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.of(
                (buf, d) -> {
                    buf.writeVarInt(d.accountNr);
                    ItemID.STREAM_CODEC.encode(buf, d.itemID);
                    ACTION_CODEC.encode(buf, d.action);
                    buf.writeVarLong(d.orderId);
                    buf.writeLong(d.volume);
                    buf.writeLong(d.price);
                    buf.writeBoolean(d.isolated);
                    buf.writeVarInt(d.leverage);
                },
                buf -> new InputData(buf.readVarInt(), ItemID.STREAM_CODEC.decode(buf), ACTION_CODEC.decode(buf),
                        buf.readVarLong(), buf.readLong(), buf.readLong(), buf.readBoolean(), buf.readVarInt()));
    }

    @Override
    public String getRequestTypeID() { return InvestmentLimitOrderRequest.class.getName(); }

    @Override
    protected InvestmentManager.Result getDefaultResponse() { return InvestmentManager.Result.NO_PERMISSION; }

    @Override
    public CompletableFuture<InvestmentManager.Result> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        InvestmentManager.Result result = InvestmentTransferRequest.gate(this, slaveID, playerSender, in.accountNr, "InvestmentLimitOrderRequest");
        if (result == InvestmentManager.Result.SUCCESS)
        {
            InvestmentManager m = BACKEND_INSTANCES.INVESTMENT_MANAGER;
            result = switch (in.action)
            {
                case PLACE_LIMIT -> m.placeLimitOrder(in.accountNr, in.itemID, in.volume, in.price, in.isolated, in.leverage, playerSender);
                case PLACE_TAKE_PROFIT -> m.placeTakeProfit(in.accountNr, in.itemID, in.volume, in.price, playerSender);
                case CHANGE -> m.changeOrder(in.accountNr, in.itemID, in.orderId, in.volume, in.price, playerSender);
                case CANCEL -> m.cancelOrder(in.accountNr, in.itemID, in.orderId);
                case SET_STOP_LOSS -> m.setStopLoss(in.accountNr, in.itemID, in.price);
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
