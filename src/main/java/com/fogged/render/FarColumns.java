package com.fogged.render;

import com.fogged.Config;
import com.fogged.murk.MurkField;
import com.fogged.zone.MurkZone;
import com.fogged.zone.MurkZones;
import com.fogged.zone.ZoneShape;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * The murk's cuts past {@link MurkColumns}' reach, out to {@link MurkFog#shapeReach}, a cell of several
 * blocks a texel and only from zones: what the surface, the mist and the far walls read out over Distant
 * Horizons' LODs (fogged_columns.glsl, Sampler2 and ColumnFar), and what {@link FarWalls} are built from.
 * Shaders read the fine map wherever it reaches, so these cells only show past it.
 */
public final class FarColumns {

    private static final int SIZE = 1024; // texels a side
    private static final int MIN_CELL = 4;
    private static final int MAX_CELLS_PER_ZONE = SIZE * SIZE;

    private static DynamicTexture texture;
    private static int cell = MIN_CELL;
    private static int originX;
    private static int originZ;
    private static int top;
    private static boolean any;
    private static long builtKey = Long.MIN_VALUE;
    private static int version;
    private static int boxMinX, boxMinY, boxMinZ, boxMaxX, boxMaxZ;

    private FarColumns() {
    }

    /** Bring the cells up to date for a camera at {@code cam}, after MurkColumns' update. Render thread. */
    static void update(ClientLevel level, Vec3 cam, int fineSize) {
        assert cam != null && fineSize >= 0 : "far columns without a camera or fine map";
        float reach = MurkFog.shapeReach(Minecraft.getInstance());
        if (level == null || !Config.dimensionEnabled(level) || reach <= fineSize / 2.0F) {
            any = false;
            builtKey = Long.MIN_VALUE;
            return;
        }
        int want = Math.max(MIN_CELL, Mth.smallestEncompassingPowerOfTwo(Mth.ceil(reach * 2.0F / SIZE)));
        int band = MurkField.openTopBlock(level);
        int cx = Mth.floor(cam.x);
        int cz = Mth.floor(cam.z);
        int span = SIZE * want;
        boolean centred = Math.abs(cx - (originX + span / 2)) < span / 8 && Math.abs(cz - (originZ + span / 2)) < span / 8;
        long key = (((long) MurkZones.version(level) * 31 + band) * 31 + want) * 31 + System.identityHashCode(level) * 17L;
        if (texture != null && key == builtKey && want == cell && centred) {
            return;
        }
        builtKey = key;
        cell = want;
        originX = Math.floorDiv(cx, want) * want - span / 2;
        originZ = Math.floorDiv(cz, want) * want - span / 2;
        top = band + 1;
        rebuild(level);
        version++;
    }

    private static void rebuild(ClientLevel level) {
        assert level != null : "rebuild without a level";
        if (texture == null) {
            texture = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, SIZE, SIZE, false));
            texture.setFilter(false, false);
            RenderSystem.bindTexture(texture.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        NativeImage img = texture.getPixels();
        if (img == null) {
            any = false;
            return;
        }
        img.fillRect(0, 0, SIZE, SIZE, 0);
        any = false;
        boxMinX = boxMinY = boxMinZ = Integer.MAX_VALUE;
        boxMaxX = boxMaxZ = Integer.MIN_VALUE;
        double surface = MurkField.openSurface(level);
        int span = SIZE * cell;
        for (MurkZone zone : MurkZones.near(level, originX, originZ, originX + span - 1, originZ + span - 1)) {
            int floor = zone.clear() ? level.getMinBuildHeight() : Math.max(zone.floor(), level.getMinBuildHeight());
            if (floor < surface) {
                cutZone(img, zone.shape(), top - floor);
            }
        }
        texture.upload();
    }

    // Every cell whose middle the shape holds, cut depth blocks down, keeping the deeper of two cuts.
    private static void cutZone(NativeImage img, ZoneShape shape, int depth) {
        assert img != null && shape != null : "cut without an image or shape";
        int x0 = Math.max(0, Math.floorDiv(shape.minX() - originX, cell));
        int x1 = Math.min(SIZE - 1, Math.floorDiv(shape.maxX() - originX, cell));
        int z0 = Math.max(0, Math.floorDiv(shape.minZ() - originZ, cell));
        int z1 = Math.min(SIZE - 1, Math.floorDiv(shape.maxZ() - originZ, cell));
        if (x1 < x0 || z1 < z0 || (long) (x1 - x0 + 1) * (z1 - z0 + 1) > MAX_CELLS_PER_ZONE) {
            return;
        }
        int d = Math.min(depth, 0xFFFF);
        for (int tz = z0; tz <= z1; tz++) {
            int wz = originZ + tz * cell + cell / 2;
            for (int tx = x0; tx <= x1; tx++) {
                int wx = originX + tx * cell + cell / 2;
                if (!shape.contains(wx, wz) || d <= (img.getPixelRGBA(tx, tz) & 0xFFFF)) {
                    continue;
                }
                img.setPixelRGBA(tx, tz, 0xFF000000 | d);
                mark(tx, tz, d);
            }
        }
    }

    private static void mark(int tx, int tz, int depth) {
        any = true;
        boxMinX = Math.min(boxMinX, originX + tx * cell);
        boxMinZ = Math.min(boxMinZ, originZ + tz * cell);
        boxMaxX = Math.max(boxMaxX, originX + (tx + 1) * cell);
        boxMaxZ = Math.max(boxMaxZ, originZ + (tz + 1) * cell);
        boxMinY = Math.min(boxMinY, top - depth);
    }

    /** Goes up on every rebuild. */
    static int version() {
        return version;
    }

    /** Whether any cell is cut. */
    static boolean any() {
        return any && texture != null;
    }

    static int boxMinX() { return boxMinX; }
    static int boxMinY() { return boxMinY; }
    static int boxMinZ() { return boxMinZ; }
    static int boxMaxX() { return boxMaxX; }
    static int boxMaxZ() { return boxMaxZ; }

    /** Cell size in blocks, and the cut depth at cell tx, tz (0 none): what the far walls are built from. */
    static int cell() {
        return cell;
    }

    static int size() {
        return SIZE;
    }

    static int originX() {
        return originX;
    }

    static int originZ() {
        return originZ;
    }

    static int top() {
        return top;
    }

    static int depthAt(int tx, int tz) {
        if (!any() || tx < 0 || tz < 0 || tx >= SIZE || tz >= SIZE) {
            return 0;
        }
        NativeImage img = texture.getPixels();
        return img == null ? 0 : img.getPixelRGBA(tx, tz) & 0xFFFF;
    }

    /** Sampler2 and ColumnFar (corner, edge in cells, 0 for none cut, and cell size) for a shader offset by offX..offZ. */
    static void bind(ShaderInstance shader, double offX, double offZ) {
        assert shader != null : "bind without a shader";
        boolean live = any();
        RenderSystem.setShaderTexture(2, live ? texture.getId() : 0);
        shader.safeGetUniform("ColumnFar").set((float) (originX - offX), (float) (originZ - offZ),
                live ? (float) SIZE : 0.0F, (float) cell);
    }

    static void unbind(ShaderInstance shader) {
        RenderSystem.setShaderTexture(2, 0);
        shader.safeGetUniform("ColumnFar").set(0.0F, 0.0F, 0.0F, 1.0F);
    }
}
