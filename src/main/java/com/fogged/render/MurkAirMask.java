package com.fogged.render;

import com.fogged.Config;
import com.fogged.air.AirtightSync;
import com.fogged.air.BreatheSpheres;

import java.util.Arrays;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * The clear air the volumetric murk is marched around (murk_composite.fsh): room air as a bit per block in a
 * SIZE x HEIGHT x SIZE texture about the camera, rebuilt when rooms change or the camera strays, and the
 * breathing spheres as a uniform array each frame. Client only; wells are ClearWells' and ship rooms
 * ShipRooms'.
 */
public final class MurkAirMask {

    private MurkAirMask() {}

    /** Edge of the box of rooms, in blocks across. */
    static final int SIZE = 128;
    /** Its height in blocks: two texels of 32 a column. Must match the shader. */
    static final int HEIGHT = 64;
    /** Most spheres passed on exactly; the rest go to FarAir. Must match the shader's array. */
    static final int MAX_SPHERES = 16;

    private static DynamicTexture texture;
    private static int originX;
    private static int originY;
    private static int originZ;
    private static boolean any;
    // The box the air in it lies in, in world blocks (min inclusive, max exclusive).
    private static int minX, minY, minZ, maxX, maxY, maxZ;
    private static int builtVersion = -1;
    private static ClientLevel builtLevel;

    private static final float[] SPHERES = new float[MAX_SPHERES * 4];
    private static int sphereCount;

    /** Bring the rooms and spheres up to date for a camera at {@code cam}. Render thread. */
    static void update(ClientLevel level, Vec3 cam) {
        assert cam != null : "update without a camera";
        sphereCount = 0;
        pocketCount = 0;
        if (level == null) {
            return;
        }
        updateRooms(level, cam);
        updatePockets(cam);
        // The spheres near enough to matter, nearest first: the nearest MAX_SPHERES exactly, as spheres
        // (fogged_airSphere), and the rest -- however many -- at FarAir's coarser detail.
        double reach = Math.max(Config.synced(Config.FOG_DISTANCE) + 16.0,
                net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0);
        SPHERE_SINK.begin(cam, reach);
        BreatheSpheres.forEachClient(level, SPHERE_SINK);
        java.util.List<double[]> found = SPHERE_SINK.found;
        sortBy(found, 4);
        Arrays.fill(SPHERES, 0.0F);
        sphereCount = Math.min(MAX_SPHERES, found.size());
        for (int i = 0; i < sphereCount; i++) {
            double[] f = found.get(i);
            SPHERES[i * 4] = (float) (f[0] - cam.x);
            SPHERES[i * 4 + 1] = (float) (f[1] - cam.y);
            SPHERES[i * 4 + 2] = (float) (f[2] - cam.z);
            SPHERES[i * 4 + 3] = (float) f[3];
        }
        boolean on = Config.dimensionEnabled(level);
        FINE[0] = originX;
        FINE[1] = originY;
        FINE[2] = originZ;
        FINE[3] = SIZE;
        FINE[4] = HEIGHT;
        FarAir.update(level, cam, found, sphereCount, on ? RoomAir.cells() : NO_CELLS, FINE);
    }

