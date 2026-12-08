package net.kroia.stockmarket.networking.request;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.stockmarket.investment.InvestmentHistory;
import net.kroia.stockmarket.investment.InvestmentHistory.Page;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.util.StockMarketGenericRequest;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * SM-435: one page of an investment account's history (closed positions, fills or events), newest first. With
 * {@code markRead} the account's events are marked read after the page was built, so the page still shows which were
 * new. Runs on the master (slaves forward it); refused for untrusted slaves like the other investment requests.
 * Answers null when the sender may not use the account.
 */
public class InvestmentHistoryRequest extends StockMarketGenericRequest<InvestmentHistoryRequest.InputData, @Nullable Page>
{
    /**
     * @param accountNr bank / investment account number
     * @param kind      closed positions, fills or events
     * @param offset    rows to skip from the newest
     * @param limit     rows at most (capped at {@link InvestmentHistory#MAX_PAGE})
     * @param markRead  events only: mark all events read
     * @param item      SM-436: closed positions and fills only: just this item; null = all items
     */
    public record InputData(int accountNr, InvestmentHistory.PageKind kind, int offset, int limit, boolean markRead,
                            @Nullable ItemID item)
    {
        public static final StreamCodec<RegistryFriendlyByteBuf, InputData> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, InputData::accountNr,
                ExtraCodecUtils.enumStreamCodec(InvestmentHistory.PageKind.class), InputData::kind,
                ByteBufCodecs.VAR_INT, InputData::offset,
                ByteBufCodecs.VAR_INT, InputData::limit,
                ByteBufCodecs.BOOL, InputData::markRead,
                ExtraCodecUtils.nullable(ItemID.STREAM_CODEC), InputData::item,
                InputData::new);

        /** All items. */
        public InputData(int accountNr, InvestmentHistory.PageKind kind, int offset, int limit, boolean markRead)
        {
            this(accountNr, kind, offset, limit, markRead, null);
        }
    }

    private static final StreamCodec<RegistryFriendlyByteBuf, InvestmentHistory.Page> OUTPUT_CODEC =
            ExtraCodecUtils.nullable(InvestmentHistory.Page.STREAM_CODEC);

    @Override
    public String getRequestTypeID() { return InvestmentHistoryRequest.class.getName(); }

    @Override
    protected @Nullable Page getDefaultResponse() { return null; }

    @Override
    public CompletableFuture<@Nullable Page> handleOnMasterServer(InputData in, String slaveID, @Nullable UUID playerSender)
    {
        if (InvestmentTransferRequest.gate(this, slaveID, playerSender, in.accountNr, "InvestmentHistoryRequest") != InvestmentManager.Result.SUCCESS)
            return CompletableFuture.completedFuture(null);
        return BACKEND_INSTANCES.INVESTMENT_MANAGER.historyPage(in.accountNr, in.kind, in.offset, in.limit, in.markRead, in.item);
    }

    @Override
    public void encodeInput(RegistryFriendlyByteBuf buf, InputData input) { InputData.STREAM_CODEC.encode(buf, input); }

    @Override
    public void encodeOutput(RegistryFriendlyByteBuf buf, @Nullable Page output) { OUTPUT_CODEC.encode(buf, output); }

    @Override
    public InputData decodeInput(RegistryFriendlyByteBuf buf) { return InputData.STREAM_CODEC.decode(buf); }

    @Override
    public @Nullable Page decodeOutput(RegistryFriendlyByteBuf buf) { return OUTPUT_CODEC.decode(buf); }
}
