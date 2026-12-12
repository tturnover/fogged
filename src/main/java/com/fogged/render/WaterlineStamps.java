package com.fogged.render;

import com.fogged.Config;
import com.fogged.CompatConfig;
import com.fogged.RenderConfig;
import com.fogged.compat.SableCompatibility;
import com.fogged.compat.SableSurfaceSamples;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import static com.fogged.render.WaterlineChamfer.*;
import static com.fogged.render.WaterlineSeeds.*;
import static com.fogged.render.WaterlineMap.*;
import static com.fogged.render.WaterlineRescan.*;
import static com.fogged.render.WaterlineTexture.*;

/** Entities and Sable ships crossing the surface, stamped into the waterline fields each tick and relaxed back out. */
final class WaterlineStamps {
    private WaterlineStamps() {
    }

    /**
     * Stamps what moves (crossing entities and Sable ships) onto a copy of the block field, every tick.
     * Restoring the block field un-stamps what moved off exactly, so only new stamps are relaxed back in.
     */
    static boolean restampDynamic(Level level, int surfaceRow, double surfaceY, double band) {
        assert level != null : "restamp without a level";
        assert band >= 0.0 && Double.isFinite(surfaceY) : "band " + band + " surface " + surfaceY;
        double low = MurkSurfaces.lowestNear(originX + size * 0.5, originZ + size * 0.5, size * 0.5, surfaceY);
        AABB area = new AABB(originX, Math.min(surfaceRow, Mth.floor(low)) - 2.0, originZ, originX + size, surfaceRow + 2.0,
                originZ + size);
        // Measured off the surface itself, not its block row, so the band matches the block seeds'.
        java.util.List<Entity> crossing = CROSSING;
        crossing.clear();
        for (Entity e : level.getEntities((Entity) null, area, e -> true)) {
            if (surfaceGap(e.getBoundingBox(), localSurface(e.getBoundingBox(), surfaceY)) < band) {
                crossing.add(e);
            }
        }
        boolean sable = SABLE && CompatConfig.SABLE_FOAM.getAsBoolean();
        if (crossing.isEmpty() && !sable && !lastStamped) {
            return false; // nothing crossed last tick and nothing crosses now: the field is untouched
        }
        System.arraycopy(blockDist, 0, target, 0, target.length);
        System.arraycopy(blockDistN, 0, targetN, 0, targetN.length);
        java.util.Arrays.fill(targetH, 1.0F);
        stampBoxCount = 0;
        stampOverflow = false;
        float foamWidth = (float) (double) RenderConfig.FOAM_WIDTH.get();
        stampEntities(crossing, surfaceY, band, foamWidth);
        if (sable) {
            ShipStamper ships = SHIPS.reset(foamWidth * cellsPerBlock, surfaceY);
            SableSurfaceSamples.stampSubLevels(level, surfaceY, low, ships, band, originX, originZ, size, cellsPerBlock,
                    ships);
            if (ships.u[0] <= ships.u[2]) {
                addStampBox(ships.u[0], ships.u[1], ships.u[2], ships.u[3]);
            }
        }
        boolean stamped = stampBoxCount > 0 || stampOverflow;
        relaxStamps();
        boolean changed = stamped || lastStamped; // the tick the last one leaves still has to be redrawn
        lastStamped = stamped;
        crossing.clear(); // hold no entities past the tick
        return changed;
    }

    // Each crossing entity's box, seeded at its gap from the surface: straddling it into the crossings
    // (rings and dissolves), merely near it into the band field (rings only).
    static void stampEntities(java.util.List<Entity> crossing, double surfaceY, double band, float foamWidth) {
        assert crossing != null : "no crossing list";
        assert band >= 0.0 && foamWidth >= 0.0F : "band " + band + " foam " + foamWidth;
        final int C = cellsPerBlock;
        for (Entity e : crossing) {
            AABB b = e.getBoundingBox();
            double gap = surfaceGap(b, localSurface(b, surfaceY));
            float seed = gap <= 0.0 ? 0.0F : bandSeedCells(gap, band, foamWidth);
            if (seed < 0.0F) {
                continue;
            }
            int x0 = Mth.floor((b.minX - originX) * C);
            int x1 = Mth.floor((b.maxX - originX) * C);
            int z0 = Mth.floor((b.minZ - originZ) * C);
            int z1 = Mth.floor((b.maxZ - originZ) * C);
            fillCellsMin(gap <= 0.0 ? target : targetN, x0, z0, x1, z1, seed);
            addStampBox(x0, z0, x1, z1);
        }
    }

    // A seed reaches only MAX_DIST blocks, so relaxing that far round each stamp is its whole effect,
    // where re-running the transform over the map would cost cells^2 a tick.
    static void relaxStamps() {
        assert cellsPerBlock >= 1 : "cells per block " + cellsPerBlock;
        assert target.length == cells * cells && targetN.length == cells * cells : "stamp fields are not the map's size";
        if (stampOverflow) {
            chamferDistance(target);
            chamferDistance(targetN);
            return;
        }
        int reach = Mth.ceil(MAX_DIST) * cellsPerBlock;
        for (int i = 0; i < stampBoxCount; i++) {
            int b = i * 4;
            chamferRegion(target, stampBoxes[b] - reach, stampBoxes[b + 1] - reach,
                    stampBoxes[b + 2] + reach, stampBoxes[b + 3] + reach);
            chamferRegion(targetN, stampBoxes[b] - reach, stampBoxes[b + 1] - reach,
                    stampBoxes[b + 2] + reach, stampBoxes[b + 3] + reach);
        }
    }

