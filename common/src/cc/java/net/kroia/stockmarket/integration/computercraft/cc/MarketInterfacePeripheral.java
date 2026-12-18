package net.kroia.stockmarket.integration.computercraft.cc;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import net.kroia.banksystem.integration.computercraft.cc.LuaArgs;
import net.kroia.banksystem.integration.computercraft.cc.LuaAwait;
import net.kroia.stockmarket.integration.computercraft.MarketInterfaceLogic;
import net.kroia.stockmarket.minecraft.entity.custom.MarketInterfaceBlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * Lua face of the Market Interface block, type "market_interface". Loaded only when CC: Tweaked is installed (the loader
 * glue registers it). All logic is in {@link MarketInterfaceLogic}; this class only reads arguments and waits for the
 * result (BankSystem's {@link LuaAwait}, which yields on a slave). The account number is always the first argument of the
 * trading calls, and an item is an ItemID number or a name (BankSystem's {@link LuaArgs#item}); invalid arguments throw a Lua error, refusals return {@code nil, errorText}.
 */
public final class MarketInterfacePeripheral implements IPeripheral {

    private final MarketInterfaceBlockEntity block;

    public MarketInterfacePeripheral(MarketInterfaceBlockEntity block) {
        this.block = block;
    }

    @Override
    public String getType() {
        return "market_interface";
    }

    @Override
    public boolean equals(@Nullable IPeripheral other) {
        return other instanceof MarketInterfacePeripheral p && p.block == block;
    }

    @Override
    public Object getTarget() {
        return block;
    }

    @LuaFunction(mainThread = true)
    public final MethodResult accounts(IComputerAccess computer) {
        return LuaAwait.await(computer, block.getLogic().accounts());
    }

    @LuaFunction(mainThread = true)
    public final MethodResult list(IComputerAccess computer) {
        return LuaAwait.await(computer, block.getLogic().list());
    }

    @LuaFunction(mainThread = true)
    public final MethodResult price(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().price(LuaArgs.item(args, 0)));
    }

    /** bookVolume(item, price [, endPrice]): the book volume at one price or over a price range, always positive. */
    @LuaFunction(mainThread = true)
    public final MethodResult bookVolume(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().bookVolume(LuaArgs.item(args, 0), args.getDouble(1), args.optDouble(2).orElse(null)));
    }

    /** volume(item, startTime, endTime): traded volume over whole candles, returns volume, fromTime, toTime. */
    @LuaFunction(mainThread = true)
    public final MethodResult volume(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().volume(LuaArgs.item(args, 0), args.getDouble(1), args.getDouble(2)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult buy(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().buy(LuaArgs.account(args, 0), LuaArgs.item(args, 1), LuaArgs.positive(args, 2)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult sell(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().sell(LuaArgs.account(args, 0), LuaArgs.item(args, 1), LuaArgs.positive(args, 2)));
    }

    /** limit(account, item, amount, price): positive amount buys, negative sells. */
    @LuaFunction(mainThread = true)
    public final MethodResult limit(IComputerAccess computer, IArguments args) throws LuaException {
        double amount = args.getDouble(2);
        if (amount == 0 || Double.isNaN(amount) || Double.isInfinite(amount))
            throw new LuaException("bad argument #3 (amount must be a non-zero number)");
        return LuaAwait.await(computer, block.getLogic().limit(LuaArgs.account(args, 0), LuaArgs.item(args, 1), amount, LuaArgs.positive(args, 3)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult orders(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().orders(LuaArgs.account(args, 0)));
    }

    @LuaFunction(mainThread = true)
    public final MethodResult cancel(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, block.getLogic().cancel(args.getLong(0)));
    }
}
