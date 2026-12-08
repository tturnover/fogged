package com.fogged.zone;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

/**
 * {@code /fogged zone ...}: make, list and remove the saved {@link MurkZone}s of the dimension you are in.
 * Every shape takes an optional floor at the end; without one the zone clears the murk away entirely.
 * <ul>
 *   <li>{@code circle <radius> [floor]} -- about the block column you stand in;</li>
 *   <li>{@code box <from> <to> [floor]} -- the columns between two corners;</li>
 *   <li>{@code point} -- add the column you stand in to your spline; {@code spline <radius> [floor]} makes
 *       it, {@code points clear} starts again;</li>
 *   <li>{@code list}, {@code remove <id>}.</li>
 * </ul>
 */
public final class ZoneCommand {

    private ZoneCommand() {}

    private static final Map<UUID, List<int[]>> POINTS = new ConcurrentHashMap<>();
    private static final com.mojang.brigadier.exceptions.SimpleCommandExceptionType NO_POINTS =
            new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(
                    Component.literal("No spline points: stand on each and run /fogged zone point first."));

    private interface Maker {
        ZoneShape make(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException;
    }

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("zone").requires(src -> src.hasPermission(2))
                .then(Commands.literal("circle").then(withFloor(Commands.argument("radius", DoubleArgumentType.doubleArg(0.5, 4096)),
                        ctx -> {
                            BlockPos at = BlockPos.containing(ctx.getSource().getPosition());
                            return new ZoneShape.Circle(at.getX(), at.getZ(), DoubleArgumentType.getDouble(ctx, "radius"));
                        })))
                .then(Commands.literal("box").then(Commands.argument("from", BlockPosArgument.blockPos())
                        .then(withFloor(Commands.argument("to", BlockPosArgument.blockPos()), ctx -> {
                            BlockPos a = BlockPosArgument.getBlockPos(ctx, "from");
                            BlockPos b = BlockPosArgument.getBlockPos(ctx, "to");
                            return ZoneShape.Box.of(a.getX(), a.getZ(), b.getX(), b.getZ());
                        }))))
                .then(Commands.literal("point").executes(ctx -> {
                    BlockPos at = BlockPos.containing(ctx.getSource().getPosition());
                    List<int[]> pts = POINTS.computeIfAbsent(ctx.getSource().getPlayerOrException().getUUID(), k -> new ArrayList<>());
                    pts.add(new int[] { at.getX(), at.getZ() });
                    ctx.getSource().sendSuccess(() -> Component.literal("Spline point " + pts.size() + " at " + at.getX() + " " + at.getZ()), false);
                    return pts.size();
                }))
                .then(Commands.literal("points").then(Commands.literal("clear").executes(ctx -> {
                    POINTS.remove(ctx.getSource().getPlayerOrException().getUUID());
                    ctx.getSource().sendSuccess(() -> Component.literal("Spline points cleared."), false);
                    return 1;
                })))
                .then(Commands.literal("spline").then(withFloor(Commands.argument("radius", DoubleArgumentType.doubleArg(0.5, 1024)),
                        ctx -> {
                            List<int[]> pts = POINTS.remove(ctx.getSource().getPlayerOrException().getUUID());
                            if (pts == null || pts.isEmpty()) {
                                throw NO_POINTS.create();
                            }
                            List<Integer> xs = new ArrayList<>(), zs = new ArrayList<>();
                            for (int[] p : pts) {
                                xs.add(p[0]);
                                zs.add(p[1]);
                            }
                            return new ZoneShape.Spline(xs, zs, DoubleArgumentType.getDouble(ctx, "radius"));
                        })))
                .then(Commands.literal("list").executes(ZoneCommand::list))
                .then(Commands.literal("remove").then(Commands.argument("id", IntegerArgumentType.integer(1)).executes(ctx -> {
                    int id = IntegerArgumentType.getInteger(ctx, "id");
                    if (!MurkZones.remove(ctx.getSource().getLevel(), id)) {
                        ctx.getSource().sendFailure(Component.literal("No zone " + id + " here."));
                        return 0;
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal("Removed zone " + id + "."), true);
                    return 1;
                })));
    }

    // The shape argument, made with no floor (clear) or with a floor argument after it.
    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T withFloor(T arg, Maker maker) {
        return arg.executes(ctx -> add(ctx, maker.make(ctx), MurkZone.CLEAR))
                .then(Commands.argument("floor", IntegerArgumentType.integer(-2048, 4096))
                        .executes(ctx -> add(ctx, maker.make(ctx), IntegerArgumentType.getInteger(ctx, "floor"))));
    }

    private static int add(CommandContext<CommandSourceStack> ctx, ZoneShape shape, int floor) {
        ServerLevel level = ctx.getSource().getLevel();
        int id = MurkZones.add(level, shape, floor);
        ctx.getSource().sendSuccess(() -> Component.literal("Zone " + id + ": " + describe(shape)
                + (floor == MurkZone.CLEAR ? ", murk cleared" : ", murk down to y " + floor) + "."), true);
        return id;
    }

    private static int list(CommandContext<CommandSourceStack> ctx) {
        List<MurkZone> zones = MurkZones.saved(ctx.getSource().getLevel());
        if (zones.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.literal("No saved zones in this dimension."), false);
            return 0;
        }
        for (MurkZone z : zones) {
            ctx.getSource().sendSuccess(() -> Component.literal("#" + z.id() + " " + describe(z.shape())
                    + (z.clear() ? " clear" : " floor " + z.floor())), false);
        }
        return zones.size();
    }

    private static String describe(ZoneShape s) {
        return switch (s) {
            case ZoneShape.Circle c -> "circle r" + c.radius() + " at " + c.x() + " " + c.z();
            case ZoneShape.Box b -> "box " + b.minX() + " " + b.minZ() + " to " + b.maxX() + " " + b.maxZ();
            case ZoneShape.Spline sp -> "spline of " + sp.xs().size() + " points, r" + sp.radius();
        };
    }
}
