package com.fogged;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Whether a block stops movement: the one place fogged asks. Mojang deprecated blocksMotion and isSolid with
 * no replacement, so the suppression sits here once.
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
