package com.fogged.air;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import com.fogged.AirConfig;
import java.util.List;
import com.fogged.registry.ModAttachments;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import static com.fogged.air.AirPocketPressure.*;
import static com.fogged.air.AirPockets.*;
import static com.fogged.air.AirPocketReshape.*;
import static com.fogged.air.AirPocketsSaved.*;
import static com.fogged.air.AirPocketMeasure.*;
import static com.fogged.air.AirPocketDebug.*;

/** Finds new air pockets: sweeps loaded chunks for trapped air under the surface and takes the nearest candidates first. */
final class AirPocketSearch {
    private AirPocketSearch() {
    }

    /** The layers {@code fromY..toY} of one chunk still to search, and how far into them it has got. */
    static final class Search {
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

    // A slice of the chunks about each player a tick: one whose surface rose since it was last looked
    // at is queued for a search through the layers it rose through; one it fell in is noted as such, so
    // the next rise is searched from where the surface then stood.
    static void sweep(ServerLevel level, Dim dim) {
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
    static void search(ServerLevel level, Dim dim, double surface) {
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
                            AirConfig.POCKET_MAX_VOLUME.get(), tooBig);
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
    static Search nearest(ServerLevel level, List<Search> searches) {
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
    static boolean candidate(ServerLevel level, Dim dim, LevelChunk chunk, BlockPos pos, double surface) {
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
    static boolean open(Level level, BlockPos pos) {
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
    static AirBody trapped(Dim dim, AirFill fill) {
        if (!traps(fill) || fill.foreign() || fill.air().isEmpty()) {
            return null;
        }
        LongOpenHashSet cells = new LongOpenHashSet(fill.air());
        cells.addAll(fill.clean()); // the room over the surface is the same air
        boolean sealed = fill.result() == AirFill.Result.SEALED;
        double lip = sealed ? Double.NaN : fill.airFloorY();
        return new AirBody(dim.nextId++, cells, lip, cells.size(), false, false, fill.leakPath());
    }

    static boolean overlaps(Dim dim, AirBody p) {
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            if (dim.index.containsKey(c)) {
                return true;
            }
        }
        return false;
    }

}
