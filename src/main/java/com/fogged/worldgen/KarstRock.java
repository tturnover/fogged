package com.fogged.worldgen;

import com.fogged.Config;
import com.fogged.WorldgenConfig;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import static com.fogged.worldgen.KarstPillarsFeature.*;
import static com.fogged.worldgen.KarstShape.*;
import static com.fogged.worldgen.KarstCarver.*;
import static com.fogged.worldgen.KarstPlacement.*;

/** The karst pillars' rock: palette, bedding layers, ice and vine lines, and the noise that drives them. */
final class KarstRock {
    private KarstRock() {
    }

    // A repeatable value in [0, 1) for one block, for scattering decisions that need no other state.
    static double dither(long seed, int x, int y, int z) {
        return ((mix(seed ^ (y * 0x9E3779B97F4A7C15L), x, z, 0xD177E4L) >>> 11) * 0x1.0p-53);
    }

    static BlockState palette(int index, BlockState base) {
        return index == 0 ? base : PALETTE_VARIANT[index - 1];
    }

    /** One tower's bedding: the axis its layers stack along, and what lies at each step of it. */
    record Bedding(double axisX, double axisY, double axisZ, int rampMin,
            BlockState[] rock, double[] radial, long noiseSeed) {}

    // Roll a tower's bedding. Derived from the tower's own seed, so every chunk that touches it builds
    // the same layers and they meet across the join.
    static Bedding rollBedding(Tower tower, BlockState base) {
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
    static int rollLayer(RandomSource rnd, int previous) {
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
    static BlockState rockAt(Tower tower, Bedding bedding, int x, int y, int z,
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
    static BlockState country(BlockState rock, int y) {
        return y < 0 && rock.is(Blocks.STONE) ? Blocks.DEEPSLATE.defaultBlockState() : rock;
    }

    /** True where ice is allowed to form at all. */
    static boolean icy(Tower tower, int x, int y, int z) {
        return bedNoise3(tower.strataSeed() + 61L, x, y, z, FROST_PATCH_CELL) > FROST_PATCH_THRESHOLD;
    }

    /** True on a Voronoi cell border -- the seams vines follow. */
    static boolean vineLine(Tower tower, int x, int y, int z) {
        return voronoiEdge(tower.strataSeed() + 83L, x, y, z, VINE_CELL) < VINE_LINE_WIDTH;
    }

    // Distance from the border between two Voronoi cells, in blocks: the gap between the nearest
    // feature point and the second nearest. Zero exactly on a border and rising away from it, so
    // thresholding it low draws the borders as connected lines rather than as scattered dots.
    static double voronoiEdge(long seed, int x, int y, int z, double cell) {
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
    static double bedNoise3(long seed, int x, int y, int z, double cell) {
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

    static double smooth(double t) {
        return t * t * (3.0 - 2.0 * t);
    }

    static double lattice3(long seed, int x, int y, int z) {
        return ((mix(seed + y * 0x2545F4914F6CDD1DL, x, z, 0x1A771CEL) >>> 11) * 0x1.0p-53);
    }

    // The configured block, falling back to stone for an id that names nothing.
    static BlockState pillarBlock() {
        ResourceLocation id = ResourceLocation.tryParse(WorldgenConfig.PILLAR_BLOCK.get().trim());
        if (id == null) {
            return Blocks.STONE.defaultBlockState();
        }
        return BuiltInRegistries.BLOCK.getOptional(id)
                .map(net.minecraft.world.level.block.Block::defaultBlockState)
                .orElseGet(Blocks.STONE::defaultBlockState);
    }

}
