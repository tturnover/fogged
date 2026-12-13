package com.fogged.render;

import com.fogged.Config;
import com.fogged.compat.IrisCompatibility;
import com.fogged.murk.MurkField;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * The murk's top per column as every shader reads it (fogged_columns.glsl): how far a zone or a room's air
 * cuts it down, red and green the depth, blue marking open columns within 3 of a cut one so foam edges are
 * looked for only there. Client only; rebuilt when the cuts change, the surface moves a block or the camera
 * strays.
 */
public final class MurkColumns {

    private MurkColumns() {}

    private static final int MAX_SIZE = 2048;
    private static final int MIN_SIZE = 256;
    private static final int REACH = 3; // FOGGED_HOLE_REACH in fogged_columns.glsl

    private static DynamicTexture texture;
    private static int size;
    private static int originX;
    private static int originZ;
    /** World Y of the top of the murk's top layer, the height the depths are taken down from. */
    private static int top;
    private static boolean any;
    private static long builtKey = Long.MIN_VALUE;
    // The box every cut column lies in, world blocks; its bottom the deepest floor.
    private static int boxMinX, boxMinY, boxMinZ, boxMaxX, boxMaxZ;

    /** Bring the texture up to date for a camera at {@code cam}, after ClearWells' update. Render thread. */
    static void update(ClientLevel level, Vec3 cam) {
        if (level == null) {
            return;
        }
        boolean on = Config.dimensionEnabled(level);
        int band = MurkField.openTopBlock(level);
        int view = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 + 64;
        int wantSize = Math.max(MIN_SIZE, Math.min(MAX_SIZE, Mth.smallestEncompassingPowerOfTwo(view * 8 / 3)));
        int cx = Mth.floor(cam.x);
        int cz = Mth.floor(cam.z);
        boolean centred = Math.abs(cx - (originX + size / 2)) < size / 8 && Math.abs(cz - (originZ + size / 2)) < size / 8;
        long key = ((((long) ClearWells.version() * 31 + RoomAir.version()) * 31 + band) * 31 + wantSize) * 31
                + (on ? 1 : 0) + System.identityHashCode(level) * 17L;
        if (texture != null && key == builtKey && size == wantSize && (centred || !any)) {
            return;
        }
        builtKey = key;
        if (texture == null || size != wantSize) {
            if (texture != null) {
                texture.close();
            }
            size = wantSize;
            texture = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, size, size, false));
            texture.setFilter(false, false);
            RenderSystem.bindTexture(texture.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        originX = cx - size / 2;
        originZ = cz - size / 2;
        top = band + 1;
        NativeImage img = texture.getPixels();
        img.fillRect(0, 0, size, size, 0);
        any = false;
        boxMinX = boxMinY = boxMinZ = Integer.MAX_VALUE;
        boxMaxX = boxMaxZ = Integer.MIN_VALUE;
        if (on) {
            ClearWells.forEachFloor((x, z, floor) -> cut(img, x, z, top - floor));
            LongOpenHashSet cells = RoomAir.cells();
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = cells.iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                if (BlockPos.getY(c) != band) {
                    continue;
                }
                int depth = 1;
                while (depth < 0xFFFF && cells.contains(BlockPos.offset(c, 0, -depth, 0))) {
                    depth++;
                }
                cut(img, BlockPos.getX(c), BlockPos.getZ(c), depth);
            }
        }
        if (any) {
            ring(img);
        }
        texture.upload();
        version++;
    }

    private static int version;

    /** Goes up on every rebuild. */
    static int version() {
        return version;
    }

    /** Whether any column is cut; the map's corner, edge and top; a column's cut by texel (0 none). */
    static boolean live() {
        return any && texture != null;
    }

    static int originX() { return originX; }
    static int originZ() { return originZ; }
    static int size() { return size; }
    static int top() { return top; }
    static int boxMinX() { return boxMinX; }
    static int boxMinZ() { return boxMinZ; }
    static int boxMaxX() { return boxMaxX; }
    static int boxMaxZ() { return boxMaxZ; }

    static int depthAt(int tx, int tz) {
        if (!live() || tx < 0 || tz < 0 || tx >= size || tz >= size) {
            return 0;
        }
        NativeImage img = texture.getPixels();
        return img == null ? 0 : img.getPixelRGBA(tx, tz) & 0xFFFF;
    }

    /** The coarse cuts past this map, around it (FarColumns). Render thread, after {@link #update}. */
    static void updateFar(ClientLevel level, Vec3 cam) {
        FarColumns.update(level, cam, texture == null ? 0 : size);
    }

    // Cut the column x, z down depth blocks from the top, keeping the deeper of two cuts.
    private static void cut(NativeImage img, int x, int z, int depth) {
        assert img != null : "cut without an image";
        int tx = x - originX, tz = z - originZ;
        if (depth <= 0 || tx < 0 || tz < 0 || tx >= size || tz >= size) {
            return;
        }
        depth = Math.min(depth, 0xFFFF);
        if (depth > (img.getPixelRGBA(tx, tz) & 0xFFFF)) {
            img.setPixelRGBA(tx, tz, 0xFF000000 | depth);
        }
        any = true;
        boxMinX = Math.min(boxMinX, x);
        boxMinZ = Math.min(boxMinZ, z);
        boxMaxX = Math.max(boxMaxX, x);
        boxMaxZ = Math.max(boxMaxZ, z);
        boxMinY = Math.min(boxMinY, top - depth);
    }

    // Blue on the uncut columns within REACH of a cut one, from the cut columns on an edge only.
    private static void ring(NativeImage img) {
        assert img != null : "ring without an image";
        for (int z = 0; z < size; z++) {
            for (int x = 0; x < size; x++) {
                if (!isCut(img, x, z) || isCut(img, x + 1, z) && isCut(img, x - 1, z) && isCut(img, x, z + 1) && isCut(img, x, z - 1)) {
                    continue;
                }
                for (int dz = -REACH; dz <= REACH; dz++) {
                    for (int dx = -REACH; dx <= REACH; dx++) {
                        int nx = x + dx, nz = z + dz;
                        if (nx >= 0 && nz >= 0 && nx < size && nz < size && !isCut(img, nx, nz)) {
                            img.setPixelRGBA(nx, nz, img.getPixelRGBA(nx, nz) | 0xFFFF0000);
                        }
                    }
                }
            }
        }
    }

    private static boolean isCut(NativeImage img, int x, int z) {
        return x >= 0 && z >= 0 && x < size && z < size && (img.getPixelRGBA(x, z) & 0xFFFF) != 0;
    }

    /**
     * Bind the columns for a shader whose frame is the world less {@code offX}, {@code offY}, {@code offZ}:
     * Sampler10, ColumnInfo (the texture's corner, its edge -- 0 when nothing is cut -- and the murk top
     * layer's top) and, for the murk pass, ColumnBoxMin / ColumnBoxMax, the box every cut column lies in.
     */
    public static void bind(ShaderInstance shader, double offX, double offY, double offZ) {
        assert shader != null : "bind without a shader";
        assert texture == null || texture.getPixels() != null : "texture lost its image";
        boolean live = any && texture != null;
        RenderSystem.setShaderTexture(10, live ? texture.getId() : 0);
        shader.safeGetUniform("ColumnInfo").set((float) (originX - offX), (float) (originZ - offZ),
                live ? (float) size : 0.0F, (float) (top - offY));
        FarColumns.bind(shader, offX, offZ);
        if (live || FarColumns.any()) {
            bindBox(shader, live, offX, offY, offZ);
        } else {
            shader.safeGetUniform("ColumnBoxMin").set(1.0F, 1.0F, 1.0F);
            shader.safeGetUniform("ColumnBoxMax").set(0.0F, 0.0F, 0.0F);
        }
    }

    // The box every cut column lies in, the fine map's and the far cells' together.
    private static void bindBox(ShaderInstance shader, boolean live, double offX, double offY, double offZ) {
        boolean far = FarColumns.any();
        int minX = Math.min(live ? boxMinX : Integer.MAX_VALUE, far ? FarColumns.boxMinX() : Integer.MAX_VALUE);
        int minY = Math.min(live ? boxMinY : Integer.MAX_VALUE, far ? FarColumns.boxMinY() : Integer.MAX_VALUE);
        int minZ = Math.min(live ? boxMinZ : Integer.MAX_VALUE, far ? FarColumns.boxMinZ() : Integer.MAX_VALUE);
        int maxX = Math.max(live ? boxMaxX + 1 : Integer.MIN_VALUE, far ? FarColumns.boxMaxX() : Integer.MIN_VALUE);
        int maxZ = Math.max(live ? boxMaxZ + 1 : Integer.MIN_VALUE, far ? FarColumns.boxMaxZ() : Integer.MIN_VALUE);
        shader.safeGetUniform("ColumnBoxMin").set((float) (minX - offX), (float) (minY - offY), (float) (minZ - offZ));
        shader.safeGetUniform("ColumnBoxMax").set((float) (maxX - offX), 1.0e5F, (float) (maxZ - offZ));
    }

    /** No column cut: for a surface drawn inside a hole itself (a well's floor, a room's air line). */
    public static void unbind(ShaderInstance shader) {
        FarColumns.unbind(shader);
        RenderSystem.setShaderTexture(10, 0);
        shader.safeGetUniform("ColumnInfo").set(0.0F, 0.0F, 0.0F, 0.0F);
    }

    /** As {@link #bind}, for this mod's code spliced into a shader pack's program (fogged_iris.glsl). */
    public static void bindToPack(int program, double offX, double offZ, boolean on) {
        boolean live = on && any && texture != null;
        if (live) {
            IrisCompatibility.sampler(program, "fogged_Columns", texture.getId(), 3);
        }
        IrisCompatibility.uniform3f(program, "fogged_ColumnInfo", (float) (originX - offX), (float) (originZ - offZ),
                live ? (float) size : 0.0F);
    }
}
