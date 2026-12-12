package com.fogged.compat;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import static com.fogged.compat.SableFrames.*;
import static com.fogged.compat.SableCompatibility.*;

/** Where Sable ships cross the murk's surface: wakes, hull holes and the cells their footprints stamp. */
public final class SableSurfaceSamples {
    private SableSurfaceSamples() {
    }

    @FunctionalInterface
    public interface CellStamper {
        /** {@code weight} is 1 where the hull meets the surface, easing to 0 at the band's edge. */
        void stamp(int cellX, int cellZ, float weight);

        /** Before a sub-level's cells: the box of map cells they fall in. */
        default void beginShip(int x0, int z0, int x1, int z1) {}

        /** After a sub-level's cells. */
        default void endShip() {}
    }

    /** Receives one surface-crossing sub-level: a contact point on its waterline, and how far the
     *  whole sub-level moved this tick. */
    @FunctionalInterface
    public interface WakeSink {
        /** Motion is the hull's last tick of travel; weight is 1 at the surface, easing to 0 at the band's edge. */
        void accept(double worldX, double worldZ, double motionX, double motionZ, float weight);
    }

    /**
     * Weight of the sub-level block nearest the surface on the world column {@code (wx, wz)}: 1 when it
     * meets the surface, easing to 0 over {@code band} either side, and 0 when there is none in reach.
     */
    static float probeColumn(Level subLevel, Pose3dc pose, Vector3d src, Vector3d dst,
            BlockPos.MutableBlockPos local, double wx, double wz, double surfaceY, double band) {
        if (solidAt(subLevel, pose, src, dst, local, wx, surfaceY, wz)) {
            return 1.0F;
        }
        for (double share : BAND_PROBES) {
            double dy = share * band;
            if (solidAt(subLevel, pose, src, dst, local, wx, surfaceY - dy, wz)
                    || solidAt(subLevel, pose, src, dst, local, wx, surfaceY + dy, wz)) {
                return (float) (1.0 - share);
            }
        }
        return 0.0F;
    }

    /**
     * Whether the hull's waterline here is an edge of its contact (a neighbouring column meets the surface
     * less), so spray comes from the outline, not a deck's whole footprint.
     */
    static boolean atEdge(Level subLevel, Pose3dc pose, Vector3d src, Vector3d dst,
            BlockPos.MutableBlockPos local, double wx, double wz, double surfaceY, double band, float weight) {
        return probeColumn(subLevel, pose, src, dst, local, wx + EDGE_STEP, wz, surfaceY, band) < weight - EDGE_MARGIN
                || probeColumn(subLevel, pose, src, dst, local, wx - EDGE_STEP, wz, surfaceY, band) < weight - EDGE_MARGIN
                || probeColumn(subLevel, pose, src, dst, local, wx, wz + EDGE_STEP, surfaceY, band) < weight - EDGE_MARGIN
                || probeColumn(subLevel, pose, src, dst, local, wx, wz - EDGE_STEP, surfaceY, band) < weight - EDGE_MARGIN;
    }

