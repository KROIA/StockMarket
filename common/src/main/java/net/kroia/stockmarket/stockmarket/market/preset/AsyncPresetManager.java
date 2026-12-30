package net.kroia.stockmarket.stockmarket.market.preset;

import net.kroia.banksystem.util.async_function_forwarding.AsyncForwardingRequest;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionDataCodecs;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionInputData;
import net.kroia.banksystem.util.async_function_forwarding.AsyncFunctionOutputData;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.preset.IAsyncPresetManager;
import net.kroia.stockmarket.data.DataManager;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.stockmarket.util.StockMarketLogger;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class AsyncPresetManager implements IAsyncPresetManager {
    private static StockMarketModBackend.ServerInstances SERVER_BACKEND_INSTANCES;
    private static StockMarketModBackend.ClientInstances CLIENT_BACKEND_INSTANCES;

    public static void setServerBackend(StockMarketModBackend.ServerInstances backend) {
        SERVER_BACKEND_INSTANCES = backend;
    }
    public static void setClientBackend(StockMarketModBackend.ClientInstances backend) {
        CLIENT_BACKEND_INSTANCES = backend;
    }

    private final boolean isClientSide;

    private AsyncPresetManager(boolean clientSide) {
        this.isClientSide = clientSide;
    }

    public static AsyncPresetManager createClientManager() {
        return new AsyncPresetManager(true);
    }

    public static AsyncPresetManager createSlaveServerManager() {
        return new AsyncPresetManager(false);
    }

    // Enumeration of forwardable functions
    public enum FunctionType {
        GetCategories,
        UpdatePresets,
        SaveCategory,
        DeleteCategory,
        RenameCategory,
    }

    // Parameter group for functions that take two string arguments
    private record ParamGroup_String_String(String first, String second) {
        public static final StreamCodec<RegistryFriendlyByteBuf, ParamGroup_String_String> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, p -> p.first,
                ByteBufCodecs.STRING_UTF8, p -> p.second,
                ParamGroup_String_String::new
        );
    }

    // Codec pairs for each function (null = no params / no return)
    private static AsyncFunctionDataCodecs codecPacket(@Nullable StreamCodec<RegistryFriendlyByteBuf, ?> inputParamsCodec, @Nullable StreamCodec<RegistryFriendlyByteBuf, ?> outputParamsCodec) {
        return new AsyncFunctionDataCodecs(inputParamsCodec, outputParamsCodec);
    }

    public static final Map<FunctionType, AsyncFunctionDataCodecs> codecs = new HashMap<>() {{
        put(FunctionType.GetCategories,  codecPacket(null, ExtraCodecUtils.listStreamCodec(MarketPresetCategory.STREAM_CODEC)));
        put(FunctionType.UpdatePresets,  codecPacket(ExtraCodecUtils.listStreamCodec(MarketPreset.STREAM_CODEC), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.SaveCategory,   codecPacket(MarketPresetCategory.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
        put(FunctionType.DeleteCategory,  codecPacket(ByteBufCodecs.STRING_UTF8.cast(), ByteBufCodecs.BOOL.cast()));
        put(FunctionType.RenameCategory,  codecPacket(ParamGroup_String_String.STREAM_CODEC, ByteBufCodecs.BOOL.cast()));
    }};

    // InputData container
    public static class InputData extends AsyncFunctionInputData<FunctionType> {
        public InputData(FunctionType function, byte[] encodedParams) {
            super(function, codecs.get(function).inputParamsCodec, encodedParams);
        }
        public InputData(FunctionType function) {
            super(function, codecs.get(function).inputParamsCodec);
        }
        public static <T> InputData of(FunctionType functionType, T result) {
            return (InputData) AsyncFunctionInputData.of(codecs.get(functionType).inputParamsCodec, functionType, result, InputData::new);
        }
        public static InputData of(FunctionType functionType) {
            return (InputData) AsyncFunctionInputData.of(codecs.get(functionType).inputParamsCodec, functionType, null, InputData::new);
        }
    }

    /**
     * SM-554: replaces in every category the preset of the same item and components as an update; other variants of
     * the item (enchanted books) stay. Compares the components as JSON: {@link MarketPreset#getUniqueKey} hashes the
     * number 5 differently before and after it was parsed.
     *
     * @param categories the categories to change
     * @param updates    the new presets, taken over with all their fields
     */
    public static void applyUpdates(List<MarketPresetCategory> categories, List<MarketPreset> updates) {
        for (MarketPreset updated : updates) {
            for (MarketPresetCategory cat : categories) {
                List<MarketPreset> presets = cat.getPresets();
                for (int i = 0; i < presets.size(); i++) {
                    MarketPreset old = presets.get(i);
                    if (old.getItemId().equals(updated.getItemId()) && (old.hasComponents()
                            ? old.components().equals(updated.components()) : !updated.hasComponents())) {
                        presets.set(i, updated);
                        break;
                    }
                }
            }
        }
    }

    // OutputData container
    public static class OutputData extends AsyncFunctionOutputData<FunctionType> {
        public OutputData(FunctionType function, byte[] encodedResult) {
            super(function, codecs.get(function).outputParamsCodec, encodedResult);
        }
        public OutputData(FunctionType function) {
            super(function, codecs.get(function).outputParamsCodec);
        }
        public static <T> OutputData of(FunctionType functionType, T result) {
            return (OutputData) AsyncFunctionOutputData.of(codecs.get(functionType).outputParamsCodec, functionType, result, OutputData::new);
        }
        public static OutputData of(FunctionType functionType) {
            return (OutputData) AsyncFunctionOutputData.of(functionType, OutputData::new);
        }
    }

    // Request handler for master server processing
    public static class Request extends AsyncForwardingRequest<FunctionType, InputData, OutputData> {
        public static final Request instance = (Request) AsynchronousRequestResponseSystem.register(new Request());

        public Request() {
            super(InputData::new, OutputData::new, FunctionType.class);
        }

        @Override
        public String getRequestTypeID() {
            return Request.class.getName();
        }

        @Override
        public CompletableFuture<OutputData> sendRequestToServer(InputData input) {
            if (AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
                info("Sending request to server for function: " + input.function.toString());
            return super.sendRequestToServer(input);
        }

        @Override
        public CompletableFuture<OutputData> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender) {
            String playerInfo = "";
            String playerName = "";
            if (playerSender != null) {
                playerName = tryGetPlayerName(playerSender);
                playerInfo = " from player: " + playerName;
            }
            if (!isRequestAllowed(input, slaveID, playerSender, playerName))
                return CompletableFuture.completedFuture(OutputData.of(input.function));

            if (AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
                info("Received request to handle on master server for function: " + input.function.toString() + playerInfo);

            MarketPresetManager presetManager = SERVER_BACKEND_INSTANCES.PRESET_MANAGER;
            if (presetManager == null) {
                error("No preset manager found on server");
                return CompletableFuture.completedFuture(OutputData.of(input.function));
            }

            return CompletableFuture.completedFuture(switch (input.function) {
                case FunctionType.GetCategories -> {
                    // T-130: the preset catalog is management data. Require the
                    // StockMarket-admin flag (resolved from the master's user map so
                    // it also works for players connected through a slave). A request
                    // with no sender or from a non-admin gets an empty catalog.
                    if (playerSender == null || !isStockmarketAdmin(playerSender)) {
                        yield OutputData.of(input.function, List.<MarketPresetCategory>of());
                    }
                    yield OutputData.of(input.function, presetManager.getCategories());
                }
                case FunctionType.UpdatePresets -> {
                    // Permission check: only StockMarket admins can update presets
                    if (playerSender == null || !isStockmarketAdmin(playerSender)) {
                        yield OutputData.of(input.function, false);
                    }
                    List<MarketPreset> updates = input.decodeParams();
                    applyUpdates(presetManager.getCategories(), updates);
                    presetManager.saveAll(DataManager.getPresetPath());
                    info("Updated " + updates.size() + " preset(s)");
                    yield OutputData.of(input.function, true);
                }
                case FunctionType.SaveCategory -> {
                    if (playerSender == null || !isStockmarketAdmin(playerSender)) {
                        yield OutputData.of(input.function, false);
                    }
                    MarketPresetCategory category = input.decodeParams();
                    boolean saved = presetManager.addOrReplaceCategory(category, DataManager.getPresetPath());
                    if (saved) info("Saved category: " + category.getCategory());
                    yield OutputData.of(input.function, saved);
                }
                case FunctionType.DeleteCategory -> {
                    if (playerSender == null || !isStockmarketAdmin(playerSender)) {
                        yield OutputData.of(input.function, false);
                    }
                    String catName = input.decodeParams();
                    boolean deleted = presetManager.removeCategory(catName, DataManager.getPresetPath());
                    if (deleted) info("Deleted category: " + catName);
                    yield OutputData.of(input.function, deleted);
                }
                case FunctionType.RenameCategory -> {
                    if (playerSender == null || !isStockmarketAdmin(playerSender)) {
                        yield OutputData.of(input.function, false);
                    }
                    ParamGroup_String_String names = input.decodeParams();
                    boolean renamed = presetManager.renameCategory(names.first(), names.second(), DataManager.getPresetPath());
                    if (renamed) info("Renamed category: " + names.first() + " -> " + names.second());
                    yield OutputData.of(input.function, renamed);
                }
            });
        }

        /**
         * Checks whether a player holds the StockMarket-admin flag (the same flag
         * {@code /stockmarket manage} requires). Resolved from the master's user map
         * via the market manager, so it also succeeds for players connected through
         * a slave (unlike a local {@code getPlayerList()} lookup, which fails for
         * slave players). Fails closed if the backend/market manager is unavailable.
         *
         * @param playerUUID the sending player's UUID
         * @return true only if that user is a StockMarket admin on the master
         */
        private boolean isStockmarketAdmin(UUID playerUUID) {
            if (playerUUID == null || SERVER_BACKEND_INSTANCES == null
                    || SERVER_BACKEND_INSTANCES.MARKET_MANAGER == null) {
                return false;
            }
            return SERVER_BACKEND_INSTANCES.MARKET_MANAGER.getSync().isStockmarketAdmin(playerUUID);
        }

        @Override
        protected boolean isAllowedToCallByClient(InputData input) {
            return switch (input.function) {
                case FunctionType.GetCategories,
                     FunctionType.UpdatePresets,
                     FunctionType.SaveCategory,
                     FunctionType.DeleteCategory,
                     FunctionType.RenameCategory -> true;
            };
        }

        /**
         * T-129: no preset function is served to untrusted slave servers. Preset
         * data (categories + their configs) is management data, so an untrusted
         * slave is denied ALL functions here — including the read-only
         * {@code GetCategories}, which previously leaked the whole preset catalog.
         * Untrusted slaves fall through to BankSystem's
         * {@code AsyncForwardingRequest.isRequestAllowed} trust check and are
         * rejected; trusted slaves and master-local calls still pass.
         */
        @Override
        protected boolean isAllowedToCallByUntrustedSlaveServer(InputData input) {
            return false;
        }
    }

    // Initialize the request handler registration
    public static void setupNetworkPacket() {
        Request instance = Request.instance;
    }

    /**
     * Calls {@code input.function} on the master and decodes its return value. Sends over the ARRS, to the
     * server on the client and to the master on a slave.
     * <p>
     * The returned future fails when the ARRS request fails: {@code RequestOutcomeUnknownException} (no answer
     * in time or the connection was lost; the master may have run the function) or
     * {@code RequestNotSentException} (never sent), or when the answer can't be decoded. Callers must not undo
     * or repeat a mutating call because of such a failure.
     *
     * @param input             the function and its encoded arguments
     * @param unreachableResult returned at once, without sending, when this slave is not connected to the master;
     *                          a yes/no or state answer also falls back to it when the master answers empty
     *                          (see {@link MultiServerUtils#withFallback})
     * @param <T>               the function's return type
     * @return the function's decoded return value
     */
    private <T> CompletableFuture<T> call(InputData input, T unreachableResult) {
        if (!MultiServerUtils.canInteractWithStockMarket())
            return CompletableFuture.completedFuture(unreachableResult);
        CompletableFuture<OutputData> response = isClientSide
                ? Request.instance.sendRequestToServer(input)
                : Request.instance.sendRequestToMaster(input);
        if (AsyncForwardingRequest.DEBUG_ENABLE_LOGS)
            response.thenAccept(outputData -> info("Response received for request: " + input.function.toString()));
        CompletableFuture<T> result = new CompletableFuture<>();
        AsyncFunctionOutputData.relay(response, result); // completes or fails result like response
        return MultiServerUtils.withFallback(result, unreachableResult);
    }

    // ===== IAsyncPresetManager implementation =====

    @Override
    public CompletableFuture<List<MarketPresetCategory>> getCategoriesAsync() {
        return call(InputData.of(FunctionType.GetCategories), List.of());
    }

    @Override
    public CompletableFuture<Boolean> updatePresetsAsync(List<MarketPreset> updatedPresets) {
        return call(InputData.of(FunctionType.UpdatePresets, updatedPresets), false);
    }

    @Override
    public CompletableFuture<Boolean> saveCategoryAsync(MarketPresetCategory category) {
        return call(InputData.of(FunctionType.SaveCategory, category), false);
    }

    @Override
    public CompletableFuture<Boolean> deleteCategoryAsync(String categoryName) {
        return call(InputData.of(FunctionType.DeleteCategory, categoryName), false);
    }

    @Override
    public CompletableFuture<Boolean> renameCategoryAsync(String oldName, String newName) {
        return call(InputData.of(FunctionType.RenameCategory, new ParamGroup_String_String(oldName, newName)), false);
    }

    // ===== Logging =====

    private static void info(String msg) {
        StockMarketLogger logger = getLogger();
        if (logger != null)
            logger.debug("[AsyncPresetManager] " + msg);
    }
    private static void error(String msg) {
        StockMarketLogger logger = getLogger();
        if (logger != null)
            logger.error("[AsyncPresetManager] " + msg);
    }
    private static void error(String msg, Throwable e) {
        StockMarketLogger logger = getLogger();
        if (logger != null)
            logger.error("[AsyncPresetManager] " + msg, e);
    }
    private static StockMarketLogger getLogger() {
        if (SERVER_BACKEND_INSTANCES != null)
            return SERVER_BACKEND_INSTANCES.LOGGER;
        else if (CLIENT_BACKEND_INSTANCES != null)
            return CLIENT_BACKEND_INSTANCES.LOGGER;
        return null;
    }
}
