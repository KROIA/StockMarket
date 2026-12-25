package net.kroia.stockmarket.integration.computercraft.cc;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.lua.MethodResult;
import dan200.computercraft.api.peripheral.IComputerAccess;
import net.kroia.banksystem.integration.computercraft.cc.DrawingPeripheral;
import net.kroia.banksystem.integration.computercraft.cc.LuaArgs;
import net.kroia.banksystem.integration.computercraft.drawing.DrawingLogic;
import net.kroia.banksystem.integration.computercraft.cc.LuaAwait;
import net.kroia.stockmarket.integration.computercraft.DisplayViewLogic;
import net.kroia.stockmarket.minecraft.entity.custom.StockMarketDisplayBlockEntity;

/**
 * SM-447: Lua face of the StockMarket display block, type "market_display" (no owner, any script may control any display; view control and drawing: the drawing methods come from BankSystem's {@link DrawingPeripheral}). Loaded only when
 * CC: Tweaked is installed. A computer next to any block of a display screen drives the whole screen: every call goes to the
 * screen's controller block. All logic is in {@link DisplayViewLogic}; invalid arguments throw a Lua error, refusals
 * return {@code nil, errorText}.
 */
public final class MarketDisplayPeripheral extends DrawingPeripheral {

    private final StockMarketDisplayBlockEntity block;

    public MarketDisplayPeripheral(StockMarketDisplayBlockEntity block) {
        this.block = block;
    }

    @Override
    public String getType() {
        return "market_display";
    }

    @Override
    public Object getTarget() {
        return block;
    }

    /** The state lives in the controller block of the screen; a block outside any screen uses itself. */
    private DisplayViewLogic logic() {
        return block.target().getViewLogic();
    }

    /** The drawing state lives in the controller block too. */
    @Override
    protected DrawingLogic drawingLogic() {
        return block.target().getDrawingLogic();
    }

    /** getMarket() -> {item, id, pairItem, pairId, autoScale}, or {index, autoScale} while it shows an index. */
    @LuaFunction(mainThread = true)
    public final MethodResult getMarket(IComputerAccess computer) {
        return LuaAwait.await(computer, logic().getMarket());
    }

    /** setMarket(item): the "I want" item (ItemID number or name). Drops the stored view. */
    @LuaFunction(mainThread = true)
    public final MethodResult setMarket(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, logic().setMarket(LuaArgs.item(args, 0)));
    }

    /** SM-488: setPair(item, pairItem): sets the market ("I want") and the "I have" item of an item/item chart in one call. */
    @LuaFunction(mainThread = true)
    public final MethodResult setPair(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, logic().setPair(LuaArgs.item(args, 0), LuaArgs.item(args, 1)));
    }

    /** SM-500: setIndex(nameOrId): shows an investment index (number or name, no pair mode). Drops the stored view. */
    @LuaFunction(mainThread = true)
    public final MethodResult setIndex(IComputerAccess computer, IArguments args) throws LuaException {
        Object index = args.get(0);
        if (!(index instanceof Number || index instanceof String))
            throw new LuaException("bad argument #1 (index number or name expected)");
        return LuaAwait.await(computer, logic().setIndex(index));
    }

    /** clearPair(): back to the item/money chart. */
    @LuaFunction(mainThread = true)
    public final MethodResult clearPair(IComputerAccess computer) {
        return LuaAwait.await(computer, logic().clearPair());
    }

    /** setAutoScale(on): the Y axis follows the visible candles. */
    @LuaFunction(mainThread = true)
    public final MethodResult setAutoScale(IComputerAccess computer, IArguments args) throws LuaException {
        return LuaAwait.await(computer, logic().setAutoScale(args.getBoolean(0)));
    }

    /** setView(candles, back, minPrice, maxPrice [, timeframeMs]): see {@link DisplayViewLogic#setView}. */
    @LuaFunction(mainThread = true)
    public final MethodResult setView(IComputerAccess computer, IArguments args) throws LuaException {
        Long timeframe = args.optLong(4).orElse(null);
        return LuaAwait.await(computer, logic().setView(args.getDouble(0), args.getDouble(1), args.getDouble(2), args.getDouble(3), timeframe));
    }

    /** getView() -> {candles, back, minPrice, maxPrice, timeframeMs, autoScale} or nothing. */
    @LuaFunction(mainThread = true)
    public final MethodResult getView(IComputerAccess computer) {
        return LuaAwait.await(computer, logic().getView());
    }
}
