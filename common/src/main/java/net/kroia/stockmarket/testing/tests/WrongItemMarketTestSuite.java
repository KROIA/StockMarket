package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.api.bank.BankStatus;
import net.kroia.banksystem.api.bank.IServerBank;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.banking.User;
import net.kroia.stockmarket.integration.computercraft.DisplayViewLogic;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceLogic;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.banksystem.util.ItemStackNbt;
import net.kroia.banksystem.util.VolatileItemComponents;
import net.kroia.modutilities.NbtCompat;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.networking.request.MarketsRequest;
import net.kroia.stockmarket.stockmarket.market.MarketSettings;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.market.core.order.Order;
import net.kroia.stockmarket.stockmarket.market.preset.DefaultPresets;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SM-256: a market never shows or trades another item than the one it was created for. A restart is simulated by
 * save, change of the saved data, load into a fresh {@link ServerMarket} (not registered in the live manager).
 */
public class WrongItemMarketTestSuite extends TestSuite {

    private static StockMarketModBackend.ServerInstances backend;

    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        WrongItemMarketTestSuite.backend = backend;
    }

    /** A number no item of a test world has. */
    private static final short UNUSED_SHORT = 31999;

    private final TestFixture fixture = new TestFixture("WrongItemMarket");
    private ItemID itemID;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.SERVER_MARKET;
    }

    @Override
    public void registerTests() {
        addTest("wrongItem_otherItem_closedOrdersAndOriginalKept", this::test_otherItem);
        addTest("wrongItem_noItem_keptAndClosed", this::test_noItem);
        addTest("wrongItem_itemBack_reopens", this::test_itemBack);
        addTest("wrongItem_accept_refundsAndOpens", this::test_accept);
        addTest("wrongItem_oldSave_opensAndStoresItem", this::test_oldSave);
        addTest("wrongItem_noFalseAlarm", this::test_noFalseAlarm);
        addTest("refusedItemNumber_getsNoMarket", this::test_refusedItemNumber);
        addTest("wrongItem_listedForAdminsOnly", this::test_listed);
        addTest("wrongItem_joinNoticeForAdminsOnly", this::test_joinNotice);
        addTest("wrongItem_realSaveFiles_orderAndLockSurviveRestarts", this::test_realFiles);
        addTest("wrongItem_scriptsAndHistory_nameTheOriginalItem", this::test_names);
    }

    @Override
    public void setup() {
        fixture.setBackend(backend);
        itemID = fixture.scratchItemID("main");
    }

    @Override
    public void teardown() {
        fixture.cleanup();
    }

    private static RegistryAccess access() {
        return UtilitiesPlatform.getRegistryAccessServerSide();
    }

    private static CompoundTag itemTag(ItemStack stack) {
        return (CompoundTag) ItemStackNbt.save(stack, access(), new CompoundTag());
    }

    private static CompoundTag save(ServerMarket market) {
        CompoundTag tag = new CompoundTag();
        market.save(tag);
        return tag;
    }

    private static ServerMarket load(ItemID id, CompoundTag tag) {
        ServerMarket market = new ServerMarket(id);
        market.load(tag);
        return market;
    }

    /** Save of a healthy market whose stored item then says "stick": its number now means another item. */
    private CompoundTag changedSave(ServerMarket source) {
        CompoundTag tag = save(source);
        tag.put("item", itemTag(new ItemStack(Items.STICK)));
        return tag;
    }

    private static String savedId(CompoundTag tag) {
        return NbtCompat.getString(NbtCompat.getCompound(tag, "item"), "id");
    }

    private TestResult test_otherItem() {
        ServerMarket source = new ServerMarket(itemID);
        source.getOrderbook().putOrder(new Order(itemID, Order.Type.LIMIT, -5, 100, 0, UUID.randomUUID(), 1));
        ServerMarket market = load(itemID, changedSave(source));

        TestResult r = assertTrue("closed with the reason", market.hasWrongItem() && market.isUnderMaintenance()
                && ServerMarket.WRONG_ITEM_REASON.equals(market.getMaintenanceReason()));
        if (!r.passed()) return r;
        r = assertFalse("takes no order", market.putOrder(new Order(itemID, Order.Type.MARKET, 5, 100, 0, UUID.randomUUID(), 1)));
        if (!r.passed()) return r;
        market.update();
        r = assertEquals("order rests", 1, market.getLimitOrders().size());
        if (!r.passed()) return r;

        CompoundTag second = save(market);
        r = assertEquals("original item kept", "minecraft:stick", savedId(second));
        if (!r.passed()) return r;
        ServerMarket again = load(itemID, second);
        r = assertTrue("still closed with its order", again.hasWrongItem() && again.getLimitOrders().size() == 1);
        if (!r.passed()) return r;
        return pass("another item closes the market and keeps orders and original item");
    }

    private TestResult test_noItem() {
        ItemID unused = new ItemID(UNUSED_SHORT);
        if (!unused.getStackTemplate().isEmpty()) return fail("test number is in use");
        CompoundTag tag = save(new ServerMarket(itemID));

        // through the manager: the market must not be skipped
        ServerMarketManager smm = backend.MARKET_MANAGER.getServerMarketManager();
        Map<String, ListTag> data = new HashMap<>();
        smm.save(data);
        CompoundTag entry = tag.copy();
        unused.save(entry);
        ListTag list = new ListTag();
        list.add(entry);
        data.put("markets", list);
        var live = smm.test_getMarkets();
        ServerMarket market;
        boolean loaded;
        try {
            loaded = smm.load(data);
            market = smm.getServerMarket(unused);
        } finally {
            smm.test_setMarkets(live);
        }
        TestResult r = assertTrue("loaded, not skipped", loaded && market != null);
        if (!r.passed()) return r;
        market.update();
        r = assertTrue("closed", market.hasWrongItem() && market.isUnderMaintenance());
        if (!r.passed()) return r;
        r = assertFalse("ending maintenance is refused", market.setMaintenance(false));
        if (!r.passed()) return r;
        CompoundTag second = save(market);
        r = assertEquals("original item kept", savedId(tag), savedId(second));
        if (!r.passed()) return r;
        r = assertTrue("still closed after the next load", load(unused, second).isUnderMaintenance());
        if (!r.passed()) return r;
        return pass("a number without item is kept and closed");
    }

    private TestResult test_itemBack() {
        ServerMarket source = new ServerMarket(itemID);
        CompoundTag healthy = save(source);
        ItemID unused = new ItemID(UNUSED_SHORT);

        ServerMarket back = load(itemID, save(load(unused, healthy)));
        TestResult r = assertFalse("reopens", back.hasWrongItem() || back.isUnderMaintenance());
        if (!r.passed()) return r;

        source.setMaintenance(true, "test.reason");
        back = load(itemID, save(load(unused, save(source))));
        r = assertTrue("admin maintenance preserved", !back.hasWrongItem() && back.isUnderMaintenance()
                && "test.reason".equals(back.getMaintenanceReason()));
        if (!r.passed()) return r;
        return pass("the market reopens in its previous state when the item is back");
    }

    private TestResult test_accept() {
        IServerBankAccount account = fixture.createBankAccount("trader");
        backend.BANK_SYSTEM_API.getServerBankManager().getSync().allowItemID(itemID); // the fixture restores the filters
        IServerBank bank = account.createBank(itemID, 500);
        if (bank == null || bank.lockAmount(400) != BankStatus.SUCCESS) return fail("could not lock the items");
        // once through the checkbox path, once through the settings panel path
        for (boolean settingsPanel : new boolean[]{false, true}) {
            ServerMarket source = new ServerMarket(itemID);
            source.getOrderbook().putOrder(new Order(itemID, Order.Type.LIMIT, -200, 100, 0, UUID.randomUUID(),
                    account.getAccountNumber()));
            ServerMarket market = load(itemID, changedSave(source));
            if (settingsPanel) {
                MarketSettings s = market.getSettings();
                market.setSettings(new MarketSettings(false, s.defaultPrice, s.naturalAbundance));
            } else {
                market.setMaintenance(false);
            }
            TestResult r = assertTrue("open, orders cancelled",
                    !market.hasWrongItem() && !market.isUnderMaintenance() && market.getLimitOrders().isEmpty());
            if (!r.passed()) return r;
            CompoundTag saved = save(market);
            r = assertEquals("current item stored", "minecraft:paper", savedId(saved));
            if (!r.passed()) return r;
            r = assertFalse("healthy after the next load", load(itemID, saved).hasWrongItem());
            if (!r.passed()) return r;
        }
        TestResult r = assertEquals("both orders refunded", 0L, bank.getLockedBalance());
        if (!r.passed()) return r;
        return pass("accepting the item refunds the orders and opens the market");
    }

    private TestResult test_oldSave() {
        CompoundTag old = save(new ServerMarket(itemID));
        old.remove("item");
        ServerMarket market = load(itemID, old);
        TestResult r = assertFalse("open", market.hasWrongItem() || market.isUnderMaintenance());
        if (!r.passed()) return r;
        r = assertEquals("item written", "minecraft:paper", savedId(save(market)));
        if (!r.passed()) return r;
        return pass("a save without the item opens and gets it");
    }

    /** A client whose item the server refused to register asks for a market of the invalid number. */
    private TestResult test_refusedItemNumber() {
        var smm = backend.MARKET_MANAGER.getServerMarketManager();
        int before = smm.test_getMarkets().size();
        try {
            TestResult r = assertNull("createMarket", smm.createMarket(ItemID.INVALID_ID));
            if (!r.passed()) return r;
            r = assertNull("createMarketWithConfig", smm.createMarketWithConfig(ItemID.INVALID_ID,
                    net.kroia.stockmarket.api.integration.MarketConfig.defaults()));
            if (!r.passed()) return r;
            return assertEquals("number of markets", before, smm.test_getMarkets().size());
        } finally {
            smm.deleteMarket(ItemID.INVALID_ID);
        }
    }

    private TestResult test_noFalseAlarm() {
        // renamed by a Minecraft update: minecraft:grass of data version 3463 is short_grass now
        ItemID grass = fixture.scratchItemID("grass", new ItemStack(Items.SHORT_GRASS));
        CompoundTag oldItem = new CompoundTag();
        oldItem.putString("id", "minecraft:grass");
        oldItem.putByte("Count", (byte) 1);
        oldItem.put("tag", grass.getStack().get(DataComponents.CUSTOM_DATA).copyTag());
        CompoundTag tag = save(new ServerMarket(grass));
        tag.put("item", oldItem);
        tag.putInt("itemDataVersion", 3463);
        TestResult r = assertFalse("renamed item", load(grass, tag).hasWrongItem());
        if (!r.passed()) return r;

        // SM-534: a 1.21.1 world on any version; minecraft:chain is iron_chain since 1.21.9
        ItemID chain = fixture.scratchItemID("chain", new MarketPreset(DefaultPresets.CHAIN, 1, 1).toItemStack());
        CompoundTag chainTag = save(new ServerMarket(chain));
        CompoundTag chainItem = NbtCompat.getCompound(chainTag, "item");
        r = assertEquals("chain id of this version", DefaultPresets.CHAIN, savedId(chainTag));
        if (!r.passed()) return r;
        chainItem.putString("id", "minecraft:chain");
        chainTag.put("item", chainItem);
        chainTag.putInt("itemDataVersion", ItemIDManager.LEGACY_SOURCE_DATA_VERSION);
        ServerMarket upgraded = load(chain, chainTag);
        r = assertFalse("chain of a 1.21.1 world", upgraded.hasWrongItem() || upgraded.isUnderMaintenance());
        if (!r.passed()) return r;
        r = assertEquals("current id saved again", DefaultPresets.CHAIN, savedId(save(upgraded)));
        if (!r.passed()) return r;

        ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
        ItemEnchantments.Mutable enchantments = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        enchantments.set(access().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS), 3);
        book.set(DataComponents.STORED_ENCHANTMENTS, enchantments.toImmutable());
        ItemID bookID = fixture.scratchItemID("book", book);
        r = assertFalse("enchanted book", load(bookID, save(new ServerMarket(bookID))).hasWrongItem());
        if (!r.passed()) return r;

        List<String> configured = VolatileItemComponents.getConfigComponentIdStrings();
        try {
            VolatileItemComponents.setConfigComponentIds(List.of("minecraft:repair_cost"));
            ItemStack used = itemID.getStack();
            used.set(DataComponents.REPAIR_COST, 7);
            CompoundTag volatileTag = save(new ServerMarket(itemID));
            volatileTag.put("item", itemTag(used));
            r = assertFalse("volatile component", load(itemID, volatileTag).hasWrongItem());
            if (!r.passed()) return r;
        } finally {
            VolatileItemComponents.setConfigComponentIds(configured);
        }
        return pass("renamed, enchanted and volatile-component items are recognized");
    }

    private TestResult test_listed() {
        ServerMarketManager smm = backend.MARKET_MANAGER.getServerMarketManager();
        var live = smm.test_getMarkets();
        MarketsRequest.OutputData out;
        List<ItemID> offered;
        try {
            Map<ItemID, ServerMarket> markets = new HashMap<>(live);
            markets.put(itemID, load(itemID, changedSave(new ServerMarket(itemID))));
            smm.test_setMarkets(markets);
            out = backend.NETWORKING.MARKETS_REQUEST.handleOnMasterServer(0, "", null).join();
            offered = smm.getAvailableMarketIDsAsync().join(); // scripts, commands, slaves
        } finally {
            smm.test_setMarkets(live);
        }
        // the client leaves the wrongItem entries out of getAvailableMarkets(); getAllMarkets() has them
        TestResult r = assertTrue("listed and marked", out.contains(itemID) && out.wrongItem().containsKey(itemID));
        if (!r.passed()) return r;
        r = assertFalse("not offered to scripts and commands", offered.contains(itemID));
        if (!r.passed()) return r;
        return pass("the market list marks the wrong-item market");
    }

    private TestResult test_joinNotice() {
        ServerMarketManager smm = backend.MARKET_MANAGER.getServerMarketManager();
        UUID user = fixture.createUser("admin");
        var live = smm.test_getMarkets();
        try {
            Map<ItemID, ServerMarket> markets = new HashMap<>(live);
            markets.put(itemID, load(itemID, changedSave(new ServerMarket(itemID))));
            smm.test_setMarkets(markets);
            TestResult r = assertTrue("no notice for a player", smm.wrongItemNotice(user) == null);
            if (!r.passed()) return r;
            smm.setStockmarketAdminMode(user, true);
            r = assertTrue("notice for an admin", smm.wrongItemNotice(user) != null);
            if (!r.passed()) return r;
        } finally {
            smm.setStockmarketAdminMode(user, false);
            smm.test_setMarkets(live);
        }
        return pass("only admins are told about wrong-item markets");
    }

    /** The market's entry in the market files, with its stored item replaced; returns the item stored before. */
    private net.minecraft.nbt.Tag swapSavedItem(ItemID id, net.minecraft.nbt.Tag item) {
        var files = backend.DATA_MANAGER;
        var path = files.getAbsoluteSavePath("MarketManager");
        Map<String, ListTag> data = files.readDataCompoundListMap(path);
        ListTag markets = data.get("markets");
        for (int i = 0; i < markets.size(); i++) {
            CompoundTag entry = NbtCompat.getCompound(markets, i);
            if (!id.equals(ItemID.createFromTag(entry))) continue;
            net.minecraft.nbt.Tag before = entry.get("item").copy();
            if (item != null) {
                entry.put("item", item);
                if (!files.saveDataCompoundListMap(path, data)) throw new IllegalStateException("market files not written");
            }
            return before;
        }
        throw new IllegalStateException("market " + id + " is not in the market files");
    }

    /** A real restart through the market files: save, the item changes, load, save, load, the item comes back. */
    private TestResult test_realFiles() {
        var market = (ServerMarket) fixture.createMarket("reload");
        ItemID id = market.getItemID();
        IServerBankAccount account = fixture.createBankAccount("restart");
        IServerBank bank = account.createBank(id, 500);
        if (bank == null || bank.lockAmount(200) != BankStatus.SUCCESS) return fail("could not lock the items");
        market.test_setCurrentMarketPrice(100);
        market.getOrderbook().putOrder(new Order(id, Order.Type.LIMIT, -200, 100_000, 0, UUID.randomUUID(), account.getAccountNumber()));
        ServerMarketManager smm = backend.MARKET_MANAGER.getServerMarketManager();
        var live = smm.test_getMarkets();
        var server = UtilitiesPlatform.getServer();
        try {
            if (!backend.DATA_MANAGER.save(server)) return fail("save failed");
            net.minecraft.nbt.Tag original = swapSavedItem(id, itemTag(new ItemStack(Items.STICK)));
            for (int restart = 1; restart <= 2; restart++) {
                if (!backend.DATA_MANAGER.loadTradingData()) return fail("load failed");
                ServerMarket loaded = smm.getServerMarket(id);
                if (loaded == null || !loaded.hasWrongItem() || !loaded.isUnderMaintenance())
                    return fail("restart " + restart + ": the market is not closed as wrong-item");
                if (loaded.getLimitOrders().size() != 1 || bank.getLockedBalance() != 200)
                    return fail("restart " + restart + ": orders " + loaded.getLimitOrders().size() + ", locked " + bank.getLockedBalance());
                if (!backend.DATA_MANAGER.save(server)) return fail("save of the closed market failed");
            }
            if (!"minecraft:stick".equals(NbtCompat.getString((CompoundTag) swapSavedItem(id, null), "id")))
                return fail("the original item was not kept in the files");
            swapSavedItem(id, original);
            if (!backend.DATA_MANAGER.loadTradingData()) return fail("load failed");
            ServerMarket back = smm.getServerMarket(id);
            if (back == null || back.hasWrongItem() || back.isUnderMaintenance()) return fail("the market did not reopen");
            if (back.getLimitOrders().size() != 1 || back.getLimitOrders().get(0).getRemainingVolume() != -200 || bank.getLockedBalance() != 200)
                return fail("order or locked items lost: " + back.getLimitOrders().size() + " / " + bank.getLockedBalance());
            return pass("the order and its locked items survive restarts with and without the right item");
        } finally {
            smm.test_setMarkets(live);
            backend.DATA_MANAGER.save(server); // files match the live markets again
        }
    }

    private static Object[] result(java.util.concurrent.CompletableFuture<Object[]> future) throws Exception {
        return future.get(10, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** What Lua scripts and the history name a wrong-item market's item: the original one, never the new one. */
    @SuppressWarnings("unchecked")
    private TestResult test_names() {
        String original = new ItemStack(Items.STICK).getHoverName().getString();
        String closed = net.minecraft.network.chat.Component.translatableWithFallback(
                "gui.stockmarket.market_closed_name", "%s (closed)", new ItemStack(Items.STICK).getHoverName()).getString();
        String current = itemID.getStackTemplate().getHoverName().getString();
        UUID owner = fixture.createUser("lua");
        IServerBankAccount account = fixture.createBankAccount("lua");
        account.addUser(new User(owner, "lua"), BankPermission.getAllPermissions());
        InterfaceSettings settings = new InterfaceSettings();
        settings.set(account.getAccountNumber(), List.of(InterfaceRight.TRADE));
        ServerMarketManager smm = backend.MARKET_MANAGER.getServerMarketManager();
        var live = smm.test_getMarkets();
        boolean ccBefore = backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        try {
            backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
            ServerMarket source = new ServerMarket(itemID);
            source.getOrderbook().putOrder(new Order(itemID, Order.Type.LIMIT, -200, 100_000, 0, owner, account.getAccountNumber()));
            Map<ItemID, ServerMarket> markets = new HashMap<>(live);
            markets.put(itemID, load(itemID, changedSave(source)));
            smm.test_setMarkets(markets);

            String line = InvestmentHistory.Event.of(InvestmentHistory.EventKind.SETTLEMENT, itemID, 100, 100, 100, Double.NaN, 0, null)
                    .describe().getString();
            TestResult r = assertTrue("event names the original item: " + line, line.contains(original) && !line.contains(current));
            if (!r.passed()) return r;

            MarketInterfaceLogic logic = new MarketInterfaceLogic(MarketInterfaceLogicTestSuite.hostOf(owner, settings));
            Object[] price = result(logic.price((int) itemID.getShort()));
            r = assertTrue("price refused with the closed name: " + java.util.Arrays.toString(price),
                    price.length == 2 && price[0] == null && closed.equals(price[1]));
            if (!r.passed()) return r;

            Object[] orders = result(logic.orders(account.getAccountNumber()));
            Map<Integer, Object> rows = (Map<Integer, Object>) orders[0];
            r = assertTrue("order row: " + java.util.Arrays.toString(orders),
                    rows != null && rows.size() == 1 && closed.equals(((Map<String, Object>) rows.get(1)).get("item")));
            if (!r.passed()) return r;

            DisplayViewLogicTestSuite.StubHost host = new DisplayViewLogicTestSuite.StubHost();
            host.market = itemID;
            host.pair = itemID;
            Map<String, Object> shown = (Map<String, Object>) result(new DisplayViewLogic(host).getMarket())[0];
            return assertTrue("getMarket: " + shown, closed.equals(shown.get("item")) && closed.equals(shown.get("pairItem"))
                    && Integer.valueOf(itemID.getShort()).equals(shown.get("id")) && Integer.valueOf(itemID.getShort()).equals(shown.get("pairId")));
        } catch (Exception e) {
            return fail("Exception: " + e);
        } finally {
            smm.test_setMarkets(live);
            backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(ccBefore);
        }
    }
}
