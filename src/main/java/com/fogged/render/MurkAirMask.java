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
 * The clear air the volumetric murk is marched around (murk_composite.fsh): every block of a sealed
 * room's air in the world about the camera, and the nozzle filters' breathing spheres (the wells
 * fog_clearing blocks hold open are {@link ClearWells}'). Rooms on Sable
 * ships are {@link ShipRooms}' to give, in their own frame.
 *
 * <p>The rooms go in a texture, a bit per block: {@link #SIZE} x {@link #HEIGHT} x {@link #SIZE} blocks
 * about the camera, each texel holding 32 blocks of one column (8 to a channel), two texels side by side
 * per column. Rebuilt only when the rooms the server has sent change or the camera wanders off the middle
 * of it. The spheres go in as a uniform array, taken afresh every frame.
 *
 * <p>Client only.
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
        java.util.List<double[]> found = new java.util.ArrayList<>();
        BreatheSpheres.forEachClient(level, (center, radius, column, floor) -> {
            if (column) {
                return; // a fog_clearing well: the murk pass reads those from ClearWells
            }
            double d = center.distanceTo(cam) - radius;
            if (d <= reach) {
                found.add(new double[] { center.x, center.y, center.z, radius, d });
            }
        });
        found.sort(java.util.Comparator.comparingDouble(f -> f[4]));
        Arrays.fill(SPHERES, 0.0F);
        sphereCount = Math.min(MAX_SPHERES, found.size());
        for (int i = 0; i < sphereCount; i++) {
            double[] f = found.get(i);
            SPHERES[i * 4] = (float) (f[0] - cam.x);
            SPHERES[i * 4 + 1] = (float) (f[1] - cam.y);
            SPHERES[i * 4 + 2] = (float) (f[2] - cam.z);
            SPHERES[i * 4 + 3] = (float) f[3];
        }
        boolean on = Config.dimensionEnabled(level) && !Config.synced(Config.FLIP_FOG);
        FarAir.update(level, cam, found.subList(sphereCount, found.size()),
                on ? RoomAir.cells() : new LongOpenHashSet(), new int[] { originX, originY, originZ, SIZE, HEIGHT });
    }

    private static void updateRooms(ClientLevel level, Vec3 cam) {
        boolean on = Config.dimensionEnabled(level) && !Config.synced(Config.FLIP_FOG);
        LongOpenHashSet cells = on ? RoomAir.cells() : new LongOpenHashSet();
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
        for (long c : cells) {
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
                for (long c : p.cells()) {
                    if (BlockPos.getY(c) == layer) {
                        x0 = Math.min(x0, BlockPos.getX(c));
                        z0 = Math.min(z0, BlockPos.getZ(c));
                        x1 = Math.max(x1, BlockPos.getX(c) + 1);
                        z1 = Math.max(z1, BlockPos.getZ(c) + 1);
                    }
                }
                if (x0 < x1) {
                    out.add(new double[] { p.line(), x0, z0, x1, z1 });
                }
            }
            footprints = out;
        }
        java.util.List<double[]> near = new java.util.ArrayList<>(footprints);
        near.sort(java.util.Comparator.comparingDouble(f -> {
            double dx = Mth.clamp(cam.x, f[1], f[3]) - cam.x;
            double dz = Mth.clamp(cam.z, f[2], f[4]) - cam.z;
            double dy = f[0] - cam.y;
            return dx * dx + dy * dy + dz * dz;
        }));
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
