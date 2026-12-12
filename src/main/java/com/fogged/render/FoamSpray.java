package com.fogged.render;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import com.fogged.CompatConfig;
import com.fogged.RenderConfig;
import com.fogged.compat.SableCompatibility;
import com.fogged.compat.SableSurfaceSamples;
import com.fogged.registry.ModParticles;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The murk's foam thrown as particles: the standing kind along the waterline the map found, and the
 * spray of whatever crosses the surface -- an entity's bow wave, a Sable hull's. Fed each tick by
 * {@link WaterlineMap}, whose fields it reads.
 */
final class FoamSpray {

    private FoamSpray() {}

    private static final boolean SABLE = net.neoforged.fml.ModList.get().isLoaded("sable");

    // How far out spray from crossing entities is thrown, bounded by the map that feeds the query.
    private static final int PARTICLE_RADIUS_MAX = 48;

    // How far the spray's tint is blended toward white: the sprites' own shading darkens them, and thrown
    // water reads lighter than the surface it came off.
    private static final float SPRAY_WHITENING = 0.3F;

    // A crossing entity throws spray in proportion to how fast it is going, piled up ahead of it.
    private static final double FULL_SPEED = 0.4;          // blocks/tick counting as "fast"
    private static final double WAKE_MAX = 2.25;           // particles per entity per tick at full speed
    private static final float STATIC_CHANCE = 0.045F;     // ...and how often a still one manages one
    // The same for a moored sub-level, per probe. Kept where the entity rate used to be: a hull the
    // size of a ship is what this fires against, and halving the entity rate was about the crowd of
    // spray a moving mob throws, not about ships.
    private static final float SUBLEVEL_STATIC_CHANCE = 0.09F;
    private static final double FRONT_ARC = 0.9;           // radians of spread the bow wave piles into
    private static final double WAKE_DRAG = 0.6;           // how much of the entity's motion the spray keeps
    private static final double WAKE_SPREAD = 0.06;        // blocks/tick the wave travels outward at
    // Waterline probes per Sable sub-level per tick: thrown at its whole box, most of which is water, so
    // well under half hit the hull, and this many match a boat's spray.
    private static final int SUBLEVEL_PROBES = 36;

    // Throw this tick's foam: the standing kind along the waterline, and the spray of anything
    // crossing it.
    static void emit(Level level, Vec3 camPos, int surfaceRow) {
        // Match the rendered plane height exactly (surfaceRow is its floored block row, not the surface).
        double surfaceY = MurkField.openSurface(level);
        double low = MurkSurfaces.lowestNear(camPos.x, camPos.z, particleRadius(), surfaceY);
        if (camPos.y > surfaceY + 32.0 || camPos.y < low - 32.0) {
            return; // only when the camera is near the surface
        }
        if ((double) RenderConfig.FOAM_WIDTH.get() <= 0.0) {
            return; // foam turned off
        }
        // Tinted campfire smoke (see FoamParticle): big, soft and slow-rising, which reads as foam
        // mist lying on the surface. The nozzle filter's own puffs are a separate, smaller particle.
        float[] pc = Config.foamColor();
        ParticleOptions foam = ColorParticleOption.create(ModParticles.FOAM.get(),
                whitened(pc[0]), whitened(pc[1]), whitened(pc[2]));
        RandomSource rnd = level.getRandom();

        // Standing foam along the waterline comes from FoamSites, which remembers where the surface
        // touches blocks per chunk and so reaches the whole loaded world. Scattering samples over this
        // map instead capped foam at the map's own edge and made it travel with the player.
        double band = WaterlineMap.foamBand();
        FoamSites.tick(level, camPos, surfaceRow, surfaceY, band, foam, rnd);
        // Spray thrown by things crossing it is per-entity and stays close, since that is where the
        // entities are.
        emitWakeFoam(level, camPos, surfaceY, band, foam, rnd);
    }

    // One WaterlineTexture.channel of the foam colour, lifted toward white by SPRAY_WHITENING.
    private static float whitened(float c) {
        return c + (1.0F - c) * SPRAY_WHITENING;
    }

