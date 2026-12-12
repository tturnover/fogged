package com.fogged.block;

import com.fogged.registry.ModBlockEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Holds a well of air open in the murk, as vanilla's light block lights the space it is put in: an
 * upright cylinder about its block column, from the depth marker under it ({@link FogDepthBlock}) --
 * or the bottom of the world -- up through the surface. The murk is pushed out of it, so the surface
 * steps down into it and stands round its sides, and it can be breathed in.
 *
 * <p>Clicked while holding one, its radius goes round {@link #RADII}, as a light block's level does.
 */
public final class FogClearingBlock extends MarkerBlock implements EntityBlock {

    /** The radii, in blocks, the {@link #RADIUS} property picks between. */
    public static final int[] RADII = { 4, 16, 32, 64, 128 };
    public static final IntegerProperty RADIUS = IntegerProperty.create("radius", 0, RADII.length - 1);

    public FogClearingBlock(Properties props) {
        super(props);
        registerDefaultState(stateDefinition.any().setValue(RADIUS, 0));
    }

    public static int radius(BlockState state) {
        return RADII[state.getValue(RADIUS)];
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(RADIUS);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!player.getAbilities().instabuild) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide) {
            BlockState next = state.cycle(RADIUS);
            level.setBlock(pos, next, Block.UPDATE_CLIENTS);
            player.displayClientMessage(net.minecraft.network.chat.Component.translatable(
                    "block.fogged.fog_clearing.radius", radius(next)), true);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    public ItemStack getCloneItemStack(BlockState state, net.minecraft.world.phys.HitResult target, LevelReader level,
            BlockPos pos, net.minecraft.world.entity.player.Player player) {
        ItemStack stack = super.getCloneItemStack(state, target, level, pos, player);
        stack.set(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY.with(RADIUS, state.getValue(RADIUS)));
        return stack;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new FogClearingBlockEntity(pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        return type == ModBlockEntities.FOG_CLEARING.get()
                ? (l, p, s, be) -> ((FogClearingBlockEntity) be).tick()
                : null;
    }
}
