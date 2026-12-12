package com.fogged.render;

import java.util.concurrent.Future;
import static com.fogged.render.WaterlineChamfer.*;
import static com.fogged.render.WaterlineSeeds.*;
import static com.fogged.render.WaterlineStamps.*;
import static com.fogged.render.WaterlineTexture.*;
import static com.fogged.render.WaterlineMap.*;

/** One rebuild of the waterline map's block fields, into buffers of its own until it is swapped in whole. */
final class WaterlineRescan {
    private WaterlineRescan() {
    }

    /**
     * One rebuild of the block fields into buffers of its own: blocks scanned a stripe a tick on the render
     * thread, the transform on the worker, then swapped in whole so the live fields are never half done.
     */
    static final class Rescan {
        final int generation;
        final int originX;
        final int originZ;
        final int surfaceRow;
        final double surfaceY;
        final double band;
        final float foamWidth;
        final float[] target;
        final float[] targetP;
        final float[] targetN;
        final int[] seedMin;
        final int[] seedMax;
        final int[] seedMinP;
        final int[] seedMaxP;
        final int[] seedMinN;
        final int[] seedMaxN;
        final int[] bandMin;
        final int[] bandMax;
        int[] flowingColumns;
        int flowingColumnCount;
        int nextRow;          // next block row of the scan
        Future<?> chamfer;    // set once the scan is done and the transform is on the worker
        double chamferMs;

        Rescan(Rescan buffers, int generation, int originX, int originZ, int surfaceRow,
                double surfaceY, double band, float foamWidth) {
            this.generation = generation;
            this.originX = originX;
            this.originZ = originZ;
            this.surfaceRow = surfaceRow;
            this.surfaceY = surfaceY;
            this.band = band;
            this.foamWidth = foamWidth;
            boolean reuse = buffers != null && buffers.target.length == cells * cells;
            target = reuse ? buffers.target : new float[cells * cells];
            targetP = reuse ? buffers.targetP : new float[cells * cells];
            targetN = reuse ? buffers.targetN : new float[cells * cells];
            seedMin = reuse ? buffers.seedMin : new int[cells];
            seedMax = reuse ? buffers.seedMax : new int[cells];
            seedMinP = reuse ? buffers.seedMinP : new int[cells];
            seedMaxP = reuse ? buffers.seedMaxP : new int[cells];
            seedMinN = reuse ? buffers.seedMinN : new int[cells];
            seedMaxN = reuse ? buffers.seedMaxN : new int[cells];
            bandMin = reuse ? buffers.bandMin : new int[cells];
            bandMax = reuse ? buffers.bandMax : new int[cells];
            flowingColumns = reuse ? buffers.flowingColumns : new int[64];
            java.util.Arrays.fill(target, INF);
            java.util.Arrays.fill(targetP, INF);
            java.util.Arrays.fill(targetN, INF);
            rowsClear(seedMin, seedMax);
            rowsClear(seedMinP, seedMaxP);
            rowsClear(seedMinN, seedMaxN);
        }

        // Buffers only, for the next rebuild: the live fields this one displaced.
        Rescan(float[] target, float[] targetP, float[] targetN, int[] seedMin, int[] seedMax,
                int[] seedMinP, int[] seedMaxP, int[] seedMinN, int[] seedMaxN,
                int[] bandMin, int[] bandMax, int[] flowingColumns) {
            this.generation = -1;
            this.originX = 0;
            this.originZ = 0;
            this.surfaceRow = 0;
            this.surfaceY = 0.0;
            this.band = 0.0;
            this.foamWidth = 0.0F;
            this.target = target;
            this.targetP = targetP;
            this.targetN = targetN;
            this.seedMin = seedMin;
            this.seedMax = seedMax;
            this.seedMinP = seedMinP;
            this.seedMaxP = seedMaxP;
            this.seedMinN = seedMinN;
            this.seedMaxN = seedMaxN;
            this.bandMin = bandMin;
            this.bandMax = bandMax;
            this.flowingColumns = flowingColumns;
        }

        // The transform over the band each field's seeds can reach (see chamferAround), off the render
        // thread. Reads nothing that changes under it: its own buffers, and the cell count it was
        // built at -- a rebuild at another size drops it by generation.
        void chamferAll() {
            long t0 = System.nanoTime();
            int n = seedMin.length;
            chamferAround(target, seedMin, seedMax, bandMin, bandMax, n);
            chamferAround(targetP, seedMinP, seedMaxP, bandMin, bandMax, n);
            chamferAround(targetN, seedMinN, seedMaxN, bandMin, bandMax, n);
            chamferMs = (System.nanoTime() - t0) / 1.0e6;
        }
    }

}
