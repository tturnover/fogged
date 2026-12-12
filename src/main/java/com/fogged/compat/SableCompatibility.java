package com.fogged.compat;


import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;

import org.joml.Vector3d;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import static com.fogged.compat.SableFrames.*;
import static com.fogged.compat.SableSurfaceSamples.*;

// Sable integration, the only place besides SableBuoyancy and SableClientCompat that names Sable types,
// touched only when it is loaded. Sub-levels are little worlds placed in the main one by a physics pose.
public final class SableCompatibility {

    /** Receives each non-air sub-level block (in its own level + local coords) that sits under the plane. */
    @FunctionalInterface
    public interface BlockSink {
        void accept(Level subLevel, BlockPos localPos);
    }

    // Safety cap on how big a single sub-level's local scan box may be, so a huge contraption can't
    // stall the tick. Comfortably covers normal ships/contraptions.
    static final long MAX_SCAN_VOLUME = 262_144L; // 64^3

    private SableCompatibility() {
    }

    /**
     * Visits every non-air block of every sub-level whose centre is under activeSurfaceY, for the under-fog
     * rot; the caller decides what each becomes.
     */
    public static void rotSubLevels(Level level, double activeSurfaceY, BlockSink sink) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }
        Vector3d src = new Vector3d();
        Vector3d dst = new Vector3d();
        BlockPos.MutableBlockPos local = new BlockPos.MutableBlockPos();

        for (SubLevel sub : container.getAllSubLevels()) {
            BoundingBox3dc bb = sub.boundingBox();
            if (bb.minY() >= activeSurfaceY) {
                continue; // whole sub-level rides above the active zone
            }
            Pose3dc pose = sub.logicalPose();
            Level subLevel = sub.getLevel();

            // Local-space AABB enclosing the world bounding box (inverse-transform its 8 corners).
            double lminX = Double.POSITIVE_INFINITY, lminY = Double.POSITIVE_INFINITY, lminZ = Double.POSITIVE_INFINITY;
            double lmaxX = Double.NEGATIVE_INFINITY, lmaxY = Double.NEGATIVE_INFINITY, lmaxZ = Double.NEGATIVE_INFINITY;
            for (double wx : new double[] {bb.minX(), bb.maxX()}) {
                for (double wy : new double[] {bb.minY(), bb.maxY()}) {
                    for (double wz : new double[] {bb.minZ(), bb.maxZ()}) {
                        src.set(wx, wy, wz);
                        pose.transformPositionInverse(src, dst);
                        lminX = Math.min(lminX, dst.x); lmaxX = Math.max(lmaxX, dst.x);
                        lminY = Math.min(lminY, dst.y); lmaxY = Math.max(lmaxY, dst.y);
                        lminZ = Math.min(lminZ, dst.z); lmaxZ = Math.max(lmaxZ, dst.z);
                    }
                }
            }
            int x0 = Mth.floor(lminX), x1 = Mth.floor(lmaxX);
            int y0 = Mth.floor(lminY), y1 = Mth.floor(lmaxY);
            int z0 = Mth.floor(lminZ), z1 = Mth.floor(lmaxZ);
            long volume = (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
            if (volume <= 0 || volume > MAX_SCAN_VOLUME) {
                continue;
            }

            for (int ly = y0; ly <= y1; ly++) {
                for (int lx = x0; lx <= x1; lx++) {
                    for (int lz = z0; lz <= z1; lz++) {
                        local.set(lx, ly, lz);
                        if (subLevel.getBlockState(local).isAir()) {
                            continue;
                        }
                        // World height of this block's centre via the sub-level pose.
                        Vec3 world = pose.transformPosition(new Vec3(lx + 0.5, ly + 0.5, lz + 0.5));
                        if (world.y < activeSurfaceY) {
                            sink.accept(subLevel, local.immutable());
                        }
                    }
                }
            }
        }
    }

    // World Y of a block in a sub-level's far-off plot, through its pose; NaN for an ordinary world block.
    public static double worldY(Level level, BlockPos pos) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null || !container.inBounds(pos)) {
            return Double.NaN;
        }
        LevelPlot plot = container.getPlot(pos.getX() >> 4, pos.getZ() >> 4);
        if (plot == null) {
            return Double.NaN;
        }
        SubLevel sub = plot.getSubLevel();
        if (sub == null) {
            return Double.NaN;
        }
        Vec3 world = sub.logicalPose()
                .transformPosition(new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
        return world.y;
    }

    // World centre of a block in a sub-level's plot, so a sphere on a contraption is registered where it is;
    // null for an ordinary world block.
    public static Vec3 worldCenter(Level level, BlockPos pos) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null || !container.inBounds(pos)) {
            return null;
        }
        LevelPlot plot = container.getPlot(pos.getX() >> 4, pos.getZ() >> 4);
        if (plot == null) {
            return null;
        }
        SubLevel sub = plot.getSubLevel();
        if (sub == null) {
            return null;
        }
        return sub.logicalPose()
                .transformPosition(new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5));
    }

    // Whether pos lies in a sub-level's plot (a block riding a ship / contraption).
    public static boolean inPlot(Level level, BlockPos pos) {
        return subLevelAt(level, pos) != null;
    }

    // A world-space point mapped into the plot of the sub-level that holds anchor, or null when anchor
    // is not in a plot. What an airtight room on a ship needs: its cells are plot coordinates, while
    // the rider asking about them stands in the world.
    public static Vec3 toPlot(Level level, BlockPos anchor, Vec3 world) {
        SubLevel sub = subLevelAt(level, anchor);
        if (sub == null) {
            return null;
        }
        Vector3d dst = new Vector3d();
        sub.logicalPose().transformPositionInverse(new Vector3d(world.x, world.y, world.z), dst);
        return new Vec3(dst.x, dst.y, dst.z);
    }

    static SubLevel subLevelAt(Level level, BlockPos pos) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null || !container.inBounds(pos)) {
            return null;
        }
        LevelPlot plot = container.getPlot(pos.getX() >> 4, pos.getZ() >> 4);
        return plot == null ? null : plot.getSubLevel();
    }

    // Whether a world-space point sits inside a solid block of any sub-level. Sub-level blocks live in
    // their far-off plot, so the main level reports air at the point however solid the hull there is.
    public static boolean insideHull(Level level, double x, double y, double z) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return false;
        }
        Vector3d src = HULL_SRC;
        Vector3d dst = HULL_DST;
        BlockPos.MutableBlockPos local = HULL_LOCAL;
        for (SubLevel sub : container.getAllSubLevels()) {
            BoundingBox3dc bb = sub.boundingBox();
            if (x < bb.minX() || x > bb.maxX() || y < bb.minY() || y > bb.maxY()
                    || z < bb.minZ() || z > bb.maxZ()) {
                continue;
            }
            if (solidAt(sub.getLevel(), sub.logicalPose(), src, dst, local, x, y, z)) {
                return true;
            }
        }
        return false;
    }

    // Heights probed either side of the surface, as shares of the band, nearest first. The surface
    // itself is probed before any of them, so a hull that actually crosses costs exactly the one
    // lookup it always did and only one that merely comes close pays for the rest.
    static final double[] BAND_PROBES = { 1.0 / 3.0, 2.0 / 3.0 };

    // How far to the side the hull is asked about when looking for its waterline edge. Half a block:
    // far enough to leave the block the probe landed in, near enough that the edge it finds is the
    // hull's own outline and not the next thing over.
    static final double EDGE_STEP = 0.5;

    // A weight is only worth anything if it beats its neighbour's by this much -- the probe ramp is
    // coarse (1, 2/3, 1/3), so anything smaller is the same reading twice.
    static final float EDGE_MARGIN = 1.0e-4F;

    // Per sub-level, which of its axes the hole lattice was laid along last (see sampleHoles), and how far
    // another must rise past it before the lattice is laid along that one instead.
    // Client thread scratch, one set per sampler, as insideHull runs inside sampleWakes' callback.
    static final Vector3d HULL_SRC = new Vector3d();
    static final Vector3d HULL_DST = new Vector3d();
    static final BlockPos.MutableBlockPos HULL_LOCAL = new BlockPos.MutableBlockPos();
    static final Vector3d WAKE_SRC = new Vector3d();
    static final Vector3d WAKE_DST = new Vector3d();
    static final BlockPos.MutableBlockPos WAKE_LOCAL = new BlockPos.MutableBlockPos();
    static final Vector3d HOLE_A = new Vector3d();
    static final Vector3d HOLE_B = new Vector3d();
    static final BlockPos.MutableBlockPos HOLE_LOCAL = new BlockPos.MutableBlockPos();
    static final int[] HOLE_LO = new int[3];
    static final int[] HOLE_HI = new int[3];
    static final double[] HOLE_RISE = new double[3];
    static final double[] HOLE_P = new double[3];
    static final BlockPos.MutableBlockPos STAMP_LOCAL = new BlockPos.MutableBlockPos();
    static final Vector3d STAMP_SRC = new Vector3d();
    static final Vector3d STAMP_DST = new Vector3d();

    static final java.util.Map<SubLevel, Integer> HOLE_UP = new java.util.WeakHashMap<>();
    static final double UP_HYSTERESIS = 1.25;

}
