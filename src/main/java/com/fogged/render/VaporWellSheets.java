package com.fogged.render;

import com.mojang.blaze3d.vertex.BufferBuilder;
import net.minecraft.world.phys.Vec3;
import static com.fogged.render.VaporShipSheets.*;
import static com.fogged.render.FogVapor.*;
import static com.fogged.render.VaporPackPass.*;

/** The vapour sheets lining a clear well: its floor and its sides, snapped to the texture's pixels. */
final class VaporWellSheets {
    private VaporWellSheets() {
    }

    // The mist in the wells fog_clearing blocks hold open (ClearWells), drawn as a ship room's is: lying
    // over the well's floor, kept as far short of its sides as it is lifted, and standing that far off
    // its sides, from that far up the floor to that far over the open surface, where the open mist runs
    // that far in over the well to meet it (fog_vapor.fsh).
    static void wellSheets(BufferBuilder bb, Vec3 cam, int sheets, double spacing, float va) {
        assert bb != null && cam != null : "well sheets without a buffer";
        assert sheets >= 0 && spacing > 0.0 : "sheets " + sheets + " spacing " + spacing;
        double surface = ClearWells.surface();
        org.joml.Vector3d w = new org.joml.Vector3d();
        double[] span = new double[2];
        double[] runs = new double[64];
        for (ClearWells.Well well : ClearWells.wells()) {
            int fy = well.floor();
            boolean floored = fy > cam.y - 4096.0;
            for (int i = 0; i < sheets; i++) {
                double lift = 0.3 + (i + 1) * spacing;
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                if (floored && fy + lift < surface) {
                    wellFloorSheet(bb, cam, well, fy, lift, threshold, va * 0.5F * (float) Math.pow(0.55, i));
                }
                // Standing off the sides, each up to what it rises to: the open surface or a shallower floor.
                double v0 = floored ? fy + lift : surface - 4096.0;
                wellSideSheet(bb, cam, well, surface, v0, lift, threshold, va * 0.3F * (float) Math.pow(0.55, i),
                        w, span, runs);
            }
        }
    }

    // One of a well's lying sheets, `lift` over its floor at `fy`: over each block of floor (rim) and
    // the strips between.
    static void wellFloorSheet(BufferBuilder bb, Vec3 cam, ClearWells.Well well, int fy, double lift,
            float threshold, float a) {
        float y = (float) (fy + lift - cam.y);
        it.unimi.dsi.fastutil.ints.IntArrayList rim = well.rim();
        for (int f = 0; f < rim.size(); f += 7) {
            // How far in from each edge (north, east, south, west): short of a side by the lift,
            // less the blocks of floor between it and the side.
            double[] in = new double[4];
            for (int k = 0; k < 4; k++) {
                int ahead = rim.getInt(f + 2 + k);
                // Where the floor drops to a deeper one, back from the edge by the lift: with the
                // deeper floor's sheets stopping as far under it as they stand off its side, the
                // stack ends on a slope down over the edge.
                in[k] = px(ahead < 0 ? Math.min(lift, 0.98) : Math.max(0.0, lift - ahead));
            }
            double x0 = in[3], x1 = 1.0 - in[1], z0 = in[0], z1 = 1.0 - in[2];
            if (x1 - x0 < pixel() || z1 - z0 < pixel()) {
                continue;
            }
            float bits = (rim.getInt(f + 6) & 255) / 255.0F;
            float bx = (float) (rim.getInt(f) - cam.x), bz = (float) (rim.getInt(f + 1) - cam.z);
            double[][] corners = { {x0, z0}, {x0, z1}, {x1, z1}, {x1, z0} };
            for (double[] c : corners) {
                bb.addVertex(bx + (float) c[0], y, bz + (float) c[1]).setUv((float) c[0], (float) c[1])
                        .setColor(threshold, 0.8F, bits, a);
            }
        }
        it.unimi.dsi.fastutil.ints.IntArrayList strips = well.strips();
        for (int f = 0; f < strips.size(); f += 3) {
            float x0 = (float) (strips.getInt(f) - cam.x), x1 = (float) (strips.getInt(f + 1) - cam.x);
            float z0 = (float) (strips.getInt(f + 2) - cam.z);
            bb.addVertex(x0, y, z0).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
            bb.addVertex(x0, y, z0 + 1.0F).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
            bb.addVertex(x1, y, z0 + 1.0F).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
            bb.addVertex(x1, y, z0).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
        }
    }

