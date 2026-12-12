package com.fogged.air;


import com.fogged.Fogged;
import com.fogged.compat.SableCompatibility;
import com.fogged.compat.SableFrames;

import java.util.Collection;



import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ByteOpenHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import static com.fogged.air.AirFillWalk.*;
import static com.fogged.air.AirFillFaces.*;
import static com.fogged.air.AirFillState.*;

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

    static final Direction[] DIRECTIONS = Direction.values();
    static final Direction[] HORIZONTAL = { Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST };
    static final Direction[] DOWN_ONLY = { Direction.DOWN };

    /** Cells of murk surface walled in this far or less are a shaft's; more, the murk outside. */
    static final int SURFACE_ENCLOSURE_LIMIT = 1024;
    // Hard stops for the walks, past any budget they keep themselves: a fill steps a cell at a time
    // (held, clean or let out), and a cell is taken from the height queue a block of height at a time.
    static final int MAX_WALK_STEPS = 1 << 20;
    static final int MAX_HEIGHT_SPAN = 8192;
    // Another frame's cells added to a room along its walls (holdForeign): a roof's rim, never a world.
    static final int MAX_FOREIGN_CELLS = 4096;
    /** The fewest cells above the surface a fill walks before it takes what is up there for open air. */
    static final int MIN_ABOVE_BUDGET = 64;

    // Bit per Direction ordinal: whether the state's collision shape covers that face completely.
    // Kept per state, and only for blocks whose shape is fixed; a dynamic-shape block is asked each time.
    static final Reference2ByteOpenHashMap<BlockState> FACE_CACHE = new Reference2ByteOpenHashMap<>();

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

    AirFill(Result result, Walk w, LongArrayList air, long leakFrom, long leakTo) {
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

    static final boolean SABLE = net.neoforged.fml.ModList.get().isLoaded("sable");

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
        Others others = SABLE && !seeds.isEmpty() ? SableFrames.frames(level, seeds, capacity) : null;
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
