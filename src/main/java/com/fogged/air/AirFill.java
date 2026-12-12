package com.fogged.air;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.compat.SableCompatibility;

import java.util.Collection;

import java.util.List;

import com.fogged.registry.ModTags;

import it.unimi.dsi.fastutil.doubles.DoubleList;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.TagsUpdatedEvent;

/**
 * The flood fill behind an airtight space: air spreads from a compressor's outlet through every face no
 * collision shape closes, highest cell first, and the murk below its surface is heavier, so a room holds
 * what lies above the lowest way out into the murk ({@link Result}). With Sable, other frames' blocks
 * are tested in world space ({@link Others}), so a ship can seal or share a room in the world.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirFill {

    public enum Result {
        /** Shut in and within capacity: {@link #air()} is the room, all of it. */
        SEALED,
        /**
         * The room holds air above a line: it spills into the murk lower down ({@link #spilled()}), or
         * is bigger than the compressors can hold ({@link #capped()}). {@link #air()} is what it holds.
         */
        PARTIAL,
        /** Nothing held: {@link #leakPath()} leads from the outlet to the hole. */
        LEAK,
        /** Bigger than the compressor can hold, its top layer alone. */
        OVERSIZE,
        /** Every outlet cell is walled off: there is no room in front of the compressor at all. */
        BLOCKED,
        /** The air ran into a chunk that is not loaded, so nothing can be said yet. */
        UNLOADED
    }

    private static final Direction[] DIRECTIONS = Direction.values();
    private static final Direction[] HORIZONTAL = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };
    private static final Direction[] DOWN_ONLY = { Direction.DOWN };

    /** Cells of murk surface walled in this far or less are a shaft's; more, the murk outside. */
    static final int SURFACE_ENCLOSURE_LIMIT = 1024;
    // Hard stops for the walks, past any budget they keep themselves: a fill steps a cell at a time
    // (held, clean or let out), and a cell is taken from the height queue a block of height at a time.
    private static final int MAX_WALK_STEPS = 1 << 20;
    private static final int MAX_HEIGHT_SPAN = 8192;
    // Another frame's cells added to a room along its walls (holdForeign): a roof's rim, never a world.
    private static final int MAX_FOREIGN_CELLS = 4096;
    /** The fewest cells above the surface a fill walks before it takes what is up there for open air. */
    private static final int MIN_ABOVE_BUDGET = 64;

    // Bit per Direction ordinal: whether the state's collision shape covers that face completely.
    // Kept per state, and only for blocks whose shape is fixed; a dynamic-shape block is asked each time.
    private static final Reference2ByteOpenHashMap<BlockState> FACE_CACHE = new Reference2ByteOpenHashMap<>();

    private final Result result;
    private final LongArrayList order;
    private final LongArrayList clean;
    private final LongArrayList air;
    private final Long2LongOpenHashMap parent;
    private final long leakFrom;
    private final long leakTo;
    private final boolean foreign;
    private final boolean spilled;
    private final boolean capped;
    private final boolean vented;
    private final int airFloor;

    private AirFill(Result result, Walk w, LongArrayList air, long leakFrom, long leakTo) {
        assert result != null && w != null : "a fill without a result or walk";
        assert air != null : "a fill without its air";
        this.result = result;
        this.order = w.order;
        this.clean = w.clean;
        this.air = air;
        this.parent = w.parent;
        this.leakFrom = leakFrom;
        this.leakTo = leakTo;
        this.foreign = w.foreign;
        this.spilled = result == Result.PARTIAL && w.spilled;
        this.capped = result == Result.PARTIAL && w.capped;
        this.vented = w.vented;
        this.airFloor = w.floorAbove(air == w.airCells ? Integer.MIN_VALUE : w.keptAbove);
    }

    /**
     * Where the air first comes in: the cell {@code pos}, entered travelling {@code into} -- from a
     * compressor's outlet, or out of the open end of an air duct.
     */
    public record Seed(BlockPos pos, Direction into) {}

    /**
     * What lies about a fill in frames other than its own: the world for a fill on a ship, and every
     * Sable sub-level but the fill's own. All positions are cells of the fill's own frame.
     */
    public interface Others {
        /** World-space height of the centre of the fill's own cell {@code pos}. */
        double worldY(BlockPos pos);

        /** World-space centre of the fill's own cell {@code pos}. */
        net.minecraft.world.phys.Vec3 worldCenter(BlockPos pos);

        /** Whether the fill's own frame has anything at {@code pos}; outside it, the cell is empty air. */
        boolean ownHas(BlockPos pos);

        /** For a cell outside its own frame: whether the world it lies in is loaded enough to be asked. */
        boolean loaded(BlockPos pos);

        /** Whether a block of another frame fills the centre of {@code pos}. */
        boolean occupied(BlockPos pos);

        /** Whether the step from the centre of {@code from} to that of {@code to} runs into another frame's wall. */
        boolean blocks(BlockPos from, BlockPos to);

        /** Whether a block of another frame stands anywhere over {@code pos}, straight up in the world. */
        boolean covered(BlockPos pos);
    }

    private static final boolean SABLE = net.neoforged.fml.ModList.get().isLoaded("sable");

    /**
     * The cells waiting to be walked, highest first: one first-in first-out queue per whole block of
     * world height, so cells at one height go in the order they were reached.
     */
    private static final class HeightQueue {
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
    private static final class Walk {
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

    /** Flood the air in from {@code seeds}, holding up to {@code capacity} cells of it. */
    public static AirFill run(Level level, Collection<Seed> seeds, int capacity) {
        return run(level, seeds, capacity, null);
    }

    /**
     * {@link #run(Level, Collection, int)}, stopping as {@link Result#OVERSIZE} the moment the air
     * reaches a cell {@code tooBig} holds: part of a space already found too big, so this one is too.
     */
    public static AirFill run(Level level, Collection<Seed> seeds, int capacity,
            java.util.function.LongPredicate tooBig) {
        Others others = SABLE && !seeds.isEmpty() ? SableCompatibility.frames(level, seeds, capacity) : null;
        AirFill fill = walk(level, seeds, capacity, tooBig, others);
        // A world room a ship helped close is filled again without the ship: if the world alone seals it,
        // the ship only stands inside, and its hollows are the room's air too.
        if (fill.result == Result.SEALED && fill.foreign && !SableCompatibility.inPlot(level, seeds.iterator().next().pos())) {
            AirFill bare = walk(level, seeds, capacity, tooBig, null);
            if (bare.result == Result.SEALED) {
                return bare;
            }
        }
        return fill;
    }

    private static AirFill walk(Level level, Collection<Seed> seeds, int capacity,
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
    private static boolean seed(Walk w, Collection<Seed> seeds) {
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
    private static AirFill visit(Walk w, long cur, int lv) {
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
    private static AirFill hold(Walk w, long cur, int lv, boolean pastTrap, boolean open) {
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
    private static AirFill spread(Walk w, long cur, Direction[] ways, boolean pastTrap) {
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
    private static byte opensToMurk(Walk w, BlockPos pos) {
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
    private static byte spreadSurface(Walk w, long cur, LongOpenHashSet seen, LongArrayFIFOQueue queue,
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
    private static void holdForeign(Walk w, BlockPos pos, boolean pastTrap) {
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

    private static BlockState stateAt(Level level, Others others, BlockPos pos) {
        return others == null || others.ownHas(pos) ? level.getBlockState(pos)
                : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
    }

    private static boolean loaded(Level level, Others others, BlockPos pos) {
        return others == null || others.ownHas(pos) ? level.isLoaded(pos) : others.loaded(pos);
    }

    // Open sky by the MOTION_BLOCKING heightmap, not canSeeSky, which sees through glass roofs. Past a ship's
    // plot only other frames can cover a cell, so the heightmap is not asked there.
    private static boolean escapes(Level level, Others others, BlockPos pos) {
        if (!level.dimensionType().hasSkyLight()) {
            return false;
        }
        return others != null && !others.ownHas(pos)
                || pos.getY() >= level.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX(), pos.getZ());
    }

    /**
     * Whether the block closes {@code face} to air: its collision shape covers the face, or walls the cell
     * across that axis anywhere (a sliding door's panel). Never for {@link ModTags#LETS_AIR_THROUGH}.
     */
    public static boolean closes(Level level, BlockPos pos, BlockState state, Direction face) {
        if (state.isAir()) {
            return false;
        }
        if (state.getBlock().hasDynamicShape()) {
            return (mask(state, state.getCollisionShape(level, pos)) & (1 << face.ordinal())) != 0;
        }
        byte mask = FACE_CACHE.getOrDefault(state, (byte) -1);
        if (mask == -1) {
            mask = mask(state, state.getCollisionShape(level, pos));
            FACE_CACHE.put(state, mask);
        }
        return (mask & (1 << face.ordinal())) != 0;
    }

    // Bit per Direction ordinal: the faces this state closes (see closes).
    private static byte mask(BlockState state, VoxelShape collision) {
        assert state != null && collision != null : "mask of nothing";
        if (state.is(ModTags.LETS_AIR_THROUGH)) {
            return 0;
        }
        VoxelShape shape = inCell(collision);
        byte mask = 0;
        for (Direction d : DIRECTIONS) {
            if (Block.isFaceFull(shape, d) || wallAcross(shape, d.getAxis())) {
                mask |= (byte) (1 << d.ordinal());
            }
        }
        return mask;
    }

    // Whether the shape holds a whole wall across the cell somewhere along `axis`: some slice of it at
    // right angles to the axis covers the full square. Checked at the middle of every span between the
    // shape's own breaks along the axis, which is everywhere a slice can differ.
    private static boolean wallAcross(VoxelShape shape, Direction.Axis axis) {
        if (shape.isEmpty()) {
            return false;
        }
        List<AABB> boxes = shape.toAabbs();
        DoubleList breaks = shape.getCoords(axis);
        for (int i = 0; i + 1 < breaks.size(); i++) {
            double t = (breaks.getDouble(i) + breaks.getDouble(i + 1)) * 0.5;
            if (t <= 0.0 || t >= 1.0) {
                continue;
            }
            VoxelShape slice = Shapes.empty();
            for (AABB b : boxes) {
                if (b.min(axis) <= t && b.max(axis) >= t) {
                    // The box's footprint across the axis, stretched the whole way along it.
                    slice = Shapes.or(slice, switch (axis) {
                        case X -> Shapes.box(0, b.minY, b.minZ, 1, b.maxY, b.maxZ);
                        case Y -> Shapes.box(b.minX, 0, b.minZ, b.maxX, 1, b.maxZ);
                        case Z -> Shapes.box(b.minX, b.minY, 0, b.maxX, b.maxY, 1);
                    });
                }
            }
            if (Block.isShapeFullBlock(slice)) {
                return true;
            }
        }
        return false;
    }

    // The part of a shape inside its own cell. Only that can close the cell's faces, and the full-face
    // test compares a face against exactly one block: a shape running past its cell -- an air
    // compressor's housing, a fence's post -- has faces wider than that and would read as open, so
    // the air went straight through a compressor's sides.
    private static VoxelShape inCell(VoxelShape shape) {
        return Shapes.join(shape, Shapes.block(), BooleanOp.AND);
    }

    // The cache knows tags (LETS_AIR_THROUGH); a datapack reload can change them.
    @SubscribeEvent
    static void onTagsUpdated(TagsUpdatedEvent event) {
        FACE_CACHE.clear();
    }

    public Result result() {
        return result;
    }

    /**
     * Whether another frame had a hand in this room: one of its blocks walled the air in, or stood over
     * a cell open to its own frame's sky. Such a room changes without any block change of its own -- a
     * ship moves -- so it is looked at often (see {@link AirPockets}).
     */
    public boolean foreign() {
        return foreign;
    }

    /**
     * The cells walked over the murk's surface: the room's, and clean air already, so not in
     * {@link #air}. A room on a ship that dips sinks some of them under the surface, and they stay clean.
     */
    public LongArrayList clean() {
        return clean;
    }

    /**
     * Every cell walked, highest first: the air held, what it passed through on the way, and the clean
     * air above the surface. What a room watches for changes, and where other compressors are found.
     */
    public LongArrayList order() {
        return order;
    }

    /**
     * The cells the air holds: every cell walked under the surface, down to where it spills or the
     * capacity ends. In the order the air reached them, so from the top down.
     */
    public LongArrayList air() {
        return air;
    }

    /** A {@link Result#PARTIAL} room open into the murk below: it holds only what lies above the way out. */
    public boolean spilled() {
        return spilled;
    }

    /** A {@link Result#PARTIAL} room bigger than the capacity it ran with: it holds the top of itself. */
    public boolean capped() {
        return capped;
    }

    /** Whether the room is open to the clean air above the surface somewhere. */
    public boolean vented() {
        return vented;
    }

    /** The lowest height, in whole blocks of the world, of any cell the air holds; MAX_VALUE with none. */
    public int airFloorY() {
        return airFloor;
    }

    /**
     * For a {@link Result#LEAK}, or a room that {@link #spilled()}: the cells from an outlet seed to the
     * hole, ending with the last cell still inside followed by the first cell outside. Empty for any
     * other result.
     */
    public long[] leakPath() {
        if (result != Result.LEAK && !spilled) {
            return new long[0];
        }
        LongArrayList path = new LongArrayList();
        path.add(leakTo);
        long cur = leakFrom;
        // Bounded by the fill itself; the guard only protects against a malformed parent chain.
        for (int guard = order.size() + 1; guard > 0; guard--) {
            path.add(cur);
            long up = parent.get(cur);
            if (up == cur || up == Long.MIN_VALUE) {
                break;
            }
            cur = up;
        }
        long[] out = path.toLongArray();
        for (int i = 0, j = out.length - 1; i < j; i++, j--) {
            long t = out[i];
            out[i] = out[j];
            out[j] = t;
        }
        return out;
    }
}
