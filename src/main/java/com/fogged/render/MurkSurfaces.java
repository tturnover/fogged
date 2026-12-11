package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Every height the murk's surface stands at over a block column, as one system: the open surface, the
 * floors of the wells fog_clearing blocks hold open ({@link ClearWells}), and the murk's surface under
 * sealed rooms and in air pockets ({@link RoomSurfaces}). The rooms on Sable ships ({@link ShipRooms}) are
 * only known as where they cut the open surface away.
 *
 * <p>What the open surface does to whatever meets it -- the foam ring and the dithered soft edge round
 * what crosses it ({@link WaterlineMap}), the foam along its shores ({@link FoamSites}), the spray thrown
 * by what moves through it -- asks here for the surface it is at, so the same happens on every one of
 * them.
 *
 * <p>Heights are as drawn: every surface but the open one is drawn {@link #LIFT} over its own height,
 * so that it never lies in the plane of a block's face and fights it for the pixel.
 *
 * <p>Client only, render thread.
 */
public final class MurkSurfaces {

    private MurkSurfaces() {}

    /** How far over its own height every surface but the open one is drawn. */
    static final double LIFT = 1.0 / 16.0;

    // The rooms' and pockets' surfaces over each column, world heights as drawn. Ships are not in it:
    // they move every frame, and the foam's block scans (WaterlineMap's rescan, FoamSites) are slow and
    // read world blocks, not a ship's -- a ship's foam is its hull stamp alone (WaterlineMap.restampDynamic).
    private static Long2ObjectOpenHashMap<float[]> index = new Long2ObjectOpenHashMap<>();
    // The highest ship room surface over each column this frame, as drawn: where the open surface is cut
    // away for a ship room, which only rain and the spray ask about.
    private static it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap shipColumns = new it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap();
    private static double lowest = Double.MAX_VALUE;
    private static Object builtRooms;
    private static int builtWells = Integer.MIN_VALUE;
    private static int version;
    private static double eyeY;

    /** Bring it up to date with the rooms, pockets and ships as they stand this frame. */
    static void update(ClientLevel level, Vec3 cam, float partial) {
        eyeY = cam.y;
        if (level == null) {
            index = new Long2ObjectOpenHashMap<>();
            shipColumns = new it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap();
            lowest = Double.MAX_VALUE;
            return;
        }
        java.util.List<RoomSurfaces.Surface> rooms = RoomSurfaces.surfaces(level);
        if (rooms != builtRooms || ClearWells.version() != builtWells) {
            builtRooms = rooms;
            builtWells = ClearWells.version();
            version++; // what the foam scans read changed; the ships move every frame and are left out of this
        }
        Long2ObjectOpenHashMap<float[]> next = new Long2ObjectOpenHashMap<>();
        double low = Double.MAX_VALUE;
        for (RoomSurfaces.Surface s : rooms) {
            float y = (float) (s.y() + LIFT);
            IntArrayList faces = s.faces();
            for (int i = 0; i < faces.size(); i += 3) {
                add(next, faces.getInt(i), faces.getInt(i + 1), y);
            }
            low = Math.min(low, y);
        }
        double open = MurkField.openSurface(level);
        it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap ships = new it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap();
        ships.defaultReturnValue(Float.NEGATIVE_INFINITY);
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            if (ship.faces().isEmpty()) {
                continue;
            }
            org.joml.Matrix4d toWorld = ShipRooms.toWorld(level, ship, partial);
            if (toWorld == null) {
                continue;
            }
            IntArrayList faces = ShipRooms.submerged(ship.faces(), toWorld, open);
            for (int i = 0; i < faces.size(); i += 4) {
                org.joml.Vector3d w = ShipRooms.world(toWorld, faces.getInt(i) + 0.5, faces.getInt(i + 1) + LIFT,
                        faces.getInt(i + 2) + 0.5);
                long k = BlockPos.asLong(Mth.floor(w.x), 0, Mth.floor(w.z));
                ships.put(k, Math.max(ships.get(k), (float) w.y));
            }
        }
        index = next;
        shipColumns = ships;
        lowest = low;
    }

    private static void add(Long2ObjectOpenHashMap<float[]> to, int x, int z, float y) {
        long k = BlockPos.asLong(x, 0, z);
        float[] was = to.get(k);
        if (was == null) {
            to.put(k, new float[] { y });
            return;
        }
        for (float v : was) {
            if (Math.abs(v - y) < 1.0e-3F) {
                return;
            }
        }
        float[] grown = java.util.Arrays.copyOf(was, was.length + 1);
        grown[was.length] = y;
        to.put(k, grown);
    }

    /**
     * Whether a ship room's surface is drawn over the column at {@code x}, {@code z}: there it is the
     * room's air the murk meets, not the hull round it, which the foam map then leaves out
     * ({@link WaterlineMap}) -- or the room's surface would read it as crossing it all the way across.
     */
    static boolean shipRoomOver(int x, int z) {
        return shipColumns.containsKey(BlockPos.asLong(x, 0, z));
    }

    /**
     * The block row a secondary surface drawn at {@code drawnY} crosses, for the foam map's seed: the row
     * just under its own height (LIFT under where it is drawn) -- the floor block itself where it lies
     * on one, which a block standing on it rises out of.
     */
    static int row(double drawnY) {
        return Mth.floor(drawnY - 2.0 * LIFT);
    }

    /**
     * The stretches of the height {@code lo}..{@code hi} a wall of murk stands in at the world column
     * {@code x}, {@code z}: all of it but the blocks of a sealed room's or a pocket's air there, which
     * clear the murk out of a wall as they cut it out of the surface. Pairs into {@code out}; returns how
     * many. {@code out} holds at least two pairs; a wall broken more often than it has room for keeps its
     * last stretch whole.
     */
    static int murkRuns(int x, int z, double lo, double hi, double[] out) {
        if (hi <= lo) {
            return 0;
        }
        it.unimi.dsi.fastutil.longs.LongOpenHashSet air = RoomAir.cells();
        if (air.isEmpty()) {
            out[0] = lo;
            out[1] = hi;
            return 1;
        }
        int n = 0;
        double start = Double.NaN;
        for (int y = Mth.floor(lo); y < hi; y++) {
            boolean clear = air.contains(BlockPos.asLong(x, y, z));
            double a = Math.max(lo, y), b = Math.min(hi, y + 1.0);
            if (!clear && Double.isNaN(start)) {
                start = a;
            } else if (clear && !Double.isNaN(start)) {
                if (2 * n + 3 < out.length) {
                    out[2 * n] = start;
                    out[2 * n + 1] = a;
                    n++;
                    start = Double.NaN;
                }
            }
        }
        if (!Double.isNaN(start)) {
            out[2 * n] = start;
            out[2 * n + 1] = hi;
            n++;
        }
        return n;
    }

    /** Goes up whenever the wells, rooms or pockets change. */
    static int version() {
        return version;
    }

    /** The camera's height this frame: what a column with several surfaces is read at for the foam. */
    static double eyeY() {
        return eyeY;
    }

    /**
     * The surface over the column at {@code x}, {@code z} nearest the height {@code nearY}, as drawn:
     * {@code open}, the open surface, unless a well is held open there, or one of the rooms' or pockets'
     * surfaces over it is nearer. Not the ships' (see {@link #index}).
     */
    public static double at(double x, double z, double nearY, double open) {
        int bx = Mth.floor(x), bz = Mth.floor(z);
        int f = ClearWells.floorAt(bx, bz);
        double best = f != Integer.MIN_VALUE && f < open ? f + LIFT : open;
        float[] here = index.get(BlockPos.asLong(bx, 0, bz));
        if (here != null) {
            for (float y : here) {
                if (Math.abs(y - nearY) < Math.abs(best - nearY)) {
                    best = y;
                }
            }
        }
        return best;
    }

    /**
     * The block row rain stops at over the column at {@code x}, {@code z}, as {@link #planeTop} has it for
     * the open surface: the surface seen from above there -- a well's floor where one is held
     * open, and where the open surface is cut away over a room's or a pocket's air or a ship room, the
     * highest surface under the cut. {@code Integer.MIN_VALUE} where no plane is drawn.
     */
    /**
     * The block row the open surface tops off, as rain sees it: {@link Integer#MIN_VALUE} when there is
     * nothing there to land on -- the plane is not drawn, or flipFog has put the murk overhead, where it
     * is a ceiling rather than a floor.
     */
    private static int planeTop(net.minecraft.world.level.Level level) {
        if (!Config.dimensionEnabled(level) || !Config.RENDER_PLANE.getAsBoolean() || Config.synced(Config.FLIP_FOG)) {
            return Integer.MIN_VALUE;
        }
        return (int) Math.ceil(MurkField.openSurface(level));
    }

    public static int rainTop(net.minecraft.world.level.Level level, int x, int z) {
        int plane = planeTop(level);
        if (plane == Integer.MIN_VALUE) {
            return plane;
        }
        double open = MurkField.openSurface(level);
        double y = rainSurface(level, x, z);
        return (int) Math.ceil(y == open ? y : y - 2.0 * LIFT); // a lower surface: the block it lies on
    }

    /**
     * The height rain meets the murk at over the column at {@code x}, {@code z}, as drawn: the open
     * surface, a well's floor where one is held open, or where the open surface is cut away the highest
     * surface under the cut.
     */
    public static double rainSurface(net.minecraft.world.level.Level level, int x, int z) {
        double open = MurkField.openSurface(level);
        double y = at(x + 0.5, z + 0.5, open, open);
        if (y == open && cutAt(level, x, z)) {
            float[] here = index.get(BlockPos.asLong(x, 0, z));
            double under = shipColumns.getOrDefault(BlockPos.asLong(x, 0, z), Float.NEGATIVE_INFINITY);
            if (under >= open) {
                under = Double.NEGATIVE_INFINITY;
            }
            if (here != null) {
                for (float v : here) {
                    if (v < open && v > under) {
                        under = v;
                    }
                }
            }
            y = under == Double.NEGATIVE_INFINITY ? open : under;
        }
        return y;
    }

    // Whether the open surface is cut away over the column: a room's or a pocket's air runs up through its
    // top layer there (MurkColumns), or a ship room's surface is drawn over it.
    private static boolean cutAt(net.minecraft.world.level.Level level, int x, int z) {
        if (shipRoomOver(x, z)) {
            return true;
        }
        return level.isClientSide() && RoomAir.cells().contains(BlockPos.asLong(x, MurkField.openTopBlock(level), z));
    }

    /** The lowest surface within {@code reach} of {@code x}, {@code z} -- or anywhere, for the rooms -- or {@code open}. */
    static double lowestNear(double x, double z, double reach, double open) {
        return Math.min(ClearWells.lowestNear(x, z, reach, open) + LIFT, Math.min(open, lowest));
    }
}
