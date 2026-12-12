package com.fogged.debug;

import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Whether each require=0 injector has run this session, read by MixinHealthCheck and the debug overlay. Here
 * because mixins can't add static fields to their targets, and the Advanced Weather injectors also run on a server.
 */
public final class HookFlags {
    private HookFlags() {
    }

    /** Each require=0 injector; some run only in their weather or with their mod (see MixinHealthCheck). */
    public enum Hook {
        SKY, WEATHER, RAIN_TICK, SPLASH, CLOUDS,
        /** The terrain-pass fog re-assert; without it another mod's fog override wins (see FogModifier). */
        TERRAIN_FOG,
        /** The same re-assert on Sodium's own terrain draw (see SodiumCompatibility). */
        SODIUM_FOG,
        ADVANCED_WEATHER_SHELTER, ADVANCED_WEATHER_SKY, ADVANCED_WEATHER_HAIL,
        PARTICLE_RAIN_HEIGHT, PARTICLE_RAIN_WEATHER
    }

    private static final Hook[] HOOKS = Hook.values();
    private static final AtomicIntegerArray FIRED = new AtomicIntegerArray(HOOKS.length);

    /** Marks {@code hook} as having run; any thread. */
    public static void fire(Hook hook) {
        assert hook != null;
        if (hook != null) {
            FIRED.set(hook.ordinal(), 1);
        }
    }

    /** Whether {@code hook} has run this session. */
    public static boolean fired(Hook hook) {
        assert hook != null;
        return hook != null && FIRED.get(hook.ordinal()) != 0;
    }
}
