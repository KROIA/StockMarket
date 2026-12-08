package net.kroia.stockmarket.screen.investment;

import net.kroia.banksystem.util.MoneyFormat;
import net.kroia.modutilities.gui.elements.Button;
import net.kroia.modutilities.gui.elements.Label;
import net.kroia.modutilities.gui.elements.base.GuiElement;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.stockmarket.marketmanager.MarketManager;
import net.kroia.stockmarket.util.StockMarketGuiElement;
import net.minecraft.client.Minecraft;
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
    static final int TEXT_DIM = 0xFFAAAAAA;
    static final int TEXT_WARN = 0xFFFF7060;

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
        return Component.translatable("message.stockmarket.investment.result." + result.name().toLowerCase(Locale.ROOT)).getString();
    }

    /** Shows the reason of a refused request in the action bar; nothing for SUCCESS. Any thread. */
    static void showResult(InvestmentManager.Result result)
    {
        if (result == null || result == InvestmentManager.Result.SUCCESS) return;
        Minecraft.getInstance().execute(() -> {
            if (Minecraft.getInstance().player != null)
                net.kroia.modutilities.PlayerCompat.sendMessage(Minecraft.getInstance().player,
                        Component.literal(resultText(result)), true);
        });
    }
}
