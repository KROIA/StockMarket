package net.kroia.stockmarket.integration.computercraft;

import net.kroia.banksystem.integration.computercraft.settings.InterfaceSettings;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/** The block entity behind a {@link MarketInterfaceLogic}: its owner and its settings. Plain interface, so tests can stub it. */
public interface MarketInterfaceHost {

    /** The player who placed the block, or null when it was placed without one (every call then answers "no owner"). */
    @Nullable UUID owner();

    /** Which accounts the scripts see and what they may do on them (rights, max order size); checked on every call. */
    InterfaceSettings settings();
}
