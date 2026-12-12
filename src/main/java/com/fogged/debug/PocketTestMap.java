package com.fogged.debug;

import com.fogged.Config;
import com.fogged.air.AirPockets;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.state.BlockState;

/**
 * {@code /fogged testmap}: a signed row of buildings on a platform over the noon surface, every roof under
 * it at midnight, so {@code /time set 18000} sinks them and {@code /time set 6000} lets them go. Built
 * along +X from the caller's feet, fronts facing -Z, clearing what is in the way.
 */
public final class PocketTestMap {

    private PocketTestMap() {}

    private static final long NOON = 6000L;
    private static final long MIDNIGHT = 18000L;
    private static final int GAP = 3;
    private static final int DEPTH = 12; // platform's extent in Z, from its front edge

    /** What a building should do once sunk: hold air above {@code lip}, hold it sealed, or flood. */
    public enum Expect { LIPPED, SEALED, FLOODS }

    /** One building: its name, its highest air cell, what it should do, and the lip it should have. */
    public record Probe(String name, BlockPos top, Expect expect, int lip) {}

    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        return Commands.literal("testmap").requires(src -> src.hasPermission(2)).executes(PocketTestMap::build);
    }

    private static int build(CommandContext<CommandSourceStack> ctx) {
        assert ctx != null : "no context";
        CommandSourceStack src = ctx.getSource();
        ServerLevel level = src.getLevel();
        if (!Config.dimensionEnabled(level)) {
            src.sendFailure(Component.literal("No murk in this dimension."));
            return 0;
        }
        long day = Math.floorDiv(level.getDayTime(), 24000L) * 24000L;
        double low = com.fogged.murk.MurkSchedule.surfaceAt(day + NOON);
        double high = com.fogged.murk.MurkSchedule.surfaceAt(day + MIDNIGHT);
        int yb = Mth.floor(low) + 1; // the lowest air in every building: just over the noon surface
        int room = Mth.floor(high) - yb; // whole blocks between that and the midnight surface
        if (room < 6) {
            src.sendFailure(Component.literal(String.format(
                    "The murk rises only from %.2f to %.2f today: too little to sink the buildings (6 blocks needed).",
                    low, high)));
            return 0;
        }
        level.setDayTime(day + NOON);
        java.util.List<Probe> probes = buildAt(level, BlockPos.containing(src.getPosition()), yb, Mth.ceil(high) + 3);
        int count = probes.size();
        src.sendSuccess(() -> Component.literal(String.format(
                "Built %d test buildings. Murk today: %.2f at noon, %.2f at midnight. "
                        + "/time set 18000 to sink them, /fogged pockets to see the air, /time set 6000 to let it go.",
                count, low, high)), true);
        return Command.SINGLE_SUCCESS;
    }

    /**
     * Build the row from {@code feet}, the lowest air of every building at {@code yb} and the chimney up
     * to {@code chimneyTop}, and say what each should do.
     */
    public static java.util.List<Probe> buildAt(ServerLevel level, BlockPos feet, int yb, int chimneyTop) {
        assert level != null && feet != null : "map without a place";
        assert chimneyTop > yb : "chimney top " + chimneyTop + " under " + yb;
        java.util.List<Probe> probes = new java.util.ArrayList<>();
        int x0 = feet.getX() + 2;
        int z0 = feet.getZ() + 4; // the buildings' fronts

        // Width of the row, to clear and floor it.
        int[] widths = { 5, 7, 5, 5, 7, 7, 9 };
        int length = 0;
        for (int w : widths) {
            length += w + GAP;
        }
        fill(level, x0 - 2, yb, z0 - 4, x0 + length, chimneyTop + 1, z0 + DEPTH, Blocks.AIR.defaultBlockState());
        fill(level, x0 - 2, yb - 1, z0 - 4, x0 + length, yb - 1, z0 + DEPTH, Blocks.SMOOTH_STONE.defaultBlockState());

        int x = x0;
        // 1. Diving bell: walls lifted a block off the floor all round, so it is open underneath.
        shell(level, x, yb + 1, z0, 5, 4, 5, false);
        sign(level, x + 2, yb, z0 - 2, "Diving bell", "open below", "air above", "the gap's top");
        probes.add(new Probe("diving bell", new BlockPos(x + 2, yb + 4, z0 + 2), Expect.LIPPED, yb + 1));
        x += 5 + GAP;
        // 2. House with a door: air above the door's top.
        shell(level, x, yb, z0, 7, 4, 7, true);
        hole(level, x + 3, yb, z0, 1, 2);
        sign(level, x + 3, yb, z0 - 2, "House", "2-high door", "air above", "the door");
        probes.add(new Probe("house", new BlockPos(x + 3, yb + 3, z0 + 3), Expect.LIPPED, yb + 2));
        x += 7 + GAP;
        // 3. A doorway to the ceiling: nothing to hold air under.
        shell(level, x, yb, z0, 5, 3, 5, true);
        hole(level, x + 2, yb, z0, 1, 3);
        sign(level, x + 2, yb, z0 - 2, "Doorway to", "the ceiling", "floods", "");
        probes.add(new Probe("doorway to the ceiling", new BlockPos(x + 2, yb + 2, z0 + 2), Expect.FLOODS, 0));
        x += 5 + GAP;
        // 4. Sealed box: no opening at all, stays full however deep.
        shell(level, x, yb, z0, 5, 3, 5, true);
        sign(level, x + 2, yb, z0 - 2, "Sealed box", "no opening", "stays 100%", "");
        probes.add(new Probe("sealed box", new BlockPos(x + 2, yb + 2, z0 + 2), Expect.SEALED, 0));
        x += 5 + GAP;
        // 5. Chimney up through the midnight surface, a door below: held over the door's top as a bell is.
        shell(level, x, yb, z0, 7, 4, 7, true);
        hole(level, x + 3, yb, z0, 1, 2);
        chimney(level, x + 3, z0 + 3, yb + 4, chimneyTop);
        sign(level, x + 3, yb, z0 - 2, "Chimney", "over the murk", "air above", "the door");
        probes.add(new Probe("chimney", new BlockPos(x + 1, yb + 3, z0 + 1), Expect.LIPPED, yb + 2));
        x += 7 + GAP;
        // 6. A window over the door: the air spills at the window, so less is kept.
        shell(level, x, yb, z0, 7, 4, 7, true);
        hole(level, x + 3, yb, z0, 1, 2);
        hole(level, x + 1, yb + 2, z0, 1, 1);
        sign(level, x + 3, yb, z0 - 2, "Window", "over the door", "air above", "the window");
        probes.add(new Probe("window over the door", new BlockPos(x + 3, yb + 3, z0 + 3), Expect.LIPPED, yb + 3));
        x += 7 + GAP;
        // 7. Big hall: the most air, the most visibly squeezed.
        shell(level, x, yb, z0, 9, 5, 9, true);
        hole(level, x + 4, yb, z0, 1, 2);
        sign(level, x + 4, yb, z0 - 2, "Big hall", "2-high door", "squeezed", "with depth");
        probes.add(new Probe("big hall", new BlockPos(x + 4, yb + 4, z0 + 4), Expect.LIPPED, yb + 2));
        return probes;
    }

    // A brick flue one block wide over (cx, cz), from y0 up to top.
    private static void chimney(ServerLevel level, int cx, int cz, int y0, int top) {
        for (int y = y0; y <= top; y++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockState b = dx == 0 && dz == 0 ? Blocks.AIR.defaultBlockState() : Blocks.BRICKS.defaultBlockState();
                    level.setBlock(new BlockPos(cx + dx, y, cz + dz), b, 2);
                }
            }
        }
    }

    // A stone room `w` x `d` outside, walls `h` high from `y` and a roof over them; `floor` lays one
    // under it too (on the platform it is the platform anyway, but makes a sealed room sealed alone).
    private static void shell(ServerLevel level, int x, int y, int z, int w, int h, int d, boolean floor) {
        assert level != null : "shell without a level";
        assert w > 0 && h > 0 && d > 0 : "shell " + w + "x" + h + "x" + d;
        BlockState stone = Blocks.STONE_BRICKS.defaultBlockState();
        for (int dx = 0; dx < w; dx++) {
            for (int dz = 0; dz < d; dz++) {
                boolean wall = dx == 0 || dz == 0 || dx == w - 1 || dz == d - 1;
                for (int dy = floor ? -1 : 0; dy <= h; dy++) {
                    if (wall || dy == h || dy == -1) {
                        level.setBlock(new BlockPos(x + dx, y + dy, z + dz), stone, 2);
                    }
                }
            }
        }
    }

    // An opening in the front wall, `w` wide and `h` high from (`x`, `y`).
    private static void hole(ServerLevel level, int x, int y, int z, int w, int h) {
        for (int dx = 0; dx < w; dx++) {
            for (int dy = 0; dy < h; dy++) {
                level.setBlock(new BlockPos(x + dx, y + dy, z), Blocks.AIR.defaultBlockState(), 2);
            }
        }
    }

    private static void fill(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1, BlockState state) {
        assert level != null && state != null : "fill without a level";
        assert x0 <= x1 && y0 <= y1 && z0 <= z1 : "fill box turned inside out";
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    at.set(x, y, z);
                    if (level.getBlockState(at) != state) {
                        level.setBlock(at, state, 2);
                    }
                }
            }
        }
    }

    // A standing sign facing -Z, toward where the caller stood.
    private static void sign(ServerLevel level, int x, int y, int z, String... lines) {
        assert level != null && lines != null : "sign without a level";
        assert lines.length <= 4 : "a sign holds four lines";
        BlockPos pos = new BlockPos(x, y, z);
        level.setBlock(pos, Blocks.OAK_SIGN.defaultBlockState().setValue(StandingSignBlock.ROTATION, 8), 2);
        if (level.getBlockEntity(pos) instanceof SignBlockEntity sign) {
            SignText text = new SignText();
            for (int i = 0; i < 4 && i < lines.length; i++) {
                text = text.setMessage(i, Component.literal(lines[i]));
            }
            sign.setText(text, true);
            sign.setChanged();
            level.sendBlockUpdated(pos, sign.getBlockState(), sign.getBlockState(), 3);
        }
    }
}
