package com.fogged.air;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.client.FogWalkerHud;
import com.fogged.item.FogWalker;
import com.fogged.registry.ModDamageTypes;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.effect.MobEffectUtil;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingBreatheEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

// Makes players whose eyes are below the configured surface breathe as if underwater
// (air bar drains, then drowning) even when there is no water.
//
// We do this through NeoForge's LivingBreatheEvent rather than by editing the air bar directly: that
// is the same pipeline vanilla and diving-gear mods (e.g. Create's backtank) hook into. By forcing
// canBreathe=false here, the drowning behaviour kicks in AND any gear that supplies air -- which only
// acts when the pipeline reports "can't breathe" -- gets a chance to refill the bar. We run at HIGH
// priority so that gear (listening at the default priority) runs after us and can override the result.
@EventBusSubscriber(modid = Fogged.MODID)
public class BreathHandler {

    @SubscribeEvent(priority = EventPriority.HIGH)
    static void onBreathe(LivingBreatheEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }

        if (player.isCreative() || player.isSpectator() || !Config.synced(Config.PLAYER_SUFFOCATION)) {
            return;
        }
        // A fog walker's clogged filter lets no air through, in the murk, out of it, or under water.
        if (FogWalker.choking(player)) {
            event.setCanBreathe(false);
            event.setConsumeAirAmount(skipLossFromRespiration(player) ? 0 : airLoss(player));
            return;
        }
        // Leave the event untouched whenever the player should be breathing normally or vanilla already
        // handles it, and when a fog walker's filter cleans the murk for them.
        if (!breathingMurk(player) || FogWalker.filtering(player)) {
            return;
        }

        // Below the surface: drown as if underwater. NeoForge handles the air-bar decrement,
        // drowning damage and bubble particles from here. Respiration gives the vanilla chance to skip
        // the loss this tick; otherwise we drain at the configured rate.
        event.setCanBreathe(false);
        event.setConsumeAirAmount(skipLossFromRespiration(player) ? 0 : airLoss(player));
    }

    /**
     * True when {@code player} is breathing the murk itself: dry, under the surface, in no shelter, with
     * suffocation on and nothing (creative, water breathing) sparing them. Leaving out only a fog walker's
     * filter, which works exactly then ({@link FogWalker}). Touching any of the others would wrongly drown a
     * creative/spectator player, cancel a water-breathing potion, or change how real-water drowning behaves.
     */
    // canBreatheUnderwater and isEyeInFluid(WATER) are NeoForge-deprecated for its fluid types; the vanilla
    // meaning (the entity type's own flag, the water tag) is the one wanted here, as the note above says.
    @SuppressWarnings("deprecation")
    public static boolean breathingMurk(Player player) {
        return Config.synced(Config.PLAYER_SUFFOCATION)
                && !player.isCreative()
                && !player.isSpectator()
                && !player.canBreatheUnderwater()
                && !MobEffectUtil.hasWaterBreathing(player)
                && !player.isEyeInFluid(FluidTags.WATER)
                && MurkField.breathing(player); // under it, in no filter sphere or sealed room
    }

    /**
     * True when {@code player} would be breathing the murk but has their head under water there instead:
     * the one place a fog walker's filter is no help, since it cleans air and there is none. Vanilla
     * drowning runs then; the suit's readout says why ({@link FogWalkerHud}).
     */
    // canBreatheUnderwater and isEyeInFluid(WATER) are NeoForge-deprecated for its fluid types; the vanilla
    // meaning (the entity type's own flag, the water tag) is the one wanted here, as the note above says.
    @SuppressWarnings("deprecation")
    public static boolean underMurkWater(Player player) {
        return Config.synced(Config.PLAYER_SUFFOCATION)
                && !player.isCreative()
                && !player.isSpectator()
                && !player.canBreatheUnderwater()
                && !MobEffectUtil.hasWaterBreathing(player)
                && player.isEyeInFluid(FluidTags.WATER)
                && MurkField.eyesUnder(player);
    }

    // Air is spent in whole units while the depth factor is continuous, so the leftover fraction is
    // rolled as a chance for one extra unit -- otherwise small factors round away to nothing.
    private static int airLoss(Player player) {
        double loss = Config.synced(Config.AIR_LOSS_PER_TICK)
                * MurkField.depthAirFactor(player.level(), player.getEyePosition());
        int whole = (int) loss;
        if (player.getRandom().nextDouble() < loss - whole) {
            whole++;
        }
        return Mth.clamp(whole, 0, MAX_AIR);
    }

    // Vanilla air bar capacity, the cap on one tick's loss.
    private static final int MAX_AIR = 300;

    // The drowning we induce above uses vanilla's drown damage (so gear/air handling stays vanilla),
    // which would read "drowned". Re-stamp it as our fog suffocation -- but only for a player who is dry
    // and under the plane, never for genuine underwater drowning -- so the death message is the fog one
    // (and, if the lurker hit them recently, the "while fleeing the fog lurker" variant).
    @SubscribeEvent
    @SuppressWarnings("deprecation") // isEyeInFluid(WATER): the water tag, as in breathingMurk
    static void onIncomingDamage(LivingIncomingDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (!event.getSource().is(DamageTypes.DROWN) || !Config.synced(Config.PLAYER_SUFFOCATION)) {
            return; // not our doing: with player suffocation off we never induce drowning
        }
        Level level = player.level();
        if (FogWalker.choking(player)) { // the suit's clogged filter, wherever they stand
            event.setCanceled(true);
            player.hurt(ModDamageTypes.cloggedFilter(level), event.getAmount());
            return;
        }
        if (player.isEyeInFluid(FluidTags.WATER) || !MurkField.eyesUnder(player)) {
            return; // real water, or above the surface -> leave vanilla drowning alone
        }
        event.setCanceled(true);
        player.hurt(ModDamageTypes.fogSuffocation(level), event.getAmount());
    }

    private static boolean skipLossFromRespiration(Player player) {
        Holder<Enchantment> respiration = player.level().registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.RESPIRATION);
        int level = EnchantmentHelper.getEnchantmentLevel(respiration, player);
        return level > 0 && player.getRandom().nextInt(level + 1) > 0;
    }
}
