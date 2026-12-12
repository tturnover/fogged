package com.fogged.render;

import com.fogged.air.AirFill;
import com.fogged.air.AirFillFaces;
import org.joml.Matrix4d;
import org.joml.Vector3d;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import static com.fogged.render.ShipRooms.*;

/** A ship room's faces and sides where its air meets the murk, and their corners in world space. */
final class ShipRoomGeometry {
    private ShipRoomGeometry() {
    }

    // The faces of a ship room's air line: the bottom of a block of air with open murk under it, "under"
    // being the plot's own down. As RoomSurfaces does in the world.
    static IntArrayList faces(ClientLevel level, LongOpenHashSet air, AirFill.Others others) {
        assert level != null && air != null : "faces without air";
        IntArrayList out = new IntArrayList();
        LongOpenHashSet surface = new LongOpenHashSet();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos under = new BlockPos.MutableBlockPos();
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = air.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            long below = BlockPos.offset(c, Direction.DOWN);
            if (air.contains(below)) {
                continue;
            }
            at.set(c);
            under.set(below);
            if (!level.isLoaded(under)
                    || AirFillFaces.closes(level, at, level.getBlockState(at), Direction.DOWN)
                    || AirFillFaces.closes(level, under, level.getBlockState(under), Direction.UP)
                    || others != null && others.blocks(at, under)) {
                continue;
            }
            surface.add(c);
        }
        int[][] around = { {0, -1}, {1, 0}, {0, 1}, {-1, 0}, {1, -1}, {1, 1}, {-1, 1}, {-1, -1} };
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = surface.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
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
    static IntArrayList sides(ClientLevel level, LongOpenHashSet air, AirFill.Others others) {
        assert level != null && air != null : "sides without air";
        IntArrayList out = new IntArrayList();
        LongOpenHashSet[] open = new LongOpenHashSet[4];
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
        for (int d = 0; d < 4; d++) {
            open[d] = new LongOpenHashSet();
            Direction dir = SIDES[d];
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = air.iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                long n = BlockPos.offset(c, dir);
                if (air.contains(n)) {
                    continue;
                }
                at.set(c);
                next.set(n);
                if (!level.isLoaded(next)
                        || AirFillFaces.closes(level, at, level.getBlockState(at), dir)
                        || AirFillFaces.closes(level, next, level.getBlockState(next), dir.getOpposite())
                        || others != null && others.blocks(at, next)) {
                    continue;
                }
                open[d].add(c);
            }
        }
        for (int d = 0; d < 4; d++) {
            Direction along = SIDES[(d + 1) & 3];
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = open[d].iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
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

    // Where the surface steps from one face over a side to a lower face, the pieces are marked as one bending
    // surface, so no foam rings the step and the mist follows it. Face bits 8..11 run over a step's top,
    // 12..15 into its foot (N, E, S, W); side bit 8 has a face over its top, bit 9 at its foot.
    static void steps(IntArrayList faces, IntArrayList sides) {
        assert faces.size() % 4 == 0 : "faces come in fours";
        assert sides.size() % 5 == 0 : "sides come in fives";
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
    static IntArrayList submergedSides(IntArrayList sides, Matrix4d toWorld, double surfaceY, IntArrayList out) {
        assert sides != null && toWorld != null && out != null : "submerged sides of nothing";
        assert sides.size() % 5 == 0 : "sides come in fives";
        out.clear();
        Vector3d w = SUBMERGED_W;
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
    static IntArrayList submerged(IntArrayList faces, Matrix4d toWorld, double surfaceY, IntArrayList out) {
        assert faces != null && toWorld != null && out != null : "submerged faces of nothing";
        assert faces.size() % 4 == 0 : "faces come in fours";
        out.clear();
        Vector3d w = SUBMERGED_W;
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

    // Whether a world room holds this point in its air: a ship parked in a pumped room is measured in its
    // plot, which knows nothing of the room, and drew murk inside it. A face is asked just under itself, a
    // side at its middle.
    static boolean inWorldAir(double x, double y, double z) {
        return AirtightView.worldRoomAirAt(x, y, z);
    }

    // The murk's top over the world column at x, z: down a well a fog_clearing block holds open, its floor
    // -- the air in the well is open air, and a ship floating in it is out of the murk -- else the surface.
    static double under(double x, double z, double surfaceY) {
        int f = ClearWells.floorAt(net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(z));
        return f != Integer.MIN_VALUE && f < surfaceY ? f : surfaceY;
    }

}
