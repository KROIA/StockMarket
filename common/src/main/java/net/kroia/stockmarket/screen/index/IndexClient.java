package net.kroia.stockmarket.screen.index;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.modutilities.networking.client_server.arrs.AsynchronousRequestResponseSystem;
import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.networking.request.IndexAdminRequest;
import net.kroia.stockmarket.networking.request.IndexPresetRequest;
import net.kroia.stockmarket.networking.request.InvestmentSettingsRequest;
import net.kroia.stockmarket.stockmarket.market.preset.IndexPreset;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * SM-465: the client calls and small UI helpers shared by the index admin screens. Only static members; it extends
 * {@link StockMarketGuiElement} just to reach the backend instances (same trick as the investment screens).
 */
public abstract class IndexClient extends StockMarketGuiElement {
    private IndexClient() {}

    /** Prefix of the lang keys of the index admin screens. */
    public static final String LANG = "gui.stockmarket.index_admin.";
    /**
     * Docs page of the index screens (English); the "?" buttons open it at the anchor of their own screen.
     */
    public static final String WIKI_URL = "https://kroia.github.io/BanksystemStockmarketDoku/admin/stockmarket/indices/";
    /** The same page in German (MkDocs i18n puts the German site under /de/). */
    public static final String WIKI_URL_DE = "https://kroia.github.io/BanksystemStockmarketDoku/de/admin/stockmarket/indices/";

    /** @return the text of {@code gui.stockmarket.index_admin.<key>} */
    public static String tr(String key, Object... args) { return Component.translatable(LANG + key, args).getString(); }

    /** Gives a hover tooltip to an element (tooltips on every setting, design I28). */
    public static <T extends GuiElement> T tip(T element, String key) { return tipText(element, () -> tr(key)); }

    /** Gives a hover tooltip with changing text to an element. */
    public static <T extends GuiElement> T tipText(T element, Supplier<String> text) {
        element.setHoverTooltipSupplier(text);
        element.setHoverTooltipFontScale(hoverToolTipFontSize);
        element.setHoverTooltipMousePositionAlignment(GuiElement.Alignment.TOP_RIGHT);
        return element;
    }

    /** @return the banner text for a validation result of the server (its reason as shown in the screens) */
    public static String problemText(IndexDefinition.Problem problem) { return tr("problem." + problem.name().toLowerCase()); }

    /**
     * Runs a callback on the render thread when a request ends.
     *
     * @param future   the request
     * @param callback gets the answer, or null when the request failed
     */
    public static <T> void onMain(CompletableFuture<T> future, java.util.function.Consumer<T> callback) {
        future.whenComplete((out, err) -> Minecraft.getInstance().execute(() -> callback.accept(err == null ? out : null)));
    }

    /**
     * @param containing only the indices that contain this item, or {@link ItemID#INVALID_ID} for all of them
     * @return the indices as the server reports them
     */
    public static CompletableFuture<List<IndexTrading.Info>> list(ItemID containing) {
        return BACKEND_INSTANCES.NETWORKING.INDEX_LIST_REQUEST.sendRequestToServer(containing);
    }

    /** @return the answer of an admin action (create, edit, switches, retire) */
    public static CompletableFuture<IndexAdminRequest.OutputData> admin(IndexAdminRequest.InputData in) {
        return BACKEND_INSTANCES.NETWORKING.INDEX_ADMIN_REQUEST.sendRequestToServer(in);
    }

    /** @return the client market of an item, or null */
    public static @org.jetbrains.annotations.Nullable net.kroia.stockmarket.stockmarket.market.ClientMarket market(ItemID id) {
        return BACKEND_INSTANCES.MARKET_MANAGER.getMarket(id);
    }

    /** @return position and order counts and open interest of one index ({@code -1}: all indices), StockMarket admins only */
    public static CompletableFuture<List<IndexTrading.Stats>> stats(int indexId) {
        return BACKEND_INSTANCES.NETWORKING.INDEX_STATS_REQUEST.sendRequestToServer(indexId);
    }

    /** @return an admin action that sets a switch of an index ({@code SET_ALLOWED} or {@code SET_MAINTENANCE}) */
    public static IndexAdminRequest.InputData flag(IndexAdminRequest.Kind kind, int indexId, boolean value) {
        return new IndexAdminRequest.InputData(kind, indexId, "", "", List.of(), List.of(), value);
    }

