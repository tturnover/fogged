package com.fogged;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * The sealed rooms' air the local player knows of, as one set of world cells: every room near them
 * ({@link AirtightSync.NearbyCells}) and the one they stand in ({@link AirtightSync.RoomCells}) when it
 * is in the world. Rooms on Sable ships are left out: their cells sit in a plot and move with the ship.
 * Read by the renderers that draw the murk's surface where the air meets it ({@link RoomColumns},
 * {@link RoomSurfaces}). Client only.
 */
final class RoomAir {

    private RoomAir() {}

    private static LongOpenHashSet lastNearby;
    private static AirtightSync.ClientRoom lastRoom;
    private static LongOpenHashSet cells = new LongOpenHashSet();
    private static int version;

    /** The cells, rebuilt whenever the server has sent something new. */
    static LongOpenHashSet cells() {
        refresh();
        return cells;
    }

    /** Goes up every time {@link #cells} changes. */
    static int version() {
        refresh();
        return version;
    }

    private static void refresh() {
        LongOpenHashSet nearby = AirtightSync.nearbyCells;
        AirtightSync.ClientRoom room = AirtightSync.clientRoom;
        if (nearby == lastNearby && room == lastRoom) {
            return;
        }
        lastNearby = nearby;
        lastRoom = room;
        LongOpenHashSet all = new LongOpenHashSet(nearby);
        if (!room.plot()) {
            all.addAll(room.cells());
        }
        cells = all;
        version++;
    }
}
