package com.fogged.render;

import com.fogged.Config;
import com.fogged.murk.MurkField;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.phys.Vec3;

/**
 * The murk's walls and floors around each cut past where Distant Horizons' LODs begin, built from the same
 * maps the surface's holes are cut from ({@link MurkColumns}, then {@link FarColumns}), so they line up.
 * Drawn in DH's pass with the surface's shader, opaque and depth-written, so DH fogs them as its terrain.
 */
public final class FarWalls {

    private static final int FLOATS = 7;              // per piece: x0 z0 x1 z1, top, bottom, kind
    private static final float FLOOR = 0.0F;          // kinds: a floor, or a wall and the way to its clear side
    private static final float[] INTO = { 1.0F, 2.0F, 3.0F, 4.0F }; // +z, -z, +x, -x
    private static final int MAX_PIECES = 1 << 18;
    private static final float NUDGE = 0.05F;          // blocks off the faces they stand on, near by
    private static final float NUDGE_PER_BLOCK = 0.0005F; // and more per block away
    private static final float WELL_KIND = 3.0F;      // fog_plane's LocalSurface for a well's floor and sides

    private static float[] pieces = new float[FLOATS * 256];
    private static int count;
    private static float[] walls = new float[FLOATS * 256];
    private static int wallCount;
    private static int builtVersion = -1;
    private static int builtFine = -1;

    private FarWalls() {
    }

    /**
     * Draws the pieces between {@code nearCut} and {@code outer} from the camera at {@code cam} as the far
     * surface is drawn (FogPlaneRenderer.beginFar), floors spotted like it and walls pouring like a well's.
     */
    public static void drawFar(Minecraft mc, Vec3 cam, float nearCut, float outer) {
        assert mc != null && cam != null : "far walls without a frame";
        assert RenderSystem.isOnRenderThread() : "far walls off the render thread";
        if (mc.level == null) {
            return;
        }
        if (builtVersion != FarColumns.version() || builtFine != MurkColumns.version()) {
            build(MurkField.openSurface(mc.level), mc.level.getMinBuildHeight());
        }
        draw(mc, cam, nearCut, outer);
    }

    private static void draw(Minecraft mc, Vec3 cam, float nearCut, float outer) {
        if (count + wallCount == 0) {
            return;
        }
        ShaderInstance shader = FogPlaneRenderer.beginFar(mc, cam, nearCut, outer);
        if (shader == null) {
            return;
        }
        // A well's kind (3): the world's grid, no cut columns (the walls are their edge).
        MurkColumns.unbind(shader);
        shader.safeGetUniform("LocalSurface").set(WELL_KIND);
        float[] c = Config.planeColor();
        RenderSystem.setShaderColor(c[0], c[1], c[2], 1.0F);
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        float nearSqr = nearCut * nearCut;
        int drawn = 0;
        for (int i = 0; i < count; i++) {
            drawn += emit(bb, pieces, i * FLOATS, cam, nearSqr) ? 1 : 0;
        }
        for (int i = 0; i < wallCount; i++) {
            drawn += emit(bb, walls, i * FLOATS, cam, nearSqr) ? 1 : 0;
        }
        if (drawn > 0) {
            BufferUploader.drawWithShader(bb.buildOrThrow());
        } else {
            bb.build(); // nothing past the cut: let the builder go empty
        }
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        shader.safeGetUniform("LocalSurface").set(0.0F);
        FogPlaneRenderer.endFar();
        RenderSystem.enableCull();
    }

