package com.fogged.debug;

/**
 * Whether each require=0 injector has run this session, read by MixinHealthCheck and the debug overlay. Here
 * because mixins can't add static fields to their targets and MixinHealthCheck is client only, while the
 * Advanced Weather injectors also run on a server.
 */
public final class HookFlags {
    private HookFlags() {
    }

    // LevelRendererMixin: sky, weather, rain splashes, clouds, and the terrain pass's fog re-assert.
    public static volatile boolean skyFired;
    public static volatile boolean weatherFired;
    public static volatile boolean rainTickFired;
    /** Rain splashes landing on the murk's surface, not the ground under it. Runs only while it rains. */
    public static volatile boolean splashFired;
    public static volatile boolean cloudsFired;
    /** The terrain-pass fog re-assert; without it another mod's fog override wins (see FogModifier). */
    public static volatile boolean terrainFogFired;
    /** The same re-assert on Sodium's own terrain draw (see SodiumCompatibility). */
    public static volatile boolean sodiumFogFired;

    // Advanced Weather: its shelter test (asked by its weather particles and overlays), and its sky tests
    // for hail, sandstorms and lightning -- those last run only when that weather comes.
    public static volatile boolean advancedWeatherShelterFired;
    public static volatile boolean advancedWeatherSkyFired;
    public static volatile boolean advancedWeatherHailFired;

    // Particle Rain: where its weather spawns from, and each drop stopping at the murk. Only while it rains.
    public static volatile boolean particleRainHeightFired;
    public static volatile boolean particleRainWeatherFired;
}
