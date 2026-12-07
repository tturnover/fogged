package com.fogged;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Every height the murk's surface stands at over a block column, as one system: the open surface, the
 * floors of the wells fog_clearing blocks hold open ({@link ClearWells}), the murk's surface under sealed
 * rooms and in air pockets ({@link RoomSurfaces}), and under the rooms on Sable ships ({@link ShipRooms}).
 *
 * <p>What the open surface does to whatever meets it -- the foam ring and the dithered soft edge round
 * what crosses it ({@link WaterlineMap}), the foam along its shores ({@link FoamSites}), the spray thrown
 * by what moves through it -- asks here for the surface it is at, so the same happens on every one of
 * them.
 *
 * <p>Heights are as drawn: every surface but the open one is drawn {@link #DROP} under its own height,
 * so that it never lies in the plane of a block's face and fights it for the pixel.
 *
 * <p>Client only, render thread.
 */
public final class MurkSurfaces {

    private MurkSurfaces() {}

    /** How far under its own height every surface but the open one is drawn. */
    static final double DROP = 1.0 / 16.0;

    // The rooms', pockets' and ships' surfaces over each column, world heights as drawn.
    private static Long2ObjectOpenHashMap<float[]> index = new Long2ObjectOpenHashMap<>();
    // The columns a ship room's surface is drawn over.
    private static it.unimi.dsi.fastutil.longs.LongOpenHashSet shipColumns = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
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
            shipColumns = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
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
            float y = (float) (s.y() - DROP);
            IntArrayList faces = s.faces();
            for (int i = 0; i < faces.size(); i += 3) {
                add(next, faces.getInt(i), faces.getInt(i + 1), y);
            }
            low = Math.min(low, y);
        }
        double open = FogBand.surfaceY(level);
        it.unimi.dsi.fastutil.longs.LongOpenHashSet ships = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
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
                org.joml.Vector3d w = ShipRooms.world(toWorld, faces.getInt(i) + 0.5, faces.getInt(i + 1) - DROP,
                        faces.getInt(i + 2) + 0.5);
                add(next, Mth.floor(w.x), Mth.floor(w.z), (float) w.y);
                ships.add(BlockPos.asLong(Mth.floor(w.x), 0, Mth.floor(w.z)));
                low = Math.min(low, w.y);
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
        return shipColumns.contains(BlockPos.asLong(x, 0, z));
    }

    /** Goes up whenever the wells, rooms or pockets change (not the ships, which move every frame). */
    static int version() {
        return version;
    }

    /** The camera's height this frame: what a column with several surfaces is read at for the foam. */
    static double eyeY() {
        return eyeY;
    }

    /**
     * The surface over the column at {@code x}, {@code z} nearest the height {@code nearY}, as drawn:
     * {@code open}, the open surface, unless a well is held open there, or one of the rooms', pockets' or
     * ships' surfaces over it is nearer.
     */
    public static double at(double x, double z, double nearY, double open) {
        int bx = Mth.floor(x), bz = Mth.floor(z);
        int f = ClearWells.floorAt(bx, bz);
        double best = f != Integer.MIN_VALUE && f < open ? f - DROP : open;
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
     * The block row rain stops at over the column at {@code x}, {@code z}, as {@link Config#planeSurfaceY}
     * has it for the open surface: the surface seen from above there -- a well's floor where one is held
     * open. {@code Integer.MIN_VALUE} where no plane is drawn.
     */
    public static int rainTop(net.minecraft.world.level.Level level, int x, int z) {
        int plane = Config.planeSurfaceY(level);
        if (plane == Integer.MIN_VALUE) {
            return plane;
        }
        double open = FogBand.surfaceY(level);
        return (int) Math.ceil(at(x + 0.5, z + 0.5, open, open));
    }

    /** The lowest surface within {@code reach} of {@code x}, {@code z} -- or anywhere, for the rooms and ships -- or {@code open}. */
    static double lowestNear(double x, double z, double reach, double open) {
        return Math.min(ClearWells.lowestNear(x, z, reach, open) - DROP, Math.min(open, lowest));
    }
}
