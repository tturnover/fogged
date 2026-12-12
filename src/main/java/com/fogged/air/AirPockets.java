package com.fogged.air;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.Fogged;
import com.fogged.compat.SableCompatibility;
import com.fogged.murk.PlaneSensor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import static com.fogged.air.AirPocketPressure.*;
import static com.fogged.air.AirPocketSearch.*;
import static com.fogged.air.AirPocketReshape.*;
import static com.fogged.air.AirPocketsSaved.*;
import static com.fogged.air.AirPocketMeasure.*;
import static com.fogged.air.AirPocketDebug.*;

/**
 * Every body of air under the murk, trapped or pumped, under one rule set: air sits over the murk up to its
 * line, leaves only through holes, and is squeezed by depth one way only. Server side; Shelter asks here, and
 * trapped air is looked for only where the surface just rose.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirPockets {
    static final Direction[] DIRECTIONS = Direction.values(); // values() copies on every call
    /** Blocks of room the search for trapped air walks per tick, at most. */
    public static final int SCAN_BUDGET = 20_000;
    /** The least share of its first room a pocket's air is squeezed into. */
    public static final double MIN_VOLUME = 0.75;
    /** Blocks of murk over a pocket's air line that add one atmosphere of pressure. */
    public static final double DEPTH_PER_ATMOSPHERE = 24.0;


    private AirPockets() {}

    static final boolean SABLE = ModList.get().isLoaded("sable");

    /** One dimension's bodies. */
    static final class Dim {
        final Int2ObjectOpenHashMap<AirBody> byId = new Int2ObjectOpenHashMap<>();
        /** Cell -> the body it belongs to: every question about a spot is one lookup. */
        final Long2ObjectOpenHashMap<AirBody> index = new Long2ObjectOpenHashMap<>();
        /** Chunks to search, in no order: the one nearest a player is taken next (see {@link #search}). */
        final List<Search> searches = new ArrayList<>();
        /** The search being worked through, taken out of {@link #searches}. */
        Search current;
        /** Bodies a block about changed, to measure again, oldest first. */
        final it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet dirty = new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet();
        /** Cells a search has walked since the queue last ran dry: one fill per space, not one per cell. */
        final LongOpenHashSet walked = new LongOpenHashSet();
        /**
         * Of those, the cells of spaces found too big to trap air in -- a cave system, a hollow
         * mountain. A fill reaching one is in the same space, and stops there: one walk per space, not
         * one per cell of it the last walk did not reach.
         */
        final LongOpenHashSet tooBig = new LongOpenHashSet();
        /**
         * Cell -> a body whose way out into the murk runs through it ({@link AirBody#leakPath}): a door
         * shut there, under the body's air, shuts the body in, and it is measured again at once.
         */
        final Long2ObjectOpenHashMap<AirBody> ways = new Long2ObjectOpenHashMap<>();
        /** {@link com.fogged.zone.MurkZones#version} as the bodies were last measured against it. */
        int lastWells = Integer.MIN_VALUE;
        int nextId = 1;
        Saved saved;
        /** Goes up whenever a body appears, goes, or moves its line: what the clients are told follows it. */
        int version;
    }

    static final Map<ResourceKey<Level>, Dim> DIMS = new ConcurrentHashMap<>();

    // The chunks about each player are looked at once per this many ticks, a slice a tick, as the scour does.
    static final int SWEEP_PERIOD = 40;
    // Dirty bodies measured again per tick, at most.
    static final int REFILLS_PER_TICK = 8;
    // Seeds a measure starts from: the body's highest open cells.
    static final int REFILL_SEEDS = 8;
    // A ship's body, or one another frame walls in, is measured again this often.
    static final int MOVING_RECHECK = 20;
    static final double EPS = 1.0E-6;

    // Whether the murk has a surface here that weighs on air and traps it.
    static boolean fogged(Level level) {
        return Config.dimensionEnabled(level);
    }

    // Whether the rising murk traps air on its own here.
    static boolean on(Level level) {
        return AirConfig.ENABLE_AIR_POCKETS.get() && fogged(level);
    }

    /**
     * The murk's top pressing on {@code p}, in its own frame, or NaN where nothing does: no murk here.
     * Always the world's ({@link MurkField#surface}) over where the body is -- down a well its floor, and a
     * ship's body by how deep the ship sits now: the murk's top over its anchor cell, as a height in the
     * ship's plot.
     */
    static double surfaceFor(Level level, AirBody p) {
        if (!fogged(level)) {
            return Double.NaN;
        }
        double cellY = p.anchor.getY() + 0.5;
        net.minecraft.world.phys.Vec3 w = p.plot ? PlaneSensor.worldCenter(level, p.anchor) : Vec3.atCenterOf(p.anchor);
        if (w == null) {
            return Double.NaN;
        }
        return cellY + (MurkField.surface(level, w.x, w.z) - w.y);
    }

    // ================================================================================================
    // Questions
    // ================================================================================================

    /** The body the cell {@code pos} (in its own frame) belongs to, or null. Server only. */
    public static AirBody at(Level level, BlockPos pos) {
        if (level.isClientSide) {
            return null;
        }
        Dim dim = DIMS.get(level.dimension());
        return dim == null ? null : dim.index.get(pos.asLong());
    }

    /** The body with id {@code id}, while it lasts; null once it has gone. Server only. */
    public static AirBody byId(Level level, int id) {
        Dim dim = DIMS.get(level.dimension());
        return dim == null ? null : dim.byId.get(id);
    }

    /** True when the world-space {@code point} is in a body's air. */
    public static boolean isBreathable(Level level, Vec3 point) {
        if (level.isClientSide) {
            return AirtightSync.clientBreathable(point); // the server's word on the local player
        }
        return bodyAt(level, point) != null;
    }

    /**
     * The world body (not a ship's) whose air holds the world-space point, or null: one lookup,
     * cheap enough to ask per block per physics tick. Server only.
     */
    public static AirBody worldBodyAt(Level level, double x, double y, double z) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty() || level.isClientSide) {
            return null;
        }
        AirBody p = dim.index.get(BlockPos.asLong(Mth.floor(x), Mth.floor(y), Mth.floor(z)));
        return p != null && !p.plot && p.airAt(y) ? p : null;
    }

    /** The body whose air holds the world-space {@code point}, or null. A ship's is asked through its pose. */
    public static AirBody bodyAt(Level level, Vec3 point) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty() || level.isClientSide) {
            return null;
        }
        AirBody p = dim.index.get(BlockPos.asLong(Mth.floor(point.x), Mth.floor(point.y), Mth.floor(point.z)));
        if (p != null && !p.plot) {
            return p.airAt(point.y) ? p : null;
        }
        if (!SABLE) {
            return null;
        }
        for (AirBody s : dim.byId.values()) {
            if (!s.plot) {
                continue;
            }
            Vec3 at = SableCompatibility.toPlot(level, s.anchor, point);
            if (at == null) {
                continue;
            }
            AirBody q = dim.index.get(BlockPos.asLong(Mth.floor(at.x), Mth.floor(at.y), Mth.floor(at.z)));
            if (q != null && q.plot && q.airAt(at.y)) {
                return q;
            }
        }
        return null;
    }

    /**
     * True when the block is in a body's air or part of its shell (the air touches a face), so wall torches,
     * furnaces and the floor are spared. A cell is air when its middle is over the line.
     */
    public static boolean shelters(Level level, BlockPos pos) {
        if (level.isClientSide) {
            return false;
        }
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty()) {
            return false;
        }
        if (touches(dim, pos)) {
            return true;
        }
        if (!SABLE) {
            return false;
        }
        // Walled in by another frame: a ship's hull over a world room, the world's floor under a ship's
        // room run out past its plot. The block is asked about where it really is, in the body's frame.
        Vec3 world = null;
        BlockPos.MutableBlockPos at = null;
        for (AirBody s : dim.byId.values()) {
            if (!s.foreign) {
                continue;
            }
            if (world == null) {
                world = PlaneSensor.worldCenter(level, pos); // only once a foreign body is near
                at = new BlockPos.MutableBlockPos();
            }
            Vec3 p = s.plot ? SableCompatibility.toPlot(level, s.anchor, world) : world;
            if (p == null) {
                continue;
            }
            at.set(Mth.floor(p.x), Mth.floor(p.y), Mth.floor(p.z));
            if (!at.equals(pos) && touches(dim, at)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the block at {@code pos} (in its own frame: plot space on a ship) is kept from the murk by
     * a body's air: it lies in that air or touches it, and none of its faces opens onto anything else
     * that is not solid -- so a float block standing in a pressurised room displaces air, while one set
     * into the hull with murk on its far side still displaces murk. Server only.
     */
    public static boolean keptFromMurk(Level level, BlockPos pos) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty() || level.isClientSide || !touches(dim, pos)) {
            return false;
        }
        BlockPos.MutableBlockPos n = new BlockPos.MutableBlockPos();
        for (Direction d : DIRECTIONS) {
            n.setWithOffset(pos, d);
            if (inAir(dim, n.asLong()) || com.fogged.Solidity.blocksMotion(level.getBlockState(n))) {
                continue;
            }
            return false; // open to something that is not the body's air: the murk reaches this face
        }
        return true;
    }

    static boolean touches(Dim dim, BlockPos pos) {
        if (inAir(dim, pos.asLong())) {
            return true;
        }
        for (Direction d : DIRECTIONS) {
            if (inAir(dim, BlockPos.offset(pos.asLong(), d))) {
                return true;
            }
        }
        return false;
    }

    static boolean inAir(Dim dim, long cell) {
        AirBody p = dim.index.get(cell);
        return p != null && p.airAt(BlockPos.getY(cell) + 0.5);
    }

    /** Where a body really is: a ship's is far off in its plot, so ask the ship. */
    public static Vec3 worldAnchor(Level level, AirBody p) {
        Vec3 at = p.plot && SABLE ? SableCompatibility.worldCenter(level, p.anchor) : null;
        return at != null ? at : Vec3.atCenterOf(p.anchor);
    }

    /** The bodies with a cell within {@code range} blocks of {@code pos}, roughly. Server only. */
    public static List<AirBody> near(Level level, BlockPos pos, double range) {
        assert level != null && pos != null : "near without a level or position";
        assert range >= 0.0 : "negative range";
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.byId.isEmpty()) {
            return List.of();
        }
        List<AirBody> out = new ArrayList<>();
        double r2 = range * range;
        Vec3 from = Vec3.atCenterOf(pos);
        for (AirBody p : dim.byId.values()) {
            if (p.plot) {
                if (worldAnchor(level, p).distanceToSqr(from) <= r2) {
                    out.add(p);
                }
                continue;
            }
            double dx = BlockPos.getX(p.anchor.asLong()) - pos.getX();
            double dy = BlockPos.getY(p.anchor.asLong()) - pos.getY();
            double dz = BlockPos.getZ(p.anchor.asLong()) - pos.getZ();
            if (dx * dx + dy * dy + dz * dz <= r2) {
                out.add(p);
            }
        }
        return out;
    }

    /** Goes up whenever the bodies of {@code level} change. */
    public static int version(Level level) {
        Dim dim = DIMS.get(level.dimension());
        return dim == null ? 0 : dim.version;
    }

    // ================================================================================================
    // Compressors
    // ================================================================================================

    // ================================================================================================
    // The tick
    // ================================================================================================

    @SubscribeEvent
    static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        Dim dim = DIMS.get(level.dimension());
        if (dim == null) {
            return;
        }
        // A zone came, went or moved: what it holds open is open air now, or murk again, so every body is
        // measured again by it (AirFill: a zone's floor is the murk's top over it).
        int wells = com.fogged.zone.MurkZones.version(level);
        if (wells != dim.lastWells) {
            dim.lastWells = wells;
            for (int id : dim.byId.keySet()) {
                dim.dirty.add(id);
            }
        }
        if (fogged(level)) {
            resqueeze(level, dim);
        }
        leak(level, dim);
        recheckMoving(level, dim);
        refill(level, dim);
        if (on(level)) {
            sweep(level, dim);
            search(level, dim, MurkField.openSurface(level));
        }
    }

    // How far the murk's top over a body must move before it is squeezed again, so a bobbing ship doesn't
    // settle its rooms every tick. The squeeze only deepens: a shallower surface leaves the murk in until a
    // compressor pushes it out.
    static final double SQUEEZE_STEP = 0.02;

    // ================================================================================================
    // Block changes
    // ================================================================================================

    // A block changed next to a body's cells, or in one: measure it again on the next tick. Doors and
    // trapdoors come through here too, so opening one under the line starts the air going at once.
    @SubscribeEvent
    static void onNeighborNotify(BlockEvent.NeighborNotifyEvent event) {
        if (!(event.getLevel() instanceof Level level) || level.isClientSide) {
            return;
        }
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty()) {
            return;
        }
        long pos = event.getPos().asLong();
        mark(dim, pos);
        for (Direction d : DIRECTIONS) {
            mark(dim, BlockPos.offset(pos, d));
        }
    }

    /** The most blocks a space open to the clean air holds for the murk to trap air in on its own. */
    static final int OPEN_TRAP_VOLUME = 1000;

    // ================================================================================================
    // Finding new pockets
    // ================================================================================================

    // Put `p` in, taking in the air of any body it has grown into (a wall knocked through between two).
    static void install(ServerLevel level, Dim dim, AirBody p) {
        assert level != null && dim != null && p != null : "install without a body";
        assert !p.cells.isEmpty() : "install an empty body";
        List<AirBody> joined = new ArrayList<>();
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            AirBody other = dim.index.get(c);
            if (other != null && other != p && !joined.contains(other)) {
                joined.add(other);
            }
        }
        for (AirBody other : joined) {
            p.air += other.air;
            remove(dim, other);
        }
        dim.byId.put(p.id, p);
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            dim.index.put(c, p);
        }
        for (long c : p.leakPath) {
            dim.ways.put(c, p);
        }
        settle(p, surfaceFor(level, p));
        dim.version++;
        dirty(dim);
    }

    static void remove(Dim dim, AirBody p) {
        assert dim != null && p != null : "remove without a body";
        if (dim.byId.get(p.id) != p) {
            return;
        }
        dim.byId.remove(p.id);
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            if (dim.index.get(c) == p) {
                dim.index.remove(c);
            }
        }
        for (long c : p.leakPath) {
            if (dim.ways.get(c) == p) {
                dim.ways.remove(c);
            }
        }
        dim.dirty.remove(p.id);
        dim.version++;
        dirty(dim);
    }

    static void dirty(Dim dim) {
        if (dim.saved != null) {
            dim.saved.setDirty();
        }
    }

    // ================================================================================================
    // Saved with the world
    // ================================================================================================

    @SubscribeEvent
    static void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            Dim dim = new Dim();
            DIMS.put(level.dimension(), dim); // a world opened before this one in the same session goes
            dim.saved = level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(
                    () -> new Saved(dim), (tag, registries) -> Saved.load(dim, tag), null), "fogged_pockets");
        }
    }

    @SubscribeEvent
    static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            DIMS.remove(level.dimension());
        }
    }
}
