package com.fogged.render;

import com.fogged.Fogged;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import static com.fogged.render.WaterlineChamfer.*;
import static com.fogged.render.WaterlineMap.*;
import static com.fogged.render.WaterlineRescan.*;
import static com.fogged.render.WaterlineStamps.*;
import static com.fogged.render.WaterlineTexture.*;

/** The waterline map's block scan: which blocks, plants and liquids seed the fields, a stripe of rows per tick. */
final class WaterlineSeeds {
    private WaterlineSeeds() {
    }

    /**
     * Seed distance in cells for something {@code gap} blocks from the surface, negative past the band: a
     * seed stamped further along the ramp rings narrower and fainter, scaled by the foam's width.
     */
    static float bandSeedCells(double gap, double band, float foamWidth) {
        float near = bandFalloff(gap, band);
        if (near <= 0.0F || foamWidth <= 0.0F) {
            return -1.0F;
        }
        return (1.0F - near) * foamWidth * cellsPerBlock;
    }

    /**
     * How much of its full effect something {@code gap} blocks clear of the surface still has: 1 at the
     * surface, 0 at the edge of the band. The weight form of {@link #bandSeedCells}, which is written
     * in terms of this so the painted ring and the thrown spray cannot fall out of step.
     */
    static float bandFalloff(double gap, double band) {
        return band <= 0.0 || gap >= band ? 0.0F : (float) (1.0 - gap / band);
    }

    /** Blocks between the surface and the nearest face of {@code box}; zero while it straddles. */
    /** The surface under the middle of {@code box}: a well's floor there, or {@code open}. */
    static double localSurface(AABB box, double open) {
        return MurkSurfaces.at((box.minX + box.maxX) * 0.5, (box.minZ + box.maxZ) * 0.5, (box.minY + box.maxY) * 0.5, open);
    }

    static double surfaceGap(AABB box, double surfaceY) {
        return Math.max(0.0, Math.max(surfaceY - box.maxY, box.minY - surfaceY));
    }

    // Vertical gap in blocks between the surface and the block row y, which spans [y, y + 1]. Zero when
    // the surface runs through the row.
    static double rowGap(double surfaceY, int y) {
        if (surfaceY >= y && surfaceY <= y + 1) {
            return 0.0;
        }
        return surfaceY > y + 1 ? surfaceY - (y + 1) : y - surfaceY;
    }

