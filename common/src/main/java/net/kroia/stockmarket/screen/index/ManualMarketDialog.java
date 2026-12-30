package net.kroia.stockmarket.screen.index;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.stockmarket.stockmarket.market.ClientMarket;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.util.StockMarketGuiScreen;
import net.kroia.modutilities.gui.GuiColors;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;

import java.util.List;
import java.util.function.Consumer;

/**
 * SM-465 (frame 4.1): manual market creation from the Create Index tab. The fields of a market preset (default price,
 * abundance, max order, virtual order book, no plugin autosubscribe) plus "Also save as market preset". Creates the
 * market, then applies the values to its settings; with the extra checkbox the values are also stored as a market
 * preset (category {@value #CATEGORY}) so "Create from preset" finds them next time.
 */
public class ManualMarketDialog extends IndexDialog {
    /** Preset category that receives presets saved from this dialog. */
    public static final String CATEGORY = "Custom";

    private final ItemStack stack;
    private final Consumer<Boolean> onDone;
    private final Label status = new Label("");
    private final Label[] labels = new Label[4];
    private final TextBox price = new TextBox(), abundance = new TextBox(), maxOrder = new TextBox();
    private final CheckBox virtual = new CheckBox(IndexClient.tr("manual.virtual")), autoSubscribe = new CheckBox(IndexClient.tr("manual.no_autosubscribe")),
            savePreset = new CheckBox(IndexClient.tr("manual.save_preset"));
    private final Button create, cancel;
    private final ItemView icon;
    private boolean busy;

    /** Same for a plain item given by its registry name. */
    public ManualMarketDialog(StockMarketGuiScreen parent, String itemName, Consumer<Boolean> onDone) {
        this(parent, IndexClient.stackOf(itemName), onDone);
    }

