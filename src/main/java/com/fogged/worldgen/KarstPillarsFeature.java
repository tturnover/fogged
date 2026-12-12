package com.fogged.worldgen;

import com.fogged.Config;

import com.mojang.serialization.Codec;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.StringRepresentable;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/**
 * Groups of stone towers from bedrock to the murk's high-water mark, mixing Ha Long karst (round, undercut
 * at the waterline) and Cape Pillar dolerite (sheer, faceted). A tower is a pure function of the seed and
 * its grid cell, so each chunk builds only its own slice of any tower and leaning towers cross chunks
 * without an illegal write.
 */
public class KarstPillarsFeature extends Feature<NoneFeatureConfiguration> {
    /** Shortest a ridge runs, end to end, in blocks. */
    public static final int RIDGE_LENGTH_MIN = 400;
    /** Longest a ridge runs, in blocks. */
    public static final int RIDGE_LENGTH_MAX = 1000;
    /** How far from its middle a cluster of isles scatters its towers, in blocks. */
    public static final int ISLE_RADIUS = 80;
    /** Chance any one spot in a cluster holds a tower. */
    public static final double DENSITY = 0.45;
    /** Most shelves a tower carries on its flanks. */
    public static final int LEDGES = 4;
    /** How far a tower's debris skirt spreads at its foot, in blocks. */
    public static final int BASE_EROSION = 6;
    /** How far below the high-water mark greenery still grows, in blocks. */
    public static final int GREENERY_DEPTH = 24;


    // Angular buckets the cross-section is sampled into. The harmonics are evaluated once per bucket
    // per layer instead of once per block, which is what keeps a 180-block tower cheap to raise.
    private static final int ANGULAR_STEPS = 64;

    // Cross-section harmonics: a tower's outline is 1 + sum of these, so it is lumpy and lopsided
    // rather than round. Low orders (2, 3) give the broad lopsidedness, 5 and 7 the vertical fluting.
    private static final int[] LUMP_ORDERS = { 2, 3, 5, 7 };
    private static final double[] LUMP_AMPLITUDES = { 0.20, 0.13, 0.07, 0.04 };

    // The most the harmonics can add to a radius (their amplitudes all in phase), used to bound how
    // far a tower can possibly reach so the candidate search never misses one.
    private static final double LUMP_MAX = 1.0 + 0.20 + 0.13 + 0.07 + 0.04;

    // How fast the cross-section turns as it rises, at zero facet strength: kept small, as flutes that
    // wind smear the flank into a spiral where straight ones read as carved.
    private static final double TWIST_PER_BLOCK_MAX = 0.004;

    // Strata widen the tower downward in steps, never inward, so every joint is a shoulder and not an
    // overhang. Two band scales at incommensurate heights make the steps irregular.
    private static final double STRATA_TOTAL_MIN = 0.45;  // how much wider the foot is than the crown
    private static final double STRATA_TOTAL_MAX = 1.10;
    private static final double STRATA_FINE_MIN = 6.0;    // band heights, in blocks
    private static final double STRATA_FINE_MAX = 12.0;
    private static final double STRATA_COARSE_MIN = 18.0;
    private static final double STRATA_COARSE_MAX = 34.0;
    private static final double STRATA_EASE_MIN = 0.12;   // share of a band spent easing out to it
    private static final double STRATA_EASE_MAX = 0.32;

    // Bias the widening towards the crown, so most of the stepping happens over the stretch anyone
    // actually sees rather than being spread evenly over a hundred blocks of buried rock.
    private static final double STRATA_CROWN_BIAS = 0.55;

    // Ribs: the support clamp carries anything jutting out down to the foot as a buttress, so relief is
    // built by adding rock, never by cutting it away.
    private static final int RIBS_PER_BAND = 2;
    private static final double RIB_EXTRA_MAX = 0.30;      // as a share of the tower's radius
    private static final double RIB_HALF_WIDTH_MIN = 0.35; // radians
    private static final double RIB_HALF_WIDTH_MAX = 1.10;


    // The undercut at the murk's high-water mark: how deep the notch bites and how tall it is.
    private static final double NOTCH_DEPTH = 0.35;
    private static final double NOTCH_HALF_HEIGHT = 4.0;

    // Taper (narrowing from base to cap) and cap depth are rolled per tower rather than fixed: a
    // Cape-Pillar column is near enough sheer and flat-topped, a Ha Long tower tapers and domes.
    private static final double TAPER_MIN = 0.02;
    private static final double TAPER_MAX = 0.12;
    // Cap depth as a multiple of the tower's RADIUS, not its height. A cap is a rounding of the top,
    // so it belongs to how wide the tower is: as a fraction of height, the same setting domed a broad
    // tower nicely and drew a slender one out into a 25-block needle with no top to stand on.
    private static final double DOME_RADII_MIN = 0.3;
    private static final double DOME_RADII_MAX = 1.4;
    private static final double DOME_FRACTION_MAX = 0.3;

    // Sides a faceted tower may break into. Real columnar jointing is mostly five- and six-sided.
    private static final int FACET_SIDES_MIN = 4;
    private static final int FACET_SIDES_MAX = 7;

    // At full facet strength the lumps are reduced to this share of themselves -- a flat-faced column
    // should not also be knobbly.
    private static final double LUMP_SUPPRESSION = 0.7;

    // A bench juts this far out, as a share of the tower's radius, and stands this many blocks thick.
    private static final double LEDGE_EXTRA_MIN = 0.35;
    private static final double LEDGE_EXTRA_MAX = 0.6;
    private static final int LEDGE_THICKNESS_MIN = 2;
    private static final int LEDGE_THICKNESS_MAX = 4;
    private static final double LEDGE_HALF_WIDTH_MIN = 0.5;  // radians of the tower it wraps around
    private static final double LEDGE_HALF_WIDTH_MAX = 1.5;

    // Soil under the grass on a bench, in blocks.
    private static final int SOIL_DEPTH = 2;

    /** Which way a group laid itself out. Ridges and isles are locatable separately. */
    public enum Layout implements StringRepresentable {
        ANY("any"), RIDGE("ridge"), ISLE("isle");

        public static final Codec<Layout> CODEC = StringRepresentable.fromEnum(Layout::values);

        private final String name;

        Layout(String name) {
            this.name = name;
        }

        @Override
        public String getSerializedName() {
            return name;
        }

        boolean matches(boolean ridge) {
            return this == ANY || (this == RIDGE) == ridge;
        }
    }

    /** A level bench on a tower's flank: flat on top, which is what lets grass take hold. */
    private record Ledge(int topY, int thickness, double angle, double halfWidth, double extra) {}

