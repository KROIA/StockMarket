package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * SM-440: small helpers shared by the investment screens: translated texts, number formats (thousands separated by
 * an apostrophe, as the design asks), tooltips and the messages for refused requests.
 */
final class InvestmentUi
{
    private InvestmentUi() {}

    /** Lang key prefix of the investment screens. */
    static final String KEY = "gui.stockmarket.investment.";

    /** Font scale of the small texts of the panels. */
    static final float FONT = 0.75f;
    /** Background of a selected toggle button (Long, Isolated, 5x, Market ...). */
    static final int SELECTED = 0xFF4a6fa5;
    /** Background of an unselected toggle button. */
    static final int UNSELECTED = Button.DEFAULT_BACKGROUND_COLOR;
    /** Highlight of a button the player should press next (variant d: Add). */
    static final int HIGHLIGHT = 0xFFe8901c;
    /** Secondary text (hints, notes): light, because the GUI background is gray and mid-gray text is hard to read on it. */
    static final int TEXT_DIM = 0xFFEDEDED;
    static final int TEXT_WARN = 0xFFFF7060;
    /** SM-441: positive profit. */
    static final int TEXT_GOOD = 0xFF7CFF9C;
    /** SM-441: unread events (orange rows of the design). */
    static final int TEXT_UNREAD = 0xFFFFA040;
    /** SM-441: colour of the Total line, BankSystem's total-wealth gold (255, 215, 0). */
    static final int TOTAL_COLOR = 0xFFFFD700;

    /** @return the translated text of {@code gui.stockmarket.investment.<key>} */
    static String tr(String key, Object... args)
    {
        return Component.translatable(KEY + key, args).getString();
    }

    /** Raw money or price as text, e.g. {@code 3'200'000.00}. */
    static String money(long raw)
    {
        return MoneyFormat.format(raw);
    }

    /** Raw money with a plus sign when positive. */
    static String signedMoney(long raw)
    {
        return (raw > 0 ? "+" : "") + MoneyFormat.format(raw);
    }

    /** A fraction as a signed percentage ({@code -0.034} → {@code -3.4 %}); empty for NaN / infinite. */
    static String percent(double fraction)
    {
        return Double.isFinite(fraction) ? String.format(Locale.ROOT, "%+.1f %%", fraction * 100) : "";
    }

    /** Profit with its percentage of {@code base}: {@code +120.00 (+3.4 %)}; no percentage when base ≤ 0. */
    static String profit(long raw, long base)
    {
        String s = signedMoney(raw);
        return base > 0 ? s + " (" + percent((double) raw / base) + ")" : s;
    }

    /**
     * A raw item volume as text: whole items with apostrophes, decimals only when there are any ({@code 3'200},
     * {@code 12.5}).
     */
    static String amount(long raw)
    {
        long scale = MoneyFormat.SCALE;
        long abs = Math.abs(raw);
        String whole = MoneyFormat.format((abs / scale) * scale);
        whole = whole.substring(0, whole.length() - 3); // drop ".00": the grouping of MoneyFormat is reused
        long frac = abs % scale;
        String out = frac == 0 ? whole : whole + String.format(Locale.ROOT, ".%02d", frac).replaceAll("0+$", "");
        return (raw < 0 ? "-" : "") + out;
    }

    /** SM-441: translated cause of a fill or how a position ended ({@code cause.<name>}). */
    static String cause(net.kroia.stockmarket.investment.InvestmentHistory.Cause cause)
    {
        return tr("cause." + cause.name().toLowerCase(Locale.ROOT));
    }

    private static final java.time.format.DateTimeFormatter TIME =
            java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm");

    /** SM-441: a point in time as {@code 12-07 09:02} (local time). */
    static String time(long epochMs)
    {
        return TIME.format(java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()));
    }

    /** SM-441: a duration as {@code 0 h 52 min} or {@code 1 d 3 h}. */
    static String duration(long ms)
    {
        long min = Math.max(0, ms) / 60_000, h = min / 60, d = h / 24;
        return d > 0 ? d + " d " + h % 24 + " h" : h + " h " + String.format(Locale.ROOT, "%02d", min % 60) + " min";
    }

    /** Raw price → real price for the chart. */
    static double real(long rawPrice)
    {
        return MarketManager.convertToRealAmountStatic(rawPrice);
    }

    /** Real price from the chart → raw price. */
    static long raw(double realPrice)
    {
        return MarketManager.convertToRawAmountStatic(realPrice);
    }

    /**
     * Gives an element a plain-language tooltip from {@code gui.stockmarket.investment.tip.<key>}, word-wrapped.
     *
     * @param e   the element
     * @param key the tooltip key below {@code tip.}
     */
    static <T extends GuiElement> T tip(T e, String key)
    {
        return tip(e, () -> key);
    }

    /** Like {@link #tip(GuiElement, String)} with a key that changes (e.g. "Long" vs "Long (add)"). */
    static <T extends GuiElement> T tip(T e, java.util.function.Supplier<String> key)
    {
        GuiElement.HoverTooltipData data = new GuiElement.HoverTooltipData();
        data.textSupplier = () -> tr("tip." + key.get());
        data.fontScale = StockMarketGuiElement.hoverToolTipFontSize;
        data.maxWidthFraction = 0.3f;
        data.autoSide = true;
        e.setHoverTooltipData(data);
        return e;
    }

    /** A small left-aligned label. */
    static Label label(String text)
    {
        Label l = new Label(text);
        l.setTextFontScale(FONT);
        return l;
    }

    /** A small right-aligned value label. */
    static Label value()
    {
        Label l = label("");
        l.setAlignment(GuiElement.Alignment.RIGHT);
        return l;
    }

    /** A small button. */
    static Button button(String text, Runnable onClick)
    {
        Button b = new Button(text, onClick);
        b.setTextFontScale(FONT);
        return b;
    }

    /** Selected / unselected look of a toggle button. */
    static void select(Button b, boolean selected)
    {
        b.setBackgroundColor(selected ? SELECTED : UNSELECTED);
    }

    /** Translated text of a refused request ({@code message.stockmarket.investment.result.<name>}). */
    static String resultText(InvestmentManager.Result result)
    {
        return resultText(result.name().toLowerCase(Locale.ROOT));
    }

    static String resultText(String key)
    {
        return Component.translatable("message.stockmarket.investment.result." + key).getString();
    }

    private static final long MESSAGE_MS = 6000;
    private static String message = "";
    private static long messageUntil;

    /**
     * SM-497: remembers the reason of a refused request; the {@link InvestmentTab} shows it in its status line (the
     * action bar would be hidden behind the open screen). Nothing for SUCCESS. Any thread.
     */
    static void showResult(InvestmentManager.Result result)
    {
        if (result == null || result == InvestmentManager.Result.SUCCESS) return;
        showMessage(resultText(result));
    }

    /** SM-538: the stop loss entered with an order was refused after the fill. */
    static String noStopLossText(String reason)
    {
        return Component.translatable("message.stockmarket.investment.result.no_stop_loss", reason).getString();
    }

    static void showMessage(String text)
    {
        message = text;
        messageUntil = System.currentTimeMillis() + MESSAGE_MS;
    }

    /** @return the refusal message to show now, or "" once it expired */
    static String activeMessage()
    {
        return System.currentTimeMillis() < messageUntil ? message : "";
    }
}
