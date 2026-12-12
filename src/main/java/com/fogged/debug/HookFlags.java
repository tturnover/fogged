package com.fogged.debug;

/**
 * Whether each of fogged's {@code require = 0} mixin injectors has run this session: set by the injector
 * the moment it runs, whatever it then does, and read by {@link MixinHealthCheck} and the debug overlay.
 *
 * <p>The flags live here, not on the mixins: Mixin merges a mixin's members into its target class and
 * rejects any new non-private static field there. And not on {@link MixinHealthCheck}, which is client
 * only, while the Advanced Weather injectors run on a dedicated server too. Nothing here names a class
 * of either side.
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
