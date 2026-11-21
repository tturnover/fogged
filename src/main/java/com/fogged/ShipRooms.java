package com.fogged;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

/**
 * The sealed rooms on Sable ships near the local player, for the renderers: the murk's surface is left
 * out where a ship's room holds air through it, and drawn where a ship room's air meets the murk from
 * below -- the same as {@link RoomColumns} and {@link RoomSurfaces} do for rooms in the world, but in
 * the ship's own frame, so both keep to the ship's block grid however it is turned.
 *
 * <p>The cells come from the server ({@link AirtightSync.NearbyShipRooms}, and the room the player
 * stands in) in each ship's plot, and do not change as the ship moves: what does is the ship's pose,
 * taken afresh every frame. Each of up to {@link #MAX} rooms gets a {@link #TILE}-block square of one
 * texture, a texel per plot column holding the lowest block of air in it and the highest that is clean (the
 * air, and the open hull over it, which the murk's mist stays out of); and a matrix taking
 * a camera-relative point in the world into that square. The shaders read both (fogged_ships.glsl).
 *
 * <p>Client only, and only with Sable loaded.
 */
final class ShipRooms {

    private ShipRooms() {}

    private static final boolean SABLE = ModList.get().isLoaded("sable");

    /** The most ship rooms drawn about at once. Must match the shaders' loop bound. */
    static final int MAX = 4;
    /** Edge of each room's square of the texture, in blocks. */
    static final int TILE = 64;
    private static final int REBUILD_TICKS = 20;

    // One ship room: its compressor (which finds its plot), its cells, where its square starts in the
    // plot, and the faces of its air line (x, y, z, neighbour bits, in fours, in plot coordinates).
    record Ship(BlockPos anchor, LongOpenHashSet cells, int ox, int oy, int oz, IntArrayList faces) {}

    private static List<Ship> ships = List.of();
    private static Object builtFrom;
    private static AirtightSync.ClientRoom builtRoom;
    private static long builtTime = Long.MIN_VALUE;
    private static DynamicTexture texture;
    private static final float[] MATS = new float[MAX * 16];
    // Each room's box in the world this frame, camera-relative: min xyz, max xyz (min > max: none).
    private static final float[] BOXES = new float[MAX * 6];
    private static int count;

    /** Bring the rooms, their texture and this frame's matrices up to date. Render thread. */
    static void update(ClientLevel level, Vec3 cam, float partial) {
        count = 0;
        if (!SABLE || level == null || !Config.dimensionEnabled(level) || Config.synced(Config.FLIP_FOG)) {
            ships = List.of();
            return;
        }
        List<AirtightSync.ClientRoom> nearby = AirtightSync.nearbyShips;
        AirtightSync.ClientRoom room = AirtightSync.clientRoom;
        long time = level.getGameTime();
        if (nearby != builtFrom || room != builtRoom || time - builtTime >= REBUILD_TICKS || time < builtTime) {
            builtFrom = nearby;
            builtRoom = room;
            builtTime = time;
            rebuild(level, nearby, room);
        }
        for (int i = 0; i < ships.size(); i++) {
            Ship s = ships.get(i);
            Matrix4d toWorld = SableClientCompat.plotToWorld(level, s.anchor(), partial);
            int at = i * 16;
            count = i + 1;
            box(s, toWorld, cam, i * 6);
            if (toWorld == null) {
                // Its ship is not here this frame: a matrix that puts everything far off its square.
                java.util.Arrays.fill(MATS, at, at + 16, 0.0F);
                MATS[at] = MATS[at + 5] = MATS[at + 10] = MATS[at + 15] = 1.0F;
                MATS[at + 12] = MATS[at + 13] = MATS[at + 14] = 1.0e6F;
                continue;
            }
            // camera-relative world -> plot -> this room's square, worked out in doubles: the plot sits
            // tens of millions of blocks out, far past what a float can place to the block.
            Matrix4d m = new Matrix4d().translation(-s.ox(), -s.oy(), -s.oz())
                    .mul(new Matrix4d(toWorld).invert())
                    .mul(new Matrix4d().translation(cam.x, cam.y, cam.z));
            MATS[at] = (float) m.m00(); MATS[at + 1] = (float) m.m01(); MATS[at + 2] = (float) m.m02(); MATS[at + 3] = (float) m.m03();
            MATS[at + 4] = (float) m.m10(); MATS[at + 5] = (float) m.m11(); MATS[at + 6] = (float) m.m12(); MATS[at + 7] = (float) m.m13();
            MATS[at + 8] = (float) m.m20(); MATS[at + 9] = (float) m.m21(); MATS[at + 10] = (float) m.m22(); MATS[at + 11] = (float) m.m23();
            MATS[at + 12] = (float) m.m30(); MATS[at + 13] = (float) m.m31(); MATS[at + 14] = (float) m.m32(); MATS[at + 15] = (float) m.m33();
        }
    }