    /**
     * Samples the waterline of every sub-level crossing the surface for spray, its speed from the last tick's
     * pose change (it has no delta movement). Probes are random points of the world footprint, a fixed cost
     * whatever the ship's size.
     */
    public static void sampleWakes(Level level, double surfaceY, double band, int attempts,
            RandomSource rnd, WakeSink sink) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }
        Vector3d src = WAKE_SRC;
        Vector3d dst = WAKE_DST;
        BlockPos.MutableBlockPos local = WAKE_LOCAL;

        for (SubLevel sub : container.getAllSubLevels()) {
            BoundingBox3dc bb = sub.boundingBox();
            if (bb.maxY() < surfaceY - band || bb.minY() > surfaceY + band) {
                continue; // not even within the band of the surface, so it cannot be raising foam
            }
            Pose3dc pose = sub.logicalPose();
            Vector3dc now = pose.position();
            Vector3dc was = sub.lastPose().position();
            double motionX = now.x() - was.x();
            double motionZ = now.z() - was.z();
            Level subLevel = sub.getLevel();

            for (int i = 0; i < attempts; i++) {
                double wx = bb.minX() + rnd.nextDouble() * (bb.maxX() - bb.minX());
                double wz = bb.minZ() + rnd.nextDouble() * (bb.maxZ() - bb.minZ());
                float weight = probeColumn(subLevel, pose, src, dst, local, wx, wz, surfaceY, band);
                if (weight > 0.0F
                        && atEdge(subLevel, pose, src, dst, local, wx, wz, surfaceY, band, weight)) {
                    sink.accept(wx, wz, motionX, motionZ, weight);
                }
            }
        }
    }

    /** Receives one dissolve disc for a sub-level crossing the surface, in world XZ. */
    @FunctionalInterface
    public interface HoleSink {
        /** {@code gap} is the vertical distance from the surface to the hull, 0 while it straddles. */
        void accept(double worldX, double worldZ, double radius, double gap);
    }

    /**
     * Lays dissolve discs where every sub-level meets the surface, as the plane does round a crossing entity
     * (a sub-level is no entity): one per {@code spacing} blocks where the hull is, not one over its box.
     */
    public static void sampleHoles(Level level, double surfaceY, double vertRange, double spacing, double radius,
            double camX, double camZ, double range, HoleSink sink) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }
        Vector3d a = HOLE_A;
        Vector3d b = HOLE_B;
        BlockPos.MutableBlockPos local = HOLE_LOCAL;
        for (SubLevel sub : container.getAllSubLevels()) {
            // The pose the hull is drawn with this frame, not the logical one (where it will be at the
            // end of the tick): the discs went on ahead of a moving ship and caught up once a tick.
            Pose3dc pose = level.isClientSide() ? SableClientCompat.drawnPose(sub) : sub.logicalPose();
            // The bounds follow the logical pose, so they are carried to where the hull is drawn, or a
            // fast ship is judged clear of the surface (or out of range) a tick before it is.
            BoundingBox3dc bb = sub.boundingBox();
            Vector3dc drawnAt = pose.position();
            Vector3dc logicalAt = sub.logicalPose().position();
            double sx = drawnAt.x() - logicalAt.x();
            double sy = drawnAt.y() - logicalAt.y();
            double sz = drawnAt.z() - logicalAt.z();
            double gap = Math.max(0.0, Math.max(surfaceY - (bb.maxY() + sy), (bb.minY() + sy) - surfaceY));
            if (gap > vertRange) {
                continue; // clear of the surface: nothing of it pokes through the plane
            }
            // Nearest point of the footprint to the camera, so a long hull alongside still qualifies.
            double dx = Math.max(0.0, Math.max(bb.minX() + sx - camX, camX - (bb.maxX() + sx)));
            double dz = Math.max(0.0, Math.max(bb.minZ() + sz - camZ, camZ - (bb.maxZ() + sz)));
            if (dx * dx + dz * dz > range * range) {
                continue;
            }
            LevelPlot plot = sub.getPlot();
            if (plot == null) {
                continue;
            }
            Level subLevel = sub.getLevel();
            var box = plot.getBoundingBox();
            int[] lo = HOLE_LO;
            int[] hi = HOLE_HI;
            lo[0] = box.minX(); lo[1] = box.minY(); lo[2] = box.minZ();
            hi[0] = box.maxX() + 1; hi[1] = box.maxY() + 1; hi[2] = box.maxZ() + 1;
            // The hull's own height nearest the surface: a hull just clear of it is still asked about
            // at the row facing it, which is what its disc is then faded out by.
            double probeY = Mth.clamp(surfaceY, bb.minY() + sy, bb.maxY() + sy);
            // The lattice lies on the ship's own grid across its two flattest axes, each point carried along
            // the third to probeY; on the world's grid a moving hull slid under it and its discs popped.
            double[] rise = HOLE_RISE;
            int up = upAxis(sub, pose, rise, a, b);
            if (up < 0) {
                continue;
            }
            layLattice(subLevel, pose, lo, hi, up, rise, probeY, spacing, local, a, b, radius, gap, sink);
        }
    }

    // The ship axis that rises most in the world, into rise its rise per block along each; it stays the
    // same until another rises clearly past it, or at 45 degrees of roll the lattice jumps. -1 when level.
    static int upAxis(SubLevel sub, Pose3dc pose, double[] rise, Vector3d a, Vector3d b) {
        assert sub != null && pose != null : "axis of no ship";
        assert rise != null && rise.length >= 3 && a != null && b != null : "axis scratch missing";
        pose.transformPosition(b.set(0.0, 0.0, 0.0), a);
        for (int k = 0; k < 3; k++) {
            pose.transformPosition(b.set(k == 0 ? 1.0 : 0.0, k == 1 ? 1.0 : 0.0, k == 2 ? 1.0 : 0.0), b);
            rise[k] = b.y - a.y;
        }
        int up = 0;
        for (int k = 1; k < 3; k++) {
            if (Math.abs(rise[k]) > Math.abs(rise[up])) {
                up = k;
            }
        }
        Integer was = HOLE_UP.get(sub);
        if (was != null && was != up && Math.abs(rise[was]) * UP_HYSTERESIS >= Math.abs(rise[up])) {
            up = was;
        }
        HOLE_UP.put(sub, up);
        return Math.abs(rise[up]) < 1.0e-6 ? -1 : up;
    }

    // A disc every `spacing` blocks across the two axes other than `up`, where the hull has a solid block
    // at probeY; bounds lo..hi in the ship's own blocks.
    static void layLattice(Level subLevel, Pose3dc pose, int[] lo, int[] hi, int up, double[] rise, double probeY,
            double spacing, BlockPos.MutableBlockPos local, Vector3d a, Vector3d b, double radius, double gap, HoleSink sink) {
        int u = up == 0 ? 1 : 0;
        int v = up == 2 ? 1 : 2;
        double[] p = HOLE_P;
        for (double cu = lo[u] + 0.5 * spacing; cu < hi[u]; cu += spacing) {
            for (double cv = lo[v] + 0.5 * spacing; cv < hi[v]; cv += spacing) {
                p[u] = cu;
                p[v] = cv;
                p[up] = 0.0;
                pose.transformPosition(a.set(p[0], p[1], p[2]), b);
                p[up] = (probeY - b.y) / rise[up];
                if (p[up] < lo[up] || p[up] >= hi[up]) {
                    continue;
                }
                local.set(Mth.floor(p[0]), Mth.floor(p[1]), Mth.floor(p[2]));
                if (!com.fogged.Solidity.blocksMotion(subLevel.getBlockState(local))) {
                    continue;
                }
                pose.transformPosition(a.set(p[0], p[1], p[2]), b);
                sink.accept(b.x, b.z, radius, gap);
            }
        }
    }

    public static void stampSubLevels(Level level, double surfaceY, double lowestY, java.util.function.DoubleBinaryOperator surfaceAt,
                               double band, int originX, int originZ, int size, int cellsPerBlock, CellStamper stamper) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }
        int cells = size * cellsPerBlock;
        BlockPos.MutableBlockPos local = STAMP_LOCAL;
        Vector3d src = STAMP_SRC;
        Vector3d dst = STAMP_DST;

        for (SubLevel sub : container.getAllSubLevels()) {
            BoundingBox3dc bb = sub.boundingBox();
            // Skip sub-levels that come nowhere near the surface. Measured off the surface's own
            // height rather than off its block row, which sits up to a block away from it.
            if (bb.maxY() < lowestY - band || bb.minY() > surfaceY + band) {
                continue;
            }
            // World XZ footprint, clamped to the map.
            int x0 = Math.max(0, Mth.floor((bb.minX() - originX) * cellsPerBlock));
            int x1 = Math.min(cells - 1, Mth.floor((bb.maxX() - originX) * cellsPerBlock));
            int z0 = Math.max(0, Mth.floor((bb.minZ() - originZ) * cellsPerBlock));
            int z1 = Math.min(cells - 1, Mth.floor((bb.maxZ() - originZ) * cellsPerBlock));
            if (x0 > x1 || z0 > z1) {
                continue;
            }

            Pose3dc pose = sub.logicalPose();
            Level subLevel = sub.getLevel();
            // The whole contact is stamped, not just its outline: the painted ring is a distance field,
            // and a hull lying in the murk should read as murk all the way across what it touches. The
            // spray is the one that goes on the outline alone (see sampleWakes).
            stamper.beginShip(x0, z0, x1, z1);
            for (int cz = z0; cz <= z1; cz++) {
                double wz = originZ + (cz + 0.5) / cellsPerBlock;
                for (int cx = x0; cx <= x1; cx++) {
                    double wx = originX + (cx + 0.5) / cellsPerBlock;
                    // Against the surface over this column -- a well's floor where one is held open -- so a
                    // hull over a well rings nothing on its floor, and one down on the floor rings it there.
                    float weight = probeColumn(subLevel, pose, src, dst, local, wx, wz, surfaceAt.applyAsDouble(wx, wz), band);
                    if (weight > 0.0F) {
                        stamper.stamp(cx, cz, weight);
                    }
                }
            }
            stamper.endShip();
        }
    }

}