    /** Everything about one tower, all of it derived from the seed and the cell -- see the class note. */
    private record Tower(double baseX, double baseZ, int bottomY, int topY, double radius,
            double driftX, double driftZ, double[] lumpPhase, long strataSeed, double strataTotal,
            double strataFine, double strataCoarse, double strataEase, double strataBlend,
            double twist, double taper, double dome, int facetSides, double facetStrength,
            double facetPhase, Ledge[] ledges, boolean ridge) {

        double height() {
            return topY - bottomY;
        }

        // Whether any of the tower can fall inside the chunk at chunkMinX, chunkMinZ.
        boolean reaches(int chunkMinX, int chunkMinZ) {
            double reach = maxReach();
            return baseX + reach >= chunkMinX && baseX - reach <= chunkMinX + 15
                    && baseZ + reach >= chunkMinZ && baseZ - reach <= chunkMinZ + 15;
        }

        // The furthest this tower's surface reaches from its base column: additive, as the geometry is;
        // multiplying once doubled it and ruled out structures over the whole world.
        double maxReach() {
            return Math.hypot(driftX, driftZ) * height()
                    + radius * (1.0 + strataTotal) * LUMP_MAX
                    + radius * (LEDGE_EXTRA_MAX + RIB_EXTRA_MAX * RIBS_PER_BAND);
        }
    }

    public KarstPillarsFeature(Codec<NoneFeatureConfiguration> codec) {
        super(codec);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        if (!Config.GENERATE_PILLARS.get()) {
            return false;
        }
        WorldGenLevel level = context.level();
        BlockPos origin = context.origin();
        int chunkMinX = origin.getX() & ~15;
        int chunkMinZ = origin.getZ() & ~15;
        double waterMark = com.fogged.murk.MurkSchedule.peakHeight();
        BlockState stone = pillarBlock();
        long seed = level.getSeed();
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight();

        int erosion = BASE_EROSION;
        // The chunk's natural ground, read before any tower block is up, or every skirt would sit on a tower.
        int[] groundY = new int[256];
        BlockState[] groundBlock = new BlockState[256];
        if (erosion > 0 || Config.PILLAR_GREENERY.get() || Config.PILLAR_CLIMATE.get()) {
            readGround(level, chunkMinX, chunkMinZ, groundY, groundBlock);
        }

        // Everything needed to ask what biome a point is in without touching its chunk.
        BiomeSource biomeSource = context.chunkGenerator().getBiomeSource();
        net.minecraft.world.level.biome.Climate.Sampler sampler =
                sampler(level.getLevel());

        int spacing = Config.PILLAR_GROUP_SPACING.getAsInt();
        double towerReach = worstCaseTowerReach(waterMark);
        int search = Mth.ceil((maxGroupExtent() + towerReach) / spacing) + 1;
        int centreGx = Math.floorDiv(chunkMinX, spacing);
        int centreGz = Math.floorDiv(chunkMinZ, spacing);
        BlockPos spawn = spawnAnchor(seed, sampler);
        boolean placedAny = false;
        for (int gz = centreGz - search; gz <= centreGz + search; gz++) {
            for (int gx = centreGx - search; gx <= centreGx + search; gx++) {
                Group group = groupAt(seed, gx, gz, spacing, spawn);
                if (group == null || !group.reaches(chunkMinX, chunkMinZ, towerReach)) {
                    continue;
                }
                int count = towerCount(group);
                for (int i = 0; i < count; i++) {
                    Tower tower = towerOf(seed, group, i, waterMark, minY, maxY);
                    if (tower == null) {
                        continue;
                    }
                    if (!tower.reaches(chunkMinX, chunkMinZ)) {
                        continue;
                    }
                    KarstDressing.Climate climate = Config.PILLAR_CLIMATE.get()
                            ? KarstDressing.at(biomeSource, sampler, Mth.floor(tower.baseX()),
                                    tower.topY(), Mth.floor(tower.baseZ()))
                            : KarstDressing.Climate.TEMPERATE;
                    placedAny |= carve(level, tower, stone, waterMark, chunkMinX, chunkMinZ,
                            groundY, groundBlock, erosion, climate);
                }
            }
        }
        return placedAny;
    }

    // Each column's solid ground and the block it shows (grass, sand), which the skirt dithers into.
    private static void readGround(WorldGenLevel level, int chunkMinX, int chunkMinZ, int[] groundY,
            BlockState[] groundBlock) {
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        for (int column = 0; column < 256; column++) {
            int wx = chunkMinX + (column & 15);
            int wz = chunkMinZ + (column >> 4);
            groundY[column] = solidGround(level, probe, wx, wz);
            probe.set(wx, groundY[column] - 1, wz);
            groundBlock[column] = level.getBlockState(probe);
        }
    }

