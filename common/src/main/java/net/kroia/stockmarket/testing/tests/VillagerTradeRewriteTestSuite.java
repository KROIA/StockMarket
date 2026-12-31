package net.kroia.stockmarket.testing.tests;

import net.kroia.banksystem.minecraft.item.BankSystemItems;
import net.kroia.banksystem.minecraft.item.custom.money.MoneyItem;
import net.kroia.banksystem.util.ItemID;
import net.kroia.banksystem.util.ItemIDManager;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.api.market.IServerMarket;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.testing.TestFixture;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.villagertrading.MoneyPayment;
import net.kroia.stockmarket.villagertrading.VillagerTradePriceTable;
import net.kroia.stockmarket.villagertrading.VillagerTradeRewriter;
import net.kroia.stockmarket.villagertrading.VillagerTradeData;
import net.kroia.stockmarket.villagertrading.VillagerTradeManager;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.village.ReputationEventType;
//import net.minecraft.world.entity.npc.Villager; // mc<=1.21.10
import net.minecraft.world.entity.npc.villager.Villager; // mc>=1.21.11
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/**
 * Master-only in-game tests for the villager trade rewrite flow
 * ({@link VillagerTradeRewriter#processOffers},
 * {@link VillagerTradeRewriter#restoreAll},
 * {@link VillagerTradeRewriter#classify},
 * {@link VillagerTradeRewriter#tableLookup}) using synthetic
 * {@link MerchantOffers} and price tables — no live villager entity needed.
 * The T-243 tests cover preset prices and check that a converted villager
 * trade leaves a (scratch) market untouched. The SM-284 test goes through a
 * real villager entity, the interaction handler and the {@code VillagerMixin}.
 */
public class VillagerTradeRewriteTestSuite extends TestSuite {

