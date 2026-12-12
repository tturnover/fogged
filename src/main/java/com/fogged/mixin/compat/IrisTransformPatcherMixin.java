package com.fogged.mixin.compat;

import java.util.EnumMap;
import java.util.Map;

import com.fogged.Fogged;
import com.fogged.compat.IrisShaderPatcher;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import net.irisshaders.iris.pipeline.transform.PatchShaderType;

/**
 * Hands IrisShaderPatcher the fragment source of the programs fogged draws through, on patchVanilla itself so
 * only the method is named and @Local finds the program name; a failed test-compile passes the original on. A
 * fresh map is returned, as the transform's LRU cache may hand back its own entry.
 */
@Mixin(targets = "net.irisshaders.iris.pipeline.transform.TransformPatcher", remap = false)
public abstract class IrisTransformPatcherMixin {

    @ModifyReturnValue(method = "patchVanilla", at = @At("RETURN"), remap = false)
    private static Map<PatchShaderType, String> fogged$patchFragment(Map<PatchShaderType, String> transformed,
            @Local(argsOnly = true, ordinal = 0) String name) {
        if (!IrisShaderPatcher.patches(name) || transformed == null) {
            return transformed;
        }
        try {
            String patched = IrisShaderPatcher.patchFragment(transformed.get(PatchShaderType.FRAGMENT));
            if (patched == null) {
                return transformed;
            }
            Map<PatchShaderType, String> copy = new EnumMap<>(PatchShaderType.class);
            copy.putAll(transformed);
            copy.put(PatchShaderType.FRAGMENT, patched);
            Fogged.LOGGER.info("Fogged: spliced the murk into the shader pack's '{}' program", name);
            return copy;
        } catch (Throwable t) {
            Fogged.LOGGER.warn("Fogged: could not patch the shader pack's '{}' program ({}); the plane "
                    + "will draw through it flat and the vapour not at all", name, t.toString());
            return transformed;
        }
    }
}