    // The world box around a room's cells as its ship stands now, camera-relative, into BOXES at `at`.
    private static void box(Ship s, Matrix4d toWorld, Vec3 cam, int at) {
        if (toWorld == null) {
            java.util.Arrays.fill(BOXES, at, at + 3, 1.0F);
            java.util.Arrays.fill(BOXES, at + 3, at + 6, 0.0F);
            return;
        }
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (long c : s.cells()) {
            x0 = Math.min(x0, BlockPos.getX(c));
            y0 = Math.min(y0, BlockPos.getY(c));
            z0 = Math.min(z0, BlockPos.getZ(c));
            x1 = Math.max(x1, BlockPos.getX(c) + 1);
            y1 = Math.max(y1, BlockPos.getY(c) + 1);
            z1 = Math.max(z1, BlockPos.getZ(c) + 1);
        }
        double[] lo = { Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE };
        double[] hi = { -Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE };
        Vector3d v = new Vector3d();
        for (int k = 0; k < 8; k++) {
            toWorld.transformPosition((k & 1) == 0 ? x0 : x1, (k & 2) == 0 ? y0 : y1, (k & 4) == 0 ? z0 : z1, v);
            lo[0] = Math.min(lo[0], v.x); lo[1] = Math.min(lo[1], v.y); lo[2] = Math.min(lo[2], v.z);
            hi[0] = Math.max(hi[0], v.x); hi[1] = Math.max(hi[1], v.y); hi[2] = Math.max(hi[2], v.z);
        }
        BOXES[at] = (float) (lo[0] - cam.x);
        BOXES[at + 1] = (float) (lo[1] - cam.y);
        BOXES[at + 2] = (float) (lo[2] - cam.z);
        BOXES[at + 3] = (float) (hi[0] - cam.x);
        BOXES[at + 4] = (float) (hi[1] - cam.y);
        BOXES[at + 5] = (float) (hi[2] - cam.z);
    }

    private static void rebuild(ClientLevel level, List<AirtightSync.ClientRoom> nearby, AirtightSync.ClientRoom room) {
        List<AirtightSync.ClientRoom> all = new ArrayList<>(nearby);
        if (room.plot() && !room.cells().isEmpty()
                && all.stream().noneMatch(r -> r.anchor().equals(room.anchor()))) {
            all.add(0, room); // the one the player is in comes first, should there be too many
        }
        List<Ship> out = new ArrayList<>();
        for (AirtightSync.ClientRoom r : all) {
            if (out.size() >= MAX || r.cells().isEmpty()) {
                continue;
            }
            int ox = Integer.MAX_VALUE, oy = Integer.MAX_VALUE, oz = Integer.MAX_VALUE;
            for (long c : r.cells()) {
                ox = Math.min(ox, BlockPos.getX(c));
                oy = Math.min(oy, BlockPos.getY(c));
                oz = Math.min(oz, BlockPos.getZ(c));
            }
            out.add(new Ship(r.anchor(), r.cells(), ox, oy, oz, faces(level, r.cells())));
        }
        ships = List.copyOf(out);
        if (texture == null) {
            texture = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, TILE * MAX, TILE, false));
            texture.setFilter(false, false);
            RenderSystem.bindTexture(texture.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        NativeImage img = texture.getPixels();
        img.fillRect(0, 0, TILE * MAX, TILE, 0);
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos up = new BlockPos.MutableBlockPos();
        for (int i = 0; i < ships.size(); i++) {
            Ship s = ships.get(i);
            for (long c : s.cells()) {
                int x = BlockPos.getX(c) - s.ox();
                int z = BlockPos.getZ(c) - s.oz();
                int y = BlockPos.getY(c) - s.oy() + 1; // 0 is "no air in this column"
                if (x >= TILE || z >= TILE || y > 254) {
                    continue;
                }
                int px = i * TILE + x;
                int old = img.getPixelRGBA(px, z);
                int lo = old & 0xFF;
                int hi = (old >> 8) & 0xFF;
                lo = lo == 0 ? y : Math.min(lo, y);
                hi = Math.max(hi, y);
                img.setPixelRGBA(px, z, 0xFF000000 | (hi << 8) | lo);
            }
            // The air stops under the murk's surface, but what is over it in the hull is clean too: the
            // mist that hangs over the surface is left out up to the ceiling (or, in a hold open to the
            // sky, for a while up), as it is all the way up a room's column in the world.
            for (int x = 0; x < TILE; x++) {
                for (int z = 0; z < TILE; z++) {
                    int px = i * TILE + x;
                    int v = img.getPixelRGBA(px, z);
                    int lo = v & 0xFF;
                    if (lo == 0) {
                        continue;
                    }
                    int hi = (v >> 8) & 0xFF;
                    at.set(s.ox() + x, s.oy() + hi - 1, s.oz() + z);
                    int top = hi;
                    for (int n = 0; n < CLEAR_ABOVE && top < 254; n++) {
                        up.setWithOffset(at, Direction.UP);
                        if (!level.isLoaded(up)
                                || AirFill.closes(level, at, level.getBlockState(at), Direction.UP)
                                || AirFill.closes(level, up, level.getBlockState(up), Direction.DOWN)) {
                            break;
                        }
                        top++;
                        at.set(up);
                    }
                    img.setPixelRGBA(px, z, 0xFF000000 | (top << 8) | lo);
                }
            }
        }
        texture.upload();

        // And each room's every block of air, a bit apiece, as MurkAirMask has the world's: its square
        // of TILE columns, two texels of 32 blocks a column, TILE blocks up from the room's lowest.
        if (cells == null) {
            cells = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, TILE * MAX * 2, TILE, false));
            cells.setFilter(false, false);
            RenderSystem.bindTexture(cells.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        NativeImage bits = cells.getPixels();
        bits.fillRect(0, 0, TILE * MAX * 2, TILE, 0);
        for (int i = 0; i < ships.size(); i++) {
            Ship s = ships.get(i);
            for (long c : s.cells()) {
                int x = BlockPos.getX(c) - s.ox();
                int y = BlockPos.getY(c) - s.oy();
                int z = BlockPos.getZ(c) - s.oz();
                if (x >= TILE || y >= TILE || z >= TILE) {
                    continue;
                }
                MurkAirMask.setBit(bits, i * TILE * 2 + x * 2 + (y >> 5), z, y & 31);
            }
        }
        cells.upload();
    }

