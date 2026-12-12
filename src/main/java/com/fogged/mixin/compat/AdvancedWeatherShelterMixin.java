package com.fogged.mixin.compat;

import com.fogged.murk.MurkField;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Advanced Weather counts the murk as cover: no weather reaches under its surface.
 *
 * <p>{@code PlayerChecks.isShielded} is the one test Advanced Weather asks whether a spot is out of
 * the weather. Its screen overlays (sandstorm, blizzard, ash, brimstone, void storm), its particle
 * spawners, rain ripples, dust walls, lightning strikes near a player, the weather detector block and
 * its Cold Sweat link all go by it. It only knows roofs: on a sea the murk has flooded, the sky is
 * open over the sea floor, so a player deep in the murk got the full storm. Under the murk's top --
 * the open surface, a clearing's floor, wherever a ship floats -- the answer is now "shielded".
 *
 * <p>Lives in {@code fogged.advancedweather.mixins.json}, which is not required: without Advanced
 * Weather the target class never loads and this never applies. Runs on both sides, as the target does.
 */
@Mixin(targets = "net.antopfr.advancedweather.util.PlayerChecks", remap = false)
public abstract class AdvancedWeatherShelterMixin {

    @Inject(method = "isShielded", at = @At("HEAD"), cancellable = true, require = 0)
    private static void fogged$murkShields(Level level, BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        com.fogged.debug.HookFlags.advancedWeatherShelterFired = true;
        if (level != null && MurkField.under(level, pos)) {
            cir.setReturnValue(true);
        }
    }
}
