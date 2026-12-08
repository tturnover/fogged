package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.zone.MurkZone;
import com.fogged.zone.MurkZones;
import com.fogged.zone.ZoneShape;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The murk lowered or cleared by {@link MurkZone}s (fog_clearing wells, worldgen, the zone tools), as the
 * client draws them: the murk's surface stepping down into each, a floor of surface at the well's bottom
 * with standing sides of it all round from there up to the open surface -- as a ship room's surface
 * steps (ShipRooms) -- and a hole in the open surface, its mist and the murk over the frame where the
 * well runs up through it ({@link #apply}).
 *
 * <p>Wells are cut on the block grid, as {@link ZoneShape#contains} has it. A well can be thousands of
 * blocks across, so only its rim is kept a block at a time; its middle, where nothing meets a wall, goes as
 * runs of blocks along X.
 *
 * <p>There is no limit on how many: the shaders read the wells' floors from a texture about the camera,
 * a block column to a texel (one fetch, whatever their number), rebuilt only when the wells change or
 * the camera wanders off its middle; and a well's surface is built once and drawn only when it is on
 * screen and within the surface's reach.
 *
 * <p>Client only.
 */
public final class ClearWells {

    private ClearWells() {}

    /** Largest edge of the floors' texture, in blocks. */
    static final int MAX_SIZE = 2048;
    /** How many blocks in from its wall a block of the well's floor counts as rim. */
    static final int RIM = 4;

    /**
     * One floor height of a group of wells (wells that overlap or touch are one, see {@link #group}): its
     * floor and the sides that rise from it.
     *
     * @param rim    blocks of the floor near an edge, in sevens: x, z, then the blocks of the same floor
     *               ahead of it to the north, east, south and west (capped at {@link #RIM}; -1 where the
     *               floor drops at once to a deeper one), then its face bits (as ShipRooms' faces: the 8
     *               neighbours not this floor, and 4096 << side for a side rising at that edge)
     * @param strips the rest of the floor, in threes: x from, x to (exclusive), z
     * @param sides  where a side rises from it, in fours: x, z of the block of air, its side (as
     *               ShipRooms.SIDES), and the height it rises to: a shallower floor's, or {@link #OPEN}
     *               for the open surface
     */
    record Well(int minX, int minZ, int maxX, int maxZ, int floor, IntArrayList rim, IntArrayList strips,
            IntArrayList sides) {}

    /** A side's top that is the open surface itself. */
    static final int OPEN = Integer.MAX_VALUE;
    private static final int NONE = Integer.MIN_VALUE;

    /** One zone as the client draws it: its shape and floor (a clear zone's, the bottom of the world). */
    private record Raw(ZoneShape shape, int floor) {}

    /** A group of wells run together: one floor per column, and its floors' pieces. */
    private record Group(long key, Long2IntOpenHashMap floors, List<Well> pieces, int minX, int minZ, int maxX,
            int maxZ, int lowest) {}

    /** Every piece about, under the surface, this frame. */
    private static final List<Well> ALL = new ArrayList<>();
    /** Those of them on screen and within reach: the ones whose surface is drawn. */
    private static final List<Well> VISIBLE = new ArrayList<>();
    private static final Map<Long, Group> CACHE = new HashMap<>();
    private static List<Group> groups = List.of();
    private static double surface;
    private static int version;
    private static long groupsKey = Long.MIN_VALUE;

    // The floors' texture: its edge and corner in world blocks, the Y a stored floor of 0 stands for,
    // and what it was built from.
    private static DynamicTexture texture;
    private static int size;
    private static int originX;
    private static int originZ;
    private static int floorBase;
    private static long builtKey;
    private static boolean any;
    // The box every well lies in, in world blocks.
    private static double boxMinX, boxMinY, boxMinZ, boxMaxX, boxMaxZ;

    /**
     * Bring the wells up to date for a camera at {@code cam}, culling their surfaces to {@code frustum}
     * (null: none culled). Render thread, once a frame.
     */
    static void update(ClientLevel level, Vec3 cam, Frustum frustum) {
        ALL.clear();
        VISIBLE.clear();
        if (level == null || !Config.dimensionEnabled(level) || Config.synced(Config.FLIP_FOG)) {
            any = false;
            setGroups(List.of());
            return;
        }
        surface = MurkField.openSurface(level);
        // As far as the surface can be seen: the render distance, with a margin, and as far as the texture
        // reaches from the camera however far it is off the texture's middle.
        int view = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 + 64;
        int wantSize = Math.min(MAX_SIZE, Mth.smallestEncompassingPowerOfTwo(view * 8 / 3));
        double reach = Math.min(view, wantSize * 3 / 8);
        List<Raw> raw = new ArrayList<>();
        for (MurkZone zone : MurkZones.all(level)) {
            int f = zone.clear() ? level.getMinBuildHeight() : Math.max(zone.floor(), level.getMinBuildHeight());
            if (f >= surface) {
                continue; // its floor up out of the murk: nothing to hold back
            }
            ZoneShape sh = zone.shape();
            double ex = Math.max(0.0, Math.max(sh.minX() - cam.x, cam.x - sh.maxX() - 1.0));
            double ez = Math.max(0.0, Math.max(sh.minZ() - cam.z, cam.z - sh.maxZ() - 1.0));
            if (Math.hypot(ex, ez) > reach) {
                continue;
            }
            raw.add(new Raw(sh, f));
        }
        List<Group> now = new ArrayList<>();
        for (List<Raw> members : cluster(raw)) {
            now.add(group(members));
        }
        // Drop what no group uses any more.
        if (CACHE.size() > now.size() * 2 + 8) {
            java.util.Set<Long> used = new java.util.HashSet<>();
            for (Group g : now) {
                used.add(g.key());
            }
            CACHE.keySet().removeIf(k -> !used.contains(k));
        }
        setGroups(now);
        for (Group g : now) {
            ALL.addAll(g.pieces());
        }
        double fadeReach = Math.min(reach, FogPlaneRenderer.visibleReach(Minecraft.getInstance(),
                Minecraft.getInstance().gameRenderer.getMainCamera(), cam.y < surface) + 16.0);
        for (Well w : ALL) {
            double ex = Math.max(0.0, Math.max(w.minX() - cam.x, cam.x - w.maxX() - 1.0));
            double ez = Math.max(0.0, Math.max(w.minZ() - cam.z, cam.z - w.maxZ() - 1.0));
            if (Math.hypot(ex, ez) > fadeReach) {
                continue;
            }
            AABB box = new AABB(w.minX(), Math.max(w.floor(), cam.y - 1024.0) - 1.0, w.minZ(),
                    w.maxX() + 1.0, surface + 4.0, w.maxZ() + 1.0);
            if (frustum == null || frustum.isVisible(box)) {
                VISIBLE.add(w);
            }
        }
        updateTexture(level, cam, wantSize);
    }

    private static void setGroups(List<Group> now) {
        long key = now.size();
        for (Group g : now) {
            key = key * 31 + g.key();
        }
        if (key != groupsKey) {
            groupsKey = key;
            version++;
        }
        groups = List.copyOf(now);
    }

    /** The pieces whose surface is drawn this frame: on screen and within reach. */
    static List<Well> wells() {
        return VISIBLE;
    }

    /** Goes up whenever the wells' floors change. */
    static int version() {
        return version;
    }

    /** The floor of the wells at the block column {@code x}, {@code z}, or {@code Integer.MIN_VALUE} for none. */
    static int floorAt(int x, int z) {
        for (Group g : groups) {
            if (x >= g.minX() && x <= g.maxX() && z >= g.minZ() && z <= g.maxZ()) {
                int f = g.floors().getOrDefault(BlockPos.asLong(x, 0, z), NONE);
                if (f != NONE) {
                    return f;
                }
            }
        }
        return NONE;
    }

    /** The lowest floor of any well within {@code reach} of {@code x}, {@code z}, or {@code open} for none. */
    static double lowestNear(double x, double z, double reach, double open) {
        double low = open;
        for (Group g : groups) {
            if (x + reach >= g.minX() && x - reach <= g.maxX() + 1 && z + reach >= g.minZ() && z - reach <= g.maxZ() + 1) {
                low = Math.min(low, g.lowest());
            }
        }
        return low;
    }

    // The wells that overlap or touch, run together: each list one group.
    private static List<List<Raw>> cluster(List<Raw> raw) {
        int n = raw.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                ZoneShape a = raw.get(i).shape(), b = raw.get(j).shape();
                if (a.minX() <= b.maxX() + 2 && b.minX() <= a.maxX() + 2 && a.minZ() <= b.maxZ() + 2 && b.minZ() <= a.maxZ() + 2) {
                    parent[find(parent, i)] = find(parent, j);
                }
            }
        }
        Map<Integer, List<Raw>> by = new java.util.LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            by.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(raw.get(i));
        }
        return new ArrayList<>(by.values());
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static Group group(List<Raw> members) {
        members.sort(java.util.Comparator.comparingInt((Raw r) -> r.shape().minX()).thenComparingInt(r -> r.shape().minZ())
                .thenComparingInt(r -> r.shape().hashCode()).thenComparingInt(Raw::floor));
        long key = 17;
        for (Raw r : members) {
            key = (key * 31 + r.shape().hashCode()) * 31 + r.floor();
        }
        Group cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        // One floor a column, the deepest of the wells over it.
        Long2IntOpenHashMap floors = new Long2IntOpenHashMap();
        floors.defaultReturnValue(NONE);
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        int lowest = Integer.MAX_VALUE;
        for (Raw w : members) {
            ZoneShape sh = w.shape();
            for (int z = sh.minZ(); z <= sh.maxZ(); z++) {
                for (int x = sh.minX(); x <= sh.maxX(); x++) {
                    if (!sh.contains(x, z)) {
                        continue;
                    }
                    long k = BlockPos.asLong(x, 0, z);
                    int was = floors.get(k);
                    if (was == NONE || w.floor() < was) {
                        floors.put(k, w.floor());
                    }
                }
            }
            minX = Math.min(minX, sh.minX());
            minZ = Math.min(minZ, sh.minZ());
            maxX = Math.max(maxX, sh.maxX());
            maxZ = Math.max(maxZ, sh.maxZ());
            lowest = Math.min(lowest, w.floor());
        }
        // Each floor height a piece of its own: its rim, its runs and the sides rising from it.
        Map<Integer, IntArrayList[]> lists = new java.util.TreeMap<>();
        Map<Integer, int[]> boxes = new HashMap<>();
        int[][] step = { {0, -1}, {1, 0}, {0, 1}, {-1, 0} }; // north, east, south, west, as ShipRooms.SIDES
        int[][] around = { {0, -1}, {1, 0}, {0, 1}, {-1, 0}, {1, -1}, {1, 1}, {-1, 1}, {-1, -1} };
        int[][] corners = { {16, 128}, {16, 32}, {32, 64}, {64, 128} }; // by N, E, S, W, as ShipRooms.steps
        for (int z = minZ; z <= maxZ; z++) {
            int runFrom = NONE;
            int runFloor = NONE;
            for (int x = minX; x <= maxX + 1; x++) {
                int f = x <= maxX ? floors.get(BlockPos.asLong(x, 0, z)) : NONE;
                int[] ahead = new int[4];
                boolean middle = f != NONE;
                if (f != NONE) {
                    for (int d = 0; d < 4; d++) {
                        int k = 0;
                        while (k < RIM && floors.get(BlockPos.asLong(x + step[d][0] * (k + 1), 0, z + step[d][1] * (k + 1))) == f) {
                            k++;
                        }
                        if (k == 0) {
                            int nf = floors.get(BlockPos.asLong(x + step[d][0], 0, z + step[d][1]));
                            if (nf != NONE && nf < f) {
                                k = -1; // drops to a deeper floor
                            }
                        }
                        ahead[d] = k;
                        middle &= k >= RIM;
                    }
                }
                if (runFrom != NONE && (!middle || f != runFloor)) {
                    IntArrayList strips = lists(lists, boxes, runFloor, runFrom, z)[1];
                    strips.add(runFrom);
                    strips.add(x);
                    strips.add(z);
                    grow(boxes, runFloor, x - 1, z);
                    runFrom = NONE;
                }
                if (middle && runFrom == NONE) {
                    runFrom = x;
                    runFloor = f;
                }
                if (f == NONE || middle) {
                    continue;
                }
                IntArrayList[] out = lists(lists, boxes, f, x, z);
                int bits = 0;
                for (int i = 0; i < around.length; i++) {
                    if (floors.get(BlockPos.asLong(x + around[i][0], 0, z + around[i][1])) != f) {
                        bits |= 1 << i;
                    }
                }
                for (int d = 0; d < 4; d++) {
                    if (ahead[d] > 0) {
                        continue;
                    }
                    // Every edge is rung with foam: where a side rises the floor meets it as the open surface
                    // meets a block, and where it drops to a deeper floor it is rung as the open surface is
                    // round a well's rim -- along the whole of the edge, not only at its corners.
                    if (ahead[d] == 0) {
                        bits |= 4096 << d;
                        int nf = floors.get(BlockPos.asLong(x + step[d][0], 0, z + step[d][1]));
                        out[2].add(x);
                        out[2].add(z);
                        out[2].add(d);
                        out[2].add(nf == NONE ? OPEN : nf);
                    }
                }
                out[0].add(x);
                out[0].add(z);
                for (int d = 0; d < 4; d++) {
                    out[0].add(ahead[d]);
                }
                out[0].add(bits);
            }
        }
        List<Well> pieces = new ArrayList<>();
        for (Map.Entry<Integer, IntArrayList[]> e : lists.entrySet()) {
            int[] b = boxes.get(e.getKey());
            IntArrayList[] l = e.getValue();
            pieces.add(new Well(b[0], b[1], b[2], b[3], e.getKey(), l[0], l[1], l[2]));
        }
        Group g = new Group(key, floors, List.copyOf(pieces), minX, minZ, maxX, maxZ, lowest);
        CACHE.put(key, g);
        return g;
    }

    // The rim, runs and sides of the piece at floor {@code f}, made on first asking; its box grown to x, z.
    private static IntArrayList[] lists(Map<Integer, IntArrayList[]> lists, Map<Integer, int[]> boxes, int f, int x, int z) {
        grow(boxes, f, x, z);
        return lists.computeIfAbsent(f, k -> new IntArrayList[] { new IntArrayList(), new IntArrayList(), new IntArrayList() });
    }

    private static void grow(Map<Integer, int[]> boxes, int f, int x, int z) {
        int[] b = boxes.computeIfAbsent(f, k -> new int[] { x, z, x, z });
        b[0] = Math.min(b[0], x);
        b[1] = Math.min(b[1], z);
        b[2] = Math.max(b[2], x);
        b[3] = Math.max(b[3], z);
    }

    private static void updateTexture(ClientLevel level, Vec3 cam, int wantSize) {
        any = !groups.isEmpty();
        if (!any) {
            return;
        }
        long key = wantSize * 31L + groupsKey;
        int cx = Mth.floor(cam.x);
        int cz = Mth.floor(cam.z);
        boolean centred = Math.abs(cx - (originX + size / 2)) < size / 8 && Math.abs(cz - (originZ + size / 2)) < size / 8;
        if (texture != null && key == builtKey && size == wantSize && centred) {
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
        floorBase = level.getMinBuildHeight() - 1;
        NativeImage img = texture.getPixels();
        img.fillRect(0, 0, size, size, 0);
        boxMinX = boxMinY = boxMinZ = Double.MAX_VALUE;
        boxMaxX = boxMaxZ = -Double.MAX_VALUE;
        int reach = 3; // FOGGED_HOLE_REACH (fogged_columns.glsl)
        for (Group g : groups) {
            for (Long2IntMap.Entry e : g.floors().long2IntEntrySet()) {
                long k = e.getLongKey();
                int x = BlockPos.getX(k), z = BlockPos.getZ(k);
                int tx = x - originX, tz = z - originZ;
                if (tx >= 0 && tz >= 0 && tx < size && tz < size) {
                    img.setPixelRGBA(tx, tz, 0xFF000000 | Math.min(e.getIntValue() - floorBase, 0xFFFF));
                }
            }
            // Blue beside the columns of the open surface near a well's edge, so the shader rings it with
            // foam there and looks nowhere else (fogged_nearHole). From the rim only: a column out of the
            // well next to one in it.
            for (Long2IntMap.Entry e : g.floors().long2IntEntrySet()) {
                long k = e.getLongKey();
                int x = BlockPos.getX(k), z = BlockPos.getZ(k);
                if (g.floors().containsKey(BlockPos.asLong(x + 1, 0, z)) && g.floors().containsKey(BlockPos.asLong(x - 1, 0, z))
                        && g.floors().containsKey(BlockPos.asLong(x, 0, z + 1)) && g.floors().containsKey(BlockPos.asLong(x, 0, z - 1))) {
                    continue;
                }
                for (int dz = -reach; dz <= reach; dz++) {
                    for (int dx = -reach; dx <= reach; dx++) {
                        int nx = x + dx - originX, nz = z + dz - originZ;
                        if (nx < 0 || nz < 0 || nx >= size || nz >= size
                                || g.floors().containsKey(BlockPos.asLong(x + dx, 0, z + dz))) {
                            continue;
                        }
                        img.setPixelRGBA(nx, nz, img.getPixelRGBA(nx, nz) | 0xFFFF0000);
                    }
                }
            }
            boxMinX = Math.min(boxMinX, g.minX());
            boxMinY = Math.min(boxMinY, g.lowest());
            boxMinZ = Math.min(boxMinZ, g.minZ());
            boxMaxX = Math.max(boxMaxX, g.maxX() + 1);
            boxMaxZ = Math.max(boxMaxZ, g.maxZ() + 1);
        }
        texture.upload();
    }

    /** The open surface's height, as the wells were taken against it. */
    static double surface() {
        return surface;
    }

    /**
     * Bind the wells' floors to Sampler10 and set WellInfo and WellTop: the texture's corner in the
     * shader's frame (the world less {@code offX}, {@code offY}, {@code offZ}), its edge, the Y a stored
     * floor of 0 stands for, and {@code top} -- the murk's top layer's top, as the murk pass takes
     * columns from it (fogged_columns.glsl). With {@code on} false, none: a surface drawn in the well
     * itself. The murk pass also takes WellBoxMin and WellBoxMax, the box they all lie in.
     */
    static void apply(ShaderInstance shader, double offX, double offY, double offZ, double top, boolean on) {
        boolean live = on && any && texture != null;
        RenderSystem.setShaderTexture(10, live ? texture.getId() : 0);
        shader.safeGetUniform("WellInfo").set((float) (originX - offX), (float) (originZ - offZ),
                live ? (float) size : 0.0F, (float) (floorBase - offY));
        shader.safeGetUniform("WellTop").set((float) (top - offY));
        if (live) {
            shader.safeGetUniform("WellBoxMin").set((float) (boxMinX - offX), (float) (boxMinY - offY), (float) (boxMinZ - offZ));
            shader.safeGetUniform("WellBoxMax").set((float) (boxMaxX - offX), 1.0e5F, (float) (boxMaxZ - offZ));
        } else {
            shader.safeGetUniform("WellBoxMin").set(1.0F, 1.0F, 1.0F);
            shader.safeGetUniform("WellBoxMax").set(0.0F, 0.0F, 0.0F);
        }
    }
}
