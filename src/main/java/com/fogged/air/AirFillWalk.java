package com.fogged.air;

import java.util.Collection;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import static com.fogged.air.AirFill.*;
import static com.fogged.air.AirFillFaces.*;
import static com.fogged.air.AirFillState.*;

/** The flood behind AirFill: walks from the seeds by height, holding air under ceilings and finding where it escapes to the murk. */
final class AirFillWalk {
    private AirFillWalk() {
    }

    static AirFill walk(Level level, Collection<Seed> seeds, int capacity,
            java.util.function.LongPredicate tooBig, Others others) {
        Walk w = new Walk(level, others);
        w.capacity = capacity;
        w.aboveBudget = Math.max(capacity, MIN_ABOVE_BUDGET);
        w.walkLimit = capacity * 4 + SURFACE_ENCLOSURE_LIMIT;
        w.tooBig = tooBig;
        if (!seed(w, seeds)) {
            long key = w.at.asLong();
            return new AirFill(Result.UNLOADED, w, new LongArrayList(), key, key);
        }
        if (w.queue.isEmpty()) {
            return new AirFill(Result.BLOCKED, w, new LongArrayList(), 0L, 0L);
        }
        for (int step = 0; !w.queue.isEmpty(); step++) {
            if (step >= MAX_WALK_STEPS) {
                return new AirFill(Result.OVERSIZE, w, new LongArrayList(), 0L, 0L); // past every budget
            }
            long cur = w.queue.take();
            AirFill done = visit(w, cur, w.queue.level);
            if (done != null) {
                return done;
            }
        }
        // Nothing under the surface to hold: a room wholly above it is sealed, air let out above it is gone.
        return new AirFill(w.airCells.isEmpty() && w.vented ? Result.LEAK : Result.SEALED, w, w.airCells, 0L, 0L);
    }

    // Queues the seeds the air can come in by; false at one in a chunk not loaded, left in w.at.
    static boolean seed(Walk w, Collection<Seed> seeds) {
        for (Seed s : seeds) {
            BlockPos seed = s.pos();
            long key = seed.asLong();
            if (w.parent.containsKey(key)) {
                continue;
            }
            if (!loaded(w.level, w.others, seed)) {
                w.at.set(seed);
                return false;
            }
            if (closes(w.level, seed, stateAt(w.level, w.others, seed), s.into().getOpposite())) {
                continue; // a wall right against the outlet
            }
            if (w.others != null && w.others.occupied(seed)) {
                w.foreign = true;
                continue; // another frame's block right against it
            }
            w.parent.put(key, key); // a seed is its own parent: the leak path stops here
            w.queue.add(key, w.levelOf(seed));
        }
        return true;
    }

    /**
     * One cell, highest first: the walk climbs to the top, then comes down as the air's line would, and a
     * cell reached again after coming down is past a trap. Returns the fill's end, or null to go on.
     */
    static AirFill visit(Walk w, long cur, int lv) {
        if (w.low == Integer.MAX_VALUE) {
            if (lv < w.peak) {
                w.low = lv; // coming down from the top
            } else {
                w.peak = lv;
            }
        } else {
            w.low = Math.min(w.low, lv);
        }
        boolean pastTrap = lv > w.low;
        BlockPos.MutableBlockPos at = w.at.set(cur);
        w.order.add(cur);
        boolean open = escapes(w.level, w.others, at);
        if (open && w.others != null && w.others.covered(at)) {
            w.foreign = true; // open in its own frame, but under another's roof
            open = false;
        }
        Direction[] ways = DIRECTIONS;
        if (w.worldY(at) >= w.surfaceAt(at)) {
            w.clean.add(cur); // clean air already: walked for the room's shape, never held
            if (open) {
                w.vented = true;
                ways = DOWN_ONLY; // out in the open air: only back down into whatever is below
            } else if (++w.above > w.aboveBudget) {
                w.vented = true; // a building this big is as good as the open air
                return null;
            }
        } else {
            AirFill done = hold(w, cur, lv, pastTrap, open);
            if (done != null) {
                return done;
            }
        }
        return spread(w, cur, ways, pastTrap);
    }

