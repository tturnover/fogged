package com.fogged.mixin.compat;


import net.minecraft.client.multiplayer.ClientLevel;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Particle Rain's column height stops at the murk's surface, so its rain, mist and sounds treat the surface
 * as ground instead of spawning down to the sea floor. ParticleRainWeatherMixin removes anything that still
 * drifts under.
 */
@Mixin(targets = "pigcart.particlerain.ParticleSpawner", remap = false)
public class ParticleRainHeightMixin {

    @Inject(method = "getHeight", at = @At("RETURN"), cancellable = true, require = 0)
    private static void fogged$surfaceIsThePlane(ClientLevel level, int x, int z,
            CallbackInfoReturnable<Integer> cir) {
        com.fogged.debug.HookFlags.fire(com.fogged.debug.HookFlags.Hook.PARTICLE_RAIN_HEIGHT);
        int plane = com.fogged.render.MurkSurfaces.rainTop(level, x, z); // down a well, its floor
        // Only raises it. Ground standing out of the murk is still the ground, and reporting the plane
        // there would put rain through the top of anything that breaks the surface.
        if (plane != Integer.MIN_VALUE && cir.getReturnValueI() < plane) {
            cir.setReturnValue(plane);
        }
    }
}
