package com.fogged.item;

import com.fogged.registry.ModDataComponents;
import com.fogged.zone.MurkZone;
import com.fogged.zone.MurkZones;
import com.fogged.zone.ZoneDraft;
import com.fogged.zone.ZoneShape;

import java.util.List;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/**
 * Draws {@link MurkZone}s in the world, for builders (creative and op only). The zone being drawn is kept
 * on the wand ({@link ZoneDraft}) and shown while it is held (ZoneWandPreview).
 * <ul>
 *   <li>Use on a block: add it as a point. One point makes a circle, more a spline through them.</li>
 *   <li>Sneak + use on a block: make the zone. With no points, remove the saved zone over that block.</li>
 *   <li>Use in the air: next radius. Sneak + use in the air: clear the murk away, or hold it down to the
 *       lowest block clicked.</li>
 * </ul>
 */
public class ZoneWandItem extends Item {

    public ZoneWandItem(Properties props) {
        super(props.stacksTo(1));
    }

    private static ZoneDraft draft(ItemStack stack) {
        return stack.getOrDefault(ModDataComponents.ZONE_DRAFT.get(), ZoneDraft.EMPTY);
    }

    private static boolean allowed(Player player) {
        return player != null && player.canUseGameMasterBlocks();
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Player player = ctx.getPlayer();
        if (!allowed(player)) {
            return InteractionResult.PASS;
        }
        if (!(ctx.getLevel() instanceof ServerLevel level)) {
            return InteractionResult.SUCCESS;
        }
        ItemStack stack = ctx.getItemInHand();
        ZoneDraft d = draft(stack);
        BlockPos pos = ctx.getClickedPos();
        if (!player.isShiftKeyDown()) {
            ZoneDraft next = d.withPoint(pos);
            stack.set(ModDataComponents.ZONE_DRAFT.get(), next);
            tell(player, next.points().size() == d.points().size()
                    ? Component.translatable("fogged.zone_wand.full", ZoneDraft.MAX_POINTS)
                    : Component.translatable("fogged.zone_wand.point", next.points().size(), pos.getX(), pos.getY(), pos.getZ()));
            return InteractionResult.CONSUME;
        }
        if (d.points().isEmpty()) {
            // Nothing drawn: take away the newest saved zone over this block instead.
            List<MurkZone> saved = MurkZones.saved(level);
            for (int i = saved.size() - 1; i >= 0; i--) {
                MurkZone z = saved.get(i);
                if (z.shape().contains(pos.getX(), pos.getZ())) {
                    MurkZones.remove(level, z.id());
                    tell(player, Component.translatable("fogged.zone_wand.removed", z.id()));
                    return InteractionResult.CONSUME;
                }
            }
            tell(player, Component.translatable("fogged.zone_wand.nothing"));
            return InteractionResult.CONSUME;
        }
        ZoneShape shape = d.shape();
        int id = MurkZones.add(level, shape, d.floor());
        stack.set(ModDataComponents.ZONE_DRAFT.get(), d.withoutPoints());
        tell(player, d.clear() ? Component.translatable("fogged.zone_wand.made_clear", id)
                : Component.translatable("fogged.zone_wand.made_floor", id, d.floor()));
        return InteractionResult.CONSUME;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!allowed(player)) {
            return InteractionResultHolder.pass(stack);
        }
        if (!level.isClientSide()) {
            ZoneDraft d = draft(stack);
            ZoneDraft next = player.isShiftKeyDown() ? d.toggleClear() : d.nextRadius();
            stack.set(ModDataComponents.ZONE_DRAFT.get(), next);
            tell(player, player.isShiftKeyDown()
                    ? Component.translatable(next.clear() ? "fogged.zone_wand.mode_clear" : "fogged.zone_wand.mode_floor")
                    : Component.translatable("fogged.zone_wand.radius", next.radius()));
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    private static void tell(Player player, Component message) {
        player.displayClientMessage(message, true);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        ZoneDraft d = draft(stack);
        tooltip.add(Component.translatable("fogged.zone_wand.state", d.radius(), d.points().size(),
                Component.translatable(d.clear() ? "fogged.zone_wand.state_clear" : "fogged.zone_wand.state_floor"))
                .withStyle(ChatFormatting.GRAY));
        for (int i = 1; i <= 4; i++) {
            tooltip.add(Component.translatable("fogged.zone_wand.help" + i).withStyle(ChatFormatting.DARK_GRAY));
        }
    }
}