    private static void updateRooms(ClientLevel level, Vec3 cam) {
        boolean on = Config.dimensionEnabled(level);
        LongOpenHashSet cells = on ? RoomAir.cells() : NO_CELLS;
        int version = RoomAir.version();
        int cx = Mth.floor(cam.x);
        int cy = Mth.floor(cam.y);
        int cz = Mth.floor(cam.z);
        boolean centred = Math.abs(cx - (originX + SIZE / 2)) < SIZE / 4 && Math.abs(cz - (originZ + SIZE / 2)) < SIZE / 4
                && Math.abs(cy - (originY + HEIGHT / 2)) < HEIGHT / 4;
        boolean stale = texture == null || version != builtVersion || level != builtLevel || !centred;
        if (!stale) {
            return;
        }
        builtVersion = version;
        builtLevel = level;
        if (texture == null) {
            texture = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, SIZE * 2, SIZE, false));
            texture.setFilter(false, false);
            RenderSystem.bindTexture(texture.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        originX = cx - SIZE / 2;
        originY = cy - HEIGHT / 2;
        originZ = cz - SIZE / 2;
        NativeImage img = texture.getPixels();
        img.fillRect(0, 0, SIZE * 2, SIZE, 0);
        boolean found = false;
        minX = minY = minZ = Integer.MAX_VALUE;
        maxX = maxY = maxZ = Integer.MIN_VALUE;
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            int x = BlockPos.getX(c) - originX;
            int y = BlockPos.getY(c) - originY;
            int z = BlockPos.getZ(c) - originZ;
            if (x < 0 || y < 0 || z < 0 || x >= SIZE || y >= HEIGHT || z >= SIZE) {
                continue;
            }
            setBit(img, x * 2 + (y >> 5), z, y & 31);
            found = true;
            minX = Math.min(minX, x + originX);
            minY = Math.min(minY, y + originY);
            minZ = Math.min(minZ, z + originZ);
            maxX = Math.max(maxX, x + originX + 1);
            maxY = Math.max(maxY, y + originY + 1);
            maxZ = Math.max(maxZ, z + originZ + 1);
        }
        any = found;
        texture.upload();
    }

    private static final int MAX_POCKETS = 16;
    private static final float[] POCKETS = new float[MAX_POCKETS * 5];
    private static int pocketCount;
    // Per pocket, by version: its line and the footprint of the layer the line runs through (world).
    private static int footprintsVersion = -1;
    private static java.util.List<double[]> footprints = java.util.List.of();

    // The pockets whose line runs through a layer the mask marks as air, nearest first, for the shader
    // to put the murk back under their lines (fogged_underPocketLine).
    private static void updatePockets(Vec3 cam) {
        assert cam != null : "pockets without a camera";
        int version = RoomAir.version();
        if (version != footprintsVersion) {
            footprintsVersion = version;
            java.util.List<double[]> out = new java.util.ArrayList<>();
            for (AirtightSync.ClientPocket p : RoomAir.pockets()) {
                int layer = Mth.floor(p.line());
                if (p.line() - layer < 1.0e-4) {
                    continue; // on a block face: the mask is right as it is
                }
                int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
                for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells().iterator(); cIt.hasNext();) {
                    long c = cIt.nextLong();
                    if (BlockPos.getY(c) == layer) {
                        x0 = Math.min(x0, BlockPos.getX(c));
                        z0 = Math.min(z0, BlockPos.getZ(c));
                        x1 = Math.max(x1, BlockPos.getX(c) + 1);
                        z1 = Math.max(z1, BlockPos.getZ(c) + 1);
                    }
                }
                if (x0 < x1) {
                    out.add(new double[] { p.line(), x0, z0, x1, z1, 0.0 }); // [5]: distance, set each frame
                }
            }
            footprints = out;
        }
        java.util.List<double[]> near = NEAR_POCKETS;
        near.clear();
        for (int i = 0; i < footprints.size(); i++) {
            double[] f = footprints.get(i);
            double dx = Mth.clamp(cam.x, f[1], f[3]) - cam.x;
            double dz = Mth.clamp(cam.z, f[2], f[4]) - cam.z;
            double dy = f[0] - cam.y;
            f[5] = dx * dx + dy * dy + dz * dz;
            near.add(f);
        }
        sortBy(near, 5);
        Arrays.fill(POCKETS, 0.0F);
        pocketCount = Math.min(MAX_POCKETS, near.size());
        for (int i = 0; i < pocketCount; i++) {
            double[] f = near.get(i);
            POCKETS[i * 5] = (float) (f[0] - cam.y);
            POCKETS[i * 5 + 1] = (float) (f[1] - cam.x);
            POCKETS[i * 5 + 2] = (float) (f[2] - cam.z);
            POCKETS[i * 5 + 3] = (float) (f[3] - cam.x);
            POCKETS[i * 5 + 4] = (float) (f[4] - cam.z);
        }
    }

    // Insertion sort on entry[key], stable as List.sort is; the lists hold a handful of spheres or pockets.
    private static void sortBy(java.util.List<double[]> list, int key) {
        for (int i = 1; i < list.size(); i++) {
            double[] e = list.get(i);
            int j = i - 1;
            for (; j >= 0 && list.get(j)[key] > e[key]; j--) {
                list.set(j + 1, list.get(j));
            }
            list.set(j + 1, e);
        }
    }

    // Collects the client's spheres within reach as {x, y, z, radius, distance}, reusing its entries.
    private static final class SphereSink implements BreatheSpheres.ClientSphere {
        final java.util.List<double[]> found = new java.util.ArrayList<>();
        private final java.util.List<double[]> pool = new java.util.ArrayList<>();
        private Vec3 cam;
        private double reach;

        void begin(Vec3 cam, double reach) {
            this.cam = cam;
            this.reach = reach;
            found.clear();
        }

        @Override
        public void accept(Vec3 center, double radius) {
            assert center != null && radius >= 0.0 : "sphere " + center + " radius " + radius;
            double d = center.distanceTo(cam) - radius;
            if (d > reach) {
                return;
            }
            if (pool.size() <= found.size()) {
                pool.add(new double[5]); // grows to the most spheres ever in reach, then reused
            }
            double[] f = pool.get(found.size());
            f[0] = center.x;
            f[1] = center.y;
            f[2] = center.z;
            f[3] = radius;
            f[4] = d;
            found.add(f);
        }
    }

    private static final SphereSink SPHERE_SINK = new SphereSink();
    private static final java.util.List<double[]> NEAR_POCKETS = new java.util.ArrayList<>();
    private static final int[] FINE = new int[5];
    private static final LongOpenHashSet NO_CELLS = new LongOpenHashSet(); // never written

    /** Set bit {@code bit} (0..31: 8 to a channel, red first) of the texel at {@code px, py}. */
    static void setBit(NativeImage img, int px, int py, int bit) {
        // NativeImage's int is the texel's bytes in memory order: red lowest.
        img.setPixelRGBA(px, py, img.getPixelRGBA(px, py) | (1 << bit));
    }

    /**
     * Bind the rooms to Sampler3 and set AirInfo (the box's corner, camera-relative, and its edge, 0
     * when it holds no air), SphereCount and Spheres (centre camera-relative, and radius, in fours).
     */
    static void apply(ShaderInstance shader, Vec3 cam) {
        assert shader != null && cam != null : "apply without a shader";
        assert texture == null || texture.getPixels() != null : "texture lost its image";
        boolean on = any && texture != null;
        RenderSystem.setShaderTexture(3, on ? texture.getId() : 0);
        shader.safeGetUniform("AirInfo").set((float) (originX - cam.x), (float) (originY - cam.y), (float) (originZ - cam.z),
                on ? (float) SIZE : 0.0F);
        if (on) {
            shader.safeGetUniform("AirBoxMin").set((float) (minX - cam.x), (float) (minY - cam.y), (float) (minZ - cam.z));
            shader.safeGetUniform("AirBoxMax").set((float) (maxX - cam.x), (float) (maxY - cam.y), (float) (maxZ - cam.z));
        } else {
            shader.safeGetUniform("AirBoxMin").set(1.0F, 1.0F, 1.0F);
            shader.safeGetUniform("AirBoxMax").set(0.0F, 0.0F, 0.0F);
        }
        shader.safeGetUniform("PocketCount").set(on ? pocketCount : 0);
        shader.safeGetUniform("Pockets").set(POCKETS);
        shader.safeGetUniform("SphereCount").set(sphereCount);
        shader.safeGetUniform("Spheres").set(SPHERES);
        FarAir.apply(shader, cam);
    }
}
