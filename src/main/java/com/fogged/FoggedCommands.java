package com.fogged;

import com.fogged.murk.MurkField;

import com.fogged.air.AirBody;
import com.fogged.air.AirPockets;
import com.fogged.air.AirPocketDebug;
import com.fogged.debug.AirtightDebug;
import com.fogged.debug.PocketTestMap;
import com.fogged.worldgen.KarstPillarsFeature;
import com.fogged.worldgen.KarstPlacement;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.fogged.entity.AnimTestControl;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * The /fogged command tree: fogheight, depth, pillars, locate, airtight, pockets, testmap and animTest.
 * Locate lives here because vanilla's /locate only finds structures, biomes and POIs, and towers are a pure
 * function of seed and cell, answered without loading chunks.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class FoggedCommands {
    private FoggedCommands() {}

    @SubscribeEvent
    static void onRegisterCommands(RegisterCommandsEvent event) {
        assert event != null : "no event";
        assert event.getDispatcher() != null : "no command dispatcher";
        LiteralArgumentBuilder<CommandSourceStack> fogged = Commands.literal("fogged")
                .then(AnimTestControl.command())
                .then(Commands.literal("fogheight")
                        .executes(FoggedCommands::fogHeight))
                .then(Commands.literal("depth")
                        .executes(ctx -> depth(ctx, ctx.getSource().getPlayerOrException()))
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(ctx -> depth(ctx, EntityArgument.getPlayer(ctx, "player")))))
                .then(Commands.literal("pillars")
                        .executes(FoggedCommands::pillarReport))
                .then(AirtightDebug.command())
                .then(Commands.literal("pockets")
                        .executes(FoggedCommands::pockets)
                        .then(Commands.literal("probe").requires(src -> src.hasPermission(2))
                                .executes(ctx -> {
                                    String r = AirPocketDebug.probe(ctx.getSource().getLevel(),
                                            BlockPos.containing(ctx.getSource().getPosition()));
                                    ctx.getSource().sendSuccess(() -> Component.literal(r), false);
                                    return 1;
                                })))
                .then(PocketTestMap.command())
                .then(com.fogged.zone.ZoneCommand.command())
                .then(Commands.literal("locate")
                        .then(Commands.literal("pillars")
                                .executes(ctx -> locatePillars(ctx, KarstPillarsFeature.Layout.ANY)))
                        .then(Commands.literal("ridge")
                                .executes(ctx -> locatePillars(ctx, KarstPillarsFeature.Layout.RIDGE)))
                        .then(Commands.literal("isle")
                                .executes(ctx -> locatePillars(ctx, KarstPillarsFeature.Layout.ISLE))));
        event.getDispatcher().register(fogged);
    }

    private static int fogHeight(CommandContext<CommandSourceStack> ctx) {
        assert ctx != null : "no context";
        CommandSourceStack src = ctx.getSource();
        if (!(src.getLevel() instanceof ServerLevel level)) {
            src.sendFailure(Component.literal("No server level."));
            return 0;
        }
        if (!Config.dimensionEnabled(level)) {
            src.sendSuccess(() -> Component.literal(
                    "No fog in this dimension (not listed in the 'dimensions' config)."), false);
            return Command.SINGLE_SUCCESS;
        }
        double surface = MurkField.openSurface(level);
        src.sendSuccess(() -> Component.literal(String.format("Fog surface Y = %.2f", surface)), false);
        return Command.SINGLE_SUCCESS;
    }

    // The pockets within 64 blocks: where each is, its air line and lip, and the room its
    // air takes up as a share of what it held when trapped.
    private static int pockets(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack src = ctx.getSource();
        if (!(src.getLevel() instanceof ServerLevel level)) {
            src.sendFailure(Component.literal("No server level."));
            return 0;
        }
        if (!AirConfig.ENABLE_AIR_POCKETS.get()) {
            src.sendSuccess(() -> Component.literal("Air pockets are turned off (enableAirPockets)."), false);
            return Command.SINGLE_SUCCESS;
        }
        BlockPos from = BlockPos.containing(src.getPosition());
        java.util.List<AirBody> near = new java.util.ArrayList<>(AirPockets.near(level, from, 64.0));
        if (near.isEmpty()) {
            src.sendSuccess(() -> Component.literal("No air pockets within 64 blocks."), false);
            return Command.SINGLE_SUCCESS;
        }
        double surface = MurkField.openSurface(level);
        src.sendSuccess(() -> Component.literal(String.format("%d air pocket(s) near you; surface Y = %.2f",
                near.size(), surface)), false);
        for (AirBody p : near) {
            BlockPos at = BlockPos.of(p.cells().iterator().nextLong());
            String lip = p.sealed() ? "sealed" : String.format("lip %.2f", p.lip());
            src.sendSuccess(() -> Component.literal(String.format(
                    "  #%d at %d %d %d: %d blocks, %s, air line %.2f, air %.1f, %.0f%% of its room",
                    p.id(), at.getX(), at.getY(), at.getZ(), p.cells().size(), lip, p.line(), p.air(),
                    p.fullness() * 100.0)), false);
        }
        return Command.SINGLE_SUCCESS;
    }

    private static int depth(CommandContext<CommandSourceStack> ctx, ServerPlayer player) throws CommandSyntaxException {
        assert ctx != null && player != null : "depth without a player";
        assert player.level() != null : "a player outside a level";
        CommandSourceStack src = ctx.getSource();
        if (!Config.dimensionEnabled(player.level())) {
            src.sendSuccess(() -> Component.literal(String.format(
                    "%s: no fog in this dimension (not listed in the 'dimensions' config).",
                    player.getName().getString())), false);
            return Command.SINGLE_SUCCESS;
        }
        double surface = MurkField.openSurface(player.level());
        double depth = surface - player.getEyeY();
        String where = depth >= 0.0
                ? String.format("%.2f blocks under the fog", depth)
                : String.format("%.2f blocks above the fog", -depth);
        src.sendSuccess(() -> Component.literal(String.format(
                "%s: eyeY %.2f, fog surface %.2f -> %s",
                player.getName().getString(), player.getEyeY(), surface, where)), false);
        return Command.SINGLE_SUCCESS;
    }

    // How far to look before giving up, scaled off the spacing so a group just past a fixed range isn't
    // missed; bounded, as a spacing can leave the world nearly empty.
    private static int locateRange() {
        return Math.max(10000, WorldgenConfig.PILLAR_GROUP_SPACING.getAsInt() * 5);
    }

    private static String describe(KarstPillarsFeature.Layout kind) {
        return switch (kind) {
            case RIDGE -> "karst ridge";
            case ISLE -> "karst isle";
            default -> "karst pillar";
        };
    }

    // Why the towers near you came out as they did: how many the group wanted, how many the density or
    // crest-gap roll turned down, and how many were stopped by a structure standing in the way.
    private static int pillarReport(CommandContext<CommandSourceStack> ctx) {
        assert ctx != null : "no context";
        CommandSourceStack src = ctx.getSource();
        if (!(src.getLevel() instanceof ServerLevel level)) {
            src.sendFailure(Component.literal("No server level."));
            return 0;
        }
        Vec3 from = src.getPosition();
        var r = KarstPlacement.report(level, Mth.floor(from.x), Mth.floor(from.z));
        src.sendSuccess(() -> Component.literal(String.format(
                "%s group at %.0f, %.0f: %d towers wanted, %d passed over by chance, %d placed",
                r.ridge() ? "Ridge" : "Isle", r.anchorX(), r.anchorZ(), r.considered(),
                r.skippedByChance(), r.placed())), false);

        return Command.SINGLE_SUCCESS;
    }

    private static int locatePillars(CommandContext<CommandSourceStack> ctx,
            KarstPillarsFeature.Layout kind) {
        CommandSourceStack src = ctx.getSource();
        if (!(src.getLevel() instanceof ServerLevel level)) {
            src.sendFailure(Component.literal("No server level."));
            return 0;
        }
        if (!WorldgenConfig.GENERATE_PILLARS.get()) {
            src.sendFailure(Component.literal("Karst pillars are turned off (generatePillars)."));
            return 0;
        }
        Vec3 from = src.getPosition();
        int fromX = Mth.floor(from.x);
        int fromZ = Mth.floor(from.z);
        int range = locateRange();
        net.minecraft.world.level.levelgen.RandomState random = level.getChunkSource().randomState();
        BlockPos spawn = KarstPlacement.spawnAnchor(level.getSeed(), random.sampler());
        BlockPos found = KarstPlacement.findNearest(level.getSeed(), spawn, fromX, fromZ, range,
                com.fogged.murk.MurkSchedule.peakHeight(), level.getMinBuildHeight(), level.getMaxBuildHeight(), kind);
        if (found == null) {
            src.sendFailure(Component.literal("No " + describe(kind) + " within " + range
                    + " blocks. Try lowering pillarGroupSpacing."));
            return 0;
        }
        int distance = Mth.floor(Math.sqrt(found.distSqr(new BlockPos(fromX, found.getY(), fromZ))));
        // Same shape of answer vanilla's /locate gives: the position as a click-to-teleport link, then
        // how far it is.
        src.sendSuccess(() -> Component.literal("The nearest " + describe(kind) + " is at ")
                .append(ComponentUtils.wrapInSquareBrackets(
                        Component.literal(found.getX() + ", " + found.getY() + ", " + found.getZ()))
                        .withStyle(style -> style
                                .withColor(ChatFormatting.GREEN)
                                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                                        "/tp @s " + found.getX() + " " + found.getY() + " " + found.getZ()))
                                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                        Component.literal("Click to put a teleport in the chat box")))))
                .append(Component.literal(" (" + distance + " blocks away; that Y is its top)")), false);
        return Command.SINGLE_SUCCESS;
    }
}