    /**
     * One group of towers, laid out from its own midpoint so a ridge can run longer than the grid spacing
     * and read as a coastline. Everything comes from the seed and its cell.
     */
    private record Group(double anchorX, double anchorZ, boolean ridge, double dirX, double dirZ,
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

    // How far a ridge tower may wander off the crest line, and how often the crest simply misses one --
    // enough to notch it here and there without breaking it into separate stacks.
    private static final double RIDGE_WANDER = 9.0;
    private static final double RIDGE_GAP_CHANCE = 0.08;

    // Towers along a crest are stepped at this share of their mean diameter, so consecutive ones
    // overlap and the ridge fuses into a wall rather than standing as a row of spires.
    private static final double RIDGE_STEP_OF_DIAMETER = 0.85;

    // Grid step a cluster scatters its isles on; the count follows from the cluster's area.
    private static final double ISLE_STEP = 22.0;

    // How close to the world spawn the guaranteed first group is planted.
    private static final double SPAWN_RADIUS = 100.0;

    // Where vanilla will put the world spawn, to within a hundred blocks: the climate sampler's spawn
    // search, a pure function of the seed. Cached on the seed, as that search is far too costly per chunk.
    private record SpawnAnchor(long seed, int x, int z) {}

    private static volatile SpawnAnchor spawnAnchor;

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
    private static Group groupAt(long seed, int gx, int gz, int spacing, BlockPos spawn) {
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
        if (Config.PILLAR_SPAWN_GROUP.get()
                && gx == Math.floorDiv(spawn.getX(), spacing) && gz == Math.floorDiv(spawn.getZ(), spacing)) {
            RandomSource near = RandomSource.create(mix(seed, 0, 0, 0x59A00EL));
            double angle = near.nextDouble() * Math.PI * 2.0;
            double radius = SPAWN_RADIUS * Math.sqrt(near.nextDouble());
            anchorX = spawn.getX() + Math.cos(angle) * radius;
            anchorZ = spawn.getZ() + Math.sin(angle) * radius;
        }

        boolean ridge = rnd.nextDouble() < Config.PILLAR_RIDGE_CHANCE.get();

        double angle = rnd.nextDouble() * Math.PI; // a line, so half a turn covers every direction
        int lengthMin = RIDGE_LENGTH_MIN;
        int lengthMax = Math.max(lengthMin, RIDGE_LENGTH_MAX);
        double length = lengthMin + rnd.nextDouble() * (lengthMax - lengthMin);
        return new Group(anchorX, anchorZ, ridge, Math.cos(angle), Math.sin(angle), length * 0.5,
                ISLE_RADIUS, mix(seed, gx, gz, 0x6C0A9DL));
    }

    private static int towerCount(Group group) {
        if (group.ridge()) {
            return Math.max(1, Mth.floor(group.halfLength() * 2.0 / ridgeStep()) + 1);
        }
        double r = group.isleRadius();
        return Math.max(1, Mth.floor(Math.PI * r * r / (ISLE_STEP * ISLE_STEP)));
    }

    private static double ridgeStep() {
        double mean = Config.PILLAR_RADIUS_MIN.get() + Math.max(Config.PILLAR_RADIUS_MIN.get(),
                Config.PILLAR_RADIUS_MAX.get());
        return Math.max(4.0, mean * RIDGE_STEP_OF_DIAMETER);
    }

    // The group's i-th tower, or null where it skips one. A ridge tower rolls its own build as a lone
    // isle does, so a crest is a run of towers grown together and not a fin.
    private static Tower towerOf(long seed, Group group, int index, double waterMark,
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
    private static Tower buildTower(RandomSource rnd, double baseX, double baseZ, double waterMark,
            int minBuildHeight, int maxBuildHeight, boolean ridge) {
        int bottomY = minBuildHeight + 1; // +1 leaves the bedrock floor itself alone
        // The top is rolled between two offsets from the high-water mark, the lower of which may be
        // under it; a pair the wrong way round is read as the range it was meant to be.
        int a = Config.PILLAR_TOP_MIN.getAsInt();
        int b = Config.PILLAR_TOP_MAX.getAsInt();
        int topMin = Math.min(a, b);
        int topMax = Math.max(a, b);
        int topY = Mth.floor(waterMark) + topMin + rnd.nextInt(topMax - topMin + 1);
        topY = Math.min(topY, maxBuildHeight - 1);
        if (topY <= bottomY) {
            return null;
        }

        double radiusMin = Config.PILLAR_RADIUS_MIN.get();
        double radiusMax = Math.max(radiusMin, Config.PILLAR_RADIUS_MAX.get());
        double radius = radiusMin + rnd.nextDouble() * (radiusMax - radiusMin);

        // Lean: a random direction, a random amount up to the configured limit. Held as the horizontal
        // drift per block of height, which is all the placement loop needs.
        double tilt = Math.toRadians(Config.PILLAR_TILT.get()) * rnd.nextDouble();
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
    private static Ledge[] rollLedges(RandomSource rnd, int bottomY, int topY, double radius,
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

    private static final Ledge[] NO_LEDGES = new Ledge[0];

    /** One horizontal slice of a tower: where its axis is at that height, and its outline round it. */
    private record Layer(double cx, double cz, double[] angular, double widest) {

        /** Whether the tower occupies this column at this height. Pure -- works outside any chunk. */
        boolean contains(int x, int z) {
            return within(x, z, 0.0);
        }

        /** How far outside the rock face this column lies, in blocks. Negative inside. */
        double beyond(int x, int z) {
            double ox = x + 0.5 - cx;
            double oz = z + 0.5 - cz;
            double theta = Math.atan2(oz, ox);
            int bucket = Math.floorMod(
                    Mth.floor(theta / (Math.PI * 2.0) * ANGULAR_STEPS + 0.5), ANGULAR_STEPS);
            return Math.sqrt(ox * ox + oz * oz) - angular[bucket];
        }

        /** As {@link #contains}, with every spoke lengthened by {@code extra} -- used for the skirt. */
        boolean within(int x, int z, double extra) {
            assert Double.isFinite(extra) : "extra " + extra;
            double ox = x + 0.5 - cx;
            double oz = z + 0.5 - cz;
            double distSqr = ox * ox + oz * oz;
            double reach = widest + extra;
            if (distSqr > reach * reach) {
                return false; // outside even the longest spoke, so no need to find the angle
            }
            double theta = Math.atan2(oz, ox);
            int bucket = Math.floorMod(
                    Mth.floor(theta / (Math.PI * 2.0) * ANGULAR_STEPS + 0.5), ANGULAR_STEPS);
            double spoke = angular[bucket] + extra;
            return distSqr <= spoke * spoke;
        }
    }

    // The tower's slice at height y into the given table, or null. No spoke is shorter than in the slice
    // above (support), so rock never hangs over air; the undercut is the only exception.
    private static Layer layer(Tower tower, int y, double waterMark, double[] angular, double[] support) {
        if (y < tower.bottomY() || y > tower.topY()) {
            return null;
        }
        double t = (y - tower.bottomY()) / tower.height();
        double profile = verticalProfile(tower, t, y, waterMark);
        if (profile <= 0.0) {
            return null;
        }
        double layerRadius = tower.radius() * profile;
        double twist = (y - tower.bottomY()) * tower.twist();
        // A faceted tower is a smoother one: the lumps are what make karst knobbly, and a dolerite
        // column has none of them.
        double lumpScale = 1.0 - LUMP_SUPPRESSION * tower.facetStrength();
        double sector = Math.PI * 2.0 / tower.facetSides();
        // Inside the undercut the tower is MEANT to draw back in under itself, so the support clamp
        // stands down for those few blocks.
        boolean undercutting = Math.abs(y - waterMark) < NOTCH_HALF_HEIGHT;

        double widest = 0.0;
        for (int a = 0; a < ANGULAR_STEPS; a++) {
            double theta = a * (Math.PI * 2.0 / ANGULAR_STEPS);

            double lump = 1.0;
            for (int i = 0; i < LUMP_ORDERS.length; i++) {
                lump += LUMP_AMPLITUDES[i] * lumpScale
                        * Math.cos(LUMP_ORDERS[i] * (theta + twist) + tower.lumpPhase()[i]);
            }

            // Flat faces: the radial extent of a regular polygon, blended in by facetStrength. At full
            // strength this is exactly a polygon of facetSides sides; at zero it leaves the circle be.
            double intoSector = Mth.positiveModulo(theta + twist - tower.facetPhase(), sector) - sector * 0.5;
            double polygon = Math.cos(Math.PI / tower.facetSides()) / Math.cos(intoSector);
            double facet = 1.0 + tower.facetStrength() * (polygon - 1.0);

            double r = layerRadius * lump * facet + ledgeBoost(tower, y, theta)
                    + ribBoost(tower, y, theta);
            if (!undercutting) {
                r = Math.max(r, support[a]);
            }
            angular[a] = Math.max(0.0, r);
            widest = Math.max(widest, angular[a]);
        }
        if (widest <= 0.0) {
            return null;
        }
        double cx = tower.baseX() + tower.driftX() * (y - tower.bottomY());
        double cz = tower.baseZ() + tower.driftZ() * (y - tower.bottomY());
        return new Layer(cx, cz, angular, widest);
    }

    // How far this height's ribs push the outline out at this angle. Constant through a band and
    // reshuffled at every boundary, so a rib begins abruptly at a joint -- and the support clamp then
    // carries it down from there.
    private static double ribBoost(Tower tower, int y, double theta) {
        assert tower != null : "rib of no tower";
        int band = Math.floorDiv(tower.topY() - y, Math.max(1, Mth.floor(tower.strataFine())));
        double boost = 0.0;
        for (int i = 0; i < RIBS_PER_BAND; i++) {
            long hash = mix(tower.strataSeed(), band, i, 0x81BBEDL);
            double angle = ((hash >>> 40) / (double) (1L << 24)) * Math.PI * 2.0;
            double amount = ((hash >>> 16) & 0xFFFFFL) / (double) (1L << 20);
            double width = ((hash >>> 4) & 0xFFFL) / (double) (1L << 12);
            double halfWidth = Math.toDegrees(
                    RIB_HALF_WIDTH_MIN + width * (RIB_HALF_WIDTH_MAX - RIB_HALF_WIDTH_MIN));
            double apart = Math.abs(Mth.wrapDegrees(Math.toDegrees(theta - angle)));
            if (apart >= halfWidth) {
                continue;
            }
            double f = 1.0 - apart / halfWidth;
            boost += tower.radius() * RIB_EXTRA_MAX * amount * amount * f * f * (3.0 - 2.0 * f);
        }
        return boost;
    }

    // How far a bench pushes the outline out at this height and angle.
    //
    // Flat on top and abrupt at the bottom, deliberately: holding the extra constant through the
    // bench's whole thickness is what keeps its top level enough to grass, and the buttress that
    // carries it is not drawn here at all -- the support clamp in layer() grows one automatically out
    // of whatever the bench needs, which is both simpler and impossible to get wrong.
    private static double ledgeBoost(Tower tower, int y, double theta) {
        double boost = 0.0;
        for (Ledge ledge : tower.ledges()) {
            if (y > ledge.topY() || y <= ledge.topY() - ledge.thickness()) {
                continue;
            }
            double apart = Math.abs(Mth.wrapDegrees(Math.toDegrees(theta - ledge.angle())));
            double halfWidth = Math.toDegrees(ledge.halfWidth());
            if (apart >= halfWidth) {
                continue;
            }
            // Eased across the sector so a bench tapers into the flank at its ends rather than
            // stopping dead. That easing is horizontal, so it does not tilt the top.
            double f = 1.0 - apart / halfWidth;
            boost += ledge.extra() * f * f * (3.0 - 2.0 * f);
        }
        return boost;
    }

    // What carving one tower in one chunk works from, made once for it: the chunk's columns, the dressing
    // lines, and soil owed to each column (carving runs down, so grass leaves dirt for the layers below).
    private static final class Carve {
        final WorldGenLevel level;
        final Tower tower;
        final BlockState stone;
        final int chunkMinX;
        final int chunkMinZ;
        final int[] groundY;
        final BlockState[] groundBlock;
        final int erosion;
        final KarstDressing.Climate climate;
        final int[] soilOwed = new int[256];
        final double[] apron = new double[256]; // the skirt's reach per column, wobbled to heap unevenly
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final boolean greenery = Config.PILLAR_GREENERY.get();
        final double greenLine;
        final double faceLine; // ice and vines run further down the open face than greenery on level ground
        final long seed;
        final boolean bands;
        final Bedding bedding; // bed fields depend on x and z only, so they are worked out once a chunk

        Carve(WorldGenLevel level, Tower tower, BlockState stone, double waterMark, int chunkMinX, int chunkMinZ,
                int[] groundY, BlockState[] groundBlock, int erosion, KarstDressing.Climate climate) {
            this.level = level;
            this.tower = tower;
            this.stone = stone;
            this.chunkMinX = chunkMinX;
            this.chunkMinZ = chunkMinZ;
            this.groundY = groundY;
            this.groundBlock = groundBlock;
            this.erosion = erosion;
            this.climate = climate;
            this.greenLine = waterMark - GREENERY_DEPTH;
            this.faceLine = waterMark - FACE_DRESS_DEPTH;
            this.seed = level.getSeed();
            this.bands = Config.PILLAR_STONE_BANDS.get() && stone.is(Blocks.STONE);
            this.bedding = bands ? rollBedding(tower, stone) : null;
            for (int column = 0; erosion > 0 && column < 256; column++) {
                apron[column] = erosion * (0.45 + 1.1 * bedNoise3(tower.strataSeed() + 29L,
                        chunkMinX + (column & 15), 0, chunkMinZ + (column >> 4), APRON_NOISE_CELL));
            }
        }
    }

    // Builds the part of one tower inside this chunk, from the crown down: the support clamp in layer()
    // needs each slice to know what it holds up. Three outline tables rotate, as a level surface needs both
    // neighbouring slices.
    private static boolean carve(WorldGenLevel level, Tower tower, BlockState stone, double waterMark,
            int chunkMinX, int chunkMinZ, int[] groundY, BlockState[] groundBlock, int erosion,
            KarstDressing.Climate climate) {
        Carve c = new Carve(level, tower, stone, waterMark, chunkMinX, chunkMinZ, groundY, groundBlock, erosion,
                climate);
        double[][] tables = { new double[ANGULAR_STEPS], new double[ANGULAR_STEPS], new double[ANGULAR_STEPS] };
        double[] support = new double[ANGULAR_STEPS]; // the finished outline of the slice just above
        boolean placedAny = false;
        int slot = 0;
        Layer above = null;
        Layer current = layer(tower, tower.topY(), waterMark, tables[slot], support);
        carrySupport(support, current);
        for (int y = tower.topY(); y >= tower.bottomY(); y--) {
            int nextSlot = (slot + 1) % tables.length;
            Layer below = layer(tower, y - 1, waterMark, tables[nextSlot], support);
            carrySupport(support, below);
            if (current != null) {
                placedAny |= carveLayer(c, y, above, current, below);
            }
            above = current;
            current = below;
            slot = nextSlot;
        }
        return placedAny;
    }

    // One slice, over its box clipped to this chunk so a tower across a chunk line costs each side only its columns.
    private static boolean carveLayer(Carve c, int y, Layer above, Layer current, Layer below) {
        assert c != null && current != null : "carve without a layer";
        assert c.tower != null : "carve without a tower";
        double scan = current.widest() + c.erosion * 1.6;
        int x0 = Math.max(c.chunkMinX, Mth.floor(current.cx() - scan));
        int x1 = Math.min(c.chunkMinX + 15, Mth.floor(current.cx() + scan));
        int z0 = Math.max(c.chunkMinZ, Mth.floor(current.cz() - scan));
        int z1 = Math.min(c.chunkMinZ + 15, Mth.floor(current.cz() + scan));
        boolean placedAny = false;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                placedAny |= carveBlock(c, x, y, z, above, current, below);
            }
        }
        return placedAny;
    }

    // The skirt's reach at a column and height: a cone of scree widest at the ground, gone a few blocks up.
    private static double skirtSlack(Carve c, int column, int y) {
        double aboveGround = y - c.groundY[column];
        double rise = c.apron[column] * APRON_RISE_PER_BLOCK;
        if (aboveGround < 0.0 || aboveGround >= rise || rise <= 0.0) {
            return 0.0;
        }
        double t = 1.0 - aboveGround / rise;
        return c.apron[column] * t * t;
    }

    // One block of the tower or its skirt: grass and its soil, else rock; then the face's dressing.
    private static boolean carveBlock(Carve c, int x, int y, int z, Layer above, Layer current, Layer below) {
        int column = (x - c.chunkMinX) + (z - c.chunkMinZ) * 16;
        boolean inTower = current.contains(x, z);
        double slack = !inTower && c.erosion > 0 ? skirtSlack(c, column, y) : 0.0;
        if (!inTower && (slack <= 0.0 || !current.within(x, z, slack))) {
            return false;
        }
        BlockPos.MutableBlockPos pos = c.pos.set(x, y, z);
        if (c.level.getBlockState(pos).is(Blocks.BEDROCK)) {
            return false; // never punch through the floor of the world
        }
        boolean ground = inTower && c.greenery && y >= c.greenLine && y >= c.groundY[column]
                && (above == null || !above.contains(x, z)) && isLevel(current, below, x, z);
        if (ground && plantable(c.level, x, y + 1, z)) {
            dress(c.level, c.climate, c.seed, x, y, z);
            c.soilOwed[column] = SOIL_DEPTH;
        } else if (c.soilOwed[column] > 0) {
            c.soilOwed[column]--;
            c.level.setBlock(pos, Blocks.DIRT.defaultBlockState(), 2);
        } else {
            c.level.setBlock(pos, rockFor(c, x, y, z, column, current, inTower, slack), 2);
        }
        // Dressing hangs only off rock now placed, and only in the open: a tower through a cave grew
        // vines and ice in the dark.
        if (inTower && y >= c.faceLine && y >= c.groundY[column] && c.climate != KarstDressing.Climate.TEMPERATE) {
            dressFaces(c, x, y, z, current, below);
        }
        return true;
    }

    // The tower's rock, banded if beds are on; out on the skirt dithered into the ground's own block, pure
    // rock at the cliff and ground by the edge, so the pile has no traceable rim.
    private static BlockState rockFor(Carve c, int x, int y, int z, int column, Layer current, boolean inTower,
            double slack) {
        BlockState rock = c.stone;
        if (c.bands) {
            double ox = x + 0.5 - current.cx();
            double oz = z + 0.5 - current.cz();
            double widest = current.widest();
            double distFrac = (ox * ox + oz * oz) / Math.max(1.0e-6, widest * widest);
            rock = rockAt(c.tower, c.bedding, x, y, z, distFrac, c.stone);
        }
        if (!inTower && slack > 0.0 && c.groundBlock[column] != null) {
            double into = Mth.clamp(current.beyond(x, z) / slack, 0.0, 1.0);
            if (dither(c.seed, x, y, z) < into * into) {
                rock = c.groundBlock[column];
            }
        }
        return rock;
    }

    // Ice or vines on a block's open faces, decided once a block (its patch or seam, not the face's way);
    // an icicle under a true ceiling, which the support rule leaves rare.
    private static void dressFaces(Carve c, int x, int y, int z, Layer current, Layer below) {
        boolean cold = c.climate == KarstDressing.Climate.COLD;
        boolean allowed = cold ? icy(c.tower, x, y, z) : vineLine(c.tower, x, y, z);
        if (!allowed) {
            return;
        }
        if (cold && (below == null || !below.contains(x, z))) {
            KarstDressing.icicle(c.level, positional(c.seed, x, y, z, 0x1C1CL), x, y, z);
        }
        for (Direction face : HORIZONTAL) {
            if (current.contains(x + face.getStepX(), z + face.getStepZ())) {
                continue; // not an exposed face
            }
            RandomSource faceRnd = positional(c.seed, x, y, z, 0x71E5L + face.get2DDataValue());
            if (cold) {
                KarstDressing.frost(c.level, faceRnd, x, y, z, face);
            } else {
                KarstDressing.drape(c.level, faceRnd, x, y, z, face);
            }
        }
    }

    /** What became of one group's towers, for the {@code /fogged pillars} diagnostic. */
    public record GroupReport(boolean ridge, double anchorX, double anchorZ, int considered,
            int skippedByChance, int placed) {}

    /** Walks the group nearest {@code (x, z)} exactly as generation would, and counts the outcomes. */
    public static GroupReport report(ServerLevel level, int x, int z) {
        assert level != null : "report without a level";
        assert !level.isClientSide() : "report on the client";
        double waterMark = com.fogged.murk.MurkSchedule.peakHeight();
        int spacing = Config.PILLAR_GROUP_SPACING.getAsInt();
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

    // The real floor a scree slope can rest on: from the ocean floor heightmap, down through ice (which
    // blocks motion) and the water under it.
    private static int solidGround(WorldGenLevel level, BlockPos.MutableBlockPos probe, int x, int z) {
        assert level.getMinBuildHeight() < level.getMaxBuildHeight() : "a world of no height";
        assert level != null && probe != null : "ground without a level";
        int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
        int floor = level.getMinBuildHeight() + 1;
        while (y > floor) {
            probe.set(x, y - 1, z);
            BlockState below = level.getBlockState(probe);
            if (below.isAir() || !below.getFluidState().isEmpty() || below.is(BlockTags.ICE)) {
                y--;
                continue;
            }
            break;
        }
        return y;
    }

    // Hand this slice's finished outline down to the next one as the minimum it must carry.
    private static void carrySupport(double[] support, Layer layer) {
        if (layer == null) {
            return; // a gap holds nothing up, so the requirement passes through unchanged
        }
        System.arraycopy(layer.angular(), 0, support, 0, support.length);
    }

    // Level enough for soil: every neighbouring column has ground within a block of this one, asked of
    // the geometry so grass doesn't stop at chunk lines. Same-height solids would leave domes bald.
    private static boolean isLevel(Layer current, Layer below, int x, int z) {
        return supported(current, below, x - 1, z) && supported(current, below, x + 1, z)
                && supported(current, below, x, z - 1) && supported(current, below, x, z + 1);
    }

    // Ground under this neighbouring column at this height or the one under it -- so a step of one is
    // still level ground, and a step of two is a drop.
    private static boolean supported(Layer current, Layer below, int x, int z) {
        return current.contains(x, z) || (below != null && below.contains(x, z));
    }

    // Whether there is open sky-side air directly above -- a tower driven up through a mountain has
    // stone over most of it, and soil buried in rock is just a brown stripe.
    private static boolean plantable(WorldGenLevel level, int x, int y, int z) {
        return level.getBlockState(new BlockPos(x, y, z)).isAir();
    }

    // How far below the waterline the flanks are still dressed with ice or vines.
    private static final int FACE_DRESS_DEPTH = 72;

    private static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST };

    // A tower's level ground and what stands on it, by climate; soil is left to carveBlock. Every roll
    // is positional, so the same seed grows the same thing however the world is explored.
    private static void dress(WorldGenLevel level, KarstDressing.Climate climate, long seed,
            int x, int y, int z) {
        level.setBlock(new BlockPos(x, y, z), KarstDressing.ground(climate), 2);
        RandomSource rnd = positional(seed, x, z, 0xF011A6EL);

        if (climate == KarstDressing.Climate.WARM) {
            KarstDressing.bush(level, rnd, x, y, z);
            if (!level.getBlockState(new BlockPos(x, y + 1, z)).isAir()) {
                return; // the bush took the space
            }
        }
        BlockState plant = KarstDressing.plant(climate, rnd);
        if (plant != null) {
            level.setBlock(new BlockPos(x, y + 1, z), plant, 2);
        }
    }

    // A repeatable value in [0, 1) for one block, for scattering decisions that need no other state.
    private static double dither(long seed, int x, int y, int z) {
        return ((mix(seed ^ (y * 0x9E3779B97F4A7C15L), x, z, 0xD177E4L) >>> 11) * 0x1.0p-53);
    }

    private static RandomSource positional(long seed, int a, int b, long salt) {
        return RandomSource.create(mix(seed, a, b, salt));
    }

    private static RandomSource positional(long seed, int x, int y, int z, long salt) {
        return RandomSource.create(mix(seed ^ (y * 0x9E3779B97F4A7C15L), x, z, salt));
    }

    // Radius multiplier at height fraction t (world height y), before the cross-section is applied.
    private static double verticalProfile(Tower tower, double t, int y, double waterMark) {
        assert tower != null : "profile of no tower";
        assert t >= -1.0e-6 && t <= 1.0 + 1.0e-6 : "profile t " + t;
        double profile = 1.0 - tower.taper() * t;

        // Widen downward through the strata: flat through each band, easing out to the next over the
        // top of it. Monotonic by construction, so no band can ever hang over the one below.
        profile *= 1.0 + strataWiden(tower, y);

        // The undercut: a notch bitten out at the murk's high-water mark, deepest exactly at the line
        // and easing out over a few blocks either side. A tower that stops short of the mark never
        // reaches it and simply goes without.
        double fromMark = Math.abs(y - waterMark);
        if (fromMark < NOTCH_HALF_HEIGHT) {
            double bite = 1.0 - fromMark / NOTCH_HALF_HEIGHT;
            profile *= 1.0 - NOTCH_DEPTH * bite * bite;
        }

        // The cap. A shallow one on a faceted tower barely rounds the rim and leaves a broad flat top
        // to stand on; a deep one on a karst tower domes it off.
        if (t > 1.0 - tower.dome()) {
            double intoDome = (t - (1.0 - tower.dome())) / tower.dome(); // 0 at the shoulder, 1 at the tip
            profile *= Math.sqrt(Math.max(0.0, 1.0 - intoDome * intoDome));
        }
        return profile;
    }

    // The furthest any tower could possibly reach from its own base at the current settings -- the
    // tallest one leaning hardest, at the widest radius, with every rib and bench at full stretch.
    private static double worstCaseTowerReach(double waterMark) {
        double tallest = waterMark + Math.max(Config.PILLAR_TOP_MIN.getAsInt(), Config.PILLAR_TOP_MAX.getAsInt()) + 64.0;
        double radius = Math.max(Config.PILLAR_RADIUS_MIN.get(), Config.PILLAR_RADIUS_MAX.get());
        return Math.tan(Math.toRadians(Config.PILLAR_TILT.get())) * tallest
                + radius * LUMP_MAX * (1.0 + STRATA_TOTAL_MAX)
                        * (1.0 + LEDGE_EXTRA_MAX + RIB_EXTRA_MAX * RIBS_PER_BAND);
    }

    // The furthest a group can put a tower's centre from its own anchor: half the longest ridge, or a
    // cluster's radius, whichever the settings allow to be bigger.
    private static double maxGroupExtent() {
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
        int spacing = Config.PILLAR_GROUP_SPACING.getAsInt();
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

    // The debris skirt rises this many blocks for every block it spreads outward, so a wider setting
    // gives a longer, shallower scree slope rather than a taller heap.
    private static final double APRON_RISE_PER_BLOCK = 0.9;

    // Scale of the wobble in the skirt's reach, so it piles unevenly round the foot instead of ringing
    // it like a collar.
    private static final double APRON_NOISE_CELL = 11.0;

    // Bedding after Create's LayeredOreFeature: layers along a tilted axis, each its own thickness and
    // rock, boundaries wandering in 3D and pinching out. The axis stays near upright, or a tall tower's beds become stripes.
    private static final double AXIS_MIN_VERTICALITY = 0.60;
    private static final int LAYER_THICKNESS_MIN = 1;
    private static final int LAYER_THICKNESS_MAX = 5;
    private static final double LAYER_NOISE_CELL = 8.0;      // Create samples its noise at 0.125/block
    private static final double LAYER_NOISE_BLOCKS = 1.8;    // how far the boundaries wander
    private static final double LAYER_RADIAL_MIN = 0.5;      // Create: randomBetween(0.5, 1.0)
    private static final double LAYER_ROUGH_MIN = 0.75;      // Create: map(noise, -1, 1, 0.75, 1.0)

    // The rocks a layer may be, and how often; index 0 is pillarBlock, resolved per tower. Immutable, as
    // chunks generate on several threads at once.
    private static final BlockState[] PALETTE_VARIANT = {
            Blocks.TUFF.defaultBlockState(),
            Blocks.ANDESITE.defaultBlockState(),
            Blocks.GRANITE.defaultBlockState(),
            Blocks.DIORITE.defaultBlockState(),
            Blocks.CALCITE.defaultBlockState() };
    private static final int[] PALETTE_WEIGHT = { 5, 3, 3, 2, 2, 1 };
    private static final int PALETTE_TOTAL = 16; // == sum(PALETTE_WEIGHT)

    private static BlockState palette(int index, BlockState base) {
        return index == 0 ? base : PALETTE_VARIANT[index - 1];
    }

    /** One tower's bedding: the axis its layers stack along, and what lies at each step of it. */
    private record Bedding(double axisX, double axisY, double axisZ, int rampMin,
            BlockState[] rock, double[] radial, long noiseSeed) {}

    // Roll a tower's bedding. Derived from the tower's own seed, so every chunk that touches it builds
    // the same layers and they meet across the join.
    private static Bedding rollBedding(Tower tower, BlockState base) {
        assert base.getBlock() != null : "bedding of no block";
        assert tower != null && base != null : "bedding of no tower";
        RandomSource rnd = RandomSource.create(tower.strataSeed() ^ 0xB3DD142L);

        // Create's own axis roll: the cube root crowds the vertical, so most beds lie near flat and the
        // occasional one dips hard. Clamped, for the reason in the note above.
        double gy = Math.cbrt(rnd.nextDouble() * 2.0 - 1.0);
        gy = gy < 0 ? Math.min(gy, -AXIS_MIN_VERTICALITY) : Math.max(gy, AXIS_MIN_VERTICALITY);
        double xzRescale = Math.sqrt(Math.max(0.0, 1.0 - gy * gy));
        double theta = rnd.nextDouble() * Math.PI * 2.0;
        double gx = Math.cos(theta) * xzRescale;
        double gz = Math.sin(theta) * xzRescale;

        // How far the ramp runs over the whole tower, allowing for the tilt carrying it sideways.
        double height = tower.height();
        double spread = (Math.abs(gx) + Math.abs(gz)) * tower.maxReach() + LAYER_NOISE_BLOCKS + 2.0;
        int rampMin = Mth.floor(Math.min(0.0, gy * height) - spread);
        int rampMax = Mth.ceil(Math.max(0.0, gy * height) + spread);
        int steps = Math.max(1, rampMax - rampMin + 1);

        BlockState[] rock = new BlockState[steps];
        double[] radial = new double[steps];
        int at = 0;
        int previous = -1;
        while (at < steps) {
            int pick = rollLayer(rnd, previous);
            previous = pick;
            int thickness = LAYER_THICKNESS_MIN
                    + rnd.nextInt(LAYER_THICKNESS_MAX - LAYER_THICKNESS_MIN + 1);
            double reach = LAYER_RADIAL_MIN + rnd.nextDouble() * (1.0 - LAYER_RADIAL_MIN);
            int end = Math.min(steps, at + thickness);
            while (at < end) {
                rock[at] = palette(pick, base);
                radial[at] = reach;
                at++;
            }
        }
        return new Bedding(gx, gy, gz, rampMin, rock, radial, tower.strataSeed() ^ 0x1A4E12L);
    }

    // Weighted pick, excluding whatever the layer below was -- Create's rollNext. Two touching layers
    // of the same rock would simply read as one thicker layer, wasting a boundary.
    private static int rollLayer(RandomSource rnd, int previous) {
        int total = PALETTE_TOTAL - (previous >= 0 ? PALETTE_WEIGHT[previous] : 0);
        int rolled = rnd.nextInt(Math.max(1, total));
        for (int i = 0; i < PALETTE_WEIGHT.length; i++) {
            if (i == previous) {
                continue;
            }
            rolled -= PALETTE_WEIGHT[i];
            if (rolled < 0) {
                return i;
            }
        }
        return previous == 0 ? 1 : 0;
    }

    // The rock at one block: which layer the tilted, noise-displaced ramp lands in, and whether that
    // layer reaches this far out from the middle.
    private static BlockState rockAt(Tower tower, Bedding bedding, int x, int y, int z,
            double distFrac, BlockState base) {
        double ramp = bedding.axisX() * (x + 0.5 - tower.baseX())
                + bedding.axisY() * (y - tower.bottomY())
                + bedding.axisZ() * (z + 0.5 - tower.baseZ())
                + (bedNoise3(bedding.noiseSeed(), x, y, z, LAYER_NOISE_CELL) * 2.0 - 1.0) * LAYER_NOISE_BLOCKS;

        int index = Mth.clamp(Mth.floor(ramp) - bedding.rampMin(), 0, bedding.rock().length - 1);
        double rough = LAYER_ROUGH_MIN + (1.0 - LAYER_ROUGH_MIN)
                * bedNoise3(bedding.noiseSeed() + 31L, x, y, z, LAYER_NOISE_CELL);
        if (distFrac > bedding.radial()[index] * rough) {
            return country(base, y); // this layer stops short of here
        }
        return country(bedding.rock()[index], y);
    }

    // Below zero the country rock is deepslate, as it is everywhere else in the world.
    private static BlockState country(BlockState rock, int y) {
        return y < 0 && rock.is(Blocks.STONE) ? Blocks.DEEPSLATE.defaultBlockState() : rock;
    }

    // --- where the dressing goes -------------------------------------------------------------------

    // Ice in patches over about a quarter of the rock; the threshold is measured, as this noise's median
    // is 0.612 (0.71 gave 25% on a sampled face).
    private static final double FROST_PATCH_CELL = 15.0;
    private static final double FROST_PATCH_THRESHOLD = 0.71;

    // Vines follow the borders of a Voronoi field, continuous seams as a creeper follows cracks. Border
    // width measured on the same face: 0.75 gives ~31% of it.
    private static final double VINE_CELL = 9.0;
    private static final double VINE_LINE_WIDTH = 0.75;

    /** True where ice is allowed to form at all. */
    private static boolean icy(Tower tower, int x, int y, int z) {
        return bedNoise3(tower.strataSeed() + 61L, x, y, z, FROST_PATCH_CELL) > FROST_PATCH_THRESHOLD;
    }

    /** True on a Voronoi cell border -- the seams vines follow. */
    private static boolean vineLine(Tower tower, int x, int y, int z) {
        return voronoiEdge(tower.strataSeed() + 83L, x, y, z, VINE_CELL) < VINE_LINE_WIDTH;
    }

    // Distance from the border between two Voronoi cells, in blocks: the gap between the nearest
    // feature point and the second nearest. Zero exactly on a border and rising away from it, so
    // thresholding it low draws the borders as connected lines rather than as scattered dots.
    private static double voronoiEdge(long seed, int x, int y, int z, double cell) {
        assert cell > 0.0 : "voronoi cell " + cell;
        assert Double.isFinite(cell) : "voronoi cell " + cell;
        double fx = x / cell;
        double fy = y / cell;
        double fz = z / cell;
        int xi = Mth.floor(fx);
        int yi = Mth.floor(fy);
        int zi = Mth.floor(fz);
        double nearest = Double.MAX_VALUE;
        double second = Double.MAX_VALUE;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    long hash = mix(seed + (yi + dy) * 0x2545F4914F6CDD1DL, xi + dx, zi + dz, 0x0F0CA1L);
                    // Three offsets inside the cell, from separate slices of the one hash.
                    double px = xi + dx + ((hash >>> 42) & 0x3FF) / 1024.0;
                    double py = yi + dy + ((hash >>> 21) & 0x1FF) / 512.0;
                    double pz = zi + dz + (hash & 0x1FF) / 512.0;
                    double ddx = px - fx;
                    double ddy = py - fy;
                    double ddz = pz - fz;
                    double dist = Math.sqrt(ddx * ddx + ddy * ddy + ddz * ddz);
                    if (dist < nearest) {
                        second = nearest;
                        nearest = dist;
                    } else if (dist < second) {
                        second = dist;
                    }
                }
            }
        }
        return (second - nearest) * cell;
    }

