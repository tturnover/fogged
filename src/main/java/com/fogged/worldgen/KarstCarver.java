package com.fogged.worldgen;

import com.fogged.Config;
import com.fogged.WorldgenConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import static com.fogged.worldgen.KarstRock.*;
import static com.fogged.worldgen.KarstShape.*;
import static com.fogged.worldgen.KarstPillarsFeature.*;
import static com.fogged.worldgen.KarstPlacement.*;

/** Carves one karst tower into the world layer by layer, then dresses its faces and plantable ledges. */
final class KarstCarver {
    private KarstCarver() {
    }

    // What carving one tower in one chunk works from, made once for it: the chunk's columns, the dressing
    // lines, and soil owed to each column (carving runs down, so grass leaves dirt for the layers below).
    static final class Carve {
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
        final boolean greenery = WorldgenConfig.PILLAR_GREENERY.get();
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
            this.bands = WorldgenConfig.PILLAR_STONE_BANDS.get() && stone.is(Blocks.STONE);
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
    static boolean carve(WorldGenLevel level, Tower tower, BlockState stone, double waterMark,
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
    static boolean carveLayer(Carve c, int y, Layer above, Layer current, Layer below) {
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
    static double skirtSlack(Carve c, int column, int y) {
        double aboveGround = y - c.groundY[column];
        double rise = c.apron[column] * APRON_RISE_PER_BLOCK;
        if (aboveGround < 0.0 || aboveGround >= rise || rise <= 0.0) {
            return 0.0;
        }
        double t = 1.0 - aboveGround / rise;
        return c.apron[column] * t * t;
    }

    // One block of the tower or its skirt: grass and its soil, else rock; then the face's dressing.
    static boolean carveBlock(Carve c, int x, int y, int z, Layer above, Layer current, Layer below) {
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
    static BlockState rockFor(Carve c, int x, int y, int z, int column, Layer current, boolean inTower,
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
    static void dressFaces(Carve c, int x, int y, int z, Layer current, Layer below) {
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

    // The real floor a scree slope can rest on: from the ocean floor heightmap, down through ice (which
    // blocks motion) and the water under it.
    static int solidGround(WorldGenLevel level, BlockPos.MutableBlockPos probe, int x, int z) {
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

    // Whether there is open sky-side air directly above -- a tower driven up through a mountain has
    // stone over most of it, and soil buried in rock is just a brown stripe.
    static boolean plantable(WorldGenLevel level, int x, int y, int z) {
        return level.getBlockState(new BlockPos(x, y, z)).isAir();
    }

    // A tower's level ground and what stands on it, by climate; soil is left to carveBlock. Every roll
    // is positional, so the same seed grows the same thing however the world is explored.
    static void dress(WorldGenLevel level, KarstDressing.Climate climate, long seed,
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

}