    // How far out spray is emitted: the map's own half-extent, capped. The entities that throw it are
    // the ones the map already tracks, so there is no point reaching past it.
    private static int particleRadius() {
        return Math.min(WaterlineMap.size() / 2, PARTICLE_RADIUS_MAX);
    }

    // Spray thrown by things crossing the surface, at a rate that grows with speed and biased ahead into a
    // bow wave; each piece is back-dated along the tick's travel, or a trail is clumps a tick apart.
    private static void emitWakeFoam(Level level, Vec3 camPos, double surfaceY, double band,
                                     ParticleOptions foam, RandomSource rnd) {
        double reach = particleRadius();
        double slab = Math.max(2.0, band);
        double low = MurkSurfaces.lowestNear(camPos.x, camPos.z, reach, surfaceY);
        AABB area = new AABB(camPos.x - reach, low - slab, camPos.z - reach,
                camPos.x + reach, surfaceY + slab, camPos.z + reach);
        // The band, not a strict straddle, as the painted ring has it (WaterlineSeeds.bandSeedCells).
        for (Entity e : level.getEntities((Entity) null, area, e -> true)) {
            if (WaterlineSeeds.surfaceGap(e.getBoundingBox(), WaterlineSeeds.localSurface(e.getBoundingBox(), surfaceY)) < band) {
                entityWake(level, e, surfaceY, band, foam, rnd);
            }
        }
        // Sable ships are not entities but break the surface as a boat does; their waterline is probed.
        if (SABLE && CompatConfig.SABLE_FOAM.getAsBoolean()) {
            HULLS.set(level, foam, rnd, surfaceY);
            SableSurfaceSamples.sampleWakes(level, surfaceY, band, SUBLEVEL_PROBES, rnd, HULLS);
            HULLS.set(null, null, null, 0.0); // hold no level past the tick
        }
    }

    // One entity's wake, on its own surface (a well's floor or the open one). Motion is read from its
    // positions, as on the client only the local player keeps a real delta.
    private static void entityWake(Level level, Entity e, double surfaceY, double band, ParticleOptions foam,
            RandomSource rnd) {
        double local = WaterlineSeeds.localSurface(e.getBoundingBox(), surfaceY);
        float near = WaterlineSeeds.bandFalloff(WaterlineSeeds.surfaceGap(e.getBoundingBox(), local), band);
        double mx = e.getX() - e.xOld;
        double mz = e.getZ() - e.zOld;
        double speed = Math.sqrt(mx * mx + mz * mz);
        double strength = Math.min(1.0, speed / FULL_SPEED);
        // The band's falloff thins how much is thrown, not the speed, so a half-sunk mob throws the same wake thinner.
        int count = (int) Math.round(strength * WAKE_MAX * near);
        if (count == 0) {
            if (rnd.nextFloat() >= STATIC_CHANCE * near) {
                return;
            }
            count = 1; // still: the odd puff, so a moored boat is not bone dry
        }
        AABB box = e.getBoundingBox();
        double cx = (box.minX + box.maxX) * 0.5;
        double cz = (box.minZ + box.maxZ) * 0.5;
        double radius = 0.5 * Math.max(box.maxX - box.minX, box.maxZ - box.minZ);
        double heading = speed > 1.0e-4 ? Math.atan2(mz, mx) : rnd.nextDouble() * Math.PI * 2.0;
        for (int i = 0; i < count; i++) {
            // Slow is an even ring, fast a tight bow wave.
            double spread = Math.PI * (1.0 - strength) + FRONT_ARC * strength;
            double angle = heading + (rnd.nextDouble() * 2.0 - 1.0) * spread;
            double ox = Math.cos(angle);
            double oz = Math.sin(angle);
            double rr = radius * (0.9 + rnd.nextDouble() * 0.35);
            double push = WAKE_SPREAD * (0.4 + strength);
            double t = (i + rnd.nextDouble()) / count; // stratified along the tick's travel
            double sx = cx - mx * (1.0 - t) + ox * rr;
            double sz = cz - mz * (1.0 - t) + oz * rr;
            if (MurkSurfaces.at(sx, sz, local, surfaceY) != local) {
                continue; // thrown off a well's floor over its edge: not left hanging over the drop
            }
            spawnWake(level, foam, sx, local, sz, ox, oz, push, mx, mz);
        }
    }