    // Holds a cell under the surface, unless it opens to the murk outside or the compressors' capacity is
    // used up: then the fill ends with what it holds above that, returned.
    static AirFill hold(Walk w, long cur, int lv, boolean pastTrap, boolean open) {
        if (open) {
            byte murk = opensToMurk(w, w.at);
            if (murk < 0) {
                return new AirFill(Result.UNLOADED, w, new LongArrayList(), cur, cur);
            }
            if (murk > 0) {
                // Out into the murk: the air holds above here, or above the trap it got past to come here.
                long up = BlockPos.offset(cur, Direction.UP);
                LongArrayList kept = pastTrap ? w.airAboveTrap(w.low) : w.airAbove(lv);
                if (kept.isEmpty()) {
                    return new AirFill(Result.LEAK, w, kept, cur, up);
                }
                w.spilled = true;
                return new AirFill(Result.PARTIAL, w, kept, cur, up);
            }
        }
        w.perLevel.addTo(lv, 1);
        int fromHere = 0;
        for (it.unimi.dsi.fastutil.ints.Int2IntMap.Entry e : w.perLevel.int2IntEntrySet()) {
            if (e.getIntKey() >= lv) {
                fromHere += e.getIntValue();
            }
        }
        if (fromHere > w.capacity || ++w.held > w.walkLimit) {
            LongArrayList kept = w.airAbove(lv); // as much as the compressors hold, a whole layer at a time
            if (kept.isEmpty()) {
                return new AirFill(Result.OVERSIZE, w, kept, cur, cur);
            }
            w.capped = true;
            return new AirFill(Result.PARTIAL, w, kept, cur, cur);
        }
        w.airCells.add(cur);
        w.airLevels.add(lv);
        if (pastTrap) {
            w.pastTrap.add(cur);
        }
        return null;
    }

    // Queues the open neighbours of w.at (cell cur) along `ways`; returns the fill's end if one leaks it.
    static AirFill spread(Walk w, long cur, Direction[] ways, boolean pastTrap) {
        Level level = w.level;
        Others others = w.others;
        BlockPos.MutableBlockPos at = w.at;
        BlockPos.MutableBlockPos next = w.next;
        BlockState here = stateAt(level, others, at);
        for (Direction d : ways) {
            if (closes(level, at, here, d)) {
                continue;
            }
            next.setWithOffset(at, d);
            long key = next.asLong();
            if (w.parent.containsKey(key)) {
                continue;
            }
            if (w.tooBig != null && w.tooBig.test(key)) {
                return new AirFill(Result.OVERSIZE, w, new LongArrayList(), cur, key);
            }
            if (next.getY() < level.getMinBuildHeight()) {
                return new AirFill(Result.LEAK, w, new LongArrayList(), cur, key);
            }
            if (next.getY() >= level.getMaxBuildHeight()) {
                w.vented = true; // out of the top of the world: the open air
                continue;
            }
            if (!loaded(level, others, next)) {
                return new AirFill(Result.UNLOADED, w, new LongArrayList(), cur, key);
            }
            if (closes(level, next, stateAt(level, others, next), d.getOpposite())) {
                continue;
            }
            if (others != null && others.occupied(next)) {
                // Another ship's block in the room holds no murk, so it is the room's, though the air walks
                // no further through it; left out, the renderer drew the surface round it.
                w.foreign = true;
                w.parent.put(key, cur);
                holdForeign(w, next.immutable(), pastTrap);
                continue;
            }
            if (others != null && others.blocks(at, next)) {
                w.foreign = true;
                continue;
            }
            w.parent.put(key, cur);
            w.queue.add(key, w.levelOf(next));
        }
        return null;
    }

