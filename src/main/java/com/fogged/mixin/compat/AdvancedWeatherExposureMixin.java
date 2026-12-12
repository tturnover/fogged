package com.fogged.mixin.compat;

import com.fogged.murk.MurkField;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.Heightmap;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Advanced Weather's checks that ask the sky directly (hail, sandstorm effects, lightning targets) treat the
 * murk's top as the sky's floor, as canSeeSky and the heightmap see through it. Not required, like the rest
 * of its mixin file.
 */
@Mixin(targets = {
        "net.antopfr.advancedweather.server.event.HailDamageEvent",
        "net.antopfr.advancedweather.server.event.SandstormEffect",
        "net.antopfr.advancedweather.server.event.LightningServerEvent" }, remap = false)
public abstract class AdvancedWeatherExposureMixin {

    @WrapOperation(method = { "tickHailBlockDamage", "onPlayerTick", "tickLightning", "kiteInTheSky" },
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;canSeeSky(Lnet/minecraft/core/BlockPos;)Z"),
            require = 0)
    private static boolean fogged$skyNotThroughMurk(ServerLevel level, BlockPos pos, Operation<Boolean> original) {
        com.fogged.debug.HookFlags.fire(com.fogged.debug.HookFlags.Hook.ADVANCED_WEATHER_SKY);
        return original.call(level, pos) && !MurkField.under(level, pos);
    }

    // Hail finds who it hits by standing them against the top of the heightmap; under a flooded sea
    // that is the sea floor. The murk's top over the column stands in for it where it is higher.
    @WrapOperation(method = "lambda$onHailDamageTick$0",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;getHeightmapPos"
                            + "(Lnet/minecraft/world/level/levelgen/Heightmap$Types;"
                            + "Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/BlockPos;"),
            require = 0)
    private static BlockPos fogged$hailLandsOnMurk(ServerLevel level, Heightmap.Types type, BlockPos pos,
                                                   Operation<BlockPos> original) {
        com.fogged.debug.HookFlags.fire(com.fogged.debug.HookFlags.Hook.ADVANCED_WEATHER_HAIL);
        BlockPos found = original.call(level, type, pos);
        if (!MurkField.under(level, found.getX() + 0.5, found.getY(), found.getZ() + 0.5)) {
            return found; // the ground stands out of the murk, or there is no murk here
        }
        int top = Mth.ceil(MurkField.surface(level, found.getX() + 0.5, found.getZ() + 0.5));
        return new BlockPos(found.getX(), top, found.getZ());
    }
}
