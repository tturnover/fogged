package com.fogged.worldgen;

import com.fogged.Config;
import com.fogged.WorldgenConfig;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import static com.fogged.worldgen.KarstRock.*;
import static com.fogged.worldgen.KarstShape.*;
import static com.fogged.worldgen.KarstCarver.*;
import static com.fogged.worldgen.KarstPillarsFeature.*;

/** Where karst pillar groups and their towers stand: the group grid, spawn anchor, tower rolls and nearest-group search. */
public final class KarstPlacement {
    private KarstPlacement() {
    }

    /**
     * One group of towers, laid out from its own midpoint so a ridge can run longer than the grid spacing
     * and read as a coastline. Everything comes from the seed and its cell.
     */
    record Group(double anchorX, double anchorZ, boolean ridge, double dirX, double dirZ,
            double halfLength, double isleRadius, long key) {

        /** How far from the anchor this group can put a tower's centre. */
        double extent() {
            return ridge ? halfLength + RIDGE_WANDER : isleRadius;
        }

        boolean reaches(int chunkMinX, int chunkMinZ, double towerReach) {
            double r = extent() + towerReach;
            return anchorX + r >= chunkMinX && anchorX - r <= chunkMinX + 15
                    && anchorZ + r >= chunkMinZ && anchorZ - r <= chunkMinZ + 15;
        }
    }

    // Where vanilla will put the world spawn, to within a hundred blocks: the climate sampler's spawn
    // search, a pure function of the seed. Cached on the seed, as that search is far too costly per chunk.
    record SpawnAnchor(long seed, int x, int z) {}

    public static BlockPos spawnAnchor(long seed, net.minecraft.world.level.biome.Climate.Sampler sampler) {
        SpawnAnchor cached = spawnAnchor;
        if (cached == null || cached.seed() != seed) {
            BlockPos found = sampler.findSpawnPosition(); // BlockPos.ZERO when the source has no spawn target
            // Vanilla settles on the middle of that position's chunk before it starts walking.
            cached = new SpawnAnchor(seed, (found.getX() & ~15) + 8, (found.getZ() & ~15) + 8);
            spawnAnchor = cached;
        }
        return new BlockPos(cached.x(), 0, cached.z());
    }

    // The group whose cell this is, jittered well inside it so the grid never shows. Crests may cross;
    // groups are made rare instead, and spacing governs it.
    static Group groupAt(long seed, int gx, int gz, int spacing, BlockPos spawn) {
        assert spacing > 0 : "group spacing " + spacing;
        assert spawn != null : "group without a spawn";
        RandomSource rnd = RandomSource.create(mix(seed, gx, gz, 0x6C0A9DL));
        double margin = spacing * 0.2;
        double anchorX = gx * (double) spacing + margin + rnd.nextDouble() * (spacing - margin * 2.0);
        double anchorZ = gz * (double) spacing + margin + rnd.nextDouble() * (spacing - margin * 2.0);

        // The cell holding the spawn plants its group right next to it, so a new world always starts
        // in sight of one instead of possibly thousands of blocks from the nearest.
        //
        // Drawn from a random source of its own rather than from the one above, so switching this off
        // leaves the rest of the cell's group -- which way it runs, how long it is -- exactly as it
        // would otherwise have been, and only moves it back onto the ordinary jitter.
        if (WorldgenConfig.PILLAR_SPAWN_GROUP.get()
                && gx == Math.floorDiv(spawn.getX(), spacing) && gz == Math.floorDiv(spawn.getZ(), spacing)) {
            RandomSource near = RandomSource.create(mix(seed, 0, 0, 0x59A00EL));
            double angle = near.nextDouble() * Math.PI * 2.0;
            double radius = SPAWN_RADIUS * Math.sqrt(near.nextDouble());
            anchorX = spawn.getX() + Math.cos(angle) * radius;
            anchorZ = spawn.getZ() + Math.sin(angle) * radius;
        }

        boolean ridge = rnd.nextDouble() < WorldgenConfig.PILLAR_RIDGE_CHANCE.get();

        double angle = rnd.nextDouble() * Math.PI; // a line, so half a turn covers every direction
        int lengthMin = RIDGE_LENGTH_MIN;
        int lengthMax = Math.max(lengthMin, RIDGE_LENGTH_MAX);
        double length = lengthMin + rnd.nextDouble() * (lengthMax - lengthMin);
        return new Group(anchorX, anchorZ, ridge, Math.cos(angle), Math.sin(angle), length * 0.5,
                ISLE_RADIUS, mix(seed, gx, gz, 0x6C0A9DL));
    }

