package com.fogged.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * A block that works as vanilla's light block does: not drawn, nothing to stand on or bump into, and
 * the air passes through it -- until a player holds one of these blocks, when it can be clicked and its
 * marker shows where it is. Other blocks replace it as they would air. The fog clearer and the depth
 * marker under it ({@link FogClearingBlock}, {@link FogDepthBlock}).
 */
public class MarkerBlock extends Block {

    public MarkerBlock(Properties props) {
        super(props);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return holdingMarker(context) ? Shapes.block() : Shapes.empty();
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return Shapes.empty();
    }

    @Override
    protected boolean propagatesSkylightDown(BlockState state, BlockGetter level, BlockPos pos) {
        return true;
    }

    @Override
    protected float getShadeBrightness(BlockState state, BlockGetter level, BlockPos pos) {
        return 1.0F;
    }

    // A marker can't be put in its place: clicking it with one changes it, or goes beside it.
    @Override
    protected boolean canBeReplaced(BlockState state, BlockPlaceContext context) {
        return !(context.getItemInHand().getItem() instanceof MarkerBlockItem);
    }

    @Override
    public void animateTick(BlockState state, Level level, BlockPos pos, RandomSource random) {
        if (MarkerClient.holdingMarker()) {
            level.addParticle(new BlockParticleOption(ParticleTypes.BLOCK_MARKER, state),
                    pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, 0.0, 0.0, 0.0);
        }
    }

    private static boolean holdingMarker(CollisionContext context) {
        return context instanceof EntityCollisionContext e && e.getEntity() != null
                && (e.isHoldingItem(com.fogged.registry.ModBlocks.FOG_CLEARING.get().asItem())
                        || e.isHoldingItem(com.fogged.registry.ModBlocks.FOG_DEPTH.get().asItem()));
    }
}
