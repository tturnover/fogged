package com.fogged.mixin.compat;

import com.fogged.murk.FogSnuff;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Holds a Cold Sweat hearth's tick while the murk holds it, so it neither warms nor burns and keeps its fuel
 * to relight when the surface lifts. Zeroing its fuel number instead ate any coal put in; the boiler's own
 * tick is ColdSweatBoilerMixin's.
 */
@Mixin(targets = "com.momosoftworks.coldsweat.common.blockentity.HearthBlockEntity", remap = false)
public abstract class ColdSweatHearthMixin {

    @Inject(method = "tick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void fogged$smother(CallbackInfo ci) {
        BlockEntity be = (BlockEntity) (Object) this;
        if (be.getLevel() != null && FogSnuff.snuffedAt(be.getLevel(), be.getBlockPos())) {
            ci.cancel();
        }
    }
}