    // Smooth value noise in three dimensions, 0 to 1 -- the boundaries have to wander in y as well, or
    // they are still flat sheets however much they are pushed around in x and z.
    private static double bedNoise3(long seed, int x, int y, int z, double cell) {
        assert cell > 0.0 : "noise cell " + cell;
        assert Double.isFinite(cell) : "noise cell " + cell;
        double fx = x / cell;
        double fy = y / cell;
        double fz = z / cell;
        int x0 = Mth.floor(fx);
        int y0 = Mth.floor(fy);
        int z0 = Mth.floor(fz);
        double tx = smooth(fx - x0);
        double ty = smooth(fy - y0);
        double tz = smooth(fz - z0);
        double c00 = Mth.lerp(tx, lattice3(seed, x0, y0, z0), lattice3(seed, x0 + 1, y0, z0));
        double c10 = Mth.lerp(tx, lattice3(seed, x0, y0 + 1, z0), lattice3(seed, x0 + 1, y0 + 1, z0));
        double c01 = Mth.lerp(tx, lattice3(seed, x0, y0, z0 + 1), lattice3(seed, x0 + 1, y0, z0 + 1));
        double c11 = Mth.lerp(tx, lattice3(seed, x0, y0 + 1, z0 + 1), lattice3(seed, x0 + 1, y0 + 1, z0 + 1));
        return Mth.lerp(tz, Mth.lerp(ty, c00, c10), Mth.lerp(ty, c01, c11));
    }

