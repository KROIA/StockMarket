package net.kroia.stockmarket.networking.request;

import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentAdminAction;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-443: the admin view of an investment account and its admin actions (design section 11), in one request.
 * <ul>
 *   <li>GET ({@code save} false): the account's snapshot (with both locks), the virtual bank per market and the
 *       newest closed positions and events. {@code accountNr} -1 only asks whether the sender may use the admin tools
 *       (status OK or NO_PERMISSION, plus whether the feature is on).</li>
 *   <li>SAVE: applies the action list with the revision the admin looked at, all or nothing
 *       ({@link InvestmentManager#applyAdminActions}). The answer is a GET of the new state.</li>
 * </ul>
 * Permission: BankSystem admin AND StockMarket admin, master only, untrusted slaves refused (GET like a management
 * read, SAVE like a mutating call).
 */
public class InvestmentAdminRequest extends StockMarketGenericRequest<InvestmentAdminRequest.InputData, InvestmentAdminRequest.OutputData>
{
    /** How many closed positions and events the answer carries at most. */
    public static final int HISTORY_ROWS = 100;

    /** Outcome of the request. */
    public enum Status
    {
        OK, NO_PERMISSION, NO_ACCOUNT, REVISION_CHANGED, INVALID, NOT_MASTER, FAILED
    }

    /**
     * @param accountNr bank / investment account number; -1 = only check the permission
     * @param save      false = GET, true = apply {@code actions}
     * @param revision  SAVE: the account's revision the admin looked at
     * @param actions   SAVE: the actions, applied in this order
     */
    public record InputData(int accountNr, boolean save, long revision, List<InvestmentAdminAction> actions)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, InputData::accountNr,
                ByteBufCodecs.BOOL, InputData::save,
                ByteBufCodecs.VAR_LONG, InputData::revision,
                ExtraCodecUtils.listStreamCodec(InvestmentAdminAction.STREAM_CODEC), InputData::actions,
                InputData::new);

        /** @return a GET of the account */
        public static InputData get(int accountNr)
        {
            return new InputData(accountNr, false, 0, List.of());
        }
    }

    /**
     * @param status   how the request went; the rest is empty unless OK or REVISION_CHANGED (then the new state)
     * @param enabled  the investment feature is on
     * @param snapshot the account as the player sees it, with {@code locked} (investment lock) and {@code bankLocked}
     * @param markets  the virtual bank per market (open interest, realized profit, shortfall, result), all accounts
     * @param closed   the newest closed positions, null when unavailable
     * @param events   the newest events, null when unavailable
     */
    public record OutputData(Status status, boolean enabled, @Nullable InvestmentSnapshot snapshot,
                             List<InvestmentSettingsRequest.MarketRow> markets, @Nullable InvestmentHistory.Page closed,
                             @Nullable InvestmentHistory.Page events)
    {
        private static final StreamCodec<RegistryFriendlyByteBuf, Status> STATUS_CODEC = ExtraCodecUtils.enumStreamCodec(Status.class);
        public static final StreamCodec<RegistryFriendlyByteBuf, OutputData> STREAM_CODEC = StreamCodec.of(
                (buf, o) -> {
                    STATUS_CODEC.encode(buf, o.status);
                    buf.writeBoolean(o.enabled);
                    ExtraCodecUtils.nullable(InvestmentSnapshot.STREAM_CODEC).encode(buf, o.snapshot);
                    buf.writeVarInt(o.markets.size());
                    for (InvestmentSettingsRequest.MarketRow r : o.markets) InvestmentSettingsRequest.MarketRow.STREAM_CODEC.encode(buf, r);
                    ExtraCodecUtils.nullable(InvestmentHistory.Page.STREAM_CODEC).encode(buf, o.closed);
                    ExtraCodecUtils.nullable(InvestmentHistory.Page.STREAM_CODEC).encode(buf, o.events);
                },
                buf -> {
                    Status status = STATUS_CODEC.decode(buf);
                    boolean enabled = buf.readBoolean();
                    InvestmentSnapshot snapshot = ExtraCodecUtils.nullable(InvestmentSnapshot.STREAM_CODEC).decode(buf);
                    int n = buf.readVarInt();
                    List<InvestmentSettingsRequest.MarketRow> rows = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) rows.add(InvestmentSettingsRequest.MarketRow.STREAM_CODEC.decode(buf));
                    return new OutputData(status, enabled, snapshot, rows,
                            ExtraCodecUtils.nullable(InvestmentHistory.Page.STREAM_CODEC).decode(buf),
                            ExtraCodecUtils.nullable(InvestmentHistory.Page.STREAM_CODEC).decode(buf));
                });

        static OutputData of(Status status)
        {
            return new OutputData(status, false, null, List.of(), null, null);
        }
    }

    @Override
    public String getRequestTypeID() { return InvestmentAdminRequest.class.getName(); }

    @Override
    protected OutputData getDefaultResponse() { return OutputData.of(Status.FAILED); }

    /**
     * Both admin flags are needed: BankSystem opens the bank screen, StockMarket guards the investment tools
     * (design section 11).
     *
     * @return true when the player is a BankSystem admin and a StockMarket admin
     */
    public static boolean mayAdminister(@Nullable UUID player)
    {
        return player != null && BACKEND_INSTANCES.MARKET_MANAGER.getSync().isStockmarketAdmin(player)
                && BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().isBanksystemAdmin(player);
    }

    @Override
    public CompletableFuture<OutputData> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        if (in.accountNr < 0 && !in.save)
        {
            // SM-486: the feature query (does the Investments tab show?) is read-only and needed by every player; only
            // the status tells admins apart. BankSystem's Investments button stays admin-only because it checks
            // isInvestmentEnabled && isInvestmentAdmin (StockMarketClientBridge). No WARN: every client probes.
            InvestmentManager m = BACKEND_INSTANCES.INVESTMENT_MANAGER;
            if (!NetworkGate.isManagementReadAllowed(slaveID, "InvestmentAdminRequest#GET"))
                return CompletableFuture.completedFuture(OutputData.of(Status.NO_PERMISSION));
            if (m == null || !getServerBankManager().isMaster())
                return CompletableFuture.completedFuture(OutputData.of(Status.NOT_MASTER));
            return CompletableFuture.completedFuture(new OutputData(mayAdminister(playerSender) ? Status.OK : Status.NO_PERMISSION,
                    m.isEnabled(), null, List.of(), null, null));
        }
        if (!mayAdminister(playerSender))
        {
            warn("Rejected investment admin request from " + getPlayerName(playerSender) + ": no permission");
            return CompletableFuture.completedFuture(OutputData.of(Status.NO_PERMISSION));
        }
        if (!(in.save ? NetworkGate.isMutatingCallAllowed(slaveID, "InvestmentAdminRequest")
                : NetworkGate.isManagementReadAllowed(slaveID, "InvestmentAdminRequest#GET")))
            return CompletableFuture.completedFuture(OutputData.of(Status.NO_PERMISSION));
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        if (manager == null || !getServerBankManager().isMaster())
            return CompletableFuture.completedFuture(OutputData.of(Status.NOT_MASTER));
        if (in.accountNr < 0)
            return CompletableFuture.completedFuture(new OutputData(Status.OK, manager.isEnabled(), null, List.of(), null, null));

        Status status = Status.OK;
        if (in.save)
        {
            String name = getPlayerName(playerSender);
            InvestmentManager.AdminResult r = manager.applyAdminActions(in.accountNr, in.revision, in.actions, playerSender, name);
            status = switch (r)
            {
                case OK -> Status.OK;
                case NO_ACCOUNT -> Status.NO_ACCOUNT;
                case REVISION_CHANGED -> Status.REVISION_CHANGED;
                case INVALID -> Status.INVALID;
            };
            info("Investment admin " + name + " saved " + in.actions.size() + " action(s) on account " + in.accountNr + ": " + r);
            if (status == Status.NO_ACCOUNT) return CompletableFuture.completedFuture(OutputData.of(status));
        }
        else if (BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getSync().getBankAccount(in.accountNr) == null)
            return CompletableFuture.completedFuture(OutputData.of(Status.NO_ACCOUNT));
        return load(manager, in.accountNr, status);
    }

    /** The current state of the account for the answer (also used by the in-game tests). */
    public static CompletableFuture<OutputData> load(InvestmentManager manager, int accountNr, Status status)
    {
        InvestmentSnapshot snapshot = manager.snapshot(accountNr);
        List<InvestmentSettingsRequest.MarketRow> rows = InvestmentSettingsRequest.answer(true, "", manager,
                BACKEND_INSTANCES.SERVER_SETTINGS, BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManager()).markets();
        return manager.historyPage(accountNr, InvestmentHistory.PageKind.CLOSED, 0, HISTORY_ROWS, false)
                .thenCombine(manager.historyPage(accountNr, InvestmentHistory.PageKind.EVENTS, 0, HISTORY_ROWS, false),
                        (closed, events) -> new OutputData(status, manager.isEnabled(), snapshot, rows, closed, events));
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
