package com.fogged.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * The one class that names Burnt's and Burnt Additions' own classes. Loaded only through
 * {@link BurntCompatibility}, and only with the mod in question there.
 */
final class BurntProcedures {
    private BurntProcedures() {}

    /**
     * Burnt's extinguish at {@code pos}, the one its rain and fire extinguisher use. Its splash -- the
     * white burst it throws for water -- is off: this is the murk, not water.
     */
    static void extinguish(Level level, BlockPos pos) {
        assert level != null && pos != null : "a level and a position are needed";
        net.pixelbank.burnt.procedures.ExtinguishBlockProcedure.execute(
                level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, false);
    }

    /** Burnt Additions' soul-fire extinguish at {@code pos}. */
    static void soulExtinguish(Level level, BlockPos pos) {
        assert level != null && pos != null : "a level and a position are needed";
        net.pixelbank.burntadditions.procedures.SoulExtinguishProcedure.execute(
                level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
    }
}
