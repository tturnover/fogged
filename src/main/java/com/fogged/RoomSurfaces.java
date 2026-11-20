package com.fogged;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * The murk's surface where it meets a sealed room's air from below: the lip of a moonpool, the line a
 * room too big for its compressors holds its air down to, the air going down a shaft as it is pumped
 * out. Each is the bottom face of a block of room air with open murk under it, drawn as the plane is
 * drawn (see {@link FogPlaneRenderer}), at that face's height. Whole block faces, so it keeps to the
 * block grid.
 *
 * <p>The foam the plane rings everything crossing it with comes from a map of the world at the plane's
 * own height ({@link WaterlineMap}), which says nothing at these. Each face carries instead which of
 * its eight neighbours at its height are not surface -- a wall, the floor, a deeper stretch of
 * surface -- and the shader rings the face's own edges on those sides (fog_plane.fsh, LocalSurface).
 *
 * <p>Client only, from the room cells the server sends ({@link RoomAir}); rebuilt when they change,
 * when the surface moves a block, and once a second for the blocks about them.
 */
final class RoomSurfaces {

    private RoomSurfaces() {}

    // One bit per neighbour that is not surface, in the order the shader reads them.
    private static final int[][] NEIGHBOURS = {
            {0, -1}, {1, 0}, {0, 1}, {-1, 0},   // north, east, south, west
            {1, -1}, {1, 1}, {-1, 1}, {-1, -1}  // north-east, south-east, south-west, north-west
    };

    private static final int REBUILD_TICKS = 20;

    /** Per height (the world Y of the faces), the faces there: x, z and the neighbour bits, in threes. */
    private static Int2ObjectOpenHashMap<IntArrayList> faces = new Int2ObjectOpenHashMap<>();
    private static int builtVersion = -1;
    private static int builtBand = Integer.MIN_VALUE;
    private static long builtTime = Long.MIN_VALUE;
    private static ClientLevel builtLevel;

    /** The faces by height, brought up to date first. Render thread. */
    static Int2ObjectOpenHashMap<IntArrayList> faces(ClientLevel level) {
        if (level == null || !Config.dimensionEnabled(level) || Config.synced(Config.FLIP_FOG)) {
            faces = new Int2ObjectOpenHashMap<>();
            builtLevel = null;
            return faces;
        }
        int version = RoomAir.version();
        int band = FogBand.bandTopY(level);
        long time = level.getGameTime();
        if (version == builtVersion && band == builtBand && level == builtLevel
                && time - builtTime < REBUILD_TICKS && time >= builtTime) {
            return faces;
        }
        builtVersion = version;
        builtBand = band;
        builtLevel = level;
        builtTime = time;
        faces = build(level, RoomAir.cells(), band);
        return faces;
    }

    private static Int2ObjectOpenHashMap<IntArrayList> build(ClientLevel level, LongOpenHashSet air, int band) {
        Int2ObjectOpenHashMap<IntArrayList> out = new Int2ObjectOpenHashMap<>();
        if (air.isEmpty()) {
            return out;
        }
        LongOpenHashSet surface = new LongOpenHashSet();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos under = new BlockPos.MutableBlockPos();
        for (long c : air) {
            if (BlockPos.getY(c) > band) {
                continue;
            }
            long below = BlockPos.offset(c, Direction.DOWN);
            if (air.contains(below)) {
                continue;
            }
            at.set(c);
            under.set(below);
            if (!level.isLoaded(under)
                    || AirFill.closes(level, at, level.getBlockState(at), Direction.DOWN)
                    || AirFill.closes(level, under, level.getBlockState(under), Direction.UP)) {
                continue; // the room's floor, not murk
            }
            surface.add(c);
        }
        for (long c : surface) {
            int x = BlockPos.getX(c), y = BlockPos.getY(c), z = BlockPos.getZ(c);
            int bits = 0;
            for (int i = 0; i < NEIGHBOURS.length; i++) {
                if (!surface.contains(BlockPos.asLong(x + NEIGHBOURS[i][0], y, z + NEIGHBOURS[i][1]))) {
                    bits |= 1 << i;
                }
            }
            IntArrayList level0 = out.get(y);
            if (level0 == null) {
                level0 = new IntArrayList();
                out.put(y, level0);
            }
            level0.add(x);
            level0.add(z);
            level0.add(bits);
        }
        return out;
    }
}