    static int towerCount(Group group) {
        if (group.ridge()) {
            return Math.max(1, Mth.floor(group.halfLength() * 2.0 / ridgeStep()) + 1);
        }
        double r = group.isleRadius();
        return Math.max(1, Mth.floor(Math.PI * r * r / (ISLE_STEP * ISLE_STEP)));
    }

    static double ridgeStep() {
        double mean = WorldgenConfig.PILLAR_RADIUS_MIN.get() + Math.max(WorldgenConfig.PILLAR_RADIUS_MIN.get(),
                WorldgenConfig.PILLAR_RADIUS_MAX.get());
        return Math.max(4.0, mean * RIDGE_STEP_OF_DIAMETER);
    }

    // The group's i-th tower, or null where it skips one. A ridge tower rolls its own build as a lone
    // isle does, so a crest is a run of towers grown together and not a fin.
    static Tower towerOf(long seed, Group group, int index, double waterMark,
            int minBuildHeight, int maxBuildHeight) {
        RandomSource rnd = RandomSource.create(mix(group.key(), index, 0, 0x70B3E5L));
        if (group.ridge()) {
            if (rnd.nextDouble() < RIDGE_GAP_CHANCE) {
                return null; // a notch in the crest
            }
        } else if (rnd.nextDouble() >= DENSITY) {
            return null;
        }

        double baseX;
        double baseZ;
        if (group.ridge()) {
            double step = ridgeStep();
            double along = -group.halfLength() + index * step + (rnd.nextDouble() - 0.5) * step * 0.5;
            double across = (rnd.nextDouble() - 0.5) * 2.0 * RIDGE_WANDER;
            baseX = group.anchorX() + group.dirX() * along - group.dirZ() * across;
            baseZ = group.anchorZ() + group.dirZ() * along + group.dirX() * across;
        } else {
            // Square-rooted so the scatter is even over the disc instead of piling into the middle.
            double r = group.isleRadius() * Math.sqrt(rnd.nextDouble());
            double a = rnd.nextDouble() * Math.PI * 2.0;
            baseX = group.anchorX() + Math.cos(a) * r;
            baseZ = group.anchorZ() + Math.sin(a) * r;
        }
        return buildTower(rnd, baseX, baseZ, waterMark, minBuildHeight, maxBuildHeight, group.ridge());
    }

    // Everything about a tower's own build, rolled the same way wherever it stands.
    static Tower buildTower(RandomSource rnd, double baseX, double baseZ, double waterMark,
            int minBuildHeight, int maxBuildHeight, boolean ridge) {
        int bottomY = minBuildHeight + 1; // +1 leaves the bedrock floor itself alone
        // The top is rolled between two offsets from the high-water mark, the lower of which may be
        // under it; a pair the wrong way round is read as the range it was meant to be.
        int a = WorldgenConfig.PILLAR_TOP_MIN.getAsInt();
        int b = WorldgenConfig.PILLAR_TOP_MAX.getAsInt();
        int topMin = Math.min(a, b);
        int topMax = Math.max(a, b);
        int topY = Mth.floor(waterMark) + topMin + rnd.nextInt(topMax - topMin + 1);
        topY = Math.min(topY, maxBuildHeight - 1);
        if (topY <= bottomY) {
            return null;
        }

        double radiusMin = WorldgenConfig.PILLAR_RADIUS_MIN.get();
        double radiusMax = Math.max(radiusMin, WorldgenConfig.PILLAR_RADIUS_MAX.get());
        double radius = radiusMin + rnd.nextDouble() * (radiusMax - radiusMin);

        // Lean: a random direction, a random amount up to the configured limit. Held as the horizontal
        // drift per block of height, which is all the placement loop needs.
        double tilt = Math.toRadians(WorldgenConfig.PILLAR_TILT.get()) * rnd.nextDouble();
        double azimuth = rnd.nextDouble() * Math.PI * 2.0;
        double driftX = Math.tan(tilt) * Math.cos(azimuth);
        double driftZ = Math.tan(tilt) * Math.sin(azimuth);

        double[] lumpPhase = new double[LUMP_ORDERS.length];
        for (int i = 0; i < lumpPhase.length; i++) {
            lumpPhase[i] = rnd.nextDouble() * Math.PI * 2.0;
        }
        long strataSeed = rnd.nextLong();
        double strataTotal = STRATA_TOTAL_MIN + rnd.nextDouble() * (STRATA_TOTAL_MAX - STRATA_TOTAL_MIN);
        double strataFine = STRATA_FINE_MIN + rnd.nextDouble() * (STRATA_FINE_MAX - STRATA_FINE_MIN);
        double strataCoarse = STRATA_COARSE_MIN + rnd.nextDouble() * (STRATA_COARSE_MAX - STRATA_COARSE_MIN);
        double strataEase = STRATA_EASE_MIN + rnd.nextDouble() * (STRATA_EASE_MAX - STRATA_EASE_MIN);
        double strataBlend = 0.3 + rnd.nextDouble() * 0.4;

        // Where this tower sits between the two references: 0 is a rounded, lumpy karst stack, 1 a
        // sheer flat-faced column. Squared, so most of a group leans karst and the hard-edged columns
        // are the exception that stands out.
        double facetStrength = rnd.nextDouble() * rnd.nextDouble();
        double taper = TAPER_MAX - (TAPER_MAX - TAPER_MIN) * facetStrength;
        double domeRadii = DOME_RADII_MAX - (DOME_RADII_MAX - DOME_RADII_MIN) * facetStrength;
        double dome = Mth.clamp(radius * domeRadii / (topY - bottomY), 0.01, DOME_FRACTION_MAX);
        int facetSides = FACET_SIDES_MIN + rnd.nextInt(FACET_SIDES_MAX - FACET_SIDES_MIN + 1);
        double facetPhase = rnd.nextDouble() * Math.PI * 2.0;

        // A columnar tower does not turn at all; a karst one turns gently.
        double twist = TWIST_PER_BLOCK_MAX * (1.0 - facetStrength);

        Ledge[] ledges = rollLedges(rnd, bottomY, topY, radius, waterMark);

        return new Tower(baseX, baseZ, bottomY, topY, radius, driftX, driftZ, lumpPhase,
                strataSeed, strataTotal, strataFine, strataCoarse, strataEase, strataBlend,
                twist, taper, dome, facetSides, facetStrength, facetPhase, ledges, ridge);
    }

