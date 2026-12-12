package com.fogged.render;

import com.fogged.murk.MurkField;
import com.mojang.blaze3d.vertex.BufferBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import static com.fogged.render.FogVapor.*;
import static com.fogged.render.VaporWellSheets.*;
import static com.fogged.render.VaporPackPass.*;

/** The vapour sheets in sealed rooms and on Sable ships: open-room sheets, ship sides and faces where air meets murk. */
final class VaporShipSheets {
    private VaporShipSheets() {
    }

    // The same sheets over rooms' and ship rooms' surfaces, so their mist stands as high as the open murk's.
    // Color.g says whose a sheet is (1 a room, 0.75 a ship's lying, 0.6 a ship's standing), Color.b its wall edges.
    static void roomSheets(BufferBuilder bb, Vec3 cam, int sheets, double spacing, float va, float partial) {
        Minecraft mc = Minecraft.getInstance();
        for (RoomSurfaces.Surface surface : RoomSurfaces.surfaces(mc.level)) {
            double line = surface.y();
            it.unimi.dsi.fastutil.ints.IntArrayList faces = surface.faces();
            it.unimi.dsi.fastutil.ints.IntArrayList ceilings = surface.ceilings();
            for (int i = 0; i < sheets; i++) {
                float a = va * 0.5F * (float) Math.pow(0.55, i);
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                double wy = line + 0.3 + (i + 1) * spacing;
                float y = (float) (wy - cam.y);
                for (int f = 0, k = 0; f < faces.size(); f += 3, k++) {
                    if (wy > ceilings.getInt(k) - 0.02) {
                        continue;
                    }
                    float x0 = (float) (faces.getInt(f) - cam.x);
                    float z0 = (float) (faces.getInt(f + 1) - cam.z);
                    float bits = faces.getInt(f + 2) / 255.0F;
                    for (float[] c : CORNERS) {
                        bb.addVertex(x0 + c[0], y, z0 + c[1]).setUv(c[0], c[1]).setColor(threshold, 1.0F, bits, a);
                    }
                }
            }
        }
        double surfaceY = MurkField.openSurface(mc.level);
        org.joml.Vector3d w = new org.joml.Vector3d();
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            if (ship.faces().isEmpty() && ship.sides().isEmpty()) {
                continue;
            }
            org.joml.Matrix4d toWorld = ShipRooms.toWorld(mc.level, ship, partial, SHIP_TO_WORLD);
            if (toWorld == null) {
                continue;
            }
            // Each sheet of the mist is the surface lifted by its height off it, step and all: over a
            // lower face it stops that far short of the side, over an upper face it runs that far out
            // past the step's top, and standing off the side that far back into the air it climbs from
            // the lower face's sheet to the upper one's -- so the three meet edge to edge instead of
            // running through each other. (ShipRoomGeometry.steps marks where the faces and sides meet.)
            it.unimi.dsi.fastutil.ints.IntArrayList sides = ShipRoomGeometry.submergedSides(ship.sides(), toWorld, surfaceY, SHIP_SIDES);
            shipSideSheets(bb, cam, ship, toWorld, sides, sheets, spacing, va, w);
            shipFaceSheets(bb, cam, ship, toWorld, ShipRoomGeometry.submerged(ship.faces(), toWorld, surfaceY, SHIP_FACES),
                    sheets, spacing, va, w);
        }
    }

    // A ship's sides, per direction (north, east, south west) as cells: all of them, or only the feet of
    // steps (bit 512).
    static it.unimi.dsi.fastutil.longs.LongOpenHashSet[] sideSets(ShipRooms.Ship ship, boolean feetOnly) {
        assert ship != null : "sides of no ship";
        assert ship.sides().size() % 5 == 0 : "sides come in fives";
        it.unimi.dsi.fastutil.longs.LongOpenHashSet[] sets = new it.unimi.dsi.fastutil.longs.LongOpenHashSet[4];
        for (int k = 0; k < 4; k++) {
            sets[k] = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        }
        it.unimi.dsi.fastutil.ints.IntArrayList all = ship.sides();
        for (int f = 0; f < all.size(); f += 5) {
            if (!feetOnly || (all.getInt(f + 4) & 512) != 0) {
                sets[all.getInt(f + 3)].add(net.minecraft.core.BlockPos.asLong(all.getInt(f), all.getInt(f + 1), all.getInt(f + 2)));
            }
        }
        return sets;
    }

    // How many of a ship room's cells run on from `cell` towards `way` (not counting it), 15 at most.
    static int airRun(ShipRooms.Ship ship, long cell, net.minecraft.core.Direction way) {
        int n = 0;
        long at = net.minecraft.core.BlockPos.offset(cell, way);
        for (; n < 15 && ship.cells().contains(at); n++) {
            at = net.minecraft.core.BlockPos.offset(at, way);
        }
        return n;
    }

    // A ship room's cells and sides on one row, as ShipRoomGeometry.sideEnds asks after them.
    static ShipRoomGeometry.SideCells sideCells(ShipRooms.Ship ship, it.unimi.dsi.fastutil.longs.LongOpenHashSet[] has, int row) {
        return ROW.set(ship, has, row);
    }

    static final class RowCells implements ShipRoomGeometry.SideCells {
        private ShipRooms.Ship ship;
        private it.unimi.dsi.fastutil.longs.LongOpenHashSet[] has;
        private int row;

        RowCells set(ShipRooms.Ship ship, it.unimi.dsi.fastutil.longs.LongOpenHashSet[] has, int row) {
            this.ship = ship;
            this.has = has;
            this.row = row;
            return this;
        }

        @Override
        public boolean inside(int cx, int cz) {
            return ship.cells().contains(net.minecraft.core.BlockPos.asLong(cx, row, cz));
        }

        @Override
        public boolean side(int cx, int cz, int cd) {
            return has[cd].contains(net.minecraft.core.BlockPos.asLong(cx, row, cz));
        }
    }

    // A ship room's standing sheets, off its submerged sides.
    static void shipSideSheets(BufferBuilder bb, Vec3 cam, ShipRooms.Ship ship, org.joml.Matrix4d toWorld,
            it.unimi.dsi.fastutil.ints.IntArrayList sides, int sheets, double spacing, float va, org.joml.Vector3d w) {
        // Which sides there are, for where each sheet's ends meet its neighbours' (ShipRoomGeometry.sideEnds).
        it.unimi.dsi.fastutil.longs.LongOpenHashSet[] has = sideSets(ship, false);
        double[] span = new double[2];
        // Standing sheets, drawn as the fog falling down over the step (fog_vapor.fsh), and lighter than
        // the lying ones: from the room they are seen face-on, through all of them at once. Each runs
        // round the corners to meet the next side's, so none is thinned to its ends (bits 0).
        for (int f = 0; f < sides.size(); f += 5) {
            int x = sides.getInt(f), sy = sides.getInt(f + 1), z = sides.getInt(f + 2), d = sides.getInt(f + 3);
            int sideBits = sides.getInt(f + 4);
            float bits = 0.0F;
            ShipRoomGeometry.SideCells around = sideCells(ship, has, sy);
            // How far the air runs back from the side, and up over it, a step's height at most.
            int depth = 1 + airRun(ship, net.minecraft.core.BlockPos.asLong(x, sy, z), ShipRooms.SIDES[d].getOpposite());
            int top = sy + 1 + airRun(ship, net.minecraft.core.BlockPos.asLong(x, sy, z), net.minecraft.core.Direction.UP);
            for (int i = 0; i < sheets; i++) {
                double out = 0.3 + (i + 1) * spacing;
                if (out > depth - 0.02) {
                    break;
                }
                double v0 = (sideBits & 512) != 0 ? px(out) : 0.0;
                // Under a step's top (256) it stops as far below the top as it stands off the side, as the
                // lying sheet over the step stops as far back from the edge as it is lifted: the stack ends on
                // a slope down over the edge, the mist falling over it.
                double v1 = Math.min((sideBits & 256) != 0 ? 1.0 - px(out) : 1.0, top - sy - 0.02);
                if (v1 - v0 < pixel()) {
                    continue; // thinner than a pixel: a sliver off the grid
                }
                float a = va * 0.3F * (float) Math.pow(0.55, i);
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                ShipRoomGeometry.sideEnds(x, z, d, out, around, span);
                if (span[1] - span[0] < 0.02) {
                    continue; // in a corner, under the sheets round it
                }
                for (float[] c : CORNERS) {
                    double v = c[1] == 0.0F ? v0 : v1;
                    double u = c[0] == 0.0F ? span[0] : span[1];
                    ShipRoomGeometry.sideCorner(x, sy, z, d, u, 0.5, out, w);
                    w.y = sy + v;
                    toWorld.transformPosition(w);
                    // UV x: its row times 64, then where along its line, one on so it never goes under 0.
                    bb.addVertex((float) (w.x - cam.x), (float) (w.y - cam.y), (float) (w.z - cam.z))
                            .setUv((sy & 3) * 64 + (ShipRoomGeometry.sideAlong(x, z, d) & 31) + 1.0F + (float) u, (float) (1.0 - v))
                            .setColor(threshold, 0.6F, bits, a); // its place on the ship's grid (fog_vapor.fsh)
                }
            }
        }
    }

    // A ship room's lying sheets, over its submerged faces.
    static void shipFaceSheets(BufferBuilder bb, Vec3 cam, ShipRooms.Ship ship, org.joml.Matrix4d toWorld,
            it.unimi.dsi.fastutil.ints.IntArrayList faces, int sheets, double spacing, float va, org.joml.Vector3d w) {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet[] feet = sideSets(ship, true);
        net.minecraft.core.Direction[] dirs = ShipRooms.SIDES;
        for (int f = 0; f < faces.size(); f += 4) {
            int x = faces.getInt(f), fy = faces.getInt(f + 1), z = faces.getInt(f + 2);
            int faceBits = faces.getInt(f + 3);
            float bits = (faceBits & 255) / 255.0F;
            long cell = net.minecraft.core.BlockPos.asLong(x, fy, z);
            int top = fy + 1 + airRun(ship, cell, net.minecraft.core.Direction.UP);
            for (int i = 0; i < sheets; i++) {
                double lift = 0.3 + (i + 1) * spacing;
                double py = fy + lift;
                if (py > top - 0.02) {
                    break;
                }
                // How far in from each edge (north, east, south, west) the sheet keeps: short of a
                // step's foot this face or the next one along runs into, out past a step's top.
                double[] in = new double[4];
                for (int k = 0; k < 4; k++) {
                    if ((faceBits & (256 << k)) != 0) {
                        in[k] = px(lift); // back from the step's top by its lift (the slope over the edge)
                        continue;
                    }
                    long ahead = cell;
                    for (int n = 0; n < 2; n++) {
                        if (feet[k].contains(ahead)) {
                            in[k] = Math.max(0.0, px(lift - n));
                            break;
                        }
                        ahead = net.minecraft.core.BlockPos.offset(ahead, dirs[k]);
                        if (!ship.cells().contains(ahead)) {
                            break;
                        }
                    }
                }
                double x0 = in[3], x1 = 1.0 - in[1], z0 = in[0], z1 = 1.0 - in[2];
                if (x1 - x0 < pixel() || z1 - z0 < pixel()) {
                    continue;
                }
                float a = va * 0.5F * (float) Math.pow(0.55, i);
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                double[][] corners = { {x0, z0}, {x0, z1}, {x1, z1}, {x1, z0} };
                for (double[] c : corners) {
                    // In doubles: the plot is tens of millions of blocks out (see FogPlaneRenderer.shipFaces).
                    toWorld.transformPosition(x + c[0], py, z + c[1], w);
                    // 0.75: a ship's lying sheet. UV: its block on the ship's grid (x, z mod 4096) times 8,
                    // and 4 on, plus its place in the block -- so the shader lays the mist out on the
                    // ship's blocks, turned with it (fog_vapor.fsh).
                    bb.addVertex((float) (w.x - cam.x), (float) (w.y - cam.y), (float) (w.z - cam.z))
                            .setUv((float) ((x & 4095) * 8 + 4 + c[0]), (float) ((z & 4095) * 8 + 4 + c[1]))
                            .setColor(threshold, 0.75F, bits, a);
                }
            }
        }
    }

}
