package net.kroia.stockmarket.testing.tests;

import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.peripheral.IPeripheral;
import net.kroia.banksystem.api.bankaccount.IServerBankAccount;
import net.kroia.banksystem.banking.BankPermission;
import net.kroia.banksystem.banking.User;
import net.kroia.banksystem.integration.computercraft.ComputerCraftSupport;
import net.kroia.banksystem.integration.computercraft.cc.CcPeripherals;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceRight;
import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.minecraft.block.StockMarketBlocks;
import net.kroia.stockmarket.minecraft.entity.custom.MarketInterfaceBlockEntity;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * BS-323: the Market Interface and the Market Display driven through CC: Tweaked's peripheral API (platform lookup,
 * {@code @LuaFunction} methods, {@code ObjectArguments}), complementing the CC-free MarketInterfaceLogicTestSuite and
 * DisplayViewLogicTestSuite. Declares {@link #requiredMods()} "computercraft": runs only in the integration grid.
 * Lives in src/cc and is registered by name (StockMarketTestRegistration) only when ComputerCraftBuild.INCLUDED.
 * Needs an online player and free air next to them (tests skip otherwise). Master only (category MARKET_INTERFACE).
 * Run with {@code --integration computercraft --only stockmarket/sm_market_interface/MarketCcPeripheralTests}.
 */
public class MarketCcPeripheralTests extends TestSuite {

    private final TestFixture fixture = new TestFixture("MarketCc");
    private final List<BlockPos> placed = new ArrayList<>();
    private ServerLevel level;
    private IServerMarket market;
    private ItemID itemID, moneyID;
    private UUID owner;
    private IServerBankAccount account;
    private boolean settingBefore;

    @Override
    public List<String> requiredMods() {
        return List.of(ComputerCraftSupport.MOD_ID);
    }

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.MARKET_INTERFACE;
    }

    @Override
    public void registerTests() {
        addTest("interface_type_and_methods", this::interfaceTypeAndMethods);
        addTest("interface_list_price", this::listPrice);
        addTest("interface_buy_sell_limit_orders_cancel", this::tradeCycle);
        addTest("interface_owner_and_exposure_gate", this::ownerGate);
        addTest("interface_setting_off", this::interfaceSettingOff);
        addTest("interface_bad_arguments_are_lua_errors", this::interfaceBadArguments);
        addTest("display_type_and_methods", this::displayTypeAndMethods);
        addTest("display_market_pair_autoscale_view", this::displayView);
        addTest("display_refusals_and_setting_off", this::displayRefusals);
        addTest("display_drawing_render", this::displayDrawing);
        addTest("display_line_series_one_call", this::displayLineSeries);
    }

    @Override
    public void setup() {
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        fixture.setBackend(backend);
        settingBefore = backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.get();
        backend.SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(true);
        moneyID = ItemID.getOrRegisterFromItemStackServerSide_direct(BankSystemItems.MONEY.get().getDefaultInstance());
        market = fixture.createMarket("main");
        itemID = market.getItemID();
        market.test_setCurrentMarketPrice(backend.BANK_SYSTEM_API.getServerBankManager().getSync().convertToRawAmount(100.0));
        // no virtual liquidity: a resting limit order stays in the book
        market.getOrderbook().setVirtualDisabled(true);
        market.getSettings().virtualOrderbookEnabled = false;
        market.getSettings().maintenance = false;
        owner = fixture.createUser("cc");
        account = fixture.createBankAccount("trader");
        account.addUser(new User(owner, "MarketCcOwner"), BankPermission.getAllPermissions());
        account.createBank(itemID, 10000000);
        account.createBank(moneyID, 10000000);
    }

    @Override
    public void teardown() {
        if (level != null)
            for (BlockPos p : placed)
                level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        placed.clear();
        StockMarketModBackend.getServerInstances().SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED.set(settingBefore);
        if (market != null) {
            market.test_clearOrderbook();
            market.test_clearIncomingOrderBuffers();
        }
        market = null;
        fixture.cleanup();
    }

    // ---------------------------------------------------------------- helpers

    /** Places {@code block} next to the first online player; null when there is no player or no free air. */
    private BlockPos place(Block block) {
        var server = getServer();
        if (server == null || server.getPlayerList().getPlayers().isEmpty())
            return null;
        ServerPlayer player = server.getPlayerList().getPlayers().get(0);
        level = (ServerLevel) player.level();
        BlockPos pos = player.blockPosition().offset(2 + 2 * placed.size(), 3, 0); // a new spot per block, all removed in teardown
        if (!level.getBlockState(pos).isAir())
            return null;
        level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
        placed.add(pos);
        return pos;
    }

    /** A Market Interface exposing the trading account with TRADE, owned by {@code blockOwner}; null = no free spot. */
    private IPeripheral placeInterface(UUID blockOwner) {
        BlockPos pos = place(StockMarketBlocks.MARKET_INTERFACE_BLOCK.get());
        if (pos == null || !(level.getBlockEntity(pos) instanceof MarketInterfaceBlockEntity be))
            return null;
        be.setOwner(blockOwner);
        InterfaceSettings settings = new InterfaceSettings();
        settings.set(account.getAccountNumber(), List.of(InterfaceRight.TRADE));
        be.setSettings(settings);
        return CcPeripherals.find(level, pos);
    }

    private IPeripheral placeDisplay() {
        BlockPos pos = place(StockMarketBlocks.STOCKMARKET_DISPLAY_BLOCK.get());
        return pos == null ? null : CcPeripherals.find(level, pos);
    }

    private static Object[] lua(IPeripheral p, String method, Object... args) {
        try {
            Object[] r = CcPeripherals.call(p, method, args);
            return r == null ? new Object[0] : r; // a method that returns nothing comes back as null
        } catch (LuaException e) {
            throw new IllegalStateException(method + " raised a Lua error: " + e.getMessage(), e);
        }
    }

    private static boolean isError(Object[] r, String text) {
        return r.length == 2 && r[0] == null && text.equals(r[1]);
    }

    private static boolean isErrorStarting(Object[] r, String prefix) {
        return r.length == 2 && r[0] == null && r[1] instanceof String s && s.startsWith(prefix);
    }

    /** True when a Lua call with these (bad) arguments raises a Lua error instead of answering. */
    private static boolean raises(IPeripheral p, String method, Object... args) {
        try {
            CcPeripherals.call(p, method, args);
            return false;
        } catch (LuaException e) {
            return true;
        }
    }

    /** The display queues its config with server.execute: pump the server's task queue (TestSuite.pumpUntil, no blocking sleep) until the condition holds (max 3 s). */
    private boolean eventually(Supplier<Boolean> condition) {
        return pumpUntil(condition::get, 3000);
    }

    private TestResult guard(Supplier<TestResult> body) {
        try {
            return body.get();
        } catch (RuntimeException e) {
            return fail("Exception: " + e);
        }
    }

    /** The test market item as a Lua number: its name resolves to a plain item without a market. */
    private double num() {
        return itemID.getShort();
    }

    private static final String NO_SPOT = "no online player or no free air next to the player";

    // ---------------------------------------------------------------- Market Interface

    private TestResult interfaceTypeAndMethods() {
        return guard(() -> {
            IPeripheral mi = placeInterface(owner);
            if (mi == null) return skip(NO_SPOT);
            if (!"market_interface".equals(mi.getType())) return fail("type " + mi.getType());
            List<String> methods = CcPeripherals.methods(mi);
            for (String m : List.of("accounts", "list", "price", "bookVolume", "volume", "buy", "sell", "limit", "orders", "cancel"))
                if (!methods.contains(m)) return fail("market_interface lacks " + m + ": " + methods);
            return pass("market_interface with " + methods.size() + " methods");
        });
    }

    @SuppressWarnings("unchecked")
    private TestResult listPrice() {
        return guard(() -> {
            IPeripheral mi = placeInterface(owner);
            if (mi == null) return skip(NO_SPOT);
            Object[] acc = lua(mi, "accounts");
            if (acc.length != 1 || !(acc[0] instanceof Map<?, ?> t) || t.size() != 1) return fail("accounts answered " + Arrays.deepToString(acc));
            Object[] list = lua(mi, "list");
            if (list.length != 1 || !(list[0] instanceof Map<?, ?>)) return fail("list answered " + Arrays.deepToString(list));
            Map<String, Object> mine = null;
            for (Object row : ((Map<Object, Object>) list[0]).values())
                if (itemID.getName().equals(((Map<String, Object>) row).get("item")))
                    mine = (Map<String, Object>) row;
            if (mine == null) return fail("the test market is not listed");
            if (!mine.keySet().containsAll(List.of("id", "item", "label", "price", "open"))) return fail("row lacks a field: " + mine.keySet());
            Object[] byNumber = lua(mi, "price", num());
            Object[] byName = lua(mi, "price", itemID.getName()); // the synthetic test item's name may resolve to a plain item with no market
            if (byNumber.length != 1 || !(byNumber[0] instanceof Number p) || Math.abs(p.doubleValue() - 100.0) > 1e-6) return fail("price by number " + Arrays.toString(byNumber));
            if (byName.length == 1 && !byNumber[0].equals(byName[0])) return fail("price by name differs from price by number");
            Object[] book = lua(mi, "bookVolume", num(), 90.0); // an empty book, one price
            if (book.length != 1 || !(book[0] instanceof Number b) || b.doubleValue() != 0) return fail("bookVolume answered " + Arrays.toString(book));
            Object[] range = lua(mi, "bookVolume", num(), 80.0, 120.0);
            if (range.length != 1 || !(range[0] instanceof Number)) return fail("bookVolume range answered " + Arrays.toString(range));
            Object[] traded = lua(mi, "volume", num(), 0.0, 1.0);
            if (traded.length != 3 || !(traded[0] instanceof Number) || !(traded[1] instanceof Number) || !(traded[2] instanceof Number)) return fail("volume answered " + Arrays.toString(traded));
            return pass("accounts, list rows, price, bookVolume and volume through the peripheral");
        });
    }

    @SuppressWarnings("unchecked")
    private TestResult tradeCycle() {
        return guard(() -> {
            IPeripheral mi = placeInterface(owner);
            if (mi == null) return skip(NO_SPOT);
            double nr = account.getAccountNumber();
            Object[] buy = lua(mi, "buy", nr, num(), 1.0);
            if (buy.length != 1 || !Boolean.TRUE.equals(buy[0])) return fail("buy answered " + Arrays.deepToString(buy));
            pump(700); // the per-player trade cooldown (500 ms, wall clock); pump keeps server tasks running
            Object[] sell = lua(mi, "sell", nr, num(), 1.0);
            if (sell.length != 1 || !Boolean.TRUE.equals(sell[0])) return fail("sell answered " + Arrays.deepToString(sell));
            market.test_clearOrderbook();
            market.test_clearIncomingOrderBuffers();
            // a limit buy far below the price of 100 rests in the book
            pump(700);
            Object[] limit = lua(mi, "limit", nr, num(), 2.0, 10.0);
            if (limit.length != 1 || !(limit[0] instanceof Number id)) return fail("limit answered " + Arrays.deepToString(limit));
            market.update(); // input buffer -> book
            Object[] orders = lua(mi, "orders", nr);
            if (orders.length != 1 || !(orders[0] instanceof Map<?, ?> rows) || rows.size() != 1) return fail("orders answered " + Arrays.deepToString(orders));
            Map<String, Object> row = (Map<String, Object>) ((Map<Object, Object>) rows).values().iterator().next();
            if (((Number) row.get("id")).longValue() != id.longValue() || !"buy".equals(row.get("type"))) return fail("wrong order row " + row);
            if (Math.abs(((Number) row.get("price")).doubleValue() - 10.0) > 1e-6 || Math.abs(((Number) row.get("amount")).doubleValue() - 2.0) > 1e-6)
                return fail("price/amount are not the real values: " + row);
            if (!isError(lua(mi, "cancel", id.doubleValue() + 1000000.0), "no open order " + ((long) id.doubleValue() + 1000000L))) return fail("unknown order not refused");
            Object[] cancel = lua(mi, "cancel", id.doubleValue());
            if (cancel.length != 1 || !Boolean.TRUE.equals(cancel[0])) return fail("cancel answered " + Arrays.deepToString(cancel));
            Object[] after = lua(mi, "orders", nr);
            return after.length == 1 && after[0] instanceof Map<?, ?> m && m.isEmpty() ? pass("buy, sell, limit, orders (real values) and cancel through the peripheral")
                    : fail("order still open: " + Arrays.deepToString(after));
        });
    }

    private TestResult ownerGate() {
        return guard(() -> {
            IPeripheral mi = placeInterface(null);
            if (mi == null) return skip(NO_SPOT);
            double nr = account.getAccountNumber();
            for (Object[] r : new Object[][]{lua(mi, "accounts"), lua(mi, "list"), lua(mi, "price", num()), lua(mi, "orders", nr), lua(mi, "buy", nr, num(), 1.0)})
                if (!isError(r, ComputerCraftSupport.ERR_NO_OWNER)) return fail("no owner: expected nil, \"no owner\", got " + Arrays.deepToString(r));
            ((MarketInterfaceBlockEntity) mi.getTarget()).setOwner(owner);
            if (!(lua(mi, "accounts")[0] instanceof Map<?, ?>)) return fail("accounts() with owner");
            // an account the block does not expose is refused even for the owner
            IServerBankAccount hidden = fixture.createBankAccount("hidden");
            hidden.addUser(new User(owner, "MarketCcOwner"), BankPermission.getAllPermissions());
            Object[] r = lua(mi, "orders", (double) hidden.getAccountNumber());
            return isError(r, InterfaceSettings.notExposedText(hidden.getAccountNumber())) ? pass("no owner: nil, \"no owner\"; with owner works; unexposed account refused")
                    : fail("unexposed account answered " + Arrays.deepToString(r));
        });
    }

    private TestResult interfaceSettingOff() {
        return guard(() -> {
            IPeripheral mi = placeInterface(owner);
            if (mi == null) return skip(NO_SPOT);
            var setting = StockMarketModBackend.getServerInstances().SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED;
            setting.set(false);
            try {
                if (!isError(lua(mi, "accounts"), ComputerCraftSupport.ERR_DISABLED)) return fail("accounts() while off");
                if (!isError(lua(mi, "list"), ComputerCraftSupport.ERR_DISABLED)) return fail("list() while off");
                if (!isError(lua(mi, "buy", (double) account.getAccountNumber(), num(), 1.0), ComputerCraftSupport.ERR_DISABLED)) return fail("buy() while off");
            } finally {
                setting.set(true);
            }
            return pass("setting off: every call answers nil, \"disabled on this server\"");
        });
    }

    private TestResult interfaceBadArguments() {
        return guard(() -> {
            IPeripheral mi = placeInterface(owner);
            if (mi == null) return skip(NO_SPOT);
            if (!raises(mi, "buy", "not a number", itemID.getName(), 1.0)) return fail("non-number account must be a Lua error");
            if (!raises(mi, "buy", (double) account.getAccountNumber(), itemID.getName(), -1.0)) return fail("negative amount must be a Lua error");
            if (!raises(mi, "limit", (double) account.getAccountNumber(), itemID.getName(), 0.0, 10.0)) return fail("amount 0 must be a Lua error");
            if (!raises(mi, "price")) return fail("price() without an item must be a Lua error");
            return pass("invalid arguments raise Lua errors");
        });
    }

    // ---------------------------------------------------------------- Market Display

    private TestResult displayTypeAndMethods() {
        return guard(() -> {
            IPeripheral md = placeDisplay();
            if (md == null) return skip(NO_SPOT);
            if (!"market_display".equals(md.getType())) return fail("type " + md.getType());
            List<String> methods = CcPeripherals.methods(md);
            for (String m : List.of("getMarket", "setMarket", "setPair", "clearPair", "setAutoScale", "setView", "getView",
                    "getId", "getCanvasSize", "drawLine", "drawLineSeries", "drawRect", "drawPoint", "drawText", "render"))
                if (!methods.contains(m)) return fail("market_display lacks " + m + ": " + methods);
            return pass("market_display with " + methods.size() + " methods");
        });
    }

    @SuppressWarnings("unchecked")
    private TestResult displayView() {
        return guard(() -> {
            IPeripheral md = placeDisplay();
            if (md == null) return skip(NO_SPOT);
            Object[] set = lua(md, "setMarket", num());
            if (set.length != 1 || !Boolean.TRUE.equals(set[0])) return fail("setMarket answered " + Arrays.deepToString(set));
            if (!eventually(() -> lua(md, "getMarket")[0] instanceof Map<?, ?> m && Integer.valueOf(itemID.getShort()).equals(m.get("id"))))
                return fail("getMarket does not show the market after setMarket: " + Arrays.deepToString(lua(md, "getMarket")));
            Map<String, Object> m = (Map<String, Object>) lua(md, "getMarket")[0];
            if (!Integer.valueOf(itemID.getShort()).equals(m.get("id"))) return fail("getMarket id " + m.get("id"));
            if (lua(md, "getView").length != 0 && lua(md, "getView")[0] != null) return fail("getView before setView must be nothing");
            Object[] clear = lua(md, "clearPair");
            if (clear.length != 1 || !Boolean.TRUE.equals(clear[0])) return fail("clearPair answered " + Arrays.deepToString(clear));
            if (!Boolean.TRUE.equals(lua(md, "setAutoScale", true)[0])) return fail("setAutoScale(true)");
            if (!eventually(() -> lua(md, "getMarket")[0] instanceof Map<?, ?> mm && Boolean.TRUE.equals(mm.get("autoScale"))))
                return fail("autoScale not on after setAutoScale(true)");
            Object[] view = lua(md, "setView", 10.0, 2.0, 50.0, 150.0);
            if (view.length != 1 || !Boolean.TRUE.equals(view[0])) return fail("setView answered " + Arrays.deepToString(view));
            if (!eventually(() -> lua(md, "getView").length == 1 && lua(md, "getView")[0] instanceof Map<?, ?>))
                return fail("getView empty after setView");
            Map<String, Object> v = (Map<String, Object>) lua(md, "getView")[0];
            if (Math.abs(((Number) v.get("candles")).doubleValue() - 10.0) > 1e-9 || Math.abs(((Number) v.get("back")).doubleValue() - 2.0) > 1e-9
                    || Math.abs(((Number) v.get("minPrice")).doubleValue() - 50.0) > 1e-9 || Math.abs(((Number) v.get("maxPrice")).doubleValue() - 150.0) > 1e-9)
                return fail("getView row " + v);
            return pass("setMarket/getMarket, clearPair, setAutoScale, setView/getView round trip through the peripheral");
        });
    }

    private TestResult displayRefusals() {
        return guard(() -> {
            IPeripheral md = placeDisplay();
            if (md == null) return skip(NO_SPOT);
            if (!isErrorStarting(lua(md, "setMarket", "minecraft:no_such_item_bs323"), "unknown item")) return fail("unknown item not refused");
            if (!isError(lua(md, "setMarket", "money"), "no market for money")) return fail("money not refused");
            // SM-488: setPair takes both items
            if (!raises(md, "setPair", (double) itemID.getShort())) return fail("setPair with one argument must be a Lua error");
            if (!isErrorStarting(lua(md, "setPair", (double) itemID.getShort(), "minecraft:no_such_item_bs323"), "unknown item")) return fail("setPair with an unknown pair item not refused");
            if (!isError(lua(md, "setView", 1.0, 0.0, 50.0, 150.0), "candles must be at least 5")) return fail("too few candles not refused");
            if (!raises(md, "setView", 10.0)) return fail("setView with missing arguments must be a Lua error");
            var setting = StockMarketModBackend.getServerInstances().SERVER_SETTINGS.INTEGRATIONS.COMPUTERCRAFT_ENABLED;
            setting.set(false);
            try {
                if (!isError(lua(md, "getMarket"), ComputerCraftSupport.ERR_DISABLED)) return fail("getMarket() while off");
                if (!isError(lua(md, "setAutoScale", true), ComputerCraftSupport.ERR_DISABLED)) return fail("setAutoScale() while off");
            } finally {
                setting.set(true);
            }
            return pass("unknown item, money, missing market, bad view refused; setting off answers nil, \"disabled on this server\"");
        });
    }

    private TestResult displayDrawing() {
        return guard(() -> {
            IPeripheral md = placeDisplay();
            if (md == null) return skip(NO_SPOT);
            StockMarketDisplayBlockEntity be = (StockMarketDisplayBlockEntity) md.getTarget();
            if (lua(md, "getCanvasSize").length == 0) return fail("getCanvasSize returned nothing");
            if (lua(md, "getId").length == 0) return fail("getId returned nothing");
            lua(md, "drawLine", 0.0, 0.0, 10.0, 10.0, (double) 0xFF0000);
            lua(md, "drawRect", 1.0, 1.0, 5.0, 5.0, (double) 0x00FF00, true);
            lua(md, "drawPoint", 2.0, 2.0, (double) 0x0000FF);
            lua(md, "drawText", 3.0, 3.0, "hi", (double) 0xFFFFFF);
            if (be.drawing().pendingCount() != 4) return fail("pending " + be.drawing().pendingCount() + ", expected 4");
            if (!be.drawing().shown().isEmpty()) return fail("shown before render()");
            Object[] r = lua(md, "render");
            if (r.length != 1 || !Boolean.TRUE.equals(r[0])) return fail("render answered " + Arrays.toString(r));
            if (be.drawing().shown().calls().size() != 4) return fail("shown " + be.drawing().shown().calls().size() + " calls, expected 4");
            if (!raises(md, "drawLine", 1.0)) return fail("drawLine with missing arguments must be a Lua error");
            return pass("4 draw calls collected, render() shows them; bad arguments are Lua errors");
        });
    }

    /** A Lua list as CC hands it over: 1-based Double keys. */
    private static Map<Object, Object> luaList(Object... items) {
        Map<Object, Object> m = new HashMap<>();
        for (int i = 0; i < items.length; i++) m.put((double) (i + 1), items[i]);
        return m;
    }

    private TestResult displayLineSeries() {
        return guard(() -> {
            IPeripheral md = placeDisplay();
            if (md == null) return skip(NO_SPOT);
            StockMarketDisplayBlockEntity be = (StockMarketDisplayBlockEntity) md.getTarget();
            int before = be.drawing().pendingCount();
            // {time ms, price} points, the third one is a gap
            Object[] r = lua(md, "drawLineSeries", luaList(luaList(1.7e12, 10.0), luaList(1.7e12 + 60000, 12.0), null,
                    luaList(1.7e12 + 180000, 11.0), luaList(1.7e12 + 240000, 13.5)), (double) 0xFFAA00, "chart");
            if (r.length != 1 || !Boolean.TRUE.equals(r[0])) return fail("drawLineSeries answered " + Arrays.deepToString(r));
            if (be.drawing().pendingCount() != before + 1) return fail("a series must be one draw call, pending " + before + " -> " + be.drawing().pendingCount());
            Map<Object, Object> many = new HashMap<>();
            for (int i = 1; i <= 100_000; i++) many.put((double) i, luaList((double) i, 1.0));
            if (!isErrorStarting(lua(md, "drawLineSeries", many, (double) 0xFFAA00, "chart"), "too many points")) return fail("an oversized series not refused");
            if (be.drawing().pendingCount() != before + 1) return fail("a refused series must add no draw call");
            return pass("drawLineSeries with a gap is one draw call; too many points answers nil, \"too many points\"");
        });
    }
}
