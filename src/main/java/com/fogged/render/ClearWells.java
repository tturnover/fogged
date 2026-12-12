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



import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The murk's surface stepping down into each {@link MurkZone} well, as the client draws it: a floor at the
 * bottom, standing sides up to the open surface, and a hole in it (floors feed {@link MurkColumns}). Only a
 * well's rim is kept a block at a time, its middle as runs along X, so any size and number of wells fits.
 */
public final class ClearWells {

    private ClearWells() {}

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

    /**
     * Bring the wells up to date for a camera at {@code cam}, culling their surfaces to {@code frustum}
     * (null: none culled). Render thread, once a frame.
     */
    static void update(ClientLevel level, Vec3 cam, Frustum frustum) {
        assert cam != null : "update without a camera";
        assert Double.isFinite(cam.x) && Double.isFinite(cam.z) : "camera off the map";
        VISIBLE.clear();
        if (level == null || !Config.dimensionEnabled(level)) {
            ALL.clear();
            setGroups(List.of());
            lastLevel = null;
            return;
        }
        surface = MurkField.openSurface(level);
        // As far as the surface can be seen: the render distance, with a margin.
        double reach = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16 + 64;
        if (needsRegroup(level, cam, reach)) {
            regroup(level, cam, reach);
        }
        cull(cam, frustum, reach);
    }

    // The groups only change with the zones, the surface, or the camera crossing a chunk; else once a second.
    private static boolean needsRegroup(ClientLevel level, Vec3 cam, double reach) {
        assert level != null && cam != null : "regroup check without a level or camera";
        long time = level.getGameTime();
        int cx = Mth.floor(cam.x) >> 4, cz = Mth.floor(cam.z) >> 4;
        int zones = MurkZones.version(level);
        boolean same = level == lastLevel && zones == lastZones && cx == lastCx && cz == lastCz
                && surface == lastSurface && reach == lastReach && time - lastTime < REGROUP_TICKS && time >= lastTime;
        if (same) {
            return false;
        }
        lastLevel = level;
        lastZones = zones;
        lastCx = cx;
        lastCz = cz;
        lastSurface = surface;
        lastReach = reach;
        lastTime = time;
        return true;
    }

    private static final int REGROUP_TICKS = 20;
    private static ClientLevel lastLevel;
    private static int lastZones, lastCx, lastCz;
    private static double lastSurface, lastReach;
    private static long lastTime;

    // The zones in reach clustered into groups of wells, into ALL.
    private static void regroup(ClientLevel level, Vec3 cam, double reach) {
        ALL.clear();
        List<Raw> raw = new ArrayList<>();
        int r = (int) Math.ceil(reach);
        int camX = Mth.floor(cam.x), camZ = Mth.floor(cam.z);
        for (MurkZone zone : MurkZones.near(level, camX - r, camZ - r, camX + r, camZ + r)) {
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
            java.util.Iterator<Long> keys = CACHE.keySet().iterator();
            while (keys.hasNext()) {
                if (!used.contains(keys.next())) {
                    keys.remove();
                }
            }
        }
        setGroups(now);
        for (Group g : now) {
            ALL.addAll(g.pieces());
        }
    }

    // The wells near enough to fade in and in view, into VISIBLE.
    private static void cull(Vec3 cam, Frustum frustum, double reach) {
        assert cam != null : "cull without a camera";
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
        assert raw != null : "no zones to cluster";
        assert raw.size() < 1 << 20 : "zone count " + raw.size();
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
        // A chain is never longer than the forest it is in.
        for (int n = 0; n < parent.length && parent[i] != i; n++) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    private static final int[][] STEP = { {0, -1}, {1, 0}, {0, 1}, {-1, 0} }; // N, E, S, W, as ShipRooms.SIDES
    private static final int[][] AROUND = { {0, -1}, {1, 0}, {0, 1}, {-1, 0}, {1, -1}, {1, 1}, {-1, 1}, {-1, -1} };

    private static Group group(List<Raw> members) {
        assert members != null && !members.isEmpty() : "a group needs a member";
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
        int[] box = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE };
        Long2IntOpenHashMap floors = deepestFloors(members, box);
        // Each floor height a piece of its own: its rim, its runs and the sides rising from it.
        Map<Integer, IntArrayList[]> lists = new java.util.TreeMap<>();
        Map<Integer, int[]> boxes = new HashMap<>();
        int[] ahead = new int[4];
        for (int z = box[1]; z <= box[3]; z++) {
            int runFrom = NONE;
            int runFloor = NONE;
            for (int x = box[0]; x <= box[2] + 1; x++) {
                int f = x <= box[2] ? floors.get(BlockPos.asLong(x, 0, z)) : NONE;
                boolean middle = f != NONE && reach(floors, x, z, f, ahead);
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
                if (f != NONE && !middle) {
                    rimCell(lists(lists, boxes, f, x, z), floors, x, z, f, ahead);
                }
            }
        }
        List<Well> pieces = new ArrayList<>();
        for (Map.Entry<Integer, IntArrayList[]> e : lists.entrySet()) {
            int[] b = boxes.get(e.getKey());
            IntArrayList[] l = e.getValue();
            pieces.add(new Well(b[0], b[1], b[2], b[3], e.getKey(), l[0], l[1], l[2]));
        }
        Group g = new Group(key, floors, List.copyOf(pieces), box[0], box[1], box[2], box[3], box[4]);
        CACHE.put(key, g);
        return g;
    }

