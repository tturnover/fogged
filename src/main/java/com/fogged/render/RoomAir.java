package com.fogged.render;

import com.fogged.air.AirtightSync;

import java.util.List;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/**
 * The clear air under the murk the player knows of, as world cells: roomCells is room air alone, whose lines
 * run on block faces (RoomSurfaces), and cells adds every pocket cell its air reaches (MurkColumns,
 * MurkAirMask). Ship rooms are left out, as they move; client only.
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
        assert com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread() : "room air refreshed off the render thread";
        AirtightSync.ClientRoom room = AirtightSync.clientRoom();
        List<AirtightSync.ClientPocket> pockets = AirtightSync.nearbyPockets();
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
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells().iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                if (BlockPos.getY(c) >= lowest) {
                    all.add(c);
                }
            }
        }
        cells = all;
        version++;
    }
}
