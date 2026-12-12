package com.fogged.mixin.compat;

import com.fogged.murk.MurkField;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Advanced Weather's isShielded, which its overlays, particles, lightning and detector all ask, answers
 * shielded under the murk's top, as it only knew roofs and a flooded sea got the full storm. In an optional
 * mixin file; runs on both sides.
 */
@Mixin(targets = "net.antopfr.advancedweather.util.PlayerChecks", remap = false)
public abstract class AdvancedWeatherShelterMixin {

    @Inject(method = "isShielded", at = @At("HEAD"), cancellable = true, require = 0)
    private static void fogged$murkShields(Level level, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        com.fogged.debug.HookFlags.fire(com.fogged.debug.HookFlags.Hook.ADVANCED_WEATHER_SHELTER);
        if (level != null && MurkField.under(level, pos)) {
            cir.setReturnValue(true);
        }
    }
}
