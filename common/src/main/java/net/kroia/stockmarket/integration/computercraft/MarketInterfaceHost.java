package net.kroia.stockmarket.integration.computercraft;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** The block entity behind a {@link MarketInterfaceLogic}: it only knows its owner. Plain interface, so tests can stub it. */
public interface MarketInterfaceHost {

    /** The player who placed the block, or null when it was placed without one (every call then answers "no owner"). */
    @Nullable UUID owner();
}
