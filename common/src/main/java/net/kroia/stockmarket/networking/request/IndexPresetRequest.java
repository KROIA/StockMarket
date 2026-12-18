package net.kroia.stockmarket.networking.request;

import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.data.DataManager;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPreset;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPresetManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-465: the preset indices (templates of the "Create Index" tab) on the master: list, save, delete. Right: StockMarket
 * admin; an untrusted slave is refused like every other mutating call. The files live next to the market presets
 * ({@link IndexPresetManager}).
 */
public class IndexPresetRequest extends StockMarketGenericRequest<IndexPresetRequest.InputData, IndexPresetRequest.OutputData> {

    /** What to do. */
    public enum Kind { LIST, SAVE, DELETE }

    /**
     * @param kind   the action
     * @param preset SAVE: the preset; DELETE: only its name is used; LIST: ignored
     */
    public record InputData(Kind kind, IndexPreset preset) {
        private static final StreamCodec<RegistryFriendlyByteBuf, Kind> KIND_CODEC = ExtraCodecUtils.enumStreamCodec(Kind.class);
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.of(
                (buf, in) -> { KIND_CODEC.encode(buf, in.kind); IndexPreset.STREAM_CODEC.encode(buf, in.preset); },
                buf -> new InputData(KIND_CODEC.decode(buf), IndexPreset.STREAM_CODEC.decode(buf)));
    }

    /**
     * @param success whether the action worked (LIST: the caller may read)
     * @param presets all presets after the action
     */
    public record OutputData(boolean success, List<IndexPreset> presets) {
        private static final StreamCodec<RegistryFriendlyByteBuf, List<IndexPreset>> LIST_CODEC =
                ExtraCodecUtils.listStreamCodec(IndexPreset.STREAM_CODEC);
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.of(
                (buf, o) -> { buf.writeBoolean(o.success); LIST_CODEC.encode(buf, o.presets); },
                buf -> new OutputData(buf.readBoolean(), LIST_CODEC.decode(buf)));
    }

    @Override
    public String getRequestTypeID() { return IndexPresetRequest.class.getName(); }

    @Override
    protected OutputData getDefaultResponse() { return new OutputData(false, List.of()); }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender) {
        if (playerSender == null || !playerIsAdmin(playerSender))
            return CompletableFuture.completedFuture(getDefaultResponse());
        if (in.kind != Kind.LIST && !NetworkGate.isMutatingCallAllowed(slaveID, "IndexPresetRequest"))
            return CompletableFuture.completedFuture(getDefaultResponse());
        var dir = DataManager.getPresetPath();
        boolean ok = true;
        switch (in.kind) {
            case SAVE -> ok = IndexPresetManager.save(dir, in.preset);
            case DELETE -> ok = IndexPresetManager.delete(dir, in.preset.name);
            default -> { }
        }
        return CompletableFuture.completedFuture(new OutputData(ok, IndexPresetManager.load(dir)));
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
