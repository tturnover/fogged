package com.fogged.mixin.compat;

import com.fogged.render.MurkComposite;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs the screen-space murk fog once Iris has finished the world frame and stopped overriding fogged's
 * shaders (see MurkComposite). In an optional mixin file.
 */
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
public abstract class IrisPipelineMixin {

    @Inject(method = "finalizeLevelRendering", at = @At("TAIL"), remap = false)
    private void fogged$murkOverFrame(CallbackInfo ci) {
        MurkComposite.renderUnderPack();
    }
}