    private static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    private static double lattice3(long seed, int x, int y, int z) {
        return ((mix(seed + y * 0x2545F4914F6CDD1DL, x, z, 0x1A771CEL) >>> 11) * 0x1.0p-53);
    }

    // How much wider the tower is here than at its crown, as a fraction of its radius. 0 at the top,
    // strataTotal at the foot, never decreasing on the way down.
    private static double strataWiden(Tower tower, int y) {
        double fromTop = tower.topY() - y;
        double height = tower.height();
        double fine = bandRamp(fromTop, tower.strataFine(), tower.strataEase(), height);
        double coarse = bandRamp(fromTop, tower.strataCoarse(), tower.strataEase(), height);
        double mixed = fine * tower.strataBlend() + coarse * (1.0 - tower.strataBlend());
        return tower.strataTotal() * Math.pow(mixed, STRATA_CROWN_BIAS);
    }

    // One scale of banding, 0 at the crown and 1 at the foot. Flat through the body of each band and
    // eased across to the next over the first {@code ease} of it -- so the joint is a slope a couple of
    // blocks deep, which is what turns a lip into a shoulder.
    private static double bandRamp(double fromTop, double bandHeight, double ease, double height) {
        double u = fromTop / bandHeight;
        double band = Math.floor(u);
        double frac = Math.min(1.0, (u - band) / ease);
        double eased = band + frac * frac * (3.0 - 2.0 * frac);
        return eased / Math.max(1.0, height / bandHeight);
    }

