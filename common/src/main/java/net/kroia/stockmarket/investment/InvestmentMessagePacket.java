package net.kroia.stockmarket.investment;

import net.kroia.modutilities.UtilitiesPlatform;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.modutilities.networking.multi_server.ForwardPacketContext;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.util.StockMarketNetworkPacket;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
//import net.minecraft.resources.ResourceLocation; // mc<=1.21.10
import net.minecraft.resources.Identifier; // mc>=1.21.11
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.UUID;

/**
 * SM-435: a translatable chat line of the investment engine for the members of an account (margin call, liquidation,
 * fill, admin action; design section 8). The master shows it to the members online on the master and relays it to
 * every slave, which shows it to the members online there. BankSystem's cross-server message carries plain text only,
 * hence this packet. Never sent to a client: a slave turns it into a system chat message.
 */
public class InvestmentMessagePacket extends StockMarketNetworkPacket
{
    //public static final Type<InvestmentMessagePacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(StockMarketMod.MOD_ID, "investment_message_packet")); // mc<=1.21.10
    public static final Type<InvestmentMessagePacket> TYPE = new Type<>(Identifier.fromNamespaceAndPath(StockMarketMod.MOD_ID, "investment_message_packet")); // mc>=1.21.11

    public static final StreamCodec<RegistryFriendlyByteBuf, InvestmentMessagePacket> STREAM_CODEC = StreamCodec.composite(
            ExtraCodecUtils.listStreamCodec(UUIDUtil.STREAM_CODEC), p -> p.recipients,
            ComponentSerialization.STREAM_CODEC, p -> p.message,
            InvestmentMessagePacket::new);

    private final List<UUID> recipients;
    private final Component message;

    public InvestmentMessagePacket(List<UUID> recipients, Component message)
    {
        this.recipients = recipients;
        this.message = message;
    }

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() { return TYPE; }

    /**
     * Shows the message to the recipients online on this server and relays it to the slaves (no-op unless this is a
     * multi-server master).
     *
     * @param recipients the players who may see it (the account's members)
     * @param message    the translatable line
     */
    public static void send(List<UUID> recipients, Component message)
    {
        InvestmentMessagePacket packet = new InvestmentMessagePacket(recipients, message);
        packet.showLocally();
        packet.broadcastToSlaves();
    }

    private void showLocally()
    {
        MinecraftServer server = UtilitiesPlatform.getServer();
        if (server == null) return;
        for (UUID uuid : recipients)
        {
            ServerPlayer p = server.getPlayerList().getPlayer(uuid);
            if (p != null) p.sendSystemMessage(message);
        }
    }

    /** Slave: the line for the recipients online here. */
    @Override
    protected void handleOnSlave(ForwardPacketContext context) { showLocally(); }
}
