package com.fogged.render;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.phys.Vec3;

// Where the waterline actually touches something, cached per chunk, so foam particles can be thrown
// anywhere in the loaded world rather than inside a radius around the camera.
//
// The waterline map (WaterlineMap) is a camera-centred grid capped at 192 blocks, and emitting from it
// meant foam stopped a short way out and visibly travelled with the player. This is the same idea
// Particular uses for waterfall spray: find the interesting columns once, remember them per chunk, and
// emit from the remembered set. A site is an OPEN column (the surface exists there) with at least one
// closed neighbour -- exactly the block edge the painted foam ring is drawn around.
//
// Scanning is spread over ticks and each chunk is refreshed on a slow rotation, so nothing here is a
// frame cost: a chunk's waterline only changes when someone builds at the boundary, or when the
// boundary itself drifts a whole block, and the latter clears the cache outright.
public final class FoamSites {

    // How far out sites are kept, bounded by the render distance -- past that the chunks are not
    // loaded and there is nothing to scan.
    private static final int MAX_REACH_BLOCKS = 128;
    private static final int CHUNKS_PER_TICK = 8;      // scan budget
    private static final int RESCAN_INTERVAL = 200;    // ticks before a cached chunk is refreshed
    private static final int SPAWN_ATTEMPTS = 20;      // sites picked per tick, one particle each

    // Sites of one chunk, packed as (weight << 8 | localX << 4 | localZ) -- a chunk holds at most 256
    // columns, so a byte each rather than a BlockPos per site, and the short's four spare bits carry how
    // strongly the site counts (see WEIGHT_STEPS). Twelve bits used of sixteen, so the value stays
    // positive and no masking games are needed on the way out.
    private record Sites(short[] packed, long scannedTick) {
    }

    // Resolution of a site's weight, in the four bits above the coordinates: 0 is nothing, 15 is a
    // column the surface runs straight through.
    private static final int WEIGHT_STEPS = 15;

    private static final Long2ObjectOpenHashMap<Sites> cache = new Long2ObjectOpenHashMap<>();
    private static final LongArrayList active = new LongArrayList();
    private static int cachedBoundaryY = Integer.MIN_VALUE;
    // The rows the foam band covered when the cache was filled. The surface sits at a fractional height,
    // so these slide as it drifts inside its own row and change outright when the reach is edited -- and
    // a scan taken over a different set of rows is wrong everywhere, so it is thrown away.
    private static int cachedBandLow = Integer.MIN_VALUE;
    private static int cachedBandHigh = Integer.MIN_VALUE;
    private static int cachedWellsVersion = Integer.MIN_VALUE;

    private FoamSites() {
    }

    /** Number of chunks currently holding sites, for the debug HUD. */
    public static int cachedChunks() {
        return cache.size();
    }

    /**
     * Refresh part of the cache and throw this tick's foam. Called once per tick while the camera is
     * near the surface.
     */
    static void tick(Level level, Vec3 cam, int boundaryY, double surfaceY, double band,
                     ParticleOptions foam, RandomSource rnd) {
        int low = WaterlineMap.bandLow(surfaceY, band);
        int high = WaterlineMap.bandHigh(surfaceY, band);
        if (boundaryY != cachedBoundaryY || low != cachedBandLow || high != cachedBandHigh
                || MurkSurfaces.version() != cachedWellsVersion) {
            // The boundary moved a whole block, or the band grew, shrank or slid onto another row:
            // either way every cached waterline was taken over the wrong set of rows.
            cache.clear();
            cachedBoundaryY = boundaryY;
            cachedBandLow = low;
            cachedBandHigh = high;
            cachedWellsVersion = MurkSurfaces.version(); // a well's floor is surface the scan reads too
        }
        int reach = reach(level);
        scanSome(level, cam, boundaryY, surfaceY, band, reach);
        emit(level, cam, reach, surfaceY, foam, rnd);
    }

    private static int reach(Level level) {
        int renderBlocks = net.minecraft.client.Minecraft.getInstance().options.getEffectiveRenderDistance() * 16;
        return Math.min(renderBlocks, MAX_REACH_BLOCKS);
    }

    // Walk the chunks in range, scanning the ones with no entry and refreshing the stalest of the rest,
    // a few per tick. Entries for chunks that have left the range are dropped so the map stays bounded.
    private static void scanSome(Level level, Vec3 cam, int boundaryY, double surfaceY, double band,
            int reach) {
        int chunkReach = (reach >> 4) + 1;
        int camChunkX = Mth.floor(cam.x) >> 4;
        int camChunkZ = Mth.floor(cam.z) >> 4;
        long tick = level.getGameTime();

        cache.keySet().removeIf(key -> {
            int dx = ChunkPos.getX(key) - camChunkX;
            int dz = ChunkPos.getZ(key) - camChunkZ;
            return Math.abs(dx) > chunkReach || Math.abs(dz) > chunkReach;
        });

        int budget = CHUNKS_PER_TICK;
        for (int dz = -chunkReach; dz <= chunkReach && budget > 0; dz++) {
            for (int dx = -chunkReach; dx <= chunkReach && budget > 0; dx++) {
                long key = ChunkPos.asLong(camChunkX + dx, camChunkZ + dz);
                Sites have = cache.get(key);
                if (have != null && tick - have.scannedTick() < RESCAN_INTERVAL) {
                    continue;
                }
                if (scanChunk(level, key, boundaryY, surfaceY, band, tick)) {
                    budget--;
                }
            }
        }
    }

