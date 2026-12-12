package com.fogged.block;

import com.fogged.registry.ModBlockEntities;
import com.mojang.serialization.MapCodec;


import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;

/**
 * An air compressor set in a room's wall: it draws air at its back from an intake (directly or by duct) and
 * pushes it out of its outlet into the room, then holds it airtight. Placed facing the placer; several into
 * one room add their capacity.
 */
public final class AirCompressorBlock extends BaseEntityBlock implements CompressorBlock {
    public static final MapCodec<AirCompressorBlock> CODEC = simpleCodec(AirCompressorBlock::new);
    /** The outlet: the face that pushes air into the room. */
    public static final DirectionProperty FACING = BlockStateProperties.FACING;

    public AirCompressorBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction facing = placementFacing(context, this);
        return facing == null ? null : defaultBlockState().setValue(FACING, facing);
    }

    /**
     * Which way a compressor faces when placed: against another of its kind it copies that one, so a wall of
     * them all faces the room; otherwise toward the placer. Sneaking skips the copy and turns it round.
     */
    public static Direction placementFacing(BlockPlaceContext context, Block self) {
        assert context != null && self != null : "placement without a context";
        assert context.getLevel() != null : "placement outside a level";
        Player player = context.getPlayer();
        boolean sneaking = player != null && player.isSecondaryUseActive();
        Direction facing = null;
        if (!sneaking) {
            BlockState against = context.getLevel().getBlockState(
                    context.getClickedPos().relative(context.getClickedFace().getOpposite()));
            if (against.getBlock() == self && against.getValue(FACING).getAxis() != context.getClickedFace().getAxis()) {
                facing = against.getValue(FACING);
            }
        }
        if (facing == null) {
            Direction toPlacer = context.getNearestLookingDirection().getOpposite();
            facing = sneaking ? toPlacer.getOpposite() : toPlacer;
        }
        return facing;
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return rotate(state, mirror.getRotation(state.getValue(FACING)));
    }

    /** A comparator reads the unit's intake filters' average pollution (AirCompressorCore#comparatorSignal). */
    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return comparatorSignal(level, pos);
    }

    /** The comparator reading of the compressor at {@code pos}, either kind. */
    public static int comparatorSignal(Level level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof CompressorHost host ? host.core().comparatorSignal() : 0;
    }

    /** The block model shows the still fan; the block entity renderer spins it. */
    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    // --- Block entity ------------------------------------------------------------------------------

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return AirCompressorBlockEntity.create(pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        return createTickerHelper(type, ModBlockEntities.AIR_COMPRESSOR.get(),
                level.isClientSide ? AirCompressorBlockEntity::clientTick : AirCompressorBlockEntity::serverTick);
    }
}
