package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemStackNbt;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.modutilities.gui.elements.ItemView;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.screen.ManagementScreen;
import net.kroia.stockmarket.screen.TradeScreen;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.marketmanager.ClientMarketManager;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.testkit.gui.Gui;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * SM-256 on the client: a wrong-item market of the integrated server (sp only) is left out of the player's market
 * list, and the management screen shows it as a barrier named after the item it was created for.
 */
public class WrongItemMarketGuiTestSuite extends TestSuite {

    private static final int OPEN_TICKS = 200; // upper limit: the server can stall for 5 s
    /** Fixed wait before looking at the screen. */
    private static final int SETTLE_TICKS = 20;
    private static final long WAIT_MS = 10_000;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.GUI;
    }

    @Override
    public Side side() {
        return Side.CLIENT;
    }

    @Override
    public void registerTests() {
        addTest("wrong_item_market_is_marked_and_hidden", this::test_markedAndHidden);
    }

    /** Number of item views on the open screen whose stack is {@code item}, with {@code name} in its hover name. */
    private static int views(net.minecraft.world.item.Item item, String name) {
        var nodes = Gui.findAll(n -> n.handle() instanceof ItemView);
        return Gui.onClient(() -> (int) nodes.stream()
                .map(n -> ((ItemView) n.handle()).getItemStack())
                .filter(s -> s != null && s.is(item) && s.getHoverName().getString().contains(name)).count());
    }

    private TestResult test_markedAndHidden() {
        StockMarketModBackend.ClientInstances client = StockMarketModBackend.getClientInstances();
        if (client == null) return skip("not in a world");
        MinecraftServer server = Gui.onClient(() -> Minecraft.getInstance().getSingleplayerServer());
        if (server == null) return skip("needs the integrated server (singleplayer)");
        if (StockMarketModBackend.getServerInstances().MARKET_MANAGER.getServerMarketManager() == null)
            return skip("the integrated server is a slave: the markets are on the master");
        UUID self = Gui.onClient(() -> Minecraft.getInstance().player.getUUID());
        ItemID id = await(Gui.onClient(() -> ItemID.getOrRegisterFromItemStackClientSide(new ItemStack(Items.SEA_PICKLE))), WAIT_MS);

        Boolean wasAdmin = await(server.submit(() -> {
            ServerMarketManager smm = StockMarketModBackend.getServerInstances().MARKET_MANAGER.getServerMarketManager();
            boolean admin = smm.isStockmarketAdmin(self);
            smm.setStockmarketAdminMode(self, true);
            smm.deleteMarket(id); // residue of an aborted run
            ServerMarket healthy = (ServerMarket) smm.createMarket(id);
            // a restart after which the market's number means another item: it was "created for" a stick
            CompoundTag tag = new CompoundTag();
            healthy.save(tag);
            tag.put("item", ItemStackNbt.save(new ItemStack(Items.STICK),
                    UtilitiesPlatform.getRegistryAccessServerSide(), new CompoundTag()));
            ServerMarket wrong = new ServerMarket(id);
            wrong.load(tag);
            Map<ItemID, ServerMarket> markets = new HashMap<>(smm.test_getMarkets());
            markets.put(id, wrong);
            smm.test_setMarkets(markets);
            return admin;
        }), WAIT_MS);
        try {
            await(Gui.onClient(() -> client.MARKET_MANAGER.requestMarkets()), WAIT_MS);
            if (!Gui.waitUntil(() -> client.MARKET_MANAGER.getAllMarkets().contains(id), OPEN_TICKS))
                return fail("the market never reached the client");
            String original = Gui.onClient(() -> new ItemStack(Items.STICK).getHoverName().getString());

            TestResult r = assertTrue("not offered, but known and named", Gui.onClient(() ->
                    !client.MARKET_MANAGER.getAvailableMarkets().contains(id)
                            && client.MARKET_MANAGER.getWrongItemName(id) != null
                            && client.MARKET_MANAGER.getWrongItemName(id).getString().equals(original)));
            if (!r.passed()) return r;
            r = assertTrue("icon is the named barrier", Gui.onClient(() -> {
                ItemStack icon = ClientMarketManager.marketStack(id);
                return icon.is(Items.BARRIER) && icon.getHoverName().getString().contains(original);
            }));
            if (!r.passed()) return r;

            Gui.onClient(ManagementScreen::openScreen);
            Gui.waitForScreen(ManagementScreen.class, OPEN_TICKS);
            for (int t = 0; t < OPEN_TICKS && views(Items.BARRIER, original) == 0; t++)
                Gui.waitTicks(1);
            r = assertTrue("management screen shows the barrier with the original name", views(Items.BARRIER, original) > 0);
            if (!r.passed()) return r;
            r = assertEquals("management screen never shows the new item", 0, views(Items.SEA_PICKLE, ""));
            if (!r.passed()) return r;
            Gui.close();

            Gui.onClient(() -> TradeScreen.openScreen());
            Gui.waitForScreen(TradeScreen.class, OPEN_TICKS);
            Gui.waitTicks(SETTLE_TICKS);
            r = assertEquals("trade screen does not offer the market", 0,
                    views(Items.SEA_PICKLE, "") + views(Items.BARRIER, original));
            if (!r.passed()) return r;
            return pass("the wrong-item market is marked for admins and hidden from trading");
        } finally {
            Gui.close();
            await(server.submit(() -> {
                ServerMarketManager smm = StockMarketModBackend.getServerInstances().MARKET_MANAGER.getServerMarketManager();
                smm.deleteMarket(id);
                smm.setStockmarketAdminMode(self, Boolean.TRUE.equals(wasAdmin));
            }), WAIT_MS);
        }
    }
}