    /** @return the preset indices (templates), after a LIST, SAVE or DELETE */
    public static CompletableFuture<IndexPresetRequest.OutputData> presets(IndexPresetRequest.Kind kind, IndexPreset preset) {
        return BACKEND_INSTANCES.NETWORKING.INDEX_PRESET_REQUEST.sendRequestToServer(new IndexPresetRequest.InputData(kind, preset));
    }

    /** @return the global leverage list of the investment settings as text ("1, 2, 5, 10"), null when it could not be read */
    public static CompletableFuture<String> globalLeverageText() {
        return AsynchronousRequestResponseSystem.sendRequestToServer(BACKEND_INSTANCES.NETWORKING.INVESTMENT_SETTINGS_REQUEST,
                InvestmentSettingsRequest.InputData.get()).handle((out, err) -> err != null || out == null || !out.success() ? null : out.global().leverageList());
    }

    /** @return the market of an item by registry name, or null when the item has no market (plain items only) */
    public static @org.jetbrains.annotations.Nullable ItemID marketOf(net.minecraft.world.item.ItemStack stack) {
        // SM-506: compare the full stack (item + components), not the registry name: two enchanted books are different markets
        for (ItemID id : BACKEND_INSTANCES.MARKET_MANAGER.getAvailableMarkets())
            if (net.minecraft.world.item.ItemStack.isSameItemSameComponents(id.getStackTemplate(), stack)) return id;
        return null;
    }

    /** SM-506: @return the stack of a template leg: the stored full stack when there is one, else the plain item */
    public static net.minecraft.world.item.ItemStack stackOf(net.kroia.stockmarket.stockmarket.market.preset.IndexPreset.Leg leg) {
        var level = Minecraft.getInstance().level;
        if (!leg.stack.isEmpty() && level != null) {
            try {
                var ops = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, level.registryAccess());
                var r = net.minecraft.world.item.ItemStack.CODEC.parse(ops, com.google.gson.JsonParser.parseString(leg.stack)).result();
                if (r.isPresent() && !r.get().isEmpty()) return r.get();
            } catch (RuntimeException ignored) { /* bad template data: fall back to the plain item */ }
        }
        return stackOf(leg.item);
    }

    /** SM-506: @return the stack as JSON for a template, empty when it is the plain item (nothing to keep) */
    public static String stackJson(net.minecraft.world.item.ItemStack stack) {
        var level = Minecraft.getInstance().level;
        if (stack.isEmpty() || level == null || stack.getComponentsPatch().isEmpty()) return "";
        var ops = net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, level.registryAccess());
        return net.minecraft.world.item.ItemStack.CODEC.encodeStart(ops, stack.copyWithCount(1)).result().map(Object::toString).orElse("");
    }

    /** @return a stack of the item with this registry name; the empty stack when the name is unknown */
    public static net.minecraft.world.item.ItemStack stackOf(String itemName) {
        var rl = net.minecraft.resources.ResourceLocation.tryParse(itemName); // mc<=1.21.10
        //var rl = net.minecraft.resources.Identifier.tryParse(itemName); // mc>=1.21.11
        return rl == null ? net.minecraft.world.item.ItemStack.EMPTY
                : new net.minecraft.world.item.ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.getOptional(rl).orElse(net.minecraft.world.item.Items.AIR));
    }

    /** @return the registry name of a stack's item */
    public static String nameOf(net.minecraft.world.item.ItemStack stack) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    /** @return the item number of an item (registered on the way when new), for creating its market */
    public static CompletableFuture<ItemID> itemIdOf(String itemName) {
        return ItemID.getOrRegisterFromItemStackClientSide(stackOf(itemName));
    }

    /** @return the market preset catalog (master side files, via requests) */
    public static net.kroia.stockmarket.api.preset.IAsyncPresetManager presetManager() { return BACKEND_INSTANCES.PRESET_MANAGER; }

    /**
     * Opens the docs page of the index screens in the browser, German when the client language is German.
     *
     * @param anchor the section of the screen the "?" button sits on, e.g. {@code create-index}
     */
    public static void openWiki(String anchor) {
        String lang = net.minecraft.client.Minecraft.getInstance().options.languageCode;
        String base = lang != null && lang.startsWith("de") ? WIKI_URL_DE : WIKI_URL;
        net.minecraft.Util.getPlatform().openUri(base + "#" + anchor); // mc<=1.21.10
        //net.minecraft.util.Util.getPlatform().openUri(base + "#" + anchor); // mc>=1.21.11 mc<=26.2
        //com.mojang.blaze3d.Blaze3D.openUri(java.net.URI.create(base + "#" + anchor)); // mc>=26.3
    }
}
