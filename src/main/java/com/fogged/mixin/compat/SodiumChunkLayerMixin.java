package com.fogged.mixin.compat;

import com.fogged.render.FogModifier;
import com.fogged.debug.HookFlags;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Re-asserts the murk fog at Sodium's terrain draw, which its @Overwrite of renderSectionLayer calls, so the
 * vanilla-side hook's survival doesn't matter (SodiumCompatibility). Sodium's chunk shaders read the fog off
 * RenderSystem.
 */
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
public abstract class SodiumChunkLayerMixin {

    @Inject(method = "drawChunkLayer", at = @At("HEAD"), remap = false, require = 0)
    private void fogged$enforceMurkFog(CallbackInfo ci) {
        HookFlags.fire(HookFlags.Hook.SODIUM_FOG);
        FogModifier.enforceMurkFog();
        FogModifier.sampleTerrainFog("sodium");
    }
}
