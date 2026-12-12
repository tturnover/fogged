package com.fogged.render;

import com.fogged.Config;
import com.fogged.air.AirFill;
import com.fogged.compat.SableFrames;
import com.fogged.air.AirtightSync;
import com.fogged.compat.IrisCompatibility;
import com.fogged.compat.SableClientCompat;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import static com.fogged.render.ShipRoomGeometry.*;

/**
 * The sealed rooms on Sable ships near the player, in each ship's frame so the surface keeps to its grid
 * however it turns: every room's surface is drawn, and the nearest MAX also get a TILE-block texture of their
 * air columns and a matrix into it (fogged_ships.glsl). Client only, with Sable.
 */
public final class ShipRooms {

    private ShipRooms() {}

    static final boolean SABLE = ModList.get().isLoaded("sable");

    /** The most ship rooms given the exact per-block path at once, nearest first. Must match the shaders' loop bound. */
    static final int MAX = 4;
    // Render thread scratch for update, reused every frame.
    static final List<Ship> NEAR = new ArrayList<>();
    static final double TAKEN = Double.POSITIVE_INFINITY; // past any distance, MAX_VALUE included
    static double[] dist = new double[16];
    static final Matrix4d TO_WORLD = new Matrix4d();
    static final Matrix4d TO_SQUARE = new Matrix4d();
    static final Vector3d CORNER = new Vector3d();
    static final Vector3d SUBMERGED_W = new Vector3d(); // submerged and submergedSides, never nested
    /** Edge of each room's square of the texture, in blocks. */
    public static final int TILE = 64;
    static final int REBUILD_TICKS = 20;

    // One ship room in plot coordinates: faces are its air line (x, y, z, neighbour bits, in fours), sides where
    // its air meets murk across a block side (x, y, z, side as SIDES, bits, in fives), bounds its box (max exclusive).
    public record Ship(BlockPos anchor, LongOpenHashSet cells, int ox, int oy, int oz, IntArrayList faces, IntArrayList sides,
            int[] bounds, long first) {}

