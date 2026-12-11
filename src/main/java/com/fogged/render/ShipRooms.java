package com.fogged.render;

import com.fogged.Config;
import com.fogged.air.AirFill;
import com.fogged.compat.SableCompatibility;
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
 * below -- the same as {@link MurkColumns} and {@link RoomSurfaces} do for rooms in the world, but in
 * the ship's own frame, so both keep to the ship's block grid however it is turned.
 *
 * <p>The cells come from the server ({@link AirtightSync.NearbyShipRooms}, and the room the player
 * stands in) in each ship's plot, and do not change as the ship moves: what does is the ship's pose,
 * taken afresh every frame. Every room's surface is drawn, however many; the nearest {@link #MAX} to the
 * camera also get a {@link #TILE}-block square of one texture, for the exact per-block paths (the rest
 * of their air the murk and the surface take from {@link ShipPeel}, which has no limit), a texel per plot column holding the lowest and highest block of air in it; and a matrix taking
 * a camera-relative point in the world into that square. The shaders read both (fogged_ships.glsl).
 *
 * <p>Client only, and only with Sable loaded.
 */
public final class ShipRooms {

    private ShipRooms() {}

    private static final boolean SABLE = ModList.get().isLoaded("sable");

    /** The most ship rooms given the exact per-block path at once, nearest first. Must match the shaders' loop bound. */
    static final int MAX = 4;
    /** Edge of each room's square of the texture, in blocks. */
    public static final int TILE = 64;
    private static final int REBUILD_TICKS = 20;

    // One ship room: its compressor (which finds its plot), its cells, where its square starts in the
    // plot, and the faces of its air line (x, y, z, neighbour bits, in fours, in plot coordinates).
    // And its sides: where its air meets open murk across a block's side, as a room whose floor opens
    // at two heights does at the step between them (x, y, z, the side as SIDES, neighbour bits, in fives).
    public record Ship(BlockPos anchor, LongOpenHashSet cells, int ox, int oy, int oz, IntArrayList faces, IntArrayList sides) {}

