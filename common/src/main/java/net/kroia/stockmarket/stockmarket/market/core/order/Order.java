package net.kroia.stockmarket.stockmarket.market.core.order;

import net.kroia.modutilities.NbtCompat;

import net.kroia.banksystem.BankSystemModSettings;
import net.kroia.banksystem.util.ItemID;
import net.kroia.modutilities.networking.ExtraCodecUtils;
import net.kroia.modutilities.persistence.ServerSaveable;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.data.table.record.OrderRecordStruct;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public class Order implements ServerSaveable
{
    public enum Type
    {
        MARKET,
        LIMIT,
        INTER_MARKET,
    }

    /**
     * T-191: source of persisted order IDs. Persisted by {@code ServerMarketManager} ("meta" list);
     * see {@link #restoreOrderIdCounter(long)} for the crash-safe start value.
     */
    private static final AtomicLong NEXT_ORDER_ID = new AtomicLong(System.currentTimeMillis());

    long orderID;               // T-191: persisted monotonic ID of a player order, 0 = not assigned (bot orders, legacy orders until first use)
    long loggedFilledVolume;    // T-191: filledVolume already written to the BankSystem ledger
    long loggedTransferredMoney;// T-191: transferredMoney already written to the BankSystem ledger
    @NotNull ItemID itemID;     // The ID for which ServerMarket the item gets traded

    @Nullable UUID orderExecutor; // The players UUID who executed the order. If null -> bot order
    int bankAccountNr;          // The bank account on which this order gets executed on

    Type type;                  // The type of order

    long targetVolume;          // The amount of items being traded.
                                //   Positive value -> buy order.
                                //   Negative value -> sell order.

    long filledVolume;          // The amount of items that have been transferred from/to the stockmarket

    long startPrice;            // The price on which the order has been placed
                                //   For Limit-Orders this is the limit price
                                //   For ServerMarket-Orders this is the price the stockmarket had when the order has
                                //   been placed

    long time;                  // The timestamp when the order was placed

    long transferredMoney;      // The amount of money that has been transferred while executing the order
                                //   Negative value -> buy order.
                                //   Positive value -> sell order.

    // The raw money CreateOrderRequest locked for this buy order. A market buy locks at the market
    // price of that moment, which the order does not store. Saved with the order; 0 = not set
    // (sell and bot orders, old saves), then getOpenMoneyReservation() uses volume x startPrice.
    long originalLockedMoney = 0L;

    // SM-317: set by the player cancel paths right before the order is finished, so the OrderHistory
    // row records STATUS_CANCELLED_BY_PLAYER. Non-persistent: only read in the same call.
    transient boolean cancelledByPlayer = false;

    // SM-432: investment marker. An investment order has no executor (so it takes the bot-order path: no bank
    // lock, no bank settlement, no player flow, no order history, no ledger) but belongs to an investment
    // account, and the matching engine reports every fill to the IInvestmentFillListener. Never persisted:
    // the investment manager places its resting orders again after a restart.
    transient int investmentAccountNr = 0;
    // SM-462: leg of an index position: the index's number, 0 = a direct position. Never persisted.
    transient int investmentIndexId = 0;


    /**
     * ----------------------------------------------
     *          Note to volume values
     * ----------------------------------------------
     * All volume values are always in respect to the owners bank account.
     * A positive volume means that the value on the players bank account grows.
     * A negative volume means that the value on the players bank account shrinks.
     *
     * - The targetVolume is positive for buy order
     * - The filledVolume is a value in between [0, targetVolume]
     * - The transferredMoney is negative for buy order (assuming the price for the item is positive)
     *
     *
     */


    public static final StreamCodec<RegistryFriendlyByteBuf, Order> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public void encode(RegistryFriendlyByteBuf buf, Order data) {
            //ByteBufCodecs.VAR_LONG.encode(buf, data.getOrderID());
            ItemID.STREAM_CODEC.encode(buf, data.getItemID());
            ExtraCodecUtils.nullable(UUIDUtil.STREAM_CODEC).encode(buf, data.getExecutorPlayerUUID());
            ByteBufCodecs.INT.encode(buf, data.getBankAccountNr());
            ExtraCodecUtils.enumStreamCodec(Type.class).encode(buf, data.getType());
            ByteBufCodecs.VAR_LONG.encode(buf, data.getTargetVolume());
            ByteBufCodecs.VAR_LONG.encode(buf, data.getStartPrice());
            ByteBufCodecs.VAR_LONG.encode(buf, data.getFilledVolume());
            ByteBufCodecs.VAR_LONG.encode(buf, data.getTransferredMoney());
            ByteBufCodecs.VAR_LONG.encode(buf, data.getTime());
            ByteBufCodecs.VAR_LONG.encode(buf, data.getOrderID());
        }
        @Override
        public @NotNull Order decode(RegistryFriendlyByteBuf buf) {
            //long orderID = buf.readLong();
            ItemID itemID = ItemID.STREAM_CODEC.decode(buf);
            @Nullable UUID orderExecutor = ExtraCodecUtils.nullable(UUIDUtil.STREAM_CODEC).decode(buf);
            int bankAccountNr = ByteBufCodecs.INT.decode(buf);
            Type type = ExtraCodecUtils.enumStreamCodec(Type.class).decode(buf);
            long volume = ByteBufCodecs.VAR_LONG.decode(buf);
            long price = ByteBufCodecs.VAR_LONG.decode(buf);
            long filledVolume = ByteBufCodecs.VAR_LONG.decode(buf);
            long transferredMoney = ByteBufCodecs.VAR_LONG.decode(buf);
            long time = ByteBufCodecs.VAR_LONG.decode(buf);
            Order order = new Order(itemID, orderExecutor, bankAccountNr, type, volume, filledVolume, price, time, transferredMoney);
            order.orderID = ByteBufCodecs.VAR_LONG.decode(buf);
            return order;
        }
    };
   /* public record Data(ItemID itemID, UUID orderExecutor, int bankAccountNr, Type type, long volume, long price,
                       long filledVolume, long transferredMoney, long time)
    {

    }*/

    // Player order
    public Order(@NotNull ItemID itemID, @NotNull Type type, long volume, long price, long time, @NotNull UUID orderExecutor, int bankAccountNr)
    {
        this(itemID, orderExecutor, bankAccountNr, type, volume,0,price,time,0);
    }

    // Bot order
    public Order(@NotNull ItemID itemID, @NotNull Type type, long volume, long price, long time) // Bot order
    {
        this(itemID, null, 0, type, volume,0,price,time,0);
    }
    /**
     * SM-432: investment order. Settles outside the bank (like a bot order) and reports its fills to the
     * market's investment fill listener.
     *
     * @param investmentAccountNr number of the investment account the order belongs to, must be &gt; 0
     */
    public static Order createInvestmentOrder(@NotNull ItemID itemID, @NotNull Type type, long volume, long price, long time, int investmentAccountNr)
    {
        Order order = new Order(itemID, type, volume, price, time);
        order.investmentAccountNr = investmentAccountNr;
        return order;
    }

    /**
     * SM-462: investment order that is one leg of an index position. Its fills go to the index position instead of
     * the account's direct position of the item.
     *
     * @param indexId the index's number, &gt; 0
     */
    public static Order createInvestmentOrder(@NotNull ItemID itemID, @NotNull Type type, long volume, long price, long time, int investmentAccountNr, int indexId)
    {
        Order order = createInvestmentOrder(itemID, type, volume, price, time, investmentAccountNr);
        order.investmentIndexId = indexId;
        return order;
    }

    private Order(@NotNull ItemID itemID, @Nullable UUID orderExecutor, int bankAccountNr, Type type, long targetVolume, long filledVolume, long startPrice, long time, long transferredMoney )
    {
        this.itemID = itemID;
        this.type = type;
        this.targetVolume = targetVolume;
        this.filledVolume = filledVolume;
        this.startPrice = startPrice;
        this.time = time;
        this.orderExecutor = orderExecutor;
        this.bankAccountNr = bankAccountNr;
        this.transferredMoney = transferredMoney;
    }



    private Order()
    {
        itemID = null;
    }

    /*public Order.Data  getData()
    {
        return new Data(itemID, orderExecutor, bankAccountNr, type, targetVolume,
                startPrice, filledVolume, transferredMoney, time);
    }*/

    public static Order createFromNBT(CompoundTag tag)
    {
        Order order = new Order();
        if(order.load(tag))
            return order;
        return null;
    }


    /**
     * Builds the OrderHistory row of this finished order. Call only once the order is final
     * (consumed or cancelled): the finish time is taken now and the status from the fill state.
     */
    public OrderRecordStruct getHistoricalRecord()
    {
        return toHistoricalRecord(null, orderID == 0 ? null : orderID, getFinalStatus());
    }

    /**
     * SM-317: shared row builder for regular orders and inter-market legs.
     *
     * @param interMarketGroupID group ID of an inter-market leg, null for a regular order
     * @param recordOrderID      value of the {@code order_id} column, null if none
     * @param finalStatus        one of the {@code OrderRecordStruct.STATUS_*} codes
     * @return the row, with finish time = now, limit price = {@code startPrice} (0 for market orders)
     *         and wanted volume = {@code targetVolume}
     */
    OrderRecordStruct toHistoricalRecord(@Nullable UUID interMarketGroupID, @Nullable Long recordOrderID, int finalStatus)
    {
        return new OrderRecordStruct(itemID.getShort(), bankAccountNr, orderExecutor, type.ordinal(), filledVolume,
                getAverageExecutionPrice(), time, interMarketGroupID, recordOrderID,
                System.currentTimeMillis(), isMarketOrder() ? 0L : startPrice, targetVolume, finalStatus);
    }

    /**
     * SM-317: how this finished order ended. Filled when the whole target volume was filled, otherwise
     * cancelled by the player if {@link #markCancelledByPlayer()} was called, else cancelled by the system.
     *
     * @return one of the {@code OrderRecordStruct.STATUS_*} codes
     */
    int getFinalStatus()
    {
        if (isFilled()) return OrderRecordStruct.STATUS_FILLED;
        return cancelledByPlayer ? OrderRecordStruct.STATUS_CANCELLED_BY_PLAYER : OrderRecordStruct.STATUS_CANCELLED_BY_SYSTEM;
    }

    /** SM-317: marks this order as cancelled by its owner; call right before the cancel bookkeeping runs. */
    public void markCancelledByPlayer()
    {
        cancelledByPlayer = true;
    }

    /**
     * T-191: the persisted order ID, used as ledger reference {@code sm:order:<id>} and stored in the
     * OrderHistory {@code order_id} column.
     *
     * @return the ID, or 0 if none was assigned yet (bot orders, inter-market legs, legacy orders)
     */
    public long getOrderID()
    {
        return orderID;
    }

    /**
     * T-191: gives this order the next ID from the global counter if it has none yet. Called when the
     * master accepts a player order, and lazily for orders loaded from saves that predate order IDs.
     *
     * @return the (possibly new) order ID
     */
    public long assignOrderIdIfMissing()
    {
        if (orderID == 0)
            orderID = NEXT_ORDER_ID.getAndIncrement();
        return orderID;
    }

    /** @return the ID the next {@link #assignOrderIdIfMissing()} hands out (persisted by the market manager) */
    public static long getNextOrderId()
    {
        return NEXT_ORDER_ID.get();
    }

    /**
     * T-191: restores the ID counter on load. The start value is never below the current wall clock
     * in ms, so IDs handed out after the last save stay unique even if the server crashed before
     * saving the counter (as long as fewer than 1000 orders per second were placed on average).
     *
     * @param savedNextId the persisted counter value, 0 if none
     */
    public static void restoreOrderIdCounter(long savedNextId)
    {
        NEXT_ORDER_ID.set(Math.max(savedNextId, System.currentTimeMillis()));
    }

    /** @return filled volume already covered by ledger rows (T-191) */
    public long getLoggedFilledVolume()
    {
        return loggedFilledVolume;
    }

    /** @return transferred money already covered by ledger rows (T-191) */
    public long getLoggedTransferredMoney()
    {
        return loggedTransferredMoney;
    }

    /** T-191: marks the current fill state as written to the ledger. */
    public void markLedgerLogged()
    {
        loggedFilledVolume = filledVolume;
        loggedTransferredMoney = transferredMoney;
    }
    public @NotNull ItemID getItemID()
    {
        return itemID;
    }
    public @Nullable UUID getExecutorPlayerUUID()
    {
        return orderExecutor;
    }
    public int getBankAccountNr()
    {
        return bankAccountNr;
    }
    /** @return true for an investment order (SM-432); it is also a bot order as far as the bank is concerned */
    public boolean isInvestmentOrder()
    {
        return investmentAccountNr > 0;
    }
    /** @return SM-462: the index number when the order is a leg of an index position, 0 otherwise */
    public int getInvestmentIndexId()
    {
        return investmentIndexId;
    }
    /** @return the investment account number of an investment order, 0 otherwise */
    public int getInvestmentAccountNr()
    {
        return investmentAccountNr;
    }
    public boolean isBotOrder()
    {
        return orderExecutor == null;
    }
    public boolean isPlayerOrder()
    {
        return orderExecutor != null;
    }
    public Type getType()
    {
        return type;
    }
    public long getTargetVolume()
    {
        return targetVolume;
    }
    public long getFilledVolume()
    {
        return filledVolume;
    }
    public long getRemainingVolume()
    {
        return targetVolume - filledVolume;
    }
    public long getStartPrice()
    {
        return startPrice;
    }
    public long getTime()
    {
        return time;
    }
    public long getTransferredMoney()
    {
        return transferredMoney;
    }

    /**
     * @return the money amount CreateOrderRequest locked in the buyer's money bank at
     *         placement time, or 0 if never set (e.g. bot orders, sell orders, orders
     *         constructed outside CreateOrderRequest). Callers should treat 0 as
     *         "unknown — fall back to the price×volume formula" (see
     *         {@code ServerMarket.unlockRemainingFunds}).
     */
    public long getOriginalLockedMoney()
    {
        return originalLockedMoney;
    }

    /**
     * Records the raw money amount locked at placement time. Called by
     * CreateOrderRequest after a successful {@code moneyBank.lockAmount(...)} so the
     * cancel-remainder refund path can compute the correct unlock amount for MARKET
     * buy orders (whose {@code startPrice} is 0 and cannot be used to back-compute
     * the reservation).
     */
    public void setOriginalLockedMoney(long value)
    {
        this.originalLockedMoney = value;
    }

    /**
     * SM-537: what is left of this buy order's own money lock (raw): the locked amount minus the
     * money already spent. 0 for sell orders. Call it before {@link #edit} books a new fill.
     */
    public long getOpenMoneyReservation()
    {
        long total = originalLockedMoney > 0 ? originalLockedMoney
                : (long)Math.ceil((double)targetVolume * startPrice / BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR);
        return Math.max(0, total + transferredMoney); // transferredMoney is negative for buys
    }

    /**
     * SM-542: what a sell order (or inter-market sell leg) still has locked in items (raw): the unfilled rest.
     * 0 for buy orders.
     */
    public long getOpenItemReservation()
    {
        return Math.max(0, -getRemainingVolume());
    }

    public long getAverageExecutionPrice()
    {
        if (filledVolume == 0) return 0;
        return -transferredMoney * BankSystemModSettings.ITEM_FRACTION_SCALE_FACTOR / filledVolume;
    }

    public boolean isBuyOrder()
    {
        return targetVolume > 0;
    }
    public boolean isSellOrder()
    {
        return targetVolume < 0;
    }
    public boolean isFilled()
    {
        // Use >= instead of == to handle rounding overfill from inter-market execution
        return Math.abs(filledVolume) >= Math.abs(targetVolume);
    }
    public boolean isMarketOrder()
    {
        return type == Type.MARKET;
    }
    public boolean isLimitOrder()
    {
        return type == Type.LIMIT;
    }


    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder();
        sb.append(itemID.toString());
        sb.append(", ");
        sb.append(type.toString());
        sb.append(", TargetVolume=");
        sb.append(targetVolume);
        sb.append(", FilledVolume=");
        sb.append(filledVolume);
        sb.append(", StartPrice=");
        sb.append(startPrice);
        sb.append(", Time=");
        sb.append(time);
        sb.append(", TransferredMoney=");
        sb.append(transferredMoney);
        return sb.toString();
    }

    /**
     * For saving pending order
     * @param tag
     * @return true if succeeded
     */
    @Override
    public boolean save(CompoundTag tag) {
        tag.putShort("ItemID", itemID.getShort());
        if(orderExecutor != null)
            NbtCompat.putUUID(tag, "orderExecutor", orderExecutor);
        tag.putInt("bankAccountNr", bankAccountNr);
        tag.putInt("Type", type.ordinal());
        tag.putLong("TargetVolume", targetVolume);
        tag.putLong("FilledVolume", filledVolume);
        tag.putLong("StartPrice", startPrice);
        tag.putLong("Time", time);
        tag.putLong("TransferredMoney", transferredMoney);
        // T-191 (absent in older saves -> 0: the ID is assigned on first use, the first ledger row covers all earlier fills)
        tag.putLong("OrderID", orderID);
        tag.putLong("LoggedFilledVolume", loggedFilledVolume);
        tag.putLong("LoggedTransferredMoney", loggedTransferredMoney);
        if (originalLockedMoney > 0)
            tag.putLong("OriginalLockedMoney", originalLockedMoney);
        return true;
    }

    @Override
    public boolean load(CompoundTag tag) {
        if(tag == null) {
            StockMarketMod.LOGGER.error("[Order]: Can't load Order from NBT tag: tag is null");
            return false;
        }

        if(!tag.contains("ItemID") ||
           !tag.contains("Type") ||
           !tag.contains("TargetVolume") ||
           !tag.contains("FilledVolume") ||
           !tag.contains("StartPrice") ||
           !tag.contains("Time") ||
           !tag.contains("TransferredMoney")) {
            StockMarketMod.LOGGER.error("[Order]: Can't load Order from NBT tag: missing required fields");
            return false;
        }

        itemID = new ItemID(NbtCompat.getShort(tag, "ItemID"));
        if(tag.contains("orderExecutor"))
            orderExecutor = NbtCompat.getUUID(tag, "orderExecutor");
        else
            orderExecutor = null;
        bankAccountNr = tag.contains("bankAccountNr") ? NbtCompat.getInt(tag, "bankAccountNr") : 0;
        int typeOrdinal = NbtCompat.getInt(tag, "Type");
        if (typeOrdinal < 0 || typeOrdinal >= Type.values().length)
            return false;
        type = Type.values()[typeOrdinal];
        targetVolume = NbtCompat.getLong(tag, "TargetVolume");
        filledVolume = NbtCompat.getLong(tag, "FilledVolume");
        startPrice = NbtCompat.getLong(tag, "StartPrice");
        time = NbtCompat.getLong(tag, "Time");
        transferredMoney = NbtCompat.getLong(tag, "TransferredMoney");
        orderID = tag.contains("OrderID") ? NbtCompat.getLong(tag, "OrderID") : 0;
        loggedFilledVolume = tag.contains("LoggedFilledVolume") ? NbtCompat.getLong(tag, "LoggedFilledVolume") : 0;
        loggedTransferredMoney = tag.contains("LoggedTransferredMoney") ? NbtCompat.getLong(tag, "LoggedTransferredMoney") : 0;
        originalLockedMoney = tag.contains("OriginalLockedMoney") ? NbtCompat.getLong(tag, "OriginalLockedMoney") : 0;
        return true;
    }




    //
    // --------------------------------------------------------------------------------
    //
    //                      ServerMarket Internal Functions below
    //                DO NOT USE THEM OUTSIDE THE CORE MARKET CODE!
    //
    // --------------------------------------------------------------------------------
    //



    /**
     * This function is used to edit this order after a fill has taken pace
     * @param addFilledVolume
     * @param addTransferedMoney
     */
    public void edit(long addFilledVolume, long addTransferedMoney)
    {
        filledVolume += addFilledVolume;
        transferredMoney += addTransferedMoney;
    }

    /**
     * In special usecases (Inter-ServerMarket-Trades) this access is needed
     * @param newTargetVolume
     */
    public void editTargetVolume(long newTargetVolume)
    {
        targetVolume = newTargetVolume;
    }
}
