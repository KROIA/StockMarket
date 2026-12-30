package net.kroia.stockmarket.minecraft.entity.custom;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.modutilities.NbtCompat;

import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.drawing.DisplayDrawing;
import net.kroia.banksystem.integration.computercraft.drawing.DrawFrame;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingHost;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLayer;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLogic;
import net.kroia.banksystem.networking.entity.DisplayFramePacket;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.ColorUtilities;
import net.kroia.modutilities.gui.Gui;
import net.kroia.modutilities.gui.display.AbstractDisplayBlockEntity;
import net.kroia.modutilities.gui.display.ContentBuilder;
import net.kroia.modutilities.gui.display.DisplayConfig;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.IndexTrading;
import net.kroia.stockmarket.minecraft.entity.StockMarketEntities;
import net.kroia.stockmarket.screen.widgets.CandlestickChart;
import net.kroia.stockmarket.screen.widgets.DisplayCandlestickChart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public class StockMarketDisplayBlockEntity extends AbstractDisplayBlockEntity implements net.kroia.stockmarket.integration.computercraft.DisplayViewHost, DrawingHost {

    // ── DisplayType enum ──

    public enum DisplayType {
        NONE("none", "Select Display"),
        PRICE_CHART("price_chart", "Price Chart");

        private final String id;
        private final String displayName;

        DisplayType(String id, String displayName) {
            this.id = id;
            this.displayName = displayName;
        }

        public String getId() { return id; }
        public String getDisplayName() { return displayName; }

        public static DisplayType fromId(String id) {
            for (DisplayType type : values()) {
                if (type.id.equals(id)) return type;
            }
            return NONE;
        }
    }

    // ── Display config ──

    private static final DisplayConfig DISPLAY_CONFIG = new DisplayConfig(
            256, 256, 2, 4096,
            -14.0f / 16.0f + 0.001f,
            facing -> switch (facing) {
                case NORTH -> Block.box(0, 0, 14, 16, 16, 16);
                case SOUTH -> Block.box(0, 0, 0, 16, 16, 2);
                case EAST  -> Block.box(0, 0, 0, 2, 16, 16);
                case WEST  -> Block.box(14, 0, 0, 16, 16, 16);
                default -> Block.box(0, 0, 14, 16, 16, 16);
            },
            1, 0
    );

    // ── Configuration state ──

    private DisplayType displayType = DisplayType.NONE;
    private ItemID selectedItemID = null;
    private ItemID secondItemID = null;

    // ── GUI widget references ──

    private CandlestickChart chart;

    // ── Viewport persistence ──
    // Stored per block entity so each display keeps its own zoom/position,
    // independent of the TradeScreen or other displays.
    private CompoundTag pendingViewport = null;

    /**
     * SM-420: auto-scale the chart's Y axis (Y zoom/pan disabled). Own field, so it survives the viewport being
     * dropped (market change, untouched-default drop). Saved as "autoScaleY", missing = off.
     */
    private boolean autoScaleY = false;

    /**
     * SM-447: counts the views a script set. The client applies the stored view to its live chart when this changes
     * (a view a player set is never re-applied by a block update). Saved as "viewRev".
     */
    private int viewRevision = 0;

    private final net.kroia.stockmarket.integration.computercraft.DisplayViewLogic viewLogic =
            new net.kroia.stockmarket.integration.computercraft.DisplayViewLogic(this);

    // ── SM-447: Lua drawing (the drawing core lives in BankSystem) ──

    /** The frame a script drew (shown on the client on top of the chart); the controller's is the screen's. */
    private final DisplayDrawing drawing = new DisplayDrawing(ComputerCraftSupport.DISPLAY_LIMITS);
    private final DrawingLogic drawingLogic = new DrawingLogic(this);
    /** Client: the layer of the current GUI that draws {@link #drawing}, or null. */
    private @org.jetbrains.annotations.Nullable DrawingLayer drawingLayer;

    // ── Constructor ──

    public StockMarketDisplayBlockEntity(BlockPos pos, BlockState blockState) {
        super(StockMarketEntities.STOCKMARKET_DISPLAY_BLOCK_ENTITY.get(), pos, blockState);
    }

    // ── Public API ──

    public DisplayType getDisplayType() { return displayType; }
    public ItemID getSelectedItemID() { return selectedItemID; }
    public ItemID getSecondItemID() { return secondItemID; }
    public CandlestickChart getChart() { return chart; }
    /** SM-420: @return true if this display's chart auto-scales its Y axis */
    public boolean isAutoScaleY() { return autoScaleY; }

    /** SM-447: the Lua view control; always call it on {@link #getControllerEntity()} (a display's state lives there). */
    public net.kroia.stockmarket.integration.computercraft.DisplayViewLogic getViewLogic() { return viewLogic; }

    // ── SM-447: DisplayViewHost (CC: Tweaked view control) ──

    /** Displays have no owner (any script may control any display); the controller's position identifies the whole screen. */
    @Override
    public BlockPos displayPos() { return target().getBlockPos(); }

    /** SM-447: the Lua drawing methods; always call it on {@link #getControllerEntity()}. */
    public DrawingLogic getDrawingLogic() { return drawingLogic; }

    // ── SM-447: DrawingHost (CC: Tweaked drawing) ──

    /**
     * SM-447: the screen's controller, resolved on the server thread (every tick, see {@link #serverTick}) because the
     * script's computer thread must not call level.getBlockEntity (it returns null there). Null = not resolved / no screen.
     */
    private volatile StockMarketDisplayBlockEntity controllerCache;

    @Override
    public void serverTick() {
        super.serverTick();
        controllerCache = getControllerEntity() instanceof StockMarketDisplayBlockEntity c ? c : null;
    }

    /** The state of the whole screen lives in its controller block; a block outside any screen uses itself. Safe on any thread. */
    public StockMarketDisplayBlockEntity target() {
        StockMarketDisplayBlockEntity c = controllerCache;
        return c != null && !c.isRemoved() ? c : this;
    }

    // ── BS-338: the "Right-click to configure" hint of an unconfigured screen can be switched off by a script ──

    private static final String PLACEHOLDER_KEY = "placeholderEnabled";
    private boolean placeholderEnabled = true;
    /** Client: the flag changed in the last loaded tag, so afterLoad rebuilds the screen. */
    private boolean placeholderChanged;

    /** @return whether the unconfigured screen shows its hint (state of the screen's controller) */
    @Override public boolean isPlaceholderEnabled() { return target().placeholderEnabled; }

    /**
     * Switches the unconfigured screen's hint on or off. May be called off the server thread, so the change is applied
     * there: stored in the controller, passed to the group's members, rebuilt (unconfigured) or synced to the clients.
     *
     * @param enabled false = no hint, only the script's drawing layer
     */
    @Override
    public void setPlaceholderEnabled(boolean enabled) {
        StockMarketDisplayBlockEntity t = target();
        onServerThread(() -> {
            if (t.placeholderEnabled == enabled) return;
            t.placeholderEnabled = enabled;
            t.setChanged();
            t.propagateConfigToGroup(); // a later controller of the group keeps it
            if (t.displayType == DisplayType.NONE) t.rebuildGui(); // rebuilds and syncs
            else t.syncToClientPublic();
        });
    }

    @Override public BlockEntity blockEntity() { return this; }
    @Override public DisplayDrawing drawing() { return target().drawing; }

    @Override
    public int[] canvasSize() {
        StockMarketDisplayBlockEntity t = target();
        return new int[]{Math.max(1, t.getGroupWidth()) * DISPLAY_CONFIG.virtualWidth(), Math.max(1, t.getGroupHeight()) * DISPLAY_CONFIG.virtualHeight()};
    }

    /** Called on the script's thread: marks the block for saving and sends the frame once, both from the server thread. */
    @Override
    public void sendFrame(DrawFrame frame) {
        StockMarketDisplayBlockEntity t = target();
        if (level == null || level.getServer() == null) return;
        Runnable task = () -> {
            t.setChanged();
            DisplayFramePacket.sendToTracking(t, frame);
        };
        if (level.getServer().isSameThread()) task.run(); else level.getServer().execute(task);
    }

    @Override
    public void applyFrame(DrawFrame frame) {
        if (drawing.setShown(frame) && drawingLayer != null)
            drawingLayer.invalidate();
    }

    /** The chart's time/price mapping for script shapes in "chart" space; null while no chart with candles shows. */
    private @org.jetbrains.annotations.Nullable net.kroia.banksystem.integration.computercraft.drawing.ChartSpaceMapper chartMapper() {
        return displayType == DisplayType.PRICE_CHART && chart != null ? chart.asChartSpaceMapper() : null;
    }

    @Override public @org.jetbrains.annotations.Nullable ItemID market() { return selectedItemID; }
    @Override public @org.jetbrains.annotations.Nullable ItemID pair() { return secondItemID; }
    @Override public boolean autoScale() { return autoScaleY; }
    @Override public @org.jetbrains.annotations.Nullable CompoundTag view() { return pendingViewport == null ? null : pendingViewport.copy(); }

    @Override
    public void applyMarket(ItemID market, @org.jetbrains.annotations.Nullable ItemID pair) {
        onServerThread(() -> setConfig(DisplayType.PRICE_CHART, market, pair));
    }

    @Override
    public void applyAutoScale(boolean on) {
        onServerThread(() -> {
            autoScaleY = on;
            if (pendingViewport != null) pendingViewport.putBoolean("autoScaleY", on);
            viewRevision++; // the client chart re-reads the flag and the view
            syncToClientPublic();
        });
    }

    @Override
    public void applyView(CompoundTag script) {
        CompoundTag view = CandlestickChart.checkedViewport(script); // SM-539
        if (view == null) return;
        onServerThread(() -> {
            view.putBoolean("autoScaleY", autoScaleY);
            pendingViewport = view;
            viewRevision++;
            syncToClientPublic();
        });
    }

    /** Peripheral calls may finish on another thread (slave answers); block entity state is only touched on the server thread. */
    private void onServerThread(Runnable task) {
        if (level == null || level.getServer() == null) return;
        level.getServer().execute(task);
    }

    /**
     * Convenience overload for Item/Money mode (no second item).
     */
    public void setConfig(DisplayType type, ItemID itemID) {
        setConfig(type, itemID, null);
    }

    /** SM-376: how far (blocks) a player may stand from a display's screen to change its config or chart view. */
    public static final double MAX_INTERACT_DISTANCE = 8.0;

    /**
     * SM-376: true if {@code position} is within {@link #MAX_INTERACT_DISTANCE} blocks of the nearest block centre
     * of this display's whole screen (its group), not only of the top-left controller block, so a large screen can
     * be set up from its far corner. A block in no group counts alone (same as the old controller-only check).
     *
     * @param position the player's position
     */
    public boolean isWithinReach(Vec3 position) {
        BlockPos topLeft = getControllerPos() != null ? getControllerPos() : getBlockPos();
        // the group's "right" as in ModUtilities' AbstractDisplayBlockEntity.getRightDirection (package-private there)
        Direction right = getBlockState().getValue(HorizontalDirectionalBlock.FACING).getCounterClockWise();
        BlockPos bottomRight = topLeft.relative(right, Math.max(1, getGroupWidth()) - 1)
                .below(Math.max(1, getGroupHeight()) - 1);
        // deflate(0.5): the box of the block centres
        return AABB.encapsulatingFullBlocks(topLeft, bottomRight).deflate(0.5).distanceToSqr(position)
                <= MAX_INTERACT_DISTANCE * MAX_INTERACT_DISTANCE;
    }

    /**
     * Sets the display configuration. Propagates the config to all displays in
     * the group so they stay connected, then recalculates groups if the channel
     * (type, market or pair) changed and rebuilds the GUI. SM-360: a display
     * switched to the market of a touching display joins it right away, as on
     * the first setup, instead of on the next block change nearby.
     * <p>
     * SM-364: a change of type or market drops the stored chart view (price range,
     * zoom, timeframe), so the new market's chart fits its own candles instead of
     * showing the old market's price range.
     *
     * @param type         the display type
     * @param itemID       the primary market item
     * @param secondItemID optional second market item for cross-rate (Item/Item) display; null for Item/Money
     */
    public void setConfig(DisplayType type, ItemID itemID, ItemID secondItemID) {
        if (itemID != null && IndexTrading.isIndexKey(itemID)) secondItemID = null; // SM-500: an index has no pair mode
        DisplayType oldType = this.displayType;
        String oldChannel = getChannelId();
        boolean changed = oldType != type || !itemIDEquals(this.selectedItemID, itemID)
                || !itemIDEquals(this.secondItemID, secondItemID);
        this.displayType = type;
        this.selectedItemID = itemID;
        this.secondItemID = secondItemID;
        // Before recalculateGroups: its transfer state (saveCustomData) would carry the old view.
        if (changed) pendingViewport = null;

        if (level != null && !level.isClientSide()) {
            propagateConfigToGroup();
            if (!oldChannel.equals(getChannelId())) {
                net.minecraft.core.Direction facing = getBlockState().getValue(HorizontalDirectionalBlock.FACING);
                AbstractDisplayBlockEntity.recalculateGroups(level, getBlockPos(), facing);
            }
            rebuildGui();
        }
    }

    /**
     * Propagates displayType and selectedItemID to all display block entities
     * in this controller's group so they share the same channel and stay merged.
     */
    private void propagateConfigToGroup() {
        if (level == null || !isController()) return;

        BlockPos myPos = getBlockPos();
        int radius = getGroupWidth() + getGroupHeight();

        for (BlockPos bp : BlockPos.betweenClosed(
                myPos.offset(-radius, -radius, -radius),
                myPos.offset(radius, radius, radius))) {
            if (bp.equals(myPos)) continue;
            BlockEntity be = level.getBlockEntity(bp);
            if (be instanceof StockMarketDisplayBlockEntity other) {
                if (myPos.equals(other.getControllerPos())) {
                    other.displayType = this.displayType;
                    other.selectedItemID = this.selectedItemID;
                    other.secondItemID = this.secondItemID;
                    other.placeholderEnabled = this.placeholderEnabled;
                    other.setChanged();
                }
            }
        }
    }

    // ── AbstractDisplayBlockEntity overrides ──

    @Override
    public DisplayConfig getDisplayConfig() {
        return DISPLAY_CONFIG;
    }

    @Override
    public ContentBuilder getContentBuilder() {
        return switch (displayType) {
            case NONE -> {
                final boolean placeholder = placeholderEnabled;
                yield (gui, w, h) -> { if (placeholder) buildUnconfiguredUI(gui, w, h); addDrawingLayer(gui, w, h); };
            }
            case PRICE_CHART -> {
                final ItemID itemID = selectedItemID;
                final ItemID secondID = secondItemID;
                final long blockKey = getBlockPos().asLong();
                yield (gui, w, h) -> { buildPriceChart(gui, w, h, itemID, secondID, blockKey); addDrawingLayer(gui, w, h); };
            }
        };
    }

    @Override
    public String getChannelId() {
        return switch (displayType) {
            case NONE -> "sm_none";
            case PRICE_CHART -> {
                if (selectedItemID != null && secondItemID != null) {
                    yield "sm_pair_" + selectedItemID.getShort() + "_" + secondItemID.getShort();
                }
                yield "sm_chart_" + (selectedItemID != null ? selectedItemID.getShort() : "none");
            }
        };
    }

    @Override
    public boolean opensSyncedScreenOnUse() {
        // Don't use the built-in DisplayInteractionScreen — it creates a GUI copy
        // whose viewport changes are never written back. We use DisplayChartScreen instead.
        return false;
    }

    /**
     * Applies viewport state from an external source (e.g. the DisplayChartScreen
     * writing back after the player closes it). Updates both the live chart and
     * the pending state for persistence across rebuilds.
     * <p>
     * SM-539: a view {@link CandlestickChart#checkedViewport} refuses changes nothing (null still drops the view).
     */
    public void applyViewport(CompoundTag viewport) {
        if (viewport != null && (viewport = CandlestickChart.checkedViewport(viewport)) == null) return;
        // SM-420: the view tag carries the auto-scale flag (written by the chart); the field stays authoritative
        if (viewport != null && viewport.contains("autoScaleY"))
            autoScaleY = NbtCompat.getBoolean(viewport, "autoScaleY");
        this.pendingViewport = viewport;
        if (chart instanceof DisplayCandlestickChart dcc) {
            dcc.setInitialViewport(viewport);
        }
        setChanged();
    }

    @Override
    protected void wireCallbacks(Gui gui) {
        CandlestickChart found = null;
        drawingLayer = null;
        for (var el : gui.getElements()) {
            if (el instanceof CandlestickChart c && found == null) {
                found = c;
            } else if (el instanceof DrawingLayer layer) {
                drawingLayer = layer;
                layer.bind(drawing, this::chartMapper);
            }
        }
        if (found instanceof DisplayCandlestickChart f) f.setAutoScaleY(autoScaleY); // SM-420
        if (found != chart) {
            // The GUI was rebuilt: save the old chart's view before discarding it. Only a connected chart has
            // a real view (SM-364): the server-side chart never connects (its view is the constructor
            // default), and afterLoad disconnects the old market's chart before a market change.
            if (chart instanceof DisplayCandlestickChart dcc) {
                if (dcc.isConnected()) pendingViewport = dcc.getViewportState();
                dcc.disconnect();
            }
            chart = found;
        } else if (chart instanceof DisplayCandlestickChart dcc && dcc.isConnected()) {
            // SM-389: a data load that kept the GUI leaves its connected chart alone. Re-applying the chart's own
            // view switched its auto-widen off for good, and before its first fit froze the default 0-500 range.
            return;
        }
        // SM-389: the untouched default view (a chart that never fitted) is not handed on; the chart fits itself
        if (pendingViewport != null && CandlestickChart.isUntouchedDefaultViewport(pendingViewport))
            pendingViewport = null;
        // Pass saved viewport to new chart (applied once it connects to market)
        if (chart instanceof DisplayCandlestickChart dcc && pendingViewport != null) {
            dcc.setInitialViewport(pendingViewport);
        }
    }

    @Override
    protected void onControllerTick() {
        // No server-side data fetching needed.
        // The DisplayCandlestickChart lazily connects to the client-side market cache.
    }

    @Override
    protected void saveCustomData(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putString("displayType", displayType.getId());
        if (selectedItemID != null) {
            tag.putShort("selectedItemID", selectedItemID.getShort());
        }
        if (secondItemID != null) {
            tag.putShort("secondItemID", secondItemID.getShort());
        }
        // Only save viewport if it contains real user-set state (connected chart
        // or previously saved pending state). The server-side chart is never connected,
        // so its default viewport values won't be saved and won't prevent auto-centering.
        if (chart instanceof DisplayCandlestickChart dcc && dcc.isConnected()) {
            tag.put("viewport", dcc.getViewportState());
        } else if (pendingViewport != null) {
            tag.put("viewport", pendingViewport);
        }
        if (autoScaleY) tag.putBoolean("autoScaleY", true); // SM-420
        if (!placeholderEnabled) tag.putBoolean(PLACEHOLDER_KEY, false); // BS-338: missing = on
        if (viewRevision != 0) tag.putInt("viewRev", viewRevision); // SM-447
        drawing.shown().save(tag); // SM-447: the script's frame survives a reload and reaches joining clients
    }

    @Override
    protected void loadCustomData(CompoundTag tag, HolderLookup.Provider registries) {
        if (tag.contains("displayType")) {
            displayType = DisplayType.fromId(NbtCompat.getString(tag, "displayType"));
        }
        if (tag.contains("selectedItemID")) {
            selectedItemID = idFromShort(NbtCompat.getShort(tag, "selectedItemID")); // SM-500: negative = index
        } else {
            selectedItemID = null;
        }
        if (tag.contains("secondItemID")) {
            secondItemID = new ItemID(NbtCompat.getShort(tag, "secondItemID"));
        } else {
            secondItemID = null;
        }
        // No "viewport" means no stored view (mirrors saveCustomData), e.g. after a market change (SM-364)
        // SM-539: a bad view saved by an older version is dropped
        CompoundTag view = tag.contains("viewport") ? CandlestickChart.checkedViewport(NbtCompat.getCompound(tag, "viewport")) : null;
        // SM-379: worlds from before SM-364 can hold the untouched default view (price range 0-500) of a chart
        // that never got data; drop exactly that one so the chart fits its market. A view a player set stays.
        pendingViewport = view != null && CandlestickChart.isUntouchedDefaultViewport(view) ? null : view;
        // SM-420: own key, missing = off; keep the view tag consistent with it
        autoScaleY = tag.contains("autoScaleY") && NbtCompat.getBoolean(tag, "autoScaleY");
        boolean placeholder = !tag.contains(PLACEHOLDER_KEY) || NbtCompat.getBoolean(tag, PLACEHOLDER_KEY); // BS-338
        placeholderChanged = placeholder != placeholderEnabled;
        placeholderEnabled = placeholder;
        viewRevision = tag.contains("viewRev") ? NbtCompat.getInt(tag, "viewRev") : 0; // SM-447
        if (drawing.setShown(DrawFrame.load(tag)) && drawingLayer != null) drawingLayer.invalidate(); // SM-447
        // keep the view's entry in step with the field, but never add "off" or drop the key, so stored views load unchanged
        if (pendingViewport != null && (autoScaleY || pendingViewport.contains("autoScaleY")))
            pendingViewport.putBoolean("autoScaleY", autoScaleY);
    }

    @Override // mc<=1.21.5
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) { DisplayType oldType = displayType; ItemID oldItemID = selectedItemID; ItemID oldSecondID = secondItemID; int oldViewRev = viewRevision; super.loadAdditional(tag, registries); afterLoad(oldType, oldItemID, oldSecondID, oldViewRev); } // mc<=1.21.5
    //@Override // mc>=1.21.6
    //protected void loadAdditional(net.minecraft.world.level.storage.ValueInput input) { DisplayType oldType = displayType; ItemID oldItemID = selectedItemID; ItemID oldSecondID = secondItemID; int oldViewRev = viewRevision; super.loadAdditional(input); afterLoad(oldType, oldItemID, oldSecondID, oldViewRev); } // mc>=1.21.6

    /**
     * Client-side controller refresh after the base class loaded the tag
     * (version-neutral part of loadAdditional). Rebuilds the GUI when the display
     * type or a selected market changed, then re-wires the callbacks.
     *
     * @param oldType     display type before the load
     * @param oldItemID   selected item before the load
     * @param oldSecondID second selected item before the load
     * @param oldViewRev  SM-447: script view counter before the load
     */
    private void afterLoad(DisplayType oldType, ItemID oldItemID, ItemID oldSecondID, int oldViewRev) {
        if (level != null && level.isClientSide() && isController()) {
            if (oldType != this.displayType || !itemIDEquals(oldItemID, this.selectedItemID) || !itemIDEquals(oldSecondID, this.secondItemID) || placeholderChanged) {
                // Disconnect old chart before rebuilding
                if (chart instanceof DisplayCandlestickChart dcc) {
                    dcc.disconnect();
                }
                rebuildGui();
            }
            if (gui != null) {
                wireCallbacks(gui);
            }
            // SM-447: a script set the view (or the auto-scale): hand it to the live chart, which a block update leaves alone
            if (oldViewRev != viewRevision && pendingViewport != null && chart instanceof DisplayCandlestickChart dcc) {
                dcc.setAutoScaleY(autoScaleY);
                dcc.setInitialViewport(pendingViewport);
            }
        }
    }

    @Override
    public void onInputSynced() {
        // No interactive input to sync for the display block.
    }

    @Override
    public void setRemoved() {
        controllerCache = null;
        if (level != null && level.isClientSide()) {
            if (chart instanceof DisplayCandlestickChart dcc) {
                dcc.disconnect();
            }
        }
        super.setRemoved();
    }

    // ── Unconfigured UI ──

    // T-159: the display GUI is built and rendered client-side only (ContentBuilder),
    // so translatable texts resolve in the client's language here.
    private static void buildUnconfiguredUI(Gui gui, int w, int h) {
        Label title = new Label(Component.translatable("block.stockmarket.stockmarket_display_block").getString());
        title.setBounds(0, h / 2 - 16, w, 14);
        title.setAlignment(GuiElement.Alignment.CENTER);
        title.setTextColor(ColorUtilities.getRGB(200, 220, 255));
        gui.addElement(title);

        Label hint = new Label(Component.translatable("gui.stockmarket.display.right_click_hint").getString());
        hint.setBounds(0, h / 2 + 2, w, 12);
        hint.setAlignment(GuiElement.Alignment.CENTER);
        hint.setTextColor(ColorUtilities.getRGB(140, 140, 160));
        gui.addElement(hint);
    }

    // ── Price Chart UI ──

    private static void buildPriceChart(Gui gui, int w, int h, ItemID itemID, ItemID secondItemID, long blockKey) {
        int margin = 4;
        int iconSize = 16;
        int iconAreaWidth = iconSize + margin;

        // Chart fills display area, with right margin for the icon(s)
        DisplayCandlestickChart chart = new DisplayCandlestickChart(itemID, secondItemID, blockKey);
        chart.setBounds(margin, margin, w - margin * 2 - iconAreaWidth, h - margin * 2);
        gui.addElement(chart);

        // Show market icon(s) on the right edge
        if (itemID != null) {
            if (IndexTrading.isIndexKey(itemID)) {
                // SM-500: an index has no item stack; the chart fills the icon in once the index list is loaded
                ItemView icon = new ItemView(w - margin - iconSize, (h - iconSize) / 2, iconSize, iconSize);
                icon.setShowTooltip(true);
                gui.addElement(icon);
                chart.setIconView(icon);
            } else if (secondItemID != null) {
                // Pair mode: show both icons vertically centered
                int totalHeight = iconSize * 2 + 2;
                int iconX = w - margin - iconSize;
                int startY = (h - totalHeight) / 2;

                ItemView haveIcon = new ItemView(iconX, startY, iconSize, iconSize);
                haveIcon.setItemStack(ClientMarketManager.marketStack(itemID));
                haveIcon.setShowTooltip(true);
                gui.addElement(haveIcon);
                chart.addMarketIcon(haveIcon, itemID);

                ItemView wantIcon = new ItemView(iconX, startY + iconSize + 2, iconSize, iconSize);
                wantIcon.setItemStack(ClientMarketManager.marketStack(secondItemID));
                wantIcon.setShowTooltip(true);
                gui.addElement(wantIcon);
                chart.addMarketIcon(wantIcon, secondItemID);
            } else {
                // Single mode: one icon vertically centered
                int iconX = w - margin - iconSize;
                int iconY = (h - iconSize) / 2;
                ItemView icon = new ItemView(iconX, iconY, iconSize, iconSize);
                icon.setItemStack(ClientMarketManager.marketStack(itemID));
                icon.setShowTooltip(true);
                gui.addElement(icon);
                chart.addMarketIcon(icon, itemID);
            }
        }
    }

    /** SM-447: the top layer that draws the script's frame over the whole canvas. */
    private static void addDrawingLayer(Gui gui, int w, int h) {
        DrawingLayer layer = new DrawingLayer();
        layer.setBounds(0, 0, w, h);
        gui.addElement(layer);
    }

    // ── Utility ──

    /**
     * SM-500: the market id stored as a short: a positive number is an item market, a negative one an index
     * ({@link IndexTrading#key}), so old saves (item ids only) load unchanged and the NBT key stays the same.
     *
     * @param id the stored short
     * @return the item id, or the index key
     */
    public static ItemID idFromShort(short id) {
        return id < 0 ? IndexTrading.key(-id) : new ItemID(id);
    }

    private static boolean itemIDEquals(ItemID a, ItemID b) {
        if (a == null && b == null) return true;
        if (a == null || b == null) return false;
        return a.getShort() == b.getShort();
    }
}
