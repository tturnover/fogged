package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.air.AirPockets;
import com.fogged.air.AirtightSync;
import com.fogged.air.BreatheSpheres;
import com.fogged.compat.IrisCompatibility;
import com.fogged.compat.SableClientCompat;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Which blocks the local player sees in the air of a body under the murk, so motes and foam aren't spawned
 * there: world bodies and ship rooms as AirtightSync sends them, ships' cells mapped through their pose each
 * frame. Client only; false when nothing has been sent.
 */
public final class AirtightView {

    private AirtightView() {}

    private static final boolean SABLE = net.neoforged.fml.ModList.get().isLoaded("sable");

    /**
     * Whether world block {@code pos} is in the air of a body near the local player (by its middle: over
     * the body's air line), or a ship's room's.
     */
    public static boolean inRoom(BlockPos pos) {
        if (RoomAir.pocketAirAt(pos, pos.getY() + 0.5) != null) {
            return true;
        }
        if (holds(AirtightSync.clientRoom(), pos)) {
            return true;
        }
        if (SABLE) {
            for (AirtightSync.ClientRoom ship : AirtightSync.nearbyShips()) {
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
        if (!MurkField.foggedView(level, cam)) {
            return false; // over the murk's top here: the surface, or down a well its floor
        }
        return !MurkComposite.volume(IrisCompatibility.shaderPackActive()) || !breathable(level, cam);
    }

    /**
     * The client's {@link com.fogged.air.Shelter#isBreathable}, from what the server sent: whether world
     * point {@code p} is in a breathing sphere, a body's air over its line, or a ship room's. (A zone's
     * air is over the murk's top there, which {@link MurkField} answers.)
     */
    public static boolean breathable(net.minecraft.world.level.Level level, Vec3 p) {
        return breathable(level, p.x, p.y, p.z, new BlockPos.MutableBlockPos());
    }

    /** As {@link #breathable(net.minecraft.world.level.Level, Vec3)}, with {@code at} as scratch. */
    public static boolean breathable(net.minecraft.world.level.Level level, double x, double y, double z,
            BlockPos.MutableBlockPos at) {
        at.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
        if (BreatheSpheres.isBreathable(level, x, y, z) || RoomAir.pocketAirAt(at, y) != null || inRoom(at)) {
            return true;
        }
        // The block the surface runs through is over it by its middle; there the room's air is the block below.
        boolean straddles = at.getY() + 0.5 > MurkField.surface(level, x, z);
        return straddles && inRoom(at.move(0, -1, 0));
    }

    /**
     * Whether the air of a room in the world (not a ship's, not a breathing sphere's) holds world point
     * {@code p}: no murk is there for a ship room's surface to be drawn on. Not {@link #inRoom}, which
     * also asks the ship rooms -- each one's own faces would then find themselves in its air.
     */
    public static boolean worldRoomAirAt(Vec3 p) {
        return worldRoomAirAt(p.x, p.y, p.z);
    }

    /** {@link #worldRoomAirAt(Vec3)} at a point given by its coordinates. */
    public static boolean worldRoomAirAt(double x, double y, double z) {
        BlockPos at = ROOM_AT.set(Mth.floor(x), Mth.floor(y), Mth.floor(z));
        AirtightSync.ClientRoom room = AirtightSync.clientRoom();
        return RoomAir.pocketAirAt(at, y) != null || !room.plot() && holds(room, at);
    }

    private static final BlockPos.MutableBlockPos ROOM_AT = new BlockPos.MutableBlockPos(); // client thread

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
     * room holds the murk's top layer there ({@link MurkField}), so there is no surface in that
     * column to throw foam -- a shaft pumped clear, a room built across the surface. Asked of the top
     * layer because a room keeps no cells above the surface, where its air is clean anyway.
     */
    public static boolean surfaceOverRoom(net.minecraft.world.level.Level level, double x, double z) {
        return inRoom(BlockPos.containing(x, MurkField.openTopBlock(level) + 0.5, z));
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
