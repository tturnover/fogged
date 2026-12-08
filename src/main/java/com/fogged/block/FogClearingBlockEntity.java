package com.fogged.block;

import com.fogged.air.BreatheSpheres;
import com.fogged.registry.ModBlockEntities;
import com.fogged.registry.ModBlocks;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Publishes a fog clearer's well ({@link FogClearingBlock}) to {@link BreatheSpheres}, on both sides:
 * the server's for breathing and the murk's work on the world, the client's for drawing it. Every so
 * often it looks down its block column for the depth marker that sets the well's floor.
 */
public class FogClearingBlockEntity extends BlockEntity {

    /** Ticks between looks down the column for the depth marker. */
    private static final int LOOK_EVERY = 20;

    private double floor = Double.NEGATIVE_INFINITY;
    private int untilLook;

    public FogClearingBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlockEntities.FOG_CLEARING.get(), pos, state);
    }

    void tick() {
        if (level == null) {
            return;
        }
        if (--untilLook <= 0) {
            untilLook = LOOK_EVERY;
            floor = findFloor();
        }
        BreatheSpheres.setWell(level, worldPosition, FogClearingBlock.radius(getBlockState()), floor);
    }

    // The bottom of the first depth marker under the clearer in its column, or none: the marker stands
    // in the well, on its floor.
    private double findFloor() {
        BlockPos.MutableBlockPos at = worldPosition.mutable();
        for (int y = worldPosition.getY() - 1; y >= level.getMinBuildHeight(); y--) {
            at.setY(y);
            if (level.getBlockState(at).is(ModBlocks.FOG_DEPTH.get())) {
                return y;
            }
        }
        return Double.NEGATIVE_INFINITY;
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level != null) {
            BreatheSpheres.remove(level, worldPosition);
        }
    }

    @Override
    public void onChunkUnloaded() {
        super.onChunkUnloaded();
        if (level != null) {
            BreatheSpheres.remove(level, worldPosition);
        }
    }
}
