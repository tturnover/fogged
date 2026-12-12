package com.fogged.air;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.compat.SableCompatibility;
import com.fogged.murk.PlaneSensor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.fogged.registry.ModAttachments;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Every body of air under the murk, trapped or pumped, under one rule set: air sits over the murk up to its
 * line, leaves only through holes, and is squeezed by depth one way only. Server side; Shelter asks here, and
 * trapped air is looked for only where the surface just rose.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirPockets {
    private static final Direction[] DIRECTIONS = Direction.values(); // values() copies on every call
    /** Blocks of room the search for trapped air walks per tick, at most. */
    public static final int SCAN_BUDGET = 20_000;
    /** The least share of its first room a pocket's air is squeezed into. */
    public static final double MIN_VOLUME = 0.75;
    /** Blocks of murk over a pocket's air line that add one atmosphere of pressure. */
    public static final double DEPTH_PER_ATMOSPHERE = 24.0;


    private AirPockets() {}

    private static final boolean SABLE = ModList.get().isLoaded("sable");

    /** One dimension's bodies. */
    private static final class Dim {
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

    /** The layers {@code fromY..toY} of one chunk still to search, and how far into them it has got. */
    private static final class Search {
        final int cx;
        final int cz;
        final int toY;
        int y;
        int i; // 0..255 over the layer's columns

        Search(int cx, int cz, int fromY, int toY) {
            this.cx = cx;
            this.cz = cz;
            this.y = fromY;
            this.toY = toY;
        }
    }

    private static final Map<ResourceKey<Level>, Dim> DIMS = new ConcurrentHashMap<>();

    // The chunks about each player are looked at once per this many ticks, a slice a tick, as the scour does.
    private static final int SWEEP_PERIOD = 40;
    // Dirty bodies measured again per tick, at most.
    private static final int REFILLS_PER_TICK = 8;
    // Seeds a measure starts from: the body's highest open cells.
    private static final int REFILL_SEEDS = 8;
    // A ship's body, or one another frame walls in, is measured again this often.
    private static final int MOVING_RECHECK = 20;
    private static final double EPS = 1.0E-6;

    // Whether the murk has a surface here that weighs on air and traps it.
    private static boolean fogged(Level level) {
        return Config.dimensionEnabled(level);
    }

    // Whether the rising murk traps air on its own here.
    private static boolean on(Level level) {
        return Config.ENABLE_AIR_POCKETS.get() && fogged(level);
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

    /** Debug: a line per body in {@code level}'s dimension: id, frame, extent, cells, air line and lip. */
    public static List<String> describe(Level level) {
        assert level != null : "describe without a level";
        List<String> out = new ArrayList<>();
        Dim dim = DIMS.get(level.dimension());
        if (dim == null) {
            return out;
        }
        for (AirBody p : dim.byId.values()) {
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                x0 = Math.min(x0, BlockPos.getX(c));
                x1 = Math.max(x1, BlockPos.getX(c));
                z0 = Math.min(z0, BlockPos.getZ(c));
                z1 = Math.max(z1, BlockPos.getZ(c));
            }
            String holes = "";
            if (p.leaking()) {
                holeFaces(level, p);
                holes = " leak " + leakRate(level, p) + "/s, surface " + surfaceFor(level, p) + ", open faces " + p.holeY.length;
            }
            out.add(String.format(java.util.Locale.ROOT, "body %d plot %s foreign %s cells %d x %d..%d y %d..%d z %d..%d line %.2f lip %.2f air %.1f%s",
                    p.id, p.plot, p.foreign, p.cells.size(), x0, x1, p.bottom, p.top, z0, z1, p.line, p.lip, p.air, holes));
        }
        return out;
    }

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

    private static boolean touches(Dim dim, BlockPos pos) {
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

    private static boolean inAir(Dim dim, long cell) {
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

    /**
     * What a compressor's outlets open into: the result of the fill from them, and the body they reach,
     * if any -- made when asked to ({@code create}) and the space can hold air. {@code leakPath} leads to
     * the way out of a space that cannot.
     */
    public record Measure(AirFill.Result result, boolean vented, boolean capped, AirBody body, long[] leakPath) {}

    /**
     * Measures the space a compressor's seeds open into: an existing body is returned, re-measured soon if
     * stale; with create, a space without one gets a body of the clean air already in it, or full when full.
     * Server only.
     */
    public static Measure measure(ServerLevel level, List<AirFill.Seed> seeds, boolean create, boolean full) {
        Dim dim = DIMS.computeIfAbsent(level.dimension(), k -> new Dim());
        AirFill fill = AirFill.run(level, seeds, Config.POCKET_MAX_VOLUME.get());
        AirFill.Result r = fill.result();
        if (r == AirFill.Result.UNLOADED || r == AirFill.Result.BLOCKED) {
            return new Measure(r, false, false, null, new long[0]);
        }
        boolean holds = holds(fill);
        // A body the air reaches: the held part first, then anywhere the fill went.
        AirBody found = null;
        boolean inside = true;
        LongArrayList held = new LongArrayList(fill.air());
        held.addAll(fill.clean());
        for (int i = 0; i < held.size() && found == null; i++) {
            found = dim.index.get(held.getLong(i));
        }
        if (found != null) {
            for (int i = 0; i < held.size() && inside; i++) {
                inside = dim.index.get(held.getLong(i)) == found;
            }
        } else {
            LongArrayList order = fill.order();
            for (int i = 0; i < order.size() && found == null; i++) {
                found = dim.index.get(order.getLong(i));
            }
        }
        if (found != null) {
            if (!inside || (holds && held.size() != found.cells.size() && !found.leaking())) {
                dim.dirty.add(found.id); // grown, or shrunk: see to it soon
            }
            return new Measure(r, fill.vented(), fill.capped(), found, fill.leakPath());
        }
        if (!holds || !create || held.isEmpty()) {
            return new Measure(r, fill.vented(), fill.capped(), null, fill.leakPath());
        }
        boolean sealed = r == AirFill.Result.SEALED;
        boolean plot = SABLE && SableCompatibility.inPlot(level, seeds.get(0).pos());
        if (fill.air().isEmpty() && !plot) {
            // Over the surface, all of it: clean already, nothing to hold.
            return new Measure(r, fill.vented(), fill.capped(), null, new long[0]);
        }
        AirBody p = new AirBody(dim.nextId++, new LongOpenHashSet(held), sealed ? Double.NaN : lowest(fill.air(), held),
                full ? Double.MAX_VALUE : fill.clean().size(), plot, fill.foreign(), new long[0]);
        install(level, dim, p);
        return new Measure(r, fill.vented(), fill.capped(), p, new long[0]);
    }

    /** How much more air {@code p} takes before it bubbles out, in blocks at the surface's pressure. */
    public static double headroom(Level level, AirBody p) {
        return Math.max(0.0, limit(p, surfaceFor(level, p)) - p.air);
    }

    /**
     * Pump up to {@code blocks} of air into {@code p}, at the surface's pressure; returns how much it
     * took. It takes none past what fills it down to its lip -- the rest would bubble straight out.
     */
    public static double pump(Level level, AirBody p, double blocks) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.byId.get(p.id) != p || blocks <= 0.0) {
            return 0.0;
        }
        double s = surfaceFor(level, p);
        double take = Math.min(blocks, Math.max(0.0, limit(p, s) - p.air));
        if (take <= 0.0) {
            return 0.0;
        }
        double was = p.line;
        p.air += take;
        settle(p, s);
        if (was != p.line) {
            dim.version++;
        }
        dirty(dim);
        return take;
    }

    // The most air `p` holds: full down to its lip -- or, sealed, all of it. One whose air is all going
    // holds no more than it has.
    private static double limit(AirBody p, double s) {
        if (p.drains()) {
            return p.air;
        }
        return airFor(p, p.sealed() ? p.bottom : Math.max(p.lip, p.bottom), s);
    }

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
    private static final double SQUEEZE_STEP = 0.02;

    private static void resqueeze(ServerLevel level, Dim dim) {
        assert level != null && dim != null : "resqueeze without a dimension";
        List<AirBody> gone = new ArrayList<>();
        for (AirBody p : dim.byId.values()) {
            double surface = surfaceFor(level, p);
            if (Double.isNaN(surface) || Math.abs(surface - p.pressedBy) < SQUEEZE_STEP) {
                continue; // no murk on it, or no deeper or shallower than it was by enough to matter
            }
            p.pressedBy = surface;
            if (p.sealed() || p.drains() ? p.bottom >= surface : p.lip > surface) {
                gone.add(p);
                continue;
            }
            double was = p.line;
            double had = p.air;
            settle(p, surface);
            if (!p.sealed() && p.line < was) {
                p.air = airFor(p, was, surface);
                p.line = was;
            }
            if (was != p.line) {
                dim.version++;
            }
            if (had != p.air) {
                dirty(dim);
            }
        }
        for (AirBody p : gone) {
            remove(dim, p);
        }
    }

    // How many of the space's open faces onto the murk its air reaches, from a cell over its line onto one
    // under the murk's top. Counted once a body leaks, as its space is fixed for its life.
    /** Blocks of air a second {@code p} is losing through its holes now; 0 when it is not leaking. */
    public static double leakRate(Level level, AirBody p) {
        return p.leaking() ? Config.AIR_LEAK_RATE.get() * Math.max(1, holeFaces(level, p)) : 0.0;
    }

    private static int holeFaces(Level level, AirBody p) {
        if (p.holeY == null) {
            it.unimi.dsi.fastutil.ints.IntArrayList ys = new it.unimi.dsi.fastutil.ints.IntArrayList();
            BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
            BlockPos.MutableBlockPos n = new BlockPos.MutableBlockPos();
            // The other frames that help wall it in -- a ship's room roofed by another ship, a room in the
            // world closed by a hull -- as the fill asks them (AirFill.Others.blocks).
            AirFill.Others others = p.foreign && SABLE
                    ? com.fogged.compat.SableCompatibility.frames(level, List.of(new AirFill.Seed(p.anchor, Direction.UP)), p.cells.size())
                    : null;
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                at.set(c);
                for (Direction d : DIRECTIONS) {
                    n.setWithOffset(at, d);
                    if (p.cells.contains(n.asLong())) {
                        continue;
                    }
                    if (!level.isLoaded(n) || AirFill.closes(level, n, level.getBlockState(n), d.getOpposite())
                            || AirFill.closes(level, at, level.getBlockState(at), d)
                            || others != null && others.blocks(at, n)) {
                        continue;
                    }
                    ys.add(at.getY());
                    p.holeTo.add(n.asLong());
                }
            }
            p.holeY = ys.toIntArray(); // the height of each face's own cell; holeTo, the cell it opens onto
        }
        if (!fogged(level)) {
            return 0;
        }
        int line = Mth.floor(p.line);
        int count = 0;
        BlockPos.MutableBlockPos n = new BlockPos.MutableBlockPos();
        for (int i = 0; i < p.holeY.length; i++) {
            if (p.holeY[i] < line) {
                continue; // under the air line: murk on both sides already
            }
            // Under the murk's top there, as AirFill asks it of each cell's centre: above it is clean air,
            // the room's shape, never a way out.
            n.set(p.holeTo.getLong(i));
            Vec3 c = p.plot ? PlaneSensor.worldCenter(level, n) : Vec3.atCenterOf(n);
            if (c != null && c.y < MurkField.surface(level, c.x, c.z)) {
                count++;
            }
        }
        return count;
    }

    // Air going out of every body whose air reaches below its way out, a little each tick, until its
    // line is up at the hole -- or, open in its roof, until it has all gone. What it reached under the
    // hole is no longer its space once the line is over it.
    private static void leak(ServerLevel level, Dim dim) {
        assert level != null && dim != null : "leak without a dimension";
        double perFace = Config.AIR_LEAK_RATE.get() / 20.0;
        List<AirBody> gone = null;
        List<AirBody> trim = null;
        for (AirBody p : dim.byId.values()) {
            if (!p.leaking()) {
                continue;
            }
            double s = surfaceFor(level, p);
            double least = least(p, s);
            double floor = p.drains() ? least : Math.max(least, airFor(p, p.lip, s));
            double was = p.line;
            // The bigger the hole, the faster it goes: as much again for every open face its air reaches.
            double rate = perFace * Math.max(1, holeFaces(level, p));
            p.air = Math.max(floor, p.air - rate);
            settle(p, s);
            if (was != p.line) {
                dim.version++;
            }
            dirty(dim);
            if (p.air <= least + EPS) {
                (gone == null ? gone = new ArrayList<>() : gone).add(p);
            } else if (!p.leaking() && p.bottom < Mth.floor(p.lip)) {
                (trim == null ? trim = new ArrayList<>() : trim).add(p);
            }
        }
        if (gone != null) {
            for (AirBody p : gone) {
                remove(dim, p);
            }
        }
        if (trim != null) {
            for (AirBody p : trim) {
                LongOpenHashSet cells = new LongOpenHashSet();
                int keep = Mth.floor(p.lip);
                for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                    long c = cIt.nextLong();
                    if (BlockPos.getY(c) >= keep) {
                        cells.add(c);
                    }
                }
                remove(dim, p);
                if (!cells.isEmpty()) {
                    // Its way out is where it was: kept, so shutting that door is noticed at once.
                    install(level, dim, new AirBody(p.id, cells, p.lip, p.air, p.plot, p.foreign, p.leakPath));
                }
            }
        }
    }

    // The least air `p` has while it is still a body: what fills its room over the surface, which is the
    // open air's anyway. A ship's goes on until it has none.
    private static double least(AirBody p, double s) {
        return Double.isNaN(s) ? 0.0 : p.volumeAbove(s);
    }

    // A ship's blocks change, and other frames move against a body, without a block change telling it:
    // those are measured again every so often.
    private static void recheckMoving(ServerLevel level, Dim dim) {
        long t = level.getGameTime();
        for (AirBody p : dim.byId.values()) {
            if ((p.plot || p.foreign) && Math.floorMod(t + p.id, MOVING_RECHECK) == 0) {
                dim.dirty.add(p.id);
            }
        }
    }

    /**
     * Where the air line sits with the surface at s, found by halving: the room over the line shrinks as it
     * rises while the squeezed air needs more, so they cross once. Air past the whole space bubbles out.
     */
    static void settle(AirBody p, double s) {
        assert p != null : "settle no body";
        p.air = Math.min(p.air, airFor(p, p.bottom, s));
        if (!Double.isNaN(s)) {
            p.air = Math.max(p.air, p.volumeAbove(s));
        }
        double floor = p.bottom;
        if (p.volumeAbove(floor) <= need(p, floor, s) + EPS) {
            p.line = floor;
            return;
        }
        double lo = floor;
        double hi = p.top + 1.0;
        for (int i = 0; i < 32; i++) {
            double mid = (lo + hi) * 0.5;
            if (p.volumeAbove(mid) > need(p, mid, s)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        p.line = (lo + hi) * 0.5;
    }

    // The air that, with the surface at `s`, puts the line of `p` at `line`: the room over it, at the
    // pressure there.
    private static double airFor(AirBody p, double line, double s) {
        double room = p.volumeAbove(line);
        if (p.sealed()) {
            return room;
        }
        return room / Math.max(1.0 / pressure(line, s), MIN_VOLUME);
    }

    // The room the air of `p` takes up with its line at `line`: a sealed body's is fixed.
    private static double need(AirBody p, double line, double s) {
        if (p.sealed()) {
            return p.air;
        }
        return Math.max(p.air / pressure(line, s), p.air * MIN_VOLUME);
    }

    private static double pressure(double line, double s) {
        if (Double.isNaN(s)) {
            return 1.0;
        }
        return 1.0 + Math.max(0.0, s - line) / DEPTH_PER_ATMOSPHERE;
    }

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

    private static void mark(Dim dim, long cell) {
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
    private static void refill(ServerLevel level, Dim dim) {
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
            AirFill fill = AirFill.run(level, seeds, Config.POCKET_MAX_VOLUME.get());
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
    private static AirBody reshape(ServerLevel level, Dim dim, AirFill fill, AirBody was) {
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

    // Whether `fill` holds air: shut in, or open into the murk below the air -- not to the open air
    // above the surface, and not past the biggest space that holds any.
    /**
     * What the search would make of the space at {@code pos} now, step by step: for /fogged pockets
     * probe, to tell why a space the murk has closed over holds no air.
     */
    public static String probe(ServerLevel level, BlockPos pos) {
        assert level != null && pos != null : "probe without a level or position";
        assert !level.isClientSide() : "probe on the client";
        Dim dim = DIMS.computeIfAbsent(level.dimension(), k -> new Dim());
        double surface = MurkField.openSurface(level);
        LevelChunk chunk = level.getChunkAt(pos);
        StringBuilder out = new StringBuilder();
        out.append(String.format(java.util.Locale.ROOT, "at %s: surface %.2f, band top %d, chunk last seen at %d, %d searches queued, %d cells walked; ",
                pos.toShortString(), surface, MurkField.openTopBlock(level), chunk.getData(ModAttachments.POCKET_TOP),
                dim.searches.size() + (dim.current == null ? 0 : 1), dim.walked.size()));
        out.append("on ").append(on(level)).append(", open ").append(open(level, pos))
                .append(", under the heightmap ").append(pos.getY() < chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX() & 15, pos.getZ() & 15))
                .append(", walked ").append(dim.walked.contains(pos.asLong()))
                .append(", in a body ").append(dim.index.containsKey(pos.asLong()))
                .append(", candidate ").append(candidate(level, dim, chunk, pos, surface));
        AirFill fill = AirFill.run(level, List.of(new AirFill.Seed(pos.immutable(), Direction.DOWN)), Config.POCKET_MAX_VOLUME.get());
        out.append("; fill ").append(fill.result()).append(" spilled ").append(fill.spilled())
                .append(" vented ").append(fill.vented()).append(" capped ").append(fill.capped())
                .append(" foreign ").append(fill.foreign()).append(", air ").append(fill.air().size())
                .append(", clean ").append(fill.clean().size()).append(", walked ").append(fill.order().size())
                .append(", floor ").append(fill.airFloorY()).append("; holds ").append(holds(fill));
        return out.toString();
    }

    // Whether `fill` holds air: shut in, or open into the murk below the air. Open to the clean air too
    // -- over the surface, or down a well -- it still does: a bell, its air pressed from below by the
    // murk with nowhere for the murk to come in above, which a compressor pumps up as any room.
    private static boolean holds(AirFill fill) {
        AirFill.Result r = fill.result();
        return (r == AirFill.Result.SEALED || (r == AirFill.Result.PARTIAL && fill.spilled())) && !fill.capped();
    }

    // As holds, for the murk trapping air on its own. A space open to the clean air too traps it only up
    // to OPEN_TRAP_VOLUME blocks all told -- a bell, a room, a small cellar -- or every cave and ravine
    // with a mouth over the surface would fill with it.
    private static boolean traps(AirFill fill) {
        return holds(fill) && (!fill.vented() || fill.order().size() <= Math.min(OPEN_TRAP_VOLUME, Config.POCKET_MAX_VOLUME.get()));
        // (No more than the walk's own cap either: past it the fill stops walking the open air, so a
        // bigger space would look that small.)
    }

    /** The most blocks a space open to the clean air holds for the murk to trap air in on its own. */
    private static final int OPEN_TRAP_VOLUME = 1000;

    // The lowest block of height of `air`, or of `all` when the air is empty (a ship's space all over
    // the surface): the lip of a space open below.
    private static double lowest(LongArrayList air, LongArrayList all) {
        LongArrayList from = air.isEmpty() ? all : air;
        int lo = Integer.MAX_VALUE;
        for (int i = 0; i < from.size(); i++) {
            lo = Math.min(lo, BlockPos.getY(from.getLong(i)));
        }
        return lo;
    }

    // The body's highest cells something can still stand in, to walk its space again from.
    private static List<AirFill.Seed> seeds(ServerLevel level, AirBody p) {
        List<AirFill.Seed> out = new ArrayList<>();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        // A body that takes in another frame's blocks (a roof of another ship's set on its walls) has
        // them among its highest cells, and a fill seeded in one is blocked from the start: skip them.
        AirFill.Others others = SABLE && p.foreign && !p.cells.isEmpty() ? SableCompatibility.frames(level,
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

    // ================================================================================================
    // Finding new pockets
    // ================================================================================================

    // A slice of the chunks about each player a tick: one whose surface rose since it was last looked
    // at is queued for a search through the layers it rose through; one it fell in is noted as such, so
    // the next rise is searched from where the surface then stood.
    private static void sweep(ServerLevel level, Dim dim) {
        int top = MurkField.openTopBlock(level);
        int phase = (int) (level.getGameTime() % SWEEP_PERIOD);
        // As far as the player sees, not only as far as the world ticks: a pocket is drawn wherever its
        // chunk is in view, and a server set to a small simulation distance would leave those beyond it
        // flooded. Chunks not loaded are passed over (getChunkNow) and caught up on when they are.
        net.minecraft.server.players.PlayerList players = level.getServer().getPlayerList();
        int radius = Math.max(2, players.getViewDistance());
        int side = 2 * radius + 1;
        for (ServerPlayer player : level.players()) {
            ChunkPos at = player.chunkPosition();
            for (int i = phase; i < side * side; i += SWEEP_PERIOD) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(at.x - radius + i % side,
                        at.z - radius + i / side);
                if (chunk == null) {
                    continue;
                }
                int seen = chunk.getData(ModAttachments.POCKET_TOP);
                if (seen == top) {
                    continue;
                }
                // Never looked at: it came out of the generator, or from before pockets were a thing,
                // with the murk already where it is. Nothing was trapped; start from here.
                if (seen != Integer.MIN_VALUE && seen < top) {
                    // One under where the surface stood, too: a room whose ceiling was in that layer
                    // is closed off only once the surface is over its door.
                    dim.searches.add(new Search(chunk.getPos().x, chunk.getPos().z, seen - 1, top));
                }
                chunk.setData(ModAttachments.POCKET_TOP, top);
            }
        }
    }

    // Work through the queued searches, as many cells of fill as the budget allows this tick, the chunk
    // nearest a player first: the air about them is what they see, and a night's rise queues every
    // chunk in view at once.
    private static void search(ServerLevel level, Dim dim, double surface) {
        if (dim.current == null && dim.searches.isEmpty()) {
            dim.walked.clear();
            dim.tooBig.clear();
            return;
        }
        int budget = SCAN_BUDGET;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        java.util.function.LongPredicate tooBig = dim.tooBig::contains;
        while (budget > 0) {
            if (dim.current == null) {
                dim.current = nearest(level, dim.searches);
                if (dim.current == null) {
                    break;
                }
            }
            Search s = dim.current;
            LevelChunk chunk = level.getChunkSource().getChunkNow(s.cx, s.cz);
            if (chunk == null) {
                dim.current = null; // gone again: its POCKET_TOP is already caught up, so let it be
                continue;
            }
            while (budget > 0 && s.y <= s.toY) {
                int x = (s.cx << 4) + (s.i & 15);
                int z = (s.cz << 4) + (s.i >> 4);
                at.set(x, s.y, z);
                budget -= 1;
                if (candidate(level, dim, chunk, at, surface)) {
                    AirFill fill = AirFill.run(level, List.of(new AirFill.Seed(at.immutable(), Direction.DOWN)),
                            Config.POCKET_MAX_VOLUME.get(), tooBig);
                    budget -= fill.order().size();
                    dim.walked.addAll(fill.order());
                    if (fill.capped() || fill.result() == AirFill.Result.OVERSIZE) {
                        dim.tooBig.addAll(fill.order());
                    }
                    AirBody p = trapped(dim, fill);
                    // A walk from under a body (a bell straddling two chunks, searched one after the
                    // other) finds the same space again: it already holds its air, so nothing new is
                    // trapped. Only a measure joins one body's air to another's.
                    if (p != null && !overlaps(dim, p)) {
                        install(level, dim, p);
                    }
                }
                if (++s.i == 256) {
                    s.i = 0;
                    s.y++;
                }
            }
            if (s.y > s.toY) {
                dim.current = null;
            }
        }
    }

    // Take the search whose chunk is nearest any player out of `searches`.
    private static Search nearest(ServerLevel level, List<Search> searches) {
        assert level != null && searches != null : "nearest without searches";
        if (searches.isEmpty()) {
            return null;
        }
        List<ServerPlayer> players = level.players();
        int best = 0;
        long bestD = Long.MAX_VALUE;
        for (int i = 0; i < searches.size(); i++) {
            Search s = searches.get(i);
            long d = Long.MAX_VALUE;
            for (ServerPlayer p : players) {
                ChunkPos c = p.chunkPosition();
                long dx = s.cx - c.x, dz = s.cz - c.z;
                d = Math.min(d, dx * dx + dz * dz);
            }
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        Search out = searches.get(best);
        searches.set(best, searches.get(searches.size() - 1));
        searches.remove(searches.size() - 1);
        return out;
    }

    // A cell air can be trapped in: open, under something (not out under the sky), under the surface,
    // and part of no space already looked at or already holding air.
    private static boolean candidate(ServerLevel level, Dim dim, LevelChunk chunk, BlockPos pos, double surface) {
        if (pos.getY() + 0.5 >= surface || pos.getY() < level.getMinBuildHeight()) {
            return false;
        }
        if (pos.getY() + 0.5 >= MurkField.surface(level, pos.getX() + 0.5, pos.getZ() + 0.5)) {
            return false; // down a well: open air, which the murk traps nothing in
        }
        long key = pos.asLong();
        if (dim.walked.contains(key) || dim.index.containsKey(key)) {
            return false;
        }
        if (pos.getY() >= chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX() & 15, pos.getZ() & 15)) {
            return false; // nothing over it: the murk came straight down on it
        }
        return open(level, pos);
    }

    // Empty enough for air to stand in: nothing with a collision shape, and no liquid.
    private static boolean open(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty();
    }

    /**
     * The body the rising murk traps in what {@code fill} walked, or null when it traps none: a space
     * with no way out at all, or one whose air holds over its lowest way out into the murk, that is open
     * nowhere to the air above the surface, all in the world's own frame and no bigger than
     * {@link Config#POCKET_MAX_VOLUME}. It holds all its room over the lip: air trapped at the surface's
     * own pressure.
     */
    private static AirBody trapped(Dim dim, AirFill fill) {
        if (!traps(fill) || fill.foreign() || fill.air().isEmpty()) {
            return null;
        }
        LongOpenHashSet cells = new LongOpenHashSet(fill.air());
        cells.addAll(fill.clean()); // the room over the surface is the same air
        boolean sealed = fill.result() == AirFill.Result.SEALED;
        double lip = sealed ? Double.NaN : fill.airFloorY();
        return new AirBody(dim.nextId++, cells, lip, cells.size(), false, false, fill.leakPath());
    }

    private static boolean overlaps(Dim dim, AirBody p) {
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            if (dim.index.containsKey(c)) {
                return true;
            }
        }
        return false;
    }

    // Put `p` in, taking in the air of any body it has grown into (a wall knocked through between two).
    private static void install(ServerLevel level, Dim dim, AirBody p) {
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

    private static void remove(Dim dim, AirBody p) {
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

    private static void dirty(Dim dim) {
        if (dim.saved != null) {
            dim.saved.setDirty();
        }
    }

    // ================================================================================================
    // Saved with the world
    // ================================================================================================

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
