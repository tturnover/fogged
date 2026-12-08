package com.fogged.air;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.compat.SableCompatibility;
import com.fogged.murk.PlaneSensor;

import java.util.ArrayDeque;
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
 * Every body of air under the murk: the air the rising murk traps on its own, and the rooms the air
 * compressors pump. One set of rules for both.
 *
 * <h2>An air body</h2>
 * A body is a space -- the cells its air can reach, found by {@link AirFill} -- and an amount of air in
 * it, in blocks of room at the surface's pressure. The air sits at the top; the murk fills in from
 * below, up to the body's air line ({@link Pocket#line}). Its <em>lip</em> is the top of its lowest way
 * out into the murk: the air can reach no lower, it would bubble out. A space with no way out is
 * <em>sealed</em>: nothing gets in or out.
 *
 * <ul>
 * <li><b>Air comes in</b> two ways. The rising murk traps it: when the surface climbs over a space that
 * holds air and closes off its last way out to the open air, the space is found and starts full. And a
 * compressor pumps it in ({@link #pump}), never more than fills the space down to its lip.</li>
 * <li><b>Air goes out</b> only through a hole. A block changing next to a body -- a door opened, a wall
 * broken -- measures it again. Its air stays what it was; only where it can go changes. A new way out
 * below the line lets the air out a little at a time ({@link Config#AIR_LEAK_RATE}) until the line is
 * up at the hole; a hole in the roof, or one to the open air, lets it all go the same way.</li>
 * <li><b>The murk weighs on it.</b> The deeper its line, the smaller its air is pressed (Boyle's law):
 * {@code P = 1 + depth / pocketDepthPerAtmosphere}, never under {@link Config#POCKET_MIN_VOLUME} of its
 * room. A sealed one cannot be pressed: the murk cannot get in. The press only goes one way: a falling
 * surface does not let the air back out, a compressor has to push the murk out again.</li>
 * </ul>
 * Nothing else takes air away: no power, no stall, no capacity. A sealed room holds its air for good.
 *
 * <h2>Finding trapped air</h2>
 * Air is only ever trapped where the surface has just risen, so only there is it looked for: each time
 * the murk's top layer climbs a block, the chunks about each player are searched in the layers it climbed
 * through, for open cells under a roof; each is the seed of one {@link AirFill}, whose walk marks the
 * whole space at once. A chunk away from every player when the surface rose is searched when one comes
 * back ({@link ModAttachments#POCKET_TOP}). The work is spread over ticks ({@link Config#POCKET_SCAN_BUDGET}).
 * A body whose way out the falling surface leaves in the open air lets go: its space is ordinary air.
 *
 * <h2>Ships</h2>
 * With Sable, a compressor on a ship pumps a body in the ship's plot: its cells are the plot's, and it is
 * looked at again every second, since a ship's blocks change, and other frames move against it, without
 * any block change. The murk does not press a ship's air, and its line runs level in the ship's frame.
 *
 * <p>Server side. {@link Shelter} asks here, so breathing, mobs and the scour all know a body's air from
 * the murk under its line.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirPockets {

    private AirPockets() {}

    private static final boolean SABLE = ModList.get().isLoaded("sable");

    /** One body of air. Server thread only. */
    public static final class Pocket {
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

        Pocket(int id, LongOpenHashSet cells, double lip, double air, boolean plot, boolean foreign, long[] leakPath) {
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
            for (long c : cells) {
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
            for (long c : cells) {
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
            for (long c : cells) {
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

    /** One dimension's bodies. */
    private static final class Dim {
        final Int2ObjectOpenHashMap<Pocket> byId = new Int2ObjectOpenHashMap<>();
        /** Cell -> the body it belongs to: every question about a spot is one lookup. */
        final Long2ObjectOpenHashMap<Pocket> index = new Long2ObjectOpenHashMap<>();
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
         * Cell -> a body whose way out into the murk runs through it ({@link Pocket#leakPath}): a door
         * shut there, under the body's air, shuts the body in, and it is measured again at once.
         */
        final Long2ObjectOpenHashMap<Pocket> ways = new Long2ObjectOpenHashMap<>();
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
        return Config.dimensionEnabled(level) && !Config.synced(Config.FLIP_FOG);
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
    static double surfaceFor(Level level, Pocket p) {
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
        List<String> out = new ArrayList<>();
        Dim dim = DIMS.get(level.dimension());
        if (dim == null) {
            return out;
        }
        for (Pocket p : dim.byId.values()) {
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (long c : p.cells) {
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
    public static Pocket at(Level level, BlockPos pos) {
        if (level.isClientSide) {
            return null;
        }
        Dim dim = DIMS.get(level.dimension());
        return dim == null ? null : dim.index.get(pos.asLong());
    }

    /** The body with id {@code id}, while it lasts; null once it has gone. Server only. */
    public static Pocket byId(Level level, int id) {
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

    /** The body whose air holds the world-space {@code point}, or null. A ship's is asked through its pose. */
    public static Pocket bodyAt(Level level, Vec3 point) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty() || level.isClientSide) {
            return null;
        }
        Pocket p = dim.index.get(BlockPos.asLong(Mth.floor(point.x), Mth.floor(point.y), Mth.floor(point.z)));
        if (p != null && !p.plot) {
            return p.airAt(point.y) ? p : null;
        }
        if (!SABLE) {
            return null;
        }
        for (Pocket s : dim.byId.values()) {
            if (!s.plot) {
                continue;
            }
            Vec3 at = SableCompatibility.toPlot(level, s.anchor, point);
            if (at == null) {
                continue;
            }
            Pocket q = dim.index.get(BlockPos.asLong(Mth.floor(at.x), Mth.floor(at.y), Mth.floor(at.z)));
            if (q != null && q.plot && q.airAt(at.y)) {
                return q;
            }
        }
        return null;
    }

    /**
     * True when the block at {@code pos} (in its own frame: plot space on a ship) is in a body's air or
     * forms part of its shell: the air reaches it, or touches one of its faces. So a torch on the wall, a
     * furnace set into it, and the floor the room stands on are all spared the murk. A block's cell
     * counts as air when its middle is above the line.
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
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (Pocket s : dim.byId.values()) {
            if (!s.foreign) {
                continue;
            }
            if (world == null) {
                world = PlaneSensor.worldCenter(level, pos);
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
        for (Direction d : Direction.values()) {
            n.setWithOffset(pos, d);
            if (inAir(dim, n.asLong()) || level.getBlockState(n).blocksMotion()) {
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
        for (Direction d : Direction.values()) {
            if (inAir(dim, BlockPos.offset(pos.asLong(), d))) {
                return true;
            }
        }
        return false;
    }

    private static boolean inAir(Dim dim, long cell) {
        Pocket p = dim.index.get(cell);
        return p != null && p.airAt(BlockPos.getY(cell) + 0.5);
    }

    /** Where a body really is: a ship's is far off in its plot, so ask the ship. */
    public static Vec3 worldAnchor(Level level, Pocket p) {
        Vec3 at = p.plot && SABLE ? SableCompatibility.worldCenter(level, p.anchor) : null;
        return at != null ? at : Vec3.atCenterOf(p.anchor);
    }

    /** The bodies with a cell within {@code range} blocks of {@code pos}, roughly. Server only. */
    public static List<Pocket> near(Level level, BlockPos pos, double range) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.byId.isEmpty()) {
            return List.of();
        }
        List<Pocket> out = new ArrayList<>();
        double r2 = range * range;
        Vec3 from = Vec3.atCenterOf(pos);
        for (Pocket p : dim.byId.values()) {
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
    public record Measure(AirFill.Result result, boolean vented, boolean capped, Pocket body, long[] leakPath) {}

    /**
     * Measure the space a compressor's {@code seeds} open into. A body already there is the one found --
     * one a little out of date is measured again soon. With {@code create}, a space that holds air and
     * has no body yet gets one, holding the air already clean in it (over the surface), or full when
     * {@code full}: a room saved sealed before bodies were. Server only.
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
        Pocket found = null;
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
        Pocket p = new Pocket(dim.nextId++, new LongOpenHashSet(held), sealed ? Double.NaN : lowest(fill.air(), held),
                full ? Double.MAX_VALUE : fill.clean().size(), plot, fill.foreign(), new long[0]);
        install(level, dim, p);
        return new Measure(r, fill.vented(), fill.capped(), p, new long[0]);
    }

    /** How much more air {@code p} takes before it bubbles out, in blocks at the surface's pressure. */
    public static double headroom(Level level, Pocket p) {
        return Math.max(0.0, limit(p, surfaceFor(level, p)) - p.air);
    }

    /**
     * Pump up to {@code blocks} of air into {@code p}, at the surface's pressure; returns how much it
     * took. It takes none past what fills it down to its lip -- the rest would bubble straight out.
     */
    public static double pump(Level level, Pocket p, double blocks) {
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
    private static double limit(Pocket p, double s) {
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

    // The surface moved: every body's air line follows its depth, and one whose way out is now in the
    // open air -- or, with none, that lies wholly over the surface -- lets go.
    //
    // The squeeze only goes one way. A deeper surface presses the air smaller; a shallower one does not
    // let it spread back out -- the murk it let in stays, and the line holds where it was, until a
    // compressor pushes it back out (or the lip comes clear and the body is gone). The air is cut to
    // what fills the room over the held line at the new depth, so the next rise squeezes from there.
    //
    // Each body by the murk's top over it (surfaceFor): the surface, a well's floor, or for a ship how deep
    // it sits now -- so a ship diving squeezes its rooms, and one coming up frees them.
    // How far the murk's top over a body has to move before it is squeezed again: a ship bobbing in
    // place does not settle its rooms every tick.
    private static final double SQUEEZE_STEP = 0.02;

    private static void resqueeze(ServerLevel level, Dim dim) {
        List<Pocket> gone = new ArrayList<>();
        for (Pocket p : dim.byId.values()) {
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
        for (Pocket p : gone) {
            remove(dim, p);
        }
    }

    // How many of the open faces of p's space onto the murk its air reaches: from a cell over its air
    // line, onto one under the murk's top over it (one over the top is clean air, as AirFill takes it:
    // the room's shape, never a way out). A face is open where neither block across it closes it
    // (AirFill.closes), as the fill measures. Found once a body leaks, its space being fixed for its
    // life; only its line and the surface move.
    /** Blocks of air a second {@code p} is losing through its holes now; 0 when it is not leaking. */
    public static double leakRate(Level level, Pocket p) {
        return p.leaking() ? Config.AIR_LEAK_RATE.get() * Math.max(1, holeFaces(level, p)) : 0.0;
    }

    private static int holeFaces(Level level, Pocket p) {
        if (p.holeY == null) {
            it.unimi.dsi.fastutil.ints.IntArrayList ys = new it.unimi.dsi.fastutil.ints.IntArrayList();
            BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
            BlockPos.MutableBlockPos n = new BlockPos.MutableBlockPos();
            // The other frames that help wall it in -- a ship's room roofed by another ship, a room in the
            // world closed by a hull -- as the fill asks them (AirFill.Others.blocks).
            AirFill.Others others = p.foreign && SABLE
                    ? com.fogged.compat.SableCompatibility.frames(level, List.of(new AirFill.Seed(p.anchor, Direction.UP)), p.cells.size())
                    : null;
            for (long c : p.cells) {
                at.set(c);
                for (Direction d : Direction.values()) {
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
        double perFace = Config.AIR_LEAK_RATE.get() / 20.0;
        List<Pocket> gone = null;
        List<Pocket> trim = null;
        for (Pocket p : dim.byId.values()) {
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
            for (Pocket p : gone) {
                remove(dim, p);
            }
        }
        if (trim != null) {
            for (Pocket p : trim) {
                LongOpenHashSet cells = new LongOpenHashSet();
                int keep = Mth.floor(p.lip);
                for (long c : p.cells) {
                    if (BlockPos.getY(c) >= keep) {
                        cells.add(c);
                    }
                }
                remove(dim, p);
                if (!cells.isEmpty()) {
                    install(level, dim, new Pocket(p.id, cells, p.lip, p.air, p.plot, p.foreign, new long[0]));
                }
            }
        }
    }

    // The least air `p` has while it is still a body: what fills its room over the surface, which is the
    // open air's anyway. A ship's goes on until it has none.
    private static double least(Pocket p, double s) {
        return Double.isNaN(s) ? 0.0 : p.volumeAbove(s);
    }

    // A ship's blocks change, and other frames move against a body, without a block change telling it:
    // those are measured again every so often.
    private static void recheckMoving(ServerLevel level, Dim dim) {
        long t = level.getGameTime();
        for (Pocket p : dim.byId.values()) {
            if ((p.plot || p.foreign) && Math.floorMod(t + p.id, MOVING_RECHECK) == 0) {
                dim.dirty.add(p.id);
            }
        }
    }

    /**
     * Where the air line of {@code p} sits with the surface at {@code s}: as high as it has to for the
     * room over it to be what its air, squeezed by the murk over the line, takes up. Found by halving:
     * the room over the line shrinks as the line rises, while the air needs more of it the shallower the
     * line, so they cross once. Air past what fills the whole space has bubbled out, and is let go; air
     * the open air over the surface holds anyway is never less than that.
     */
    static void settle(Pocket p, double s) {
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
    private static double airFor(Pocket p, double line, double s) {
        double room = p.volumeAbove(line);
        if (p.sealed()) {
            return room;
        }
        return room / Math.max(1.0 / pressure(line, s), Config.POCKET_MIN_VOLUME.get());
    }

    // The room the air of `p` takes up with its line at `line`: a sealed body's is fixed.
    private static double need(Pocket p, double line, double s) {
        if (p.sealed()) {
            return p.air;
        }
        return Math.max(p.air / pressure(line, s), p.air * Config.POCKET_MIN_VOLUME.get());
    }

    private static double pressure(double line, double s) {
        if (Double.isNaN(s)) {
            return 1.0;
        }
        return 1.0 + Math.max(0.0, s - line) / Config.POCKET_DEPTH_PER_ATMOSPHERE.get();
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
        for (Direction d : Direction.values()) {
            mark(dim, BlockPos.offset(pos, d));
        }
    }

    private static void mark(Dim dim, long cell) {
        Pocket p = dim.index.get(cell);
        if (p != null) {
            dim.dirty.add(p.id);
        }
        Pocket out = dim.ways.get(cell);
        if (out != null && out != p) {
            dim.dirty.add(out.id);
        }
    }

    // Walk each changed body's space again from its highest open cells. It keeps the air it had -- only
    // where that can go has changed.
    private static void refill(ServerLevel level, Dim dim) {
        int[] ids = dim.dirty.toIntArray();
        for (int k = 0; k < ids.length && k < REFILLS_PER_TICK; k++) {
            dim.dirty.remove(ids[k]);
            Pocket p = dim.byId.get(ids[k]);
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
            Pocket next = reshape(level, dim, fill, p);
            remove(dim, p);
            if (next != null) {
                install(level, dim, next);
            }
        }
    }

    /**
     * What {@code was} is after {@code fill} walked it again, keeping its id and its air. Still holding
     * air, it is what the fill holds -- with whatever of its old space lies under a new way out, for the
     * air there to go out of slowly rather than at once. Holding none any more (a hole in its roof, open
     * to the air, or grown past what is held), it keeps its old space and all its air goes, slowly.
     * Shut where it was open (a door closed under the line), the murk already in stays in.
     */
    private static Pocket reshape(ServerLevel level, Dim dim, AirFill fill, Pocket was) {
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
                for (long c : was.cells) {
                    if (BlockPos.getY(c) < lip && !held.contains(c) && open(level, at.set(c))
                            && (dim.index.get(c) == was || dim.index.get(c) == null)) {
                        held.add(c);
                    }
                }
            }
            double air = sealed != was.sealed() ? was.airVolume() : was.air;
            return new Pocket(was.id, held, lip, air, was.plot, fill.foreign(), fill.leakPath());
        }
        LongOpenHashSet kept = new LongOpenHashSet();
        for (long c : was.cells) {
            if (open(level, at.set(c))) {
                kept.add(c);
            }
        }
        if (kept.isEmpty()) {
            return null;
        }
        return new Pocket(was.id, kept, Double.POSITIVE_INFINITY, was.air, was.plot, fill.foreign() || was.foreign,
                fill.leakPath());
    }

    // Whether `fill` holds air: shut in, or open into the murk below the air -- not to the open air
    // above the surface, and not past the biggest space that holds any.
    /**
     * What the search would make of the space at {@code pos} now, step by step: for /fogged pockets
     * probe, to tell why a space the murk has closed over holds no air.
     */
    public static String probe(ServerLevel level, BlockPos pos) {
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
    private static List<AirFill.Seed> seeds(ServerLevel level, Pocket p) {
        List<AirFill.Seed> out = new ArrayList<>();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int y = p.top; y >= p.bottom && out.size() < REFILL_SEEDS; y--) {
            for (long c : p.cells) {
                if (BlockPos.getY(c) != y) {
                    continue;
                }
                at.set(c);
                if (open(level, at)) {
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
        int radius = Math.max(2, level.getServer().getPlayerList().getViewDistance());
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
        int budget = Config.POCKET_SCAN_BUDGET.get();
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
                    Pocket p = trapped(dim, fill);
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
    private static Pocket trapped(Dim dim, AirFill fill) {
        if (!traps(fill) || fill.foreign() || fill.air().isEmpty()) {
            return null;
        }
        LongOpenHashSet cells = new LongOpenHashSet(fill.air());
        cells.addAll(fill.clean()); // the room over the surface is the same air
        boolean sealed = fill.result() == AirFill.Result.SEALED;
        double lip = sealed ? Double.NaN : fill.airFloorY();
        return new Pocket(dim.nextId++, cells, lip, cells.size(), false, false, fill.leakPath());
    }

    private static boolean overlaps(Dim dim, Pocket p) {
        for (long c : p.cells) {
            if (dim.index.containsKey(c)) {
                return true;
            }
        }
        return false;
    }

    // Put `p` in, taking in the air of any body it has grown into (a wall knocked through between two).
    private static void install(ServerLevel level, Dim dim, Pocket p) {
        List<Pocket> joined = new ArrayList<>();
        for (long c : p.cells) {
            Pocket other = dim.index.get(c);
            if (other != null && other != p && !joined.contains(other)) {
                joined.add(other);
            }
        }
        for (Pocket other : joined) {
            p.air += other.air;
            remove(dim, other);
        }
        dim.byId.put(p.id, p);
        for (long c : p.cells) {
            dim.index.put(c, p);
        }
        for (long c : p.leakPath) {
            dim.ways.put(c, p);
        }
        settle(p, surfaceFor(level, p));
        dim.version++;
        dirty(dim);
    }

    private static void remove(Dim dim, Pocket p) {
        if (dim.byId.get(p.id) != p) {
            return;
        }
        dim.byId.remove(p.id);
        for (long c : p.cells) {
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
     * The bodies of one dimension, saved with it: the space, its lip and the air in it. Back the moment
     * the level loads -- before the scour sweeps a room's chunk and knocks its torches down. The line is
     * worked out again on load, from wherever the surface is by then.
     */
    static final class Saved extends SavedData {
        private final Dim dim;

        Saved(Dim dim) {
            this.dim = dim;
        }

        static Saved load(Dim dim, CompoundTag tag) {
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
                Pocket p = new Pocket(dim.nextId++, new LongOpenHashSet(LongArrayList.wrap(cells)), lip,
                        t.getDouble("Air"), t.getBoolean("Plot"), t.getBoolean("Foreign"), new long[0]);
                if (t.contains("Line")) {
                    p.line = t.getDouble("Line");
                } else {
                    settle(p, Double.NaN); // saved before lines were: unsqueezed, the first tick presses it
                }
                dim.byId.put(p.id, p);
                for (long c : p.cells) {
                    dim.index.put(c, p);
                }
            }
            // settled on the first tick: every body's pressedBy starts NaN
            return saved;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            ListTag list = new ListTag();
            for (Pocket p : dim.byId.values()) {
                CompoundTag t = new CompoundTag();
                t.putLongArray("Cells", p.cells.toLongArray());
                if (p.drains()) {
                    t.putBoolean("Drains", true);
                } else if (!p.sealed()) {
                    t.putDouble("Lip", p.lip);
                }
                t.putDouble("Air", p.air);
                t.putDouble("Line", p.line);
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