    // One probe where a ship's hull meets the surface: spray along its travel, walked out of the hull, or
    // it is born buried and culled. A probe only near the surface throws that much less often.
    private static void hullWake(Level level, ParticleOptions foam, RandomSource rnd, double surfaceY, double wx,
            double wz, double mx, double mz, float weight) {
        double speed = Math.sqrt(mx * mx + mz * mz);
        double strength = Math.min(1.0, speed / FULL_SPEED);
        if (weight < 1.0F && rnd.nextFloat() >= weight) {
            return;
        }
        if (strength <= 0.0 && rnd.nextFloat() >= SUBLEVEL_STATIC_CHANCE) {
            return; // moored: the odd puff along the hull, no more
        }
        double heading = speed > 1.0e-4 ? Math.atan2(mz, mx) : rnd.nextDouble() * Math.PI * 2.0;
        double angle = heading + (rnd.nextDouble() * 2.0 - 1.0) * FRONT_ARC;
        double t = rnd.nextDouble(); // one probe at a time: nothing to stratify against
        double ox = Math.cos(angle);
        double oz = Math.sin(angle);
        double sx = wx - mx * (1.0 - t);
        double sz = wz - mz * (1.0 - t);
        for (int step = 0; SableCompatibility.insideHull(level, sx, surfaceY + 0.05, sz); step++) {
            if (step >= HULL_EXIT_STEPS) {
                return;
            }
            sx += ox * HULL_EXIT_STEP;
            sz += oz * HULL_EXIT_STEP;
        }
        spawnWake(level, foam, sx, surfaceY, sz, ox, oz, WAKE_SPREAD * (0.4 + strength), mx, mz);
    }

    // Takes the hull probes SableCompatibility samples, reused every tick rather than a capturing lambda.
    private static final HullSink HULLS = new HullSink();
    private static final net.minecraft.core.BlockPos.MutableBlockPos SPAWN_AT = new net.minecraft.core.BlockPos.MutableBlockPos();

    private static final class HullSink implements SableSurfaceSamples.WakeSink {
        private Level level;
        private ParticleOptions foam;
        private RandomSource rnd;
        private double surfaceY;

        void set(Level level, ParticleOptions foam, RandomSource rnd, double surfaceY) {
            this.level = level;
            this.foam = foam;
            this.rnd = rnd;
            this.surfaceY = surfaceY;
        }

        @Override
        public void accept(double worldX, double worldZ, double motionX, double motionZ, float weight) {
            hullWake(level, foam, rnd, surfaceY, worldX, worldZ, motionX, motionZ, weight);
        }
    }

    // How a hull spray point is walked out of the hull: a quarter block at a time, at most a block and a
    // half, past which the throw points back across the deck and is dropped.
    private static final double HULL_EXIT_STEP = 0.25;
    private static final int HULL_EXIT_STEPS = 6;

    // One piece of spray: it travels OUTWARD from where it was thrown, faster the faster the thing
    // that threw it, while giving up that thing's own motion. Outward carries the wave off across the
    // surface; losing the motion means whatever threw it leaves it behind rather than dragging it
    // along -- the two together open into a V behind anything moving quickly.
    private static void spawnWake(Level level, ParticleOptions foam, double x, double surfaceY, double z,
                                  double outX, double outZ, double push, double mx, double mz) {
        // On the open surface, a sealed room's air over it throws no murk; on a room's own surface the air
        // is where the spray goes.
        if (surfaceY == MurkField.openSurface(level) && (AirtightView.inRoom(SPAWN_AT.set(x, surfaceY + 0.05, z))
                || AirtightView.surfaceOverRoom(level, x, z))) {
            return;
        }
        // Nor where the open surface is cut away (a well, a ship room): no murk there to throw.
        if (MurkSurfaces.rainSurface(level, net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(z)) < surfaceY - 0.5) {
            return;
        }
        level.addParticle(foam, x, surfaceY + 0.05, z,
                outX * push - mx * WAKE_DRAG, 0.0, outZ * push - mz * WAKE_DRAG);
    }
}
