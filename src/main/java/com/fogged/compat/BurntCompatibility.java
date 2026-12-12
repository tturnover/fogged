package com.fogged.compat;

import com.fogged.Fogged;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;

/**
 * Burnt's flames and smouldering blocks go out under the murk through Burnt's own extinguish, so a log chars
 * as Burnt would have it. Burnt's classes are named only in BurntProcedures; without it the loose flames are
 * just removed.
 */
public final class BurntCompatibility {
    private BurntCompatibility() {}

    private static final boolean BURNT = ModList.get().isLoaded("burnt");
    private static final boolean ADDITIONS = ModList.get().isLoaded("burnt_additions");

    // Burnt's own tags: the flames themselves, and the solid blocks that are burning.
    private static final TagKey<Block> FIRE = tag("burnt", "fire");
    private static final TagKey<Block> ON_FIRE = tag("burnt", "on_fire");
    // Burnt Additions' soul flames; what it has soul-burning carries no tag and is known by name.
    private static final TagKey<Block> SOUL_FIRE = tag("burnt_additions", "soul_fire");

    // Set when a procedure throws: from then on only the loose flames go out (logged once).
    private static volatile boolean extinguishFailed;
    private static volatile boolean soulExtinguishFailed;

    private static TagKey<Block> tag(String namespace, String path) {
        return TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(namespace, path));
    }

    /** Whether this block is Burnt's fire, or something Burnt has burning. */
    public static boolean isBurning(BlockState state) {
        return (BURNT && (state.is(FIRE) || state.is(ON_FIRE))) || isSoulBurning(state);
    }

    private static boolean isSoulBurning(BlockState state) {
        if (!ADDITIONS) {
            return false;
        }
        if (state.is(SOUL_FIRE)) {
            return true;
        }
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id.getNamespace().equals("burnt_additions") && id.getPath().startsWith("smoldering_soul_");
    }

    /** Put it out as Burnt would. */
    public static void extinguish(Level level, BlockPos pos, BlockState state) {
        boolean done = isSoulBurning(state) ? soulExtinguish(level, pos) : extinguish(level, pos);
        if (!done && (state.is(FIRE) || state.is(SOUL_FIRE))) {
            level.removeBlock(pos, false);
        }
    }

    // Burnt's own extinguish; false without Burnt, or once it has failed.
    private static boolean extinguish(Level level, BlockPos pos) {
        assert level != null && pos != null : "extinguish without a place";
        if (!BURNT || extinguishFailed) {
            return false;
        }
        try {
            BurntProcedures.extinguish(level, pos);
            return true;
        } catch (RuntimeException | LinkageError e) { // another Burnt version, or a bug in it
            extinguishFailed = true;
            Fogged.LOGGER.warn("Fogged: Burnt's extinguish failed at {}; removing flames only from here on", pos, e);
            return false;
        }
    }

    // Burnt Additions' soul-fire extinguish; false without it, or once it has failed.
    private static boolean soulExtinguish(Level level, BlockPos pos) {
        assert level != null && pos != null : "extinguish without a place";
        if (!ADDITIONS || soulExtinguishFailed) {
            return false;
        }
        try {
            BurntProcedures.soulExtinguish(level, pos);
            return true;
        } catch (RuntimeException | LinkageError e) { // another Burnt Additions version, or a bug in it
            soulExtinguishFailed = true;
            Fogged.LOGGER.warn("Fogged: Burnt Additions' soul extinguish failed at {}; removing flames only from "
                    + "here on", pos, e);
            return false;
        }
    }
}