    // Scan one chunk's boundary row. Returns false without spending budget when the chunk is not
    // loaded -- there is nothing to look at and no point coming back for it this tick.
    private static boolean scanChunk(Level level, long key, int boundaryY, double surfaceY,
            double band, long tick) {
        int chunkX = ChunkPos.getX(key);
        int chunkZ = ChunkPos.getZ(key);
        ChunkAccess chunk = level.getChunkSource().getChunk(chunkX, chunkZ, false);
        if (chunk == null) {
            return false;
        }
        int baseX = chunkX << 4;
        int baseZ = chunkZ << 4;


        // How strongly each column blocks the surface, over the chunk plus a one-block border so a
        // column on the chunk edge can see the neighbour it borders without a second lookup per side.
        // 1 where the boundary row itself is closed, and the band row's lesser weight where only that
        // is -- so something sitting just clear of the surface still rings it, just more faintly.
        float[] closed = new float[18 * 18];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = -1; z <= 16; z++) {
            for (int x = -1; x <= 16; x++) {
                // The boundary row first, at full weight; then the rest of the band, and only while a
                // row could still raise the answer -- a full-weight hit ends the column outright.
                // Each column at its own surface, as the foam map takes it (WaterlineMap.reseedColumn).
                double sy = MurkSurfaces.at(baseX + x + 0.5, baseZ + z + 0.5, MurkSurfaces.eyeY(), surfaceY);
                int by = sy == surfaceY ? boundaryY : MurkSurfaces.row(sy);
                float w = 0.0F;
                for (int y = WaterlineMap.bandLow(sy, band); y <= WaterlineMap.bandHigh(sy, band) && w < 1.0F; y++) {
                    float rowWeight = y == by
                            ? 1.0F
                            : WaterlineMap.bandFalloff(WaterlineMap.rowGap(sy, y), band);
                    if (rowWeight <= w) {
                        continue;
                    }
                    pos.set(baseX + x, y, baseZ + z);
                    if (WaterlineMap.columnClosed(level.getBlockState(pos))) {
                        w = rowWeight;
                    }
                }
                closed[(z + 1) * 18 + (x + 1)] = w;
            }
        }

        short[] sites = new short[256];
        int count = 0;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = (z + 1) * 18 + (x + 1);
                if (closed[i] >= 1.0F) {
                    continue; // no surface here, so nothing for foam to sit on
                }
                // The site is as strong as the strongest thing it borders.
                float edge = Math.max(Math.max(closed[i - 1], closed[i + 1]),
                        Math.max(closed[i - 18], closed[i + 18]));
                if (edge <= 0.0F) {
                    continue;
                }
                int w = Math.max(1, Math.round(edge * WEIGHT_STEPS));
                sites[count++] = (short) ((w << 8) | (x << 4) | z);
            }
        }

        if (count == 0) {
            cache.put(key, new Sites(EMPTY, tick));
        } else {
            short[] trimmed = new short[count];
            System.arraycopy(sites, 0, trimmed, 0, count);
            cache.put(key, new Sites(trimmed, tick));
        }
        return true;
    }

    private static final short[] EMPTY = new short[0];

    // Throw a few particles from remembered sites. Chunks are drawn from uniformly rather than
    // positions from the whole area, so the budget lands on waterline instead of mostly on open ground
    // -- the reason a plain scatter had to be widened and thinned to reach any distance at all.
    private static void emit(Level level, Vec3 cam, int reach, double surfaceY,
                             ParticleOptions foam, RandomSource rnd) {
        active.clear();
        for (var entry : cache.long2ObjectEntrySet()) {
            if (entry.getValue().packed().length > 0) {
                active.add(entry.getLongKey());
            }
        }
        if (active.isEmpty()) {
            return;
        }
        for (int i = 0; i < SPAWN_ATTEMPTS; i++) {
            long key = active.getLong(rnd.nextInt(active.size()));
            short[] sites = cache.get(key).packed();
            short packed = sites[rnd.nextInt(sites.length)];
            // A site the surface only nearly touches throws that much less often than one it runs
            // through -- the band's falloff, spent here as a chance rather than as a strength, since a
            // particle is either thrown or it is not.
            int weight = (packed >> 8) & 0xF;
            if (weight < WEIGHT_STEPS && rnd.nextInt(WEIGHT_STEPS) >= weight) {
                continue;
            }
            double wx = (ChunkPos.getX(key) << 4) + ((packed >> 4) & 0xF) + rnd.nextDouble();
            double wz = (ChunkPos.getZ(key) << 4) + (packed & 0xF) + rnd.nextDouble();
            // A chunk can straddle the reach, so the site itself is checked rather than its chunk.
            if (Math.abs(wx - cam.x) > reach || Math.abs(wz - cam.z) > reach) {
                continue;
            }
            double sy = MurkSurfaces.at(wx, wz, MurkSurfaces.eyeY(), surfaceY);
            if (sy == surfaceY && (AirtightView.inRoom(BlockPos.containing(wx, sy + 0.05, wz))
                    || AirtightView.surfaceOverRoom(level, wx, wz))) {
                continue; // a sealed room's air throws no murk
            }
            level.addParticle(foam, wx, sy + 0.05, wz, 0.0, 0.0, 0.0);
        }
    }
}
