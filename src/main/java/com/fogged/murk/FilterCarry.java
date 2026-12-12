package com.fogged.murk;

import com.fogged.AirConfig;
import com.fogged.registry.ModDataComponents;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;

/** A filter crafted from polluted filters keeps the worst murk that went in: crafting is no wash. */
public final class FilterCarry {
    private FilterCarry() {
    }

    /** Puts on {@code result}, if it is a filter, the highest pollution among the stacks of {@code input}. */
    public static void carry(CraftingInput input, ItemStack result) {
        if (input == null || result == null || result.isEmpty() || AirConfig.filterCapacity(result) <= 0) {
            return;
        }
        int worst = 0;
        int slots = input.size();
        assert slots >= 0 : "a grid of " + slots + " slots";
        for (int i = 0; i < slots; i++) {
            worst = Math.max(worst, input.getItem(i).getOrDefault(ModDataComponents.POLLUTION.get(), 0));
        }
        if (worst > 0) {
            result.set(ModDataComponents.POLLUTION.get(), Math.min(worst, ModDataComponents.MAX_POLLUTION));
        }
    }
}