    /**
     * @param parent the screen to return to
     * @param stack  the item (with its data components) that gets the market
     * @param onDone called on the render thread with true when the market exists afterwards
     */
    public ManualMarketDialog(StockMarketGuiScreen parent, ItemStack stack, Consumer<Boolean> onDone) {
        super(IndexClient.tr("manual.title", stack.getHoverName().getString()), parent, 420, 280);
        this.stack = stack;
        this.onDone = onDone;
        icon = new ItemView(stack);
        String[] keys = {"price", "abundance", "max_order"};
        for (int i = 0; i < 3; i++) {
            labels[i] = IndexClient.tip(new Label(IndexClient.tr("manual." + keys[i])), "manual." + keys[i] + ".tooltip");
            labels[i].setAlignment(Label.Alignment.RIGHT);
            panel.addChild(labels[i]);
        }
        price.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 10, 4));
        price.setText("1");
        abundance.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 6, 2));
        abundance.setText("20");
        maxOrder.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 0));
        maxOrder.setText("640");
        IndexClient.tip(price, "manual.price.tooltip");
        IndexClient.tip(abundance, "manual.abundance.tooltip");
        IndexClient.tip(maxOrder, "manual.max_order.tooltip");
        virtual.setChecked(true);
        autoSubscribe.setChecked(true); // SM-551: the stored "ignore" flag stays off by default
        IndexClient.tip(virtual, "manual.virtual.tooltip");
        IndexClient.tip(autoSubscribe, "manual.no_autosubscribe.tooltip");
        IndexClient.tip(savePreset, "manual.save_preset.tooltip");
        create = IndexClient.tip(new Button(IndexClient.tr("manual.create"), this::onCreate), "manual.create.tooltip");
        cancel = IndexClient.tip(new Button(IndexClient.tr("cancel"), this::onClose), "manual.cancel.tooltip");
        status.setTextColor(GuiColors.ERROR_TEXT);
        for (var e : List.of(icon, price, abundance, maxOrder, virtual, autoSubscribe, savePreset, create, cancel, status)) panel.addChild(e);
    }

    @Override
    protected String helpAnchor() { return "manual-market"; }

    @Override
    protected void layoutContent(int w, int h) {
        int y = contentTop();
        int lw = w / 3, fx = P + lw + S, fw = w - fx - P;
        icon.setBounds(P, y, ItemView.DEFAULT_WIDTH, ItemView.DEFAULT_WIDTH);
        TextBox[] boxes = {price, abundance, maxOrder};
        for (int i = 0; i < 3; i++) {
            labels[i].setBounds(P, y, lw, EH);
            boxes[i].setBounds(fx, y, fw, EH);
            y += EH + S;
        }
        for (CheckBox c : new CheckBox[]{virtual, autoSubscribe, savePreset}) { c.setBounds(fx, y, fw, EH); y += EH + S; }
        status.setBounds(P, y, w - 2 * P, EH);
        int bw = (w - 2 * P - S) / 2;
        create.setBounds(P, h - P - EH, bw, EH);
        cancel.setBounds(P + bw + S, h - P - EH, bw, EH);
    }

    private void onCreate() {
        if (busy) return;
        if (price.getText().isEmpty() || price.getDouble() <= 0 || abundance.getText().isEmpty() || abundance.getDouble() <= 0) {
            status.setText(IndexClient.tr("manual.invalid"));
            return;
        }
        busy = true;
        create.setClickable(false);
        create.setInteractive(false); // SM-550: greyed while busy
        status.setTextColor(GuiColors.SECONDARY_TEXT);
        status.setText(IndexClient.tr("manual.working"));
        MarketPreset preset = new MarketPreset(IndexClient.nameOf(stack), MarketPreset.serializeItemStack(stack).getAsJsonObject("components"), (float) price.getDouble(), (float) abundance.getDouble(), virtual.isChecked(), !autoSubscribe.isChecked()); // SM-551: shown inverted
        if (!maxOrder.getText().isEmpty()) preset.setMaxOrderVolume(maxOrder.getLong());
        CompletableFutureChain.run(this, preset, savePreset.isChecked());
    }

    /** The asynchronous steps: optional preset save, market creation, settings, back to the caller. */
    private static final class CompletableFutureChain {
        static void run(ManualMarketDialog d, MarketPreset preset, boolean save) {
            var presets = IndexClient.presetManager();
            var saved = !save ? java.util.concurrent.CompletableFuture.completedFuture(true) : presets.getCategoriesAsync().thenCompose(cats -> {
                MarketPresetCategory cat = null;
                for (MarketPresetCategory c : cats) if (CATEGORY.equals(c.getCategory())) cat = c;
                List<MarketPreset> list = MarketPreset.replaceSameItem(cat == null ? List.of() : cat.getPresets(), preset);
                return presets.saveCategoryAsync(new MarketPresetCategory(CATEGORY, list));
            });
            saved.thenCompose(ok -> ItemID.getOrRegisterFromItemStackClientSide(d.stack))
                    .thenCompose(id -> d.getMarketManager().requestCreateMarket(id).thenApply(ok -> ok ? id : null))
                    .whenComplete((id, err) -> Minecraft.getInstance().execute(() -> d.finish(id, err == null, preset)));
        }
    }

    private void finish(ItemID id, boolean noError, MarketPreset preset) {
        if (id == null || !noError) { fail(); return; }
        ClientMarket market = getMarket(id);
        if (market == null) { // the client cache catches up with the next market list
            getMarketManager().requestMarkets().whenComplete((l, e) -> Minecraft.getInstance().execute(() -> applySettings(id, preset)));
        } else applySettings(id, preset);
    }

    private void applySettings(ItemID id, MarketPreset preset) {
        ClientMarket market = getMarket(id);
        if (market == null) { done(true); return; } // exists on the server; its default values stay
        market.getSettings().thenCompose(s -> {
            s.defaultPrice = getBankManager().convertToRawAmount(preset.getDefaultPrice());
            s.naturalAbundance = preset.getNaturalAbundance();
            s.maxOrderVolume = preset.getMaxOrderVolume();
            s.virtualOrderbookEnabled = preset.isOrderbookEnabled();
            s.ignorePluginAutosubscribe = preset.isIgnorePluginAutosubscribe();
            return market.setSettings(s);
        }).whenComplete((ok, err) -> Minecraft.getInstance().execute(() -> done(true)));
    }

    private void done(boolean ok) {
        onClose();
        onDone.accept(ok);
    }

    private void fail() {
        busy = false;
        create.setClickable(true);
        create.setInteractive(true);
        status.setTextColor(GuiColors.ERROR_TEXT);
        status.setText(IndexClient.tr("manual.failed"));
    }
}
