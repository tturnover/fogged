package com.fogged.air;

import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.compat.SableCompatibility;
import com.fogged.compat.SableFrames;
import java.util.ArrayList;
import java.util.List;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import static com.fogged.air.AirPocketPressure.*;
import static com.fogged.air.AirPocketSearch.*;
import static com.fogged.air.AirPockets.*;
import static com.fogged.air.AirPocketsSaved.*;
import static com.fogged.air.AirPocketMeasure.*;
import static com.fogged.air.AirPocketDebug.*;

/** Refills pockets whose blocks changed: re-floods each one from its seeds and reshapes, splits or drops it. */
final class AirPocketReshape {
    private AirPocketReshape() {
    }

    static void mark(Dim dim, long cell) {
        AirBody p = dim.index.get(cell);
        if (p != null) {
            dim.dirty.add(p.id);
        }
        AirBody out = dim.ways.get(cell);
        if (out != null && out != p) {
            dim.dirty.add(out.id);
        }
    }

    // Walk each changed body's space again from its highest open cells. It keeps the air it had -- only
    // where that can go has changed.
    static void refill(ServerLevel level, Dim dim) {
        assert level != null && dim != null : "refill without a dimension";
        int[] ids = dim.dirty.toIntArray();
        for (int k = 0; k < ids.length && k < REFILLS_PER_TICK; k++) {
            dim.dirty.remove(ids[k]);
            AirBody p = dim.byId.get(ids[k]);
            if (p == null) {
                continue; // let go since it was marked
            }
            List<AirFill.Seed> seeds = seeds(level, p);
            if (seeds.isEmpty()) {
                remove(dim, p); // filled in solid
                continue;
            }
            AirFill fill = AirFill.run(level, seeds, AirConfig.POCKET_MAX_VOLUME.get());
            if (fill.result() == AirFill.Result.UNLOADED) {
                dim.dirty.add(p.id); // asked again later, behind the rest
                continue;
            }
            AirBody next = reshape(level, dim, fill, p);
            remove(dim, p);
            if (next != null) {
                install(level, dim, next);
            }
        }
    }

    /**
     * What was is after the fill walked it again, keeping its id and air: still holding, it is the fill's
     * space plus any old space under a new way out (to drain slowly); holding none, its air all goes, slowly.
     * A door shut under the line keeps the murk that got in.
     */
    static AirBody reshape(ServerLevel level, Dim dim, AirFill fill, AirBody was) {
        AirFill.Result r = fill.result();
        if (r == AirFill.Result.BLOCKED) {
            return null;
        }
        LongOpenHashSet held = new LongOpenHashSet(fill.air());
        held.addAll(fill.clean());
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        if (holds(fill) && !held.isEmpty()) {
            boolean sealed = r == AirFill.Result.SEALED;
            double lip = sealed ? Double.NaN : lowest(fill.air(), new LongArrayList(held));
            if (!sealed) {
                for (it.unimi.dsi.fastutil.longs.LongIterator cIt = was.cells.iterator(); cIt.hasNext();) {
                    long c = cIt.nextLong();
                    if (BlockPos.getY(c) < lip && !held.contains(c) && open(level, at.set(c))
                            && (dim.index.get(c) == was || dim.index.get(c) == null)) {
                        held.add(c);
                    }
                }
            }
            double air = sealed != was.sealed() ? was.airVolume() : was.air;
            return new AirBody(was.id, held, lip, air, was.plot, fill.foreign(), fill.leakPath());
        }
        LongOpenHashSet kept = new LongOpenHashSet();
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = was.cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            if (open(level, at.set(c))) {
                kept.add(c);
            }
        }
        if (kept.isEmpty()) {
            return null;
        }
        return new AirBody(was.id, kept, Double.POSITIVE_INFINITY, was.air, was.plot, fill.foreign() || was.foreign,
                fill.leakPath());
    }

    // Whether `fill` holds air: shut in, or open into the murk below the air. Open to the clean air too
    // -- over the surface, or down a well -- it still does: a bell, its air pressed from below by the
    // murk with nowhere for the murk to come in above, which a compressor pumps up as any room.
    static boolean holds(AirFill fill) {
        AirFill.Result r = fill.result();
        return (r == AirFill.Result.SEALED || (r == AirFill.Result.PARTIAL && fill.spilled())) && !fill.capped();
    }

    // As holds, for the murk trapping air on its own. A space open to the clean air too traps it only up
    // to OPEN_TRAP_VOLUME blocks all told -- a bell, a room, a small cellar -- or every cave and ravine
    // with a mouth over the surface would fill with it.
    static boolean traps(AirFill fill) {
        return holds(fill) && (!fill.vented() || fill.order().size() <= Math.min(OPEN_TRAP_VOLUME, AirConfig.POCKET_MAX_VOLUME.get()));
        // (No more than the walk's own cap either: past it the fill stops walking the open air, so a
        // bigger space would look that small.)
    }

    // The lowest block of height of `air`, or of `all` when the air is empty (a ship's space all over
    // the surface): the lip of a space open below.
    static double lowest(LongArrayList air, LongArrayList all) {
        LongArrayList from = air.isEmpty() ? all : air;
        int lo = Integer.MAX_VALUE;
        for (int i = 0; i < from.size(); i++) {
            lo = Math.min(lo, BlockPos.getY(from.getLong(i)));
        }
        return lo;
    }

    // The body's highest cells something can still stand in, to walk its space again from.
    static List<AirFill.Seed> seeds(ServerLevel level, AirBody p) {
        List<AirFill.Seed> out = new ArrayList<>();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        // A body that takes in another frame's blocks (a roof of another ship's set on its walls) has
        // them among its highest cells, and a fill seeded in one is blocked from the start: skip them.
        AirFill.Others others = SABLE && p.foreign && !p.cells.isEmpty() ? SableFrames.frames(level,
                List.of(new AirFill.Seed(BlockPos.of(p.cells.iterator().nextLong()), Direction.DOWN)), p.cells.size() + 8) : null;
        for (int y = p.top; y >= p.bottom && out.size() < REFILL_SEEDS; y--) {
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                if (BlockPos.getY(c) != y) {
                    continue;
                }
                at.set(c);
                if (open(level, at) && (others == null || !others.occupied(at))) {
                    out.add(new AirFill.Seed(at.immutable(), Direction.DOWN));
                    if (out.size() >= REFILL_SEEDS) {
                        break;
                    }
                }
            }
        }
        return out;
    }

}
