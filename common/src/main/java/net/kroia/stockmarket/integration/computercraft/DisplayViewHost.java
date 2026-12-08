package net.kroia.stockmarket.integration.computercraft;

import net.kroia.banksystem.util.ItemID;
import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * SM-447: the display block behind a {@link DisplayViewLogic}. Plain interface, so tests can stub it. The apply methods
 * may be called from any thread; the implementation moves the change onto the server thread.
 */
public interface DisplayViewHost {

    /** The player who placed the display, or null when it was placed without one (every call then answers "no owner"). */
    @Nullable UUID owner();

    /** The "I want" item of the shown market, or null when the display shows nothing yet. */
    @Nullable ItemID market();

    /** The pair ("I have" / currency) item, or null when the display shows an item/money market. */
    @Nullable ItemID pair();

    boolean autoScale();

    /** The stored chart view tag (viewX, viewY, viewW, viewH, zoom, candleDeltaMs, autoScaleY), or null when none is stored. */
    @Nullable CompoundTag view();

    /** Shows the price chart of {@code market} / {@code pair} (pair null = item/money). A market change drops the stored view. */
    void applyMarket(ItemID market, @Nullable ItemID pair);

    /** Switches the Y auto-scale of the chart on or off. */
    void applyAutoScale(boolean on);

    /** Replaces the stored chart view and pushes it to the clients. */
    void applyView(CompoundTag view);
}
