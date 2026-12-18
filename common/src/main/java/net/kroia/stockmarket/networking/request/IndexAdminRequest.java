package net.kroia.stockmarket.networking.request;

import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-462: the index admin actions (design I1, I12, I21): create, rename / re-icon, the index's own close-only and
 * maintenance switches, retire. Right: StockMarket admin (no BankSystem admin right needed). Master only; slaves
 * forward, untrusted slaves are refused like every mutating call.
 */
public class IndexAdminRequest extends StockMarketGenericRequest<IndexAdminRequest.InputData, IndexAdminRequest.OutputData>
{
    /** What to do. */
    public enum Kind { CREATE, EDIT, SET_ALLOWED, SET_MAINTENANCE, RETIRE }

    /**
     * @param kind      the action
     * @param indexId   the index (all but CREATE)
     * @param name      CREATE, EDIT: the name
     * @param icon      CREATE, EDIT: the icon data
     * @param leverages CREATE: the index's own leverage list
     * @param legs      CREATE: the legs
     * @param flag      SET_ALLOWED: investment allowed; SET_MAINTENANCE: maintenance on
     */
    public record InputData(Kind kind, int indexId, String name, String icon, List<Integer> leverages,
                            List<IndexDefinition.Leg> legs, boolean flag)
    {
        private static final StreamCodec<RegistryFriendlyByteBuf, Kind> KIND_CODEC = ExtraCodecUtils.enumStreamCodec(Kind.class);
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.of(
                (buf, in) -> {
                    KIND_CODEC.encode(buf, in.kind);
                    buf.writeVarInt(in.indexId);
                    buf.writeUtf(in.name);
                    buf.writeUtf(in.icon, IndexDefinition.MAX_ICON);
                    buf.writeVarInt(in.leverages.size());
                    for (int l : in.leverages) buf.writeVarInt(l);
                    buf.writeVarInt(in.legs.size());
                    for (IndexDefinition.Leg l : in.legs) IndexDefinition.Leg.STREAM_CODEC.encode(buf, l);
                    buf.writeBoolean(in.flag);
                },
                buf -> {
                    Kind kind = KIND_CODEC.decode(buf);
                    int id = buf.readVarInt();
                    String name = buf.readUtf(), icon = buf.readUtf(IndexDefinition.MAX_ICON);
                    int n = buf.readVarInt();
                    List<Integer> lev = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) lev.add(buf.readVarInt());
                    int m = buf.readVarInt();
                    List<IndexDefinition.Leg> legs = new ArrayList<>(m);
                    for (int i = 0; i < m; i++) legs.add(IndexDefinition.Leg.STREAM_CODEC.decode(buf));
                    return new InputData(kind, id, name, icon, lev, legs, buf.readBoolean());
                });
    }

    /**
     * @param success whether the action was applied
     * @param problem {@link IndexDefinition.Problem#OK} or what is wrong (also for NO_PERMISSION: NO_LEGS)
     * @param indexId CREATE: the new index's number, else the input's
     * @param message short reason for the log / screen, empty on success
     */
    public record OutputData(boolean success, IndexDefinition.Problem problem, int indexId, String message)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.of(
                (buf, o) -> {
                    buf.writeBoolean(o.success);
                    ExtraCodecUtils.enumStreamCodec(IndexDefinition.Problem.class).encode(buf, o.problem);
                    buf.writeVarInt(o.indexId);
                    buf.writeUtf(o.message);
                },
                buf -> new OutputData(buf.readBoolean(), ExtraCodecUtils.enumStreamCodec(IndexDefinition.Problem.class).decode(buf),
                        buf.readVarInt(), buf.readUtf()));
    }

    @Override
    public String getRequestTypeID() { return IndexAdminRequest.class.getName(); }

    @Override
    protected OutputData getDefaultResponse() { return fail("Request failed", -1); }

    private static OutputData fail(String message, int id)
    {
        return new OutputData(false, IndexDefinition.Problem.NO_LEGS, id, message);
    }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        if (playerSender == null || !playerIsAdmin(playerSender))
        {
            warn("Rejected index admin request from " + getPlayerName(playerSender) + ": no permission");
            return CompletableFuture.completedFuture(fail("No permission", in.indexId));
        }
        if (!NetworkGate.isMutatingCallAllowed(slaveID, "IndexAdminRequest"))
            return CompletableFuture.completedFuture(fail("No permission", in.indexId));
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        if (manager == null || !getServerBankManager().isMaster())
            return CompletableFuture.completedFuture(fail("Indices can only be edited on the master server", in.indexId));
        IndexTrading indices = manager.indices();
        String who = getPlayerName(playerSender);
        OutputData out;
        switch (in.kind)
        {
            case CREATE -> {
                IndexTrading.CreateResult r = indices.create(in.name, in.icon, in.leverages.stream().mapToInt(Integer::intValue).toArray(), in.legs);
                out = new OutputData(r.problem() == IndexDefinition.Problem.OK, r.problem(), r.def() == null ? -1 : r.def().id, "");
                if (r.problem() == IndexDefinition.Problem.OK) action(who + " created index \"" + in.name + "\"");
                else info("Index admin " + who + " create index \"" + in.name + "\": " + r.problem());
            }
            case EDIT -> {
                IndexDefinition.Problem p = indices.edit(in.indexId, in.name, in.icon);
                out = new OutputData(p == IndexDefinition.Problem.OK, p, in.indexId, "");
                if (p == IndexDefinition.Problem.OK) action(who + " edited index " + in.indexId);
                else info("Index admin " + who + " edit index " + in.indexId + ": " + p);
            }
            case SET_ALLOWED -> out = result(indices.setAllowed(in.indexId, in.flag), in.indexId);
            case SET_MAINTENANCE -> out = result(indices.setMaintenance(in.indexId, in.flag), in.indexId);
            case RETIRE -> {
                out = result(indices.retire(in.indexId, "retired by admin " + who), in.indexId);
                info("Index admin " + who + " retired index " + in.indexId + ": " + out.success); // the retire line itself is logged by IndexTrading
            }
            default -> out = fail("Unknown action", in.indexId);
        }
        return CompletableFuture.completedFuture(out);
    }

    private static OutputData result(boolean ok, int id)
    {
        return ok ? new OutputData(true, IndexDefinition.Problem.OK, id, "") : fail("No such index", id);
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
