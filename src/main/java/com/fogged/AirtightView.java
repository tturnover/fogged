package com.fogged;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/**
 * Which blocks the local player sees in a sealed room's air, so the murk's particles -- motes, foam --
 * are not spawned there. The fog itself is left alone: a sealed room under the murk still looks it.
 *
 * <p>Two sets come from the server ({@link AirtightSync}): the room the player stands in
 * ({@link AirtightSync.RoomCells}, a room on a Sable ship mapped through the ship's pose each frame,
 * whose cells sit in its plot), and every other sealed room in the world near them
 * ({@link AirtightSync.NearbyCells}), so a room seen through a window is clear of them too, and the
 * rooms on Sable ships near them ({@link AirtightSync.NearbyShipRooms}), mapped like the first.
 *
 * <p>Client only; every answer is false when nothing has been sent.
 */
public final class AirtightView {

    private AirtightView() {}

    private static final boolean SABLE = net.neoforged.fml.ModList.get().isLoaded("sable");

    /**
     * Whether world block {@code pos} is in a sealed room's air the local player knows of, or a trapped
     * air pocket's (by its middle: over the pocket's air line).
     */
    public static boolean inRoom(BlockPos pos) {
        LongOpenHashSet nearby = AirtightSync.nearbyCells;
        if (!nearby.isEmpty() && nearby.contains(pos.asLong())) {
            return true;
        }
        if (RoomAir.pocketAirAt(pos, pos.getY() + 0.5) != null) {
            return true;
        }
        if (holds(AirtightSync.clientRoom, pos)) {
            return true;
        }
        if (SABLE) {
            for (AirtightSync.ClientRoom ship : AirtightSync.nearbyShips) {
                if (holds(ship, pos)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether a camera at {@code cam} looks out from inside the murk: under its surface, and -- with the
     * volumetric murk, which leaves clear air clear -- not stood in a sealed room's air or a breathing
     * sphere. From clear air under the surface the sky, the weather and the plain scene fog stay as they
     * are over it, and the murk pass lays the murk over whatever is seen through murk: up a pumped
     * shaft, the sky; out of a window, murk.
     */
    public static boolean viewInMurk(net.minecraft.world.level.Level level, Vec3 cam) {
        if (!Config.fogged(level, cam.y)) {
            return false;
        }
        if (!MurkComposite.volume(IrisCompatibility.shaderPackActive())) {
            return true;
        }
        BlockPos at = BlockPos.containing(cam);
        // A room keeps no air over the surface, but the block the surface runs through is over it by
        // its middle while its lower part is still under: there the room's air is the block below.
        boolean straddles = at.getY() > FogBand.bandTopY(level);
        return !(inRoom(at) || straddles && inRoom(at.below()) || BreatheSpheres.isBreathable(level, cam)
                || RoomAir.pocketAirAt(at, cam.y) != null);
    }

    // Whether `room` holds the world block `pos` in its air.
    private static boolean holds(AirtightSync.ClientRoom room, BlockPos pos) {
        if (room.cells().isEmpty()) {
            return false;
        }
        Vec3 at = inRoomSpace(room, Vec3.atCenterOf(pos));
        return at != null && room.cells().contains(BlockPos.containing(at).asLong());
    }

    /**
     * Whether the murk's surface at world column {@code x}, {@code z} lies over a sealed room's air: the
     * room holds the murk's top layer there ({@link FogBand#bandTopY}), so there is no surface in that
     * column to throw foam -- a shaft pumped clear, a room built across the surface. Asked of the top
     * layer because a room keeps no cells above the surface, where its air is clean anyway.
     */
    public static boolean surfaceOverRoom(net.minecraft.world.level.Level level, double x, double z) {
        return inRoom(BlockPos.containing(x, FogBand.bandTopY(level) + 0.5, z));
    }

    // A world point in the room's own coordinates: itself for a room in the world, mapped through the
    // ship's pose this frame for one on a Sable ship (whose cells sit in its plot). Null if the ship
    // cannot be found.
    private static Vec3 inRoomSpace(AirtightSync.ClientRoom room, Vec3 world) {
        if (!room.plot()) {
            return world;
        }
        if (!SABLE) {
            return null;
        }
        return SableClientCompat.worldToPlot(net.minecraft.client.Minecraft.getInstance().level, room.anchor(), world);
    }
}
