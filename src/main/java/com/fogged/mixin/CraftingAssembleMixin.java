package com.fogged.mixin;

import com.fogged.murk.FilterCarry;

import net.minecraft.core.HolderLookup;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Carries a polluted filter's murk into the filter crafted from it (FilterCarry), whichever mod's recipe,
// table or crafter makes it. No event can change a craft's result for every way of crafting.
@Mixin({ ShapedRecipe.class, ShapelessRecipe.class })
public abstract class CraftingAssembleMixin {

    @Inject(method = "assemble(Lnet/minecraft/world/item/crafting/CraftingInput;Lnet/minecraft/core/HolderLookup$Provider;)Lnet/minecraft/world/item/ItemStack;",
            at = @At("RETURN"))
    private void fogged$carryMurk(CraftingInput input, HolderLookup.Provider registries, CallbackInfoReturnable<ItemStack> cir) {
        FilterCarry.carry(input, cir.getReturnValue());
    }
}
