package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.StartupRefusalContributor;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.util.ItemIDMissingModsException;
import net.kroia.modutilities.NbtCompat;
import net.kroia.stockmarket.investment.RemovedItemReport;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * SM-469: the StockMarket report appears in a real BankSystem refusal. A saved ItemID of a missing mod is injected like
 * BankSystem's own {@code ItemIDMissingModTests}; the SM files are a synthetic investment file in a temp folder
 * ({@link RemovedItemReport#worldOverride}), so the live world's files are never touched. The flag-set path (positions
 * closed, index retired on ITEM_IDS_REMOVED) is covered by the Investment and Index suites through the market removal.
 */
public class RemovedItemRefusalTestSuite extends TestSuite {

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.INDEX; }

    @Override
    public void registerTests() {
        addTest("refusal_contains_sm_report", () -> {
            try { return refusalContainsReport(); }
            catch (java.io.IOException e) { return fail("io: " + e); }
        });
    }

    private TestResult refusalContainsReport() throws java.io.IOException {
        Map<ItemID, ItemStack> savedItems = new HashMap<>(ItemIDManager.getItemIDMap());
        Map<ItemID, ItemID> savedAlias = new HashMap<>(ItemIDManager.getItemIDAliasMap());
        int counter = ItemIDManager.getNextShortCounter_forTesting();
        java.util.Set<ItemID> savedPersisted = ItemIDManager.getPersistedShorts_forTesting();
        boolean latchWasArmed = ItemIDManager.isRegistrationLatchArmed_forTesting();
        int max = counter;
        for (ItemID id : savedItems.keySet()) max = Math.max(max, id.getShort());
        int base = max + 700, missing = base + 1;
        if (base + 3 >= Short.MAX_VALUE) return fail("No free short range available");

        Path dir = Files.createTempDirectory("sm469");
        try (ItemIDManager.FixtureWindow window = ItemIDManager.fixtureWindow_forTesting()) {
            Path investments = dir.resolve("data/StockMarket/Investments");
            Files.createDirectories(investments);
            NbtIo.writeCompressed(savedFile(missing), investments.resolve("accounts.nbt"));
            RemovedItemReport.worldOverride = dir;

            Map<ItemID, ItemStack> fixture = new ConcurrentHashMap<>();
            fixture.put(new ItemID((short) base), new ItemStack(Items.PAPER));
            ItemIDManager.replaceState_forTesting(fixture, Collections.emptyMap(), base + 3);
            CompoundTag file = new CompoundTag();
            if (!new ItemIDManager().save(file)) return fail("Could not serialize the fixture");
            ListTag list = NbtCompat.getList(file, "itemIDs", Tag.TAG_COMPOUND);
            CompoundTag stack = new CompoundTag();
            stack.putString("id", "sm469_missing:gone");
            stack.putInt("count", 1);
            CompoundTag idTag = new CompoundTag();
            new ItemID((short) missing).save(idTag);
            CompoundTag pair = new CompoundTag();
            pair.put("itemID", idTag);
            pair.put("itemStack", stack);
            list.add(pair);
            file.put("itemIDs", list);

            ItemIDManager.clear();
            ItemIDMissingModsException refused = null;
            try {
                new ItemIDManager().load(file);
            } catch (ItemIDMissingModsException e) {
                refused = e;
            }
            if (refused == null) return fail("load was not refused");
            String msg = refused.getMessage();
            if (!msg.contains("StockMarket: investments affected by the removed items"))
                return fail("SM report missing in the refusal: " + msg);
            if (!msg.contains("account 7") || !msg.contains("#" + missing + " sm469_missing:gone"))
                return fail("report lacks the account or item: " + msg);
            if (!msg.contains("index \"Alpha\"") || !msg.contains("retired: \"Alpha\""))
                return fail("report lacks the index: " + msg);
            if (StartupRefusalContributor.worldDir() == null)
                return fail("BankSystem did not hand over the world folder");
            return pass("refusal contains the StockMarket report");
        } finally {
            RemovedItemReport.worldOverride = null;
            ItemIDManager.replaceState_forTesting(new ConcurrentHashMap<>(savedItems), new ConcurrentHashMap<>(savedAlias), counter);
            ItemIDManager.restorePersistedShorts_forTesting(savedPersisted);
            // clear() armed the registration latch and the refused load never released it
            if (!latchWasArmed) ItemIDManager.markRegistryReady();
            if (!latchWasArmed && ItemIDManager.isRegistrationLatchArmed_forTesting())
                throw new IllegalStateException("registration latch still armed after restore");
            try (var walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    /** Account 7: direct long position on the item and an index position with it as a leg. */
    private static CompoundTag savedFile(int item) {
        CompoundTag direct = new CompoundTag();
        direct.putShort("ItemID", (short) item);
        direct.putLong("size", 1000);
        direct.putLong("entryValue", 1000);
        CompoundTag account = new CompoundTag();
        account.putInt("accountNr", 7);
        ListTag items = new ListTag();
        items.add(direct);
        account.put("items", items);
        CompoundTag pos = new CompoundTag();
        pos.putInt("indexId", 3);
        pos.putLong("units", 10);
        pos.putLongArray("legSize", new long[]{1000});
        pos.putLongArray("legEntry", new long[]{1000});
        ListTag idx = new ListTag();
        idx.add(pos);
        account.put("indices", idx);
        ListTag accounts = new ListTag();
        accounts.add(account);
        CompoundTag leg = new CompoundTag();
        leg.putShort("ItemID", (short) item);
        leg.putInt("quantity", 1);
        ListTag legs = new ListTag();
        legs.add(leg);
        CompoundTag def = new CompoundTag();
        def.putInt("id", 3);
        def.putString("name", "Alpha");
        def.putString("icon", "");
        def.putIntArray("leverages", new int[]{1});
        def.put("legs", legs);
        ListTag defs = new ListTag();
        defs.add(def);
        CompoundTag file = new CompoundTag();
        file.put("accounts", accounts);
        file.put("indexDefs", defs);
        return file;
    }
}