    private static final float BUY_MARGIN = 0.8f;
    private static final float SELL_MARGIN = 1.2f;

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.VILLAGER_REWRITE;
    }

    @Override
    public void registerTests() {
        addTest("sell_offer_rewritten_to_currency", this::test_sell_offer_rewritten_to_currency);
        addTest("buy_offer_rewritten_result", this::test_buy_offer_rewritten_result);
        addTest("idempotent_same_version", this::test_idempotent_same_version);
        addTest("version_bump_reprices_from_original", this::test_version_bump_reprices_from_original);
        addTest("tail_append_after_level_up", this::test_tail_append_after_level_up);
        addTest("book_offer_keeps_item_cost_slot", this::test_book_offer_keeps_item_cost_slot);
        addTest("map_offer_keeps_compass_cost", this::test_map_offer_keeps_compass_cost);
        addTest("no_market_offer_stays_emerald", this::test_no_market_offer_stays_emerald);
        addTest("market_removed_restores_emerald", this::test_market_removed_restores_emerald);
        addTest("market_created_later_converts", this::test_market_created_later_converts);
        addTest("partially_used_offer_preserved", this::test_partially_used_offer_preserved);
        addTest("restore_on_disabled", this::test_restore_on_disabled);
        addTest("passthrough_classification", this::test_passthrough_classification);
        addTest("item_cost_accepts_plain_currency", this::test_item_cost_accepts_plain_currency);
        addTest("clamp_warns_once_per_offer", this::test_clamp_warns_once_per_offer);
        addTest("table_lookup_resolves_item_ids", this::test_table_lookup_resolves_item_ids);
        addTest("emerald_replace_off_unchanged", this::test_emerald_replace_off_unchanged);
        addTest("emerald_replace_converts_unlisted", this::test_emerald_replace_converts_unlisted);
        addTest("emerald_replace_no_emerald_market_unchanged", this::test_emerald_replace_no_emerald_market_unchanged);
        addTest("emerald_replace_listed_item_uses_market", this::test_emerald_replace_listed_item_uses_market);
        addTest("emerald_replace_toggle_off_restores", this::test_emerald_replace_toggle_off_restores);
        addTest("preset_prices_price_unlisted_item", this::test_preset_prices_price_unlisted_item);
        addTest("preset_prices_missing_preset_uses_emerald_price", this::test_preset_prices_missing_preset_uses_emerald_price);
        addTest("cap_discounts_no_discount_flag", this::test_cap_discounts_no_discount_flag);
        addTest("converted_trade_no_market_impact", this::test_converted_trade_no_market_impact);
        addTest("real_villager_interaction_path", this::test_real_villager_interaction_path);
        addTest("sidecar_keeps_villagers_nobody_visits", this::test_sidecar_keeps_old_entries); // SM-554
        addTest("regenerated_offers_replace_old_originals", this::test_regenerated_offers); // SM-554
        addTest("entry_follows_conversion_and_ends_with_death", this::test_conversion_and_death); // SM-554
    }

    /** Master backend for the market-impact test (static injection, see DevBootstrap). */
    private static StockMarketModBackend.ServerInstances backend;

    /**
     * Injects the master server instances.
     *
     * @param b the master's server instances
     */
    public static void setBackend(StockMarketModBackend.ServerInstances b) {
        backend = b;
    }

    // ========================================================================
    // Helpers
    // ========================================================================

    private static ItemStack moneyCurrency() {
        return new ItemStack(BankSystemItems.MONEY.get());
    }

    private static VillagerTradePriceTable table(long version, boolean enabled, ItemStack currency,
                                                 Map<Short, Long> prices) {
        return new VillagerTradePriceTable(version, enabled, currency,
                BUY_MARGIN, SELL_MARGIN, false, prices, false, Map.of());
    }

    private static VillagerTradePriceTable moneyTable(long version) {
        return table(version, true, moneyCurrency(), Map.of());
    }

    /** Enabled money table with the given REPLACE_EMERALDS_FOR_UNLISTED flag. */
    private static VillagerTradePriceTable emeraldReplaceTable(long version, boolean replace) {
        return new VillagerTradePriceTable(version, true, moneyCurrency(),
                BUY_MARGIN, SELL_MARGIN, replace, Map.of(), false, Map.of());
    }

    /** Enabled money table with emerald replacement and preset prices on, using the given preset map. */
    private static VillagerTradePriceTable presetTable(long version, Map<Short, Long> presetPrices) {
        return new VillagerTradePriceTable(version, true, moneyCurrency(),
                BUY_MARGIN, SELL_MARGIN, true, Map.of(), true, presetPrices);
    }

    /** Emerald market only (100 raw per emerald) — iron and coal are unlisted. */
    private static ToLongFunction<ItemStack> emeraldOnlyLookup() {
        return stack -> stack.is(Items.EMERALD) ? 100L : 0L;
    }

    /** Villager sells: 5 emeralds → 1 iron ingot. */
    private static MerchantOffer sellIronOffer() {
        return new MerchantOffer(new ItemCost(Items.EMERALD, 5), Optional.empty(),
                new ItemStack(Items.IRON_INGOT), 0, 16, 2, 0.05f, 0);
    }

    /** Villager buys: 15 coal → 1 emerald. */
    private static MerchantOffer buyCoalOffer() {
        return new MerchantOffer(new ItemCost(Items.COAL, 15), Optional.empty(),
                new ItemStack(Items.EMERALD), 0, 16, 2, 0.05f, 0);
    }

    /**
     * Synthetic market lookup: iron 200 raw, coal 100 raw, enchanted book
     * 1000 raw, map 500 raw — everything else unpriced (no market).
     */
    private static ToLongFunction<ItemStack> syntheticLookup() {
        return stack -> {
            if (stack.is(Items.IRON_INGOT)) return 200L;
            if (stack.is(Items.COAL)) return 100L;
            if (stack.is(Items.ENCHANTED_BOOK)) return 1000L;
            if (stack.is(Items.MAP)) return 500L;
            return 0L;
        };
    }

    /** Sums the raw value of the given currency stacks (money worth, or 100/item). */
    private static long rawValue(ItemStack... stacks) {
        long total = 0;
        for (ItemStack stack : stacks) {
            long perItem = stack.getItem() instanceof MoneyItem money ? money.worth() : 100L;
            total += perItem * stack.getCount();
        }
        return total;
    }

    private static boolean isMoney(ItemStack stack) {
        return stack.getItem() instanceof MoneyItem;
    }

    // ========================================================================
    // Tests
    // ========================================================================

    /** A sell offer's emerald cost becomes currency; multiplier 0; result untouched. */
    private TestResult test_sell_offer_rewritten_to_currency() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, moneyTable(1L), syntheticLookup(), null);

        TestResult r = assertTrue("First process must rewrite the offer", changed);
        if (!r.passed()) return r;
        MerchantOffer rewritten = offers.get(0);
        r = assertTrue("Cost A must be currency", isMoney(rewritten.getBaseCostA()));
        if (!r.passed()) return r;
        // iron market 200 raw × count 1 × sell margin 1.2 = 240 raw
        r = assertEquals("Cost must equal market price × sell margin (240 raw)",
                240L, rawValue(rewritten.getBaseCostA(), rewritten.getCostB()));
        if (!r.passed()) return r;
        r = assertEquals("Money-cost offer neutralizes discounts", 0.0f, rewritten.getPriceMultiplier());
        if (!r.passed()) return r;
        r = assertEquals("Result stays the sold item", Items.IRON_INGOT, rewritten.getResult().getItem());
        if (!r.passed()) return r;
        r = assertEquals("Entry tracks the table version", 1L, entry.pricedVersion());
        if (!r.passed()) return r;

        return pass("Sell offer rewritten to currency costs with multiplier 0");
    }

    /** A buy offer's emerald result becomes currency; item costs + multiplier preserved. */
    private TestResult test_buy_offer_rewritten_result() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(buyCoalOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);

        MerchantOffer rewritten = offers.get(0);
        TestResult r = assertTrue("Result must be currency", isMoney(rewritten.getResult()));
        if (!r.passed()) return r;
        // coal 100 raw × 15 × buy margin 0.8 = 1200 raw → 12 × money (100 raw),
        // the largest exact single-denomination fit.
        r = assertEquals("Payout must be the exact buy-margin value (1200 raw)",
                1200L, rawValue(rewritten.getResult()));
        if (!r.passed()) return r;
        r = assertEquals("Item cost side untouched", Items.COAL, rewritten.getBaseCostA().getItem());
        if (!r.passed()) return r;
        r = assertEquals("Item cost count untouched", 15, rewritten.getBaseCostA().getCount());
        if (!r.passed()) return r;
        r = assertEquals("Buy offer keeps its original priceMultiplier",
                0.05f, rewritten.getPriceMultiplier());
        if (!r.passed()) return r;

        return pass("Buy offer rewritten to a currency payout, item side preserved");
    }

    /** Processing twice with the same table version must be a no-op the second time. */
    private TestResult test_idempotent_same_version() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();
        VillagerTradePriceTable table = moneyTable(1L);

        boolean first = VillagerTradeRewriter.processOffers(offers, entry, table, syntheticLookup(), null);
        MerchantOffer afterFirst = offers.get(0);
        boolean second = VillagerTradeRewriter.processOffers(offers, entry, table, syntheticLookup(), null);

        TestResult r = assertTrue("First process rewrites", first);
        if (!r.passed()) return r;
        r = assertFalse("Second process with the same version is a no-op", second);
        if (!r.passed()) return r;
        r = assertTrue("Offer instance unchanged by the no-op", afterFirst == offers.get(0));
        if (!r.passed()) return r;

        return pass("Rewrite is idempotent for the same table version");
    }

    /** A version bump must reprice from the ORIGINAL emerald offer, not the money offer. */
    private TestResult test_version_bump_reprices_from_original() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);

        // New table version, iron now 1000 raw → 1000 × 1.2 = 1200 raw, which
        // the single-denomination fitter represents exactly (12 × money
        // [100 raw]) — chosen so the assertion is not affected by best-fit
        // rounding on values no denomination hits exactly.
        ToLongFunction<ItemStack> risen = stack -> stack.is(Items.IRON_INGOT) ? 1000L : 0L;
        boolean changed = VillagerTradeRewriter.processOffers(offers, entry, moneyTable(2L), risen, null);

        TestResult r = assertTrue("Version bump must reprice", changed);
        if (!r.passed()) return r;
        MerchantOffer rewritten = offers.get(0);
        r = assertEquals("Repriced cost must reflect the new market price (1200 raw)",
                1200L, rawValue(rewritten.getBaseCostA(), rewritten.getCostB()));
        if (!r.passed()) return r;
        r = assertEquals("Result still the original sold item", Items.IRON_INGOT,
                rewritten.getResult().getItem());
        if (!r.passed()) return r;
        r = assertEquals("Entry tracks the new version", 2L, entry.pricedVersion());
        if (!r.passed()) return r;

        return pass("Version bump reprices from the stored original offer");
    }

    /** New tail offers (villager level-up) are snapshot and repriced immediately. */
    private TestResult test_tail_append_after_level_up() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();
        VillagerTradePriceTable table = moneyTable(1L);

        VillagerTradeRewriter.processOffers(offers, entry, table, syntheticLookup(), null);

        // Simulated level-up: vanilla appends a new emerald-form offer.
        offers.add(buyCoalOffer());
        boolean changed = VillagerTradeRewriter.processOffers(offers, entry, table, syntheticLookup(), null);

        TestResult r = assertTrue("Tail append must trigger a rewrite despite the same version", changed);
        if (!r.passed()) return r;
        r = assertEquals("Entry now tracks both offers", 2, entry.size());
        if (!r.passed()) return r;
        r = assertTrue("New tail offer must be rewritten too", isMoney(offers.get(1).getResult()));
        if (!r.passed()) return r;
        r = assertTrue("Existing offer stays rewritten", isMoney(offers.get(0).getBaseCostA()));
        if (!r.passed()) return r;

        return pass("Level-up tail offers are snapshot and repriced on the next interaction");
    }

    /** Enchanted-book style offer: money goes into the emerald slot, the book cost stays. */
    private TestResult test_book_offer_keeps_item_cost_slot() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 10),
                Optional.of(new ItemCost(Items.BOOK, 1)),
                new ItemStack(Items.ENCHANTED_BOOK), 0, 12, 5, 0.2f, 0));
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);

        MerchantOffer rewritten = offers.get(0);
        TestResult r = assertTrue("Emerald cost slot must hold currency now", isMoney(rewritten.getBaseCostA()));
        if (!r.passed()) return r;
        r = assertEquals("Book cost slot must be preserved", Items.BOOK, rewritten.getCostB().getItem());
        if (!r.passed()) return r;
        // Enchanted-book market: 1000 raw × 1.2 = 1200 raw, one free slot →
        // exact single-denomination fit 12 × money (100 raw).
        r = assertEquals("Money fits the single free slot (1200 raw, single type)",
                1200L, rawValue(rewritten.getBaseCostA()));
        if (!r.passed()) return r;
        r = assertEquals("Result unchanged", Items.ENCHANTED_BOOK, rewritten.getResult().getItem());
        if (!r.passed()) return r;

        return pass("Second item cost slot (book) is preserved through the rewrite");
    }

    /** Treasure-map style offer: costA emeralds, costB compass — compass stays put. */
    private TestResult test_map_offer_keeps_compass_cost() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 13),
                Optional.of(new ItemCost(Items.COMPASS, 1)),
                new ItemStack(Items.MAP), 0, 12, 5, 0.2f, 0));
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);

        MerchantOffer rewritten = offers.get(0);
        TestResult r = assertTrue("Emerald slot must hold currency", isMoney(rewritten.getBaseCostA()));
        if (!r.passed()) return r;
        r = assertEquals("Compass cost preserved", Items.COMPASS, rewritten.getCostB().getItem());
        if (!r.passed()) return r;

        return pass("Treasure-map compass cost slot survives the rewrite");
    }

    /** Offers for items without a market keep their vanilla emerald form untouched. */
    private TestResult test_no_market_offer_stays_emerald() {
        MerchantOffers offers = new MerchantOffers();
        MerchantOffer vanilla = sellIronOffer();
        offers.add(vanilla);
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        // No market for iron in this lookup → the offer must stay untouched.
        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, moneyTable(1L), stack -> 0L, null);

        TestResult r = assertFalse("Nothing was rewritten", changed);
        if (!r.passed()) return r;
        r = assertTrue("Live offer instance untouched", offers.get(0) == vanilla);
        if (!r.passed()) return r;
        r = assertTrue("Offer still costs emeralds", offers.get(0).getBaseCostA().is(Items.EMERALD));
        if (!r.passed()) return r;
        r = assertEquals("Snapshot is still tracked for a later market listing", 1, entry.size());
        if (!r.passed()) return r;
        r = assertFalse("Snapshot is not a pass-through marker", entry.get(0).isPassthrough());
        if (!r.passed()) return r;

        return pass("Unlisted items keep their vanilla emerald trades");
    }

    /**
     * A rewritten offer whose market disappears must be RESTORED to its original
     * emerald form on the next reprice — and convert again once re-listed.
     */
    private TestResult test_market_removed_restores_emerald() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        // v1: iron is listed → currency form.
        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);
        TestResult r = assertTrue("Offer rewritten while the market exists", isMoney(offers.get(0).getBaseCostA()));
        if (!r.passed()) return r;

        // Player uses the offer once while it is in currency form.
        offers.get(0).increaseUses();

        // v2: iron market deleted → offer must return to the emerald original.
        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, moneyTable(2L), stack -> 0L, null);
        r = assertTrue("Market removal must change the offer", changed);
        if (!r.passed()) return r;
        r = assertTrue("Offer restored to emerald cost", offers.get(0).getBaseCostA().is(Items.EMERALD));
        if (!r.passed()) return r;
        r = assertEquals("Original emerald count restored", 5, offers.get(0).getBaseCostA().getCount());
        if (!r.passed()) return r;
        r = assertEquals("Live uses carried through the restore", 1, offers.get(0).getUses());
        if (!r.passed()) return r;
        r = assertFalse("Snapshot kept in the sidecar (not converted to pass-through)",
                entry.get(0).isPassthrough());
        if (!r.passed()) return r;

        // v3: market re-created → the kept snapshot converts the offer again.
        changed = VillagerTradeRewriter.processOffers(offers, entry, moneyTable(3L), syntheticLookup(), null);
        r = assertTrue("Re-listing must rewrite again", changed);
        if (!r.passed()) return r;
        r = assertTrue("Offer back in currency form", isMoney(offers.get(0).getBaseCostA()));
        if (!r.passed()) return r;
        r = assertEquals("Uses still preserved", 1, offers.get(0).getUses());
        if (!r.passed()) return r;

        return pass("Market removal restores the emerald original; re-listing converts again");
    }

    /** An untouched (unlisted) offer converts to currency once its market appears. */
    private TestResult test_market_created_later_converts() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        // v1: no iron market → snapshot taken, offer left in emerald form.
        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), stack -> 0L, null);
        TestResult r = assertTrue("Offer still emerald before the market exists",
                offers.get(0).getBaseCostA().is(Items.EMERALD));
        if (!r.passed()) return r;

        // v2: iron market created → offer converts on the next version bump.
        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, moneyTable(2L), syntheticLookup(), null);
        r = assertTrue("New market must trigger the rewrite", changed);
        if (!r.passed()) return r;
        r = assertTrue("Offer now in currency form", isMoney(offers.get(0).getBaseCostA()));
        if (!r.passed()) return r;
        // iron 200 raw × 1.2 = 240 raw
        r = assertEquals("Priced from the new market (240 raw)",
                240L, rawValue(offers.get(0).getBaseCostA(), offers.get(0).getCostB()));
        if (!r.passed()) return r;

        return pass("Items listed after the snapshot convert on the next reprice");
    }

    /** Live uses survive both reprice and restore; maxUses comes from the original. */
    private TestResult test_partially_used_offer_preserved() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);

        // Player trades three times on the rewritten offer.
        offers.get(0).increaseUses();
        offers.get(0).increaseUses();
        offers.get(0).increaseUses();

        // Reprice at a newer version → uses must carry over.
        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(2L), syntheticLookup(), null);
        TestResult r = assertEquals("Uses carried through the reprice", 3, offers.get(0).getUses());
        if (!r.passed()) return r;
        r = assertEquals("MaxUses restored from the original", 16, offers.get(0).getMaxUses());
        if (!r.passed()) return r;

        // Restore → uses still carried over, emerald cost back.
        VillagerTradeRewriter.restoreAll(offers, entry);
        r = assertEquals("Uses carried through the restore", 3, offers.get(0).getUses());
        if (!r.passed()) return r;
        r = assertTrue("Cost is emerald again", offers.get(0).getBaseCostA().is(Items.EMERALD));
        if (!r.passed()) return r;

        return pass("Partially used offers stay partially used through reprice and restore");
    }

    /** Full restore returns the exact emerald-form offers. */
    private TestResult test_restore_on_disabled() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        offers.add(buyCoalOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);
        VillagerTradeRewriter.restoreAll(offers, entry);

        MerchantOffer sell = offers.get(0);
        TestResult r = assertTrue("Sell cost restored to emeralds", sell.getBaseCostA().is(Items.EMERALD));
        if (!r.passed()) return r;
        r = assertEquals("Emerald count restored", 5, sell.getBaseCostA().getCount());
        if (!r.passed()) return r;
        r = assertEquals("Original priceMultiplier restored", 0.05f, sell.getPriceMultiplier());
        if (!r.passed()) return r;

        MerchantOffer buy = offers.get(1);
        r = assertTrue("Buy result restored to emeralds", buy.getResult().is(Items.EMERALD));
        if (!r.passed()) return r;
        r = assertEquals("Buy item cost unchanged", Items.COAL, buy.getBaseCostA().getItem());
        if (!r.passed()) return r;

        return pass("Disabled feature restores the exact emerald-form offers");
    }

    /** Non-emerald offers, currency-trading offers and emerald↔emerald offers pass through. */
    private TestResult test_passthrough_classification() {
        ItemStack currency = moneyCurrency();

        // No emerald side at all (modded trade): wheat → bread
        MerchantOffer noEmerald = new MerchantOffer(new ItemCost(Items.WHEAT, 3), Optional.empty(),
                new ItemStack(Items.BREAD), 0, 16, 1, 0.05f, 0);
        TestResult r = assertEquals("No emerald side → PASS",
                VillagerTradeRewriter.OfferKind.PASS,
                VillagerTradeRewriter.classify(noEmerald, currency));
        if (!r.passed()) return r;

        // Offer already trades the currency itself
        MerchantOffer currencyOffer = new MerchantOffer(
                new ItemCost(currency.getItem(), 2), Optional.empty(),
                new ItemStack(Items.IRON_INGOT), 0, 16, 1, 0.05f, 0);
        r = assertEquals("Currency on a cost side → PASS",
                VillagerTradeRewriter.OfferKind.PASS,
                VillagerTradeRewriter.classify(currencyOffer, currency));
        if (!r.passed()) return r;

        // Emeralds on both sides
        MerchantOffer emeraldBoth = new MerchantOffer(new ItemCost(Items.EMERALD, 4), Optional.empty(),
                new ItemStack(Items.EMERALD, 5), 0, 16, 1, 0.05f, 0);
        r = assertEquals("Emeralds on both sides → PASS",
                VillagerTradeRewriter.OfferKind.PASS,
                VillagerTradeRewriter.classify(emeraldBoth, currency));
        if (!r.passed()) return r;

        // Currency configured as emerald → everything passes through
        r = assertEquals("Emerald currency → PASS",
                VillagerTradeRewriter.OfferKind.PASS,
                VillagerTradeRewriter.classify(sellIronOffer(), new ItemStack(Items.EMERALD)));
        if (!r.passed()) return r;

        // Sanity: the standard cases still classify correctly
        r = assertEquals("Emerald cost → VILLAGER_SELLS",
                VillagerTradeRewriter.OfferKind.VILLAGER_SELLS,
                VillagerTradeRewriter.classify(sellIronOffer(), currency));
        if (!r.passed()) return r;
        r = assertEquals("Emerald result → VILLAGER_BUYS",
                VillagerTradeRewriter.OfferKind.VILLAGER_BUYS,
                VillagerTradeRewriter.classify(buyCoalOffer(), currency));
        if (!r.passed()) return r;

        // Pass-through offers get marker entries that keep index alignment.
        MerchantOffers offers = new MerchantOffers();
        offers.add(noEmerald);
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();
        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);
        r = assertTrue("Pass-through offer keeps a marker at its index", entry.get(0).isPassthrough());
        if (!r.passed()) return r;
        r = assertTrue("Pass-through live offer untouched", offers.get(0) == noEmerald);
        if (!r.passed()) return r;
        r = assertFalse("Rewritten offer stores its original", entry.get(1).isPassthrough());
        if (!r.passed()) return r;

        return pass("Pass-through cases classified and index alignment preserved");
    }

    /** The rewritten ItemCost must accept a plain currency stack as payment. */
    private TestResult test_item_cost_accepts_plain_currency() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);

        MerchantOffer rewritten = offers.get(0);
        ItemCost costA = rewritten.getItemCostA();
        ItemStack payment = new ItemStack(rewritten.getBaseCostA().getItem(), costA.count());

        TestResult r = assertTrue("ItemCost.test must accept a plain stack of the currency item",
                costA.test(payment));
        if (!r.passed()) return r;

        ItemStack paymentB = rewritten.getCostB().isEmpty() ? ItemStack.EMPTY
                : new ItemStack(rewritten.getCostB().getItem(), rewritten.getCostB().getCount());
        r = assertTrue("satisfiedBy must accept plain currency stacks",
                rewritten.satisfiedBy(payment, paymentB));
        if (!r.passed()) return r;

        return pass("Players can pay rewritten offers with plain currency stacks");
    }

    /** The clamp callback fires once per offer index, not on every reprice. */
    private TestResult test_clamp_warns_once_per_offer() {
        // Unstackable currency: diamond market 6400 raw × 1.2 = 7680 raw = ~77 items
        // into 2 slots of max stack 1 → guaranteed clamp.
        VillagerTradePriceTable v1 = table(1L, true, new ItemStack(Items.IRON_SWORD), Map.of());
        VillagerTradePriceTable v2 = table(2L, true, new ItemStack(Items.IRON_SWORD), Map.of());
        ToLongFunction<ItemStack> diamondMarket = stack -> stack.is(Items.DIAMOND) ? 6400L : 0L;
        MerchantOffers offers = new MerchantOffers();
        offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 64), Optional.empty(),
                new ItemStack(Items.DIAMOND), 0, 16, 2, 0.05f, 0));
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        AtomicInteger clampCount = new AtomicInteger();
        VillagerTradeRewriter.processOffers(offers, entry, v1, diamondMarket, i -> clampCount.incrementAndGet());
        TestResult r = assertEquals("First clamped reprice fires the callback", 1, clampCount.get());
        if (!r.passed()) return r;

        VillagerTradeRewriter.processOffers(offers, entry, v2, diamondMarket, i -> clampCount.incrementAndGet());
        r = assertEquals("Repeated clamps on the same offer stay silent", 1, clampCount.get());
        if (!r.passed()) return r;
        r = assertTrue("Clamp flag persisted in the entry", entry.isClampFlagged(0));
        if (!r.passed()) return r;

        return pass("Clamp warning fires once per villager offer index");
    }

    /** Production price lookup resolves stacks through the BankSystem ItemID registry. */
    private TestResult test_table_lookup_resolves_item_ids() {
        // Register (or resolve) the iron ingot ItemID on the master.
        ItemID ironID = ItemID.getOrRegisterFromItemStackServerSide_direct(new ItemStack(Items.IRON_INGOT));
        TestResult r = assertTrue("Iron ItemID must be registered", ironID.isValid());
        if (!r.passed()) return r;

        Map<Short, Long> prices = new HashMap<>();
        prices.put(ironID.getShort(), 200L);
        VillagerTradePriceTable table = table(1L, true, moneyCurrency(), prices);
        ToLongFunction<ItemStack> lookup = VillagerTradeRewriter.tableLookup(table);

        r = assertEquals("Registered item resolves to its table price",
                200L, lookup.applyAsLong(new ItemStack(Items.IRON_INGOT)));
        if (!r.passed()) return r;

        // A stack that was never registered as an ItemID must resolve to 0.
        ItemStack unregistered = new ItemStack(Items.PAPER);
        CompoundTag marker = new CompoundTag();
        marker.putString("stockmarket_villager_test", UUID.randomUUID().toString());
        unregistered.set(DataComponents.CUSTOM_DATA, CustomData.of(marker));
        r = assertEquals("Unregistered item resolves to 0 (no market)",
                0L, lookup.applyAsLong(unregistered));
        if (!r.passed()) return r;

        r = assertEquals("Empty stack resolves to 0", 0L, lookup.applyAsLong(ItemStack.EMPTY));
        if (!r.passed()) return r;

        return pass("tableLookup resolves ItemIDs and falls back to 0 for unknown items");
    }

    // ========================================================================
    // REPLACE_EMERALDS_FOR_UNLISTED
    // ========================================================================

    /** Option off: an emerald market alone must not convert unlisted offers. */
    private TestResult test_emerald_replace_off_unchanged() {
        MerchantOffers offers = new MerchantOffers();
        MerchantOffer vanilla = sellIronOffer();
        offers.add(vanilla);
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, emeraldReplaceTable(1L, false), emeraldOnlyLookup(), null);

        TestResult r = assertFalse("Nothing rewritten with the option off", changed);
        if (!r.passed()) return r;
        r = assertTrue("Live offer instance untouched", offers.get(0) == vanilla);
        if (!r.passed()) return r;

        return pass("Option off keeps unlisted offers in emerald form");
    }

    /** Option on + emerald market: unlisted offers convert without margins (T-243). */
    private TestResult test_emerald_replace_converts_unlisted() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        offers.add(buyCoalOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, emeraldReplaceTable(1L, true), emeraldOnlyLookup(), null);

        TestResult r = assertTrue("Unlisted offers must be converted", changed);
        if (!r.passed()) return r;
        MerchantOffer sell = offers.get(0);
        r = assertTrue("Sell cost is currency", isMoney(sell.getBaseCostA()));
        if (!r.passed()) return r;
        // 5 emeralds × 100 raw = 500 raw, no sell margin
        r = assertEquals("Sell cost = emeralds × emerald price, no margin (500 raw)",
                500L, rawValue(sell.getBaseCostA(), sell.getCostB()));
        if (!r.passed()) return r;
        r = assertEquals("Converted sell offer keeps its priceMultiplier (discounts capped later)",
                0.05f, sell.getPriceMultiplier());
        if (!r.passed()) return r;

        MerchantOffer buy = offers.get(1);
        r = assertTrue("Buy result is currency", isMoney(buy.getResult()));
        if (!r.passed()) return r;
        // 1 emerald × 100 raw = 100 raw, no buy margin
        r = assertEquals("Payout = emeralds × emerald price, no margin (100 raw)",
                100L, rawValue(buy.getResult()));
        if (!r.passed()) return r;
        r = assertEquals("Converted buy offer keeps its priceMultiplier", 0.05f, buy.getPriceMultiplier());
        if (!r.passed()) return r;
        r = assertTrue("Converted offers are tracked as rewritten",
                entry.get(0).isRewritten() && entry.get(1).isRewritten());
        if (!r.passed()) return r;

        return pass("Unlisted offers converted via the emerald market without margins");
    }

    /** Option on but no emerald market: unlisted offers stay emerald. */
    private TestResult test_emerald_replace_no_emerald_market_unchanged() {
        MerchantOffers offers = new MerchantOffers();
        MerchantOffer vanilla = sellIronOffer();
        offers.add(vanilla);
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, emeraldReplaceTable(1L, true), stack -> 0L, null);

        TestResult r = assertFalse("Nothing rewritten without an emerald market", changed);
        if (!r.passed()) return r;
        r = assertTrue("Live offer instance untouched", offers.get(0) == vanilla);
        if (!r.passed()) return r;

        return pass("No emerald market keeps unlisted offers in emerald form");
    }

    /** Option on: a listed item is still priced from its own market (market wins). */
    private TestResult test_emerald_replace_listed_item_uses_market() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();
        ToLongFunction<ItemStack> ironAndEmerald = stack -> stack.is(Items.IRON_INGOT) ? 200L
                : stack.is(Items.EMERALD) ? 100L : 0L;

        VillagerTradeRewriter.processOffers(offers, entry, emeraldReplaceTable(1L, true), ironAndEmerald, null);

        // iron 200 raw × 1.2 = 240 raw (the emerald path would give 500 raw)
        TestResult r = assertEquals("Listed item priced from its own market (240 raw)",
                240L, rawValue(offers.get(0).getBaseCostA(), offers.get(0).getCostB()));
        if (!r.passed()) return r;

        return pass("Market price of the traded item wins over the emerald conversion");
    }

    /** Converted offers are restored when the option is turned off, and via restoreAll. */
    private TestResult test_emerald_replace_toggle_off_restores() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        VillagerTradeRewriter.processOffers(offers, entry, emeraldReplaceTable(1L, true), emeraldOnlyLookup(), null);
        offers.get(0).increaseUses();

        // v2: option switched off → offer returns to the emerald original.
        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, emeraldReplaceTable(2L, false), emeraldOnlyLookup(), null);
        TestResult r = assertTrue("Turning the option off must change the offer", changed);
        if (!r.passed()) return r;
        r = assertTrue("Offer restored to emerald cost", offers.get(0).getBaseCostA().is(Items.EMERALD));
        if (!r.passed()) return r;
        r = assertEquals("Original emerald count restored", 5, offers.get(0).getBaseCostA().getCount());
        if (!r.passed()) return r;
        r = assertEquals("Live uses carried through the restore", 1, offers.get(0).getUses());
        if (!r.passed()) return r;

        // v3: option on again → converts; then the full restore (feature disabled) path.
        VillagerTradeRewriter.processOffers(offers, entry, emeraldReplaceTable(3L, true), emeraldOnlyLookup(), null);
        r = assertTrue("Re-enabled option converts again", isMoney(offers.get(0).getBaseCostA()));
        if (!r.passed()) return r;
        VillagerTradeRewriter.restoreAll(offers, entry);
        r = assertTrue("restoreAll returns the converted offer to emeralds",
                offers.get(0).getBaseCostA().is(Items.EMERALD));
        if (!r.passed()) return r;
        r = assertEquals("Original priceMultiplier restored", 0.05f, offers.get(0).getPriceMultiplier());
        if (!r.passed()) return r;

        return pass("Emerald-converted offers restore on option-off and on full restore");
    }

    // ========================================================================
    // USE_PRESET_PRICES_FOR_VILLAGERS (T-243)
    // ========================================================================

    /**
     * Preset prices on: an unlisted item is priced from its rounded preset price,
     * even though an emerald market exists and the item has no market.
     */
    private TestResult test_preset_prices_price_unlisted_item() {
        ItemID ironID = ItemID.getOrRegisterFromItemStackServerSide_direct(new ItemStack(Items.IRON_INGOT));
        TestResult r = assertTrue("Iron ItemID must be registered", ironID.isValid());
        if (!r.passed()) return r;
        Map<Short, Long> presets = new HashMap<>();
        presets.put(ironID.getShort(), 257L); // preset 2.57 → rounded 2.60

        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer()); // 5 emeralds → 1 iron
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, presetTable(1L, presets), emeraldOnlyLookup(), null);

        r = assertTrue("Unlisted iron offer must be converted", changed);
        if (!r.passed()) return r;
        MerchantOffer sell = offers.get(0);
        r = assertTrue("Sell cost is currency", isMoney(sell.getBaseCostA()));
        if (!r.passed()) return r;
        // 1 iron × rounded preset 260 raw; the emerald path would give 500 raw
        r = assertEquals("Sell cost = rounded preset price, no margin (260 raw)",
                260L, rawValue(sell.getBaseCostA(), sell.getCostB()));
        if (!r.passed()) return r;

        return pass("Preset prices price unlisted items instead of the emerald price");
    }

    /**
     * Preset prices on (SM-308): an item without a preset price falls back to the
     * rounded emerald price and is flagged no-discount; without an emerald market
     * it stays in emeralds.
     */
    private TestResult test_preset_prices_missing_preset_uses_emerald_price() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        offers.add(buyCoalOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();

        // Empty preset map: neither iron nor coal has a preset price.
        boolean changed = VillagerTradeRewriter.processOffers(
                offers, entry, presetTable(1L, Map.of()), emeraldOnlyLookup(), null);

        TestResult r = assertTrue("Offers without a preset price must be converted", changed);
        if (!r.passed()) return r;
        MerchantOffer sell = offers.get(0);
        r = assertTrue("Sell cost is currency", isMoney(sell.getBaseCostA()));
        if (!r.passed()) return r;
        // 5 emeralds × 100 raw = 500 raw, no margin
        r = assertEquals("Sell cost = emeralds × emerald price (500 raw)",
                500L, rawValue(sell.getBaseCostA(), sell.getCostB()));
        if (!r.passed()) return r;
        MerchantOffer buy = offers.get(1);
        r = assertTrue("Buy result is currency", isMoney(buy.getResult()));
        if (!r.passed()) return r;
        r = assertEquals("Payout = emeralds × emerald price (100 raw)", 100L, rawValue(buy.getResult()));
        if (!r.passed()) return r;
        r = assertTrue("Fallback offers are flagged no-discount",
                entry.get(0).isNoDiscount() && entry.get(1).isNoDiscount());
        if (!r.passed()) return r;

        // Same offers with preset prices off: converted too, but not flagged.
        VillagerTradeRewriter.processOffers(offers, entry, emeraldReplaceTable(2L, true), emeraldOnlyLookup(), null);
        r = assertTrue("Preset prices off: no no-discount flag",
                !entry.get(0).isNoDiscount() && !entry.get(1).isNoDiscount());
        if (!r.passed()) return r;

        // No emerald market: the offers stay in emeralds.
        MerchantOffers emeraldOffers = new MerchantOffers();
        MerchantOffer vanilla = sellIronOffer();
        emeraldOffers.add(vanilla);
        VillagerTradeData.VillagerEntry emeraldEntry = new VillagerTradeData.VillagerEntry();
        changed = VillagerTradeRewriter.processOffers(
                emeraldOffers, emeraldEntry, presetTable(1L, Map.of()), stack -> 0L, null);
        r = assertFalse("Nothing converted without an emerald market", changed);
        if (!r.passed()) return r;
        r = assertTrue("Offer untouched (emerald)", emeraldOffers.get(0) == vanilla);
        if (!r.passed()) return r;

        return pass("Items without a preset price use the emerald price with no discount");
    }

    /**
     * capDiscounts (SM-308): a no-discount offer loses every discount but keeps a
     * price increase; a normal rewritten offer is still capped at 20%; an offer
     * in emerald form keeps its vanilla discount.
     */
    private TestResult test_cap_discounts_no_discount_flag() {
        MerchantOffers offers = new MerchantOffers();
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();
        for (int i = 0; i < 4; i++) {
            // 10 money → 1 iron, demand 0: the 20% cap is 2 items.
            offers.add(new MerchantOffer(new ItemCost(moneyCurrency().getItem(), 10), Optional.empty(),
                    new ItemStack(Items.IRON_INGOT), 0, 16, 2, 0.05f, 0));
            entry.append(new VillagerTradeData.OriginalOffer(sellIronOffer(), i != 3));
        }
        entry.get(0).setNoDiscount(true);
        entry.get(1).setNoDiscount(true);
        offers.get(0).setSpecialPriceDiff(-5); // flagged, discounted
        offers.get(1).setSpecialPriceDiff(3);  // flagged, bad reputation
        offers.get(2).setSpecialPriceDiff(-5); // not flagged
        offers.get(3).setSpecialPriceDiff(-5); // emerald form (not rewritten)

        VillagerTradeRewriter.capDiscounts(offers, entry);

        TestResult r = assertEquals("Flagged offer has no discount", 0, offers.get(0).getSpecialPriceDiff());
        if (!r.passed()) return r;
        r = assertEquals("Flagged offer keeps a price increase", 3, offers.get(1).getSpecialPriceDiff());
        if (!r.passed()) return r;
        r = assertEquals("Unflagged offer capped at 20% (2 of 10)", -2, offers.get(2).getSpecialPriceDiff());
        if (!r.passed()) return r;
        r = assertEquals("Emerald-form offer keeps its vanilla discount", -5, offers.get(3).getSpecialPriceDiff());
        if (!r.passed()) return r;

        return pass("No-discount offers lose every discount, others are capped at 20%");
    }

    /**
     * Villagers have no market impact: converting offers and paying a converted
     * offer must not place orders, change the net player flow or move the price
     * of the market used as reference (a scratch market stands in for the
     * emerald market).
     */
    private TestResult test_converted_trade_no_market_impact() {
        if (backend == null) {
            return fail("VillagerTradeRewriteTestSuite requires the master backend");
        }
        TestFixture fixture = new TestFixture("VillagerTradeRewrite");
        fixture.setBackend(backend);
        try {
            IServerMarket market = fixture.createMarket("emerald_standin");
            long priceBefore = market.getCurrentMarketPrice();
            long flowBefore = market.getNetPlayerItemFlow();
            int ordersBefore = market.getLimitOrders().size();
            TestResult r = assertTrue("Scratch market has a price", priceBefore > 0);
            if (!r.passed()) return r;

            ToLongFunction<ItemStack> lookup = stack -> stack.is(Items.EMERALD) ? market.getCurrentMarketPrice() : 0L;
            MerchantOffers offers = new MerchantOffers();
            offers.add(sellIronOffer());
            offers.add(buyCoalOffer());
            VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();
            VillagerTradeRewriter.processOffers(offers, entry, emeraldReplaceTable(1L, true), lookup, null);

            // Pay the converted sell offer the way the trade menu does.
            MerchantOffer sell = offers.get(0);
            r = assertTrue("Sell offer converted to money", isMoney(sell.getBaseCostA()));
            if (!r.passed()) return r;
            ItemStack payment = sell.getCostA().copy();
            r = assertTrue("Payment satisfies the offer", MoneyPayment.satisfied(sell, payment, ItemStack.EMPTY));
            if (!r.passed()) return r;
            MoneyPayment.consume(sell, payment, ItemStack.EMPTY);

            r = assertEquals("No orders placed", ordersBefore, market.getLimitOrders().size());
            if (!r.passed()) return r;
            r = assertEquals("Net player flow unchanged", flowBefore, market.getNetPlayerItemFlow());
            if (!r.passed()) return r;
            r = assertEquals("Market price unchanged", priceBefore, market.getCurrentMarketPrice());
            if (!r.passed()) return r;

            return pass("Converted villager trades leave the market untouched");
        } finally {
            fixture.cleanup();
        }
    }

    /** SM-554: after a job change the new trades are priced and restored, never the old ones; level-up and restock keep them. */
    private TestResult test_regenerated_offers() {
        MerchantOffers offers = new MerchantOffers();
        offers.add(sellIronOffer());
        VillagerTradeData.VillagerEntry entry = new VillagerTradeData.VillagerEntry();
        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(1L), syntheticLookup(), null);

        offers.get(0).increaseUses(); // restock and demand change in place
        offers.get(0).updateDemand();
        offers.add(buyCoalOffer()); // level-up
        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(2L), syntheticLookup(), null);
        TestResult r = assertTrue("level-up and restock keep the first original",
                entry.get(0).offer().getResult().is(Items.IRON_INGOT) && entry.get(0).isRewritten());
        if (!r.passed()) return r;

        offers.clear(); // job change: a new list in emerald form
        offers.add(buyCoalOffer());
        VillagerTradeRewriter.processOffers(offers, entry, moneyTable(2L), syntheticLookup(), null);
        r = assertTrue("same table version: the new trade is priced, got " + offers.get(0).getResult(),
                offers.get(0).getBaseCostA().is(Items.COAL) && isMoney(offers.get(0).getResult()));
        if (!r.passed()) return r;

        offers.set(0, sellIronOffer()); // another job change, then the feature goes off
        VillagerTradeRewriter.restoreAll(offers, entry);
        return assertTrue("switching off leaves the new trade alone", offers.get(0).getResult().is(Items.IRON_INGOT));
    }

    /** SM-554: the real hooks: zombification and cure move the entry, an unload keeps it, death removes it. */
    private TestResult test_conversion_and_death() {
        MinecraftServer server = getServer();
        if (server == null) return skip("no server instances");
        // The test worlds are peaceful, and since 26.2 no zombie villager can be created there. No tick runs in between.
        Difficulty before = server.overworld().getDifficulty();
        server.setDifficulty(Difficulty.EASY, true);
        try {
            return checkConversionAndDeath(server);
        } finally {
            server.setDifficulty(before, true);
        }
    }

    /** The checks of {@link #test_conversion_and_death()}; needs a difficulty other than peaceful. */
    private TestResult checkConversionAndDeath(MinecraftServer server) {
        if (backend == null || backend.VILLAGER_TRADE_MANAGER == null) return skip("no server instances");
        if (server.getPlayerList().getPlayers().isEmpty()) return skip("no player online");
        ServerPlayer player = server.getPlayerList().getPlayers().get(0);
        VillagerTradeData data = backend.VILLAGER_TRADE_MANAGER.getSavedData(server);
        //Villager villager = EntityType.VILLAGER.create(player.level()); // mc<=1.21.1
        Villager villager = EntityType.VILLAGER.create(player.level(), net.minecraft.world.entity.EntitySpawnReason.LOAD); // mc>=1.21.2 mc<=26.1
        //Villager villager = net.minecraft.world.entity.EntityTypes.VILLAGER.create(player.level(), net.minecraft.world.entity.EntitySpawnReason.LOAD); // mc>=26.2
        if (villager == null) return fail("could not create a villager");
        villager.setPos(player.getX(), player.getY(), player.getZ());
        data.getOrCreateEntry(villager.getUUID(), 0L);
        //var zombie = villager.convertTo(EntityType.ZOMBIE_VILLAGER, false); // mc<=1.21.1
        var zombie = villager.convertTo(EntityType.ZOMBIE_VILLAGER, net.minecraft.world.entity.ConversionParams.single(villager, false, false), z -> {}); // mc>=1.21.2 mc<=26.1
        //var zombie = villager.convertTo(net.minecraft.world.entity.EntityTypes.ZOMBIE_VILLAGER, net.minecraft.world.entity.ConversionParams.single(villager, false, false), z -> {}); // mc>=26.2
        if (zombie == null) return fail("no zombie villager");
        net.minecraft.world.entity.Mob cured = null;
        try {
            TestResult r = assertTrue("zombification moves the entry",
                    data.getEntry(villager.getUUID()) == null && data.getEntry(zombie.getUUID()) != null);
            if (!r.passed()) return r;
            //cured = zombie.convertTo(EntityType.VILLAGER, false); // mc<=1.21.1
            cured = zombie.convertTo(EntityType.VILLAGER, net.minecraft.world.entity.ConversionParams.single(zombie, false, false), v -> {}); // mc>=1.21.2 mc<=26.1
            //cured = zombie.convertTo(net.minecraft.world.entity.EntityTypes.VILLAGER, net.minecraft.world.entity.ConversionParams.single(zombie, false, false), v -> {}); // mc>=26.2
            if (cured == null) return fail("no cured villager");
            r = assertTrue("the cure moves the entry back",
                    data.getEntry(zombie.getUUID()) == null && data.getEntry(cured.getUUID()) != null);
            if (!r.passed()) return r;
            cured.remove(net.minecraft.world.entity.Entity.RemovalReason.UNLOADED_TO_CHUNK);
            r = assertNotNull("an unload keeps the entry", data.getEntry(cured.getUUID()));
            if (!r.passed()) return r;
            cured.remove(net.minecraft.world.entity.Entity.RemovalReason.KILLED);
            return assertNull("death removes the entry", data.getEntry(cured.getUUID()));
        } finally {
            zombie.discard();
            data.removeEntry(villager.getUUID());
            data.removeEntry(zombie.getUUID());
            if (cured != null) {
                cured.discard();
                data.removeEntry(cured.getUUID());
            }
        }
    }

    /** SM-554: an entry not seen for far more than 100 in-game days survives save and load. */
    private TestResult test_sidecar_keeps_old_entries() {
        MinecraftServer server = getServer();
        if (server == null || backend == null) return skip("no server instances");
        java.nio.file.Path file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve(net.kroia.stockmarket.data.DataManager.BASE_PATH).resolve(VillagerTradeManager.DATA_FILE);
        byte[] backup;
        try {
            backup = java.nio.file.Files.exists(file) ? java.nio.file.Files.readAllBytes(file) : null;
        } catch (java.io.IOException e) {
            return fail("could not back up " + file + ": " + e);
        }
        try {
            java.util.UUID villager = java.util.UUID.randomUUID();
            VillagerTradeManager writer = new VillagerTradeManager(backend);
            writer.load(server);
            writer.getSavedData(server).getOrCreateEntry(villager, -1000L * 24000L)
                    .append(VillagerTradeData.OriginalOffer.PASSTHROUGH);
            writer.save(server);
            VillagerTradeManager reader = new VillagerTradeManager(backend);
            reader.load(server);
            return assertNotNull("entry of a villager not visited for 1000 days", reader.getSavedData(server).getEntry(villager));
        } finally {
            try {
                if (backup != null) java.nio.file.Files.write(file, backup);
                else java.nio.file.Files.deleteIfExists(file);
            } catch (java.io.IOException e) {
                net.kroia.stockmarket.StockMarketMod.LOGGER.error("[VillagerTradeRewriteTestSuite] could not restore {}", file, e);
            }
        }
    }

    // ========================================================================
    // SM-284: the real interaction path (master cells with a player online)
    // ========================================================================

    /** Emerald price the SM-284 test puts into the table; its 2-digit reference price is 1200 raw. */
    private static final long SM284_EMERALD_RAW = 1234L;
    /** Unlisted, preset-free candidates for the offer that has no preset price. */
    private static final Item[] SM284_PLAIN_ITEMS = {Items.BELL, Items.SPYGLASS, Items.LODESTONE, Items.RECOVERY_COMPASS};

    /**
     * SM-284: a real villager with emerald offers goes through {@link VillagerTradeRewriter#onInteractEntity}
     * (the interaction handler) and {@code Villager.mobInteract} (vanilla's {@code updateSpecialPrices} plus the
     * {@code VillagerMixin} cap). The table is recomputed from the real settings; only the emerald price is set to
     * {@link #SM284_EMERALD_RAW} so the rounding is known. Checks:
     * <ul>
     *   <li>converted offers cost 5 emeralds × the rounded reference price (1200 raw);</li>
     *   <li>with a cured-zombie reputation and Hero of the Village V, no converted offer is discounted by more
     *       than {@link VillagerTradeRewriter#MAX_DISCOUNT_PERCENT}%, while a non-emerald (passthrough) offer
     *       keeps its bigger vanilla discount;</li>
     *   <li>USE_PRESET_PRICES_FOR_VILLAGERS on: an item with a preset (and no market) costs its rounded preset
     *       price; an item without a preset keeps the emerald price and gets no discount (SM-308); off again:
     *       both are back at the emerald price.</li>
     * </ul>
     * The villager is never added to the world. Settings, table, sidecar entry and the player's Hero effect are
     * restored; vanilla counts each mobInteract in the player's "talked to villager" statistic.
     */
    private TestResult test_real_villager_interaction_path() {
        if (backend == null || backend.VILLAGER_TRADE_MANAGER == null || backend.SERVER_SETTINGS == null
                || backend.MARKET_MANAGER == null || backend.MARKET_MANAGER.getSync() == null) {
            return skip("master only");
        }
        MinecraftServer server = getServer();
        if (server == null || server.getPlayerList().getPlayers().isEmpty()) {
            return skip("no player online");
        }
        ServerPlayer player = server.getPlayerList().getPlayers().get(0);
        if (player.isSecondaryUseActive() || player.getMainHandItem().is(Items.VILLAGER_SPAWN_EGG)
                || player.containerMenu != player.inventoryMenu) {
            return skip("the player sneaks, holds a villager spawn egg or has a menu open");
        }
        ItemID emeraldID = ItemIDManager.getItemID(new ItemStack(Items.EMERALD));
        if (!emeraldID.isValid()) {
            return skip("emerald has no ItemID in this world");
        }

        VillagerTradeManager manager = backend.VILLAGER_TRADE_MANAGER;
        StockMarketModSettings.VillagerTrading settings = backend.SERVER_SETTINGS.VILLAGER_TRADING;
        VillagerTradePriceTable oldTable = manager.getTable();
        boolean oldEnabled = settings.ENABLED.get();
        boolean oldReplace = settings.REPLACE_EMERALDS_FOR_UNLISTED.get();
        boolean oldPreset = settings.USE_PRESET_PRICES_FOR_VILLAGERS.get();
        MobEffectInstance oldHero = player.getEffect(MobEffects.HERO_OF_THE_VILLAGE);
        //Villager villager = EntityType.VILLAGER.create(player.level()); // mc<=1.21.1
        Villager villager = EntityType.VILLAGER.create(player.level(), net.minecraft.world.entity.EntitySpawnReason.LOAD); // mc>=1.21.2 mc<=26.1
        //Villager villager = net.minecraft.world.entity.EntityTypes.VILLAGER.create(player.level(), net.minecraft.world.entity.EntitySpawnReason.LOAD); // mc>=26.2
        if (villager == null) {
            return fail("could not create a villager");
        }
        VillagerTradeData savedData = manager.getSavedData(server);
        long[] version = {System.currentTimeMillis()};
        try {
            settings.ENABLED.set(true);
            settings.REPLACE_EMERALDS_FOR_UNLISTED.set(true);

            // Find the preset item first (preset prices on), then work with them off.
            settings.USE_PRESET_PRICES_FOR_VILLAGERS.set(true);
            VillagerTradePriceTable presetTable = recomputeWithEmerald(manager, emeraldID, version);
            if (!presetTable.enabled()) {
                return skip("villager trading stays disabled (no currency configured)");
            }
            if (!(presetTable.currency().getItem() instanceof MoneyItem)) {
                return skip("the currency is not a BankSystem money item");
            }
            TestResult r = assertTrue("USE_PRESET_PRICES_FOR_VILLAGERS on reaches the table", presetTable.usePresetPrices());
            if (!r.passed()) return r;
            ItemStack presetItem = findPresetItemWithoutMarket(presetTable);
            ItemStack plainItem = findPlainItem(presetTable);
            if (plainItem == null) {
                return skip("every candidate item has a market or a preset");
            }

            MerchantOffers offers = villager.getOffers(); // no profession: empty, filled below
            offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 5), Optional.empty(), plainItem.copy(), 0, 16, 2, 0.05f, 0));
            offers.add(new MerchantOffer(new ItemCost(Items.WHEAT, 20), Optional.empty(), new ItemStack(Items.BREAD), 0, 16, 2, 0.05f, 0));
            if (presetItem != null) {
                offers.add(new MerchantOffer(new ItemCost(Items.EMERALD, 5), Optional.empty(), presetItem.copy(), 0, 16, 2, 0.05f, 0));
            }
            long emeraldPrice = 5 * VillagerTradeRewriter.roundReferencePriceRaw(SM284_EMERALD_RAW);

            // 1) Preset prices off: converted at the rounded emerald price, discounts capped.
            settings.USE_PRESET_PRICES_FOR_VILLAGERS.set(false);
            r = assertFalse("USE_PRESET_PRICES_FOR_VILLAGERS off reaches the table",
                    recomputeWithEmerald(manager, emeraldID, version).usePresetPrices());
            if (!r.passed()) return r;
            VillagerTradeRewriter.onInteractEntity(player, villager, InteractionHand.OFF_HAND); // SM-554: off hand alone converts
            r = assertEquals("rounded reference price (5 × 1200 raw)", emeraldPrice, sellPrice(villager, 0));
            if (!r.passed()) return r;
            if (presetItem != null) {
                r = assertEquals("preset item at the emerald price while preset prices are off", emeraldPrice, sellPrice(villager, 2));
                if (!r.passed()) return r;
            }
            villager.onReputationEventFrom(ReputationEventType.ZOMBIE_VILLAGER_CURED, player);
            player.addEffect(new MobEffectInstance(MobEffects.HERO_OF_THE_VILLAGE, 1200, 4));
            r = withTradeMenu(villager, player, () -> {
                TestResult c = assertCapped("plain offer", villager.getOffers().get(0));
                if (!c.passed()) return c;
                MerchantOffer control = villager.getOffers().get(1);
                c = assertTrue("passthrough offer keeps its vanilla discount (> 20%), diff " + control.getSpecialPriceDiff(),
                        -control.getSpecialPriceDiff() * 100 > control.getBaseCostA().getCount() * VillagerTradeRewriter.MAX_DISCOUNT_PERCENT);
                if (!c.passed() || presetItem == null) return c;
                return assertCapped("preset-item offer", villager.getOffers().get(2));
            });
            if (!r.passed()) return r;

            // 2) Preset prices on: preset item at its preset price, the other one no discount.
            settings.USE_PRESET_PRICES_FOR_VILLAGERS.set(true);
            VillagerTradePriceTable onTable = recomputeWithEmerald(manager, emeraldID, version);
            VillagerTradeRewriter.onInteractEntity(player, villager, InteractionHand.MAIN_HAND);
            VillagerTradeData.VillagerEntry entry = savedData.getEntry(villager.getUUID());
            r = assertNotNull("sidecar entry created by the interaction", entry);
            if (!r.passed()) return r;
            r = assertEquals("no-preset offer keeps the emerald price", emeraldPrice, sellPrice(villager, 0));
            if (!r.passed()) return r;
            r = assertTrue("no-preset offer flagged no-discount", entry.get(0).isNoDiscount());
            if (!r.passed()) return r;
            if (presetItem != null) {
                long presetPrice = VillagerTradeRewriter.roundReferencePriceRaw(
                        VillagerTradeRewriter.presetLookup(onTable).applyAsLong(presetItem));
                r = assertEquals("preset item at its rounded preset price", presetPrice, sellPrice(villager, 2));
                if (!r.passed()) return r;
            }
            r = withTradeMenu(villager, player, () -> {
                TestResult c = assertEquals("no-preset offer gets no discount", 0, villager.getOffers().get(0).getSpecialPriceDiff());
                if (!c.passed() || presetItem == null) return c;
                return assertCapped("preset-item offer", villager.getOffers().get(2));
            });
            if (!r.passed()) return r;

            // 3) Preset prices off again: back to the emerald price, no flag.
            settings.USE_PRESET_PRICES_FOR_VILLAGERS.set(false);
            recomputeWithEmerald(manager, emeraldID, version);
            VillagerTradeRewriter.onInteractEntity(player, villager, InteractionHand.MAIN_HAND);
            r = assertFalse("no-discount flag cleared", entry.get(0).isNoDiscount());
            if (!r.passed()) return r;
            if (presetItem != null) {
                r = assertEquals("preset item back at the emerald price", emeraldPrice, sellPrice(villager, 2));
                if (!r.passed()) return r;
            }
            return pass("real interaction path: rounded prices, 20% cap, preset toggle"
                    + (presetItem == null ? "; no preset item without a market, preset price not checked" : ""));
        } finally {
            settings.ENABLED.set(oldEnabled);
            settings.REPLACE_EMERALDS_FOR_UNLISTED.set(oldReplace);
            settings.USE_PRESET_PRICES_FOR_VILLAGERS.set(oldPreset);
            manager.applyTable(oldTable);
            savedData.removeEntry(villager.getUUID());
            player.removeEffect(MobEffects.HERO_OF_THE_VILLAGE);
            if (oldHero != null) {
                player.addEffect(new MobEffectInstance(oldHero));
            }
            if (player.containerMenu != player.inventoryMenu) {
                player.closeContainer();
            }
        }
    }

    /**
     * Recomputes the master table from the settings and applies it with the emerald price set to
     * {@link #SM284_EMERALD_RAW} and a new version (so the next interaction reprices).
     */
    private static VillagerTradePriceTable recomputeWithEmerald(VillagerTradeManager manager, ItemID emeraldID, long[] version) {
        manager.recomputeTable();
        VillagerTradePriceTable t = manager.getTable();
        Map<Short, Long> prices = new HashMap<>(t.pricesRawByItemIdShort());
        prices.put(emeraldID.getShort(), SM284_EMERALD_RAW);
        VillagerTradePriceTable applied = new VillagerTradePriceTable(++version[0], t.enabled(), t.currency(),
                t.buyMargin(), t.sellMargin(), t.replaceEmeraldsForUnlisted(), prices,
                t.usePresetPrices(), t.presetPricesRawByItemIdShort());
        manager.applyTable(applied);
        return applied;
    }

    /** @return a market preset's item that has a preset price but no market in {@code table}, or null */
    private static @Nullable ItemStack findPresetItemWithoutMarket(VillagerTradePriceTable table) {
        if (backend.PRESET_MANAGER == null) return null;
        ToLongFunction<ItemStack> market = VillagerTradeRewriter.tableLookup(table);
        ToLongFunction<ItemStack> preset = VillagerTradeRewriter.presetLookup(table);
        for (MarketPresetCategory category : backend.PRESET_MANAGER.getCategories()) {
            for (MarketPreset p : category.getPresets()) {
                ItemStack stack = p.toItemStack();
                if (!stack.isEmpty() && !stack.is(Items.EMERALD) && !(stack.getItem() instanceof MoneyItem)
                        && preset.applyAsLong(stack) > 0 && market.applyAsLong(stack) <= 0) {
                    return stack.copyWithCount(1);
                }
            }
        }
        return null;
    }

    /** @return a candidate item with neither a market nor a preset price in {@code table}, or null */
    private static @Nullable ItemStack findPlainItem(VillagerTradePriceTable table) {
        ToLongFunction<ItemStack> market = VillagerTradeRewriter.tableLookup(table);
        ToLongFunction<ItemStack> preset = VillagerTradeRewriter.presetLookup(table);
        for (Item item : SM284_PLAIN_ITEMS) {
            ItemStack stack = new ItemStack(item);
            if (market.applyAsLong(stack) <= 0 && preset.applyAsLong(stack) <= 0) return stack;
        }
        return null;
    }

    /** @return the raw money value of the live sell offer's costs */
    private static long sellPrice(Villager villager, int index) {
        MerchantOffer offer = villager.getOffers().get(index);
        return isMoney(offer.getBaseCostA()) ? rawValue(offer.getBaseCostA(), offer.getCostB()) : -1L;
    }

    /** Asserts the offer's discount is at most {@link VillagerTradeRewriter#MAX_DISCOUNT_PERCENT}% of its cost. */
    private TestResult assertCapped(String label, MerchantOffer offer) {
        int base = offer.getBaseCostA().getCount();
        int demandBonus = Math.max(0, Mth.floor((float) (base * offer.getDemand()) * offer.getPriceMultiplier()));
        int discount = -offer.getSpecialPriceDiff();
        return assertTrue(label + ": discount " + discount + " of " + (base + demandBonus) + " items is at most "
                        + VillagerTradeRewriter.MAX_DISCOUNT_PERCENT + "%",
                discount * 100 <= (base + demandBonus) * VillagerTradeRewriter.MAX_DISCOUNT_PERCENT);
    }

    /**
     * Opens the villager's trade menu for {@code player} like a right click ({@code mobInteract}: vanilla's
     * {@code updateSpecialPrices}, then the {@code VillagerMixin} cap), runs {@code check} while it is open (closing
     * resets the discounts) and closes it again.
     */
    private TestResult withTradeMenu(Villager villager, ServerPlayer player, Supplier<TestResult> check) {
        villager.mobInteract(player, InteractionHand.MAIN_HAND);
        try {
            TestResult r = assertTrue("the trade menu opened", villager.getTradingPlayer() == player);
            return r.passed() ? check.get() : r;
        } finally {
            player.closeContainer();
        }
    }
}
