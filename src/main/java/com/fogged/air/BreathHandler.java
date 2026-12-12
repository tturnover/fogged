package com.fogged.air;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.AirConfig;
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

// Players whose eyes are under the surface breathe as if underwater, through LivingBreatheEvent so air gear
// (Create's backtank) still refills the bar. HIGH priority, so gear at default priority runs after and can
// override.
@EventBusSubscriber(modid = Fogged.MODID)
public class BreathHandler {

    @SubscribeEvent(priority = EventPriority.HIGH)
    static void onBreathe(LivingBreatheEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }

        if (player.isCreative() || player.isSpectator() || !Config.synced(AirConfig.PLAYER_SUFFOCATION)) {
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

        // Under the surface: NeoForge drains the bar and drowns; Respiration may skip the loss, else drain at
        // the configured rate.
        event.setCanBreathe(false);
        event.setConsumeAirAmount(skipLossFromRespiration(player) ? 0 : airLoss(player));
    }

    /**
     * True when player breathes the murk itself: dry, under the surface, unsheltered, suffocation on, and not
     * spared by creative or water breathing. The fog walker's filter is left out, as it works exactly then.
     */
    // canBreatheUnderwater and isEyeInFluid(WATER) are NeoForge-deprecated for its fluid types; the vanilla
    // meaning (the entity type's own flag, the water tag) is the one wanted here, as the note above says.
    @SuppressWarnings("deprecation")
    public static boolean breathingMurk(Player player) {
        return Config.synced(AirConfig.PLAYER_SUFFOCATION)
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
        return Config.synced(AirConfig.PLAYER_SUFFOCATION)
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
        double loss = Config.synced(AirConfig.AIR_LOSS_PER_TICK)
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
        if (!event.getSource().is(DamageTypes.DROWN) || !Config.synced(AirConfig.PLAYER_SUFFOCATION)) {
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
