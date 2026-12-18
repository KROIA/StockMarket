package net.kroia.stockmarket.screen.index;

import net.kroia.stockmarket.investment.IndexDefinition;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;

import java.util.List;

/** SM-465: text for the common trading hours of the legs of an index (I10, I22). */
final class IndexHours {
    private IndexHours() {}

    /** @return true when at least one minute of the day lies in every window (no windows = always open) */
    static boolean hasCommon(List<int[]> windows) { return windows.isEmpty() || IndexDefinition.haveCommonHours(windows); }

    /**
     * @param windows the legs' trading windows {@code {open, close}} in minutes of the day
     * @return "always", "none", or the first common window as "08:00 - 22:00"
     */
    static String describe(List<int[]> windows) {
        boolean[] in = new boolean[1440];
        int count = 0;
        for (int m = 0; m < 1440; m++) {
            boolean all = true;
            for (int[] w : windows) if (!IndexDefinition.inWindow(w[0], w[1], m)) { all = false; break; }
            in[m] = all;
            if (all) count++;
        }
        if (count == 1440) return IndexClient.tr("hours.always");
        if (count == 0) return IndexClient.tr("hours.none");
        int start = 0;
        while (!(in[start] && !in[(start + 1439) % 1440])) start++;
        int end = start;
        while (in[end % 1440]) end++;
        return MarketSettings.formatMinute(start) + " - " + MarketSettings.formatMinute(end % 1440);
    }
}