    // The benches on one tower's flanks. Kept clear of the very bottom and the cap, so a bench always
    // has tower above and below it and reads as a step rather than a skirt or a brim.
    static Ledge[] rollLedges(RandomSource rnd, int bottomY, int topY, double radius,
            double waterMark) {
        int most = LEDGES;
        if (most <= 0) {
            return NO_LEDGES;
        }
        // Only along the stretch that is actually seen and can actually be green. Spread evenly from
        // bedrock up, nearly every bench landed a hundred blocks down -- buried in the terrain the
        // tower was driven through, and far below the line where anything grows.
        int low = Math.max(bottomY + 8, Mth.floor(waterMark) - GREENERY_DEPTH - 8);
        int high = topY - 6;
        if (high <= low) {
            return NO_LEDGES;
        }
        int count = rnd.nextInt(most + 1);
        Ledge[] ledges = new Ledge[count];
        for (int i = 0; i < count; i++) {
            ledges[i] = new Ledge(
                    low + rnd.nextInt(high - low),
                    LEDGE_THICKNESS_MIN + rnd.nextInt(LEDGE_THICKNESS_MAX - LEDGE_THICKNESS_MIN + 1),
                    rnd.nextDouble() * Math.PI * 2.0,
                    LEDGE_HALF_WIDTH_MIN + rnd.nextDouble() * (LEDGE_HALF_WIDTH_MAX - LEDGE_HALF_WIDTH_MIN),
                    radius * (LEDGE_EXTRA_MIN + rnd.nextDouble() * (LEDGE_EXTRA_MAX - LEDGE_EXTRA_MIN)));
        }
        return ledges;
    }

    /** What became of one group's towers, for the {@code /fogged pillars} diagnostic. */
    public record GroupReport(boolean ridge, double anchorX, double anchorZ, int considered,
            int skippedByChance, int placed) {}

    /** Walks the group nearest {@code (x, z)} exactly as generation would, and counts the outcomes. */
    public static GroupReport report(ServerLevel level, int x, int z) {
        assert level != null : "report without a level";
        assert !level.isClientSide() : "report on the client";
        double waterMark = com.fogged.murk.MurkSchedule.peakHeight();
        int spacing = WorldgenConfig.PILLAR_GROUP_SPACING.getAsInt();
        long seed = level.getSeed();
        BlockPos spawn = spawnAnchor(seed, sampler(level));
        Group group = groupAt(seed, Math.floorDiv(x, spacing), Math.floorDiv(z, spacing), spacing, spawn);
        int count = towerCount(group);
        int chance = 0;
        int placed = 0;
        for (int i = 0; i < count; i++) {
            if (towerOf(seed, group, i, waterMark, level.getMinBuildHeight(),
                    level.getMaxBuildHeight()) == null) {
                chance++;
            } else {
                placed++;
            }
        }
        return new GroupReport(group.ridge(), group.anchorX(), group.anchorZ(), count, chance, placed);
    }

