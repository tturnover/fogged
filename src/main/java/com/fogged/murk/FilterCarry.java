package com.fogged.murk;

import com.fogged.AirConfig;
import com.fogged.registry.ModDataComponents;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;

/**
 * Crafting is no wash: the murk in the filters that go in is shared out evenly over the filters that come
 * out, each holding it against its own capacity. A result that is no filter takes none.
 */
public final class FilterCarry {
    private FilterCarry() {
    }

    /** Puts on {@code result}, if it is a filter, its share of the murk held by the stacks of {@code input}. */
    public static void carry(CraftingInput input, ItemStack result) {
        if (input == null || result == null || result.isEmpty()) {
            return;
        }
        int capacity = AirConfig.filterCapacity(result);
        if (capacity <= 0) {
            return;
        }
        double murk = murkIn(input);
        if (murk <= 0.0) {
            return;
        }
        FilterMurk.setHeld(result, (int) Math.ceil(murk / result.getCount() - 1.0E-6));
    }

    // Blocks of murk in the grid: one of each stack is used.
    private static double murkIn(CraftingInput input) {
        int slots = input.size();
        assert slots >= 0 : "a grid of " + slots + " slots";
        double murk = 0.0;
        for (int i = 0; i < slots; i++) {
            ItemStack stack = input.getItem(i);
            murk += FilterMurk.held(stack);
        }
        return murk;
    }
}
