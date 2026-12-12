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
 * The flood fill behind an airtight space: from the cells in front of a compressor's outlet, spread
 * through every neighbouring cell the air can reach, and work out how much of it the air can hold.
 *
 * <p>Air crosses from one cell into the next unless either block closes that face with its
 * <em>collision</em> shape: the leaving cell's face on that side, or the entering cell's opposite
 * face (see {@link #closes}). So stone, planks, glass and a closed door or trapdoor seal, as does a
 * run of panes; an open door, a slab's open half, or anything tagged
 * {@link ModTags#LETS_AIR_THROUGH} -- leaves, fences, iron bars -- lets the air through. A cell is
 * "inside" as soon as the air can get into any part of it, so a stair or a door's own cell counts as
 * room.
 *
 * <p>This is Starship EVO's life-support idea -- release air and see whether it gets out -- with an
 * exact fill instead of molecules bouncing in a box, so an L-shaped room is as tight as a square one.
 *
 * <h2>The murk is heavier than air</h2>
 * The murk lies under its surface ({@link MurkField}) like a heavy liquid, and the air sits on
 * it the way air sits in a diving bell. So the fill goes highest cell first: the air collects under the
 * ceiling and works its way down, and what it can hold follows from where it would get out.
 * <ul>
 * <li>A cell under the open sky below the surface is a way into the murk outside -- unless the murk
 * over it is walled in at the surface, a shaft or a pit whose walls stand clear of the murk (see
 * {@link #opensToMurk}). Reached at height {@code L}, the air spills out there: the room keeps what it
 * holds above {@code L} ({@link Result#PARTIAL}, {@link #spilled()}). A moonpool in the floor holds the
 * air down to its lip; a door opened at the floor keeps the air above the door's top; a hole in the
 * roof keeps nothing ({@link Result#LEAK}).</li>
 * <li>Above the surface the air is clean anyway: those cells are walked to learn the room's shape but
 * neither held nor counted against capacity. One open to the sky there <em>vents</em> the room to the
 * open air, so a shaft standing out of the murk can be pumped clear. A vented room with any way into
 * the murk floods outright: the murk comes up inside it to its own level, as water does in a U-tube.</li>
 * <li>Too big for the compressors, a room holds the air down as far as their capacity reaches, a whole
 * layer at a time so its air line stays flat ({@link #capped()}); a room whose top layer alone is too
 * big is {@link Result#OVERSIZE}.</li>
 * </ul>
 * Outside a fogged dimension there is no surface: nothing vents, and every way out to the sky is a way
 * out, as it always was.
 *
 * <p>The fill stops as {@link Result#UNLOADED} at a chunk that is not loaded (there is no telling what
 * is in it yet). Runs on the server thread only.
 *
 * <h2>Other frames</h2>
 * With Sable loaded, the blocks around a room need not all be in one frame: a ship can be parked in a
 * hangar built into the world, one ship can arch over another, or a ship can come down over a room in
 * the world like a lid. The fill walks the cells of its own frame -- the world, or the plot of the ship
 * its compressor rides -- and asks {@link Others} about everything else: each step from one cell's
 * centre to the next is tested against the collision shapes of the other frames in world space, and a
 * cell under the open sky of its own frame still counts as covered while another frame's block stands
 * over it. A segment test cannot slip through a closed shell however the frames are turned against each
 * other, so a dome of ship blocks over a world room seals it as a roof of world blocks would. Outside
 * its own plot a ship's frame holds nothing: there its air is bounded by the other frames alone. A
 * ship's cells are ordered and judged against the surface by their height in the world, so an open hold
 * standing out of the murk is pumped out as a shaft is.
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
        // A room of the world that a ship's blocks helped shut in: fill it again as if no ship were
        // there. Still sealed, the world's blocks shut it in alone and the ship only stands inside it --
        // parked in a pumped hangar -- so the room's air is the whole of it, the ship's hollows too.
        // Walled off by the ship's hull, a hold or a cabin open to nothing else took no air: it stayed
        // murk, with a surface and fog walls drawn in it, inside a room full of air. A ship that closes
        // the room -- a lid over it -- lets the second fill out, and the first stands.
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
        HeightQueue queue = w.queue;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
        int aboveBudget = Math.max(capacity, MIN_ABOVE_BUDGET);
        int above = 0;
        int held = 0;
        // Cells walked under the surface, per whole block of height: what a layer and everything over
        // it comes to. Only that counts against the capacity -- not the way the air rose up to the
        // ceiling from an outlet lower down, which it does not keep.
        it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap perLevel = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        int walkLimit = capacity * 4 + SURFACE_ENCLOSURE_LIMIT;

        for (Seed s : seeds) {
            BlockPos seed = s.pos();
            long key = seed.asLong();
            if (w.parent.containsKey(key)) {
                continue;
            }
            if (!loaded(level, others, seed)) {
                return new AirFill(Result.UNLOADED, w, new LongArrayList(), key, key);
            }
            if (closes(level, seed, stateAt(level, others, seed), s.into().getOpposite())) {
                continue; // a wall right against the outlet: this seed is no way in
            }
            if (others != null && others.occupied(seed)) {
                w.foreign = true;
                continue; // another frame's block right against it: no way in either
            }
            w.parent.put(key, key); // a seed is its own parent: the leak path stops here
            queue.add(key, w.levelOf(seed));
        }
        if (queue.isEmpty()) {
            return new AirFill(Result.BLOCKED, w, new LongArrayList(), 0L, 0L);
        }

        // Highest first, the walk rises from the seeds to the top of the space and then comes down it a
        // level at a time, as the air's line would. A cell it climbs back up to after coming down is past
        // a trap at the lowest level it came down to: under a bell's rim and up again outside, the air
        // only gets there once its line is down at the rim, so a way out past the trap holds the air
        // above the trap, not above the way out.
        int peak = Integer.MIN_VALUE;
        int low = Integer.MAX_VALUE;
        for (int step = 0; !queue.isEmpty(); step++) {
            if (step >= MAX_WALK_STEPS) {
                // Never reached by a room the budgets let through; too big to be one either way.
                return new AirFill(Result.OVERSIZE, w, new LongArrayList(), 0L, 0L);
            }
            long cur = queue.take();
            int lv = queue.level;
            if (low == Integer.MAX_VALUE) {
                if (lv < peak) {
                    low = lv; // coming down from the top
                } else {
                    peak = lv;
                }
            } else {
                low = Math.min(low, lv);
            }
            boolean pastTrap = lv > low;
            at.set(cur);
            w.order.add(cur);
            boolean open = escapes(level, others, at);
            if (open && others != null && others.covered(at)) {
                w.foreign = true; // open in its own frame, but under another's roof
                open = false;
            }
            Direction[] ways = DIRECTIONS;
            if (w.worldY(at) >= w.surfaceAt(at)) {
                // Clean air already: walked for the room's shape, never held.
                w.clean.add(cur);
                if (open) {
                    w.vented = true;
                    ways = DOWN_ONLY; // out in the open air: only back down into whatever is below
                } else if (++above > aboveBudget) {
                    w.vented = true; // a building this big is as good as the open air
                    continue;
                }
            } else {
                if (open) {
                    byte murk = opensToMurk(w, at);
                    if (murk < 0) {
                        return new AirFill(Result.UNLOADED, w, new LongArrayList(), cur, cur);
                    }
                    if (murk > 0) {
                        // Out into the murk: the air holds above here, if anything does -- or above the
                        // trap it had to get past to come here.
                        long up = BlockPos.offset(cur, Direction.UP);
                        // Open to the clean air as well, the same: a bell holds its air over its mouth.
                        LongArrayList kept = pastTrap ? w.airAboveTrap(low) : w.airAbove(lv);
                        if (kept.isEmpty()) {
                            return new AirFill(Result.LEAK, w, kept, cur, up);
                        }
                        w.spilled = true;
                        return new AirFill(Result.PARTIAL, w, kept, cur, up);
                    }
                }
                perLevel.addTo(lv, 1);
                int fromHere = 0;
                for (it.unimi.dsi.fastutil.ints.Int2IntMap.Entry e : perLevel.int2IntEntrySet()) {
                    if (e.getIntKey() >= lv) {
                        fromHere += e.getIntValue();
                    }
                }
                if (fromHere > capacity || ++held > walkLimit) {
                    // As much as the compressors hold, a whole layer at a time.
                    LongArrayList kept = w.airAbove(lv);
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
            }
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
                if (tooBig != null && tooBig.test(key)) {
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
                    // Another ship's block stands in it -- a ship parked in this room, a block set on
                    // one: no murk can be there, so it is the room's, though the air walks no further
                    // through it. Left out, this frame's renderer found the cell empty and took it for
                    // open murk, drawing a surface and fog walls round the block inside a room of air.
                    // Any of it under the surface: a block whose middle is over it still dips into it on a
                    // tilted ship, and the surface showed in it, through glass.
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
                queue.add(key, w.levelOf(next));
            }
        }
        // Nothing under the surface to hold: a room wholly above it is sealed with nothing to do, while
        // air let out into the open above it has simply gone.
        return new AirFill(w.airCells.isEmpty() && w.vented ? Result.LEAK : Result.SEALED, w, w.airCells, 0L, 0L);
    }

    /**
     * Whether the murk over {@code pos} -- a cell under the open sky of its own frame, below the
     * surface -- is the murk outside, rather than murk walled in at the surface by a shaft, a pit or a
     * ship's open hold whose sides stand clear of it. The cell's column is open all the way up, so it
     * meets the murk's top layer: the last cell up it whose centre is still under the surface. Spread
     * through that layer from there, sideways only, in the fill's own frame: walled in within
     * {@link #SURFACE_ENCLOSURE_LIMIT} cells, it is a shaft's; out past the fill's own frame (off a
     * ship's plot) it is the open murk. On a tilted ship the layer is the plot's, which only roughly
     * follows the surface. 1 for the murk outside, 0 walled in, -1 when the layer runs into a chunk that
     * is not loaded.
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
        for (long c : seen) {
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
        for (Direction d : Direction.Plane.HORIZONTAL) {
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
     * Another frame's block in the room, {@code pos}: the room's, if any of it is under the surface. And
     * so, on along the room's own walls, is each of that frame's blocks that rests on one -- a roof set
     * on another ship's walls, flipped or turned, rarely meets them flush: the slit between, thinner
     * than a block and walled at both ends by solid blocks, is sealed, as is the room's own. Left out,
     * the surface showed through the roof's glass along the tops of the walls, in cells no fill came to.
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
            for (Direction d : Direction.Plane.HORIZONTAL) {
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

    // Open air: a cell with nothing above it that stops movement is under the open sky, and outside
    // whatever else surrounds it. Asked of the MOTION_BLOCKING heightmap, not canSeeSky: that one
    // answers by sky light, which glass lets straight through, so every cell under a glass roof read
    // as open sky and no glass room could seal. A dimension without a sky (the Nether) never reports
    // this, and leans on the capacity alone. Past a ship's plot its own frame has nothing overhead (and
    // its heightmap is never asked there, which would load a chunk out in plot space): only the other
    // frames can cover it, which the fill asks of them next.
    private static boolean escapes(Level level, Others others, BlockPos pos) {
        if (!level.dimensionType().hasSkyLight()) {
            return false;
        }
        return others != null && !others.ownHas(pos)
                || pos.getY() >= level.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX(), pos.getZ());
    }

    /**
     * Whether the block at {@code pos} closes its {@code face} to air. It does when its collision
     * shape covers that face whole, or makes a whole wall across the cell anywhere along the face's
     * axis -- a door whose panel stands in the middle of its block (Create's sliding doors) shuts the
     * way through as surely as one flush against a face. A block tagged
     * {@link ModTags#LETS_AIR_THROUGH} never closes anything.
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