    // Also the surface height Sable asks after over each column (the open surface or a well's floor).
    static final class ShipStamper implements SableSurfaceSamples.CellStamper, java.util.function.DoubleBinaryOperator {
        final int[] u = new int[4];
        private float ringWidth;
        private double surfaceY;
        private final int[] box = new int[4];
        private int footprint;

        ShipStamper reset(float ringWidth, double surfaceY) {
            this.ringWidth = ringWidth;
            this.surfaceY = surfaceY;
            u[0] = u[1] = Integer.MAX_VALUE;
            u[2] = u[3] = Integer.MIN_VALUE;
            return this;
        }

        @Override
        public double applyAsDouble(double wx, double wz) {
            return MurkSurfaces.at(wx, wz, surfaceY, surfaceY);
        }

        @Override
        public void beginShip(int x0, int z0, int x1, int z1) {
            box[0] = x0;
            box[1] = z0;
            box[2] = x1;
            box[3] = z1;
            footprint = 0;
            int m = Mth.ceil(MAX_DIST) * cellsPerBlock + 2;
            fillBox(shipDist, x0 - m, z0 - m, x1 + m, z1 + m, Float.MAX_VALUE / 4.0F);
        }

        @Override
        public void endShip() {
            assert box[0] <= box[2] + 1 && box[1] <= box[3] + 1 : "ship box turned inside out";
            // The hole its rooms hold open in the murk is part of what it clears.
            for (int cz = box[1]; cz <= box[3]; cz++) {
                for (int cx = box[0]; cx <= box[2]; cx++) {
                    int i = cz * cells + cx;
                    if (shipDist[i] > 0.0F && MurkSurfaces.shipRoomOver(originX + Math.floorDiv(cx, cellsPerBlock),
                            originZ + Math.floorDiv(cz, cellsPerBlock))) {
                        shipDist[i] = 0.0F;
                        footprint++;
                    }
                }
            }
            if (footprint == 0) {
                return;
            }
            float bandCells = shipBand(footprint / (float) (cellsPerBlock * cellsPerBlock)) * cellsPerBlock;
            int m = Mth.ceil(bandCells) + 1;
            chamferRegion(shipDist, box[0] - m, box[1] - m, box[2] + m, box[3] + m);
            for (int cz = Math.max(0, box[1] - m); cz <= Math.min(cells - 1, box[3] + m); cz++) {
                for (int cx = Math.max(0, box[0] - m); cx <= Math.min(cells - 1, box[2] + m); cx++) {
                    int i = cz * cells + cx;
                    targetH[i] = Math.min(targetH[i], Math.min(1.0F, shipDist[i] / bandCells));
                }
            }
            addStampBox(box[0] - m, box[1] - m, box[2] + m, box[3] + m);
        }

        @Override
        public void stamp(int cellX, int cellZ, float weight) {
            assert weight >= 0.0F : "negative stamp weight";
            if (MurkSurfaces.shipRoomOver(originX + Math.floorDiv(cellX, cellsPerBlock), originZ + Math.floorDiv(cellZ, cellsPerBlock))) {
                return; // its room's air meets the murk here, not its hull (MurkSurfaces)
            }
            // Seeded at its distance like blocks are: a hull meeting the surface into the crossings, one only
            // near it further along the ramp, into the band field.
            float seed = (1.0F - weight) * ringWidth;
            float[] field = weight >= 1.0F ? target : targetN;
            int i = cellZ * cells + cellX;
            if (seed < field[i]) {
                field[i] = seed;
            }
            if (weight >= 1.0F && shipDist[i] > 0.0F) {
                shipDist[i] = 0.0F;
                footprint++;
            }
            u[0] = Math.min(u[0], cellX);
            u[1] = Math.min(u[1], cellZ);
            u[2] = Math.max(u[2], cellX);
            u[3] = Math.max(u[3], cellZ);
        }
    }

    /**
     * How wide the band the vapour thins across about a ship is, in blocks, for a footprint of
     * {@code areaBlocks} square blocks: half the side of a square that size, from a block and a half for
     * a rowing boat to MAX_DIST less half a block for anything big.
     */
    static float shipBand(float areaBlocks) {
        return Mth.clamp(0.5F * (float) Math.sqrt(areaBlocks), 1.5F, MAX_DIST - 0.5F);
    }

    // Remember one stamped box, or give up on tracking them and chamfer the whole field instead.
    static void addStampBox(int x0, int z0, int x1, int z1) {
        if (stampOverflow) {
            return;
        }
        if (stampBoxCount == MAX_STAMP_BOXES) {
            stampOverflow = true;
            return;
        }
        int b = stampBoxCount++ * 4;
        stampBoxes[b] = x0;
        stampBoxes[b + 1] = z0;
        stampBoxes[b + 2] = x1;
        stampBoxes[b + 3] = z1;
    }

}
