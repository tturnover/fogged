package com.fogged.block;

/**
 * Sets how deep the well a fog clearer above it holds open goes ({@link FogClearingBlock}): set in the
 * same block column under the clearer, the well's floor is this block's bottom: the
 * marker stands in the well, on its floor. With none under it the
 * well runs to the bottom of the world.
 */
public class FogDepthBlock extends MarkerBlock {

    public FogDepthBlock(Properties props) {
        super(props);
    }
}
