package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.data.filter.UUIDFilter;
import net.kroia.stockmarket.data.table.record.OrderRecordStruct;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Fetches the requesting player's own completed/cancelled order records from the SQL database.
 * The server filters by the sender's UUID so players can only see their own history.
 * Refused for an untrusted slave, which sets the sender's UUID itself (T-239).
 */
public class OrderHistoryRequest extends StockMarketGenericRequest<OrderHistoryRequest.InputData, OrderHistoryRequest.OutputData> {

    private static final int MAX_RESULTS = 100;

    /**
     * @param maxResults maximum number of records to return, 1 to {@link #MAX_RESULTS}
     */
    public record InputData(int maxResults) {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, p -> p.maxResults,
                InputData::new
        );
    }

    /**
     * @param records the player's order history records, sorted by time descending
     */
    public record OutputData(List<OrderRecordStruct> records) {
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.composite(
                ExtraCodecUtils.listStreamCodec(OrderRecordStruct.STREAM_CODEC), p -> p.records,
                OutputData::new
        );
    }

    @Override
    public String getRequestTypeID() {
        return OrderHistoryRequest.class.getName();
    }

    @Override
    protected OutputData getDefaultResponse() {
        return new OutputData(List.of());
    }

    /** Waits on the DB executor (unbounded history read + sort), see {@link #DB_READ_TIMEOUT_MS}. */
    @Override
    public long getTimeoutMs() {
        return DB_READ_TIMEOUT_MS;
    }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender) {
        // T-239: an untrusted slave sets the player UUID itself, so it could read any player's history
        if (playerSender == null || (needsRoutingToMaster() && !MultiServerUtils.canInteractWithStockMarket(playerSender))
                || !NetworkGate.isManagementReadAllowed(slaveID, "OrderHistoryRequest"))
            return CompletableFuture.completedFuture(getDefaultResponse());

        // Filter by the requesting player's UUID
        UUIDFilter userFilter = new UUIDFilter(playerSender);

        return BACKEND_INSTANCES.ORDER_RECORD_MANAGER.getHistory(
                Optional.empty(),               // no date filter
                Optional.empty(),               // no account filter
                Optional.of(userFilter),        // filter by player
                Optional.empty()                // no market filter
        ).thenApply(records -> {
            // Sort by time descending (most recent first), limit results
            records.sort(Comparator.comparingLong(OrderRecordStruct::time).reversed());
            int limit = Math.max(1, Math.min(MAX_RESULTS, input.maxResults())); // SM-540: the client's value is not trusted
            if (records.size() > limit) {
                records = records.subList(0, limit);
            }
            return new OutputData(records);
        });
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

    /** SM-309: a slave side drops records on markets it cannot resolve, see {@link #withoutHiddenMarkets}. */
    @Override
    public OutputData decodeOutput(RegistryFriendlyByteBuf buf) {
        return new OutputData(withoutHiddenMarkets(OutputData.STREAM_CODEC.decode(buf).records()));
    }

    /**
     * SM-309: leaves out records on markets this side hides ({@link MultiServerUtils#isMarketHiddenHere}: a slave
     * or a client on a slave cannot resolve the item). A hidden leg of an inter-market trade drops the whole
     * trade. The master and its clients get the list unchanged.
     *
     * @param records history records as the master sent them
     * @return the records this side may show
     */
    public static List<OrderRecordStruct> withoutHiddenMarkets(List<OrderRecordStruct> records) {
        Set<UUID> hiddenGroups = new HashSet<>();
        for (OrderRecordStruct record : records)
            if (record.interMarketGroupID() != null && MultiServerUtils.isMarketHiddenHere(new ItemID(record.itemID())))
                hiddenGroups.add(record.interMarketGroupID());
        return records.stream()
                .filter(r -> r.interMarketGroupID() == null
                        ? !MultiServerUtils.isMarketHiddenHere(new ItemID(r.itemID()))
                        : !hiddenGroups.contains(r.interMarketGroupID()))
                .collect(Collectors.toCollection(ArrayList::new));
    }
}
