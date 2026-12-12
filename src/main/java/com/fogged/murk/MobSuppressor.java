package com.fogged.murk;

import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.Fogged;
import com.fogged.air.Shelter;
import com.fogged.registry.ModDamageTypes;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.FinalizeSpawnEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

// Mobs not in ALLOWED_MOBS can't spawn on the fogged side (outside spheres, per MOB_SPAWNS_IN_SPHERES) and
// any that get there suffocate after a delay, running for air (FogEscapeGoal). Players are BreathHandler's;
// server side only.
@EventBusSubscriber(modid = Fogged.MODID)
public class MobSuppressor {

    // Per-entity persistent counter (ticks spent submerged in the murk), so the timer survives chunk
    // reloads and rides along with the entity rather than living in a side map.
    private static final String SUBMERGED_TICKS = Fogged.MODID + ":murkTicks";

    // Movement-speed modifier for the escape run, matching vanilla panic: a mob fleeing the murk moves
    // like one fleeing anything else, so mods that scale mob speed scale this too.
    private static final double ESCAPE_SPEED = 1.25;

    // Block natural/structure/spawner spawns of non-allowed mobs on the fogged side of the surface.
    @SubscribeEvent
    static void onFinalizeSpawn(FinalizeSpawnEvent event) {
        if (!AirConfig.MOB_SUFFOCATION.get()) {
            return;
        }
        Mob mob = event.getEntity();
        Level level = mob.level();
        if (!MurkField.under(level, event.getX(), event.getY(), event.getZ()) || Config.mobAllowedUnderFog(mob.getType())) {
            return;
        }
        // A sphere is breathable air, so it spawns like anywhere above the surface -- the mob only
        // starts suffocating if it wanders out.
        if (AirConfig.MOB_SPAWNS_IN_SPHERES.get()
                && Shelter.isBreathable(level, new Vec3(event.getX(), event.getY(), event.getZ()))) {
            return;
        }
        event.setSpawnCancelled(true);
    }

    // Give every pathfinding mob the run-for-air goal as it enters the world. It is added regardless of
    // config -- the goal itself reads the config each tick, so toggling mobEscape takes effect on mobs
    // already loaded instead of only on ones that join afterwards.
    @SubscribeEvent
    static void onJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide || !(event.getEntity() instanceof PathfinderMob mob)) {
            return;
        }
        // An entity can join a level more than once over its life; without this the goals would stack.
        if (hasEscapeGoal(mob)) {
            return;
        }
        // Priority 0: drowning outranks whatever else the mob (or another mod) wants to do.
        mob.goalSelector.addGoal(0, new FogEscapeGoal(mob, ESCAPE_SPEED));
    }

    // Drown out non-allowed mobs that are under the fog: count up while submerged, damage past the delay.
    @SubscribeEvent
    static void onEntityTick(EntityTickEvent.Post event) {
        if (!AirConfig.MOB_SUFFOCATION.get()) {
            return;
        }
        Entity entity = event.getEntity();
        if (!(entity instanceof Mob mob) || mob.level().isClientSide) {
            return;
        }

        Level level = mob.level();
        boolean inMurk = !Config.mobAllowedUnderFog(mob.getType())
                && MurkField.breathing(mob); // the players' line; a filter sphere or sealed room shelters mobs too
        if (!inMurk) {
            if (mob.getPersistentData().contains(SUBMERGED_TICKS)) {
                mob.getPersistentData().remove(SUBMERGED_TICKS);
            }
            return;
        }

        int ticks = mob.getPersistentData().getInt(SUBMERGED_TICKS) + 1;
        mob.getPersistentData().putInt(SUBMERGED_TICKS, ticks);

        int delayTicks = AirConfig.MOB_SUFFOCATE_DELAY.getAsInt() * 20;
        double damage = AirConfig.MOB_SUFFOCATE_DAMAGE.get();
        // Once past the delay, apply the per-second damage on each whole-second boundary.
        if (ticks > delayTicks && (ticks - delayTicks) % 20 == 0 && damage > 0.0) {
            mob.hurt(ModDamageTypes.fogSuffocation(level), (float) damage);
        }
    }

    private static boolean hasEscapeGoal(net.minecraft.world.entity.Mob mob) {
        for (net.minecraft.world.entity.ai.goal.WrappedGoal g : mob.goalSelector.getAvailableGoals()) {
            if (g.getGoal() instanceof FogEscapeGoal) {
                return true;
            }
        }
        return false;
    }
}
