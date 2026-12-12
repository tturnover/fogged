package com.fogged.air;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import static com.fogged.air.AirFill.*;
import static com.fogged.air.AirFillFaces.*;
import static com.fogged.air.AirFillWalk.*;

/** One flood's working state: the height-ordered queue, what it has visited, and the budgets it walks within. */
final class AirFillState {
    private AirFillState() {
    }

    /**
     * The cells waiting to be walked, highest first: one first-in first-out queue per whole block of
     * world height, so cells at one height go in the order they were reached.
     */
    static final class HeightQueue {
        private final Int2ObjectOpenHashMap<LongArrayFIFOQueue> buckets = new Int2ObjectOpenHashMap<>();
        private int top = Integer.MIN_VALUE;
        private int size;
        /** The height of the cell last taken. */
        int level;

        void add(long cell, int level) {
            LongArrayFIFOQueue q = buckets.get(level);
            if (q == null) {
                q = new LongArrayFIFOQueue();
                buckets.put(level, q);
            }
            q.enqueue(cell);
            top = Math.max(top, level);
            size++;
        }

        boolean isEmpty() {
            return size == 0;
        }

        /** The next cell, highest first; call only when not {@link #isEmpty()}. */
        long take() {
            assert !buckets.isEmpty() : "cells counted but no bucket holds them";
            assert size > 0 : "take from an empty height queue";
            // Neighbours differ by a block or two in height, so the gaps are short; the world is never
            // MAX_HEIGHT_SPAN tall, so a cell is always found before the cap.
            for (int gap = 0; gap < MAX_HEIGHT_SPAN; gap++, top--) {
                LongArrayFIFOQueue q = buckets.get(top);
                if (q != null && !q.isEmpty()) {
                    size--;
                    level = top;
                    return q.dequeueLong();
                }
            }
            throw new IllegalStateException("height queue holds " + size + " cells it cannot find");
        }
    }

    /** One fill's working state. */
    static final class Walk {
        final Level level;
        final Others others;
        final double surface;
        final LongArrayList order = new LongArrayList();
        // The cells walked over the murk's surface: clean, so never held, but the room's all the same.
        final LongArrayList clean = new LongArrayList();
        final Long2LongOpenHashMap parent = new Long2LongOpenHashMap();
        final HeightQueue queue = new HeightQueue();
        // The cells the air holds as walked so far, with the height of each.
        final LongArrayList airCells = new LongArrayList();
        final IntArrayList airLevels = new IntArrayList();
        // The air cells the walk climbed back up to after coming down: past a trap, which the air from
        // the top of the space only gets over once its line is down at the trap (see run).
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet pastTrap = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        // Per cell of the murk's top layer the shaft test has seen: 1 open murk, 0 walled in.
        final Long2ByteOpenHashMap surfaceCells = new Long2ByteOpenHashMap();
        boolean foreign;
        boolean vented;
        boolean spilled;
        boolean capped;

        // The fill's budgets (see walk), its counters, and its scratch positions.
        int capacity;
        int aboveBudget;
        int walkLimit;
        java.util.function.LongPredicate tooBig;
        int above;
        int held;
        // Cells held per whole block of height: only a layer and what is over it counts against capacity.
        final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap perLevel = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        int peak = Integer.MIN_VALUE;
        int low = Integer.MAX_VALUE;
        final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();

        Walk(Level level, Others others) {
            this.level = level;
            this.others = others;
            this.surface = Config.dimensionEnabled(level) ? MurkField.openSurface(level) : Double.POSITIVE_INFINITY;
            parent.defaultReturnValue(Long.MIN_VALUE);
            surfaceCells.defaultReturnValue((byte) -1);
        }

        // The murk's top over `pos` in the world (MurkField.surface): down a well a fog_clearing block holds
        // open, the well's floor -- the air in it is open air, as over the surface -- else the surface. A
        // ship's cells where the ship floats.
        double surfaceAt(BlockPos pos) {
            if (surface == Double.POSITIVE_INFINITY) {
                return surface;
            }
            if (others == null) {
                return Math.min(surface, MurkField.surface(level, pos.getX() + 0.5, pos.getZ() + 0.5));
            }
            net.minecraft.world.phys.Vec3 c = others.worldCenter(pos); // a ship's cell: where it floats
            return Math.min(surface, MurkField.surface(level, c.x, c.z));
        }

        double worldY(BlockPos pos) {
            return others == null ? pos.getY() + 0.5 : others.worldY(pos);
        }

        // Half a cell's height in the world: 0.5 in the world's own frame, more on a tilted ship, whose
        // cells stand on a corner. Taken once, from the first cell asked.
        private double halfHeight = Double.NaN;

        // The world height of the lowest point of cell `pos`.
        double lowestY(BlockPos pos) {
            if (Double.isNaN(halfHeight)) {
                double y = worldY(pos);
                halfHeight = others == null ? 0.5 : 0.5 * (Math.abs(worldY(pos.east()) - y)
                        + Math.abs(worldY(pos.above()) - y) + Math.abs(worldY(pos.south()) - y));
            }
            return worldY(pos) - halfHeight;
        }

        int levelOf(BlockPos pos) {
            return Mth.floor(worldY(pos));
        }

        // The height the last airAbove kept above.
        int keptAbove = Integer.MIN_VALUE;

        // The lowest height of the cells held above `level`.
        int floorAbove(int level) {
            int floor = Integer.MAX_VALUE;
            for (int i = 0; i < airLevels.size(); i++) {
                int l = airLevels.getInt(i);
                if (l > level) {
                    floor = Math.min(floor, l);
                }
            }
            return floor;
        }

        // The cells held above `level`, in the order the air reached them.
        LongArrayList airAbove(int level) {
            keptAbove = level;
            LongArrayList out = new LongArrayList();
            for (int i = 0; i < airCells.size(); i++) {
                if (airLevels.getInt(i) > level) {
                    out.add(airCells.getLong(i));
                }
            }
            return out;
        }

        // The air cells over `level` this side of every trap: what a space holds whose way out is past
        // a trap at `level` -- a bell over its mouth, whatever the murk beyond the mouth opens into.
        LongArrayList airAboveTrap(int level) {
            keptAbove = level;
            LongArrayList out = new LongArrayList();
            for (int i = 0; i < airCells.size(); i++) {
                long c = airCells.getLong(i);
                if (airLevels.getInt(i) > level && !pastTrap.contains(c)) {
                    out.add(c);
                }
            }
            return out;
        }
    }

}
