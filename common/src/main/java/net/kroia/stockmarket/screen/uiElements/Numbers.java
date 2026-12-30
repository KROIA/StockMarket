package net.kroia.stockmarket.screen.uiElements;

import net.kroia.banksystem.util.MoneyFormat;

import java.util.Locale;

/** SM-550: the number forms shown in lists and labels (money: two decimals, amounts: no forced decimals; apostrophe groups). */
public final class Numbers {

    private Numbers() {}

    /**
     * @param raw money or price in raw units
     * @return e.g. {@code 12'450.00}
     */
    public static String money(long raw) {
        return MoneyFormat.format(raw);
    }

    /**
     * @param real money or price as a real number
     * @return e.g. {@code 12'450.00}
     */
    public static String money(double real) {
        return MoneyFormat.format(Math.round(real * MoneyFormat.SCALE));
    }

    /**
     * @param raw an item volume in raw units
     * @return whole items with apostrophes, decimals only when there are any ({@code 3'200}, {@code 12.5})
     */
    public static String amount(long raw) {
        long scale = MoneyFormat.SCALE;
        long abs = Math.abs(raw);
        String whole = MoneyFormat.format((abs / scale) * scale);
        whole = whole.substring(0, whole.length() - 3); // drop ".00": the grouping of MoneyFormat is reused
        long frac = abs % scale;
        String out = frac == 0 ? whole : whole + String.format(Locale.ROOT, ".%02d", frac).replaceAll("0+$", "");
        return (raw < 0 ? "-" : "") + out;
    }

    /**
     * @param real an item amount as a real number
     * @return like {@link #amount(long)}
     */
    public static String amount(double real) {
        return amount(Math.round(real * MoneyFormat.SCALE));
    }
}
