package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.RenderConfig;
import com.fogged.Fogged;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;



import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import net.minecraft.world.phys.Vec3;
import static com.fogged.render.WaterlineChamfer.*;
import static com.fogged.render.WaterlineSeeds.*;
import static com.fogged.render.WaterlineStamps.*;
import static com.fogged.render.WaterlineTexture.*;
import static com.fogged.render.WaterlineRescan.*;

// A camera-centred, world-aligned map of distance to the nearest waterline, at cellsPerBlock cells per
// block, which the surface shader draws foam rings from; shown eases toward target so foam grows and fades.
public final class WaterlineMap {
    /** Sub-block resolution of the foam distance field, cells per block (1 to 4). */
    public static final int CELLS_PER_BLOCK = 4;
    /** How far above and below the plane something still raises foam, in blocks. */
    public static final double FOAM_REACH = 1.0;


    public static final float MAX_DIST = 8.0F;       // distances are clamped/stored up to this many blocks
    static final int RECOMPUTE_INTERVAL = 5;  // ticks between starting full target rebuilds
    static final int RESEED_STRIPES = 4;      // ticks a rebuild's block scan is spread over
    static final float EASE_CELLS_PER_TICK = 0.25F; // how fast shown[] chases target[] (foam ramp)
    static final int MIN_SIZE = 48;           // clamp the simulation-distance-driven block edge
    static final int MAX_SIZE = 192;
    static final float INF = 1.0e9F;
    // How far above and below the surface something still raises foam, in blocks; read once per rescan.
    static double foamBand() {
        return FOAM_REACH;
    }

    // A diagonal step's cost; the distance transform and the foam's growth front must share every step,
    // or the front changes shape as it catches up.
    static final float DIAGONAL_STEP = 1.41421356F;   // sqrt(2)
    // The knight move (1,2): with it the chamfer's error drops from ~7.6% to ~2%, under what the foam's
    // bands resolve, where octagonal contours read as a star.
    static final float KNIGHT_STEP = 2.23606798F;

    // Whether the Sable physics mod is present, so its sub-levels can also generate foam.
    static final boolean SABLE = ModList.get().isLoaded("sable");

    static DynamicTexture texture;
    // Ready-to-draw RGB of the foam ring, built only while a shader pack draws the plane (see
    // FogPlaneRenderer): that path goes through the pack's own program, which can only multiply a
    // texture by a vertex colour, so the foam ramp fog_plane.fsh normally evaluates per fragment is
    // baked here instead.
    static DynamicTexture foamColorTexture;
    // Colours/width the baked foam texture was last built with, so a live config edit rebuilds it even
    // when the distance field itself is unchanged.
    static int lastFoamSignature = 0;
    static int size = 0;          // current block edge length of the map
    static int cellsPerBlock = 4; // sub-block grid resolution; see CELLS_PER_BLOCK
    static int cells = 0;         // texel/cell edge length = size * cellsPerBlock
    // Two independent foam fields so full-strength (solid/entity) foam and half-strength plant foam
    // form separately and never override one another -- they are combined by max in the shader.
    static float[] target = new float[0];   // distance to nearest solid block / entity
    static float[] shown = new float[0];     // eased version of target (R channel)
    static float[] targetP = new float[0];  // distance to nearest plant
    static float[] shownP = new float[0];    // eased version of targetP (G channel)
    // Distance to things near the surface without crossing it: they ring foam but never open the plane,
    // so they are kept apart from the crossings the dissolve reads.
    static float[] targetN = new float[0];
    static float[] shownN = new float[0];    // eased version of targetN (B channel)
    // How far out of the nearest ship's footprint, as a share of its clearing band (A channel): the vapour
    // clears over a ship and thins across the band. This tick's, not eased, to keep up with a moving ship.
    static float[] targetH = new float[0];
    static float[] shipDist = new float[0]; // one ship's distance to its footprint, in cells
    static float[] scratch = new float[0];
    // Distance to the nearest solid BLOCK only, chamfered, kept between rescans. Entities and Sable
    // sub-levels are stamped onto a copy of it every tick (see restampDynamic), so what moves is
    // re-seeded at tick rate while the expensive block scan keeps its own slower cadence.
    static float[] blockDist = new float[0];
    static float[] blockDistN = new float[0]; // the same, for the band field