    // Scan the next stripe of block rows into the rebuild's buffers.
    static void reseedStripe(Level level, Rescan job) {
        int rows = (size + RESEED_STRIPES - 1) / RESEED_STRIPES;
        int end = Math.min(size, job.nextRow + rows);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int bz = job.nextRow; bz < end; bz++) {
            for (int bx = 0; bx < size; bx++) {
                reseedColumn(level, pos, job, bx, bz);
            }
        }
        job.nextRow = end;
    }

    // Take a finished rebuild in: its fields become the live ones, and the live ones its successor's
    // buffers. The map may have moved since the scan began, so the result is shifted to where the map
    // is now, as the live fields were when it moved.
    static boolean adoptRescan() {
        Rescan job = rescan;
        if (job == null || job.chamfer == null || !job.chamfer.isDone()) {
            return false;
        }
        rescan = null;
        try {
            job.chamfer.get();
        } catch (Exception e) {
            Fogged.LOGGER.warn("Fogged: waterline chamfer failed", e);
            return false;
        }
        if (job.generation != generation) {
            return false; // built at another size (see rebuild)
        }
        lastChamferMs = job.chamferMs;
        int dx = (originX - job.originX) * cellsPerBlock;
        int dz = (originZ - job.originZ) * cellsPerBlock;
        if (dx != 0 || dz != 0) {
            shiftField(job.target, dx, dz);
            shiftField(job.targetP, dx, dz);
            shiftField(job.targetN, dx, dz);
            rowsShift(job.seedMin, job.seedMax, dx, dz);
            rowsShift(job.seedMinP, job.seedMaxP, dx, dz);
            rowsShift(job.seedMinN, job.seedMaxN, dx, dz);
        }
        spare = new Rescan(target, targetP, targetN, seedMin, seedMax, seedMinP, seedMaxP,
                seedMinN, seedMaxN, job.bandMin, job.bandMax, flowingColumns);
        target = job.target;
        targetP = job.targetP;
        targetN = job.targetN;
        seedMin = job.seedMin;
        seedMax = job.seedMax;
        seedMinP = job.seedMinP;
        seedMaxP = job.seedMaxP;
        seedMinN = job.seedMinN;
        seedMaxN = job.seedMaxN;
        flowingColumns = job.flowingColumns;
        flowingColumnCount = job.flowingColumnCount;
        // The block-only copies the per-tick stamp restores from (see restampDynamic).
        System.arraycopy(target, 0, blockDist, 0, target.length);
        System.arraycopy(targetN, 0, blockDistN, 0, targetN.length);
        return true;
    }

    // Seed one block column's cells from its current block state. The rebuild's fields start at INF,
    // so this only needs to stamp the cells that turn out to be solid.
    static void reseedColumn(Level level, BlockPos.MutableBlockPos pos, Rescan job, int bx, int bz) {
        final int C = cellsPerBlock;
        // The surface over this column, nearest the eye where it has several: a well's floor, a room's,
        // or a pocket's surface, or the open surface (MurkSurfaces) -- so the foam rings what
        // crosses each of them as it does the open surface.
        final double surfaceY = MurkSurfaces.at(job.originX + bx + 0.5, job.originZ + bz + 0.5, MurkSurfaces.eyeY(), job.surfaceY);
        final int surfaceRow = surfaceY == job.surfaceY ? job.surfaceRow : MurkSurfaces.row(surfaceY);
        final double band = job.band;
        final float foamWidth = job.foamWidth;
        int x0 = bx * C;
        int z0 = bz * C;
        int x1 = x0 + C - 1;
        int z1 = z0 + C - 1;

        pos.set(job.originX + bx, surfaceRow, job.originZ + bz);
        BlockState state = level.getBlockState(pos);
        var fluid = state.getFluidState();
        boolean solid = com.fogged.Solidity.blocksMotion(state);
        boolean plant = !solid && fluid.isEmpty() && !state.isAir() && !marker(state);
        if (columnClosed(state) || standingWaterCrossing(level, pos, state)) {
            fillCells(job.target, x0, z0, x1, z1, 0.0F);
            rowsAdd(job.seedMin, job.seedMax, x0, z0, x1, z1);
            if (!solid) {
                if (job.flowingColumnCount * 2 + 2 > job.flowingColumns.length) {
                    job.flowingColumns = java.util.Arrays.copyOf(job.flowingColumns, job.flowingColumns.length * 2);
                }
                job.flowingColumns[job.flowingColumnCount * 2] = job.originX + bx;
                job.flowingColumns[job.flowingColumnCount * 2 + 1] = job.originZ + bz;
                job.flowingColumnCount++;
            }
        } else if (plant) {
            fillCells(job.targetP, x0, z0, x1, z1, 0.0F);
            rowsAdd(job.seedMinP, job.seedMaxP, x0, z0, x1, z1);
        }

        // Whatever sits just clear of the surface rings it too, the further out the fainter. Every row
        // the band reaches is looked at, not just the nearest: the surface sits at a fractional height,
        // so the two rows touching its own are at different distances from it and a reach wide enough
        // for both has to see both.
        for (int y = bandLow(surfaceY, band); y <= bandHigh(surfaceY, band); y++) {
            if (y == surfaceRow) {
                continue; // the row the surface runs through, already seeded above at full strength
            }
            float seed = bandSeedCells(rowGap(surfaceY, y), band, foamWidth);
            if (seed < 0.0F) {
                continue;
            }
            pos.set(job.originX + bx, y, job.originZ + bz);
            BlockState near = level.getBlockState(pos);
            boolean nearPlant = !com.fogged.Solidity.blocksMotion(near) && near.getFluidState().isEmpty() && !near.isAir() && !marker(near);
            if (columnClosed(near) || standingWaterCrossing(level, pos, near)) {
                fillCellsMin(job.targetN, x0, z0, x1, z1, seed); // the band field, never the crossings'
                rowsAdd(job.seedMinN, job.seedMaxN, x0, z0, x1, z1);
            } else if (nearPlant) {
                fillCellsMin(job.targetP, x0, z0, x1, z1, seed);
                rowsAdd(job.seedMinP, job.seedMaxP, x0, z0, x1, z1);
            }
        }
    }

    /** Lowest / highest block row any part of which lies within {@code band} of the surface. */
    static int bandLow(double surfaceY, double band) {
        return Mth.floor(surfaceY - band);
    }

    static int bandHigh(double surfaceY, double band) {
        return Mth.floor(surfaceY + band);
    }

    // Standing (source) water with a side open to the air: a wall or column of it standing in the
    // open crosses the surface like a block does, where a pool's water only meets more water or the
    // shore that already rings it. Checked against the four horizontal neighbours at the surface row.
    static boolean standingWaterCrossing(Level level, BlockPos.MutableBlockPos pos, BlockState state) {
        assert level != null && pos != null : "crossing check without a level or position";
        var fluid = state.getFluidState();
        if (fluid.isEmpty() || !fluid.isSource()) {
            return false;
        }
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        boolean open = sideOpen(level, pos.set(x + 1, y, z)) || sideOpen(level, pos.set(x - 1, y, z))
                || sideOpen(level, pos.set(x, y, z + 1)) || sideOpen(level, pos.set(x, y, z - 1));
        pos.set(x, y, z);
        return open;
    }

    static boolean sideOpen(Level level, BlockPos pos) {
        BlockState side = level.getBlockState(pos);
        return !com.fogged.Solidity.blocksMotion(side) && side.getFluidState().isEmpty();
    }

    /**
     * Whether the surface is blocked at this column: a solid block, or a fluid that is still flowing
     * (a source pool is the surface's own water and rings nothing).
     *
     * <p>The single definition of "the waterline touches something here", shared by the map's own
     * seeding above and the foam-site scan ({@link FoamSites}) -- they must agree, or spray appears
     * where the painted ring does not.
     */
    static boolean marker(BlockState state) {
        return state.getBlock() instanceof com.fogged.block.MarkerBlock; // a fog_clearing's markers are not there to the eye
    }

    static boolean columnClosed(BlockState state) {
        var fluid = state.getFluidState();
        return com.fogged.Solidity.blocksMotion(state) || (!fluid.isEmpty() && !fluid.isSource());
    }

}