    // One piece, camera-relative, if its middle is past the cut. A floor's colour is a face with no ringed
    // edges; a wall's says standing (b), how far down (g) and foam at its head (a), as a well's side.
    private static boolean emit(BufferBuilder bb, float[] pieces, int at, Vec3 cam, float nearSqr) {
        float x0 = (float) (pieces[at] - cam.x);
        float z0 = (float) (pieces[at + 1] - cam.z);
        float x1 = (float) (pieces[at + 2] - cam.x);
        float z1 = (float) (pieces[at + 3] - cam.z);
        float mx = (x0 + x1) * 0.5F;
        float mz = (z0 + z1) * 0.5F;
        if (mx * mx + mz * mz < nearSqr) {
            return false;
        }
        // Off the LOD faces they stand on, by more the further off, where depth tells less apart.
        float nudge = NUDGE + NUDGE_PER_BLOCK * (float) Math.sqrt(mx * mx + mz * mz);
        float top = (float) (pieces[at + 4] - cam.y);
        float bottom = (float) (pieces[at + 5] - cam.y);
        if (pieces[at + 6] == FLOOR) {
            top += nudge;
            bb.addVertex(x0, top, z0).setColor(0.5F, 0.5F, 0.0F, 0.0F);
            bb.addVertex(x0, top, z1).setColor(0.5F, 0.5F, 0.0F, 0.0F);
            bb.addVertex(x1, top, z1).setColor(0.5F, 0.5F, 0.0F, 0.0F);
            bb.addVertex(x1, top, z0).setColor(0.5F, 0.5F, 0.0F, 0.0F);
            return true;
        }
        int into = (int) pieces[at + 6];
        float dx = into == 3 ? nudge : into == 4 ? -nudge : 0.0F;
        float dz = into == 1 ? nudge : into == 2 ? -nudge : 0.0F;
        // Stretched as far along, or the walls of a stepped edge, nudged apart, open at every corner.
        float sx = dz != 0.0F ? Math.signum(x1 - x0) * nudge : 0.0F;
        float sz = dx != 0.0F ? Math.signum(z1 - z0) * nudge : 0.0F;
        x0 += dx - sx;
        x1 += dx + sx;
        z0 += dz - sz;
        z1 += dz + sz;
        top += nudge; // and up past the surface's hole edge, or a sliver opens between them
        bb.addVertex(x0, top, z0).setColor(0.0F, 0.0F, 1.0F, 1.0F);
        bb.addVertex(x0, bottom, z0).setColor(0.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(x1, bottom, z1).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(x1, top, z1).setColor(1.0F, 0.0F, 1.0F, 1.0F);
        return true;
    }

    // The two maps the walls are read from: the block map where it reaches, the coarse cells past it, so
    // each wall stands on the edge the surface's hole is cut to there.
    private enum Grid {
        FINE, COARSE;

        int depth(int tx, int tz) {
            return this == FINE ? MurkColumns.depthAt(tx, tz) : FarColumns.depthAt(tx, tz);
        }

        int cell() {
            return this == FINE ? 1 : FarColumns.cell();
        }

        int originX() {
            return this == FINE ? MurkColumns.originX() : FarColumns.originX();
        }

        int originZ() {
            return this == FINE ? MurkColumns.originZ() : FarColumns.originZ();
        }
    }

    // Every cut cell's floor, and a wall on each side where its neighbour is cut less deep.
    private static void build(double surface, int minBuild) {
        builtVersion = FarColumns.version();
        builtFine = MurkColumns.version();
        count = 0;
        wallCount = 0;
        if (MurkColumns.live()) {
            walk(Grid.FINE, MurkColumns.boxMinX(), MurkColumns.boxMinZ(), MurkColumns.boxMaxX() + 1,
                    MurkColumns.boxMaxZ() + 1, MurkColumns.size(), MurkColumns.top(), surface, minBuild);
        }
        if (FarColumns.any()) {
            walk(Grid.COARSE, FarColumns.boxMinX(), FarColumns.boxMinZ(), FarColumns.boxMaxX(), FarColumns.boxMaxZ(),
                    FarColumns.size(), FarColumns.top(), surface, minBuild);
        }
    }

    private static void walk(Grid grid, int minX, int minZ, int maxX, int maxZ, int size, int top, double surface,
            int minBuild) {
        int cell = grid.cell();
        int tx0 = Math.max(0, Math.floorDiv(minX - grid.originX(), cell));
        int tx1 = Math.min(size - 1, Math.floorDiv(maxX - grid.originX(), cell));
        int tz0 = Math.max(0, Math.floorDiv(minZ - grid.originZ(), cell));
        int tz1 = Math.min(size - 1, Math.floorDiv(maxZ - grid.originZ(), cell));
        for (int tz = tz0; tz <= tz1; tz++) {
            for (int tx = tx0; tx <= tx1; tx++) {
                int d = grid.depth(tx, tz);
                if (d > 0 && (grid == Grid.FINE || !inFine(grid, tx, tz))) {
                    cellPieces(grid, tx, tz, d, top, surface, minBuild);
                }
            }
        }
    }

    // Whether a coarse cell's middle lies in the block map, which then has the walls there.
    private static boolean inFine(Grid grid, int tx, int tz) {
        if (!MurkColumns.live()) {
            return false;
        }
        int cell = grid.cell();
        int x = grid.originX() + tx * cell + cell / 2 - MurkColumns.originX();
        int z = grid.originZ() + tz * cell + cell / 2 - MurkColumns.originZ();
        return x >= 0 && z >= 0 && x < MurkColumns.size() && z < MurkColumns.size();
    }

    private static void cellPieces(Grid grid, int tx, int tz, int d, int top, double surface, int minBuild) {
        int cell = grid.cell();
        double x0 = grid.originX() + (double) tx * cell;
        double z0 = grid.originZ() + (double) tz * cell;
        double floor = top - d;
        if (floor > minBuild + 1) {
            add(x0, z0, x0 + cell, z0 + cell, floor, floor, FLOOR);
        }
        double half = cell * 0.5;
        side(cutTop(x0 + half, z0 - half, surface), floor, x0, z0, x0 + cell, z0, INTO[0]);
        side(cutTop(x0 + half, z0 + cell + half, surface), floor, x0, z0 + cell, x0 + cell, z0 + cell, INTO[1]);
        side(cutTop(x0 - half, z0 + half, surface), floor, x0, z0, x0, z0 + cell, INTO[2]);
        side(cutTop(x0 + cell + half, z0 + half, surface), floor, x0 + cell, z0, x0 + cell, z0 + cell, INTO[3]);
    }

    // The murk's top at world x, z: the block map's cut where it reaches, the coarse cells' past it, else
    // the open surface. Read by place, not by grid, so no wall stands where one map hands over to the other.
    private static double cutTop(double x, double z, double surface) {
        if (MurkColumns.live()) {
            int fx = (int) Math.floor(x) - MurkColumns.originX();
            int fz = (int) Math.floor(z) - MurkColumns.originZ();
            if (fx >= 0 && fz >= 0 && fx < MurkColumns.size() && fz < MurkColumns.size()) {
                int d = MurkColumns.depthAt(fx, fz);
                return d > 0 ? MurkColumns.top() - d : surface;
            }
        }
        if (FarColumns.any()) {
            int c = FarColumns.cell();
            int d = FarColumns.depthAt(Math.floorDiv((int) Math.floor(x) - FarColumns.originX(), c),
                    Math.floorDiv((int) Math.floor(z) - FarColumns.originZ(), c));
            return d > 0 ? FarColumns.top() - d : surface;
        }
        return surface;
    }

    // The wall down from the neighbour's top to this cell's floor, where the neighbour stands higher.
    private static void side(double neighbourTop, double floor, double x0, double z0, double x1, double z1, float into) {
        if (neighbourTop <= floor + 0.01) {
            return;
        }
        add(x0, z0, x1, z1, neighbourTop, floor, into);
    }

    private static void add(double x0, double z0, double x1, double z1, double top, double bottom, float kind) {
        boolean floor = kind == FLOOR;
        int n = floor ? count : wallCount;
        if (count + wallCount >= MAX_PIECES) {
            return;
        }
        float[] into = floor ? pieces : walls;
        if ((n + 1) * FLOATS > into.length) {
            into = java.util.Arrays.copyOf(into, into.length * 2);
        }
        int at = n * FLOATS;
        into[at] = (float) x0;
        into[at + 1] = (float) z0;
        into[at + 2] = (float) x1;
        into[at + 3] = (float) z1;
        into[at + 4] = (float) top;
        into[at + 5] = (float) bottom;
        into[at + 6] = kind;
        if (floor) {
            pieces = into;
            count++;
        } else {
            walls = into;
            wallCount++;
        }
    }

    /**
     * The mist standing off each far wall on its clear side, as a well's sheets do (VaporWellSheets), but
     * straight along the wall with no corners trimmed: far off a corner is a pixel or two.
     */
    public static void sheets(BufferBuilder bb, Vec3 cam, int sheets, double spacing, float va, float nearCut) {
        assert bb != null && cam != null : "far wall sheets without a buffer";
        assert sheets >= 0 && spacing > 0.0 : "sheets " + sheets + " spacing " + spacing;
        float nearSqr = nearCut * nearCut;
        for (int i = 0; i < wallCount; i++) {
            int at = i * FLOATS;
            float mx = (float) ((walls[at] + walls[at + 2]) * 0.5 - cam.x);
            float mz = (float) ((walls[at + 1] + walls[at + 3]) * 0.5 - cam.z);
            if (mx * mx + mz * mz < nearSqr) {
                continue;
            }
            for (int k = 0; k < sheets; k++) {
                double lift = 0.3 + (k + 1) * spacing;
                float a = va * 0.3F * (float) Math.pow(0.55, k);
                a = 1.0F - (1.0F - a) * (1.0F - a); // drawn once, where the near mist lies twice (FogVapor.openSheets)
                sheet(bb, at, cam, lift, (k + 1.0F) / (sheets + 1.0F), a);
            }
        }
    }

    // One sheet `lift` off a wall toward its clear side, from that far over its floor to that far under its top.
    private static void sheet(BufferBuilder bb, int at, Vec3 cam, double lift, float threshold, float a) {
        double v1 = walls[at + 4] - lift;
        double v0 = walls[at + 5] + lift;
        if (v1 - v0 < 0.1) {
            return;
        }
        int into = (int) walls[at + 6];
        double dx = into == 3 ? lift : into == 4 ? -lift : 0.0;
        double dz = into == 1 ? lift : into == 2 ? -lift : 0.0;
        float x0 = (float) (walls[at] + dx - cam.x), z0 = (float) (walls[at + 1] + dz - cam.z);
        float x1 = (float) (walls[at + 2] + dx - cam.x), z1 = (float) (walls[at + 3] + dz - cam.z);
        float top = (float) (v1 - cam.y), bottom = (float) (v0 - cam.y);
        float span = (float) (v1 - v0);
        // UV: blocks down from its top and how far down it, as a well's standing sheet (fog_vapor.fsh, 0.65).
        bb.addVertex(x0, top, z0).setUv(0.0F, 0.0F).setColor(threshold, 0.65F, 0.0F, a);
        bb.addVertex(x0, bottom, z0).setUv(span, 1.0F).setColor(threshold, 0.65F, 0.0F, a);
        bb.addVertex(x1, bottom, z1).setUv(span, 1.0F).setColor(threshold, 0.65F, 0.0F, a);
        bb.addVertex(x1, top, z1).setUv(0.0F, 0.0F).setColor(threshold, 0.65F, 0.0F, a);
    }
}
