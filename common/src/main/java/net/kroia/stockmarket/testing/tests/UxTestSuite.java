package net.kroia.stockmarket.testing.tests;

import net.kroia.stockmarket.news.NewsUiFormatting;
import net.kroia.stockmarket.pluginsystem.plugins.NewsPlugin;
import net.kroia.stockmarket.screen.PresetEdits;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * UX round 2.4.0: the plain logic behind the preset editor's unsaved changes (SM-552), the newspaper's empty
 * line (SM-551) and time spans (SM-550). Run with {@code --only stockmarket/sm_ux}.
 */
public class UxTestSuite extends TestSuite {

    private static final String ITEM = "minecraft:diamond";

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.UX_TEXTS;
    }

    @Override
    public void registerTests() {
        addTest("preset_edits_stay_with_their_category", this::test_editsPerCategory);
        addTest("preset_edits_survive_failed_save", this::test_failedSave);
        addTest("preset_edits_made_while_saving_stay", this::test_editWhileSaving);
        addTest("newspaper_empty_line", this::test_emptyLine);
        addTest("shift_wait_uses_two_units", this::test_wait);
    }

    private static MarketPreset preset(float price) {
        return new MarketPreset(ITEM, null, price, 100f);
    }

    private static MarketPresetCategory category(String name) {
        return new MarketPresetCategory(name, new ArrayList<>(List.of(preset(10f))));
    }

    private TestResult test_editsPerCategory() {
        PresetEdits edits = new PresetEdits();
        edits.put("A", preset(10f).getUniqueKey(), preset(20f));
        MarketPresetCategory b = category("B");
        TestResult r = assertEquals("only A is unsaved", Set.of("A"), edits.pending());
        if (!r.passed()) return r;
        r = assertTrue("the same item in B shows its own price", edits.shown("B", b.getPresets().get(0)).getDefaultPrice() == 10f);
        if (!r.passed()) return r;
        edits.send(b);
        r = assertTrue("saving B does not take A's price", b.getPresets().get(0).getDefaultPrice() == 10f);
        if (!r.passed()) return r;
        MarketPresetCategory a = category("A");
        edits.saved(edits.send(a));
        r = assertTrue("A is saved with its price", a.getPresets().get(0).getDefaultPrice() == 20f);
        if (!r.passed()) return r;
        return assertTrue("nothing left to save, got " + edits.pending(), edits.pending().isEmpty());
    }

    private TestResult test_failedSave() {
        PresetEdits edits = new PresetEdits();
        edits.put("A", preset(10f).getUniqueKey(), preset(20f));
        edits.changed("B");
        edits.failed(edits.send(category("A")));
        edits.failed(edits.send(category("B")));
        return assertEquals("both still unsaved", Set.of("A", "B"), edits.pending());
    }

    private TestResult test_editWhileSaving() {
        PresetEdits edits = new PresetEdits();
        String key = preset(10f).getUniqueKey();
        edits.put("A", key, preset(20f));
        PresetEdits.Sent sent = edits.send(category("A"));
        edits.put("A", key, preset(30f));
        edits.saved(sent);
        return assertTrue("the newer edit is kept", edits.shown("A", preset(10f)).getDefaultPrice() == 30f);
    }

    private TestResult test_emptyLine() {
        TestResult r = assertEquals("loading", "loading", NewsUiFormatting.emptyFeedKey(true, false, false, 0));
        if (!r.passed()) return r;
        r = assertEquals("cleared", "no_news", NewsUiFormatting.emptyFeedKey(false, false, true, 5));
        if (!r.passed()) return r;
        return assertEquals("never published", "empty", NewsUiFormatting.emptyFeedKey(false, true, false, 0));
    }

    private TestResult test_wait() {
        TestResult r = assertEquals("days", "1d 2h", NewsPlugin.formatWait(93_600_000L));
        if (!r.passed()) return r;
        r = assertEquals("hours", "3h 20m", NewsPlugin.formatWait(12_000_000L));
        if (!r.passed()) return r;
        return assertEquals("minutes", "2m", NewsPlugin.formatWait(100_000L));
    }
}