    private static DynamicTexture cells;

    /** As {@link #apply}, and the rooms' every block of air to Sampler4 (fogged_ships3d.glsl). */
    static void applyCells(ShaderInstance shader) {
        apply(shader);
        RenderSystem.setShaderTexture(4, count > 0 && cells != null ? cells.getId() : 0);
        shader.safeGetUniform("ShipBoxes").set(BOXES);
    }

    /** How far over a ship room's air the mist is left out, at most: past the highest sheet. */
    private static final int CLEAR_ABOVE = 8;

    // The faces of a ship room's air line: the bottom of a block of air with open murk under it, "under"
    // being the plot's own down. As RoomSurfaces does in the world.
    private static IntArrayList faces(ClientLevel level, LongOpenHashSet air) {
        IntArrayList out = new IntArrayList();
        LongOpenHashSet surface = new LongOpenHashSet();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos under = new BlockPos.MutableBlockPos();
        for (long c : air) {
            long below = BlockPos.offset(c, Direction.DOWN);
            if (air.contains(below)) {
                continue;
            }
            at.set(c);
            under.set(below);
            if (!level.isLoaded(under)
                    || AirFill.closes(level, at, level.getBlockState(at), Direction.DOWN)
                    || AirFill.closes(level, under, level.getBlockState(under), Direction.UP)) {
                continue;
            }
            surface.add(c);
        }
        int[][] around = { {0, -1}, {1, 0}, {0, 1}, {-1, 0}, {1, -1}, {1, 1}, {-1, 1}, {-1, -1} };
        for (long c : surface) {
            int x = BlockPos.getX(c), y = BlockPos.getY(c), z = BlockPos.getZ(c);
            int bits = 0;
            for (int i = 0; i < around.length; i++) {
                if (!surface.contains(BlockPos.asLong(x + around[i][0], y, z + around[i][1]))) {
                    bits |= 1 << i;
                }
            }
            out.add(x);
            out.add(y);
            out.add(z);
            out.add(bits);
        }
        return out;
    }

    /** The ship rooms about, as of the last {@link #update}. */
    static List<Ship> ships() {
        return ships;
    }

    /** The plot-to-world matrix of {@code ship} this frame, or null when its ship cannot be found. */
    static Matrix4d toWorld(ClientLevel level, Ship ship, float partial) {
        return SableClientCompat.plotToWorld(level, ship.anchor(), partial);
    }

    /** The world point a plot point of {@code ship} is at, through {@code toWorld}. */
    static Vector3d world(Matrix4d toWorld, double x, double y, double z) {
        return toWorld.transformPosition(new Vector3d(x, y, z));
    }

    /** Bind the texture to Sampler6 and set ShipCount and ShipMats for this mod's own shaders. */
    static void apply(ShaderInstance shader) {
        RenderSystem.setShaderTexture(6, count > 0 && texture != null ? texture.getId() : 0);
        shader.safeGetUniform("ShipCount").set(count > 0 && texture != null ? count : 0);
        shader.safeGetUniform("ShipMats").set(MATS);
    }

    /** As {@link #apply}, for this mod's code spliced into a shader pack's program. */
    static void applyToPack(int program) {
        boolean on = count > 0 && texture != null;
        if (on) {
            IrisCompatibility.sampler(program, "fogged_ShipCols", texture.getId(), 4);
        }
        IrisCompatibility.uniform1i(program, "fogged_ShipCount", on ? count : 0);
        IrisCompatibility.uniform4fv(program, "fogged_ShipMats", MATS);
    }
}
