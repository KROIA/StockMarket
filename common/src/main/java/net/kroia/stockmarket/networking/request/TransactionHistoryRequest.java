package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.data.table.record.OrderRecordStruct;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Fetches all completed trades for a specific market (all players).
 * Provides market-wide transaction transparency.
 */
public class TransactionHistoryRequest extends StockMarketGenericRequest<TransactionHistoryRequest.InputData, TransactionHistoryRequest.OutputData> {

    /** SM-540: the most rows one request returns (the panel asks for this many). */
    private static final int MAX_RESULTS = 100;
    /** SM-540: the user of every sent row. */
    private static final UUID NOBODY = new UUID(0, 0);

    /**
     * @param itemID     the market to query transactions for
     * @param maxResults maximum number of records to return
     */
    public record InputData(ItemID itemID, int maxResults) {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ItemID.STREAM_CODEC, p -> p.itemID,
                ByteBufCodecs.VAR_INT, p -> p.maxResults,
                InputData::new
        );
    }

    /**
     * @param records the transaction history records for the requested market, sorted by time descending
     */
    public record OutputData(List<OrderRecordStruct> records) {
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.composite(
                ExtraCodecUtils.listStreamCodec(OrderRecordStruct.STREAM_CODEC), p -> p.records,
                OutputData::new
        );
    }

    @Override
    public String getRequestTypeID() {
        return TransactionHistoryRequest.class.getName();
    }

    @Override
    protected OutputData getDefaultResponse() {
        return new OutputData(List.of());
    }

    /** Waits on the DB executor (history read + sort), see {@link #DB_READ_TIMEOUT_MS}. */
    @Override
    public long getTimeoutMs() {
        return DB_READ_TIMEOUT_MS;
    }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender) {
        if (playerSender == null || (needsRoutingToMaster() && !MultiServerUtils.canInteractWithStockMarket(playerSender)))
            return CompletableFuture.completedFuture(getDefaultResponse());

        // SM-540: everyone may ask, so the row count is bounded and the rows name nobody
        int limit = Math.max(1, Math.min(MAX_RESULTS, input.maxResults()));
        return BACKEND_INSTANCES.ORDER_RECORD_MANAGER.getNewest(input.itemID().getShort(), limit)
                .thenApply(records -> new OutputData(records.stream().map(TransactionHistoryRequest::anonymous).toList()));
    }

    /** SM-540: the record without account, player, inter-market group and order ID. */
    private static OrderRecordStruct anonymous(OrderRecordStruct r) {
        return new OrderRecordStruct(r.itemID(), 0, NOBODY, r.type(), r.amount(), r.price(), r.time());
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) {
        InputData.STREAM_CODEC.encode(buf, input);
    }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, OutputData output) {
        OutputData.STREAM_CODEC.encode(buf, output);
    }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) {
        return InputData.STREAM_CODEC.decode(buf);
    }

    /** SM-309: a slave side drops records on markets it cannot resolve, see {@link OrderHistoryRequest#withoutHiddenMarkets}. */
    @Override
    public OutputData decodeOutput(RegistryFriendlyByteBuf buf) {
        return new OutputData(OrderHistoryRequest.withoutHiddenMarkets(OutputData.STREAM_CODEC.decode(buf).records()));
    }
}
