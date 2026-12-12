package com.fogged.render;

import net.minecraft.util.Mth;
import static com.fogged.render.WaterlineMap.*;
import static com.fogged.render.WaterlineRescan.*;
import static com.fogged.render.WaterlineSeeds.*;
import static com.fogged.render.WaterlineStamps.*;
import static com.fogged.render.WaterlineTexture.*;

/** The waterline map's distance transform and easing: chamfer distances over row ranges, and shown fields easing toward their targets. */
final class WaterlineChamfer {
    private WaterlineChamfer() {
    }

    static void rowsClear(int[] min, int[] max) {
        java.util.Arrays.fill(min, Integer.MAX_VALUE);
        java.util.Arrays.fill(max, Integer.MIN_VALUE);
    }

    static void rowsAdd(int[] min, int[] max, int x0, int z0, int x1, int z1) {
        for (int z = Math.max(0, z0); z <= Math.min(cells - 1, z1); z++) {
            min[z] = Math.min(min[z], x0);
            max[z] = Math.max(max[z], x1);
        }
    }

    // Widen dst by src grown r cells on every side: each row takes the widest range of the src rows
    // within r of it. A sliding window, so the cost is rows times reach, not cells.
    static void rowsAddGrown(int[] dstMin, int[] dstMax, int[] srcMin, int[] srcMax, int r) {
        rowsAddGrown(dstMin, dstMax, srcMin, srcMax, r, cells);
    }

    static void rowsAddGrown(int[] dstMin, int[] dstMax, int[] srcMin, int[] srcMax, int r, int n) {
        assert dstMin.length >= n && dstMax.length >= n && srcMin.length >= n && srcMax.length >= n : "row arrays shorter than the map";
        assert r >= 0 : "negative growth";
        for (int z = 0; z < n; z++) {
            int lo = Integer.MAX_VALUE;
            int hi = Integer.MIN_VALUE;
            for (int zz = Math.max(0, z - r); zz <= Math.min(n - 1, z + r); zz++) {
                lo = Math.min(lo, srcMin[zz]);
                hi = Math.max(hi, srcMax[zz]);
            }
            if (lo <= hi) {
                dstMin[z] = Math.min(dstMin[z], Math.max(0, lo - r));
                dstMax[z] = Math.max(dstMax[z], Math.min(n - 1, hi + r));
            }
        }
    }

    // Move the ranges with the field contents they describe (see shiftField: new[x] = old[x + dx]).
    static void rowsShift(int[] min, int[] max, int dx, int dz) {
        assert min.length >= cells && max.length >= cells : "row arrays shorter than the map";
        assert bandMin.length >= cells && bandMax.length >= cells : "scratch rows shorter than the map";
        System.arraycopy(min, 0, bandMin, 0, cells);
        System.arraycopy(max, 0, bandMax, 0, cells);
        rowsClear(min, max);
        for (int z = 0; z < cells; z++) {
            int sz = z + dz;
            if (sz < 0 || sz >= cells || bandMin[sz] > bandMax[sz]) {
                continue;
            }
            int lo = Math.max(0, bandMin[sz] - dx);
            int hi = Math.min(cells - 1, bandMax[sz] - dx);
            if (lo <= hi) {
                min[z] = lo;
                max[z] = hi;
            }
        }
    }

    static int reachCells() {
        return Mth.ceil(MAX_DIST) * cellsPerBlock;
    }

    // The transform over the band a field's seeds can reach, exact within it. Runs on the worker, so
    // everything it touches is handed in.
    static void chamferAround(float[] field, int[] seedMinX, int[] seedMaxX,
            int[] rowMin, int[] rowMax, int n) {
        rowsClear(rowMin, rowMax);
        rowsAddGrown(rowMin, rowMax, seedMinX, seedMaxX, reachCells(), n);
        chamferRows(field, rowMin, rowMax, n);
    }

    static void fillBox(float[] field, int x0, int z0, int x1, int z1, float v) {
        for (int z = Math.max(0, z0); z <= Math.min(cells - 1, z1); z++) {
            int from = z * cells + Math.max(0, x0), to = z * cells + Math.min(cells - 1, x1) + 1;
            if (from < to) {
                java.util.Arrays.fill(field, from, to, v);
            }
        }
    }

