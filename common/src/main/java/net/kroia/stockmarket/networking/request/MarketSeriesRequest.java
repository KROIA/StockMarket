package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.data.MarketSeriesStore;
import net.kroia.stockmarket.data.MarketSeriesStore.Point;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.kroia.stockmarket.util.StockMarketPermissions;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-450: the series of one market in a time range (open interest long and short, net flow, bank result: every key
 * registered in {@link MarketSeriesStore}), for the market stats screen of the investment admin. Unknown keys are ignored.
 * <p>
 * Same gates as {@link InvestmentSettingsRequest}: StockMarket admin + operator level 2 online on the master, master
 * only, and a management read that untrusted slaves are refused. Trusted slaves forward it to the master.
 */
public class MarketSeriesRequest extends StockMarketGenericRequest<MarketSeriesRequest.InputData, MarketSeriesRequest.OutputData>
{
    /**
     * @param itemID the market
     * @param keys   the series wanted
     * @param fromMs start of the range (epoch milliseconds); the last point before it is included
     * @param toMs   end of the range
     */
    public record InputData(ItemID itemID, List<String> keys, long fromMs, long toMs)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ItemID.STREAM_CODEC, InputData::itemID,
                ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list(MAX_KEYS)), InputData::keys,
                ByteBufCodecs.VAR_LONG, InputData::fromMs,
                ByteBufCodecs.VAR_LONG, InputData::toMs,
                InputData::new);
    }

    private static final int MAX_KEYS = 32;

    /**
     * @param success false when the request was refused or failed
     * @param message failure reason, empty on success
     * @param series  the points per series key, ascending by time (raw units)
     */
    public record OutputData(boolean success, String message, Map<String, List<Point>> series)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.of(
                (buf, o) -> {
                    buf.writeBoolean(o.success);
                    buf.writeUtf(o.message);
                    buf.writeVarInt(o.series.size());
                    for (Map.Entry<String, List<Point>> e : o.series.entrySet())
                    {
                        buf.writeUtf(e.getKey());
                        buf.writeVarInt(e.getValue().size());
                        for (Point p : e.getValue())
                        {
                            buf.writeVarLong(p.time());
                            buf.writeLong(p.value());
                        }
                    }
                },
                buf -> {
                    boolean success = buf.readBoolean();
                    String message = buf.readUtf();
                    int n = buf.readVarInt();
                    Map<String, List<Point>> series = new LinkedHashMap<>();
                    for (int i = 0; i < n; i++)
                    {
                        String key = buf.readUtf();
                        int m = buf.readVarInt();
                        List<Point> points = new ArrayList<>(m);
                        for (int k = 0; k < m; k++) points.add(new Point(buf.readVarLong(), buf.readLong()));
                        series.put(key, points);
                    }
                    return new OutputData(success, message, series);
                });

        static OutputData failure(String message) { return new OutputData(false, message, Map.of()); }
    }

    @Override
    public String getRequestTypeID() { return MarketSeriesRequest.class.getName(); }

    @Override
    protected OutputData getDefaultResponse() { return OutputData.failure("Request failed"); }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        if (!NetworkGate.isManagementReadAllowed(slaveID, "MarketSeriesRequest"))
            return CompletableFuture.completedFuture(OutputData.failure("Rejected: this slave server is not trusted by the master"));
        MinecraftServer server = UtilitiesPlatform.getServer();
        ServerPlayer player = playerSender == null || server == null ? null : server.getPlayerList().getPlayer(playerSender);
        if (player == null || !PermissionCompat.hasPermission(player, StockMarketPermissions.FALLBACK_LEVEL)
                || !playerIsAdmin(playerSender))
        {
            warn("Rejected open interest history from " + getPlayerName(playerSender) + ": no permission");
            return CompletableFuture.completedFuture(OutputData.failure("No permission (operator level 2 and StockMarket admin required)"));
        }
        if (!getServerBankManager().isMaster())
            return CompletableFuture.completedFuture(OutputData.failure("Only available on the master server"));
        return answer(in);
    }

    /** Reads the series; public static for the in-game tests (no permission checks). */
    public static CompletableFuture<OutputData> answer(InputData in)
    {
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        if (manager == null) return CompletableFuture.completedFuture(OutputData.failure("Investment manager not available"));
        List<String> keys = in.keys.stream().filter(manager.series().keys()::contains).distinct().toList();
        return manager.series().history(keys, in.itemID, in.fromMs, in.toMs).thenApply(series -> new OutputData(true, "", series));
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) { InputData.STREAM_CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, OutputData output) { OutputData.STREAM_CODEC.encode(buf, output); }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) { return InputData.STREAM_CODEC.decode(buf); }

    @Override
    public OutputData decodeOutput(RegistryFriendlyByteBuf buf) { return OutputData.STREAM_CODEC.decode(buf); }
}
