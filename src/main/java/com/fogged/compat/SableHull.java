package com.fogged.compat;

import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.physics.config.block_properties.PhysicsBlockPropertyHelper;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import static com.fogged.compat.SableBuoyancy.*;

/** A Sable ship's hull as buoyancy sees it: its blocks sampled into lift points, cached per sub-level. */
final class SableHull {
    private SableHull() {
    }

    /** The hull's float blocks, remeasured when its mass moves or the cache goes stale. */
    static Hull hull(ServerSubLevel sub, double mass) {
        Hull cached = HULLS.get(sub);
        long now = sub.getLevel().getGameTime();
        if (cached != null && now - cached.builtTick < REBUILD_TICKS
                && Math.abs(mass - cached.mass) <= 0.01 * cached.mass) {
            return cached.size == 0 ? null : cached;
        }
        Hull built = build(sub, mass, now);
        HULLS.put(sub, built);
        return built.size == 0 ? null : built;
    }

    // Every float block of the sub-level, walked on a lattice if huge and thinned through the whole hull (not
    // off its keel) past the probe budget; each keeps its own lift scaled by what it stands for, so the float
    // depth doesn't change with sampling.
    static Hull build(ServerSubLevel sub, double mass, long tick) {
        BoundingBox3ic bounds = sub.getPlot().getBoundingBox();
        Level level = sub.getLevel();
        int width = bounds.maxX() - bounds.minX() + 1;
        int height = bounds.maxY() - bounds.minY() + 1;
        int length = bounds.maxZ() - bounds.minZ() + 1;
        if (width <= 0 || height <= 0 || length <= 0) {
            return new Hull(0, tick, mass);
        }
        int stride = 1;
        long cells = (long) width * height * length;
        for (; stride < MAX_STRIDE && cells / ((long) stride * stride * stride) > MAX_SCAN_CELLS; stride++) {
            // the coarsest lattice that keeps the scan within MAX_SCAN_CELLS
        }
        double latticeShare = (double) stride * stride * stride; // blocks each scanned cell stands in for
        // First pass: how many float blocks there are, and how much lift they carry between them.
        int found = 0;
        double liftTotal = 0.0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = bounds.minY(); y <= bounds.maxY(); y += stride) {
            for (int x = bounds.minX(); x <= bounds.maxX(); x += stride) {
                for (int z = bounds.minZ(); z <= bounds.maxZ(); z += stride) {
                    double lift = liftVolume(level, pos.set(x, y, z));
                    if (lift > 0.0) {
                        found++;
                        liftTotal += lift * latticeShare;
                    }
                }
            }
        }
        if (found == 0) {
            return new Hull(0, tick, mass);
        }
        int keepEvery = (found + PROBES - 1) / PROBES;
        Hull hull = new Hull((found + keepEvery - 1) / keepEvery, tick, mass);
        hull.liftTotal = liftTotal;
        sample(level, bounds, stride, hull, keepEvery, latticeShare * (double) found / (double) hull.size);
        return hull;
    }

    // Every keepEvery-th float block into the hull, each with its own lift (so the hull sits as it is
    // built), scaled by `thinned` so the total stays the same however thinly it is sampled.
    static void sample(Level level, BoundingBox3ic bounds, int stride, Hull hull, int keepEvery, double thinned) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int seen = 0;
        int kept = 0;
        for (int y = bounds.minY(); y <= bounds.maxY() && kept < hull.size; y += stride) {
            for (int x = bounds.minX(); x <= bounds.maxX() && kept < hull.size; x += stride) {
                for (int z = bounds.minZ(); z <= bounds.maxZ() && kept < hull.size; z += stride) {
                    double lift = liftVolume(level, pos.set(x, y, z));
                    if (lift <= 0.0) {
                        continue;
                    }
                    if (seen++ % keepEvery != 0) {
                        continue;
                    }
                    hull.x[kept] = x;
                    hull.y[kept] = y;
                    hull.z[kept] = z;
                    hull.lift[kept] = lift * thinned;
                    kept++;
                }
            }
        }
    }

    /**
     * What the block at {@code pos} is worth to the lift: its Sable volume times its listed strength, so
     * one entry can float harder than another. 0 for everything unlisted -- air, and the rest of the
     * ship, which is weight without lift.
     */
    static double liftVolume(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        double strength = floatStrength(level, pos, state);
        return strength <= 0.0 ? 0.0 : strength * Math.max(0.0, PhysicsBlockPropertyHelper.getVolume(state));
    }

    static final class Hull {
        final int[] x;
        final int[] y;
        final int[] z;
        final double[] lift;
        final int size;
        final long builtTick;
        final double mass;
        double liftTotal;

        Hull(int size, long builtTick, double mass) {
            this.size = size;
            this.x = new int[size];
            this.y = new int[size];
            this.z = new int[size];
            this.lift = new double[size];
            this.builtTick = builtTick;
            this.mass = mass;
        }
    }

}