    // Order-dependent 64-bit mix of the seed and a pair of coordinates (finalizer from splitmix64), so
    // neighbouring cells land nowhere near each other in the output.
    private static long mix(long seed, int a, int b, long salt) {
        long hash = seed ^ salt;
        hash = hash * 6364136223846793005L + (a * 0x9E3779B97F4A7C15L);
        hash = hash * 6364136223846793005L + (b * 0xC2B2AE3D27D4EB4FL);
        hash ^= hash >>> 33;
        hash *= 0xFF51AFD7ED558CCDL;
        hash ^= hash >>> 33;
        hash *= 0xC4CEB9FE1A85EC53L;
        hash ^= hash >>> 33;
        return hash;
    }

    // The configured block, falling back to stone for an id that names nothing.
    private static BlockState pillarBlock() {
        ResourceLocation id = ResourceLocation.tryParse(Config.PILLAR_BLOCK.get().trim());
        if (id == null) {
            return Blocks.STONE.defaultBlockState();
        }
        return BuiltInRegistries.BLOCK.getOptional(id)
                .map(net.minecraft.world.level.block.Block::defaultBlockState)
                .orElseGet(Blocks.STONE::defaultBlockState);
    }

    // The level's climate sampler, which places spawn and so the pillar groups around it.
    private static net.minecraft.world.level.biome.Climate.Sampler sampler(net.minecraft.server.level.ServerLevel level) {
        net.minecraft.world.level.levelgen.RandomState random = level.getChunkSource().randomState();
        return random.sampler();
    }
}
