package com.fogged.mixin;

import com.fogged.murk.FogSnuff;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.SignalGetter;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Cuts redstone input to devices the murk drowned (FogSnuff), so they don't relight off the wire; the wire
// keeps its power. SignalGetter holds the queries as interface defaults, so this mixes into the interface.
@Mixin(SignalGetter.class)
public interface SignalGetterMixin {

    @Inject(method = "hasNeighborSignal", at = @At("HEAD"), cancellable = true)
    private void fogged$cutNeighborSignal(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        if (FogSnuff.isolated((SignalGetter) this, pos)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "getBestNeighborSignal", at = @At("HEAD"), cancellable = true)
    private void fogged$cutBestNeighborSignal(BlockPos pos, CallbackInfoReturnable<Integer> cir) {
        if (FogSnuff.isolated((SignalGetter) this, pos)) {
            cir.setReturnValue(0);
        }
    }
}
