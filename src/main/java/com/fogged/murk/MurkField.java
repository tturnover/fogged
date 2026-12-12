package com.fogged.murk;

import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.MurkConfig;
import com.fogged.air.Shelter;
import com.fogged.zone.MurkZone;
import com.fogged.zone.MurkZones;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Where the murk is, the one place every rule and renderer asks: under the open surface except over a
 * MurkZone's columns, with air bodies as holes (Shelter). Rules ask inMurk, breathing and works so all agree;
 * the view asks foggedView, moved by fogStartRaise.
 */
public final class MurkField {
    /** Where the drawn fog starts over the surface, in blocks: a little above it, so the plane is never seen from under the fog's start. */
    public static final double FOG_START_RAISE = 0.15;


    private MurkField() {}

    // ================================================================================================
    // Heights
    // ================================================================================================

    /** World Y of the open surface: the murk's top everywhere no zone lowers it. */
    public static double openSurface(Level level) {
        return MurkSchedule.surface(level);
    }

    /** Highest block Y under the open surface (its centre below it). */
    public static int openTopBlock(Level level) {
        return (int) Math.floor(openSurface(level) - 0.5);
    }

    /** Highest block Y the murk changes the world at in open murk: the open top less the untouched dead zone. */
    public static int activeTopBlock(Level level) {
        return openTopBlock(level) - MurkConfig.WORLD_CHANGE_SKIP.getAsInt();
    }

    /**
     * World Y of the murk's top over the column at {@code x}, {@code z}: the open surface, or a zone's floor
     * where one lowers it ({@code -2^31} where one clears it).
     */
    public static double surface(Level level, double x, double z) {
        double open = openSurface(level);
        int floor = MurkZones.floorAt(level, Mth.floor(x), Mth.floor(z));
        return floor < open ? floor : open;
    }

    /** Whether {@code point} is in the open air a zone holds down in the murk (over its floor, under the open surface). */
    public static boolean inZone(Level level, Vec3 point) {
        return inZone(level, point.x, point.y, point.z);
    }

    /** {@link #inZone(Level, Vec3)} at a point given by its coordinates. */
    public static boolean inZone(Level level, double x, double y, double z) {
        int floor = MurkZones.floorAt(level, Mth.floor(x), Mth.floor(z));
        return floor != MurkZones.NONE && y >= floor;
    }

    // ================================================================================================
    // The rules
    // ================================================================================================

    /** Whether world point {@code x}, {@code y}, {@code z} is under the murk's top there, shelter or not. */
    public static boolean under(Level level, double x, double y, double z) {
        return Config.dimensionEnabled(level) && y < surface(level, x, z);
    }

    /** {@link #under} at a world point. */
    public static boolean under(Level level, Vec3 p) {
        return under(level, p.x, p.y, p.z);
    }

    /** {@link #under} at the world-space centre of a block (a ship's, where the ship floats). */
    public static boolean under(Level level, BlockPos pos) {
        return under(level, PlaneSensor.worldCenter(level, pos));
    }

    /** Whether world point {@code p} is in the murk: under its top there, in no shelter. */
    public static boolean inMurk(Level level, Vec3 p) {
        return under(level, p) && !Shelter.isBreathable(level, p);
    }

    /**
     * True when eyes at {@code x}, {@code eyeY}, {@code z} are under the murk: EFFECTS_DIP under its top
     * there, so a head skimming the surface is spared. Shelter or not.
     */
    public static boolean eyesUnder(Level level, double x, double eyeY, double z) {
        return under(level, x, eyeY + Config.EFFECTS_DIP, z);
    }

    /** {@link #eyesUnder} at an entity's eyes. */
    public static boolean eyesUnder(Entity entity) {
        return eyesUnder(entity.level(), entity.getX(), entity.getEyeY(), entity.getZ());
    }

    /**
     * Whether {@code entity} breathes the murk: eyes under it ({@link #eyesUnder}) and in no shelter. What
     * suffocates a player or a mob, chills and parches them, and sends a mob running.
     */
    public static boolean breathing(Entity entity) {
        return eyesUnder(entity) && !Shelter.breathes(entity);
    }

    /**
     * Whether the murk works on the block at {@code pos}: its world-space centre lower than the dead zone
     * under the murk's top over it (worldChangeSkip), and in no shelter. Judged against the top over that
     * column, so a zone's floor has its dead zone as the open surface does.
     */
    public static boolean works(Level level, BlockPos pos) {
        if (PlaneSensor.onSubLevel(level, pos)) {
            Vec3 c = PlaneSensor.worldCenter(level, pos);
            return under(level, c.x, c.y + MurkConfig.WORLD_CHANGE_SKIP.getAsInt(), c.z) && !Shelter.shelters(level, pos);
        }
        double x = pos.getX() + 0.5, y = pos.getY() + 0.5, z = pos.getZ() + 0.5;
        return under(level, x, y + MurkConfig.WORLD_CHANGE_SKIP.getAsInt(), z) && !Shelter.shelters(level, pos);
    }

    /**
     * How deep world point {@code p} is under the murk's top there, in depthScalingBlocks steps: 0 at or
     * over it, fractional, so the depth scaling eases in instead of jumping at every step.
     */
    private static double depthSteps(Level level, Vec3 p) {
        if (!Config.synced(AirConfig.DEPTH_SCALING) || !Config.dimensionEnabled(level)) {
            return 0.0;
        }
        double step = Config.synced(AirConfig.DEPTH_SCALING_BLOCKS);
        if (step <= 0.0) {
            return 0.0;
        }
        double below = surface(level, p.x, p.z) - p.y;
        return below <= 0.0 ? 0.0 : below / step;
    }

    /** Air-loss multiplier at world point {@code p}: compounds +percent per step of depth. */
    public static double depthAirFactor(Level level, Vec3 p) {
        double steps = depthSteps(level, p);
        return steps <= 0.0 ? 1.0 : Math.pow(1.0 + Config.synced(AirConfig.DEPTH_SCALING_PERCENT) / 100.0, steps);
    }

    /**
     * Air-reach multiplier at world point {@code p} (a filter's sphere, an intake's draw): compounds
     * -percent per step of depth, so a filter far under the surface reaches only a stub of a sphere.
     */
    public static double depthRadiusFactor(Level level, Vec3 p) {
        double steps = depthSteps(level, p);
        return steps <= 0.0 ? 1.0 : Math.pow(Math.max(0.0, 1.0 - Config.synced(AirConfig.DEPTH_SCALING_PERCENT) / 100.0), steps);
    }

    // ================================================================================================
    // The view
    // ================================================================================================

    /**
     * True when a camera (or a particle) at {@code x}, {@code y}, {@code z} is on the fog's side of the
     * plane: under it, the line moved by fogStartRaise. For drawing only --
     * the fog, the plane, the weather, the motes -- never for what the murk does.
     */
    public static boolean foggedView(Level level, double x, double y, double z) {
        if (!Config.dimensionEnabled(level)) {
            return false;
        }
        return y < surface(level, x, z) + FOG_START_RAISE;
    }

    public static boolean foggedView(Level level, Vec3 p) {
        return foggedView(level, p.x, p.y, p.z);
    }

    /** {@link #foggedView} at the world-space centre of a block (a ship's, where the ship floats). */
    public static boolean foggedView(Level level, BlockPos pos) {
        return foggedView(level, PlaneSensor.worldCenter(level, pos));
    }
}
