package com.fogged.compat;

import com.fogged.debug.HookFlags;

import net.neoforged.fml.ModList;

/**
 * Sodium's loaded flag and health check; only the optional SodiumChunkLayerMixin names Sodium. That mixin
 * exists because Sodium overwrites renderSectionLayer, leaving the vanilla-side fog hook to mixin order;
 * everything else fogged draws bypasses Sodium.
 */
public final class SodiumCompatibility {

    private static final boolean SODIUM = ModList.get().isLoaded("sodium");

    private SodiumCompatibility() {
    }

    /** True when Sodium is installed, and therefore owns the terrain draw. */
    public static boolean loaded() {
        return SODIUM;
    }

    /**
     * True when Sodium is installed but its terrain hook has never run -- the murk fog is then at the
     * mercy of whichever mixin won on renderSectionLayer. Best-effort, same caveat as MixinHealthCheck:
     * it also reads true before the first terrain draw of the session.
     */
    public static boolean hookMissing() {
        return SODIUM && !HookFlags.fired(HookFlags.Hook.SODIUM_FOG);
    }
}
