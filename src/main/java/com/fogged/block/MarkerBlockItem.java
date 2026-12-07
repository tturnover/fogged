package com.fogged.block;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * A marker block's item ({@link MarkerBlock}). As well as against a block, it can be put down in the
 * air: used with nothing in reach, it goes in the block a few blocks out along the player's look.
 */
public class MarkerBlockItem extends BlockItem {

    /** How far out along the look a marker put in the air goes, in blocks. */
    private static final double AIR_REACH = 3.0;

    public MarkerBlockItem(Block block, Properties props) {
        super(block, props);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        Vec3 at = player.getEyePosition().add(player.getLookAngle().scale(AIR_REACH));
        BlockPos pos = BlockPos.containing(at);
        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), player.getDirection().getOpposite(), pos, false);
        InteractionResult result = place(new BlockPlaceContext(player, hand, stack, hit));
        return result.consumesAction()
                ? InteractionResultHolder.sidedSuccess(stack, level.isClientSide)
                : InteractionResultHolder.pass(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        super.appendHoverText(stack, context, tooltip, flag);
        if (getBlock() instanceof FogClearingBlock) {
            BlockItemStateProperties props = stack.getOrDefault(DataComponents.BLOCK_STATE, BlockItemStateProperties.EMPTY);
            Integer level = props.get(FogClearingBlock.RADIUS);
            tooltip.add(Component.translatable("block.fogged.fog_clearing.radius",
                    FogClearingBlock.RADII[level == null ? 0 : level]).withStyle(net.minecraft.ChatFormatting.GRAY));
        }
    }
}
