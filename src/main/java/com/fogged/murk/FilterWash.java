package com.fogged.murk;

import com.fogged.AirConfig;
import com.fogged.registry.ModDataComponents;

import net.minecraft.world.item.ItemStack;

/** A washed filter: the same item, colour and all, with its murk gone. Whatever the config lists as a filter. */
public final class FilterWash {
    private FilterWash() {
    }

    /** Whether {@code stack} is a filter holding murk, which washing cleans. */
    public static boolean polluted(ItemStack stack) {
        return stack != null && stack.has(ModDataComponents.POLLUTION.get()) && AirConfig.filterCapacity(stack) >= 0;
    }

    /** {@code stack} washed clean, a copy. */
    public static ItemStack washed(ItemStack stack) {
        assert stack != null : "washing nothing";
        ItemStack clean = stack.copy();
        clean.remove(ModDataComponents.POLLUTION.get());
        return clean;
    }
}
