package com.fogged.block;

import com.fogged.murk.MurkField;


import com.fogged.air.AirFill;
import com.fogged.Config;
import com.fogged.murk.PlaneSensor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * An air intake: where an air compressor draws its air from. A block of its own -- set it right
 * behind a compressor, or anywhere along an air duct run from a compressor's back, and the compressor
 * draws through it. A compressor with no intake feeding it does nothing.
 *
 * <p>{@link #FACING} points at what it feeds (a compressor's back, or a duct); the air comes in at
 * its mouth, the open end the other way, from the cell beyond ({@link #mouth}). That air has to be
 * clean for the room: either the mouth is out of the murk, or the intake has a filter in it -- the
 * full block the config lists with a capacity ({@link Config#filterCapacity}, wool by default). A filter
 * goes in with a right-click and comes back out with an empty hand. See {@link #supply}.
 */
public final class AirCompressorIntakeBlock extends Block implements EntityBlock {

    public static final DirectionProperty FACING = AirCompressorBlock.FACING;
    /** Whether a filter is fitted. Kept in the state so the model shows it and the room re-checks. */
    public static final BooleanProperty FILTERED = BooleanProperty.create("filtered");
    /** The top {@link #POLLUTION} step: the filter is spent and clogs the intake. */
    public static final int CLOGGED = 7;
    /**
     * How polluted the fitted filter is, in steps up to {@link #CLOGGED}: the filter plane darkens with it
     * (a tint, see FoggedClient), and the last step stops the air.
     */
    public static final IntegerProperty POLLUTION = IntegerProperty.create("pollution", 0, CLOGGED);

    /** What an intake is drawing in. */
    /**
     * Whether the mouth draws murk: under the surface there and not in a filter sphere's clean air. A
     * pumped room's air is not clean to draw on -- an intake inside its own room would make air out of
     * nothing -- so only a sphere's counts.
     */
    static boolean murkAt(Level level, BlockPos mouth) {
        net.minecraft.world.phys.Vec3 c = com.fogged.murk.PlaneSensor.worldCenter(level, mouth);
        return MurkField.under(level, c) && !com.fogged.air.BreatheSpheres.isBreathable(level, c);
    }

    public enum Supply {
        /** Out of the murk: clean air, no filter needed. */
        CLEAN,
        /** In the murk, through a filter: clean air. */
        FILTERED,
        /** In the murk with no filter: nothing the room can use. */
        MURK,
        /** Something stands against the mouth. */
        BLOCKED,
        /** The mouth is in a chunk not loaded yet. */
        UNKNOWN,
        /** Its filter is spent: nothing gets through it until it is changed. */
        CLOGGED;

        public boolean clean() {
            return this == CLEAN || this == FILTERED;
        }
    }

    public AirCompressorIntakeBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(FILTERED, false)
                .setValue(POLLUTION, 0));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, FILTERED, POLLUTION);
    }

    /**
     * Fed into the block clicked: set on a compressor's back or a duct's end, it feeds that, mouth
     * toward the placer. Sneaking turns it round.
     */
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction feeds = context.getClickedFace().getOpposite();
        Player player = context.getPlayer();
        if (player != null && player.isSecondaryUseActive()) {
            feeds = feeds.getOpposite();
        }
        return defaultBlockState().setValue(FACING, feeds);
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return rotate(state, mirror.getRotation(state.getValue(FACING)));
    }

    // Four stepped boxes following the model, as Create steps its shapes (see AirIntakeShapes). The block
    // it feeds -- a compressor, a duct -- is what seals the way through.
    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return AirIntakeShapes.SHAPES.get(state.getValue(FACING));
    }

    /** The cell the intake draws its air from, beyond its open end. */
    public static BlockPos mouth(BlockPos pos, BlockState state) {
        return pos.relative(state.getValue(FACING).getOpposite());
    }

    /** What the intake at {@code pos} draws in now. Safe on either side. */
    public static Supply supply(Level level, BlockPos pos, BlockState state) {
        BlockPos mouth = mouth(pos, state);
        if (!level.isLoaded(mouth)) {
            return Supply.UNKNOWN;
        }
        if (AirFill.closes(level, mouth, level.getBlockState(mouth), state.getValue(FACING))) {
            return Supply.BLOCKED;
        }
        if (state.getValue(FILTERED) && state.getValue(POLLUTION) >= CLOGGED) {
            return Supply.CLOGGED; // a spent filter stops the air, murk or not
        }
        if (!murkAt(level, mouth)) {
            return Supply.CLEAN;
        }
        return state.getValue(FILTERED) ? Supply.FILTERED : Supply.MURK;
    }

    /**
     * Blocks of air per second the intake at {@code pos} supplies its compressor through {@code ducts}
     * ducts, drawing {@code supply}: one compressor's fill rate ({@link Config#COMPRESSOR_FILL_RATE}), less
     * {@link Config#INTAKE_DUCT_LOSS}
     * a duct, and through a filter less again for depth under the murk, as a nozzle filter's sphere
     * shrinks ({@link com.fogged.murk.MurkField#depthRadiusFactor}). None for air it cannot use.
     */
    public static double flow(Level level, BlockPos pos, BlockState state, Supply supply, int ducts) {
        if (!supply.clean()) {
            return 0.0;
        }
        double flow = Config.COMPRESSOR_FILL_RATE.getAsInt()
                * Math.pow(Math.max(0.0, 1.0 - Config.INTAKE_DUCT_LOSS.get() / 100.0), ducts);
        if (supply == Supply.FILTERED) {
            flow *= MurkField.depthRadiusFactor(level, PlaneSensor.worldCenter(level, mouth(pos, state)));
        }
        return flow;
    }

    /**
     * Pollute the filter of the intake at {@code pos} by {@code blocks} blocks of murk cleaned out of the
     * air. It darkens as it goes, and once full (its capacity, {@link Config#filterCapacity}) it clogs the intake --
     * with a choke and a puff of murk -- until it is changed.
     */
    public static void wear(Level level, BlockPos pos, double blocks) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof AirCompressorIntakeBlock) || !state.getValue(FILTERED)
                || state.getValue(POLLUTION) >= CLOGGED
                || !(level.getBlockEntity(pos) instanceof AirCompressorIntakeBlockEntity be)) {
            return;
        }
        be.wear(blocks);
        int step = be.pollutionStep();
        if (step == state.getValue(POLLUTION)) {
            return;
        }
        level.setBlock(pos, state.setValue(POLLUTION, step), 3);
        if (step >= CLOGGED) {
            filterSound(level, pos, be.filter(), Sound.CLOG);
            if (level instanceof net.minecraft.server.level.ServerLevel server) {
                net.minecraft.world.phys.Vec3 at = net.minecraft.world.phys.Vec3.atCenterOf(mouth(pos, state))
                        .add(net.minecraft.world.phys.Vec3.atCenterOf(pos)).scale(0.5);
                server.sendParticles(net.minecraft.core.particles.ParticleTypes.LARGE_SMOKE,
                        at.x, at.y, at.z, 8, 0.2, 0.2, 0.2, 0.01);
            }
        }
    }

    /**
     * The comparator reading of the intake at {@code pos}: how polluted its filter is, 0 (clean, or none
     * fitted) to 15 (clogged).
     */
    public static int signal(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof AirCompressorIntakeBlock) || !state.getValue(FILTERED)) {
            return 0;
        }
        if (state.getValue(POLLUTION) >= CLOGGED) {
            return 15;
        }
        return level.getBlockEntity(pos) instanceof AirCompressorIntakeBlockEntity be
                ? Math.min(14, (int) Math.ceil(be.worn() * 15)) : 0;
    }

    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return signal(level, pos);
    }

    // --- The filter ---------------------------------------------------------------------------------

    private enum Sound { FIT, REMOVE, CLOG }

    // The filter block's own sounds: set in as it is placed, taken out as it is broken, and clogging with a
    // dull, low knock -- its hit sound, deep. Wool sounds like wool; any other filter like itself.
    private static void filterSound(Level level, BlockPos pos, ItemStack filter, Sound sound) {
        net.minecraft.world.level.block.SoundType type = filter.getItem() instanceof net.minecraft.world.item.BlockItem block
                ? block.getBlock().defaultBlockState().getSoundType(level, pos, null)
                : net.minecraft.world.level.block.SoundType.WOOL;
        net.minecraft.sounds.SoundEvent event = switch (sound) {
            case FIT -> type.getPlaceSound();
            case REMOVE -> type.getBreakSound();
            case CLOG -> type.getHitSound();
        };
        float volume = (type.getVolume() + 1.0F) / 2.0F;
        float pitch = type.getPitch() * (sound == Sound.CLOG ? 0.5F : 0.8F);
        level.playSound(null, pos, event, net.minecraft.sounds.SoundSource.BLOCKS, volume, pitch);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, BlockHitResult hit) {
        if (Config.filterCapacity(stack) < 0 || state.getValue(FILTERED)) {
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        }
        if (!level.isClientSide && fit(level, pos, stack)) {
            stack.consume(1, player);
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }

    /**
     * Fit one of {@code stack} as the filter of the intake at {@code pos}, server side: by a player's
     * (or a Deployer's) hand, or put in through its inventory by a Mechanical Arm, hopper or funnel.
     * False, nothing done, when it is no filter (Config#filterCapacity) or a filter is in already. Takes nothing from
     * {@code stack}; the caller does.
     */
    public static boolean fit(Level level, BlockPos pos, ItemStack stack) {
        BlockState state = level.getBlockState(pos);
        if (Config.filterCapacity(stack) < 0 || !(state.getBlock() instanceof AirCompressorIntakeBlock)
                || state.getValue(FILTERED) || !(level.getBlockEntity(pos) instanceof AirCompressorIntakeBlockEntity be)) {
            return false;
        }
        be.setFilter(stack.copyWithCount(1));
        level.setBlock(pos, state.setValue(FILTERED, true).setValue(POLLUTION, be.pollutionStep()), 3);
        filterSound(level, pos, stack, Sound.FIT);
        return true;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (!state.getValue(FILTERED)) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof AirCompressorIntakeBlockEntity be) {
            ItemStack filter = be.takeFilter();
            level.setBlock(pos, state.setValue(FILTERED, false).setValue(POLLUTION, 0), 3);
            filterSound(level, pos, filter, Sound.REMOVE);
            if (!filter.isEmpty()) {
                player.getInventory().placeItemBackInInventory(filter);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    // Gone (not just its filter changed): the filter drops with it.
    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!newState.is(this) && level.getBlockEntity(pos) instanceof AirCompressorIntakeBlockEntity be) {
            ItemStack filter = be.takeFilter();
            if (!filter.isEmpty()) {
                Containers.dropItemStack(level, pos.getX(), pos.getY(), pos.getZ(), filter);
            }
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    /**
     * Once a second, server side: a filter whose intake draws out of the murk sheds its pollution
     * ({@link Config#FILTER_CLEAN_RATE}), clogged or not -- a clogged one clears and lets air by again.
     */
    static void cleanTick(Level level, BlockPos pos, BlockState state, AirCompressorIntakeBlockEntity be) {
        be.checkFeed(level.getGameTime());
        if (level.getGameTime() % 20 != Math.floorMod(pos.asLong(), 20) || !state.getValue(FILTERED)
                || be.worn() <= 0.0) {
            return;
        }
        double rate = Config.FILTER_CLEAN_RATE.get();
        BlockPos mouth = mouth(pos, state);
        if (rate <= 0.0 || !level.isLoaded(mouth) || murkAt(level, mouth)) {
            return;
        }
        be.wear(-rate);
        int step = be.pollutionStep();
        if (step != state.getValue(POLLUTION)) {
            level.setBlock(pos, state.setValue(POLLUTION, step), 3);
        }
    }

    @Override
    public <T extends BlockEntity> net.minecraft.world.level.block.entity.BlockEntityTicker<T> getTicker(Level level,
            BlockState state, net.minecraft.world.level.block.entity.BlockEntityType<T> type) {
        return level.isClientSide || type != com.fogged.registry.ModBlockEntities.AIR_COMPRESSOR_INTAKE.get() ? null
                : (l, p, s, be) -> cleanTick(l, p, s, (AirCompressorIntakeBlockEntity) be);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return AirCompressorIntakeBlockEntity.create(pos, state);
    }
}