    // As fillCells, but only where it lowers the field: the band seeds (see bandSeedCells) are weaker
    // than a crossing's, and a block sitting under the surface must not rub out the ring of the one
    // standing through it in the same column.
    static void fillCellsMin(float[] field, int x0, int z0, int x1, int z1, float value) {
        assert field.length == cells * cells : "field is not the map's size";
        assert !Float.isNaN(value) : "NaN fill";
        x0 = Math.max(0, x0);
        z0 = Math.max(0, z0);
        x1 = Math.min(cells - 1, x1);
        z1 = Math.min(cells - 1, z1);
        for (int z = z0; z <= z1; z++) {
            int row = z * cells;
            for (int x = x0; x <= x1; x++) {
                if (value < field[row + x]) {
                    field[row + x] = value;
                }
            }
        }
    }

    static void fillCells(float[] field, int x0, int z0, int x1, int z1, float value) {
        x0 = Math.max(0, x0);
        z0 = Math.max(0, z0);
        x1 = Math.min(cells - 1, x1);
        z1 = Math.min(cells - 1, z1);
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                field[z * cells + x] = value;
            }
        }
    }

    /**
     * The transform over one rectangle (a stamp widened by MAX_DIST), relaxing a fresh seed into a field
     * that is already valid: neighbours outside are read, never written.
     */
    static void chamferRegion(float[] field, int bx0, int bz0, int bx1, int bz1) {
        assert field.length == cells * cells : "field is not the map's size";
        final int x0 = Math.max(0, bx0);
        final int z0 = Math.max(0, bz0);
        final int x1 = Math.min(cells - 1, bx1);
        final int z1 = Math.min(cells - 1, bz1);
        if (x0 > x1 || z0 > z1) {
            return;
        }
        final float d1 = 1.0F;
        final float d2 = DIAGONAL_STEP;
        final float d3 = KNIGHT_STEP;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                int i = z * cells + x;
                float d = field[i];
                if (x > 0) d = Math.min(d, field[i - 1] + d1);
                if (z > 0) d = Math.min(d, field[i - cells] + d1);
                if (x > 0 && z > 0) d = Math.min(d, field[i - cells - 1] + d2);
                if (x < cells - 1 && z > 0) d = Math.min(d, field[i - cells + 1] + d2);
                if (z > 0 && x > 1) d = Math.min(d, field[i - cells - 2] + d3);
                if (z > 0 && x < cells - 2) d = Math.min(d, field[i - cells + 2] + d3);
                if (z > 1 && x > 0) d = Math.min(d, field[i - 2 * cells - 1] + d3);
                if (z > 1 && x < cells - 1) d = Math.min(d, field[i - 2 * cells + 1] + d3);
                field[i] = d;
            }
        }
        for (int z = z1; z >= z0; z--) {
            for (int x = x1; x >= x0; x--) {
                int i = z * cells + x;
                float d = field[i];
                if (x < cells - 1) d = Math.min(d, field[i + 1] + d1);
                if (z < cells - 1) d = Math.min(d, field[i + cells] + d1);
                if (x < cells - 1 && z < cells - 1) d = Math.min(d, field[i + cells + 1] + d2);
                if (x > 0 && z < cells - 1) d = Math.min(d, field[i + cells - 1] + d2);
                if (z < cells - 1 && x < cells - 2) d = Math.min(d, field[i + cells + 2] + d3);
                if (z < cells - 1 && x > 1) d = Math.min(d, field[i + cells - 2] + d3);
                if (z < cells - 2 && x < cells - 1) d = Math.min(d, field[i + 2 * cells + 1] + d3);
                if (z < cells - 2 && x > 0) d = Math.min(d, field[i + 2 * cells - 1] + d3);
                field[i] = d;
            }
        }
    }

    // Two-pass chamfer distance transform: cheap O(n) approximate Euclidean distance (in cells), over
    // the whole field. One mask, in chamferRegion above, so the two can never disagree.
    static void chamferDistance(float[] field) {
        chamferRegion(field, 0, 0, cells - 1, cells - 1);
    }

    // chamferRegion over a range per row (see chamferAround), a field of n x n cells. The same two
    // passes and the same mask.
    static void chamferRows(float[] field, int[] minX, int[] maxX, int cells) {
        assert field.length >= cells * cells : "field is not the map's size";
        assert minX.length >= cells && maxX.length >= cells : "row arrays shorter than the map";
        final float d1 = 1.0F;
        final float d2 = DIAGONAL_STEP;
        final float d3 = KNIGHT_STEP;
        for (int z = 0; z < cells; z++) {
            for (int x = minX[z]; x <= maxX[z]; x++) {
                int i = z * cells + x;
                float d = field[i];
                if (x > 0) d = Math.min(d, field[i - 1] + d1);
                if (z > 0) d = Math.min(d, field[i - cells] + d1);
                if (x > 0 && z > 0) d = Math.min(d, field[i - cells - 1] + d2);
                if (x < cells - 1 && z > 0) d = Math.min(d, field[i - cells + 1] + d2);
                if (z > 0 && x > 1) d = Math.min(d, field[i - cells - 2] + d3);
                if (z > 0 && x < cells - 2) d = Math.min(d, field[i - cells + 2] + d3);
                if (z > 1 && x > 0) d = Math.min(d, field[i - 2 * cells - 1] + d3);
                if (z > 1 && x < cells - 1) d = Math.min(d, field[i - 2 * cells + 1] + d3);
                field[i] = d;
            }
        }
        for (int z = cells - 1; z >= 0; z--) {
            for (int x = maxX[z]; x >= minX[z]; x--) {
                int i = z * cells + x;
                float d = field[i];
                if (x < cells - 1) d = Math.min(d, field[i + 1] + d1);
                if (z < cells - 1) d = Math.min(d, field[i + cells] + d1);
                if (x < cells - 1 && z < cells - 1) d = Math.min(d, field[i + cells + 1] + d2);
                if (x > 0 && z < cells - 1) d = Math.min(d, field[i + cells - 1] + d2);
                if (z < cells - 1 && x < cells - 2) d = Math.min(d, field[i + cells + 2] + d3);
                if (z < cells - 1 && x > 1) d = Math.min(d, field[i + cells - 2] + d3);
                if (z < cells - 2 && x < cells - 1) d = Math.min(d, field[i + 2 * cells + 1] + d3);
                if (z < cells - 2 && x > 0) d = Math.min(d, field[i + 2 * cells - 1] + d3);
                field[i] = d;
            }
        }
    }

    // Eases shown toward target over the work rows: land cells seed foam at once, foam fades back, and
    // growth advances as a wavefront from the contact edge; widens shownMin/Max to where foam remains.
    static boolean ease(float[] field, float[] show, float stepCells, float[] blocksOnly) {
        assert field.length == show.length : "field and shown differ in size";
        assert stepCells >= 0.0F : "negative ease step";
        final float maxCells = MAX_DIST * cellsPerBlock;
        boolean changed = easeBack(field, show, stepCells, blocksOnly, maxCells);
        // The front's moves are the distance transform's own (diagonal, knight), so it grows in the shape
        // it settles into; orthogonal moves alone grew a diamond.
        final float diagonalStep = stepCells * DIAGONAL_STEP;
        final float knightStep = stepCells * KNIGHT_STEP;
        // The front reads two cells past a row's range in rows two away, so the ranges are copied with that margin.
        for (int z = 0; z < cells; z++) {
            int lo = Integer.MAX_VALUE;
            int hi = Integer.MIN_VALUE;
            for (int zz = Math.max(0, z - 2); zz <= Math.min(cells - 1, z + 2); zz++) {
                lo = Math.min(lo, workMin[zz]);
                hi = Math.max(hi, workMax[zz]);
            }
            if (lo <= hi) {
                lo = Math.max(0, lo - 2);
                hi = Math.min(cells - 1, hi + 2);
                System.arraycopy(show, z * cells + lo, scratch, z * cells + lo, hi - lo + 1);
            }
        }
        for (int z = 0; z < cells; z++) {
            for (int x = workMin[z]; x <= workMax[z]; x++) {
                int i = z * cells + x;
                float t = Math.min(field[i], maxCells);
                if (show[i] <= t) {
                    if (show[i] < maxCells) {
                        shownMin[z] = Math.min(shownMin[z], x);
                        shownMax[z] = Math.max(shownMax[z], x);
                    }
                    continue; // already grown to target
                }
                float allowed = allowed(i, x, z, stepCells, diagonalStep, knightStep);
                float s = Math.max(t, Math.min(show[i], allowed));
                if (s != show[i]) {
                    show[i] = s;
                    changed = true;
                }
                if (s < maxCells) {
                    shownMin[z] = Math.min(shownMin[z], x);
                    shownMax[z] = Math.max(shownMax[z], x);
                }
            }
        }
        return changed;
    }

    // Seeds the contact and fades retreating foam toward far water; returns whether any cell changed.
    static boolean easeBack(float[] field, float[] show, float stepCells, float[] blocksOnly, float maxCells) {
        assert field.length == show.length && field.length == cells * cells : "fields are not the map's size";
        assert maxCells > 0.0F : "max distance " + maxCells;
        boolean changed = false;
        for (int z = 0; z < cells; z++) {
            for (int x = workMin[z]; x <= workMax[z]; x++) {
                int i = z * cells + x;
                float t = Math.min(field[i], maxCells);
                float s = show[i];
                if (t <= 0.001F) {
                    if (s != 0.0F) { // land cell: foam source, snap in immediately
                        show[i] = 0.0F;
                        changed = true;
                    }
                } else if (s < t) { // foam should retreat: rise toward target at the base rate
                    show[i] = Math.min(t, s + stepCells);
                    changed = true;
                } else if (s > t && blocksOnly != null && t < blocksOnly[i]) {
                    // Nearer than the blocks make it: something moving put it there, so its ring snaps
                    // to it rather than creeping after a moving hull.
                    show[i] = t;
                    changed = true;
                }
            }
        }

        return changed;
    }

    // How foamed a cell may grow this tick: its nearest neighbour in scratch, plus the front's step.
    static float allowed(int i, int x, int z, float stepCells, float diagonalStep, float knightStep) {
        assert i == z * cells + x : "cell index off its x, z";
        assert x >= 0 && x < cells && z >= 0 && z < cells : "cell off the map";
        boolean west = x > 0;
        boolean east = x < cells - 1;
        boolean north = z > 0;
        boolean south = z < cells - 1;
        boolean west2 = x > 1;
        boolean east2 = x < cells - 2;
        boolean north2 = z > 1;
        boolean south2 = z < cells - 2;
        float allowed = scratch[i] + stepCells;      // front creeps stepCells per tick
        if (west) allowed = Math.min(allowed, scratch[i - 1] + stepCells);
        if (east) allowed = Math.min(allowed, scratch[i + 1] + stepCells);
        if (north) allowed = Math.min(allowed, scratch[i - cells] + stepCells);
        if (south) allowed = Math.min(allowed, scratch[i + cells] + stepCells);
        if (west && north) allowed = Math.min(allowed, scratch[i - cells - 1] + diagonalStep);
        if (east && north) allowed = Math.min(allowed, scratch[i - cells + 1] + diagonalStep);
        if (west && south) allowed = Math.min(allowed, scratch[i + cells - 1] + diagonalStep);
        if (east && south) allowed = Math.min(allowed, scratch[i + cells + 1] + diagonalStep);
        if (west2 && north) allowed = Math.min(allowed, scratch[i - cells - 2] + knightStep);
        if (east2 && north) allowed = Math.min(allowed, scratch[i - cells + 2] + knightStep);
        if (west2 && south) allowed = Math.min(allowed, scratch[i + cells - 2] + knightStep);
        if (east2 && south) allowed = Math.min(allowed, scratch[i + cells + 2] + knightStep);
        if (west && north2) allowed = Math.min(allowed, scratch[i - 2 * cells - 1] + knightStep);
        if (east && north2) allowed = Math.min(allowed, scratch[i - 2 * cells + 1] + knightStep);
        if (west && south2) allowed = Math.min(allowed, scratch[i + 2 * cells - 1] + knightStep);
        if (east && south2) allowed = Math.min(allowed, scratch[i + 2 * cells + 1] + knightStep);
        return allowed;
    }

    // Translate a shown field by (dx, dz) cells when the map re-centres; exposed cells become far water.
    static void shiftField(float[] show, int dx, int dz) {
        assert show.length == cells * cells : "field is not the map's size";
        assert Math.abs(dx) <= Integer.MAX_VALUE / 2 && Math.abs(dz) <= Integer.MAX_VALUE / 2 : "shift overflows";
        final float maxCells = MAX_DIST * cellsPerBlock;
        for (int z = 0; z < cells; z++) {
            int sz = z + dz;
            for (int x = 0; x < cells; x++) {
                int sx = x + dx;
                scratch[z * cells + x] = (sx >= 0 && sx < cells && sz >= 0 && sz < cells)
                        ? show[sz * cells + sx]
                        : maxCells;
            }
        }
        System.arraycopy(scratch, 0, show, 0, show.length);
    }

}
