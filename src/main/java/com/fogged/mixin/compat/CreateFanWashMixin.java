package com.fogged.mixin.compat;

import com.fogged.murk.FilterWash;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Create: a fan blowing through water washes any polluted filter clean and gives back the same item. Its
 * recipes can only give a fixed item, so no recipe can say "the same filter, clean", and there is no event.
 */
@Mixin(targets = "com.simibubi.create.content.kinetics.fan.processing.AllFanProcessingTypes$SplashingType", remap = false)
public abstract class CreateFanWashMixin {

    @Inject(method = "canProcess", at = @At("HEAD"), cancellable = true, remap = false)
    private void fogged$washesFilters(ItemStack stack, Level level, CallbackInfoReturnable<Boolean> cir) {
        if (FilterWash.polluted(stack)) {
            cir.setReturnValue(true);
        }
    }

    // Before Create's own recipes, so a dyed filter keeps its colour. The list is Create's to change.
    @Inject(method = "process", at = @At("HEAD"), cancellable = true, remap = false)
    private void fogged$washFilter(ItemStack stack, Level level, CallbackInfoReturnable<List<ItemStack>> cir) {
        if (FilterWash.polluted(stack)) {
            List<ItemStack> out = new ArrayList<>(1);
            out.add(FilterWash.washed(stack));
            cir.setReturnValue(out);
        }
    }
}
