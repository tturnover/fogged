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
        double each = murk / result.getCount();
        int step = (int) Math.ceil(each / capacity * ModDataComponents.MAX_POLLUTION - 1.0E-6);
        if (step > 0) {
            result.set(ModDataComponents.POLLUTION.get(), Math.min(step, ModDataComponents.MAX_POLLUTION));
        }
    }

    // Blocks of murk in the grid: one of each stack is used, each holding its steps of its own capacity.
    private static double murkIn(CraftingInput input) {
        int slots = input.size();
        assert slots >= 0 : "a grid of " + slots + " slots";
        double murk = 0.0;
        for (int i = 0; i < slots; i++) {
            ItemStack stack = input.getItem(i);
            int step = stack.getOrDefault(ModDataComponents.POLLUTION.get(), 0);
            if (step > 0) {
                int capacity = AirConfig.filterCapacity(stack);
                murk += (double) step / ModDataComponents.MAX_POLLUTION
                        * (capacity > 0 ? capacity : FilterPollution.NOMINAL_CAPACITY);
            }
        }
        return murk;
    }
}