    /**
     * Whether the murk over open cell {@code pos} is the murk outside: spread through the murk's top layer,
     * walled in within SURFACE_ENCLOSURE_LIMIT cells is a shaft's. 1 outside, 0 walled in, -1 unloaded.
     */
    static byte opensToMurk(Walk w, BlockPos pos) {
        Level level = w.level;
        Others others = w.others;
        if (others != null && !others.ownHas(pos)) {
            return 1; // off a ship's plot: out in the open
        }
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos().set(pos);
        BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
        // Up the column to the murk's top layer.
        for (int guard = 0; ; guard++) {
            next.setWithOffset(at, Direction.UP);
            if (guard > 512 || next.getY() >= level.getMaxBuildHeight()) {
                return 1;
            }
            if (others != null && !others.ownHas(next)) {
                return 1;
            }
            if (w.worldY(next) >= w.surfaceAt(next)) {
                break;
            }
            at.set(next);
        }
        long start = at.asLong();
        byte known = w.surfaceCells.get(start);
        if (known >= 0) {
            return known;
        }
        LongOpenHashSet seen = new LongOpenHashSet();
        LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
        seen.add(start);
        queue.enqueue(start);
        byte answer = 0;
        // seen stops at SURFACE_ENCLOSURE_LIMIT cells, so the queue never gives more than that.
        for (int step = 0; step <= SURFACE_ENCLOSURE_LIMIT && !queue.isEmpty(); step++) {
            long cur = queue.dequeueLong();
            byte met = w.surfaceCells.get(cur);
            if (met >= 0) {
                answer = met; // joins a stretch of surface already judged
                break;
            }
            byte found = spreadSurface(w, cur, seen, queue, at, next);
            if (found < 0) {
                return -1;
            }
            if (found > 0) {
                answer = 1;
                break;
            }
        }
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = seen.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            w.surfaceCells.put(c, answer);
        }
        return answer;
    }

    /**
     * One step of {@link #opensToMurk}'s search across the murk's top layer: queues {@code cur}'s open
     * neighbours. 1 when one is the open murk (off the ship's plot, or the layer runs past
     * SURFACE_ENCLOSURE_LIMIT cells), -1 when one is in a chunk not loaded, else 0.
     */
    static byte spreadSurface(Walk w, long cur, LongOpenHashSet seen, LongArrayFIFOQueue queue,
            BlockPos.MutableBlockPos at, BlockPos.MutableBlockPos next) {
        Level level = w.level;
        Others others = w.others;
        at.set(cur);
        BlockState here = stateAt(level, others, at);
        for (Direction d : HORIZONTAL) {
            if (closes(level, at, here, d)) {
                continue;
            }
            next.setWithOffset(at, d);
            long key = next.asLong();
            if (seen.contains(key)) {
                continue;
            }
            if (others != null && !others.ownHas(next)) {
                return 1; // out past the ship's plot: the open murk
            }
            if (!loaded(level, others, next)) {
                return -1;
            }
            if (closes(level, next, stateAt(level, others, next), d.getOpposite())) {
                continue;
            }
            seen.add(key);
            if (seen.size() > SURFACE_ENCLOSURE_LIMIT) {
                return 1;
            }
            queue.enqueue(key);
        }
        return 0;
    }

    /**
     * Another frame's block in the room is the room's if any of it dips under the surface, and so is each of
     * its blocks resting on the room's walls, as a roof never meets walls flush and the slit is sealed.
     */
    static void holdForeign(Walk w, BlockPos pos, boolean pastTrap) {
        LongArrayFIFOQueue todo = new LongArrayFIFOQueue();
        todo.enqueue(pos.asLong());
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos n = new BlockPos.MutableBlockPos();
        for (int step = 0; step < MAX_FOREIGN_CELLS && !todo.isEmpty(); step++) {
            long c = todo.dequeueLong();
            at.set(c);
            if (w.lowestY(at) < w.surfaceAt(at)) {
                w.airCells.add(c);
                w.airLevels.add(w.levelOf(at));
                if (pastTrap) {
                    w.pastTrap.add(c);
                }
            }
            for (Direction d : HORIZONTAL) {
                n.setWithOffset(at, d);
                long k = n.asLong();
                if (w.parent.containsKey(k) || !w.others.ownHas(n)) {
                    continue;
                }
                BlockPos below = n.below();
                // Empty in the room's own frame, another's block in it, and the room's own wall under it.
                if (!stateAt(w.level, w.others, n).isAir() || !w.others.occupied(n)
                        || !closes(w.level, below, stateAt(w.level, w.others, below), Direction.UP)) {
                    continue;
                }
                w.parent.put(k, c);
                todo.enqueue(k);
            }
        }
    }

}