    /** The four sides a block of air can meet the murk across, round clockwise from north. */
    static final Direction[] SIDES = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };

    static List<Ship> ships = List.of();
    static Object builtFrom;
    static AirtightSync.ClientRoom builtRoom;
    static long builtTime = Long.MIN_VALUE;
    static DynamicTexture texture;
    static final float[] MATS = new float[MAX * 16];
    // Each room's box in the world this frame, camera-relative: min xyz, max xyz (min > max: none).
    static final float[] BOXES = new float[MAX * 6];
    static int count;

    /** Bring the rooms, their texture and this frame's matrices up to date. Render thread. */
    static void update(ClientLevel level, Vec3 cam, float partial) {
        assert cam != null : "update without a camera";
        count = 0;
        if (!SABLE || level == null || !Config.dimensionEnabled(level)) {
            ships = List.of();
            return;
        }
        List<AirtightSync.ClientRoom> nearby = AirtightSync.nearbyShips();
        AirtightSync.ClientRoom room = AirtightSync.clientRoom();
        long time = level.getGameTime();
        if (nearby != builtFrom || room != builtRoom || time - builtTime >= REBUILD_TICKS || time < builtTime) {
            builtFrom = nearby;
            builtRoom = room;
            builtTime = time;
            rebuild(level, nearby, room);
        }
        List<Ship> near = nearest(level, cam, partial);
        if (!sameShips(near, tiled)) {
            tiled = List.copyOf(near);
            buildTiles(tiled);
        }
        for (int i = 0; i < tiled.size(); i++) {
            Ship s = tiled.get(i);
            Matrix4d toWorld = SableClientCompat.plotToWorld(level, s.anchor(), partial, TO_WORLD);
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
            Matrix4d m = TO_SQUARE.translation(-s.ox(), -s.oy(), -s.oz())
                    .mul(toWorld.invert())
                    .translate(cam.x, cam.y, cam.z);
            MATS[at] = (float) m.m00(); MATS[at + 1] = (float) m.m01(); MATS[at + 2] = (float) m.m02(); MATS[at + 3] = (float) m.m03();
            MATS[at + 4] = (float) m.m10(); MATS[at + 5] = (float) m.m11(); MATS[at + 6] = (float) m.m12(); MATS[at + 7] = (float) m.m13();
            MATS[at + 8] = (float) m.m20(); MATS[at + 9] = (float) m.m21(); MATS[at + 10] = (float) m.m22(); MATS[at + 11] = (float) m.m23();
            MATS[at + 12] = (float) m.m30(); MATS[at + 13] = (float) m.m31(); MATS[at + 14] = (float) m.m32(); MATS[at + 15] = (float) m.m33();
        }
    }

    // The nearest MAX ships by the camera's distance to one of their cells, nearest first (ties in list
    // order), into NEAR: these get the squares.
    static List<Ship> nearest(net.minecraft.world.level.Level level, Vec3 cam, float partial) {
        assert level != null && cam != null : "nearest without a level or camera";
        assert ships != null : "no ships";
        int n = ships.size();
        if (dist.length < n) {
            dist = new double[Math.max(n, dist.length * 2)]; // grows to the most ships seen, then reused
        }
        for (int i = 0; i < n; i++) {
            Ship s = ships.get(i);
            Matrix4d m = SableClientCompat.plotToWorld(level, s.anchor(), partial, TO_WORLD);
            long c = s.first();
            dist[i] = m == null ? Double.MAX_VALUE : m.transformPosition(CORNER.set(BlockPos.getX(c) + 0.5,
                    BlockPos.getY(c) + 0.5, BlockPos.getZ(c) + 0.5)).distanceSquared(cam.x, cam.y, cam.z);
        }
        NEAR.clear();
        for (int k = 0; k < Math.min(MAX, n); k++) {
            int best = -1;
            for (int i = 0; i < n; i++) {
                if (dist[i] < TAKEN && (best < 0 || dist[i] < dist[best])) {
                    best = i;
                }
            }
            NEAR.add(ships.get(best));
            dist[best] = TAKEN;
        }
        return NEAR;
    }

    // The box of a room's cells in its plot: x0 y0 z0 x1 y1 z1, the max ends exclusive.
    static int[] bounds(LongOpenHashSet cells) {
        assert cells != null : "bounds of nothing";
        assert !cells.isEmpty() : "bounds of an empty room";
        int[] b = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE,
                Integer.MIN_VALUE };
        for (LongIterator it = cells.iterator(); it.hasNext();) {
            long c = it.nextLong();
            b[0] = Math.min(b[0], BlockPos.getX(c));
            b[1] = Math.min(b[1], BlockPos.getY(c));
            b[2] = Math.min(b[2], BlockPos.getZ(c));
            b[3] = Math.max(b[3], BlockPos.getX(c) + 1);
            b[4] = Math.max(b[4], BlockPos.getY(c) + 1);
            b[5] = Math.max(b[5], BlockPos.getZ(c) + 1);
        }
        return b;
    }

    // The world box around a room's cells as its ship stands now, camera-relative, into BOXES at `at`.
    static void box(Ship s, Matrix4d toWorld, Vec3 cam, int at) {
        assert s != null && cam != null : "box without a ship";
        assert at >= 0 && at + 3 <= BOXES.length : "box slot " + at;
        if (toWorld == null) {
            java.util.Arrays.fill(BOXES, at, at + 3, 1.0F);
            java.util.Arrays.fill(BOXES, at + 3, at + 6, 0.0F);
            return;
        }
        int[] b = s.bounds();
        double lx = Double.MAX_VALUE, ly = Double.MAX_VALUE, lz = Double.MAX_VALUE;
        double hx = -Double.MAX_VALUE, hy = -Double.MAX_VALUE, hz = -Double.MAX_VALUE;
        Vector3d v = CORNER;
        for (int k = 0; k < 8; k++) {
            toWorld.transformPosition((k & 1) == 0 ? b[0] : b[3], (k & 2) == 0 ? b[1] : b[4], (k & 4) == 0 ? b[2] : b[5], v);
            lx = Math.min(lx, v.x); ly = Math.min(ly, v.y); lz = Math.min(lz, v.z);
            hx = Math.max(hx, v.x); hy = Math.max(hy, v.y); hz = Math.max(hz, v.z);
        }
        BOXES[at] = (float) (lx - cam.x);
        BOXES[at + 1] = (float) (ly - cam.y);
        BOXES[at + 2] = (float) (lz - cam.z);
        BOXES[at + 3] = (float) (hx - cam.x);
        BOXES[at + 4] = (float) (hy - cam.y);
        BOXES[at + 5] = (float) (hz - cam.z);
    }

    static void rebuild(ClientLevel level, List<AirtightSync.ClientRoom> nearby, AirtightSync.ClientRoom room) {
        assert level != null && nearby != null && room != null : "rebuild without rooms";
        List<AirtightSync.ClientRoom> all = new ArrayList<>(nearby);
        if (room.plot() && !room.cells().isEmpty()
                && !hasAnchor(all, room.anchor())) {
            all.add(0, room); // the one the player is in comes first, should there be too many
        }
        List<Ship> out = new ArrayList<>();
        for (AirtightSync.ClientRoom r : all) {
            if (r.cells().isEmpty()) {
                continue;
            }
            // Where the server says its textures start (worked out from its held air), else its lowest corner.
            int ox = Integer.MAX_VALUE, oy = Integer.MAX_VALUE, oz = Integer.MAX_VALUE;
            if (r.origin() != null) {
                ox = r.origin().getX();
                oy = r.origin().getY();
                oz = r.origin().getZ();
            } else {
                for (it.unimi.dsi.fastutil.longs.LongIterator cIt = r.cells().iterator(); cIt.hasNext();) {
                    long c = cIt.nextLong();
                    ox = Math.min(ox, BlockPos.getX(c));
                    oy = Math.min(oy, BlockPos.getY(c));
                    oz = Math.min(oz, BlockPos.getZ(c));
                }
            }
            // The other frames about the room -- other ships, the world -- as its fill met them: where
            // the step out of its air runs into one of their walls, that wall is the room's edge, not
            // the murk. The fill left those cells out of the air (AirFill), and this frame has nothing
            // in them, so without this the room took them for open murk and stood a sheet of fog on
            // its own grid against a wall another ship holds at a slant.
            AirFill.Others others = r.cells().isEmpty() ? null : SableFrames.frames(level,
                    List.of(new AirFill.Seed(BlockPos.of(r.cells().iterator().nextLong()), Direction.UP)),
                    r.cells().size() + 8);
            IntArrayList faces = faces(level, r.cells(), others);
            IntArrayList sides = sides(level, r.cells(), others);
            steps(faces, sides);
            out.add(new Ship(r.anchor(), r.cells(), ox, oy, oz, faces, sides, bounds(r.cells()),
                    r.cells().iterator().nextLong()));
        }
        ships = List.copyOf(out);
        tiled = null; // new rooms: their squares are drawn afresh for whichever are nearest
    }

    // Whether two lists hold the same rooms in the same order, by identity: a room's record compares its
    // every cell otherwise, every frame.
    static boolean sameShips(List<Ship> a, List<Ship> b) {
        if (b == null || a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) {
                return false;
            }
        }
        return true;
    }

    // The ship rooms with a square of the textures, in the order of their squares.
    static List<Ship> tiled;

    // Each of these rooms' columns and every block of its air into its square of the textures.
    static void buildTiles(List<Ship> ships) {
        if (texture == null) {
            texture = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, TILE * MAX, TILE, false));
            texture.setFilter(false, false);
            RenderSystem.bindTexture(texture.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        NativeImage img = texture.getPixels();
        img.fillRect(0, 0, TILE * MAX, TILE, 0);
        for (int i = 0; i < ships.size(); i++) {
            Ship s = ships.get(i);
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = s.cells().iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                int x = BlockPos.getX(c) - s.ox();
                int z = BlockPos.getZ(c) - s.oz();
                int y = BlockPos.getY(c) - s.oy() + 1; // 0 is "no air in this column"
                if (x < 0 || z < 0 || y < 1 || x >= TILE || z >= TILE || y > 254) {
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
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = s.cells().iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                int x = BlockPos.getX(c) - s.ox();
                int y = BlockPos.getY(c) - s.oy();
                int z = BlockPos.getZ(c) - s.oz();
                if (x < 0 || y < 0 || z < 0 || x >= TILE || y >= TILE || z >= TILE) {
                    continue;
                }
                MurkAirMask.setBit(bits, i * TILE * 2 + x * 2 + (y >> 5), z, y & 31);
            }
        }
        cells.upload();
    }

    static DynamicTexture cells;

    /** As {@link #apply}, and the rooms' every block of air to Sampler7 (fogged_shipcells.glsl). */
    static void applyCells(ShaderInstance shader) {
        apply(shader);
        RenderSystem.setShaderTexture(7, count > 0 && cells != null ? cells.getId() : 0);
        shader.safeGetUniform("ShipBoxes").set(BOXES);
    }


    /** The ship rooms about, as of the last {@link #update}. */
    public static List<Ship> ships() {
        return ships;
    }

    /** The plot-to-world matrix of {@code ship} this frame, or null when its ship cannot be found. */
    static Matrix4d toWorld(ClientLevel level, Ship ship, float partial, Matrix4d out) {
        return SableClientCompat.plotToWorld(level, ship.anchor(), partial, out);
    }

    /** The world point a plot point of {@code ship} is at, through {@code toWorld}. */
    static Vector3d world(Matrix4d toWorld, double x, double y, double z, Vector3d out) {
        return toWorld.transformPosition(out.set(x, y, z));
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

    static boolean hasAnchor(List<AirtightSync.ClientRoom> rooms, BlockPos anchor) {
        for (AirtightSync.ClientRoom r : rooms) {
            if (r.anchor().equals(anchor)) {
                return true;
            }
        }
        return false;
    }
}
