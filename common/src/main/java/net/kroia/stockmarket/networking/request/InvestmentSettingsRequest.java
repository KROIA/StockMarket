package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.StockMarketModSettings;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentMath;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.stockmarket.market.ServerMarket;
import net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.kroia.stockmarket.util.StockMarketPermissions;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-436: loads and saves the investment settings (design section 9) in one request: the global part (the
 * {@code Investment} group of settings.json) and the per-market overrides (saved with the market data). The answer
 * also carries what the settings screens show next to them: the effective rules and open interest of every market,
 * its virtual bank result, the accounts a switch-off would settle (warning dialog) and the accounts whose payout
 * failed.
 * <p>
 * Same gates as {@link ModSettingsRequest}: StockMarket admin + operator level 2 online on the master, master only;
 * GET is a management read, SET a mutating call (refused from untrusted slaves).
 * <p>
 * SET applies the global part (sanitized like {@link ModSettingsRequest#sanitize}), then each listed market's
 * overrides (each replaces that market's overrides completely; markets not listed keep theirs). Turning ENABLED off
 * closes every position at the last price and pays every account out. Slave propagation: none needed, every value is
 * read live on the master only (see the Investment note in {@link ModSettingsRequest}).
 */
public class InvestmentSettingsRequest extends StockMarketGenericRequest<InvestmentSettingsRequest.InputData, InvestmentSettingsRequest.OutputData>
{
    /**
     * The global investment settings.
     *
     * @param enabled               investment accounts on
     * @param leverageList          comma-separated leverages, e.g. "1,2,3,5,10"
     * @param marginCallPercent     margin call at this loss in percent (75 = −75 %)
     * @param liquidationPercent    liquidation at this loss in percent (10..100)
     * @param maxOpenInterestFactor default open-interest cap per side as a multiple of the max order volume; 0 = unlimited
     */
    public record Global(boolean enabled, String leverageList, float marginCallPercent, float liquidationPercent,
                         long maxOpenInterestFactor)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, Global> STREAM_CODEC = StreamCodec.of(
                (buf, g) -> {
                    buf.writeBoolean(g.enabled);
                    buf.writeUtf(g.leverageList);
                    buf.writeFloat(g.marginCallPercent);
                    buf.writeFloat(g.liquidationPercent);
                    buf.writeVarLong(g.maxOpenInterestFactor);
                },
                buf -> new Global(buf.readBoolean(), buf.readUtf(), buf.readFloat(), buf.readFloat(), buf.readVarLong()));

        /** @return the current values of the settings group */
        public static Global of(StockMarketModSettings.Investment s)
        {
            return new Global(Boolean.TRUE.equals(s.ENABLED.get()), s.LEVERAGE_LIST.get(), s.MARGIN_CALL_LOSS_PERCENT.get(),
                    s.LIQUIDATION_LOSS_PERCENT.get(), s.MAX_OPEN_INTEREST_FACTOR.get());
        }
    }

    /**
     * The investment overrides of one market; each is optional ("missing = use the default").
     *
     * @param itemID          the market
     * @param allowed         null = allowed (default), false = close-only
     * @param leverages       the market's own leverages; empty = the global list
     * @param maxOpenInterest cap per side in real items; -1 = the global factor, 0 = unlimited
     */
    public record MarketOverride(ItemID itemID, @Nullable Boolean allowed, List<Integer> leverages, long maxOpenInterest)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, MarketOverride> STREAM_CODEC = StreamCodec.of(
                (buf, o) -> {
                    ItemID.STREAM_CODEC.encode(buf, o.itemID);
                    buf.writeByte(o.allowed == null ? -1 : o.allowed ? 1 : 0);
                    writeInts(buf, o.leverages);
                    buf.writeLong(o.maxOpenInterest);
                },
                buf -> {
                    ItemID id = ItemID.STREAM_CODEC.decode(buf);
                    byte allowed = buf.readByte();
                    return new MarketOverride(id, allowed < 0 ? null : allowed == 1, readInts(buf), buf.readLong());
                });
    }

    /**
     * One market as the admin screen shows it.
     *
     * @param override           the market's own overrides
     * @param tradable           new positions may be opened (false = close-only for any reason)
     * @param leverages          the effective leverages
     * @param openInterestCap    the effective cap per side in real items; 0 = unlimited
     * @param defaultCap         the cap the global factor gives, in real items; 0 = unlimited
     * @param openLong           open long positions (raw item units)
     * @param openShort          open short positions (raw item units)
     * @param realizedProfit     realized player profit on the market (raw money)
     * @param shortfall          liquidation shortfalls of the market (raw money)
     * @param virtualBankResult  realizedProfit + shortfall (raw money); positive = the virtual bank paid out more
     * @param accountsWithPosition number of accounts holding an open position in this market
     */
    public record MarketRow(MarketOverride override, boolean tradable, List<Integer> leverages, long openInterestCap,
                            long defaultCap, long openLong, long openShort, long realizedProfit, long shortfall,
                            long virtualBankResult, int accountsWithPosition)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, MarketRow> STREAM_CODEC = StreamCodec.of(
                (buf, r) -> {
                    MarketOverride.STREAM_CODEC.encode(buf, r.override);
                    buf.writeBoolean(r.tradable);
                    writeInts(buf, r.leverages);
                    buf.writeLong(r.openInterestCap);
                    buf.writeLong(r.defaultCap);
                    buf.writeLong(r.openLong);
                    buf.writeLong(r.openShort);
                    buf.writeLong(r.realizedProfit);
                    buf.writeLong(r.shortfall);
                    buf.writeLong(r.virtualBankResult);
                    buf.writeVarInt(r.accountsWithPosition);
                },
                buf -> new MarketRow(MarketOverride.STREAM_CODEC.decode(buf), buf.readBoolean(), readInts(buf), buf.readLong(),
                        buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(), buf.readLong(),
                        buf.readVarInt()));
    }

    /** Wire form of {@link InvestmentManager.AffectedAccount}. */
    private static final StreamCodec<RegistryFriendlyByteBuf, InvestmentManager.AffectedAccount> AFFECTED_CODEC = StreamCodec.of(
            (buf, a) -> {
                buf.writeVarInt(a.accountNr());
                buf.writeVarInt(a.positions());
                buf.writeVarInt(a.orders());
                buf.writeLong(a.balance());
                buf.writeLong(a.unrealized());
            },
            buf -> new InvestmentManager.AffectedAccount(buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readLong(), buf.readLong()));

    /**
     * @param set     false = GET (the rest is ignored), true = SET
     * @param global  the new global values (SET)
     * @param markets the markets whose overrides change (SET); each replaces that market's overrides
     */
    public record InputData(boolean set, Global global, List<MarketOverride> markets)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.of(
                (buf, in) -> {
                    buf.writeBoolean(in.set);
                    Global.STREAM_CODEC.encode(buf, in.global);
                    buf.writeVarInt(in.markets.size());
                    for (MarketOverride o : in.markets) MarketOverride.STREAM_CODEC.encode(buf, o);
                },
                buf -> {
                    boolean set = buf.readBoolean();
                    Global g = Global.STREAM_CODEC.decode(buf);
                    int n = buf.readVarInt();
                    List<MarketOverride> list = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) list.add(MarketOverride.STREAM_CODEC.decode(buf));
                    return new InputData(set, g, list);
                });

        /** @return a GET request */
        public static InputData get()
        {
            return new InputData(false, new Global(true, "", 0, 0, 0), List.of());
        }
    }

    /**
     * @param success      the action worked (SET: applied and settings.json written)
     * @param message      failure reason, empty on success
     * @param global       the confirmed global values (after sanitizing)
     * @param markets      every market, by item
     * @param affected     the accounts a switch-off would settle (warning dialog)
     * @param payoutFailed accounts whose settlement payout failed; their money waits in the main balance
     */
    public record OutputData(boolean success, String message, Global global, List<MarketRow> markets,
                             List<InvestmentManager.AffectedAccount> affected, List<Integer> payoutFailed)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.of(
                (buf, o) -> {
                    buf.writeBoolean(o.success);
                    buf.writeUtf(o.message);
                    Global.STREAM_CODEC.encode(buf, o.global);
                    buf.writeVarInt(o.markets.size());
                    for (MarketRow r : o.markets) MarketRow.STREAM_CODEC.encode(buf, r);
                    buf.writeVarInt(o.affected.size());
                    for (InvestmentManager.AffectedAccount a : o.affected) AFFECTED_CODEC.encode(buf, a);
                    writeInts(buf, o.payoutFailed);
                },
                buf -> {
                    boolean success = buf.readBoolean();
                    String message = buf.readUtf();
                    Global g = Global.STREAM_CODEC.decode(buf);
                    int n = buf.readVarInt();
                    List<MarketRow> markets = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) markets.add(MarketRow.STREAM_CODEC.decode(buf));
                    int m = buf.readVarInt();
                    List<InvestmentManager.AffectedAccount> affected = new ArrayList<>(m);
                    for (int i = 0; i < m; i++) affected.add(AFFECTED_CODEC.decode(buf));
                    return new OutputData(success, message, g, markets, affected, readInts(buf));
                });
    }

    private static void writeInts(RegistryFriendlyByteBuf buf, List<Integer> list)
    {
        buf.writeVarInt(list.size());
        for (int v : list) buf.writeVarInt(v);
    }

    private static List<Integer> readInts(RegistryFriendlyByteBuf buf)
    {
        int n = buf.readVarInt();
        List<Integer> list = new ArrayList<>(n);
        for (int i = 0; i < n; i++) list.add(buf.readVarInt());
        return list;
    }

    @Override
    public String getRequestTypeID() { return InvestmentSettingsRequest.class.getName(); }

    @Override
    protected OutputData getDefaultResponse() { return failure("Request failed"); }

    private static OutputData failure(String message)
    {
        return new OutputData(false, message, new Global(false, "", 0, 0, 0), List.of(), List.of(), List.of());
    }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        MinecraftServer server = UtilitiesPlatform.getServer();
        ServerPlayer player = playerSender == null || server == null ? null : server.getPlayerList().getPlayer(playerSender);
        if (player == null || !PermissionCompat.hasPermission(player, StockMarketPermissions.FALLBACK_LEVEL)
                || !playerIsAdmin(playerSender))
        {
            warn("Rejected investment settings from " + getPlayerName(playerSender) + ": no permission");
            return CompletableFuture.completedFuture(failure("No permission (operator level 2 and StockMarket admin required)"));
        }
        if (!getServerBankManager().isMaster())
            return CompletableFuture.completedFuture(failure("Settings can only be edited on the master server"));
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        StockMarketModSettings settings = BACKEND_INSTANCES.SERVER_SETTINGS;
        if (manager == null || settings == null || BACKEND_INSTANCES.DATA_MANAGER == null
                || !(getServerMarketManager() instanceof ServerMarketManager mm))
            return CompletableFuture.completedFuture(failure("Investment manager not available"));
        String gate = in.set ? "InvestmentSettingsRequest" : "InvestmentSettingsRequest#GET";
        if (!(in.set ? NetworkGate.isMutatingCallAllowed(slaveID, gate) : NetworkGate.isManagementReadAllowed(slaveID, gate)))
            return CompletableFuture.completedFuture(failure("Rejected: this slave server is not trusted by the master"));
        if (!in.set)
            return CompletableFuture.completedFuture(answer(true, "", manager, settings, mm));

        String error = apply(in, manager, settings, mm);
        boolean saved = BACKEND_INSTANCES.DATA_MANAGER.saveSettingsToFile(server);
        if (!in.markets.isEmpty()) StockMarketModBackend.saveDataToFiles(server); // the overrides live in the market data
        if (!saved && error == null) error = "Applied in memory, but failed to write settings.json";
        broadcastToAdmins(playerSender, Component.translatable("message.stockmarket.admin_broadcast.mod_settings_updated", getPlayerName(playerSender)));
        info("Investment settings updated by " + getPlayerName(playerSender) + " (" + in.markets.size() + " market(s))");
        return CompletableFuture.completedFuture(answer(error == null, error == null ? "" : error, manager, settings, mm));
    }

    /**
     * Applies a SET: the global values (sanitized), then the market overrides; settles every account when the feature
     * was switched off. Public static for the in-game tests (no permission checks, no file writes).
     *
     * @return an error text for unknown markets, else null
     */
    public static @Nullable String apply(InputData in, InvestmentManager manager, StockMarketModSettings settings, ServerMarketManager mm)
    {
        StockMarketModSettings.Investment inv = settings.INVESTMENT;
        boolean before = Boolean.TRUE.equals(inv.ENABLED.get());
        inv.ENABLED.set(in.global.enabled);
        inv.LEVERAGE_LIST.set(in.global.leverageList);
        inv.MARGIN_CALL_LOSS_PERCENT.set(in.global.marginCallPercent);
        inv.LIQUIDATION_LOSS_PERCENT.set(in.global.liquidationPercent);
        inv.MAX_OPEN_INTEREST_FACTOR.set(in.global.maxOpenInterestFactor);
        ModSettingsRequest.sanitize(settings, settings.MARKET.CURRENCY.get());
        String error = null;
        for (MarketOverride o : in.markets)
        {
            int[] leverages = o.leverages.stream().mapToInt(Integer::intValue).toArray();
            if (!manager.setMarketSettings(o.itemID, o.allowed, leverages, o.maxOpenInterest))
                error = (error == null ? "No market for: " : error + ", ") + o.itemID;
        }
        if (before && !Boolean.TRUE.equals(inv.ENABLED.get()))
            manager.closeAllAccounts("feature off");
        return error;
    }

    /** Builds the answer from the live state; public static for the in-game tests. */
    public static OutputData answer(boolean success, String message, InvestmentManager manager,
                                    StockMarketModSettings settings, ServerMarketManager mm)
    {
        long scale = BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().getItemFractionScaleFactor();
        Long factor = settings.INVESTMENT.MAX_OPEN_INTEREST_FACTOR.get();
        List<MarketRow> rows = new ArrayList<>();
        for (ItemID id : mm.getAvailableMarketIDs())
        {
            ServerMarket m = mm.getServerMarket(id);
            if (m == null) continue;
            var ms = m.getSettings();
            MarketOverride o = new MarketOverride(id, ms.investmentAllowed,
                    ms.investmentLeverages == null ? List.of() : Arrays.stream(ms.investmentLeverages).boxed().toList(),
                    ms.investmentMaxOpenInterest);
            long cap = manager.getOpenInterestCap(m);
            long def = InvestmentMath.openInterestCap(-1, factor == null ? 0 : factor, ms.maxOrderVolume, scale);
            long[] oi = manager.getOpenInterest(id);
            rows.add(new MarketRow(o, manager.isTradable(m), Arrays.stream(manager.getLeverages(m)).boxed().toList(),
                    cap == Long.MAX_VALUE ? 0 : cap / scale, def == Long.MAX_VALUE ? 0 : def / scale, oi[0], oi[1],
                    manager.getRealizedProfit(id), manager.getShortfall(id), manager.getVirtualBankResult(id),
                    manager.getAccountsWithPosition(id)));
        }
        return new OutputData(success, message, Global.of(settings.INVESTMENT), rows, manager.getAffectedAccounts(),
                manager.getPayoutFailedAccounts());
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) { InputData.STREAM_CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, OutputData output) { OutputData.STREAM_CODEC.encode(buf, output); }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) { return InputData.STREAM_CODEC.decode(buf); }

    @Override
    public OutputData decodeOutput(RegistryFriendlyByteBuf buf) { return OutputData.STREAM_CODEC.decode(buf); }
}
