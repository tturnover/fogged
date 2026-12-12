package com.fogged.render;

import java.util.List;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Clear air the exact paths leave out (spheres past MurkAirMask's limit, rooms outside its block box), as
 * a bit per cell in three nested camera boxes of 2, 4 and 8 block cells, so any number reach any distance.
 * Rebuilt only when its inputs change or the camera wanders, at most every {@link #MIN_TICKS} ticks.
 */
public final class FarAir {

    private FarAir() {}

    /** Cells across each box. Must match the shader. */
    static final int N = 128;
    /** Cells up each box: two texels of 32. Must match the shader. */
    static final int H = 64;
    static final int LEVELS = 3;
    private static final int MIN_TICKS = 10;

    private static DynamicTexture texture;
    private static final int[][] ORIGIN = new int[LEVELS][3];
    private static boolean any;
    private static long builtSig = Long.MIN_VALUE;
    private static long builtTick = Long.MIN_VALUE;
    private static double boxMinX, boxMinY, boxMinZ, boxMaxX, boxMaxY, boxMaxZ;

    static int cell(int level) {
        return 2 << level;
    }

    private static final int[][] WANT = new int[LEVELS][3]; // render thread scratch for update
    private static final Long2IntOpenHashMap COUNT = new Long2IntOpenHashMap(); // and for markRooms

    /**
     * Bring it up to date for a camera at {@code cam}: {@code spheres} from index {@code from} the ones the
     * exact path leaves out (world centre and radius first in each), {@code rooms} every block of rooms' air the client knows,
     * of which those inside the fine box ({@code fine}: its corner x, y, z and its edge and height, in
     * world blocks) are left out, that box having them already.
     */
    static void update(ClientLevel level, Vec3 cam, List<double[]> spheres, int from, LongOpenHashSet rooms, int[] fine) {
        long tick = level.getGameTime();
        int[][] want = WANT;
        boolean moved = recentre(cam, want);
        long sig = signature(spheres, from, rooms, fine);
        if (!moved && sig == builtSig) {
            return;
        }
        if (!moved && tick - builtTick < MIN_TICKS && tick >= builtTick) {
            return; // a sphere breathing: caught up with a little later
        }
        builtSig = sig;
        builtTick = tick;
        if (moved) {
            for (int k = 0; k < LEVELS; k++) {
                System.arraycopy(want[k], 0, ORIGIN[k], 0, 3);
            }
        }
        if (texture == null) {
            texture = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, LEVELS * N * 2, N, false));
            texture.setFilter(false, false);
            RenderSystem.bindTexture(texture.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        NativeImage img = texture.getPixels();
        img.fillRect(0, 0, LEVELS * N * 2, N, 0);
        boolean found = false;
        boxMinX = boxMinY = boxMinZ = Double.MAX_VALUE;
        boxMaxX = boxMaxY = boxMaxZ = -Double.MAX_VALUE;
        for (int k = 0; k < LEVELS; k++) {
            found |= markRooms(img, k, rooms, fine);
            found |= markSpheres(img, k, spheres, from);
        }
        any = found;
        texture.upload();
    }

    // Each box centred on the camera to its own cell, into want; true when one is an eighth of it off.
    private static boolean recentre(Vec3 cam, int[][] want) {
        assert cam != null && want != null : "recentre without a camera";
        assert want.length >= LEVELS : "a centre per level";
        boolean moved = false;
        for (int k = 0; k < LEVELS; k++) {
            int c = cell(k);
            int[] o = ORIGIN[k];
            for (int a = 0; a < 3; a++) {
                double at = a == 0 ? cam.x : a == 1 ? cam.y : cam.z;
                int size = (a == 1 ? H : N) * c;
                want[k][a] = Math.floorDiv(Mth.floor(at), c) * c - size / 2;
                if (texture == null || Math.abs(at - (o[a] + size / 2.0)) >= size / 8.0) {
                    moved = true;
                }
            }
        }
        return moved;
    }

    // A hash of what the boxes are built from, so an unchanged frame skips the rebuild.
    private static long signature(List<double[]> spheres, int from, LongOpenHashSet rooms, int[] fine) {
        assert spheres != null && rooms != null && fine != null : "signature of nothing";
        assert from >= 0 && from <= spheres.size() : "sphere start " + from;
        long sig = rooms.size() * 31L + RoomAir.version();
        for (int v : fine) {
            sig = sig * 31 + v;
        }
        for (int i = from; i < spheres.size(); i++) {
            double[] s = spheres.get(i);
            sig = sig * 31 + Math.round(s[0] * 2);
            sig = sig * 31 + Math.round(s[1] * 2);
            sig = sig * 31 + Math.round(s[2] * 2);
            sig = sig * 31 + Math.round(s[3] * 2);
        }
        return sig;
    }

    // Box k's cells that are rooms' air, a cell being air when most of its blocks are; the fine box's are left out.
    private static boolean markRooms(NativeImage img, int k, LongOpenHashSet rooms, int[] fine) {
        int c = cell(k);
        int[] o = ORIGIN[k];
        Long2IntOpenHashMap count = COUNT;
        count.clear();
        for (it.unimi.dsi.fastutil.longs.LongIterator bIt = rooms.iterator(); bIt.hasNext();) {
            long b = bIt.nextLong();
            int x = BlockPos.getX(b), y = BlockPos.getY(b), z = BlockPos.getZ(b);
            if (x >= fine[0] && y >= fine[1] && z >= fine[2] && x < fine[0] + fine[3] && y < fine[1] + fine[4]
                    && z < fine[2] + fine[3]) {
                continue;
            }
            int ix = Math.floorDiv(x - o[0], c), iy = Math.floorDiv(y - o[1], c), iz = Math.floorDiv(z - o[2], c);
            if (ix < 0 || iy < 0 || iz < 0 || ix >= N || iy >= H || iz >= N) {
                continue;
            }
            count.addTo(BlockPos.asLong(ix, iy, iz), 1);
        }
        boolean found = false;
        int half = c * c * c / 2;
        for (Long2IntOpenHashMap.Entry e : count.long2IntEntrySet()) {
            if (e.getIntValue() >= half) {
                long key = e.getLongKey();
                found |= mark(img, k, BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key));
            }
        }
        return found;
    }

    // Box k's cells whose middle is inside a sphere.
    private static boolean markSpheres(NativeImage img, int k, List<double[]> spheres, int from) {
        assert img != null && spheres != null : "mark without an image";
        assert k >= 0 && k < LEVELS : "level " + k;
        int c = cell(k);
        int[] o = ORIGIN[k];
        boolean found = false;
        for (int i = from; i < spheres.size(); i++) {
            double[] s = spheres.get(i);
            double r = s[3];
            int x0 = Math.max(0, Mth.floor((s[0] - r - o[0]) / c)), x1 = Math.min(N - 1, Mth.floor((s[0] + r - o[0]) / c));
            int y0 = Math.max(0, Mth.floor((s[1] - r - o[1]) / c)), y1 = Math.min(H - 1, Mth.floor((s[1] + r - o[1]) / c));
            int z0 = Math.max(0, Mth.floor((s[2] - r - o[2]) / c)), z1 = Math.min(N - 1, Mth.floor((s[2] + r - o[2]) / c));
            for (int ix = x0; ix <= x1; ix++) {
                for (int iy = y0; iy <= y1; iy++) {
                    for (int iz = z0; iz <= z1; iz++) {
                        double dx = o[0] + (ix + 0.5) * c - s[0];
                        double dy = o[1] + (iy + 0.5) * c - s[1];
                        double dz = o[2] + (iz + 0.5) * c - s[2];
                        if (dx * dx + dy * dy + dz * dz <= r * r) {
                            found |= mark(img, k, ix, iy, iz);
                        }
                    }
                }
            }
        }
        return found;
    }

    private static boolean mark(NativeImage img, int k, int ix, int iy, int iz) {
        assert img != null : "mark without an image";
        assert k >= 0 && k < LEVELS : "level " + k;
        MurkAirMask.setBit(img, (k * N + ix) * 2 + (iy >> 5), iz, iy & 31);
        int c = cell(k);
        int[] o = ORIGIN[k];
        boxMinX = Math.min(boxMinX, o[0] + ix * c);
        boxMinY = Math.min(boxMinY, o[1] + iy * c);
        boxMinZ = Math.min(boxMinZ, o[2] + iz * c);
        boxMaxX = Math.max(boxMaxX, o[0] + (ix + 1) * c);
        boxMaxY = Math.max(boxMaxY, o[1] + (iy + 1) * c);
        boxMaxZ = Math.max(boxMaxZ, o[2] + (iz + 1) * c);
        return true;
    }

    /**
     * Bind it to Sampler11 and set FarAir (each box's corner, camera-relative, and 1 when there is any
     * air at all, in fours) and FarBoxMin / FarBoxMax (the box all its air lies in, camera-relative).
     */
    static void apply(ShaderInstance shader, Vec3 cam) {
        assert shader != null && cam != null : "apply without a shader";
        assert texture == null || texture.getPixels() != null : "texture lost its image";
        boolean on = any && texture != null;
        RenderSystem.setShaderTexture(11, on ? texture.getId() : 0);
        float[] buf = new float[LEVELS * 4];
        for (int k = 0; k < LEVELS; k++) {
            buf[k * 4] = (float) (ORIGIN[k][0] - cam.x);
            buf[k * 4 + 1] = (float) (ORIGIN[k][1] - cam.y);
            buf[k * 4 + 2] = (float) (ORIGIN[k][2] - cam.z);
            buf[k * 4 + 3] = on ? 1.0F : 0.0F;
        }
        shader.safeGetUniform("FarAir").set(buf);
        if (on) {
            shader.safeGetUniform("FarBoxMin").set((float) (boxMinX - cam.x), (float) (boxMinY - cam.y), (float) (boxMinZ - cam.z));
            shader.safeGetUniform("FarBoxMax").set((float) (boxMaxX - cam.x), (float) (boxMaxY - cam.y), (float) (boxMaxZ - cam.z));
        } else {
            shader.safeGetUniform("FarBoxMin").set(1.0F, 1.0F, 1.0F);
            shader.safeGetUniform("FarBoxMax").set(0.0F, 0.0F, 0.0F);
        }
    }
}
