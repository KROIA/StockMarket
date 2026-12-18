package net.kroia.stockmarket.investment;

import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * SM-443: one admin action on an investment account, queued on the admin screen and sent as part of a list with the
 * account's revision ({@code InvestmentAdminRequest}). Applied by {@link InvestmentManager#applyAdminActions}.
 *
 * @param kind    what to do
 * @param item    the item for the item actions, {@link ItemID#INVALID_ID} otherwise
 * @param orderId CANCEL_ORDER: the resting order's number, -1 = the item's stop loss
 * @param amount  SET_*_BALANCE: the new balance (raw money, &ge; 0)
 * @param flag    LOCK_*: true = lock, false = unlock
 */
public record InvestmentAdminAction(Kind kind, ItemID item, long orderId, long amount, boolean flag)
{
    /** The actions of the admin screen (design section 11). */
    public enum Kind
    {
        /** Ends the position at the last price without an order; its orders and stop loss go with it. */
        CLOSE_POSITION,
        /** Cancels a resting order or the stop loss. */
        CANCEL_ORDER,
        /** The player can change nothing for the item. */
        LOCK_ITEM,
        /** The player can place no orders and move no money. */
        LOCK_ACCOUNT,
        /** Sets the main balance; creates or removes money. */
        SET_MAIN_BALANCE,
        /** Sets the isolated balance of an item; creates or removes money. */
        SET_ISOLATED_BALANCE,
        /** Closes everything and moves all money to the bank account. */
        PAY_OUT,
        /** Deletes positions, orders and money without paying out. */
        CLEAR_ACCOUNT
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, InvestmentAdminAction> STREAM_CODEC = StreamCodec.composite(
            ExtraCodecUtils.enumStreamCodec(Kind.class), InvestmentAdminAction::kind,
            ItemID.STREAM_CODEC, InvestmentAdminAction::item,
            ByteBufCodecs.VAR_LONG, InvestmentAdminAction::orderId,
            ByteBufCodecs.VAR_LONG, InvestmentAdminAction::amount,
            ByteBufCodecs.BOOL, InvestmentAdminAction::flag,
            InvestmentAdminAction::new);

    /** @return an action with no item, order, amount or flag */
    public static InvestmentAdminAction of(Kind kind)
    {
        return new InvestmentAdminAction(kind, ItemID.INVALID_ID, 0, 0, false);
    }

    /** @return an action on an item */
    public static InvestmentAdminAction of(Kind kind, ItemID item, long orderId, long amount, boolean flag)
    {
        return new InvestmentAdminAction(kind, item, orderId, amount, flag);
    }
}
