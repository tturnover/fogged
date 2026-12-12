package com.fogged;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Whether a block stops things moving through it: the one place fogged asks.
 *
 * <p>Mojang marks {@link BlockState#blocksMotion()} and {@link BlockState#isSolid()} deprecated, with no
 * replacement; they are still what the game itself uses for this (a block's collision, without a level or a
 * position). Every caller goes through here so the suppression sits in one spot.
 */
public final class Solidity {
    private Solidity() {
    }

    /** True when the block stops entities and the murk's flow: not air, plants, fluids or other open blocks. */
    @SuppressWarnings("deprecation") // no replacement: see the class note
    public static boolean blocksMotion(BlockState state) {
        assert state != null : "a block state is needed";
        return state != null && state.blocksMotion();
    }

    /** True for a block the game counts as solid (its legacy solidity flag, set from its shape at load). */
    @SuppressWarnings("deprecation") // no replacement: see the class note
    public static boolean isSolid(BlockState state) {
        assert state != null : "a block state is needed";
        return state != null && state.isSolid();
    }
}
