package com.fogged.block;

import java.util.List;

import com.fogged.air.AirFill;
import com.fogged.registry.ModParticles;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/** The air specks a compressor shows: pouring out of its outlets, or streaming to the hole a room leaks by. */
final class CompressorSpecks {
    private static final float[] AIR_TINT = {0.92F, 0.96F, 1.0F};

    private CompressorSpecks() {
    }

    private static ParticleOptions speck() {
        return ColorParticleOption.create(ModParticles.AIR.get(), AIR_TINT[0], AIR_TINT[1], AIR_TINT[2]);
    }

    // This tick's specks for a unit in `state`; `path` is the leak path, the last two cells either side of the hole.
    static void emit(ServerLevel level, CompressorState state, List<AirFill.Seed> seeds, long[] path,
            double took) {
        assert level != null && state != null : "specks without a level or state";
        assert seeds != null && path != null : "specks without seeds or a path";
        RandomSource rand = level.random;
        if (seeds.isEmpty()) {
            return;
        }
        switch (state) {
            case PRESSURIZING -> {
                // Air pouring out of the outlets, as much as is going in.
                for (int k = Math.min(4, (int) Math.ceil(took)); k > 0; k--) {
                    seedSpeck(level, seeds.get(rand.nextInt(seeds.size())), 0.12, rand);
                }
            }
            case SEALED -> {
                // A breath out of an outlet now and then: it is running, and the room is full.
                if (rand.nextInt(10) == 0) {
                    seedSpeck(level, seeds.get(rand.nextInt(seeds.size())), 0.05, rand);
                }
            }
            case LEAK -> leak(level, path, rand);
            case OVERSIZE, VENTED -> {
                // Sputtering: the air goes out and never comes back up to pressure.
                if (rand.nextInt(6) == 0) {
                    seedSpeck(level, seeds.get(rand.nextInt(seeds.size())), 0.15, rand);
                }
            }
            default -> {
            }
        }
    }

    // Specks streaming down the path the air takes to the hole, and spraying out of it.
    private static void leak(ServerLevel level, long[] path, RandomSource rand) {
        if (path.length < 2 || level.getGameTime() % 2 != 0) {
            return;
        }
        for (int k = 0; k < 3; k++) {
            int i = rand.nextInt(path.length - 1);
            flowSpeck(level, path[i], path[i + 1], 0.12);
        }
        int end = path.length - 1;
        flowSpeck(level, path[end - 1], path[end], 0.25);
    }

    // A speck in from -> to, starting somewhere in the `from` cell and drifting toward `to`.
    private static void flowSpeck(ServerLevel level, long from, long to, double speed) {
        assert level != null && speed >= 0.0 : "speck without a level, speed " + speed;
        if (from == Long.MIN_VALUE) {
            return;
        }
        RandomSource rand = level.random;
        double fx = BlockPos.getX(from) + 0.2 + rand.nextDouble() * 0.6;
        double fy = BlockPos.getY(from) + 0.2 + rand.nextDouble() * 0.6;
        double fz = BlockPos.getZ(from) + 0.2 + rand.nextDouble() * 0.6;
        Vec3 dir = new Vec3(BlockPos.getX(to) - BlockPos.getX(from), BlockPos.getY(to) - BlockPos.getY(from),
                BlockPos.getZ(to) - BlockPos.getZ(from));
        if (dir.lengthSqr() < 1.0E-6) {
            dir = new Vec3(rand.nextGaussian(), rand.nextGaussian(), rand.nextGaussian());
        }
        dir = dir.normalize().scale(speed);
        // count 0: the offset is the velocity, so the speck moves exactly along the flow.
        level.sendParticles(speck(), fx, fy, fz, 0, dir.x, dir.y, dir.z, 1.0);
    }

    // A speck out of the face the air comes in through: the outlet, or a duct's open end.
    private static void seedSpeck(ServerLevel level, AirFill.Seed seed, double speed, RandomSource rand) {
        Direction facing = seed.into();
        BlockPos member = seed.pos().relative(facing.getOpposite());
        Vec3 face = Vec3.atCenterOf(member).add(Vec3.atLowerCornerOf(facing.getNormal()).scale(0.55));
        double x = face.x + (rand.nextDouble() - 0.5) * 0.7 * (facing.getAxis() == Direction.Axis.X ? 0 : 1);
        double y = face.y + (rand.nextDouble() - 0.5) * 0.7 * (facing.getAxis() == Direction.Axis.Y ? 0 : 1);
        double z = face.z + (rand.nextDouble() - 0.5) * 0.7 * (facing.getAxis() == Direction.Axis.Z ? 0 : 1);
        level.sendParticles(speck(), x, y, z, 0,
                facing.getStepX() * speed, facing.getStepY() * speed, facing.getStepZ() * speed, 1.0);
    }
}
