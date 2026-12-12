package com.fogged.worldgen;

import com.fogged.Config;
import com.fogged.WorldgenConfig;

import com.mojang.serialization.Codec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.util.StringRepresentable;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import static com.fogged.worldgen.KarstRock.*;
import static com.fogged.worldgen.KarstShape.*;
import static com.fogged.worldgen.KarstCarver.*;
import static com.fogged.worldgen.KarstPlacement.*;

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
    static final int ANGULAR_STEPS = 64;

    // Cross-section harmonics: a tower's outline is 1 + sum of these, so it is lumpy and lopsided
    // rather than round. Low orders (2, 3) give the broad lopsidedness, 5 and 7 the vertical fluting.
    static final int[] LUMP_ORDERS = { 2, 3, 5, 7 };
    static final double[] LUMP_AMPLITUDES = { 0.20, 0.13, 0.07, 0.04 };

    // The most the harmonics can add to a radius (their amplitudes all in phase), used to bound how
    // far a tower can possibly reach so the candidate search never misses one.
    static final double LUMP_MAX = 1.0 + 0.20 + 0.13 + 0.07 + 0.04;

    // How fast the cross-section turns as it rises, at zero facet strength: kept small, as flutes that
    // wind smear the flank into a spiral where straight ones read as carved.
    static final double TWIST_PER_BLOCK_MAX = 0.004;

    // Strata widen the tower downward in steps, never inward, so every joint is a shoulder and not an
    // overhang. Two band scales at incommensurate heights make the steps irregular.
    static final double STRATA_TOTAL_MIN = 0.45;  // how much wider the foot is than the crown
    static final double STRATA_TOTAL_MAX = 1.10;
    static final double STRATA_FINE_MIN = 6.0;    // band heights, in blocks
    static final double STRATA_FINE_MAX = 12.0;
    static final double STRATA_COARSE_MIN = 18.0;
    static final double STRATA_COARSE_MAX = 34.0;
    static final double STRATA_EASE_MIN = 0.12;   // share of a band spent easing out to it
    static final double STRATA_EASE_MAX = 0.32;

    // Bias the widening towards the crown, so most of the stepping happens over the stretch anyone
    // actually sees rather than being spread evenly over a hundred blocks of buried rock.
    static final double STRATA_CROWN_BIAS = 0.55;

    // Ribs: the support clamp carries anything jutting out down to the foot as a buttress, so relief is
    // built by adding rock, never by cutting it away.
    static final int RIBS_PER_BAND = 2;
    static final double RIB_EXTRA_MAX = 0.30;      // as a share of the tower's radius
    static final double RIB_HALF_WIDTH_MIN = 0.35; // radians
    static final double RIB_HALF_WIDTH_MAX = 1.10;


    // The undercut at the murk's high-water mark: how deep the notch bites and how tall it is.
    static final double NOTCH_DEPTH = 0.35;
    static final double NOTCH_HALF_HEIGHT = 4.0;

    // Taper (narrowing from base to cap) and cap depth are rolled per tower rather than fixed: a
    // Cape-Pillar column is near enough sheer and flat-topped, a Ha Long tower tapers and domes.
    static final double TAPER_MIN = 0.02;
    static final double TAPER_MAX = 0.12;
    // Cap depth as a multiple of the tower's RADIUS, not its height. A cap is a rounding of the top,
    // so it belongs to how wide the tower is: as a fraction of height, the same setting domed a broad
    // tower nicely and drew a slender one out into a 25-block needle with no top to stand on.
    static final double DOME_RADII_MIN = 0.3;
    static final double DOME_RADII_MAX = 1.4;
    static final double DOME_FRACTION_MAX = 0.3;

    // Sides a faceted tower may break into. Real columnar jointing is mostly five- and six-sided.
    static final int FACET_SIDES_MIN = 4;
    static final int FACET_SIDES_MAX = 7;

    // At full facet strength the lumps are reduced to this share of themselves -- a flat-faced column
    // should not also be knobbly.
    static final double LUMP_SUPPRESSION = 0.7;

    // A bench juts this far out, as a share of the tower's radius, and stands this many blocks thick.
    static final double LEDGE_EXTRA_MIN = 0.35;
    static final double LEDGE_EXTRA_MAX = 0.6;
    static final int LEDGE_THICKNESS_MIN = 2;
    static final int LEDGE_THICKNESS_MAX = 4;
    static final double LEDGE_HALF_WIDTH_MIN = 0.5;  // radians of the tower it wraps around
    static final double LEDGE_HALF_WIDTH_MAX = 1.5;

    // Soil under the grass on a bench, in blocks.
    static final int SOIL_DEPTH = 2;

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
    record Ledge(int topY, int thickness, double angle, double halfWidth, double extra) {}

    /** Everything about one tower, all of it derived from the seed and the cell -- see the class note. */
    record Tower(double baseX, double baseZ, int bottomY, int topY, double radius,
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
        if (!WorldgenConfig.GENERATE_PILLARS.get()) {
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
        if (erosion > 0 || WorldgenConfig.PILLAR_GREENERY.get() || WorldgenConfig.PILLAR_CLIMATE.get()) {
            readGround(level, chunkMinX, chunkMinZ, groundY, groundBlock);
        }

        // Everything needed to ask what biome a point is in without touching its chunk.
        BiomeSource biomeSource = context.chunkGenerator().getBiomeSource();
        net.minecraft.world.level.biome.Climate.Sampler sampler =
                sampler(level.getLevel());

        int spacing = WorldgenConfig.PILLAR_GROUP_SPACING.getAsInt();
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
                    KarstDressing.Climate climate = WorldgenConfig.PILLAR_CLIMATE.get()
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
    static void readGround(WorldGenLevel level, int chunkMinX, int chunkMinZ, int[] groundY,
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

    // How far a ridge tower may wander off the crest line, and how often the crest simply misses one --
    // enough to notch it here and there without breaking it into separate stacks.
    static final double RIDGE_WANDER = 9.0;
    static final double RIDGE_GAP_CHANCE = 0.08;

    // Towers along a crest are stepped at this share of their mean diameter, so consecutive ones
    // overlap and the ridge fuses into a wall rather than standing as a row of spires.
    static final double RIDGE_STEP_OF_DIAMETER = 0.85;

    // Grid step a cluster scatters its isles on; the count follows from the cluster's area.
    static final double ISLE_STEP = 22.0;

    // How close to the world spawn the guaranteed first group is planted.
    static final double SPAWN_RADIUS = 100.0;

    static volatile SpawnAnchor spawnAnchor;

    static final Ledge[] NO_LEDGES = new Ledge[0];

    // How far below the waterline the flanks are still dressed with ice or vines.
    static final int FACE_DRESS_DEPTH = 72;

    static final Direction[] HORIZONTAL = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST };

    static RandomSource positional(long seed, int a, int b, long salt) {
        return RandomSource.create(mix(seed, a, b, salt));
    }

    static RandomSource positional(long seed, int x, int y, int z, long salt) {
        return RandomSource.create(mix(seed ^ (y * 0x9E3779B97F4A7C15L), x, z, salt));
    }

    // The debris skirt rises this many blocks for every block it spreads outward, so a wider setting
    // gives a longer, shallower scree slope rather than a taller heap.
    static final double APRON_RISE_PER_BLOCK = 0.9;

    // Scale of the wobble in the skirt's reach, so it piles unevenly round the foot instead of ringing
    // it like a collar.
    static final double APRON_NOISE_CELL = 11.0;

    // Bedding after Create's LayeredOreFeature: layers along a tilted axis, each its own thickness and
    // rock, boundaries wandering in 3D and pinching out. The axis stays near upright, or a tall tower's beds become stripes.
    static final double AXIS_MIN_VERTICALITY = 0.60;
    static final int LAYER_THICKNESS_MIN = 1;
    static final int LAYER_THICKNESS_MAX = 5;
    static final double LAYER_NOISE_CELL = 8.0;      // Create samples its noise at 0.125/block
    static final double LAYER_NOISE_BLOCKS = 1.8;    // how far the boundaries wander
    static final double LAYER_RADIAL_MIN = 0.5;      // Create: randomBetween(0.5, 1.0)
    static final double LAYER_ROUGH_MIN = 0.75;      // Create: map(noise, -1, 1, 0.75, 1.0)

    // The rocks a layer may be, and how often; index 0 is pillarBlock, resolved per tower. Immutable, as
    // chunks generate on several threads at once.
    static final BlockState[] PALETTE_VARIANT = {
            Blocks.TUFF.defaultBlockState(),
            Blocks.ANDESITE.defaultBlockState(),
            Blocks.GRANITE.defaultBlockState(),
            Blocks.DIORITE.defaultBlockState(),
            Blocks.CALCITE.defaultBlockState() };
    static final int[] PALETTE_WEIGHT = { 5, 3, 3, 2, 2, 1 };
    static final int PALETTE_TOTAL = 16; // == sum(PALETTE_WEIGHT)

    // --- where the dressing goes -------------------------------------------------------------------

    // Ice in patches over about a quarter of the rock; the threshold is measured, as this noise's median
    // is 0.612 (0.71 gave 25% on a sampled face).
    static final double FROST_PATCH_CELL = 15.0;
    static final double FROST_PATCH_THRESHOLD = 0.71;

    // Vines follow the borders of a Voronoi field, continuous seams as a creeper follows cracks. Border
    // width measured on the same face: 0.75 gives ~31% of it.
    static final double VINE_CELL = 9.0;
    static final double VINE_LINE_WIDTH = 0.75;

    // Order-dependent 64-bit mix of the seed and a pair of coordinates (finalizer from splitmix64), so
    // neighbouring cells land nowhere near each other in the output.
    static long mix(long seed, int a, int b, long salt) {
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

}