    // One floor a column, the deepest of the wells over it; box gets minX, minZ, maxX, maxZ and the lowest floor.
    private static Long2IntOpenHashMap deepestFloors(List<Raw> members, int[] box) {
        assert members != null && !members.isEmpty() : "floors of no zones";
        assert box != null && box.length >= 4 : "box needs four sides";
        Long2IntOpenHashMap floors = new Long2IntOpenHashMap();
        floors.defaultReturnValue(NONE);
        for (Raw w : members) {
            ZoneShape sh = w.shape();
            for (int z = sh.minZ(); z <= sh.maxZ(); z++) {
                for (int x = sh.minX(); x <= sh.maxX(); x++) {
                    long k = BlockPos.asLong(x, 0, z);
                    int was = floors.get(k);
                    if (sh.contains(x, z) && (was == NONE || w.floor() < was)) {
                        floors.put(k, w.floor());
                    }
                }
            }
            box[0] = Math.min(box[0], sh.minX());
            box[1] = Math.min(box[1], sh.minZ());
            box[2] = Math.max(box[2], sh.maxX());
            box[3] = Math.max(box[3], sh.maxZ());
            box[4] = Math.min(box[4], w.floor());
        }
        return floors;
    }

    // How far floor f runs on from (x, z) each way, up to RIM, into ahead (-1 where it drops to a deeper
    // floor); true when it runs RIM every way, a middle cell with no rim.
    private static boolean reach(Long2IntOpenHashMap floors, int x, int z, int f, int[] ahead) {
        assert floors != null && ahead != null : "reach without floors";
        assert ahead.length >= 4 : "ahead holds four sides";
        boolean middle = true;
        for (int d = 0; d < 4; d++) {
            int k = 0;
            while (k < RIM && floors.get(BlockPos.asLong(x + STEP[d][0] * (k + 1), 0, z + STEP[d][1] * (k + 1))) == f) {
                k++;
            }
            if (k == 0) {
                int nf = floors.get(BlockPos.asLong(x + STEP[d][0], 0, z + STEP[d][1]));
                if (nf != NONE && nf < f) {
                    k = -1; // drops to a deeper floor
                }
            }
            ahead[d] = k;
            middle &= k >= RIM;
        }
        return middle;
    }

    // A rim cell of floor f into its piece: its sides where a wall rises (every edge is rung with foam,
    // as the open surface is at a block or a well's rim), then the cell with its reach and edge bits.
    private static void rimCell(IntArrayList[] out, Long2IntOpenHashMap floors, int x, int z, int f, int[] ahead) {
        assert out != null && floors != null : "rim without floors";
        assert ahead != null && ahead.length >= 4 : "ahead holds four sides";
        int bits = 0;
        for (int i = 0; i < AROUND.length; i++) {
            if (floors.get(BlockPos.asLong(x + AROUND[i][0], 0, z + AROUND[i][1])) != f) {
                bits |= 1 << i;
            }
        }
        for (int d = 0; d < 4; d++) {
            if (ahead[d] == 0) {
                bits |= 4096 << d;
                int nf = floors.get(BlockPos.asLong(x + STEP[d][0], 0, z + STEP[d][1]));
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

    /** The open surface's height, as the wells were taken against it. */
    static double surface() {
        return surface;
    }

    /** Receives a column's floor. */
    interface FloorSink {
        void accept(int x, int z, int floor);
    }

    /** Every column a well cuts, with its floor (the deepest over it), for {@link MurkColumns}. */
    static void forEachFloor(FloorSink out) {
        for (Group g : groups) {
            for (Long2IntMap.Entry e : g.floors().long2IntEntrySet()) {
                long k = e.getLongKey();
                out.accept(BlockPos.getX(k), BlockPos.getZ(k), e.getIntValue());
            }
        }
    }
}
