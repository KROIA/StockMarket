package net.kroia.stockmarket.investment;

import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.api.MoneyFormat;
import net.kroia.banksystem.api.StartupRefusalContributor;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.NbtCompat;
import net.kroia.modutilities.persistence.DataPersistence;
import net.kroia.stockmarket.data.DataManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * SM-464 (I14): the StockMarket text of BankSystem's startup refusal. When BankSystem refuses to load a world because
 * saved items would be removed, this lists every investment account that holds a position on one of those items
 * (directly or as a leg of an index), with the profit or loss of closing it at the last saved price, and the indices
 * that would be retired. Read-only: it reads the saved files and never touches the runtime.
 * <p>
 * With {@code CONFIRM_ITEMID_REMOVE_MISSING} set, the same positions are closed at the last price and the indices
 * retired when {@code ITEM_IDS_REMOVED} arrives (see {@code StockMarketModBackend.onItemIDsRemoved}).
 */
public final class RemovedItemReport
{
    private RemovedItemReport() {}

    /** Test only: read this folder instead of the world being loaded (a game test must not overwrite the live world's files). */
    public static volatile Path worldOverride;

    /** Registers the contributor with BankSystem; call once at mod init. */
    public static void register()
    {
        StartupRefusalContributor.register(RemovedItemReport::contribute);
    }

