package com.fogged.mixin.compat;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.RenderConfig;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Removes any Particle Rain weather particle the moment it crosses onto the murk side, as they are real
 * falling particles that vanilla's weather skip doesn't reach. All its weather particles extend this class.
 */
@Mixin(targets = "pigcart.particlerain.particle.WeatherParticle", remap = false)
public abstract class ParticleRainWeatherMixin extends Particle {

    protected ParticleRainWeatherMixin(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true, require = 0)
    private void fogged$stopAtPlane(CallbackInfo ci) {
        com.fogged.debug.HookFlags.fire(com.fogged.debug.HookFlags.Hook.PARTICLE_RAIN_WEATHER);
        // Only while the plane is actually drawn: with nothing there to land on, weather cutting out
        // in mid-air would read as a bug rather than as rain hitting a surface.
        if (!RenderConfig.RENDER_PLANE.getAsBoolean()) {
            return;
        }
        // Under the surface it meets there: down a well, or through the cut over a room's air or a ship room,
        // that is lower than the open surface (MurkSurfaces.rainSurface).
        if (MurkField.foggedView(this.level, this.x, this.y, this.z) && this.y < com.fogged.render.MurkSurfaces.rainSurface(this.level,
                net.minecraft.util.Mth.floor(this.x), net.minecraft.util.Mth.floor(this.z))) {
            remove();
            ci.cancel();
        }
    }
}
