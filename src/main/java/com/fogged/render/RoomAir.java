package com.fogged.render;

import com.fogged.air.AirtightSync;

import java.util.List;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/**
 * The clear air under the murk the local player knows of, as sets of world cells: the air of the bodies
 * near them ({@link AirtightSync.NearbyPockets}) -- rooms the compressors pump, and air the murk has
 * trapped -- and the room they stand in ({@link AirtightSync.RoomCells}) when it is in the world. Rooms
 * on Sable ships are left out: their cells sit in a plot and move with the ship. Client only.
 *
 * <p>Two sets. {@link #roomCells} is the rooms' air alone, whose air lines run along block faces: what
 * {@link RoomSurfaces} draws the murk's surface under. {@link #cells} adds every pocket cell its air
 * reaches into, the layer its line runs through included: what the renderers that leave clear air
 * clear read ({@link RoomColumns}, {@link MurkAirMask}). A pocket's own surface sits at its line, part of
 * the way up a block, and is drawn from the pockets themselves ({@link #pockets}).
 */
public final class RoomAir {

    private RoomAir() {}

    private static AirtightSync.ClientRoom lastRoom;
    private static List<AirtightSync.ClientPocket> lastPockets;
    private static LongOpenHashSet rooms = new LongOpenHashSet();
    private static LongOpenHashSet cells = new LongOpenHashSet();
    private static int version;

    /** The rooms' air and the pockets' together, rebuilt whenever the server has sent something new. */
    static LongOpenHashSet cells() {
        refresh();
        return cells;
    }

    /** The sealed rooms' air alone. */
    static LongOpenHashSet roomCells() {
        refresh();
        return rooms;
    }

    /** The air pockets near the local player. */
    static List<AirtightSync.ClientPocket> pockets() {
        refresh();
        return lastPockets;
    }

    /** Goes up every time any of these changes. */
    static int version() {
        refresh();
        return version;
    }

    /** The pocket whose air holds the world point at height {@code y} in cell {@code pos}, or null. */
    static AirtightSync.ClientPocket pocketAirAt(BlockPos pos, double y) {
        for (AirtightSync.ClientPocket p : pockets()) {
            if (p.cells().contains(pos.asLong())) {
                return p.airAt(y) ? p : null;
            }
        }
        return null;
    }

    private static void refresh() {
        AirtightSync.ClientRoom room = AirtightSync.clientRoom;
        List<AirtightSync.ClientPocket> pockets = AirtightSync.nearbyPockets;
        if (room == lastRoom && pockets == lastPockets) {
            return;
        }
        lastRoom = room;
        lastPockets = pockets;
        LongOpenHashSet roomAir = new LongOpenHashSet();
        if (!room.plot()) {
            roomAir.addAll(room.cells());
        }
        rooms = roomAir;
        LongOpenHashSet all = new LongOpenHashSet(roomAir);
        for (AirtightSync.ClientPocket p : pockets) {
            int lowest = Mth.floor(p.line()); // the layer the line runs through is air over it
            for (long c : p.cells()) {
                if (BlockPos.getY(c) >= lowest) {
                    all.add(c);
                }
            }
        }
        cells = all;
        version++;
    }
}
