package com.fogged.air;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.saveddata.SavedData;
import static com.fogged.air.AirPocketPressure.*;
import static com.fogged.air.AirPocketSearch.*;
import static com.fogged.air.AirPocketReshape.*;
import static com.fogged.air.AirPockets.*;
import static com.fogged.air.AirPocketMeasure.*;
import static com.fogged.air.AirPocketDebug.*;

/** Air pockets saved with the level, so they survive a restart. */
final class AirPocketsSaved {
    private AirPocketsSaved() {
    }

    /**
     * One dimension's bodies saved with it, back as the level loads, before the scour reaches a room's chunk;
     * lines are worked out again on load.
     */
    static final class Saved extends SavedData {
        private final Dim dim;

        Saved(Dim dim) {
            this.dim = dim;
        }

        static Saved load(Dim dim, CompoundTag tag) {
            assert dim != null && tag != null : "load without data";
            Saved saved = new Saved(dim);
            ListTag list = tag.getList("Pockets", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag t = list.getCompound(i);
                long[] cells = t.getLongArray("Cells");
                if (cells.length == 0) {
                    continue;
                }
                double lip = t.getBoolean("Drains") ? Double.POSITIVE_INFINITY
                        : t.contains("Lip") ? t.getDouble("Lip") : Double.NaN;
                AirBody p = new AirBody(dim.nextId++, new LongOpenHashSet(LongArrayList.wrap(cells)), lip,
                        t.getDouble("Air"), t.getBoolean("Plot"), t.getBoolean("Foreign"), t.getLongArray("Way"));
                if (t.contains("Line")) {
                    p.line = t.getDouble("Line");
                } else {
                    settle(p, Double.NaN); // saved before lines were: unsqueezed, the first tick presses it
                }
                dim.byId.put(p.id, p);
                for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                    long c = cIt.nextLong();
                    dim.index.put(c, p);
                }
                // Its way out, so a door shut on it after the load is noticed at once (install does this
                // for a live body). Saved before ways were: walked again on the first ticks to find it.
                for (long c : p.leakPath) {
                    dim.ways.put(c, p);
                }
                if (!p.sealed() && !t.contains("Way")) {
                    dim.dirty.add(p.id);
                }
            }
            // settled on the first tick: every body's pressedBy starts NaN
            return saved;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            assert tag != null : "save into nothing";
            assert dim != null : "saved data without its dimension";
            ListTag list = new ListTag();
            for (AirBody p : dim.byId.values()) {
                CompoundTag t = new CompoundTag();
                t.putLongArray("Cells", p.cells.toLongArray());
                if (p.drains()) {
                    t.putBoolean("Drains", true);
                } else if (!p.sealed()) {
                    t.putDouble("Lip", p.lip);
                }
                t.putDouble("Air", p.air);
                t.putDouble("Line", p.line);
                t.putLongArray("Way", p.leakPath); // always, so its absence means a save from before ways
                if (p.plot) {
                    t.putBoolean("Plot", true);
                }
                if (p.foreign) {
                    t.putBoolean("Foreign", true);
                }
                list.add(t);
            }
            tag.put("Pockets", list);
            return tag;
        }
    }

}
