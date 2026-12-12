package com.fogged.air;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/**
 * One body of air under the murk, pumped or trapped: its space, line and lip, kept by AirPockets. Server
 * thread only.
 */
public final class AirBody {
    final int id;
    /** Every cell of its space: the air's above its line, and the murk's that came in under it. */
    final LongOpenHashSet cells;
    /** Its lowest and highest block of height. */
    final int bottom;
    final int top;
    /** Cells per block of height, from {@link #bottom} up. */
    final int[] area;
    /**
     * Height of the top of its lowest way out into the murk: NaN for a sealed space, and positive
     * infinity for one whose air is all going -- a hole in its roof, or open to the air.
     */
    final double lip;
    /** Whether its cells are in a Sable ship's plot rather than the world. */
    final boolean plot;
    /** Whether another frame helps wall it in, so it changes without a block change of its own. */
    final boolean foreign;
    /** From inside to the way out, the cells the air takes leaving; empty for none. */
    final long[] leakPath;
    /** One of its cells: where a ship's body is looked up from. */
    final BlockPos anchor;
    /** The air in it: in blocks of room at the surface's pressure; for a sealed one, the room it takes. */
    double air;
    /** Height of its air line: air above, murk below. */
    double line;
    /** The murk's top over it, in its own frame, as it was last squeezed by (NaN: not yet). */
    double pressedBy = Double.NaN;
    /** Every open face of its space onto what is not its space, as pairs: the height of its cell and of the one it opens onto. Null until it leaks. */
    int[] holeY;
    final it.unimi.dsi.fastutil.longs.LongArrayList holeTo = new it.unimi.dsi.fastutil.longs.LongArrayList();

    AirBody(int id, LongOpenHashSet cells, double lip, double air, boolean plot, boolean foreign, long[] leakPath) {
        assert cells != null && !cells.isEmpty() : "a body of no cells";
        assert air >= 0.0 && Double.isFinite(air) : "air " + air;
        this.id = id;
        this.cells = cells;
        this.lip = lip;
        this.air = air;
        this.plot = plot;
        this.foreign = foreign;
        this.leakPath = leakPath;
        int lo = Integer.MAX_VALUE;
        int hi = Integer.MIN_VALUE;
        long any = 0L;
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            int y = BlockPos.getY(c);
            if (y < lo) {
                lo = y;
                any = c;
            }
            hi = Math.max(hi, y);
        }
        bottom = lo;
        top = hi;
        anchor = BlockPos.of(any);
        area = new int[hi - lo + 1];
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            area[BlockPos.getY(c) - lo]++;
        }
        line = top + 1.0;
    }

    /** The room its air takes up now. */
    public double airVolume() {
        return volumeAbove(line);
    }

    /** Whether the space has no way out at all: its air cannot be squeezed. */
    public boolean sealed() {
        return Double.isNaN(lip);
    }

    /** Whether all its air is going: it is open in its roof, or to the air. */
    public boolean drains() {
        return lip == Double.POSITIVE_INFINITY;
    }

    /** Whether air is leaving it now: its air reaches below its way out. */
    public boolean leaking() {
        return drains() || (!sealed() && line < lip - 1.0E-6);
    }

    public int id() {
        return id;
    }

    public double line() {
        return line;
    }

    public double lip() {
        return lip;
    }

    public double air() {
        return air;
    }

    public boolean plot() {
        return plot;
    }

    public BlockPos anchor() {
        return anchor;
    }

    public long[] leakPath() {
        return leakPath;
    }

    public LongOpenHashSet cells() {
        return cells;
    }

    /** The cells its air reaches into, the layer its line runs through included. */
    public long[] airCells() {
        int lowest = Mth.floor(line);
        LongArrayList out = new LongArrayList();
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            if (BlockPos.getY(c) >= lowest) {
                out.add(c);
            }
        }
        return out.toLongArray();
    }

    /** Blocks of room over height {@code y}, a part layer counting its part. */
    double volumeAbove(double y) {
        double v = 0.0;
        for (int i = 0; i < area.length; i++) {
            double layer = bottom + i;
            v += area[i] * Mth.clamp(layer + 1.0 - y, 0.0, 1.0);
        }
        return v;
    }

    /** The room its air takes up now, as a share of all of it: 1 full, less squeezed or not yet pumped. */
    public double fullness() {
        double room = volumeAbove(bottom);
        return room <= 0.0 ? 0.0 : Math.min(1.0, volumeAbove(line) / room);
    }

    /** Whether the height {@code y} in one of its cells is in its air. */
    public boolean airAt(double y) {
        return y > line;
    }
}
