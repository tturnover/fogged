package com.fogged.client;

import java.util.List;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.air.BreathHandler;
import com.fogged.item.FogWalker;
import com.fogged.registry.ModParticles;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Murk drawn into a fog walker's filter while it is breathing through it, the nozzle filter's puffs at the
 * chest, so anyone can see the suit at work.
 */
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class FogWalkerPuffs {
    private static final double FILTER_UP = 18.0 / 16.0;      // the filter cube's centre on the suit model
    private static final double FILTER_FORWARD = 4.0 / 16.0;
    private static final double SPREAD = 0.3;                  // how far out a puff starts
    private static final double PULL = 0.04;                   // blocks a tick toward the filter
    private static final double MAX_DIST_SQ = 32.0 * 32.0;     // players farther than this show none
    private static final int MAX_PLAYERS = 64;
    private static final int BREATH = 80;                      // ticks a breath takes, in and out, as at rest
    private static final int INHALE = 24;                      // the first part of it, when murk is drawn in
    private static final int PUFF_EVERY = 6;                   // ticks between puffs while drawing in

    private static float[] lastColour;
    private static ColorParticleOption puff;

    private FogWalkerPuffs() {
    }

    @SubscribeEvent
    static void onClientTick(ClientTickEvent.Post event) {
        assert event != null : "no tick event";
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.isPaused() || mc.player == null) {
            return;
        }
        List<? extends Player> players = level.players();
        int n = Math.min(players.size(), MAX_PLAYERS);
        for (int i = 0; i < n; i++) {
            Player p = players.get(i);
            if (p.distanceToSqr(mc.player) <= MAX_DIST_SQ && FogWalker.filtering(p) && BreathHandler.breathingMurk(p)) {
                inhale(level, p);
            }
        }
    }

    // In the rhythm of breathing: a few puffs drawn into the filter as the wearer breathes in, then none
    // while they breathe out. Each player breathes on their own beat.
    private static void inhale(ClientLevel level, Player p) {
        long beat = Math.floorMod(level.getGameTime() + p.getId() * 37L, (long) BREATH);
        if (beat >= INHALE || beat % PUFF_EVERY != 0) {
            return;
        }
        RandomSource rand = level.random;
        float yaw = p.yBodyRot * Mth.DEG_TO_RAD;
        double fx = p.getX() - Mth.sin(yaw) * FILTER_FORWARD;
        double fy = p.getY() + FILTER_UP * (p.isCrouching() ? 0.85 : 1.0);
        double fz = p.getZ() + Mth.cos(yaw) * FILTER_FORWARD;
        double ox = (rand.nextDouble() - 0.5) * 2.0 * SPREAD;
        double oy = (rand.nextDouble() - 0.5) * 2.0 * SPREAD;
        double oz = (rand.nextDouble() - 0.5) * 2.0 * SPREAD;
        double len = Math.max(1.0E-3, Math.sqrt(ox * ox + oy * oy + oz * oz));
        level.addParticle(particle(), fx + ox, fy + oy, fz + oz, -ox / len * PULL, -oy / len * PULL, -oz / len * PULL);
    }

    // The foam colour's puff, remade only when the colour changes: the nozzle filter's drawn-in murk.
    private static ColorParticleOption particle() {
        float[] c = Config.foamColor();
        assert c != null && c.length >= 3 : "no foam colour";
        if (c != lastColour || puff == null) {
            lastColour = c;
            puff = ColorParticleOption.create(ModParticles.PUFF.get(), c[0], c[1], c[2]);
        }
        return puff;
    }
}
