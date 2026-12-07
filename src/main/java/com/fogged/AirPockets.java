package com.fogged;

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
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Air the rising murk traps on its own: the diving bell's air, with no compressor behind it.
 *
 * <p>The murk lies under its surface like a heavy liquid ({@link AirFill}). When the surface rises over a
 * space that holds air -- a house, a bell hung over the murk, a cave the band climbs past -- and closes
 * off its last way out to the open air, the air in it has nowhere to go and stays. What a space keeps is
 * what {@link AirFill} says it holds: everything over the top of its lowest way out into the murk (a door
 * keeps the air above the door's top; a door reaching the ceiling keeps none), or all of it for a space
 * with no way out at all. A space open to the air above the surface -- a chimney, a window still clear of
 * it -- floods as the surface climbs, as a U-tube does.
 *
 * <h2>Weight</h2>
 * The murk over a pocket presses its air into less room the deeper it lies, as water does a diving
 * bell's (Boyle's law): at the pocket's air line, {@code P = 1 + depth / pocketDepthPerAtmosphere}, and
 * the air takes {@code 1/P} of the room it took at the surface -- never less than
 * {@link Config#POCKET_MIN_VOLUME} of it. The murk comes up inside to fill the rest, so a pocket's air
 * line ({@link Pocket#line}) sits above its lip, and higher the deeper it is. A space with no way out
 * cannot be squeezed: the murk cannot get in.
 *
 * <h2>Finding them</h2>
 * Air is only ever trapped where the surface has just risen, so only there is it looked for: each time
 * the murk's top layer climbs a block, the chunks about each player are searched in the layers it climbed
 * through, for open cells under a roof; each is the seed of one {@link AirFill}, whose walk marks the
 * whole space at once. A chunk away from every player when the surface rose is searched when one comes
 * back ({@link ModAttachments#POCKET_TOP}). The work is spread over ticks ({@link Config#POCKET_SCAN_BUDGET}).
 *
 * <p>Pockets live on in their own right after that: a block changing next to one re-checks it (the air
 * it holds stays what it was, only where it can go changes); the surface moving re-squeezes all of them;
 * and one whose way out the falling surface leaves in the open air lets go, its space ordinary air again.
 *
 * <p>Server side, world frame only (not on Sable ships, yet). Asked by {@link AirtightRooms#isBreathable}
 * and {@link AirtightRooms#shelters} alongside the compressors' rooms, so everything that asks
 * {@link Shelter} -- breathing, mobs, the scour -- knows a pocket's air from the murk under its line.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirPockets {

    private AirPockets() {}

    /** One trapped space and the air in it. Server thread only. */
    public static final class Pocket {
        final int id;
        /** Every cell of the space over its lip: the air's and, under its line, the murk's that came in. */
        final LongOpenHashSet cells;
        /** Its lowest and highest block of height. */
        final int bottom;
        final int top;
        /** Cells per block of height, from {@link #bottom} up. */
        final int[] area;
        /** World height of the top of its lowest way out into the murk; NaN for a space with none. */
        final double lip;
        /**
         * The air in it: in blocks of room at the surface's pressure, for one the murk can get into; for a
         * sealed one, the room it takes up, which nothing can squeeze.
         */
        double air;
        /** World height of its air line: air above, murk below. */
        double line;

        Pocket(int id, LongOpenHashSet cells, double lip, double air) {
            this.id = id;
            this.cells = cells;
            this.lip = lip;
            this.air = air;
            int lo = Integer.MAX_VALUE;
            int hi = Integer.MIN_VALUE;
            for (long c : cells) {
                int y = BlockPos.getY(c);
                lo = Math.min(lo, y);
                hi = Math.max(hi, y);
            }
            bottom = lo;
            top = hi;
            area = new int[hi - lo + 1];
            for (long c : cells) {
                area[BlockPos.getY(c) - lo]++;
            }
            line = sealed() ? bottom : lip;
        }

        /** The room its air takes up now. */
        double airVolume() {
            return volumeAbove(line);
        }

        /** Whether the space has no way out at all: its air cannot be squeezed. */
        public boolean sealed() {
            return Double.isNaN(lip);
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

        public LongOpenHashSet cells() {
            return cells;
        }

        /** Blocks of room over world height {@code y}, a part layer counting its part. */
        double volumeAbove(double y) {
            double v = 0.0;
            for (int i = 0; i < area.length; i++) {
                double layer = bottom + i;
                v += area[i] * Mth.clamp(layer + 1.0 - y, 0.0, 1.0);
            }
            return v;
        }

        /** The room its air takes up now, as a share of the room over its lip: 1 full, less squeezed. */
        public double fullness() {
            double room = volumeAbove(sealed() ? bottom : lip);
            return room <= 0.0 ? 0.0 : volumeAbove(line) / room;
        }

        /** Whether the world-space height {@code y} in one of its cells is in its air. */
        boolean airAt(double y) {
            return y > line;
        }
    }

    /** One dimension's pockets. */
    private static final class Dim {
        final Int2ObjectOpenHashMap<Pocket> byId = new Int2ObjectOpenHashMap<>();
        /** Cell -> the pocket it belongs to: every question about a spot is one lookup. */
        final Long2ObjectOpenHashMap<Pocket> index = new Long2ObjectOpenHashMap<>();
        final ArrayDeque<Search> searches = new ArrayDeque<>();
        /** Pockets a block about changed, to look at again, oldest first. */
        final it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet dirty = new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet();
        /** Cells a search has walked since the queue last ran dry: one fill per space, not one per cell. */
        final LongOpenHashSet walked = new LongOpenHashSet();
        double lastSurface = Double.NaN;
        int nextId = 1;
        Saved saved;
        /** Goes up whenever a pocket appears, goes, or moves its line: what the clients are told follows it. */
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
    // Dirty pockets re-checked per tick, at most.
    private static final int REFILLS_PER_TICK = 8;
    // Seeds a re-check starts from: the pocket's highest open cells.
    private static final int REFILL_SEEDS = 8;

    private static boolean on(Level level) {
        return Config.ENABLE_AIR_POCKETS.get() && Config.dimensionEnabled(level)
                && !Config.synced(Config.FLIP_FOG);
    }

    // ================================================================================================
    // Questions
    // ================================================================================================

    /** The pocket the world cell {@code pos} belongs to, or null. Server only. */
    public static Pocket at(Level level, BlockPos pos) {
        if (level.isClientSide) {
            return null;
        }
        Dim dim = DIMS.get(level.dimension());
        return dim == null ? null : dim.index.get(pos.asLong());
    }

    /** True when the world-space {@code point} is in a pocket's air. Server only. */
    public static boolean isBreathable(Level level, Vec3 point) {
        if (level.isClientSide || !on(level)) {
            return false;
        }
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty()) {
            return false;
        }
        Pocket p = dim.index.get(BlockPos.asLong(Mth.floor(point.x), Mth.floor(point.y), Mth.floor(point.z)));
        return p != null && p.airAt(point.y);
    }

    /**
     * True when the block at {@code pos} is in a pocket's air or forms part of its shell, as
     * {@link AirtightRooms#shelters} has it for a room: the air reaches it or one of its faces. A block's
     * cell counts as air when its middle is above the line.
     */
    public static boolean shelters(Level level, BlockPos pos) {
        if (level.isClientSide || !on(level)) {
            return false;
        }
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.index.isEmpty()) {
            return false;
        }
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

    /** The pockets with a cell within {@code range} blocks of {@code pos}, roughly. Server only. */
    public static List<Pocket> near(Level level, BlockPos pos, double range) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.byId.isEmpty()) {
            return List.of();
        }
        List<Pocket> out = new ArrayList<>();
        double r2 = range * range;
        for (Pocket p : dim.byId.values()) {
            long any = p.cells.iterator().nextLong();
            double dx = BlockPos.getX(any) - pos.getX();
            double dy = BlockPos.getY(any) - pos.getY();
            double dz = BlockPos.getZ(any) - pos.getZ();
            if (dx * dx + dy * dy + dz * dz <= r2) {
                out.add(p);
            }
        }
        return out;
    }

    /** Goes up whenever the pockets of {@code level} change. */
    public static int version(Level level) {
        Dim dim = DIMS.get(level.dimension());
        return dim == null ? 0 : dim.version;
    }

    // ================================================================================================
    // The tick
    // ================================================================================================

    @SubscribeEvent
    static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !on(level)) {
            return;
        }
        Dim dim = DIMS.computeIfAbsent(level.dimension(), k -> new Dim());
        double surface = FogBand.surfaceY(level);
        if (surface != dim.lastSurface) {
            dim.lastSurface = surface;
            resqueeze(dim, surface);
        }
        refill(level, dim);
        sweep(level, dim);
        search(level, dim, surface);
    }

    // The surface moved: every pocket's air line follows its depth, and one whose way out is now in the
    // open air -- or, with none, that lies wholly over the surface -- lets go.
    //
    // The squeeze only goes one way. A deeper surface presses the air smaller; a shallower one does not
    // let it spread back out -- the murk it let in stays, and the line holds where it was, until a
    // compressor pushes it back out (or the lip comes clear and the pocket is gone). The air is cut to
    // what fills the room over the held line at the new depth, so the next rise squeezes from there.
    private static void resqueeze(Dim dim, double surface) {
        List<Pocket> gone = new ArrayList<>();
        for (Pocket p : dim.byId.values()) {
            if (p.sealed() ? p.bottom >= surface : p.lip > surface) {
                gone.add(p);
                continue;
            }
            double was = p.line;
            double had = p.air;
            settle(p, surface);
            if (!p.sealed() && p.line < was) {
                hold(p, was, surface);
            }
            if (was != p.line) {
                dim.version++;
            }
            if (had != p.air) {
                dirty(dim); // some of it bubbled out: what is saved changes
            }
        }
        for (Pocket p : gone) {
            remove(dim, p);
        }
    }

    /**
     * Where the air line of {@code p} sits with the surface at {@code surface}: as high as it has to for
     * the room over it to be what its air, squeezed by the murk over the line, takes up. Found by halving:
     * the room over the line shrinks as the line rises, while the air needs more of it the shallower the
     * line, so they cross once. Air past what the space holds over its lip -- pumped in, or left over
     * from a space made smaller -- has bubbled out of the lip, and is let go.
     */
    static void settle(Pocket p, double surface) {
        double floor = p.sealed() ? p.bottom : p.lip;
        double room = p.volumeAbove(floor);
        if (p.sealed()) {
            // Nothing gets in to squeeze it: its air takes the room it took, from the top down.
            p.air = Math.min(p.air, room);
            p.line = lineFor(p, floor, surface);
            return;
        }
        if (need(p, p.lip, surface) >= room) {
            // Full to the lip: what does not fit has gone out of it.
            double pressure = pressure(p.lip, surface);
            p.air = Math.min(p.air, Math.min(room * pressure, room / Config.POCKET_MIN_VOLUME.get()));
            p.line = p.lip;
            return;
        }
        p.line = lineFor(p, p.lip, surface);
    }

    // Keep the air line of `p` at `line` with the surface at `surface`: as much air as, at that depth,
    // takes up the room over it.
    private static void hold(Pocket p, double line, double surface) {
        double room = p.volumeAbove(line);
        p.air = room / Math.max(1.0 / pressure(line, surface), Config.POCKET_MIN_VOLUME.get());
        p.line = line;
    }

    // The height over `floor` where the room above meets what the air needs there.
    private static double lineFor(Pocket p, double floor, double surface) {
        if (p.volumeAbove(floor) <= need(p, floor, surface)) {
            return floor;
        }
        double lo = floor;
        double hi = p.top + 1.0;
        for (int i = 0; i < 32; i++) {
            double mid = (lo + hi) * 0.5;
            if (p.volumeAbove(mid) > need(p, mid, surface)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return (lo + hi) * 0.5;
    }

    // The room the air of `p` takes up with its line at `line`: a sealed pocket's is fixed.
    private static double need(Pocket p, double line, double surface) {
        if (p.sealed()) {
            return p.air;
        }
        return Math.max(p.air / pressure(line, surface), p.air * Config.POCKET_MIN_VOLUME.get());
    }

    private static double pressure(double line, double surface) {
        return 1.0 + Math.max(0.0, surface - line) / Config.POCKET_DEPTH_PER_ATMOSPHERE.get();
    }

    // ================================================================================================
    // Block changes
    // ================================================================================================

    // A block changed next to a pocket's cells, or in one: look at it again on the next tick. Doors and
    // trapdoors come through here too, so opening one under the line lets the air out at once.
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
    }

    // Walk each changed pocket's space again from its highest open cells. It keeps the air it had --
    // only where that can go has changed -- so a wall knocked out under the line lowers the lip and the
    // air that no longer fits bubbles away, while a hole in the roof lets all of it go.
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
            Pocket next = pocketOf(dim, fill, p);
            remove(dim, p);
            if (next != null) {
                install(level, dim, next);
            }
        }
    }

    // The pocket's highest cells something can still stand in, to walk its space again from.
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
        int top = FogBand.bandTopY(level);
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

    // Work through the queued searches, as many cells of fill as the budget allows this tick.
    private static void search(ServerLevel level, Dim dim, double surface) {
        if (dim.searches.isEmpty()) {
            dim.walked.clear();
            return;
        }
        int budget = Config.POCKET_SCAN_BUDGET.get();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        while (budget > 0 && !dim.searches.isEmpty()) {
            Search s = dim.searches.peek();
            LevelChunk chunk = level.getChunkSource().getChunkNow(s.cx, s.cz);
            if (chunk == null) {
                dim.searches.poll(); // gone again: its POCKET_TOP is already caught up, so let it be
                continue;
            }
            while (budget > 0 && s.y <= s.toY) {
                int x = (s.cx << 4) + (s.i & 15);
                int z = (s.cz << 4) + (s.i >> 4);
                at.set(x, s.y, z);
                budget -= 1;
                if (candidate(level, dim, chunk, at, surface)) {
                    AirFill fill = AirFill.run(level, List.of(new AirFill.Seed(at.immutable(), Direction.DOWN)),
                            Config.POCKET_MAX_VOLUME.get());
                    budget -= fill.order().size();
                    dim.walked.addAll(fill.order());
                    Pocket p = pocketOf(dim, fill, null);
                    // A walk from under a pocket (a bell straddling two chunks, searched one after the
                    // other) finds the same space again: it already holds its air, so nothing new is
                    // trapped. Only a re-check joins one pocket's air to another's.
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
                dim.searches.poll();
            }
        }
    }

    // A cell air can be trapped in: open, under something (not out under the sky), under the surface,
    // and part of no space already looked at or already holding air.
    private static boolean candidate(ServerLevel level, Dim dim, LevelChunk chunk, BlockPos pos, double surface) {
        if (pos.getY() + 0.5 >= surface || pos.getY() < level.getMinBuildHeight()) {
            return false;
        }
        long key = pos.asLong();
        if (dim.walked.contains(key) || dim.index.containsKey(key)) {
            return false;
        }
        if (pos.getY() >= chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX() & 15, pos.getZ() & 15)) {
            return false; // nothing over it: the murk came straight down on it
        }
        return open(level, pos) && !AirtightRooms.holds(level, pos);
    }

    // Empty enough for air to stand in: nothing with a collision shape, and no liquid.
    private static boolean open(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getFluidState().isEmpty() && state.getCollisionShape(level, pos).isEmpty();
    }

    /**
     * The pocket {@code fill} makes, or null when it makes none: a space with no way out at all, or one
     * whose air holds over its lowest way out into the murk, that is open nowhere to the air above the
     * surface, all in the world's own frame and no bigger than {@link Config#POCKET_MAX_VOLUME}.
     *
     * <p>New, it holds all its room over the lip: air trapped at the surface's own pressure. Walked again
     * from {@code was}, it keeps the air {@code was} had -- as it stands now, should the space have been
     * shut or opened: shut (a door closed under the line), the murk already in stays in, so the air keeps
     * the room it takes up now; opened, that room's worth of air at the surface's pressure is what the
     * murk can now squeeze.
     */
    private static Pocket pocketOf(Dim dim, AirFill fill, Pocket was) {
        AirFill.Result r = fill.result();
        boolean held = r == AirFill.Result.SEALED || (r == AirFill.Result.PARTIAL && fill.spilled());
        if (!held || fill.vented() || fill.capped() || fill.foreign() || fill.air().isEmpty()) {
            return null;
        }
        LongOpenHashSet cells = new LongOpenHashSet(fill.air());
        cells.addAll(fill.clean()); // the room over the surface is the same air
        boolean sealed = r == AirFill.Result.SEALED;
        double lip = sealed ? Double.NaN : fill.airFloorY();
        double air = was == null ? cells.size() : sealed != was.sealed() ? was.airVolume() : was.air;
        return new Pocket(dim.nextId++, cells, lip, air);
    }

    private static boolean overlaps(Dim dim, Pocket p) {
        for (long c : p.cells) {
            if (dim.index.containsKey(c)) {
                return true;
            }
        }
        return false;
    }

    // Put `p` in, taking in the air of any pocket it has grown into (a wall knocked through between two).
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
        settle(p, FogBand.surfaceY(level));
        dim.version++;
        dirty(dim);
    }

    private static void remove(Dim dim, Pocket p) {
        if (dim.byId.remove(p.id) == null) {
            return;
        }
        for (long c : p.cells) {
            if (dim.index.get(c) == p) {
                dim.index.remove(c);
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
     * The pockets of one dimension, saved with it: the space, its lip and the air in it. The line is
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
                double lip = t.contains("Lip") ? t.getDouble("Lip") : Double.NaN;
                Pocket p = new Pocket(dim.nextId++, new LongOpenHashSet(LongArrayList.wrap(cells)), lip,
                        t.getDouble("Air"));
                dim.byId.put(p.id, p);
                for (long c : p.cells) {
                    dim.index.put(c, p);
                }
            }
            dim.lastSurface = Double.NaN; // settled on the first tick
            return saved;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            ListTag list = new ListTag();
            for (Pocket p : dim.byId.values()) {
                CompoundTag t = new CompoundTag();
                t.putLongArray("Cells", p.cells.toLongArray());
                if (!p.sealed()) {
                    t.putDouble("Lip", p.lip);
                }
                t.putDouble("Air", p.air);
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
