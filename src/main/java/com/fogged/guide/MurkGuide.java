package com.fogged.guide;

import com.fogged.Fogged;
import com.fogged.air.BreathHandler;
import com.fogged.air.Shelter;
import com.fogged.guide.MetTrigger.Mechanic;
import com.fogged.item.FogWalker;
import com.fogged.murk.MurkField;
import com.fogged.registry.ModTriggers;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/**
 * Watches, once a second, what of the murk a player is meeting, and tells their advancements (MetTrigger).
 * It only reads the state the features keep; it changes none of it.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class MurkGuide {
    private static final int PERIOD = 20;           // ticks between looks
    private static final double SCOUR_WITNESS = 8.0; // blocks: who sees the murk change a dropped item

    private MurkGuide() {
    }

    @SubscribeEvent
    @SuppressWarnings("deprecation") // isEyeInFluid(WATER): the water tag, as BreathHandler means it
    static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || (player.tickCount + player.getId()) % PERIOD != 0) {
            return;
        }
        MetTrigger met = ModTriggers.MET.get();
        if (FogWalker.choking(player)) {
            met.fire(player, Mechanic.CLOGGED);
        } else if (BreathHandler.breathingMurk(player)) {
            met.fire(player, Mechanic.BREATHE_MURK);
            if (FogWalker.filtering(player)) {
                met.fire(player, Mechanic.FILTERED);
            }
        } else if (MurkField.eyesUnder(player) && !player.isEyeInFluid(FluidTags.WATER) && Shelter.breathes(player)) {
            met.fire(player, Mechanic.AIR_BELOW);
        }
    }

    /** The murk changed a dropped item at {@code at}: everyone near enough to see it has met the scour. */
    public static void scoured(ServerLevel level, Vec3 at) {
        assert level != null && at != null : "a scour nowhere";
        MetTrigger met = ModTriggers.MET.get();
        double reach = SCOUR_WITNESS * SCOUR_WITNESS;
        for (ServerPlayer player : level.players()) {
            if (player.distanceToSqr(at) <= reach) {
                met.fire(player, Mechanic.SCOURED);
            }
        }
    }
}
