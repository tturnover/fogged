package com.fogged.mixin.compat;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.CompatConfig;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import net.minecraft.world.entity.player.Player;

/**
 * Thirst Was Taken: a player breathing the murk loses water at murkThirstScale of the usual rate.
 * addExhaustion is the one door all thirst goes through, and there is no event.
 */
@Mixin(targets = "dev.ghen.thirst.content.thirst.PlayerThirst", remap = false)
public abstract class ThirstExhaustionMixin {

    @ModifyVariable(method = "addExhaustion", at = @At("HEAD"), argsOnly = true, remap = false)
    private float fogged$murkThirst(float amount, Player player) {
        if (!MurkField.breathing(player)) {
            return amount; // a filter's air is as dry as the air above the surface
        }
        return amount * (float) (double) CompatConfig.MURK_THIRST_SCALE.get();
    }
}
