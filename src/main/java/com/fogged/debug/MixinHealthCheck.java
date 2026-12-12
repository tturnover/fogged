package com.fogged.debug;

import com.fogged.Fogged;
import com.fogged.compat.SodiumCompatibility;

import com.fogged.mixin.LevelRendererMixin;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Warns once if a require=0 injector hasn't run some time into play, so a renderer conflict that silently
 * degraded a hook gets noticed. It can't tell a failed mixin from an unreached hook (clouds switched off), so
 * it means worth investigating.
 */
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class MixinHealthCheck {
    private static final int CHECK_AFTER_TICKS = 400; // ~20 seconds
    // The hooks that run only in the rain are checked once it has rained this long in the session.
    private static final int CHECK_AFTER_RAIN_TICKS = 400;

    static final boolean ADVANCED_WEATHER = net.neoforged.fml.ModList.get().isLoaded("advancedweather");
    static final boolean PARTICLE_RAIN = net.neoforged.fml.ModList.get().isLoaded("particlerain");

    private static int ticks = 0;
    private static int rainTicks = 0;
    private static boolean checked = false;
    private static boolean rainChecked = false;

    private MixinHealthCheck() {
    }

    @SubscribeEvent
    static void onClientTick(ClientTickEvent.Post event) {
        assert event != null : "no event";
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        if (level == null || checked && rainChecked) {
            return;
        }
        if (!checked && ++ticks >= CHECK_AFTER_TICKS) {
            checked = true;
            checkAlways();
        }
        if (!rainChecked && level.isRaining() && ++rainTicks >= CHECK_AFTER_RAIN_TICKS) {
            rainChecked = true;
            checkInRain();
        }
    }

    // The hooks every session reaches within the first ticks.
    private static void checkAlways() {
        assert HookFlags.Hook.values().length > 0 : "no hooks";
        assert Minecraft.getInstance() != null : "no client";
        warnIfNotFired("LevelRenderer.renderSky", HookFlags.fired(HookFlags.Hook.SKY), "sky suppression under the murk");
        warnIfNotFired("LevelRenderer.renderSnowAndRain", HookFlags.fired(HookFlags.Hook.WEATHER), "rain/snow suppression under the murk");
        warnIfNotFired("LevelRenderer.tickRain", HookFlags.fired(HookFlags.Hook.RAIN_TICK), "rain-splash suppression under the murk");
        warnIfNotFired("LevelRenderer.renderClouds", HookFlags.fired(HookFlags.Hook.CLOUDS),
                "cloud suppression under the murk (also stays unfired if your own Clouds option is Off)");
        warnIfNotFired("LevelRenderer.renderSectionLayer", HookFlags.fired(HookFlags.Hook.TERRAIN_FOG),
                "the murk fog re-assert, which is what keeps the fog from being overwritten by another "
                        + "mod injecting at the return of FogRenderer.setupFog");
        if (SodiumCompatibility.loaded()) {
            // Sodium overwrites renderSectionLayer, so the vanilla flag above says nothing about
            // whether the terrain it actually draws is being fogged.
            warnIfNotFired("SodiumWorldRenderer.drawChunkLayer", HookFlags.fired(HookFlags.Hook.SODIUM_FOG),
                    "the murk fog re-assert on Sodium's terrain draw, without which the world under the "
                            + "plane can stay clear out to the render distance");
        }
    }

    // The hooks that run only while it rains. Advanced Weather's sky tests for hail, sandstorms and
    // lightning wait for that weather, so they are shown on the debug overlay, not checked here.
    private static void checkInRain() {
        assert HookFlags.Hook.values().length > 0 : "no hooks";
        assert Minecraft.getInstance() != null : "no client";
        if (!PARTICLE_RAIN) { // Particle Rain draws its own splashes, and vanilla's never run
            warnIfNotFired("LevelRenderer.tickRain's splash height", HookFlags.fired(HookFlags.Hook.SPLASH),
                    "rain splashing on the murk's surface rather than the ground under it");
        }
        if (ADVANCED_WEATHER) {
            warnIfNotFired("Advanced Weather's PlayerChecks.isShielded", HookFlags.fired(HookFlags.Hook.ADVANCED_WEATHER_SHELTER),
                    "Advanced Weather's storms staying out of the murk");
        }
        if (PARTICLE_RAIN) {
            warnIfNotFired("Particle Rain's ParticleSpawner.getHeight", HookFlags.fired(HookFlags.Hook.PARTICLE_RAIN_HEIGHT),
                    "Particle Rain spawning its weather over the murk's surface");
            warnIfNotFired("Particle Rain's WeatherParticle.tick", HookFlags.fired(HookFlags.Hook.PARTICLE_RAIN_WEATHER),
                    "Particle Rain's drops stopping at the murk's surface");
        }
    }

    private static void warnIfNotFired(String method, boolean fired, String feature) {
        if (fired) {
            return;
        }
        Fogged.LOGGER.warn("Fogged: {} never ran when it should have -- {} may not work with the mods in this "
                + "pack. This is a best-effort heuristic (it can't fully rule out the hook simply not being "
                + "reached yet) but is worth investigating if you notice that going wrong in game.",
                method, feature);
    }
}
