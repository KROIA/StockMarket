package net.kroia.stockmarket.util;

import dev.architectury.platform.Platform;

import java.util.Collection;
import java.util.function.Predicate;

/**
 * SM-523: "is that other mod installed?", for default content that belongs to another mod
 * (news events with {@code requiredMods}, mod-specific market preset categories).
 */
public final class ModPresence {

    /** The lookup by mod id. Only tests replace it (to fake mods) and must restore it. */
    public static volatile Predicate<String> isLoaded = ModPresence::platformLoaded;

    private ModPresence() {
    }

    /** Without a mod loader (offline tests run the shipped events, which name mods) nothing is loaded. */
    private static boolean platformLoaded(String modId) {
        try {
            return Platform.isModLoaded(modId);
        } catch (RuntimeException | AssertionError | LinkageError e) {
            return false;
        }
    }

    /**
     * @param modIds mod ids
     * @return true if every one of them is loaded (also for an empty collection)
     */
    public static boolean allLoaded(Collection<String> modIds) {
        return modIds.stream().allMatch(isLoaded);
    }
}