    /**
     * BankSystem hook: reads the saved files of the current world.
     *
     * @param removedItems BankSystem's item lines, e.g. {@code "#12 create:brass_ingot (create)"}
     * @return the report, or null when the world has no investment data or nothing is affected
     */
    static String contribute(List<String> removedItems)
    {
        // The server object is not reliably set while the world loads (SM-469): BankSystem hands over the folder.
        Path world = worldOverride != null ? worldOverride : StartupRefusalContributor.worldDir();
        if (world == null) return null;
        Path data = world.resolve(DataManager.BASE_PATH);
        DataPersistence io = new DataPersistence(DataPersistence.JsonFormat.COMPACT,
                DataPersistence.NbtFormat.COMPRESSED, DataManager.BASE_PATH); // reads detect the real format
        Path accounts = data.resolve("Investments").resolve("accounts.nbt");
        if (!io.fileExists(accounts)) return null;
        CompoundTag investments = io.readDataCompound(accounts);
        if (investments == null) return null;
        return build(investments, savedPrices(world), parseRemoved(removedItems),
                BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
    }

    /**
     * SM-505: the saved last price per ItemID short of a world folder. Also used by the confirmed close-out, whose
     * removed markets are no longer loaded, so the positions close at the same price this report promised.
     */
    public static Map<Short, Long> savedPrices(Path world)
    {
        DataPersistence io = new DataPersistence(DataPersistence.JsonFormat.COMPACT,
                DataPersistence.NbtFormat.COMPRESSED, DataManager.BASE_PATH);
        Path marketFolder = world.resolve(DataManager.BASE_PATH).resolve("MarketManager");
        Map<String, ListTag> markets = io.folderExists(marketFolder) ? io.readDataCompoundListMap(marketFolder) : Map.of();
        return readPrices(markets == null ? null : markets.get("markets")); // null: unreadable
    }

    /** @return short ID to BankSystem's description line, for every line that starts with {@code #<id>} */
    public static Map<Short, String> parseRemoved(List<String> lines)
    {
        Map<Short, String> out = new LinkedHashMap<>();
        for (String line : lines)
        {
            if (!line.startsWith("#")) continue;
            int space = line.indexOf(' ');
            try
            {
                out.put(Short.parseShort(line.substring(1, space < 0 ? line.length() : space)), line);
            }
            catch (NumberFormatException ignored) {}
        }
        return out;
    }

    /** @return the saved last price per ItemID short of a saved "markets" list (null list: none) */
    static Map<Short, Long> readPrices(ListTag markets)
    {
        Map<Short, Long> prices = new HashMap<>();
        if (markets == null) return prices;
        for (int i = 0; i < markets.size(); i++)
        {
            CompoundTag m = NbtCompat.getCompound(markets, i);
            if (m.contains("id") && m.contains("currentMarketPrice"))
                prices.put(NbtCompat.getShort(m, "id"), NbtCompat.getLong(m, "currentMarketPrice"));
        }
        return prices;
    }

    /**
     * Builds the report from the saved investment file. Pure: no files, no runtime.
     *
     * @param investments the content of {@code Investments/accounts.nbt}
     * @param prices      saved last price per ItemID short (a missing market counts as the entry price: no profit)
     * @param removed     the removed ItemID shorts with their description line
     * @param scale       the item fraction scale factor
     * @return the text, or null when no account or index is affected
     */
    public static String build(CompoundTag investments, Map<Short, Long> prices, Map<Short, String> removed, long scale)
    {
        Map<Integer, IndexDefinition> hit = new TreeMap<>(); // indices with a removed leg
        ListTag defs = NbtCompat.getList(investments, "indexDefs", Tag.TAG_COMPOUND);
        for (int i = 0; i < defs.size(); i++)
        {
            IndexDefinition d = IndexDefinition.load(NbtCompat.getCompound(defs, i));
            for (IndexDefinition.Leg l : d.legs())
                if (removed.containsKey(l.item().getShort())) { hit.put(d.id, d); break; }
        }

        StringBuilder out = new StringBuilder();
        ListTag accounts = NbtCompat.getList(investments, "accounts", Tag.TAG_COMPOUND);
        for (int i = 0; i < accounts.size(); i++)
        {
            InvestmentAccount a = InvestmentAccount.load(NbtCompat.getCompound(accounts, i));
            List<String> lines = new ArrayList<>();
            for (Map.Entry<ItemID, InvestmentAccount.ItemState> e : a.items.entrySet())
            {
                InvestmentAccount.ItemState s = e.getValue();
                short id = e.getKey().getShort();
                if (!removed.containsKey(id) || s.size == 0) continue;
                long price = priceOrEntry(prices, id, s.size, s.entryValue, scale);
                lines.add(removed.get(id) + ": " + (s.size > 0 ? "long " : "short ") + plain(Math.abs(s.size))
                        + ", last price " + plain(price) + ", closing result "
                        + signed(InvestmentMath.unrealized(s.size, s.entryValue, price, scale)));
            }
            for (Map.Entry<Integer, IndexPosition> e : a.indices.entrySet())
            {
                IndexDefinition d = hit.get(e.getKey());
                IndexPosition p = e.getValue();
                if (d == null || p.units == 0) continue;
                long result = 0;
                for (int l = 0; l < d.legs().size() && l < p.legSize.length; l++)
                {
                    short id = d.legs().get(l).item().getShort();
                    long price = priceOrEntry(prices, id, p.legSize[l], p.legEntry[l], scale);
                    result += InvestmentMath.unrealized(p.legSize[l], p.legEntry[l], price, scale);
                }
                lines.add("index \"" + d.name + "\": " + plain(p.units) + " unit(s), closing result " + signed(result));
            }
            if (lines.isEmpty()) continue;
            out.append("\n  account ").append(a.accountNr).append(':');
            for (String line : lines) out.append("\n    ").append(line);
        }

        if (out.length() == 0 && hit.isEmpty()) return null;
        StringBuilder text = new StringBuilder("StockMarket: investments affected by the removed items.");
        if (out.length() > 0)
            text.append(" With the flag set, these positions are closed at the last price:").append(out);
        if (!hit.isEmpty())
        {
            List<String> names = new ArrayList<>();
            for (IndexDefinition d : hit.values()) names.add("\"" + d.name + "\"");
            text.append("\n  indices that would be retired: ").append(String.join(", ", names));
        }
        return text.toString();
    }

    /** The saved last price, or the position's entry price (result 0) when the market has no saved price. */
    private static long priceOrEntry(Map<Short, Long> prices, short id, long size, long entryValue, long scale)
    {
        Long p = prices.get(id);
        if (p != null) return p;
        return size == 0 ? 0 : InvestmentMath.mulDiv(entryValue, scale, Math.abs(size));
    }

    /** Units and prices like the screens show them (SM-505: no raw fixed-point numbers). */
    private static String plain(long raw)
    {
        return MoneyFormat.formatMoney(raw, "%s");
    }

    /** Money like the event rows: the server's money pattern, a plus sign for a profit. */
    private static String signed(long v)
    {
        return (v > 0 ? "+" : "") + MoneyFormat.formatMoney(v);
    }
}
