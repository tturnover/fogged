package com.fogged.render;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import com.fogged.compat.SableCompatibility;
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

    // How far the spray's tint is blended toward white, 0 = the foam colour as painted, 1 = white.
    // The sprites carry their own soft shading, so multiplying them by the full foam colour lands much
    // darker than the flat ring drawn on the surface -- and spray is water thrown into the air, which
    // reads lighter than the surface it came off, not the same. One number to tune.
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
    // Waterline samples per Sable sub-level per tick. A probe only spawns spray when it lands on a
    // solid block of the hull, and it is thrown at the sub-level's whole bounding box -- most of which
    // is the water around the hull, not the hull -- so the hit rate is well under half and a ship threw
    // visibly less spray than a boat with a player in it. Roughly twice the probes to close that gap,
    // and half again on top for the rate below -- then halved with the entity rate.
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
        if ((double) Config.FOAM_WIDTH.get() <= 0.0) {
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

    // One WaterlineMap.channel of the foam colour, lifted toward white by SPRAY_WHITENING.
    private static float whitened(float c) {
        return c + (1.0F - c) * SPRAY_WHITENING;
    }

    // How far out spray is emitted: the map's own half-extent, capped. The entities that throw it are
    // the ones the map already tracks, so there is no point reaching past it.
    private static int particleRadius() {
        return Math.min(WaterlineMap.size() / 2, PARTICLE_RADIUS_MAX);
    }

    // Spray thrown by things crossing the surface, as opposed to the standing foam a shoreline makes.
    // Emission is once a tick, so everything here back-dates its spawn point along the travel of that
    // tick: a particle goes where the thing WAS at some fraction of the way through, not where it ended
    // up. Without that the trail is a row of clumps one tick's travel apart.
    // Rate scales with speed, so a drifting boat barely fizzes and a fast one throws a real wake, and
    // the particles are biased into the arc AHEAD of the direction of travel -- foam piles up against
    // the bow rather than ringing the hull evenly. Each one then carries a fraction of the entity's
    // own motion, so it slides backwards past it and is left behind instead of riding along.
    private static void emitWakeFoam(Level level, Vec3 camPos, double surfaceY, double band,
                                     ParticleOptions foam, RandomSource rnd) {
        double reach = particleRadius();
        double slab = Math.max(2.0, band);
        double low = MurkSurfaces.lowestNear(camPos.x, camPos.z, reach, surfaceY);
        AABB area = new AABB(camPos.x - reach, low - slab, camPos.z - reach,
                camPos.x + reach, surfaceY + slab, camPos.z + reach);
        // The band, not a strict straddle: a mob wading just under the surface or clearing it on a jump
        // is half in it, and the painted ring already says so (see WaterlineMap.bandSeedCells). Its spray fades over
        // the same half block, so the two agree instead of the particles cutting out a block early.
        for (Entity e : level.getEntities((Entity) null, area,
                e -> WaterlineMap.surfaceGap(e.getBoundingBox(), WaterlineMap.localSurface(e.getBoundingBox(), surfaceY)) < band)) {
            // Its own surface: a well's floor under it, or the open surface.
            double local = WaterlineMap.localSurface(e.getBoundingBox(), surfaceY);
            float near = WaterlineMap.bandFalloff(WaterlineMap.surfaceGap(e.getBoundingBox(), local), band);
            // How far it actually moved last tick, NOT getDeltaMovement(): on the client only the
            // local player keeps a meaningful delta, while every other entity is interpolated from
            // position packets and reports nothing. Reading the positions is what makes other players,
            // mobs and ridden boats throw a wake at all instead of only the player under your own feet.
            Vec3 motion = new Vec3(e.getX() - e.xOld, e.getY() - e.yOld, e.getZ() - e.zOld);
            double speed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
            double strength = Math.min(1.0, speed / FULL_SPEED);

            // The falloff scales how MUCH is thrown, not how fast the thing is going: strength still
            // shapes the wake into a bow wave, so a mob half under the surface throws a thinner version
            // of the same wake rather than a slow-looking one.
            int count = (int) Math.round(strength * WAKE_MAX * near);
            if (count == 0) {
                // Still, or nearly: the odd puff so a moored boat is not bone dry, and no more.
                if (rnd.nextFloat() >= STATIC_CHANCE * near) {
                    continue;
                }
                count = 1;
            }

            AABB box = e.getBoundingBox();
            double cx = (box.minX + box.maxX) * 0.5;
            double cz = (box.minZ + box.maxZ) * 0.5;
            double radius = 0.5 * Math.max(box.maxX - box.minX, box.maxZ - box.minZ);
            // Which way is "ahead". A still entity has no heading, so its lone puff goes anywhere.
            double heading = speed > 1.0e-4 ? Math.atan2(motion.z, motion.x) : rnd.nextDouble() * Math.PI * 2.0;

            for (int i = 0; i < count; i++) {
                // Spread narrows as it speeds up: slow means an even ring, fast means a tight bow wave.
                double spread = Math.PI * (1.0 - strength) + FRONT_ARC * strength;
                double angle = heading + (rnd.nextDouble() * 2.0 - 1.0) * spread;
                double ox = Math.cos(angle);
                double oz = Math.sin(angle);
                double rr = radius * (0.9 + rnd.nextDouble() * 0.35);
                double push = WAKE_SPREAD * (0.4 + strength);
                // Spread the tick's spray along the ground the entity actually covered, instead of
                // dropping all of it where the entity happens to be now. Stratified (i + random, not
                // just random) so the samples spread evenly over the interval rather than bunching.
                double t = (i + rnd.nextDouble()) / count;
                double lagX = motion.x * (1.0 - t);
                double lagZ = motion.z * (1.0 - t);
                double sx = cx - lagX + ox * rr, sz = cz - lagZ + oz * rr;
                // Where it lands, on whichever surface is there: thrown off a well's floor over its edge, it
                // does not hang in the air over the drop.
                if (MurkSurfaces.at(sx, sz, local, surfaceY) != local) {
                    continue;
                }
                spawnWake(level, foam, sx, local, sz, ox, oz, push, motion);
            }
        }

        // Sable ships and contraptions are not entities and never appear in the query above, but they
        // break the surface exactly as a boat does. Their waterline is sampled directly (see
        // SableCompatibility.sampleWakes), and each hit throws spray outward from the sub-level's
        // centre with the sub-level's own travel behind it.
        if (SABLE && Config.SABLE_FOAM.getAsBoolean()) {
            SableCompatibility.sampleWakes(level, surfaceY, band, SUBLEVEL_PROBES, rnd,
                    (wx, wz, motion, weight) -> {
                double speed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
                double strength = Math.min(1.0, speed / FULL_SPEED);
                // A probe that only came near the surface throws that much less often -- the same
                // falloff the entity wake gets, applied to how much is thrown rather than to the speed.
                if (weight < 1.0F && rnd.nextFloat() >= weight) {
                    return;
                }
                if (strength <= 0.0 && rnd.nextFloat() >= SUBLEVEL_STATIC_CHANCE) {
                    return; // moored: the odd puff along the hull, no more
                }
                // No centre to push away from here -- the probe landed somewhere along the hull, so
                // the spray leaves along the direction of travel, which is where a bow wave goes.
                double heading = speed > 1.0e-4 ? Math.atan2(motion.z, motion.x)
                        : rnd.nextDouble() * Math.PI * 2.0;
                double angle = heading + (rnd.nextDouble() * 2.0 - 1.0) * FRONT_ARC;
                // Same back-dating along the tick's travel as above. Probes arrive one at a time here
                // with no count to stratify against, so the sample is a plain random point in the
                // interval -- over a hull's worth of probes that still fills the gap evenly.
                double t = rnd.nextDouble();
                double ox = Math.cos(angle);
                double oz = Math.sin(angle);
                double sx = wx - motion.x * (1.0 - t);
                double sz = wz - motion.z * (1.0 - t);
                // The probe found the hull, so the point is usually inside it, where the puff would be
                // born buried and culled. Walked out along its own throw to the hull's outer face.
                int step = 0;
                while (SableCompatibility.insideHull(level, sx, surfaceY + 0.05, sz)) {
                    if (++step > HULL_EXIT_STEPS) {
                        return;
                    }
                    sx += ox * HULL_EXIT_STEP;
                    sz += oz * HULL_EXIT_STEP;
                }
                spawnWake(level, foam, sx, surfaceY, sz, ox, oz, WAKE_SPREAD * (0.4 + strength), motion);
            });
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
                                  double outX, double outZ, double push, Vec3 motion) {
        // On the open surface, a sealed room's air over it throws no murk; on a room's own surface the air
        // is where the spray goes.
        if (surfaceY == MurkField.openSurface(level) && (AirtightView.inRoom(net.minecraft.core.BlockPos.containing(x, surfaceY + 0.05, z))
                || AirtightView.surfaceOverRoom(level, x, z))) {
            return;
        }
        // Nor where the open surface is cut away (a well, a ship room): no murk there to throw.
        if (MurkSurfaces.rainSurface(level, net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(z)) < surfaceY - 0.5) {
            return;
        }
        level.addParticle(foam, x, surfaceY + 0.05, z,
                outX * push - motion.x * WAKE_DRAG, 0.0, outZ * push - motion.z * WAKE_DRAG);
    }
}
