package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.networking.NetworkGate;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-433: moves money of an investment account: bank ↔ main balance or main balance ↔ the isolated pool of an item.
 * Runs on the master (slaves forward it); refused for untrusted slaves like orders. The sender must be the personal
 * owner of the bank account or a member with deposit and withdraw permission.
 */
public class InvestmentTransferRequest extends StockMarketGenericRequest<InvestmentTransferRequest.InputData, InvestmentManager.Result>
{
    /**
     * @param accountNr bank / investment account number
     * @param kind      the direction
     * @param itemID    the item for the isolated transfers ({@link ItemID#INVALID_ID} for bank transfers)
     * @param amount    raw money, > 0
     */
    public record InputData(int accountNr, InvestmentManager.TransferKind kind, ItemID itemID, long amount)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, InputData::accountNr,
                ExtraCodecUtils.enumStreamCodec(InvestmentManager.TransferKind.class), InputData::kind,
                ItemID.STREAM_CODEC, InputData::itemID,
                ByteBufCodecs.VAR_LONG, InputData::amount,
                InputData::new);
    }

    static final StreamCodec<RegistryFriendlyByteBuf, InvestmentManager.Result> RESULT_CODEC =
            ExtraCodecUtils.enumStreamCodec(InvestmentManager.Result.class);

    @Override
    public String getRequestTypeID() { return InvestmentTransferRequest.class.getName(); }

    @Override
    protected InvestmentManager.Result getDefaultResponse() { return InvestmentManager.Result.NO_PERMISSION; }

    @Override
    public CompletableFuture<InvestmentManager.Result> handleOnMasterServer(InputData input, String slaveID, @Nullable UUID playerSender)
    {
        InvestmentManager.Result result = gate(this, slaveID, playerSender, input.accountNr, "InvestmentTransferRequest");
        if (result == InvestmentManager.Result.SUCCESS)
            result = BACKEND_INSTANCES.INVESTMENT_MANAGER.transfer(input.accountNr, input.kind, input.itemID, input.amount, playerSender);
        return CompletableFuture.completedFuture(result);
    }

    /**
     * Shared check of the investment requests: a player sender that may interact with the market, a trusted slave,
     * the manager present (master) and the sender's right on the account.
     */
    static InvestmentManager.Result gate(StockMarketGenericRequest<?, ?> request, String slaveID, @Nullable UUID playerSender,
                                         int accountNr, String label)
    {
        if (playerSender == null || (request.needsRoutingToMaster() && !MultiServerUtils.canInteractWithStockMarket(playerSender)))
            return InvestmentManager.Result.NO_PERMISSION;
        if (!NetworkGate.isMutatingCallAllowed(slaveID, label))
            return InvestmentManager.Result.NO_PERMISSION;
        if (BACKEND_INSTANCES.INVESTMENT_MANAGER == null)
            return InvestmentManager.Result.DISABLED;
        return BACKEND_INSTANCES.INVESTMENT_MANAGER.checkAccess(accountNr, playerSender);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) { InputData.STREAM_CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, InvestmentManager.Result output) { RESULT_CODEC.encode(buf, output); }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) { return InputData.STREAM_CODEC.decode(buf); }

    @Override
    public InvestmentManager.Result decodeOutput(RegistryFriendlyByteBuf buf) { return RESULT_CODEC.decode(buf); }
}
