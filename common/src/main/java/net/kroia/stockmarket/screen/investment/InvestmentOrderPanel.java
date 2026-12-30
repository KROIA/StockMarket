package net.kroia.stockmarket.screen.investment;

import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.CheckBox;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.TextBox;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.InvestmentManager.Result;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.networking.request.InvestmentLimitOrderRequest.Action;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * SM-440: the order panel of the investment trade view (design frames 3 and 4): Long / Short, margin mode and
 * leverage, the isolated balance with Add / Remove, Market / Limit, the amount with quick buttons and Max, take
 * profit and stop loss, the summary (order value, required margin, largest order, liquidation and margin call price
 * with their distance) and the submit button.
 * <p>
 * The margin mode and leverage are chosen here for a flat item and sent with the first order; while the item has a
 * position or an order they show the item's values, greyed out. On a close-only market only the reducing side is
 * offered; with a locked account nothing can be sent.
 */
public class InvestmentOrderPanel extends StockMarketGuiElement
{
    /**
     * What the entered order would do, for the summary and the dashed preview lines of the chart.
     *
     * @param liquidation liquidation price of the position after the order (0 = none)
     * @param marginCall  margin call price of the position after the order (0 = none)
     */
    record Preview(long liquidation, long marginCall) {}

    private static final int ROW = 12, GAP = 2;
    private static final double[] QUICK = {1, 10, 64, 320};
    /** SM-466: the quick amounts of an index (units, steps of 0.01). */
    private static final double[] QUICK_INDEX = {0.1, 1, 10, 100};

    private final InvestmentTradeView view;

