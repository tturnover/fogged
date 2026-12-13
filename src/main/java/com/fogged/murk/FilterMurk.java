package com.fogged.murk;

import com.fogged.AirConfig;
import com.fogged.registry.ModDataComponents;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * How much murk a loose filter holds ({@link ModDataComponents#POLLUTION}), in blocks, the one reading every
 * form of it uses: in a hand, set down, fitted in an intake or a suit. Kept exact, so moving a filter
 * between them never changes it.
 */
public final class FilterMurk {

    // A filter that never clogs is reckoned at this size, so its murk still reads as a share of something.
    static final int NOMINAL_CAPACITY = 1000;

    private FilterMurk() {
    }

    /** Blocks of murk {@code item} holds when full: its configured capacity, or the nominal one. */
    public static int capacity(Item item) {
        int capacity = AirConfig.filterCapacity(item);
        return capacity > 0 ? capacity : NOMINAL_CAPACITY;
    }

    /** Blocks of murk {@code stack} holds; 0 when clean. */
    public static int held(ItemStack stack) {
        return stack == null ? 0 : Math.max(0, stack.getOrDefault(ModDataComponents.POLLUTION.get(), 0));
    }

    /** How full {@code stack} is, 0 clean to 1 clogged. */
    public static float worn(ItemStack stack) {
        int held = held(stack);
        return held <= 0 ? 0.0F : Math.min(1.0F, (float) held / capacity(stack.getItem()));
    }

    /** Sets on {@code stack} how much murk it holds, kept within its capacity; none at all cleans it. */
    public static void setHeld(ItemStack stack, int murk) {
        assert stack != null : "no filter to set";
        if (stack.isEmpty()) {
            return;
        }
        int clamped = Math.min(murk, capacity(stack.getItem()));
        if (clamped > 0) {
            stack.set(ModDataComponents.POLLUTION.get(), clamped);
        } else {
            stack.remove(ModDataComponents.POLLUTION.get());
        }
    }
}
