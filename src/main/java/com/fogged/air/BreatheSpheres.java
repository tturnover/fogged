package com.fogged.air;

import com.fogged.murk.FogEscapeGoal;
import com.fogged.murk.MobSuppressor;
import com.fogged.murk.PlaneSensor;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Breathing spheres opened by nozzle filters, each published with its world-space centre (a filter on a ship
 * sits at plot coordinates) and radius, keyed per dimension by plot position. A linear scan suits the handful
 * there are; each side keeps its own map, so an integrated server's sides don't evict each other.
 */
public final class BreatheSpheres {

    /** A sphere of clean air about {@code center}. */
    private record Sphere(Vec3 center, double radius) {

        boolean contains(double x, double y, double z) {
            double dx = x - center.x, dy = y - center.y, dz = z - center.z;
            return dx * dx + dy * dy + dz * dz <= radius * radius;
        }
    }

    private static final Map<ResourceKey<Level>, Map<BlockPos, Sphere>> SERVER = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Map<BlockPos, Sphere>> CLIENT = new ConcurrentHashMap<>();

    private static Map<ResourceKey<Level>, Map<BlockPos, Sphere>> side(Level level) {
        return level.isClientSide ? CLIENT : SERVER;
    }

    /** Publish/refresh a sphere at a world-space {@code center}. A radius {@code <= 0} removes it. */
    public static void set(Level level, BlockPos pos, Vec3 center, double radius) {
        assert level != null && pos != null : "sphere without a level or block";
        if (radius <= 0.0 || center == null) {
            remove(level, pos);
            return;
        }
        Map<BlockPos, Sphere> dim = side(level).computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        Sphere next = new Sphere(center, radius);
        Sphere was = dim.put(pos.immutable(), next);
        if (!next.equals(was)) {
            version++;
        }
    }

    /** Goes up whenever a sphere comes, goes or changes, on either side. */
    private static volatile int version;

    public static int version() {
        return version;
    }

    /** Drop a sphere (block removed / chunk unloaded / fan stopped). */
    public static void remove(Level level, BlockPos pos) {
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim != null && dim.remove(pos.immutable()) != null) {
            version++;
        }
    }

    /** True when {@code point} lies within any active sphere in this level. */
    public static boolean isBreathable(Level level, Vec3 point) {
        return isBreathable(level, point.x, point.y, point.z);
    }

    /** As {@link #isBreathable(Level, Vec3)}, for a point given by its coordinates. */
    public static boolean isBreathable(Level level, double x, double y, double z) {
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim == null || dim.isEmpty()) {
            return false;
        }
        for (Sphere s : dim.values()) {
            if (s.contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the block at {@code pos} stands in breathable air, and so is none of the murk's
     * business: inside a nozzle filter's sphere the world is left as it is above the surface --
     * nothing snuffed, scoured or turned into anything else.
     *
     * <p>Judged at the block's world-space centre, so a block riding a Sable sub-level is judged where
     * the contraption actually floats rather than where its plot sits (see {@link PlaneSensor}).
     */
    public static boolean shelters(Level level, BlockPos pos) {
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim == null || dim.isEmpty()) {
            return false; // no filter is running: the common case, and free
        }
        return isBreathable(level, PlaneSensor.worldCenter(level, pos));
    }

    /**
     * The centre of the sphere nearest point (a column's middle at its height), or null past maxDist;
     * FogEscapeGoal aims a mob at it, not the rim, which drifts as the sphere breathes.
     */
    public static Vec3 nearestCenter(Level level, Vec3 point, double maxDist) {
        assert level != null && point != null : "nearest without a level or point";
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim == null || dim.isEmpty()) {
            return null;
        }
        Vec3 best = null;
        double bestSqr = maxDist * maxDist;
        for (Sphere s : dim.values()) {
            Vec3 c = s.center();
            double distSqr = point.distanceToSqr(c);
            if (distSqr <= bestSqr) {
                bestSqr = distSqr;
                best = c;
            }
        }
        return best;
    }

    /**
     * True when {@code point} lies inside some sphere other than {@code self}'s. Hides edge particles
     * where a neighbour already covers the spot -- two overlapping filters otherwise draw their edges
     * through the shared volume, which reads as a wall across open air.
     */
    public static boolean insideOther(Level level, BlockPos self, Vec3 point) {
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim == null || dim.size() < 2) {
            return false;
        }
        BlockPos key = self.immutable();
        for (Map.Entry<BlockPos, Sphere> e : dim.entrySet()) {
            if (e.getKey().equals(key)) {
                continue;
            }
            if (e.getValue().contains(point.x, point.y, point.z)) {
                return true;
            }
        }
        return false;
    }

    /** What the client is told of a sphere. */
    public interface ClientSphere {
        void accept(Vec3 center, double radius);
    }

    /** Every sphere and column the client knows of in {@code level}: its world-space centre and radius. */
    public static void forEachClient(Level level, ClientSphere out) {
        Map<BlockPos, Sphere> dim = CLIENT.get(level.dimension());
        if (dim == null) {
            return;
        }
        for (Sphere s : dim.values()) {
            out.accept(s.center(), s.radius());
        }
    }

    private BreatheSpheres() {}
}