    private final Label itemLabel = InvestmentUi.label("");
    private final Button longBtn, shortBtn;
    private final Label marginLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("margin")), "mode");
    private final Button isoBtn, crossBtn;
    private final Label levLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("leverage")), "lev");
    private final List<Button> levButtons = new ArrayList<>();
    private List<Integer> levValues = List.of();
    private final Hint fixedHint = new Hint();
    private final Label balLabel = InvestmentUi.label("");
    private final Label balValue = InvestmentUi.value();
    private final Button addBtn, removeBtn;
    private final Button marketBtn, limitBtn;
    private final Label limitPriceLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("limit_price")), "orders_price");
    private final TextBox limitPriceBox = priceBox();
    private final Label amountLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("amount")), "amount");
    private final TextBox amountBox = new TextBox();
    private final List<Button> quickButtons = new ArrayList<>();
    private final Button maxBtn;
    private final Label tpLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("take_profit")), "tp");
    private final TextBox tpPriceBox = priceBox(), tpAmountBox = new TextBox();
    private final Button tpAddBtn;
    private final CheckBox slCheck = InvestmentUi.tip(new CheckBox(InvestmentUi.tr("stop_loss")), "sl");
    private final TextBox slPriceBox = priceBox();
    private final Button slSetBtn;
    /** Rows 7 (margin basis) and 8 (fills per leg) belong to indices only; {@link #SUM_ORDER} places them. */
    private final Label[] sumKeys = new Label[9];
    private final Label[] sumValues = new Label[9];
    private static final int[] SUM_ORDER = {0, 7, 1, 2, 8, 3, 4, 5, 6};
    private final Label footnote = InvestmentUi.label(InvestmentUi.tr("cross_footnote"));
    private final Hint hint = new Hint();
    private final Button submitBtn;

    /** Side of the order: buy (long) or sell (short). */
    private boolean buy = true;
    private boolean isolated = true;
    private int leverage = 1;
    private boolean limitMode = false;
    /** The item whose margin mode and leverage were taken over into the selection. */
    private @Nullable ItemID initializedFor;
    private @Nullable Preview preview;
    private String longTip = "long", shortTip = "short";
    private boolean highlightAdd;
    private boolean balLaidOutIsolated = true;

    InvestmentOrderPanel(InvestmentTradeView view)
    {
        this.view = view;
        setEnableBackground(true);

        longBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("long"), () -> { buy = true; changed(); }), () -> longTip);
        shortBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("short"), () -> { buy = false; changed(); }), () -> shortTip);
        isoBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("isolated"), () -> { isolated = true; changed(); }), "isolated");
        crossBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("cross"), () -> { isolated = false; changed(); }), "cross");
        addBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("add"),
                () -> view.openDialog(InvestmentTransferDialog.Mode.MOVE_MARGIN, true)), "add");
        removeBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("remove"),
                () -> view.openDialog(InvestmentTransferDialog.Mode.MOVE_MARGIN, false)), "rem");
        marketBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("market"), () -> { limitMode = false; layoutChanged(); changed(); }), "tab_market");
        limitBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("limit"), () -> {
            limitMode = true;
            layoutChanged();
            if (limitPriceBox.getText().isEmpty()) limitPriceBox.setText(MoneyFormat.format(view.price()).replace("'", ""));
            changed();
        }), "tab_limit");
        amountBox.setTextFontScale(InvestmentUi.FONT);
        amountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        amountBox.setOnTextChanged(t -> changed());
        limitPriceBox.setOnTextChanged(t -> changed()); // SM-440: the order is re-validated on every input change
        for (int k = 0; k < QUICK.length; k++)
        {
            final int idx = k;
            quickButtons.add(InvestmentUi.button("+" + quickText(QUICK[k]), () -> {
                double step = (index() ? QUICK_INDEX : QUICK)[idx];
                amountBox.setText(Math.round((amountBox.getDouble() + step) * 100) / 100.0); // no float noise beyond 2 decimals
                changed();
            }));
        }
        maxBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("max"), this::fillMax), "max");
        tpAmountBox.setTextFontScale(InvestmentUi.FONT);
        tpAmountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        InvestmentUi.tip(tpPriceBox, "tp_price");
        InvestmentUi.tip(tpAmountBox, "tp_amount");
        tpAddBtn = InvestmentUi.tip(InvestmentUi.button("+", this::addTakeProfit), "add_tp");
        slCheck.setTextFontScale(InvestmentUi.FONT);
        slSetBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("set"), this::setStopLoss), "sl_set");
        // the margin call comes first, the liquidation below it
        String[] keys = {"order_value", "required_margin", "largest_order", "margin_call_at", "liquidation_at", "new_entry", "liquidation_after",
                "margin_basis", "fills_per_leg"};
        String[] tips = {"order_value", "required", "largest", "mc_at", "liq_at", "new_entry", "liq_after", "margin_basis", "fills_per_leg"};
        for (int k = 0; k < keys.length; k++)
        {
            sumKeys[k] = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr(keys[k])), tips[k]);
            sumValues[k] = InvestmentUi.value();
        }
        for (int k = 7; k < 9; k++) // index rows are off while an item is shown
        {
            sumKeys[k].setEnabled(false);
            sumValues[k].setEnabled(false);
        }
        // the per-leg text is long: its tooltip lists every leg
        GuiElement.HoverTooltipData fillTip = new GuiElement.HoverTooltipData();
        fillTip.textSupplier = () -> fillsText(true);
        sumValues[8].setHoverTooltipData(fillTip);
        footnote.setTextFontScale(0.6f);
        footnote.setTextColor(InvestmentUi.TEXT_DIM);
        fixedHint.setTextFontScale(0.6f);
        fixedHint.setTextColor(InvestmentUi.TEXT_DIM);
        hint.setTextFontScale(0.65f);
        hint.setTextColor(InvestmentUi.TEXT_WARN);
        hint.setEnableBackground(false);
        hint.setEnableOutline(false);
        InvestmentUi.tip(balLabel, () -> isolated ? "iso" : "cross_equity");
        submitBtn = new Button("", this::submit);
        submitBtn.setTextFontScale(0.8f);

        for (GuiElement e : new GuiElement[]{itemLabel, longBtn, shortBtn, marginLabel, isoBtn, crossBtn, levLabel,
                fixedHint, balLabel, balValue, addBtn, removeBtn, marketBtn, limitBtn, limitPriceLabel, limitPriceBox,
                amountLabel, amountBox, maxBtn, tpLabel, tpPriceBox, tpAmountBox, tpAddBtn, slCheck, slPriceBox, slSetBtn,
                footnote, hint, submitBtn})
            addChild(e);
        quickButtons.forEach(this::addChild);
        for (int k = 0; k < sumKeys.length; k++)
        {
            addChild(sumKeys[k]);
            addChild(sumValues[k]);
        }
    }

    private static String quickText(double v)
    {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static TextBox priceBox()
    {
        TextBox b = new TextBox();
        b.setTextFontScale(InvestmentUi.FONT);
        b.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        return b;
    }

    /** @return the preview of the entered order, or null when no amount is entered */
    @Nullable Preview preview()
    {
        return preview;
    }

    /** The view switched to another market: clear the inputs. */
    void onMarketChanged()
    {
        amountBox.setText("");
        limitPriceBox.setText("");
        tpPriceBox.setText("");
        tpAmountBox.setText("");
        slPriceBox.setText("");
        slCheck.setChecked(false);
        initializedFor = null;
        // SM-466: an index price can be negative, the boxes then accept a minus sign
        String priceRegex = TextBox.createRegex_onlyNumerical(true, index(), 12, 2);
        limitPriceBox.setMatchRegex(priceRegex);
        tpPriceBox.setMatchRegex(priceRegex);
        slPriceBox.setMatchRegex(priceRegex);
        amountLabel.setText(InvestmentUi.tr(index() ? "units" : "amount"));
        for (int k = 0; k < quickButtons.size(); k++) quickButtons.get(k).setText("+" + quickText((index() ? QUICK_INDEX : QUICK)[k]));
        refresh();
        layoutChanged();
    }

    private void changed()
    {
        refresh();
        view.onOrderInputChanged();
    }

    // ── values ───────────────────────────────────────────────────────────────

    private long amountRaw()
    {
        return Math.max(0, Math.round(amountBox.getDouble() * InvestmentTradeView.scale()));
    }

    /** Raw price of a price box; an index price may be negative (SM-466), an item price is never below 0. */
    private long priceOf(TextBox box)
    {
        String text = box.getText().trim();
        if (!view.isIndexShown()) return Math.max(0, MoneyFormat.parseToRaw(text));
        // SM-502: MoneyFormat.parseToRaw rejects a minus sign (returns -1 = -0.01), which made "-600" a price of -0.01:
        // a buy limit filled at once, a stop loss fired at once. Parse the digits and apply the sign here; 0 = unusable.
        boolean negative = text.startsWith("-");
        long raw = MoneyFormat.parseToRaw(negative ? text.substring(1) : text);
        return raw < 0 ? 0 : negative ? -raw : raw;
    }

    private long orderPrice()
    {
        return limitMode ? priceOf(limitPriceBox) : view.price();
    }

    /** SM-466: true while the shown product is an index (units, own leverages, gross margin, signed prices). */
    private boolean index() { return view.isIndexShown(); }

    /** @return the price an order of the panel is valid at: items need a positive price, an index any price but 0 */
    private boolean priceUsable(long price) { return index() ? price != 0 : price > 0; }

    /**
     * SM-466: what the entered order does in each leg of the index.
     *
     * @param full one line per leg (tooltip) instead of the short text of the summary row
     */
    private String fillsText(boolean full)
    {
        var info = view.indexInfo();
        if (info == null) return "";
        long volume = Math.min(amountRaw(), isReducing() ? Math.abs(size()) : Long.MAX_VALUE);
        if (volume <= 0) return "--";
        List<String> parts = new ArrayList<>();
        for (var leg : info.def().legs())
        {
            boolean legBuy = buy == (leg.quantity() > 0);
            long legAmount = Math.abs(leg.quantity()) * volume;
            parts.add(InvestmentUi.tr(legBuy ? "index.leg_buy" : "index.leg_sell", InvestmentUi.amount(legAmount),
                    ClientMarketManager.marketStack(leg.item()).getHoverName().getString()));
        }
        if (full) return String.join("\n", parts);
        String joined = String.join(" · ", parts);
        return joined.length() > 30 ? parts.get(0) + " …" : joined;
    }

    private long size()
    {
        InvestmentSnapshot.Item i = view.item();
        return i == null ? 0 : i.size();
    }

    /** Money that can back the entered order in the selected margin mode. */
    private long available()
    {
        InvestmentSnapshot s = view.snapshot();
        InvestmentSnapshot.Item i = view.item();
        if (s == null) return 0;
        if (isolated) return i != null && i.isolated() ? i.available() : 0;
        long a = s.crossAvailable();
        if (i != null && i.isolated() && !isFixed()) a += i.isolatedBalance(); // moves to the main balance with the order
        return a;
    }

    /** @return true while the item has a position or an order: margin mode and leverage are fixed */
    private boolean isFixed()
    {
        InvestmentSnapshot.Item i = view.item();
        return i != null && (i.size() != 0 || !i.orders().isEmpty() || i.orderPending());
    }

    private boolean isReducing()
    {
        long size = size();
        return size != 0 && (buy ? size < 0 : size > 0);
    }

    /** SM-496: the largest order: what the balance can secure, but at most the market's max order size (market orders). */
    private long maxVolume()
    {
        long v = affordableVolume();
        long cap = maxOrderRaw();
        return !limitMode && cap > 0 ? Math.min(v, cap) : v;
    }

    /** What the balance alone can secure (free money x leverage), or the position size when reducing. */
    private long affordableVolume()
    {
        if (isReducing()) return Math.abs(size());
        long price = orderPrice();
        if (index()) // SM-466: the margin is taken on the gross value of the legs; 0.01 steps
        {
            long gross = view.grossPerUnit();
            if (gross <= 0) return 0;
            long step = InvestmentTradeView.scale() / 100;
            long units = InvestmentMath.mulDiv(InvestmentMath.maxOpenValue(available(), leverage), InvestmentTradeView.scale(), gross);
            return units / step * step;
        }
        if (price <= 0) return 0;
        return InvestmentMath.mulDiv(InvestmentMath.maxOpenValue(available(), leverage), InvestmentTradeView.scale(), price);
    }

    /** @return the market's max order volume in raw units as pushed by its price stream; 0 = unlimited or not known yet */
    private long maxOrderRaw()
    {
        if (index()) return view.indexMaxOrderRaw();
        net.kroia.stockmarket.stockmarket.market.ClientMarket m = view.market();
        net.kroia.stockmarket.networking.stream.MarketPriceStream.TradingStatus st = m == null ? null : m.getTradingStatus();
        return st == null ? 0 : st.maxOrderVolume() * InvestmentTradeView.scale();
    }

    private void fillMax()
    {
        amountBox.setText(maxVolume() / (double) InvestmentTradeView.scale());
        changed();
    }

    // ── actions ──────────────────────────────────────────────────────────────

    private void submit()
    {
        long volume = Math.min(amountRaw(), isReducing() ? Math.abs(size()) : Long.MAX_VALUE);
        if (volume <= 0) return;
        long signed = buy ? volume : -volume;
        boolean reducing = isReducing();
        java.util.concurrent.CompletableFuture<Result> f;
        if (limitMode)
            f = reducing ? view.limit(Action.PLACE_TAKE_PROFIT, 0, volume, orderPrice(), isolated, leverage)
                         : view.limit(Action.PLACE_LIMIT, 0, signed, orderPrice(), isolated, leverage);
        else
            f = view.order(signed, isolated, leverage, false);
        long tp = priceOf(tpPriceBox), tpAmount = Math.round(tpAmountBox.getDouble() * InvestmentTradeView.scale());
        long sl = slCheck.isChecked() ? priceOf(slPriceBox) : 0;
        f.thenAccept(r -> net.minecraft.client.Minecraft.getInstance().execute(() -> {
            if (r != Result.SUCCESS) return;
            amountBox.setText("");
            if (!reducing && limitMode && !index()) // SM-498: the server keeps them with the pending entry
            {
                if (tp != 0) view.limit(Action.PLACE_TAKE_PROFIT, 0, tpAmount > 0 ? tpAmount : volume, tp, isolated, leverage);
                if (sl != 0) view.limit(Action.SET_STOP_LOSS, 0, 0, sl, isolated, leverage);
            }
            else if (!reducing) view.attachAfterFill(tp, tpAmount, sl);
            changed();
        }));
    }

    private void addTakeProfit()
    {
        long size = size();
        long price = priceOf(tpPriceBox);
        if (size == 0 || !priceUsable(price)) return; // SM-502: an index take profit may be negative
        long amount = Math.round(tpAmountBox.getDouble() * InvestmentTradeView.scale());
        view.limit(Action.PLACE_TAKE_PROFIT, 0, amount > 0 ? Math.min(amount, Math.abs(size)) : Math.abs(size), price, false, 0);
    }

    private void setStopLoss()
    {
        if (size() == 0) return;
        view.limit(Action.SET_STOP_LOSS, 0, 0, slCheck.isChecked() ? priceOf(slPriceBox) : 0, false, 0);
    }

    // ── refresh ──────────────────────────────────────────────────────────────

    /** Updates labels, enabled states, the summary and the preview from the snapshot and the inputs. */
    void refresh()
    {
        InvestmentSnapshot s = view.snapshot();
        InvestmentSnapshot.Item i = view.item();
        ItemID id = view.itemID();
        long size = size();
        boolean fixed = isFixed();
        boolean locked = view.isLocked() || s == null || !s.enabled();
        boolean closeOnly = id != null && view.isCloseOnly(id);

        // take over the item's mode and leverage: always while fixed, once for a flat item with a balance
        if (i != null && (fixed || !i.itemID().equals(initializedFor)))
        {
            isolated = i.isolated();
            leverage = i.leverage();
            initializedFor = i.itemID();
        }
        if (s != null && !view.leverages().equals(levValues)) rebuildLeverages(view.leverages());
        if (!levValues.isEmpty() && !levValues.contains(leverage)) leverage = levValues.get(0);

        // close-only: only the reducing side
        if (closeOnly && size != 0) buy = size < 0;

        itemLabel.setText(id == null ? "" : InvestmentIndices.name(id) + "  " + InvestmentUi.money(view.price()));
        longBtn.setText(InvestmentUi.tr(size > 0 ? "long_add" : size < 0 ? "long_reduce" : "long"));
        shortBtn.setText(InvestmentUi.tr(size < 0 ? "short_add" : size > 0 ? "short_reduce" : "short"));
        longTip = size > 0 ? "long_add" : size < 0 ? "long_reduce" : "long";
        shortTip = size < 0 ? "short_add" : size > 0 ? "short_reduce" : "short";
        InvestmentUi.select(longBtn, buy);
        InvestmentUi.select(shortBtn, !buy);
        longBtn.setInteractive(!(closeOnly && (size >= 0)));
        shortBtn.setInteractive(!(closeOnly && (size <= 0)));
        InvestmentUi.select(isoBtn, isolated);
        InvestmentUi.select(crossBtn, !isolated);
        isoBtn.setInteractive(!fixed && !locked);
        crossBtn.setInteractive(!fixed && !locked);
        for (int k = 0; k < levButtons.size(); k++)
        {
            InvestmentUi.select(levButtons.get(k), levValues.get(k) == leverage);
            levButtons.get(k).setInteractive(!fixed && !locked);
        }
        fixedHint.setText(InvestmentUi.tr(fixed ? "hint.fixed" : "hint.until_first_order"));
        if (fixedHint.heightFor(Math.max(0, getWidth() - 2 * padding)) != fixedHint.getHeight()) layoutChanged();

        if (isolated)
        {
            balLabel.setText(InvestmentUi.tr("isolated_balance"));
            // SM-496: the equity of the position (margin + unrealized profit), not the margin put in
            balValue.setText(InvestmentUi.money(i != null && i.isolated() ? i.isolatedBalance() + i.unrealized() : 0));
        }
        else
        {
            balLabel.setText(InvestmentUi.tr("cross_equity")); // SM-503: it shows the equity of the cross pool, not the main balance
            balValue.setText(s == null ? "--" : InvestmentUi.tr("value_free", InvestmentUi.money(s.mainBalance() + s.crossUnrealized()),
                    InvestmentUi.money(s.crossAvailable()))); // SM-496: equity of the cross pool, shrinks towards 0 near liquidation
        }
        if (balLaidOutIsolated != isolated || balTwoRows != balanceWraps(getWidth() - 2 * padding))
        {
            balLaidOutIsolated = isolated;
            layoutChanged(); // cross: no Add / Remove, the value gets the whole row
        }
        addBtn.setEnabled(isolated);
        removeBtn.setEnabled(isolated);
        addBtn.setInteractive(!locked && !(i != null && !i.isolated() && fixed));
        removeBtn.setInteractive(!locked && i != null && i.isolated() && i.available() > 0);

        InvestmentUi.select(marketBtn, !limitMode);
        InvestmentUi.select(limitBtn, limitMode);
        limitPriceLabel.setEnabled(limitMode);
        limitPriceBox.setEnabled(limitMode);
        tpAddBtn.setInteractive(!locked && size != 0);
        slSetBtn.setInteractive(!locked && size != 0);

        // summary
        boolean reducing = isReducing();
        long price = orderPrice();
        long volume = Math.min(amountRaw(), reducing ? Math.abs(size) : Long.MAX_VALUE);
        long signed = buy ? volume : -volume;
        long scale = InvestmentTradeView.scale();
        long value = InvestmentMath.marketValue(volume, price, scale);
        // SM-466: an index's margin is taken on the gross value (every leg counts with its absolute value)
        long gross = index() ? InvestmentMath.mulDiv(view.grossPerUnit(), volume, scale) : value;
        long required = reducing ? 0 : InvestmentMath.requiredMargin(gross, leverage);
        long available = available();
        long entry = i == null ? 0 : i.entryValue();
        InvestmentMath.Fill after = index() ? InvestmentIndices.applyIndexFill(size, entry, signed, value)
                : InvestmentMath.applyFill(size, entry, signed, value);
        long isoBal = i != null && i.isolated() ? i.isolatedBalance() : 0;
        double liqF = s == null ? 0 : s.liquidationFraction(), mcF = s == null ? 0 : s.marginCallFraction();
        long liqAfter = view.thresholdPrice(after.size(), after.entryValue(), isolated, isoBal, liqF);
        long mcAfter = view.thresholdPrice(after.size(), after.entryValue(), isolated, isoBal, mcF);
        preview = volume > 0 && s != null && after.size() != 0 ? new Preview(liqAfter, mcAfter) : null;

        sumValues[0].setText("≈ " + InvestmentUi.money(value));
        sumValues[7].setText("≈ " + InvestmentUi.money(gross));
        sumValues[8].setText(fillsText(false));
        sumValues[1].setText(InvestmentUi.money(required));
        sumValues[2].setText(InvestmentUi.amount(maxVolume()));
        if (size != 0 && i != null)
        {
            sumValues[3].setText(distance(view.thresholdPrice(size, entry, i.isolated(), isoBal, mcF), view.price(), !i.isolated()));
            sumValues[4].setText(distance(i.liquidationPrice(), view.price(), !i.isolated()));
            sumValues[5].setText(after.size() == 0 ? "--" : InvestmentUi.money(InvestmentMath.mulDiv(after.entryValue(), scale, Math.abs(after.size()))));
            sumValues[6].setText(after.size() == 0 ? "--" : distance(liqAfter, view.price(), !isolated));
        }
        else
        {
            sumValues[3].setText(volume > 0 ? distance(mcAfter, price, !isolated) : "--");
            sumValues[4].setText(volume > 0 ? distance(liqAfter, price, !isolated) : "--");
        }
        boolean showAfter = size != 0;
        for (int k = 5; k < 7; k++)
        {
            sumKeys[k].setEnabled(showAfter);
            sumValues[k].setEnabled(showAfter);
        }
        boolean idx = index();
        if (sumKeys[7].isEnabled() != idx)
        {
            for (int k = 7; k < 9; k++)
            {
                sumKeys[k].setEnabled(idx);
                sumValues[k].setEnabled(idx);
            }
            layoutChanged(); // the rows of an index make room
        }
        footnote.setEnabled(!isolated);

        // hint and submit
        String hintText = "";
        boolean cannotCover = isolated && !reducing && volume > 0 && required > available;
        // SM-496: an isolated item without money says so even before an amount is entered
        boolean noIsoBalance = isolated && size == 0 && !closeOnly && available <= 0;
        // SM-440: every reason the order cannot be placed with the current inputs disables the button and is said in the hint
        long maxOrder = maxOrderRaw();
        boolean overMaxOrder = !limitMode && maxOrder > 0 && volume > maxOrder;
        boolean overBalance = !isolated && !reducing && volume > 0 && required > available;
        highlightAdd = cannotCover || noIsoBalance;
        addBtn.setBackgroundColor(highlightAdd ? InvestmentUi.HIGHLIGHT : InvestmentUi.UNSELECTED);
        if (s != null && !s.enabled()) hintText = "";
        else if (i != null && i.liquidating()) hintText = InvestmentUi.tr("hint.liquidating");
        else if (i != null && i.orderPending()) hintText = InvestmentUi.tr("hint.order_pending");
        else if (closeOnly && size == 0) hintText = InvestmentUi.tr("hint.close_only_flat");
        else if (closeOnly) hintText = InvestmentUi.tr("hint.close_only_max", InvestmentUi.amount(Math.abs(size)));
        else if (noIsoBalance && !cannotCover) hintText = InvestmentUi.tr("hint.no_isolated_balance");
        else if (cannotCover) hintText = InvestmentUi.tr("hint.move_first", InvestmentUi.money(required - available));
        else if (overMaxOrder) hintText = InvestmentUi.tr("hint.max_order", InvestmentUi.amount(maxOrder));
        else if (overBalance) hintText = InvestmentUi.tr("hint.exceeds_balance", InvestmentUi.amount(affordableVolume()));
        hint.setText(hintText);
        if (hint.heightFor(Math.max(0, getWidth() - 6)) != hint.getHeight()) layoutChanged(); // the layout makes room for the lines

        boolean canSend = !locked && view.tradingState() == MarketSettings.TradingState.OPEN && volume > 0 && priceUsable(price) && !cannotCover && !overMaxOrder && !overBalance
                && !(closeOnly && !reducing)
                && !(i != null && (i.orderPending() || i.liquidating()));
        submitBtn.setInteractive(canSend);
        String name = id == null ? "" : InvestmentIndices.name(id);
        String key = size == 0 ? (buy ? "submit.open_long" : "submit.open_short")
                : size > 0 ? (buy ? "submit.add_long" : "submit.reduce_long")
                : (buy ? "submit.reduce_short" : "submit.add_short");
        submitBtn.setText(InvestmentUi.tr(key, InvestmentUi.amount(volume), name));
        submitBtn.setBackgroundColor(buy ? 0xFF2e7d4f : 0xFF9c3b37);
    }

    /** "≈ price (−x %)" with a star for a cross position; "--" for none. */
    private String distance(long target, long price, boolean cross)
    {
        // SM-466: an index price may be negative; with a short leg the distance is absolute, not a percentage (I3)
        if (index() ? target == 0 : target <= 0) return "--";
        String pct = index() && InvestmentIndices.hasShortLeg(view.itemID()) ? " (" + InvestmentUi.signedMoney(target - price) + ")"
                : price > 0 ? " (" + InvestmentUi.percent((double) (target - price) / price) + ")" : "";
        return "≈ " + InvestmentUi.money(target) + pct + (cross ? " *" : "");
    }

    private void rebuildLeverages(List<Integer> values)
    {
        levButtons.forEach(this::removeChild);
        levButtons.clear();
        levValues = new ArrayList<>(values);
        for (int lev : values)
        {
            Button b = InvestmentUi.tip(InvestmentUi.button(lev + "x", () -> { leverage = lev; changed(); }), "lev");
            levButtons.add(b);
            addChild(b);
        }
        layoutChanged();
    }

    /** @return the Long button (GUI tests) */
    public Button getLongButton() { return longBtn; }
    /** @return the Short button (GUI tests) */
    public Button getShortButton() { return shortBtn; }
    /** @return the margin-mode buttons Isolated, Cross (GUI tests) */
    public Button[] getMarginButtons() { return new Button[]{isoBtn, crossBtn}; }
    /** @return the leverage buttons (GUI tests) */
    public List<Button> getLeverageButtons() { return levButtons; }
    /** @return the Add button of the isolated balance (GUI tests) */
    public Button getAddButton() { return addBtn; }
    /** @return true when the Add button is highlighted because the balance cannot cover the order (GUI tests) */
    public boolean isAddHighlighted() { return highlightAdd; }
    /** @return the amount box (GUI tests) */
    public TextBox getAmountBox() { return amountBox; }
    /** @return the submit button (GUI tests) */
    public Button getSubmitButton() { return submitBtn; }
    /** @return the hint below the summary (GUI tests) */
    public Hint getHint() { return hint; }
    /** @return the limit price box (GUI tests) */
    public TextBox getLimitPriceBox() { return limitPriceBox; }
    /** @return the Limit mode button (GUI tests) */
    public Button getLimitButton() { return limitBtn; }
    /** @return the Max button (GUI tests) */
    public Button getMaxButton() { return maxBtn; }
    /** @return the key labels of the summary rows, top to bottom (GUI tests) */
    public Label[] getSummaryKeys() { return sumKeys; }
    /** @return the translated text of a key label of the panel, e.g. {@code margin_call_at} (GUI tests) */
    public static String keyText(String key)
    {
        return InvestmentUi.tr(key);
    }
    /**
     * @return the buttons that end a row of the panel: every one has to end at the same x (GUI tests)
     */
    public List<Button> getRightEdgeButtons()
    {
        List<Button> out = new ArrayList<>(List.of(shortBtn, crossBtn, removeBtn, limitBtn, maxBtn, tpAddBtn, slSetBtn, submitBtn));
        if (!levButtons.isEmpty()) out.add(levButtons.get(levButtons.size() - 1));
        return out;
    }
    /** @return the text of the max-order-size hint for a size in raw units, as the panel words it (GUI tests) */
    public static String maxOrderHintText(long raw)
    {
        return InvestmentUi.tr("hint.max_order", InvestmentUi.amount(raw));
    }

    /**
     * The message line above the submit button: word-wrapped onto as many lines as the text needs, so a long reason is
     * never cut off or scrolled. The panel's layout reads {@link #heightFor(int)} to make room.
     */
    public static final class Hint extends GuiElement
    {
        private String text = "";
        private List<String> lines = List.of();
        private int wrappedFor = -1;

        public Hint()
        {
            setEnableBackground(false); // a text, not a box
            setEnableOutline(false);
        }

        /** Sets the message; empty = no lines. */
        public void setText(String text)
        {
            if (text.equals(this.text)) return;
            this.text = text;
            wrappedFor = -1;
        }

        /** @return the message, not wrapped */
        public String getText() { return text; }

        /** @return the lines of the message as drawn at the current width (GUI tests) */
        public List<String> getLines()
        {
            wrap(getWidth());
            return lines;
        }

        private void wrap(int width)
        {
            if (width == wrappedFor) return;
            wrappedFor = width;
            lines = text.isEmpty() ? List.of() : List.of(GuiElement.wrapText(text, Math.max(1, width), this::getTextWidth).split("\n"));
        }

        private int lineHeight() { return getTextHeight() + 1; }

        @Override
        protected void layoutChanged() { wrappedFor = -1; }

        /** @return the height the message needs at {@code width}; 10 when empty (the old single line) */
        public int heightFor(int width)
        {
            wrap(width);
            return Math.max(10, lines.size() * lineHeight());
        }

        @Override
        protected void render()
        {
            wrap(getWidth());
            for (int k = 0; k < lines.size(); k++)
                drawText(lines.get(k), 0, k * lineHeight(), getTextColor(), getTextFontScale());
        }
    }

    private boolean balTwoRows;

    /** Whether the isolated balance row (name, value, Add, Remove) is too long for one row of width {@code w}. */
    private boolean balanceWraps(int w)
    {
        int btnW = Math.max(w / 6, Math.max(addBtn.getTextWidth(addBtn.getText()), removeBtn.getTextWidth(removeBtn.getText())) + 8);
        int keyW = Math.max(w * 2 / 7, balLabel.getTextWidth(balLabel.getText()) + 2 * balLabel.getPadding() + 2);
        return isolated && keyW + balValue.getTextWidth(balValue.getText()) + 2 * balValue.getPadding() + 2 * btnW + 2 * GAP > w;
    }

    // ── layout ───────────────────────────────────────────────────────────────

    @Override
    protected void render() {}

    @Override
    protected void layoutChanged()
    {
        int p = padding, w = getWidth() - 2 * p;
        int y = p;
        itemLabel.setBounds(p, y, w, ROW);
        y += ROW + GAP;
        y = row(y, ROW + 2, longBtn, shortBtn);
        int keyW = w * 2 / 7;
        marginLabel.setBounds(p, y, keyW, ROW);
        rowAt(p + keyW, y, w - keyW, ROW, isoBtn, crossBtn);
        y += ROW + GAP;
        levLabel.setBounds(p, y, keyW, ROW);
        rowAt(p + keyW, y, w - keyW, ROW, levButtons.toArray(new GuiElement[0]));
        y += ROW + GAP;
        int fixedH = fixedHint.heightFor(w);
        fixedHint.setBounds(p, y, w, fixedH);
        y += fixedH + GAP;
        int btnW = Math.max(w / 6, Math.max(addBtn.getTextWidth(addBtn.getText()), removeBtn.getTextWidth(removeBtn.getText())) + 8);
        int balKeyW = Math.max(keyW, balLabel.getTextWidth(balLabel.getText()) + 2 * balLabel.getPadding() + 2);
        balTwoRows = balanceWraps(w);
        balLabel.setBounds(p, y, balKeyW, ROW);
        balValue.setBounds(p + balKeyW, y, isolated && !balTwoRows ? w - balKeyW - 2 * btnW - 2 * GAP : w - balKeyW, ROW);
        if (balTwoRows) // no room for name, value and both buttons: the buttons get their own row
        {
            y += ROW + GAP;
            rowAt(p + keyW, y, w - keyW, ROW, addBtn, removeBtn);
        }
        else
        {
            addBtn.setBounds(balValue.getRight() + GAP, y, btnW, ROW);
            removeBtn.setBounds(addBtn.getRight() + GAP, y, btnW, ROW);
        }
        y += ROW + GAP;
        y = row(y, ROW, marketBtn, limitBtn);
        if (limitMode)
        {
            limitPriceLabel.setBounds(p, y, keyW, ROW);
            limitPriceBox.setBounds(p + keyW, y, w - keyW, ROW);
            y += ROW + GAP;
        }
        amountLabel.setBounds(p, y, keyW, ROW);
        amountBox.setBounds(p + keyW, y, w - keyW, ROW);
        y += ROW + GAP;
        List<GuiElement> quick = new ArrayList<>(quickButtons);
        quick.add(maxBtn);
        y = row(y, ROW, quick.toArray(new GuiElement[0]));
        tpLabel.setBounds(p, y, keyW, ROW);
        // the buttons at the right end of these rows sit exactly at the panel's right edge, like every other row
        int btnX = p + w - btnW;
        int boxW = (w - keyW - btnW - 2 * GAP) / 2;
        tpPriceBox.setBounds(p + keyW, y, boxW, ROW);
        tpAmountBox.setBounds(tpPriceBox.getRight() + GAP, y, btnX - GAP - (tpPriceBox.getRight() + GAP), ROW);
        tpAddBtn.setBounds(btnX, y, btnW, ROW);
        y += ROW + GAP;
        int slW = Math.max(keyW, slCheck.getTextWidth(slCheck.getText()) + ROW + 8); // text + box
        slCheck.setBounds(p, y, slW, ROW);
        slPriceBox.setBounds(p + slW, y, btnX - GAP - (p + slW), ROW);
        slSetBtn.setBounds(btnX, y, btnW, ROW);
        y += ROW + 2 * GAP;
        int keyW2 = w / 2;
        for (int k : SUM_ORDER)
        {
            sumKeys[k].setBounds(p, y, keyW2, ROW - 2);
            sumValues[k].setBounds(p + keyW2, y, w - keyW2, ROW - 2);
            if (sumKeys[k].isEnabled() || k == 5 || k == 6) y += ROW - 2; // rows 5 and 6 keep their place (after-fill rows of an open position)
        }
        footnote.setBounds(p, y, w, 9);
        int submitH = 18;
        submitBtn.setBounds(p, getHeight() - p - submitH, w, submitH);
        int hintH = hint.heightFor(w);
        hint.setBounds(p, submitBtn.getTop() - hintH - GAP, w, hintH);
    }

    /** Places elements side by side over the full width; @return the next row's y */
    private int row(int y, int h, GuiElement... es)
    {
        rowAt(padding, y, getWidth() - 2 * padding, h, es);
        return y + h + GAP;
    }

    private static void rowAt(int x, int y, int w, int h, GuiElement... es)
    {
        if (es.length == 0) return;
        // the remainder of the division is spread over the elements, so the last one ends exactly at x + w
        int n = es.length;
        for (int k = 0; k < n; k++)
        {
            int left = x + (w + GAP) * k / n;
            int right = x + (w + GAP) * (k + 1) / n - GAP;
            es[k].setBounds(left, y, right - left, h);
        }
    }
}
