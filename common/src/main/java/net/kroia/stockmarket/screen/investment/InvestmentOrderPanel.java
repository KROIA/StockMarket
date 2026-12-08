package net.kroia.stockmarket.screen.investment;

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
    private static final int[] QUICK = {1, 10, 64, 320};

    private final InvestmentTradeView view;

    private final Label itemLabel = InvestmentUi.label("");
    private final Button longBtn, shortBtn;
    private final Label marginLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("margin")), "mode");
    private final Button isoBtn, crossBtn;
    private final Label levLabel = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr("leverage")), "lev");
    private final List<Button> levButtons = new ArrayList<>();
    private List<Integer> levValues = List.of();
    private final Label fixedHint = InvestmentUi.label(InvestmentUi.tr("hint.fixed"));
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
    private final Label[] sumKeys = new Label[7];
    private final Label[] sumValues = new Label[7];
    private final Label footnote = InvestmentUi.label(InvestmentUi.tr("cross_footnote"));
    private final Label hint = InvestmentUi.label("");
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
        for (int q : QUICK)
            quickButtons.add(InvestmentUi.button("+" + q, () -> { amountBox.setText(amountBox.getDouble() + q); changed(); }));
        maxBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("max"), this::fillMax), "max");
        tpAmountBox.setTextFontScale(InvestmentUi.FONT);
        tpAmountBox.setMatchRegex(TextBox.createRegex_onlyNumerical(true, false, 12, 2));
        InvestmentUi.tip(tpPriceBox, "tp_price");
        InvestmentUi.tip(tpAmountBox, "tp_amount");
        tpAddBtn = InvestmentUi.tip(InvestmentUi.button("+", this::addTakeProfit), "add_tp");
        slCheck.setTextFontScale(InvestmentUi.FONT);
        slSetBtn = InvestmentUi.tip(InvestmentUi.button(InvestmentUi.tr("set"), this::setStopLoss), "sl_set");
        String[] keys = {"order_value", "required_margin", "largest_order", "liquidation_at", "margin_call_at", "new_entry", "liquidation_after"};
        String[] tips = {"order_value", "required", "largest", "liq_at", "mc_at", "new_entry", "liq_after"};
        for (int k = 0; k < keys.length; k++)
        {
            sumKeys[k] = InvestmentUi.tip(InvestmentUi.label(InvestmentUi.tr(keys[k])), tips[k]);
            sumValues[k] = InvestmentUi.value();
        }
        footnote.setTextFontScale(0.6f);
        footnote.setTextColor(InvestmentUi.TEXT_DIM);
        fixedHint.setTextFontScale(0.6f);
        fixedHint.setTextColor(InvestmentUi.TEXT_DIM);
        hint.setTextFontScale(0.65f);
        hint.setTextColor(InvestmentUi.TEXT_WARN);
        InvestmentUi.tip(balLabel, () -> isolated ? "iso" : "main");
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
        refresh();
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

    private static long priceOf(TextBox box)
    {
        long raw = MoneyFormat.parseToRaw(box.getText());
        return Math.max(0, raw);
    }

    private long orderPrice()
    {
        return limitMode ? priceOf(limitPriceBox) : view.price();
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

    private long maxVolume()
    {
        if (isReducing()) return Math.abs(size());
        long price = orderPrice();
        if (price <= 0) return 0;
        return InvestmentMath.mulDiv(InvestmentMath.maxOpenValue(available(), leverage), InvestmentTradeView.scale(), price);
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
            if (!reducing) view.attachAfterFill(tp, tpAmount, sl);
            changed();
        }));
    }

    private void addTakeProfit()
    {
        long size = size();
        long price = priceOf(tpPriceBox);
        if (size == 0 || price <= 0) return;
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
        if (s != null && !s.leverages().equals(levValues)) rebuildLeverages(s.leverages());
        if (!levValues.isEmpty() && !levValues.contains(leverage)) leverage = levValues.get(0);

        // close-only: only the reducing side
        if (closeOnly && size != 0) buy = size < 0;

        itemLabel.setText(id == null ? "" : id.getStack().getHoverName().getString() + "  " + InvestmentUi.money(view.price()));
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

        if (isolated)
        {
            balLabel.setText(InvestmentUi.tr("isolated_balance"));
            balValue.setText(InvestmentUi.money(i != null && i.isolated() ? i.isolatedBalance() : 0));
        }
        else
        {
            balLabel.setText(InvestmentUi.tr("main_balance"));
            balValue.setText(s == null ? "--" : InvestmentUi.tr("value_free", InvestmentUi.money(s.mainBalance()),
                    InvestmentUi.money(s.crossAvailable())));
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
        long required = reducing ? 0 : InvestmentMath.requiredMargin(value, leverage);
        long available = available();
        long entry = i == null ? 0 : i.entryValue();
        InvestmentMath.Fill after = InvestmentMath.applyFill(size, entry, signed, value);
        long isoBal = i != null && i.isolated() ? i.isolatedBalance() : 0;
        double liqF = s == null ? 0 : s.liquidationFraction(), mcF = s == null ? 0 : s.marginCallFraction();
        long liqAfter = view.thresholdPrice(after.size(), after.entryValue(), isolated, isoBal, liqF);
        long mcAfter = view.thresholdPrice(after.size(), after.entryValue(), isolated, isoBal, mcF);
        preview = volume > 0 && s != null && after.size() != 0 ? new Preview(liqAfter, mcAfter) : null;

        sumValues[0].setText("≈ " + InvestmentUi.money(value));
        sumValues[1].setText(InvestmentUi.money(required));
        sumValues[2].setText(InvestmentUi.amount(maxVolume()));
        if (size != 0 && i != null)
        {
            sumValues[3].setText(distance(i.liquidationPrice(), view.price(), !i.isolated()));
            sumValues[4].setText(distance(view.thresholdPrice(size, entry, i.isolated(), isoBal, mcF), view.price(), !i.isolated()));
            sumValues[5].setText(after.size() == 0 ? "--" : InvestmentUi.money(InvestmentMath.mulDiv(after.entryValue(), scale, Math.abs(after.size()))));
            sumValues[6].setText(after.size() == 0 ? "--" : distance(liqAfter, view.price(), !isolated));
        }
        else
        {
            sumValues[3].setText(volume > 0 ? distance(liqAfter, price, !isolated) : "--");
            sumValues[4].setText(volume > 0 ? distance(mcAfter, price, !isolated) : "--");
        }
        boolean showAfter = size != 0;
        for (int k = 5; k < 7; k++)
        {
            sumKeys[k].setEnabled(showAfter);
            sumValues[k].setEnabled(showAfter);
        }
        footnote.setEnabled(!isolated);

        // hint and submit
        String hintText = "";
        boolean cannotCover = isolated && !reducing && volume > 0 && required > available;
        highlightAdd = cannotCover;
        addBtn.setBackgroundColor(cannotCover ? InvestmentUi.HIGHLIGHT : InvestmentUi.UNSELECTED);
        if (s != null && !s.enabled()) hintText = "";
        else if (i != null && i.liquidating()) hintText = InvestmentUi.tr("hint.liquidating");
        else if (i != null && i.orderPending()) hintText = InvestmentUi.tr("hint.order_pending");
        else if (closeOnly && size == 0) hintText = InvestmentUi.tr("hint.close_only_flat");
        else if (closeOnly) hintText = InvestmentUi.tr("hint.close_only_max", InvestmentUi.amount(Math.abs(size)));
        else if (cannotCover) hintText = InvestmentUi.tr("hint.move_first", InvestmentUi.money(required - available));
        hint.setText(hintText);

        boolean canSend = !locked && volume > 0 && price > 0 && !cannotCover
                && !(closeOnly && !reducing)
                && !(i != null && (i.orderPending() || i.liquidating()));
        submitBtn.setInteractive(canSend);
        String name = id == null ? "" : id.getStack().getHoverName().getString();
        String key = size == 0 ? (buy ? "submit.open_long" : "submit.open_short")
                : size > 0 ? (buy ? "submit.add_long" : "submit.reduce_long")
                : (buy ? "submit.reduce_short" : "submit.add_short");
        submitBtn.setText(InvestmentUi.tr(key, InvestmentUi.amount(volume), name));
        submitBtn.setBackgroundColor(buy ? 0xFF2e7d4f : 0xFF9c3b37);
    }

    /** "≈ price (−x %)" with a star for a cross position; "--" for none. */
    private static String distance(long target, long price, boolean cross)
    {
        if (target <= 0) return "--";
        String pct = price > 0 ? " (" + InvestmentUi.percent((double) (target - price) / price) + ")" : "";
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
    public Label getHint() { return hint; }

    // ── layout ───────────────────────────────────────────────────────────────

    @Override
    protected void render() {}

    @Override
    protected void layoutChanged()
    {
        int p = 3, w = getWidth() - 2 * p;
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
        fixedHint.setBounds(p, y, w, 9);
        y += 9 + GAP;
        balLabel.setBounds(p, y, keyW, ROW);
        int btnW = w / 6;
        balValue.setBounds(p + keyW, y, w - keyW - 2 * btnW - 2 * GAP, ROW);
        addBtn.setBounds(balValue.getRight() + GAP, y, btnW, ROW);
        removeBtn.setBounds(addBtn.getRight() + GAP, y, btnW, ROW);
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
        int boxW = (w - keyW - btnW - 2 * GAP) / 2;
        tpPriceBox.setBounds(p + keyW, y, boxW, ROW);
        tpAmountBox.setBounds(tpPriceBox.getRight() + GAP, y, boxW, ROW);
        tpAddBtn.setBounds(tpAmountBox.getRight() + GAP, y, btnW, ROW);
        y += ROW + GAP;
        slCheck.setBounds(p, y, keyW, ROW);
        slPriceBox.setBounds(p + keyW, y, boxW, ROW);
        slSetBtn.setBounds(slPriceBox.getRight() + GAP, y, btnW, ROW);
        y += ROW + 2 * GAP;
        int keyW2 = w / 2;
        for (int k = 0; k < sumKeys.length; k++)
        {
            sumKeys[k].setBounds(p, y, keyW2, ROW - 2);
            sumValues[k].setBounds(p + keyW2, y, w - keyW2, ROW - 2);
            y += ROW - 2;
        }
        footnote.setBounds(p, y, w, 9);
        int submitH = 18;
        submitBtn.setBounds(p, getHeight() - p - submitH, w, submitH);
        hint.setBounds(p, submitBtn.getTop() - 10 - GAP, w, 10);
    }

    /** Places elements side by side over the full width; @return the next row's y */
    private int row(int y, int h, GuiElement... es)
    {
        rowAt(3, y, getWidth() - 6, h, es);
        return y + h + GAP;
    }

    private static void rowAt(int x, int y, int w, int h, GuiElement... es)
    {
        if (es.length == 0) return;
        int ew = (w - GAP * (es.length - 1)) / es.length;
        for (GuiElement e : es)
        {
            e.setBounds(x, y, ew, h);
            x += ew + GAP;
        }
    }
}
