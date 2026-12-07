package net.kroia.stockmarket.neoforge;

import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

/** Stand-in for builds without the CC: Tweaked integration (src/nocc): nothing to register. */
public final class NeoForgeComputerCraft {

    private NeoForgeComputerCraft() {}

    public static void register(RegisterCapabilitiesEvent event) {}
}
