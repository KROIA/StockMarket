package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentMath.OpenInterestPoint;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-450: the open-interest history of one market in a time range (long and short over time), for the market stats
 * screen of the investment admin.
 * <p>
 * Same gates as {@link InvestmentSettingsRequest}: StockMarket admin + operator level 2 online on the master, master
 * only, and a management read that untrusted slaves are refused. Trusted slaves forward it to the master.
 */
public class InvestmentOpenInterestRequest extends StockMarketGenericRequest<InvestmentOpenInterestRequest.InputData, InvestmentOpenInterestRequest.OutputData>
{
    /**
     * @param itemID the market
     * @param fromMs start of the range (epoch milliseconds); the last point before it is included
     * @param toMs   end of the range
     */
    public record InputData(ItemID itemID, long fromMs, long toMs)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ItemID.STREAM_CODEC, InputData::itemID,
                ByteBufCodecs.VAR_LONG, InputData::fromMs,
                ByteBufCodecs.VAR_LONG, InputData::toMs,
                InputData::new);
    }

    /**
     * @param success false when the request was refused or failed
     * @param message failure reason, empty on success
     * @param points  the points, ascending by time (raw item units)
     */
    public record OutputData(boolean success, String message, List<OpenInterestPoint> points)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.of(
                (buf, o) -> {
                    buf.writeBoolean(o.success);
                    buf.writeUtf(o.message);
                    buf.writeVarInt(o.points.size());
                    for (OpenInterestPoint p : o.points)
                    {
                        buf.writeVarLong(p.time());
                        buf.writeVarLong(p.openLong());
                        buf.writeVarLong(p.openShort());
                    }
                },
                buf -> {
                    boolean success = buf.readBoolean();
                    String message = buf.readUtf();
                    int n = buf.readVarInt();
                    List<OpenInterestPoint> points = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) points.add(new OpenInterestPoint(buf.readVarLong(), buf.readVarLong(), buf.readVarLong()));
                    return new OutputData(success, message, points);
                });

        static OutputData failure(String message) { return new OutputData(false, message, List.of()); }
    }

    @Override
    public String getRequestTypeID() { return InvestmentOpenInterestRequest.class.getName(); }

    @Override
    protected OutputData getDefaultResponse() { return OutputData.failure("Request failed"); }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        if (!NetworkGate.isManagementReadAllowed(slaveID, "InvestmentOpenInterestRequest"))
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

    /** Reads the history; public static for the in-game tests (no permission checks). */
    public static CompletableFuture<OutputData> answer(InputData in)
    {
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        if (manager == null) return CompletableFuture.completedFuture(OutputData.failure("Investment manager not available"));
        return manager.openInterestHistory(in.itemID, in.fromMs, in.toMs).thenApply(points -> new OutputData(true, "", points));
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
