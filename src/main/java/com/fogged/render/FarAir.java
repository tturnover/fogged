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
 * The clear air the volumetric murk is marched around that the exact paths leave out, at a coarser
 * level of detail: the breathing spheres past the nearest {@link MurkAirMask#MAX_SPHERES}, and the
 * sealed rooms' air outside {@link MurkAirMask}'s block-by-block box. So there is no limit on how many
 * there are, nor on how far out: the nearer, the finer.
 *
 * <p>Three nested boxes about the camera, each {@link #N} x {@link #H} x {@link #N} cells, the cells 2,
 * 4 and 8 blocks on a side: out to 128, 256 and 512 blocks from it. A cell is air when the most of it
 * is (rooms) or its middle is (spheres), a bit per cell, packed as MurkAirMask packs its blocks: two
 * texels of 32 cells a column, the levels side by side. The shader asks the finest box the point is
 * in (fogged_air.glsl, fogged_farAir).
 *
 * <p>Rebuilt only when what goes into it changes or the camera wanders off a box's middle, and no more
 * often than every {@link #MIN_TICKS} ticks. Client only.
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

    /**
     * Bring it up to date for a camera at {@code cam}: {@code spheres} the ones the exact path leaves
     * out (world centre and radius, in fours), {@code rooms} every block of rooms' air the client knows,
     * of which those inside the fine box ({@code fine}: its corner x, y, z and its edge and height, in
     * world blocks) are left out, that box having them already.
     */
    static void update(ClientLevel level, Vec3 cam, List<double[]> spheres, LongOpenHashSet rooms, int[] fine) {
        long tick = level.getGameTime();
        // Each box centred on the camera to its own cell, kept until the camera is an eighth of it off.
        boolean moved = false;
        int[][] want = new int[LEVELS][3];
        for (int k = 0; k < LEVELS; k++) {
            int c = cell(k);
            int[] o = ORIGIN[k];
            double[] at = { cam.x, cam.y, cam.z };
            int[] size = { N * c, H * c, N * c };
            for (int a = 0; a < 3; a++) {
                int centred = Math.floorDiv(Mth.floor(at[a]), c) * c - size[a] / 2;
                want[k][a] = centred;
                if (texture == null || Math.abs(at[a] - (o[a] + size[a] / 2.0)) >= size[a] / 8.0) {
                    moved = true;
                }
            }
        }
        long sig = rooms.size() * 31L + RoomAir.version();
        for (int v : fine) {
            sig = sig * 31 + v;
        }
        for (double[] s : spheres) {
            sig = sig * 31 + Math.round(s[0] * 2);
            sig = sig * 31 + Math.round(s[1] * 2);
            sig = sig * 31 + Math.round(s[2] * 2);
            sig = sig * 31 + Math.round(s[3] * 2);
        }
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
            int c = cell(k);
            int[] o = ORIGIN[k];
            // Rooms: a cell is air when the most of its blocks are.
            Long2IntOpenHashMap count = new Long2IntOpenHashMap();
            for (long b : rooms) {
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
            int half = c * c * c / 2;
            for (Long2IntOpenHashMap.Entry e : count.long2IntEntrySet()) {
                if (e.getIntValue() >= half) {
                    long key = e.getLongKey();
                    found |= mark(img, k, BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key));
                }
            }
            // Spheres: a cell is air when its middle is in one.
            for (double[] s : spheres) {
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
        }
        any = found;
        texture.upload();
    }

    private static boolean mark(NativeImage img, int k, int ix, int iy, int iz) {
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
