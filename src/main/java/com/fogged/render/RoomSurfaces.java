package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.air.AirFill;
import com.fogged.air.AirPockets;
import com.fogged.air.AirtightSync;

import java.util.ArrayList;
import java.util.List;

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
 * <p>And the surface of every air pocket the murk has trapped ({@link AirPockets}): a plane of its own at
 * its air line, which the murk's weight sets part of the way up a block, across the pocket's cells in
 * the layer the line runs through.
 *
 * <p>The foam the plane rings everything crossing it with comes from a map of the world at the plane's
 * own height ({@link WaterlineMap}), which says nothing at these. Each face carries instead which of
 * its eight neighbours at its height are not surface -- a wall, the floor, a deeper stretch of
 * surface -- and the shader rings the face's own edges on those sides (fog_plane.fsh, LocalSurface).
 *
 * <p>Client only, from the room cells the server sends ({@link RoomAir}); rebuilt when they change,
 * when the surface moves a block, and once a second for the blocks about them.
 */
public final class RoomSurfaces {

    private RoomSurfaces() {}

    // One bit per neighbour that is not surface, in the order the shader reads them.
    private static final int[][] NEIGHBOURS = {
            {0, -1}, {1, 0}, {0, 1}, {-1, 0},   // north, east, south, west
            {1, -1}, {1, 1}, {-1, 1}, {-1, -1}  // north-east, south-east, south-west, north-west
    };

    private static final int REBUILD_TICKS = 20;

    /**
     * One surface: its world height, its faces there -- x, z and the neighbour bits, in threes -- and
     * over each face the height its air reaches up to, the bottom of the roof over it (for the mist).
     */
    record Surface(double y, IntArrayList faces, IntArrayList ceilings) {}

    private static List<Surface> surfaces = List.of();
    private static int builtVersion = -1;
    private static int builtBand = Integer.MIN_VALUE;
    private static long builtTime = Long.MIN_VALUE;
    private static ClientLevel builtLevel;

    /** Every surface: the rooms', one per height, and one per pocket, brought up to date first. Render thread. */
    static List<Surface> surfaces(ClientLevel level) {
        if (level == null || !Config.dimensionEnabled(level) || Config.synced(Config.FLIP_FOG)) {
            surfaces = List.of();
            builtLevel = null;
            return surfaces;
        }
        int version = RoomAir.version();
        int band = MurkField.openTopBlock(level);
        long time = level.getGameTime();
        if (version == builtVersion && band == builtBand && level == builtLevel
                && time - builtTime < REBUILD_TICKS && time >= builtTime) {
            return surfaces;
        }
        builtVersion = version;
        builtBand = band;
        builtLevel = level;
        builtTime = time;
        List<Surface> out = new ArrayList<>();
        LongOpenHashSet roomAir = RoomAir.roomCells();
        for (it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry<IntArrayList> e : build(level, roomAir, band).int2ObjectEntrySet()) {
            out.add(new Surface(e.getIntKey(), e.getValue(), ceilings(e.getValue(), e.getIntKey(), roomAir)));
        }
        for (AirtightSync.ClientPocket p : RoomAir.pockets()) {
            IntArrayList faces = pocketFaces(level, p);
            if (!faces.isEmpty()) {
                out.add(new Surface(p.line(), faces, ceilings(faces, (int) Math.floor(p.line()), p.cells())));
            }
        }
        surfaces = List.copyOf(out);
        return surfaces;
    }

    // A pocket's surface: its cells in the layer its air line runs through. With the line on a block's
    // very bottom -- full to its lip -- a cell standing on a floor there has no murk under it, so none.
    private static IntArrayList pocketFaces(ClientLevel level, AirtightSync.ClientPocket p) {
        int layer = (int) Math.floor(p.line());
        boolean onFace = p.line() - layer < 1.0e-4;
        LongOpenHashSet surface = new LongOpenHashSet();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos under = new BlockPos.MutableBlockPos();
        for (long c : p.cells()) {
            if (BlockPos.getY(c) != layer) {
                continue;
            }
            if (onFace) {
                long below = BlockPos.offset(c, Direction.DOWN);
                at.set(c);
                under.set(below);
                if (!p.cells().contains(below) && (!level.isLoaded(under)
                        || AirFill.closes(level, at, level.getBlockState(at), Direction.DOWN)
                        || AirFill.closes(level, under, level.getBlockState(under), Direction.UP))) {
                    continue;
                }
            }
            surface.add(c);
        }
        return withEdges(surface);
    }

    // Over each face (x, z, bits in threes, at layer y), the top of the unbroken column of air it is
    // the bottom of -- as far up as 16 blocks, more than any mist rises.
    static IntArrayList ceilings(IntArrayList faces, int y, it.unimi.dsi.fastutil.longs.LongSet air) {
        IntArrayList out = new IntArrayList(faces.size() / 3);
        for (int f = 0; f < faces.size(); f += 3) {
            int x = faces.getInt(f), z = faces.getInt(f + 1);
            int top = y + 1;
            while (top < y + 16 && air.contains(BlockPos.asLong(x, top, z))) {
                top++;
            }
            out.add(top);
        }
        return out;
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
            int y = BlockPos.getY(c);
            IntArrayList level0 = out.get(y);
            if (level0 == null) {
                level0 = new IntArrayList();
                out.put(y, level0);
            }
            addFace(level0, surface, c);
        }
        return out;
    }

    // Every cell of `surface` as a face: x, z, and which of its eight neighbours at its height are not
    // surface, for the shader to ring with foam.
    private static IntArrayList withEdges(LongOpenHashSet surface) {
        IntArrayList out = new IntArrayList(surface.size() * 3);
        for (long c : surface) {
            addFace(out, surface, c);
        }
        return out;
    }

    private static void addFace(IntArrayList out, LongOpenHashSet surface, long c) {
        int x = BlockPos.getX(c), y = BlockPos.getY(c), z = BlockPos.getZ(c);
        int bits = 0;
        for (int i = 0; i < NEIGHBOURS.length; i++) {
            if (!surface.contains(BlockPos.asLong(x + NEIGHBOURS[i][0], y, z + NEIGHBOURS[i][1]))) {
                bits |= 1 << i;
            }
        }
        out.add(x);
        out.add(z);
        out.add(bits);
    }
}
