package net.kroia.stockmarket.screen.uiElements;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.gui.elements.*;
import net.kroia.modutilities.gui.layout.LayoutVertical;
import net.kroia.stockmarket.data.table.record.OrderRecordStruct;
import net.kroia.stockmarket.networking.request.TransactionHistoryRequest;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.util.InFlightGuard;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.network.chat.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Scrollable panel displaying all players' completed trades for a specific market.
 * <p>
 * Data is loaded on-demand via {@link TransactionHistoryRequest}.
 * Uses a dirty-flag pattern to defer the UI rebuild to the next render frame.
 */
public class TransactionHistoryPanel extends StockMarketGuiElement {

    private static final int MAX_RESULTS = 100;
    private static final long AUTO_REFRESH_INTERVAL_MS = 3000;
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT).withZone(ZoneId.systemDefault());

    private final VerticalListView recordListView;

    // Dirty-flag for deferred rebuild
    private boolean needsRebuild = true; // SM-551: builds the "Loading..." line
    private boolean loaded = false;
    private List<OrderRecordStruct> pendingRecords = new ArrayList<>();
    private long lastRefreshMs = 0;
    /** One {@link TransactionHistoryRequest} at a time, released even when the request fails. */
    private final InFlightGuard refreshGuard = new InFlightGuard();
    @org.jetbrains.annotations.Nullable
    private ItemID currentMarketID;

    public TransactionHistoryPanel() {
        super();
        setEnableBackground(true);

        recordListView = new VerticalListView();
        LayoutVertical layout = new LayoutVertical();
        layout.stretchX = true;
        layout.stretchY = false;
        recordListView.setLayout(layout);
        addChild(recordListView);
    }

    /**
     * Sends a {@link TransactionHistoryRequest} to the server for the given market
     * and updates the panel when the response arrives.
     *
     * @param marketID the market item ID to fetch transaction history for
     */
    public void refresh(ItemID marketID) {
        if (marketID == null) return;
        if (!marketID.equals(currentMarketID)) { // SM-551: another market's rows are not this market's
            loaded = false;
            pendingRecords = new ArrayList<>();
            needsRebuild = true;
        }
        this.currentMarketID = marketID;
        // At most one request in flight (the master reads the history on its DB executor, which can
        // be slow). A refresh asked for meanwhile, e.g. after a market switch, runs on the first
        // frame after the running one has completed.
        boolean sent = refreshGuard.send(
                () -> BACKEND_INSTANCES.NETWORKING.TRANSACTION_HISTORY_REQUEST.sendRequestToServer(
                        new TransactionHistoryRequest.InputData(marketID, MAX_RESULTS)),
                response -> {
                    if (!marketID.equals(currentMarketID)) {
                        lastRefreshMs = 0; // answer for the previous market: fetch the current one now
                        return;
                    }
                    updateRecords(response.records());
                });
        if (!sent)
            lastRefreshMs = 0; // poll again as soon as the running request is done
    }

    /**
     * Replaces the displayed records. Thread-safe via dirty flag.
     * <p>
     * The auto-refresh polls every few seconds; if the server returns the same records
     * (OrderRecordStruct is a record of value fields, so List.equals compares contents)
     * the rebuild is skipped so the list isn't torn down and recreated for nothing.
     *
     * @param records the new list of transaction history records
     */
    public void updateRecords(List<OrderRecordStruct> records) {
        List<OrderRecordStruct> next = records != null ? new ArrayList<>(records) : new ArrayList<>();
        if (loaded && next.equals(pendingRecords)) return; // unchanged -> keep current widgets
        loaded = true;
        pendingRecords = next;
        needsRebuild = true;
    }

    /** @return the number of listed trades, -1 before the first answer (SM-551) */
    public int getRowCount() {
        return loaded ? pendingRecords.size() : -1;
    }

    /**
     * Applies a pending {@link #updateRecords} now, as the next frame does ({@link #render()} calls it).
     * Public as a test seam (SM-275): tests rebuild the rows without a render context.
     */
    public void applyPendingRecords() {
        if (needsRebuild) {
            needsRebuild = false;
            rebuildRecordList(pendingRecords);
        }
    }

    @Override
    protected void render() {
        applyPendingRecords();
        long now = System.currentTimeMillis();
        if (!refreshGuard.isInFlight() && now - lastRefreshMs > AUTO_REFRESH_INTERVAL_MS && currentMarketID != null) {
            lastRefreshMs = now;
            refresh(currentMarketID);
        }
    }

    @Override
    protected void layoutChanged() {
        recordListView.setBounds(0, 0, getWidth(), getHeight());
    }

    /**
     * Clears and rebuilds the record list view. Records are already sorted by time descending
     * from the server response.
     */
    private void rebuildRecordList(List<OrderRecordStruct> records) {
        recordListView.removeChilds();

        for (OrderRecordStruct record : records) {
            TradeEntryWidget entry = new TradeEntryWidget(record);
            recordListView.addChild(entry);
        }
        if (records.isEmpty())
            recordListView.addChild(UiTexts.emptyLine(loaded, "transaction_history_panel.empty"));

        layoutChanged();
    }

    // -------------------------------------------------------------------------
    //  TradeEntryWidget — single row representing one market transaction
    // -------------------------------------------------------------------------

    /**
     * Displays a single market transaction as a compact row:
     * {@code [BUY/SELL] [amount] [@ price] [timestamp]}
     * <p>
     * Player identification is omitted for simplicity — this panel focuses on
     * market-wide price/volume transparency.
     */
    private class TradeEntryWidget extends StockMarketGuiElement {

        private final Label typeLabel;
        private final Label amountLabel;
        private final Label priceLabel;
        private final Label timeLabel;

        TradeEntryWidget(OrderRecordStruct record) {
            super();
            setEnableBackground(true);

            // BUY / SELL — positive amount = buy, negative = sell
            boolean isBuy = record.amount() > 0;
            typeLabel = new Label(Component.translatable(isBuy ? "gui.stockmarket.order_row.buy" : "gui.stockmarket.order_row.sell").getString());
            typeLabel.setTextFontScale(0.8f);
            addChild(typeLabel);

            // Amount (convert from backend to display values)
            amountLabel = new Label(Numbers.amount(Math.abs(record.amount())));
            amountLabel.setTextFontScale(0.8f);
            addChild(amountLabel);

            // Price (convert from backend to display values)
            priceLabel = new Label("@ " + Numbers.money(record.price()));
            priceLabel.setTextFontScale(0.8f);
            addChild(priceLabel);

            // Timestamp
            String timeStr = TIME_FORMATTER.format(Instant.ofEpochMilli(record.time()));
            timeLabel = new Label(timeStr);
            timeLabel.setTextFontScale(0.8f);
            addChild(timeLabel);

            setHeight(24);
        }

        @Override
        protected void render() {
            // No dynamic rendering needed
        }

        @Override
        protected void layoutChanged() {
            int w = getWidth();
            int h = getHeight();
            int s = 2;
            int x = s;

            int typeWidth = UiTexts.widthFor(typeLabel, 30, "order_row.buy", "order_row.sell");
            typeLabel.setBounds(x, 0, typeWidth, h);
            x += typeWidth + s;
            amountLabel.setBounds(x, 0, 50, h);
            x += 50 + s;
            priceLabel.setBounds(x, 0, 60, h);
            x += 60 + s;
            timeLabel.setBounds(x, 0, w - x - s, h);
        }
    }
}