    /** The four sides a block of air can meet the murk across, round clockwise from north. */
    static final Direction[] SIDES = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };

    private static List<Ship> ships = List.of();
    private static Object builtFrom;
    private static AirtightSync.ClientRoom builtRoom;
    private static long builtTime = Long.MIN_VALUE;
    private static DynamicTexture texture;
    private static final float[] MATS = new float[MAX * 16];
    // Each room's box in the world this frame, camera-relative: min xyz, max xyz (min > max: none).
    private static final float[] BOXES = new float[MAX * 6];
    // Per square, a tilted room's level line (levelLine), camera-relative; far below for any other.
    private static final float[] LINES = new float[MAX];
    private static int count;

    /** Bring the rooms, their texture and this frame's matrices up to date. Render thread. */
    static void update(ClientLevel level, Vec3 cam, float partial) {
        count = 0;
        java.util.Arrays.fill(LINES, -1.0e9F);
        if (!SABLE || level == null || !Config.dimensionEnabled(level)) {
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
        // The nearest MAX, by how far the camera is from their box, get the squares.
        List<Ship> near = new ArrayList<>(ships);
        java.util.Map<Ship, Double> dist = new java.util.IdentityHashMap<>();
        for (Ship s : ships) {
            Matrix4d m = SableClientCompat.plotToWorld(level, s.anchor(), partial);
            double d = Double.MAX_VALUE;
            if (m != null && !s.cells().isEmpty()) {
                long c = s.cells().iterator().nextLong();
                Vector3d w = m.transformPosition(new Vector3d(BlockPos.getX(c) + 0.5, BlockPos.getY(c) + 0.5, BlockPos.getZ(c) + 0.5));
                d = w.distanceSquared(cam.x, cam.y, cam.z);
            }
            dist.put(s, d);
        }
        near.sort(java.util.Comparator.comparingDouble(dist::get));
        if (near.size() > MAX) {
            near = new ArrayList<>(near.subList(0, MAX));
        }
        if (!sameShips(near, tiled)) {
            tiled = List.copyOf(near);
            buildTiles(tiled);
        }
        for (int i = 0; i < tiled.size(); i++) {
            Ship s = tiled.get(i);
            Matrix4d toWorld = SableClientCompat.plotToWorld(level, s.anchor(), partial);
            int at = i * 16;
            count = i + 1;
            box(s, toWorld, cam, i * 6);
            LINES[i] = -1.0e9F;
            if (toWorld != null) {
                double surface = com.fogged.murk.MurkField.openSurface(level);
                double line = levelLine(submerged(s.faces(), toWorld, surface), submergedSides(s.sides(), toWorld, surface), toWorld);
                if (!Double.isNaN(line)) {
                    LINES[i] = (float) (line + MurkSurfaces.LIFT - cam.y);
                }
            }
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
                for (long c : r.cells()) {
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
            AirFill.Others others = r.cells().isEmpty() ? null : SableCompatibility.frames(level,
                    List.of(new AirFill.Seed(BlockPos.of(r.cells().iterator().nextLong()), Direction.UP)),
                    r.cells().size() + 8);
            IntArrayList faces = faces(level, r.cells(), others);
            IntArrayList sides = sides(level, r.cells(), others);
            steps(faces, sides);
            out.add(new Ship(r.anchor(), r.cells(), ox, oy, oz, faces, sides));
        }
        ships = List.copyOf(out);
        tiled = null; // new rooms: their squares are drawn afresh for whichever are nearest
    }

    // Whether two lists hold the same rooms in the same order, by identity: a room's record compares its
    // every cell otherwise, every frame.
    private static boolean sameShips(List<Ship> a, List<Ship> b) {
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
    private static List<Ship> tiled;

    // Each of these rooms' columns and every block of its air into its square of the textures.
    private static void buildTiles(List<Ship> ships) {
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
            for (long c : s.cells()) {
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
            for (long c : s.cells()) {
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

    private static DynamicTexture cells;

    /** As {@link #apply}, and the rooms' every block of air to Sampler7 (fogged_shipcells.glsl). */
    static void applyCells(ShaderInstance shader) {
        apply(shader);
        RenderSystem.setShaderTexture(7, count > 0 && cells != null ? cells.getId() : 0);
        shader.safeGetUniform("ShipBoxes").set(BOXES);
        shader.safeGetUniform("ShipLines").set(LINES);
    }


    // The faces of a ship room's air line: the bottom of a block of air with open murk under it, "under"
    // being the plot's own down. As RoomSurfaces does in the world.
    private static IntArrayList faces(ClientLevel level, LongOpenHashSet air, AirFill.Others others) {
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
                    || AirFill.closes(level, under, level.getBlockState(under), Direction.UP)
                    || others != null && others.blocks(at, under)) {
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

    // A ship room's sides: a block of its air with open space across a side, which is not its air -- the
    // murk, where it is under the surface (see submergedSides). Each with which of its two ends, along
    // the side, has no side next to it (bit 8 the left end, bit 2 the right, as localEdgeDist reads
    // them), for the foam.
    private static IntArrayList sides(ClientLevel level, LongOpenHashSet air, AirFill.Others others) {
        IntArrayList out = new IntArrayList();
        LongOpenHashSet[] open = new LongOpenHashSet[4];
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
        for (int d = 0; d < 4; d++) {
            open[d] = new LongOpenHashSet();
            Direction dir = SIDES[d];
            for (long c : air) {
                long n = BlockPos.offset(c, dir);
                if (air.contains(n)) {
                    continue;
                }
                at.set(c);
                next.set(n);
                if (!level.isLoaded(next)
                        || AirFill.closes(level, at, level.getBlockState(at), dir)
                        || AirFill.closes(level, next, level.getBlockState(next), dir.getOpposite())
                        || others != null && others.blocks(at, next)) {
                    continue;
                }
                open[d].add(c);
            }
        }
        for (int d = 0; d < 4; d++) {
            Direction along = SIDES[(d + 1) & 3];
            for (long c : open[d]) {
                int bits = 0;
                if (!open[d].contains(BlockPos.offset(c, along.getOpposite()))) {
                    bits |= 8;
                }
                if (!open[d].contains(BlockPos.offset(c, along))) {
                    bits |= 2;
                }
                out.add(BlockPos.getX(c));
                out.add(BlockPos.getY(c));
                out.add(BlockPos.getZ(c));
                out.add(d);
                out.add(bits);
            }
        }
        return out;
    }

    // Where the surface steps down from one face, over a side, to a lower face -- a room whose floor
    // opens at two heights -- it is one surface bending over the step, not three meeting at edges: the
    // faces and the side are marked where they meet, so no foam rings a wall there, and so the mist's
    // sheets over them follow the step at their own height (FogVapor.roomSheets).
    //   A face: bits 8..11 (north, east, south, west) the edges where it runs out over a step's top,
    //   bits 12..15 those where it runs into a step's foot; their neighbour bit and the two corner bits
    //   by them are cleared.
    //   A side: bit 8 (256) a face over its top, bit 9 (512) a face at its foot.
    private static void steps(IntArrayList faces, IntArrayList sides) {
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap faceAt = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        faceAt.defaultReturnValue(-1);
        for (int i = 0; i < faces.size(); i += 4) {
            faceAt.put(BlockPos.asLong(faces.getInt(i), faces.getInt(i + 1), faces.getInt(i + 2)), i);
        }
        int[][] corners = { {16, 128}, {16, 32}, {32, 64}, {64, 128} }; // by N, E, S, W
        for (int i = 0; i < sides.size(); i += 5) {
            long c = BlockPos.asLong(sides.getInt(i), sides.getInt(i + 1), sides.getInt(i + 2));
            int d = sides.getInt(i + 3);
            Direction dir = SIDES[d];
            int bits = sides.getInt(i + 4);
            // The face over the side's top: above the murk the side holds back, its edge back towards it.
            int over = faceAt.get(BlockPos.offset(BlockPos.offset(c, dir), Direction.UP));
            if (over >= 0) {
                bits |= 256;
                int e = (d + 2) & 3;
                faces.set(over + 3, (faces.getInt(over + 3) & ~(1 << e) & ~corners[e][0] & ~corners[e][1]) | (256 << e));
            }
            // The face at its foot: under the side's own block of air, its edge on the side's side.
            int foot = faceAt.get(c);
            if (foot >= 0) {
                bits |= 512;
                faces.set(foot + 3, (faces.getInt(foot + 3) & ~(1 << d) & ~corners[d][0] & ~corners[d][1]) | (4096 << d));
            }
            sides.set(i + 4, bits);
        }
    }

    /**
     * Where a corner of a side (x, y, z, side d, from {@link #sides}) is in the plot: u along it, from its
     * left end, and v up it, 0..1 each; pushed {@code out} blocks back into the air from the side itself.
     */
    static Vector3d sideCorner(int x, int y, int z, int d, double u, double v, double out, Vector3d dest) {
        Direction n = SIDES[d];
        Direction t = SIDES[(d + 1) & 3];
        double off = 0.5 - out;
        return dest.set(x + 0.5 + n.getStepX() * off + t.getStepX() * (u - 0.5), y + v,
                z + 0.5 + n.getStepZ() * off + t.getStepZ() * (u - 0.5));
    }

    /** The cells round a side, for {@link #sideEnds}. */
    interface SideCells {
        /** Whether the column (x, z) is open: in the room or well the sides stand round. */
        boolean inside(int x, int z);

        /** Whether the column (x, z) has a side d. */
        boolean side(int x, int z, int d);
    }

    /**
     * How far along a side a sheet standing {@code out} off it runs, as {@link #sideCorner}'s u, its start
     * and its end into {@code uv}: straight on where the next column along has the same side, round a
     * corner to meet the next side's sheet -- out by {@code out} where the wall turns away, in by it
     * where it turns in -- so the sheets join at the corners instead of crossing or leaving a gap.
     */
    static void sideEnds(int x, int z, int d, double out, SideCells cells, double[] uv) {
        Direction t = SIDES[(d + 1) & 3];
        for (int s = -1; s <= 1; s += 2) {
            int ex = x + s * t.getStepX(), ez = z + s * t.getStepZ();
            double ext = cells.side(ex, ez, d) ? 0.0 : cells.inside(ex, ez) ? out : -out;
            uv[s < 0 ? 0 : 1] = s < 0 ? -ext : 1.0 + ext;
        }
    }

    /**
     * Where a side (x, z, side d, from {@link #sides}) starts along its own line in the plot, in blocks:
     * its {@link #sideCorner} u adds to it, and the next side along the same line starts one further on,
     * so a pattern laid out along it runs on unbroken from side to side, on the ship's own grid.
     */
    static int sideAlong(int x, int z, int d) {
        Direction t = SIDES[(d + 1) & 3];
        return x * t.getStepX() + z * t.getStepZ() + (t.getStepX() + t.getStepZ() < 0 ? -1 : 0);
    }

    /**
     * A side's place on the ship's grid for the shaders, in 7 bits: where along its line it starts (mod
     * 32) and its row (mod 4). fog_plane.fsh and fog_vapor.fsh lay the falling lines out by it.
     */
    static int sideCode(int x, int y, int z, int d) {
        return ((sideAlong(x, z, d) & 31) << 2) | (y & 3);
    }

    /** Those of a ship room's sides (in fives, from {@link #sides}) the murk is at this frame. */
    static IntArrayList submergedSides(IntArrayList sides, Matrix4d toWorld, double surfaceY) {
        IntArrayList out = new IntArrayList(sides.size());
        Vector3d w = new Vector3d();
        for (int i = 0; i < sides.size(); i += 5) {
            sideCorner(sides.getInt(i), sides.getInt(i + 1), sides.getInt(i + 2), sides.getInt(i + 3), 0.5, 0.5, 0.0, w);
            toWorld.transformPosition(w);
            if (w.y < under(w.x, w.z, surfaceY) && !inWorldAir(w.x, w.y, w.z)) {
                for (int k = 0; k < 5; k++) {
                    out.add(sides.getInt(i + k));
                }
            }
        }
        return out;
    }

    /**
     * Those of a ship room's faces (x, y, z, bits in fours) the murk is over this frame: a ship up out of
     * the murk has no surface in its air, whatever holes it has in its floor.
     */
    static IntArrayList submerged(IntArrayList faces, Matrix4d toWorld, double surfaceY) {
        IntArrayList out = new IntArrayList(faces.size());
        Vector3d w = new Vector3d();
        for (int i = 0; i < faces.size(); i += 4) {
            toWorld.transformPosition(faces.getInt(i) + 0.5, faces.getInt(i + 1), faces.getInt(i + 2) + 0.5, w);
            if (w.y < under(w.x, w.z, surfaceY) && !inWorldAir(w.x, w.y - 0.25, w.z)) {
                for (int k = 0; k < 4; k++) {
                    out.add(faces.getInt(i + k));
                }
            }
        }
        return out;
    }

    // Whether a sealed room of the world holds this point in its air. A ship parked in a pumped room is
    // measured in its own plot, where the fill knows nothing of the room around it: what it holds no air
    // in, it takes for murk, and drew a plane at that line and fog walls at its sides -- inside a room
    // full of air, where there is no murk to have a surface. A face is asked just under itself, where
    // its murk would be; a side at its middle.
    private static boolean inWorldAir(double x, double y, double z) {
        return AirtightView.worldRoomAirAt(new net.minecraft.world.phys.Vec3(x, y, z));
    }

    // The murk's top over the world column at x, z: down a well a fog_clearing block holds open, its floor
    // -- the air in the well is open air, and a ship floating in it is out of the murk -- else the surface.
    private static double under(double x, double z, double surfaceY) {
        int f = ClearWells.floorAt(net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(z));
        return f != Integer.MIN_VALUE && f < surfaceY ? f : surfaceY;
    }

    /** The ship rooms about, as of the last {@link #update}. */
    public static List<Ship> ships() {
        return ships;
    }

    /** The plot-to-world matrix of {@code ship} this frame, or null when its ship cannot be found. */
    static Matrix4d toWorld(ClientLevel level, Ship ship, float partial) {
        return SableClientCompat.plotToWorld(level, ship.anchor(), partial);
    }

    /** The world point a plot point of {@code ship} is at, through {@code toWorld}. */
    /** A ship's up leaning further from the world's than this (cos of ~3 degrees) draws its rooms' air lines level. */
    private static final double LEVEL_COS = 0.9986;

    /**
     * The world height a tilted ship room's air line lies at, or NaN for a ship near enough level that
     * its blocks' faces are the line. A room's air holds above one height of the world (AirFill orders
     * a ship's cells by their world height), so under a tilted ship the murk's top inside it is level,
     * as in a bell -- while the room's faces and sides, on the ship's grid, came out as a staircase
     * whose every step stood as a sheet of murk inside the room. The line is the lowest of the faces'
     * whole-block world heights (their centres', as the fill takes them), where an untilted room's
     * faces lie. {@code faces} in fours, {@code sides} in fives, either may be empty.
     */
    static double levelLine(IntArrayList faces, IntArrayList sides, Matrix4d toWorld) {
        Vector3d up = toWorld.transformDirection(new Vector3d(0.0, 1.0, 0.0)).normalize();
        if (up.y >= LEVEL_COS || faces.isEmpty() && sides.isEmpty()) {
            return Double.NaN;
        }
        double line = Double.POSITIVE_INFINITY;
        Vector3d w = new Vector3d();
        for (int i = 0; i < faces.size(); i += 4) {
            toWorld.transformPosition(faces.getInt(i) + 0.5, faces.getInt(i + 1) + 0.5, faces.getInt(i + 2) + 0.5, w);
            line = Math.min(line, Math.floor(w.y));
        }
        for (int i = 0; i < sides.size(); i += 5) {
            toWorld.transformPosition(sides.getInt(i) + 0.5, sides.getInt(i + 1) + 0.5, sides.getInt(i + 2) + 0.5, w);
            line = Math.min(line, Math.floor(w.y));
        }
        return line;
    }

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