    // One of a well's standing sheets, `lift` off its sides, from `v0` up; w, span and runs are scratch.
    static void wellSideSheet(BufferBuilder bb, Vec3 cam, ClearWells.Well well, double surface, double v0,
            double lift, float threshold, float a, org.joml.Vector3d w, double[] span, double[] runs) {
        it.unimi.dsi.fastutil.ints.IntArrayList sides = well.sides();
        for (int f = 0; f < sides.size(); f += 4) {
            int x = sides.getInt(f), z = sides.getInt(f + 1), d = sides.getInt(f + 2), to = sides.getInt(f + 3);
            // As far under what it rises to as it stands off the side (the slope over the edge).
            double v1 = (to == ClearWells.OPEN ? surface : Math.min(to, surface)) - px(lift);
            if (v1 - v0 < pixel()) {
                continue;
            }
            float bits = 0.0F;
            ShipRoomGeometry.sideEnds(x, z, d, lift, wellCells(well), span);
            if (span[1] - span[0] < 0.02) {
                continue; // in a corner, under the sheets round it
            }
            // Only where the murk stands behind its side: not across a room's or a pocket's air.
            net.minecraft.core.Direction n = ShipRooms.SIDES[d];
            int count = MurkSurfaces.murkRuns(x + n.getStepX(), z + n.getStepZ(), v0, v1, runs);
            for (int r = 0; r < count; r++) {
                if (runs[2 * r + 1] - runs[2 * r] < pixel()) {
                    continue;
                }
                for (float[] c : CORNERS) {
                    double v = c[1] == 0.0F ? runs[2 * r] : runs[2 * r + 1];
                    ShipRoomGeometry.sideCorner(x, 0, z, d, c[0] == 0.0F ? span[0] : span[1], 0.5, lift, w);
                    bb.addVertex((float) (w.x - cam.x), (float) (v - cam.y), (float) (w.z - cam.z))
                            // UV: blocks down from its top (the roll over the edge), and how far down it.
                            .setUv((float) (v1 - v), (float) ((v1 - v) / (v1 - v0))).setColor(threshold, 0.65F, bits, a); // a well's: on the world's grid
                }
            }
        }
    }

    // The columns round a well's sides, for where its standing sheets meet at the corners: open where a
    // well holds a floor, and the sides from its list, looked up by column and side.
    static ShipRoomGeometry.SideCells wellCells(ClearWells.Well well) {
        assert well.maxX() >= well.minX() && well.maxZ() >= well.minZ() : "well box turned inside out";
        assert well != null : "cells of no well";
        if (wellCellsFor != well) {
            wellCellsFor = well;
            for (int k = 0; k < 4; k++) {
                wellSides[k].clear();
            }
            for (int f = 0; f < well.sides().size(); f += 4) {
                wellSides[well.sides().getInt(f + 2)].add(net.minecraft.core.BlockPos.asLong(
                        well.sides().getInt(f), 0, well.sides().getInt(f + 1)));
            }
        }
        return WELL_CELLS;
    }

    // The mist's pixel (the foam map's cell): where a sheet is cut short of an edge the cut is snapped to
    // it, so no sheet ends partway into a pixel or shows as a sliver thinner than one.
    static double pixel() {
        return 1.0 / Math.max(1, WaterlineMap.cellsPerBlock());
    }

    static double px(double v) {
        return Math.round(v / pixel()) * pixel();
    }

}