    // Cell boxes stamped by whatever was crossing last time, so only those get relaxed back in. On
    // overflow the whole field is chamfered instead, which is what the map did every rescan anyway.
    static final int MAX_STAMP_BOXES = 32;
    static final int[] stampBoxes = new int[MAX_STAMP_BOXES * 4];
    static int stampBoxCount;
    static boolean stampOverflow;
    static boolean lastStamped;
    // World block X/Z of every column whose surface-row block is liquid that CROSSES the surface, as
    // of the last rescan: a fall, a current, or standing water with a side open to the air (a wall of
    // it, a fountain), as opposed to a pool the surface merely passes through. FogPlaneRenderer draws
    // these as depth-only boxes into the soft edge's depth snapshot, since water itself is drawn after
    // the plane and so never reaches it (see WaterProxies#draw).
    static int[] flowingColumns = new int[64];
    static int flowingColumnCount;
    static int originX;           // world block X of the map's corner
    static int originZ;           // world block Z of the map's corner
    static int lastSurfaceRow = Integer.MIN_VALUE;
    static long lastRecomputeTick = Long.MIN_VALUE;

    // The rebuild of the block fields in flight, if any (see Rescan), and the buffers the last one
    // left behind, kept for the next so a rebuild every few ticks does not allocate the map over.
    static Rescan rescan;
    static Rescan spare;
    static int generation;
    static final ExecutorService CHAMFER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Fogged waterline chamfer");
        t.setDaemon(true);
        return t;
    });

    static long lastTick = Long.MIN_VALUE;

    // The work's cell range per row (x0 > x1 for none): past MAX_DIST round the seeds the fields stay far
    // water, so the transform, ease and refill stay in this band instead of sweeping the whole map.
    static int[] seedMin = new int[0];   // solid/entity seeds of the last rescan, per row
    static int[] seedMax = new int[0];
    static int[] seedMinP = new int[0];  // plant seeds
    static int[] seedMaxP = new int[0];
    static int[] seedMinN = new int[0];  // band seeds
    static int[] seedMaxN = new int[0];
    static int[] shownMin = new int[0];  // where any foam still shows after the last ease
    static int[] shownMax = new int[0];
    static int[] workMin = new int[0];   // this tick's ease and refill range
    static int[] workMax = new int[0];
    static int[] bandMin = new int[0];   // scratch: a seed range grown by the reach
    static int[] bandMax = new int[0];
    static boolean workFull = true;      // refill the whole texture this tick

    // Wall times of the last rescan's parts and the last tick's parts, for the debug HUD.
    static double lastReseedMs;
    static double lastChamferMs;
    static double lastStampMs;
    static double lastEaseMs;
    static double lastUploadMs;

    private WaterlineMap() {
    }

    public static int textureId() {
        return texture == null ? 0 : texture.getId();
    }

    /** Baked foam-ring colour map; 0 until a frame has asked for it (see {@link #update}). */
    public static int foamColorTextureId() {
        return foamColorTexture == null ? 0 : foamColorTexture.getId();
    }

    /** Radii in blocks over which the map's answer fades to nothing, for the debug HUD: {from, to}. */
    public static float[] fadeRadii() {
        float halfSize = size * 0.5F;
        float to = Math.max(1.0F, halfSize - FOAM_FADE_MARGIN);
        return new float[] { Math.min(FOAM_FADE_START * halfSize, to - 1.0F), to };
    }

    public static int size() {
        return size;
    }

    /** Columns of flowing liquid crossing the surface as of the last rescan; see {@link #flowingColumnX}. */
    public static int flowingColumnCount() {
        return flowingColumnCount;
    }

    public static int flowingColumnX(int i) {
        return flowingColumns[i * 2];
    }

    public static int flowingColumnZ(int i) {
        return flowingColumns[i * 2 + 1];
    }

    // Current sub-block grid resolution (cells per block); read by the plane/vapour shaders' pixel-snap
    // uniforms so their pixelation always matches the map's actual resolution (see CELLS_PER_BLOCK).
    public static int cellsPerBlock() {
        return cellsPerBlock;
    }

    public static float originX() {
        return originX;
    }

    public static float originZ() {
        return originZ;
    }

    // Driven every frame: rescans on a move or every few ticks, eases once a tick, and sprays foam.
    static int lastWellsVersion = Integer.MIN_VALUE;

    public static void update(Level level, Vec3 camPos, int surfaceRow, int mapBlocks, boolean wantFoamColor) {
        assert level != null && camPos != null : "update without a level or camera";
        assert mapBlocks > 0 : "map size " + mapBlocks;
        // The surface's own height, not its block row: the foam band is measured in half blocks.
        double surfaceY = MurkField.openSurface(level);
        int want = Mth.clamp(mapBlocks, MIN_SIZE, MAX_SIZE);
        int wantC = Mth.clamp(CELLS_PER_BLOCK, 1, 4);
        if (texture == null || want != size || wantC != cellsPerBlock) {
            rebuild(want, wantC);
        }
        boolean foamColorDirty = syncFoamColorTexture(wantFoamColor);
        int cx = Mth.floor(camPos.x) - size / 2;
        int cz = Mth.floor(camPos.z) - size / 2;
        long tick = level.getGameTime();
        boolean originMoved = cx != originX || cz != originZ;
        if (originMoved) {
            moveOrigin(cx, cz);
        }
        boolean newTick = tick != lastTick;
        boolean recomputed = newTick && adoptRescan();
        if (newTick) {
            stepRescan(level, tick, surfaceRow, surfaceY, cx, cz);
        }
        // Ease and upload at most once a tick, or at once after a re-centre.
        if (newTick || originMoved) {
            long t0 = System.nanoTime();
            boolean restamped = restampDynamic(level, surfaceRow, surfaceY, foamBand());
            long t1 = System.nanoTime();
            long elapsed = lastTick == Long.MIN_VALUE ? 1 : Math.max(1, tick - lastTick);
            float step = EASE_CELLS_PER_TICK * elapsed;
            workRegion();
            boolean changed = ease(target, shown, step, blockDist);
            changed |= ease(targetP, shownP, step, null);
            changed |= ease(targetN, shownN, step, blockDistN);
            lastStampMs = (t1 - t0) / 1.0e6;
            lastEaseMs = (System.nanoTime() - t1) / 1.0e6;
            lastTick = tick;
            if (changed || originMoved || recomputed || restamped || foamColorDirty) {
                long t2 = System.nanoTime();
                upload(!(workFull || foamColorDirty));
                workFull = false;
                lastUploadMs = (System.nanoTime() - t2) / 1.0e6;
                foamColorDirty = false;
            }
            if (newTick) {
                FoamSpray.emit(level, camPos, surfaceRow);
            }
        }
        if (foamColorDirty) {
            upload(false); // config edit, or the map just asked for, on a frame that wasn't going to re-upload
        }
    }

    // Shifts every field by the map's move, so walking needs no rescan; the strip that comes in reads as
    // far water until the next one, hidden by the foam's ease at the rim.
    static void moveOrigin(int cx, int cz) {
        assert cellsPerBlock >= 1 && cellsPerBlock <= 4 : "cells per block " + cellsPerBlock;
        assert shown.length == cells * cells : "shown field is not the map's size";
        int dx = (cx - originX) * cellsPerBlock;
        int dz = (cz - originZ) * cellsPerBlock;
        shiftField(shown, dx, dz);
        shiftField(shownP, dx, dz);
        shiftField(shownN, dx, dz);
        shiftField(target, dx, dz);
        shiftField(targetP, dx, dz);
        shiftField(targetN, dx, dz);
        shiftField(targetH, dx, dz);
        shiftField(blockDist, dx, dz);
        shiftField(blockDistN, dx, dz);
        rowsShift(seedMin, seedMax, dx, dz);
        rowsShift(seedMinP, seedMaxP, dx, dz);
        rowsShift(seedMinN, seedMaxN, dx, dz);
        rowsShift(shownMin, shownMax, dx, dz);
        workFull = true; // the strip that came in has to be drawn
        originX = cx;
        originZ = cz;
    }

    // One tick of the rebuild (see Rescan): start one when due, scanning a stripe of the one in flight. A
    // moved surface or changed wells drop the one in flight, as it seeds the old heights.
    static void stepRescan(Level level, long tick, int surfaceRow, double surfaceY, int cx, int cz) {
        assert level != null : "rescan without a level";
        assert Double.isFinite(surfaceY) : "surface " + surfaceY;
        boolean wellsMoved = MurkSurfaces.version() != lastWellsVersion;
        boolean moved = surfaceRow != lastSurfaceRow || wellsMoved;
        if (moved && rescan != null) {
            rescan = null;
        }
        if (rescan == null && (moved || tick - lastRecomputeTick >= RECOMPUTE_INTERVAL)) {
            lastSurfaceRow = surfaceRow;
            lastWellsVersion = MurkSurfaces.version();
            lastRecomputeTick = tick;
            rescan = new Rescan(spare, ++generation, cx, cz, surfaceRow, surfaceY, foamBand(),
                    (float) (double) RenderConfig.FOAM_WIDTH.get());
            spare = null;
            lastReseedMs = 0.0;
        }
        if (rescan != null && rescan.chamfer == null) {
            long t0 = System.nanoTime();
            reseedStripe(level, rescan);
            lastReseedMs += (System.nanoTime() - t0) / 1.0e6;
            if (rescan.nextRow >= size) {
                Rescan job = rescan;
                job.chamfer = CHAMFER.submit(job::chamferAll);
            }
        }
    }

    // This tick's work rows: all a seed or stamp can reach, plus where foam still shows (it may be
    // retreating); the ease narrows shownMin/Max to where foam is for the next tick.
    static void workRegion() {
        assert workMin.length >= cells && workMax.length >= cells : "work rows shorter than the map";
        assert shownMin.length >= cells && seedMin.length >= cells : "rows shorter than the map";
        rowsClear(workMin, workMax);
        rowsAddGrown(workMin, workMax, shownMin, shownMax, 0);
        rowsAddGrown(workMin, workMax, seedMin, seedMax, reachCells());
        rowsAddGrown(workMin, workMax, seedMinP, seedMaxP, reachCells());
        rowsAddGrown(workMin, workMax, seedMinN, seedMaxN, reachCells());
        if (stampOverflow) {
            rowsAdd(workMin, workMax, 0, 0, cells - 1, cells - 1);
        } else {
            int r = reachCells();
            for (int i = 0; i < stampBoxCount; i++) {
                rowsAdd(workMin, workMax, Math.max(0, stampBoxes[i * 4] - r), stampBoxes[i * 4 + 1] - r,
                        Math.min(cells - 1, stampBoxes[i * 4 + 2] + r), stampBoxes[i * 4 + 3] + r);
            }
        }
        rowsClear(shownMin, shownMax);
    }

    // Stamps Sable ships' hulls into the fields, and each footprint into shipDist for the vapour's thinning
    // band (targetH); u is the stamped cells' box. Reused every tick on the render thread, reset before each stamp.
    static final ShipStamper SHIPS = new ShipStamper();
    static final java.util.List<Entity> CROSSING = new java.util.ArrayList<>();

    // The foam ramp fog_plane.fsh computes (fogged_foam.glsl), baked on the CPU for the pack plane; keep
    // the two in step.
    static final float FOAM_STEPS = 4.0F;     // == fog_plane.fsh FOAM_STEPS
    static final float SOLID_STRENGTH = 1.0F; // == fogged_foam.glsl FOGGED_SOLID_STRENGTH
    static final float PLANT_STRENGTH = 0.5F; // == fogged_foam.glsl FOGGED_PLANT_STRENGTH
    static final float PLANE_BASE = 0.92F;    // == fog_plane.fsh planarFog's plane-colour scale
    // Where the foam starts fading, as a share of the map's half-width; must match FOGGED_FOAM_FADE_START
    // in fogged_iris.glsl and fogged_foam.glsl.
    static final float FOAM_FADE_START = 0.60F;
    /** Blocks of margin inside the inscribed circle: the camera sits within one block of the centre. */
    static final float FOAM_FADE_MARGIN = 1.0F;

    // (Re)allocates the fields and the texture for a new block size or cell resolution.
    static void rebuild(int newSize, int newCellsPerBlock) {
        assert newSize >= MIN_SIZE && newSize <= MAX_SIZE : "map size " + newSize;
        assert newCellsPerBlock >= 1 && newCellsPerBlock <= 4 : "cells per block " + newCellsPerBlock;
        size = newSize;
        cellsPerBlock = newCellsPerBlock;
        rescan = null; // a rebuild in flight is at the old size; the worker's copy is dropped by generation
        spare = null;
        generation++;
        allocateFields();
        workFull = true;
        newTexture();
        lastSurfaceRow = Integer.MIN_VALUE;
        lastRecomputeTick = Long.MIN_VALUE;
        lastTick = Long.MIN_VALUE;
    }

    // Every field at the current size, all far water: no foam, so it eases in.
    static void allocateFields() {
        assert size > 0 && cellsPerBlock > 0 : "fields for an empty map";
        assert (long) size * cellsPerBlock * size * cellsPerBlock < Integer.MAX_VALUE : "map too large for one array";
        final float maxCells = MAX_DIST * cellsPerBlock;
        cells = size * cellsPerBlock;
        target = new float[cells * cells];
        shown = new float[cells * cells];
        targetP = new float[cells * cells];
        shownP = new float[cells * cells];
        targetN = new float[cells * cells];
        shownN = new float[cells * cells];
        targetH = new float[cells * cells];
        java.util.Arrays.fill(targetH, 1.0F);
        shipDist = new float[cells * cells];
        scratch = new float[cells * cells];
        blockDist = new float[cells * cells];
        blockDistN = new float[cells * cells];
        java.util.Arrays.fill(blockDist, maxCells);
        java.util.Arrays.fill(blockDistN, maxCells);
        java.util.Arrays.fill(target, maxCells);
        java.util.Arrays.fill(targetP, maxCells);
        java.util.Arrays.fill(targetN, maxCells);
        java.util.Arrays.fill(shown, maxCells); // start with no foam so it eases in
        java.util.Arrays.fill(shownP, maxCells);
        java.util.Arrays.fill(shownN, maxCells);
        seedMin = new int[cells];
        seedMax = new int[cells];
        seedMinP = new int[cells];
        seedMaxP = new int[cells];
        seedMinN = new int[cells];
        seedMaxN = new int[cells];
        shownMin = new int[cells];
        shownMax = new int[cells];
        workMin = new int[cells];
        workMax = new int[cells];
        bandMin = new int[cells];
        bandMax = new int[cells];
        rowsClear(seedMin, seedMax);
        rowsClear(seedMinP, seedMaxP);
        rowsClear(seedMinN, seedMaxN);
        rowsClear(shownMin, shownMax);
    }

    /** Last frame's lastReseedMs, for the debug HUD. */
    public static double lastReseedMs() {
        return lastReseedMs;
    }

    /** Last frame's lastChamferMs, for the debug HUD. */
    public static double lastChamferMs() {
        return lastChamferMs;
    }

    /** Last frame's lastStampMs, for the debug HUD. */
    public static double lastStampMs() {
        return lastStampMs;
    }

    /** Last frame's lastEaseMs, for the debug HUD. */
    public static double lastEaseMs() {
        return lastEaseMs;
    }

    /** Last frame's lastUploadMs, for the debug HUD. */
    public static double lastUploadMs() {
        return lastUploadMs;
    }
}
