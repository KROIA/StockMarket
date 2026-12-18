package net.kroia.stockmarket.networking.stream;

import net.kroia.modutilities.networking.client_server.streaming.GenericStream;
import net.kroia.stockmarket.investment.InvestmentManager;
import net.kroia.stockmarket.investment.InvestmentSnapshot;
import net.kroia.stockmarket.util.StockMarketGenericStream;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * SM-433: live values of one investment account (context = account number), as {@link InvestmentSnapshot}. Sent at
 * most every 500 ms and only when the snapshot changed. Runs on the master; the subscriber must be allowed to use the
 * account (checked on every update), and a stream through an untrusted slave is stopped (the slave sets the UUID).
 */
public class InvestmentAccountStream extends StockMarketGenericStream<Integer, InvestmentSnapshot>
{
    private static final long UPDATE_INTERVAL_MS = 500;

    private long lastUpdateMs;
    private @Nullable UUID playerUUID;
    private @Nullable InvestmentSnapshot current;

    @Override
    public GenericStream<Integer, InvestmentSnapshot> copy() { return new InvestmentAccountStream(); }

    @Override
    public String getStreamTypeID() { return InvestmentAccountStream.class.getName(); }

    @Override
    public void onStartStreamSendingOnSever()
    {
        playerUUID = getRequestorPlayerUUID();
        current = null;
        lastUpdateMs = 0;
    }

    @Override
    public void onStopStreamSendingOnServer() {}

    @Override
    protected void updateOnServer()
    {
        long now = System.currentTimeMillis();
        if (now - lastUpdateMs < UPDATE_INTERVAL_MS) return;
        lastUpdateMs = now;
        InvestmentManager manager = BACKEND_INSTANCES.INVESTMENT_MANAGER;
        Integer accountNr = getContextData();
        if (playerUUID == null || manager == null || accountNr == null || !isStreamTrustAllowed("InvestmentAccountStream")
                || manager.checkAccess(accountNr, playerUUID) != InvestmentManager.Result.SUCCESS)
        {
            stopStream();
            return;
        }
        InvestmentSnapshot snapshot = manager.snapshot(accountNr);
        if (!snapshot.equals(current))
        {
            current = snapshot;
            sendPacket();
        }
    }

    @Override
    public InvestmentSnapshot provideStreamPacketOnServer() { return current; }

    @Override
    public void encodeContextData(RegistryFriendlyByteBuf buffer, Integer context) { ByteBufCodecs.VAR_INT.encode(buffer, context); }

    @Override
    public Integer decodeContextData(RegistryFriendlyByteBuf buffer) { return ByteBufCodecs.VAR_INT.decode(buffer); }

    @Override
    public void encodeData(RegistryFriendlyByteBuf buffer, InvestmentSnapshot data) { InvestmentSnapshot.STREAM_CODEC.encode(buffer, data); }

    @Override
    public InvestmentSnapshot decodeData(RegistryFriendlyByteBuf buffer) { return InvestmentSnapshot.STREAM_CODEC.decode(buffer); }
}
