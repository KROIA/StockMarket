package net.kroia.stockmarket.testing.tests;

import net.kroia.stockmarket.investment.RemovedItemReport;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

import java.util.List;
import java.util.Map;

/** SM-464: the startup report of investments affected by removed items, built from a synthetic saved file. */
public class RemovedItemReportTestSuite extends TestSuite {

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INDEX; }

    @Override
    public boolean needsGame() { return false; }

    @Override
    public void registerTests() {
        addTest("report_lists_positions_and_indices", this::reportListsPositionsAndIndices);
        addTest("nothing_affected_gives_no_report", this::nothingAffected);
        addTest("parse_removed_lines", this::parseRemoved);
    }

    private static CompoundTag item(int id, long size, long entry) {
        CompoundTag t = new CompoundTag();
        t.putShort("ItemID", (short) id);
        t.putLong("size", size);
        t.putLong("entryValue", entry);
        return t;
    }

    private static CompoundTag leg(int id, int quantity) {
        CompoundTag t = new CompoundTag();
        t.putShort("ItemID", (short) id);
        t.putInt("quantity", quantity);
        return t;
    }

    /** Account 7: long 1000 and short 500 of item 5, index 3 (legs 5 and 6) with 10 units. Index 4 (legs 8, 9) is unaffected. */
    private static CompoundTag savedFile() {
        CompoundTag account = new CompoundTag();
        account.putInt("accountNr", 7);
        ListTag items = new ListTag();
        items.add(item(5, 1000, 1000)); // price 110 -> value 1100 -> +100
        items.add(item(8, 100, 100));
        account.put("items", items);
        CompoundTag pos = new CompoundTag();
        pos.putInt("indexId", 3);
        pos.putLong("units", 10);
        pos.putLongArray("legSize", new long[]{1000, 2000});
        pos.putLongArray("legEntry", new long[]{1000, 2000}); // 5: 1100 (+100), 6 at 90: 1800 (-200)
        ListTag idx = new ListTag();
        idx.add(pos);
        account.put("indices", idx);
        ListTag accounts = new ListTag();
        accounts.add(account);

        ListTag defs = new ListTag();
        defs.add(def(3, "Alpha", 5, 6));
        defs.add(def(4, "Beta", 8, 9));
        CompoundTag file = new CompoundTag();
        file.put("accounts", accounts);
        file.put("indexDefs", defs);
        return file;
    }

    private static CompoundTag def(int id, String name, int a, int b) {
        CompoundTag d = new CompoundTag();
        d.putInt("id", id);
        d.putString("name", name);
        d.putString("icon", "");
        d.putIntArray("leverages", new int[]{1});
        ListTag legs = new ListTag();
        legs.add(leg(a, 1));
        legs.add(leg(b, 2));
        d.put("legs", legs);
        return d;
    }

    private TestResult reportListsPositionsAndIndices() {
        Map<Short, Long> prices = Map.of((short) 5, 110L, (short) 6, 90L);
        String text = RemovedItemReport.build(savedFile(), prices, Map.of((short) 5, "#5 mod:ore (mod)"), 100);
        if (text == null) return fail("no report");
        if (!text.contains("account 7")) return fail("account missing: " + text);
        if (!text.contains("#5 mod:ore (mod): long " + f(1000) + ", last price " + f(110) + ", closing result +" + net.kroia.banksystem.api.MoneyFormat.formatMoney(100))) return fail("direct line: " + text);
        if (!text.contains("index \"Alpha\": " + f(10) + " unit(s), closing result " + net.kroia.banksystem.api.MoneyFormat.formatMoney(-100))) return fail("index line: " + text);
        if (!text.contains("retired: \"Alpha\"")) return fail("retired list: " + text);
        if (text.contains("Beta") || text.contains("#8")) return fail("unaffected entry listed: " + text);
        return pass("report ok");
    }

    /** SM-505: raw units formatted like the screens (the report no longer prints raw fixed-point numbers). */
    private static String f(long raw) { return net.kroia.banksystem.api.MoneyFormat.formatMoney(raw, "%s"); }

    private TestResult nothingAffected() {
        String text = RemovedItemReport.build(savedFile(), Map.of(), Map.of((short) 99, "#99 x:y (x)"), 100);
        return text == null ? pass("null") : fail("expected null, got: " + text);
    }

    private TestResult parseRemoved() {
        Map<Short, String> m = RemovedItemReport.parseRemoved(List.of("#12 create:brass_ingot (create)", "junk", "#x y"));
        return m.size() == 1 && m.containsKey((short) 12) ? pass("parsed") : fail("got " + m);
    }
}
