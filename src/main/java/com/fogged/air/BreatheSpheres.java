package com.fogged.air;

import com.fogged.murk.FogEscapeGoal;
import com.fogged.murk.MobSuppressor;
import com.fogged.murk.PlaneSensor;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Registry of active "breathing spheres" opened by {@code nozzle_filter} blocks. Each
 * live {@link com.fogged.block.NozzleFilterBlockEntity} publishes its <em>world-space</em> centre and
 * current radius here every tick; {@link BreathHandler} (players) and {@link MobSuppressor} (mobs)
 * consult it so anything inside a sphere breathes normally under the fog instead of drowning.
 *
 * <p>The centre is stored explicitly rather than derived from the key, because a filter riding a Sable
 * contraption sits at far-off plot coordinates while its rider is an ordinary world-space entity -- the
 * publisher transforms the plot position to world space (see {@link PlaneSensor#worldCenter}) so the
 * two line up. The key stays the plot {@link BlockPos}, which is stable and unique per filter.
 *
 * <p>Spheres are keyed per dimension. The map is tiny in practice (a handful of nozzle filters), so a
 * linear scan per query is cheaper than any spatial index and keeps the lookup allocation-free.
 *
 * <p>Each side keeps its own map: the server's drives breathing, the client mirrors it only for
 * {@link #insideOther}. One shared map would let the sides -- same dimension keys and positions inside
 * an integrated server -- evict each other's entries when only one has a filter loaded.
 */
public final class BreatheSpheres {

    /**
     * A sphere about {@code center}, or with {@code column} the well of air a {@code fog_clearing} block
     * holds open in the murk: every block column whose middle is within {@code radius} of the clearer's,
     * on the block grid, from {@code floor} up through the whole height of the world.
     */
    private record Sphere(Vec3 center, double radius, boolean column, double floor) {

        boolean contains(Vec3 p) {
            if (column) {
                return p.y >= floor && inWell(Mth.floor(p.x) - Mth.floor(center.x), Mth.floor(p.z) - Mth.floor(center.z), radius);
            }
            return p.distanceToSqr(center) <= radius * radius;
        }
    }

    /** Whether the block column {@code dx}, {@code dz} off a well's middle one is in a well of {@code radius}. */
    public static boolean inWell(int dx, int dz, double radius) {
        return dx * dx + dz * dz <= radius * radius;
    }

    private static final Map<ResourceKey<Level>, Map<BlockPos, Sphere>> SERVER = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Map<BlockPos, Sphere>> CLIENT = new ConcurrentHashMap<>();

    private static Map<ResourceKey<Level>, Map<BlockPos, Sphere>> side(Level level) {
        return level.isClientSide ? CLIENT : SERVER;
    }

    /** Publish/refresh a sphere at a world-space {@code center}. A radius {@code <= 0} removes it. */
    public static void set(Level level, BlockPos pos, Vec3 center, double radius) {
        put(level, pos, center, radius, false, 0.0);
    }

    /**
     * Publish/refresh the well a {@code fog_clearing} block at {@code pos} holds open: {@code radius}
     * across about its block column, from {@code floor} (world Y; negative infinity for no floor) up. A
     * radius {@code <= 0} removes it.
     */
    public static void setWell(Level level, BlockPos pos, double radius, double floor) {
        put(level, pos, Vec3.atCenterOf(pos), radius, true, floor);
    }

    private static void put(Level level, BlockPos pos, Vec3 center, double radius, boolean column, double floor) {
        if (radius <= 0.0 || center == null) {
            remove(level, pos);
            return;
        }
        Map<BlockPos, Sphere> dim = side(level).computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        Sphere next = new Sphere(center, radius, column, floor);
        Sphere was = dim.put(pos.immutable(), next);
        if (!next.equals(was)) {
            version++;
        }
    }

    /**
     * The floor of the lowest well a {@code fog_clearing} block holds open over the world column at
     * {@code x}, {@code z} -- the murk's top there -- or NaN where no well is.
     */
    public static double wellFloorAt(Level level, double x, double z) {
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim == null || dim.isEmpty()) {
            return Double.NaN;
        }
        double low = Double.NaN;
        int bx = Mth.floor(x), bz = Mth.floor(z);
        for (Sphere s : dim.values()) {
            if (s.column() && inWell(bx - Mth.floor(s.center().x), bz - Mth.floor(s.center().z), s.radius())
                    && !(s.floor() >= low)) {
                low = s.floor();
            }
        }
        return low;
    }

    /** Goes up whenever a sphere or column comes, goes or changes, on either side. */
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
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim == null || dim.isEmpty()) {
            return false;
        }
        for (Sphere s : dim.values()) {
            if (s.contains(point)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the block at {@code pos} stands in breathable air, and so is none of the murk's
     * business: inside a nozzle filter's sphere the world is left as it is above the boundary --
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
     * World-space centre of the sphere nearest {@code point} -- for a column, its middle at
     * {@code point}'s height -- or {@code null} when none has its centre within {@code maxDist}. Used by {@link FogEscapeGoal} to pick the shelter a drowning mob runs for.
     * The centre, not the nearest point on the surface: a mob that stops on the rim drifts back out as
     * the sphere breathes with depth, so it is aimed at the middle.
     */
    public static Vec3 nearestCenter(Level level, Vec3 point, double maxDist) {
        Map<BlockPos, Sphere> dim = side(level).get(level.dimension());
        if (dim == null || dim.isEmpty()) {
            return null;
        }
        Vec3 best = null;
        double bestSqr = maxDist * maxDist;
        for (Sphere s : dim.values()) {
            // A column's middle at the mob's own height: it runs for the column, not for the block.
            Vec3 c = s.column() ? new Vec3(s.center().x, point.y, s.center().z) : s.center();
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
            if (e.getValue().contains(point)) {
                return true;
            }
        }
        return false;
    }

    /** What the client is told of a sphere or well (column; floor as {@link #setWell}). */
    public interface ClientSphere {
        void accept(Vec3 center, double radius, boolean column, double floor);
    }

    /** Every sphere and column the client knows of in {@code level}: its world-space centre and radius. */
    public static void forEachClient(Level level, ClientSphere out) {
        Map<BlockPos, Sphere> dim = CLIENT.get(level.dimension());
        if (dim == null) {
            return;
        }
        for (Sphere s : dim.values()) {
            out.accept(s.center(), s.radius(), s.column(), s.floor());
        }
    }

    private BreatheSpheres() {}
}
