package com.fogged.murk;

import com.fogged.Config;
import com.fogged.zone.MurkZone;
import com.fogged.zone.MurkZones;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Where the murk is: the one place every rule and every renderer asks. Both sides.
 *
 * <p>The murk fills everything below its surface. The surface stands at one height across the world
 * (the <em>open</em> surface, rising and falling with the schedule), except over the columns of a
 * {@link MurkZone}, where it is lowered to the zone's floor or taken away altogether. Air bodies under
 * the murk -- rooms, pockets, filter spheres -- are holes in it, asked of {@link com.fogged.air.Shelter}.
 */
public final class MurkField {

    private MurkField() {}

    /** World Y of the open surface: the murk's top everywhere no zone lowers it. */
    public static double openSurface(Level level) {
        return Config.breathHeight(level) + Config.PLANE_SURFACE_OFFSET;
    }

    /** Highest block Y under the open surface (its centre below it). */
    public static int openTopBlock(Level level) {
        return (int) Math.floor(openSurface(level) - 0.5);
    }

    /** Highest block Y the murk changes the world at: the open top less the untouched dead zone. */
    public static int activeTopBlock(Level level) {
        return openTopBlock(level) - Config.WORLD_CHANGE_SKIP.getAsInt();
    }

    /**
     * World Y of the murk's top over the column at {@code x}, {@code z}: the open surface, or a zone's floor
     * where one lowers it ({@code -2^31} where one clears it). With flipFog the murk hangs overhead and no
     * zone opens anything in it.
     */
    public static double surface(Level level, double x, double z) {
        double open = openSurface(level);
        if (Config.synced(Config.FLIP_FOG)) {
            return open;
        }
        int floor = MurkZones.floorAt(level, Mth.floor(x), Mth.floor(z));
        return floor < open ? floor : open;
    }

    /** Whether {@code point} is in the open air a zone holds down in the murk (over its floor, under the open surface). */
    public static boolean inZone(Level level, Vec3 point) {
        if (Config.synced(Config.FLIP_FOG)) {
            return false;
        }
        int floor = MurkZones.floorAt(level, Mth.floor(point.x), Mth.floor(point.z));
        return floor != MurkZones.NONE && point.y >= floor;
    }

    /**
     * True when eyes at {@code x}, {@code eyeY}, {@code z} breathe the murk: EFFECTS_DIP under its top there.
     * Gameplay's side of the line, without the visual fogStartRaise that {@link #fogged} folds in.
     */
    public static boolean eyesUnder(Level level, double x, double eyeY, double z) {
        return Config.dimensionEnabled(level) && eyeY < surface(level, x, z) - Config.EFFECTS_DIP;
    }

    /** {@link #eyesUnder} at an entity's eyes. */
    public static boolean eyesUnder(Entity entity) {
        return eyesUnder(entity.level(), entity.getX(), entity.getEyeY(), entity.getZ());
    }

    /**
     * True when a camera (or anything) at {@code x}, {@code y}, {@code z} is on the murk's side of its
     * surface: under it normally, over it with flipFog. Shared by the fog override, the plane, the weather
     * and the mobs, so they all agree.
     */
    public static boolean fogged(Level level, double x, double y, double z) {
        if (!Config.dimensionEnabled(level)) {
            return false;
        }
        double line = surface(level, x, z) + Config.synced(Config.FOG_START_RAISE);
        return (y < line) != Config.synced(Config.FLIP_FOG);
    }

    public static boolean fogged(Level level, Vec3 p) {
        return fogged(level, p.x, p.y, p.z);
    }

    /** {@link #fogged} at the world-space centre of a block (a ship's, where the ship floats). */
    public static boolean fogged(Level level, BlockPos pos) {
        return fogged(level, PlaneSensor.worldCenter(level, pos));
    }
}