    // The furthest any tower could possibly reach from its own base at the current settings -- the
    // tallest one leaning hardest, at the widest radius, with every rib and bench at full stretch.
    static double worstCaseTowerReach(double waterMark) {
        double tallest = waterMark + Math.max(WorldgenConfig.PILLAR_TOP_MIN.getAsInt(), WorldgenConfig.PILLAR_TOP_MAX.getAsInt()) + 64.0;
        double radius = Math.max(WorldgenConfig.PILLAR_RADIUS_MIN.get(), WorldgenConfig.PILLAR_RADIUS_MAX.get());
        return Math.tan(Math.toRadians(WorldgenConfig.PILLAR_TILT.get())) * tallest
                + radius * LUMP_MAX * (1.0 + STRATA_TOTAL_MAX)
                        * (1.0 + LEDGE_EXTRA_MAX + RIB_EXTRA_MAX * RIBS_PER_BAND);
    }

    // The furthest a group can put a tower's centre from its own anchor: half the longest ridge, or a
    // cluster's radius, whichever the settings allow to be bigger.
    static double maxGroupExtent() {
        double ridge = Math.max(RIDGE_LENGTH_MIN,
                RIDGE_LENGTH_MAX) * 0.5 + RIDGE_WANDER;
        return Math.max(ridge, ISLE_RADIUS);
    }

    /**
     * The nearest tower within {@code maxBlocks}, its base column and top Y as a BlockPos, or null; {@code
     * want} narrows to ridges or isles. Arithmetic over the group grid, so it loads nothing and is instant.
     */
    public static BlockPos findNearest(long seed, BlockPos spawn, int fromX, int fromZ, int maxBlocks,
            double waterMark, int minBuildHeight, int maxBuildHeight, Layout want) {
        int spacing = WorldgenConfig.PILLAR_GROUP_SPACING.getAsInt();
        int centreGx = Math.floorDiv(fromX, spacing);
        int centreGz = Math.floorDiv(fromZ, spacing);
        double slack = maxGroupExtent() + worstCaseTowerReach(waterMark);
        int maxRing = maxBlocks / spacing + Mth.ceil(slack / spacing) + 1;

        Tower best = null;
        double bestDistSqr = (double) maxBlocks * maxBlocks;

        for (int ring = 0; ring <= maxRing; ring++) {
            // Stop on distance, not ring count: nothing in ring r sits closer than this floor, less a group's
            // reach past its cell, so once it beats the best no later ring can.
            double ringFloor = (double) ring * spacing - (spacing - 1) - slack;
            if (best != null && ringFloor > 0.0 && ringFloor * ringFloor > bestDistSqr) {
                break;
            }
            for (int gz = centreGz - ring; gz <= centreGz + ring; gz++) {
                for (int gx = centreGx - ring; gx <= centreGx + ring; gx++) {
                    if (Math.abs(gx - centreGx) != ring && Math.abs(gz - centreGz) != ring) {
                        continue; // interior cells were covered by an earlier ring
                    }
                    Group group = groupAt(seed, gx, gz, spacing, spawn);
                    if (group == null || !want.matches(group.ridge())) {
                        continue;
                    }
                    int count = towerCount(group);
                    for (int i = 0; i < count; i++) {
                        Tower tower = towerOf(seed, group, i, waterMark, minBuildHeight, maxBuildHeight);
                        if (tower == null) {
                            continue;
                        }
                        double dx = tower.baseX() - fromX;
                        double dz = tower.baseZ() - fromZ;
                        double distSqr = dx * dx + dz * dz;
                        if (distSqr < bestDistSqr) {
                            bestDistSqr = distSqr;
                            best = tower;
                        }
                    }
                }
            }
        }
        return best == null ? null
                : new BlockPos(Mth.floor(best.baseX()), best.topY(), Mth.floor(best.baseZ()));
    }

    // The level's climate sampler, which places spawn and so the pillar groups around it.
    static net.minecraft.world.level.biome.Climate.Sampler sampler(net.minecraft.server.level.ServerLevel level) {
        net.minecraft.world.level.levelgen.RandomState random = level.getChunkSource().randomState();
        return random.sampler();
    }

}
