package com.fogged.gametest;

import com.fogged.AirPockets;
import com.fogged.AirtightRooms;
import com.fogged.Config;
import com.fogged.FogBand;
import com.fogged.Fogged;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Air the rising murk traps ({@link AirPockets}), on the real server tick: a diving bell and a sealed
 * box are built in the air just over the surface at noon, the clock is moved to midnight so the surface
 * rises over both, and what the server made of them is checked -- then the clock goes back to noon and
 * both must let go. Run with {@code ./gradlew runGameTestServer}.
 */
@GameTestHolder(Fogged.MODID)
@PrefixGameTestTemplate(false)
public final class AirPocketTests {

    private AirPocketTests() {}

    private static final long NOON = 6000L;
    private static final long MIDNIGHT = 18000L;

    @GameTest(template = "empty", timeoutTicks = 800)
    public static void murkTrapsAirAndLetsItGo(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (!Config.dimensionEnabled(level) || !Config.ENABLE_AIR_POCKETS.get()) {
            helper.fail("the murk or air pockets are off in the test world's dimension");
            return;
        }
        level.setDayTime(NOON);
        double noonSurface = FogBand.surfaceY(level);
        BlockPos base = helper.absolutePos(BlockPos.ZERO);
        // Interiors start just over the noon surface, so nothing is under it yet.
        int yb = Mth.floor(noonSurface) + 1;

        // Diving bell: a 3x3 room four high, walled and roofed, open underneath.
        BlockPos bell = new BlockPos(base.getX() + 3, yb, base.getZ() + 3);
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                for (int y = 0; y <= 4; y++) {
                    boolean wall = x == 0 || x == 4 || z == 0 || z == 4;
                    if (wall || y == 4) {
                        level.setBlock(bell.offset(x, y, z), Blocks.STONE.defaultBlockState(), 3);
                    }
                }
            }
        }
        // Sealed box: a 3x3x3 room shut on every side.
        BlockPos box = new BlockPos(base.getX() + 11, yb - 1, base.getZ() + 3);
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                for (int y = 0; y < 5; y++) {
                    boolean shell = x == 0 || x == 4 || z == 0 || z == 4 || y == 0 || y == 4;
                    if (shell) {
                        level.setBlock(box.offset(x, y, z), Blocks.STONE.defaultBlockState(), 3);
                    }
                }
            }
        }

        // The search runs about players, so one stands by.
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.CREATIVE);
        player.moveTo(base.getX() + 8.5, yb + 6.0, base.getZ() + 5.5);

        BlockPos bellTop = bell.offset(2, 3, 2); // highest air cell, under the roof's middle
        BlockPos boxMid = box.offset(2, 2, 2);

        helper.startSequence()
                // Long enough for the sweep to have seen every chunk about the player at noon.
                .thenExecuteAfter(60, () -> {
                    check(AirPockets.at(level, bellTop) == null, "a pocket before the surface rose");
                    level.setDayTime(MIDNIGHT);
                })
                .thenExecuteAfter(160, () -> {
                    double surface = FogBand.surfaceY(level);
                    check(surface > yb + 4, "the midnight surface (" + surface + ") is not over the bell");

                    AirPockets.Pocket p = AirPockets.at(level, bellTop);
                    check(p != null, "no pocket in the diving bell");
                    check(!p.sealed(), "the bell's pocket has no lip");
                    check(Math.abs(p.lip() - yb) < 1.0e-6,
                            "bell lip " + p.lip() + ", expected the bottom of its room " + yb);
                    check(p.cells().size() == 36, "bell pocket holds " + p.cells().size() + " cells, not 36");
                    check(p.line() > yb && p.line() < yb + 4,
                            "bell air line " + p.line() + " not inside the room " + yb + ".." + (yb + 4));
                    double full = p.fullness();
                    double floor = Config.POCKET_MIN_VOLUME.get();
                    check(full >= floor - 1.0e-6 && full < 1.0,
                            "bell squeezed to " + full + ", expected below 1 and not under " + floor);
                    Vec3 above = new Vec3(bellTop.getX() + 0.5, p.line() + 0.2, bellTop.getZ() + 0.5);
                    Vec3 below = new Vec3(bellTop.getX() + 0.5, p.line() - 0.2, bellTop.getZ() + 0.5);
                    check(AirtightRooms.isBreathable(level, above), "no air just over the bell's line");
                    check(!AirtightRooms.isBreathable(level, below), "air just under the bell's line");

                    AirPockets.Pocket q = AirPockets.at(level, boxMid);
                    check(q != null, "no pocket in the sealed box (box chunk " + new net.minecraft.world.level.ChunkPos(boxMid)
                            + ", player chunk " + player.chunkPosition() + ", simulation distance "
                            + level.getServer().getPlayerList().getSimulationDistance() + ")");
                    check(q.sealed(), "the sealed box's pocket has a lip");
                    check(Math.abs(q.fullness() - 1.0) < 1.0e-6, "sealed box squeezed to " + q.fullness());

                    helper.getLevel().getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            String.format("[AirPocketTests] surface %.2f; bell lip %.2f line %.3f air %.2f full %.3f;"
                                    + " box line %.2f full %.3f", surface, p.lip(), p.line(), p.air(), full,
                                    q.line(), q.fullness())));
                    level.setDayTime(NOON);
                })
                .thenExecuteAfter(20, () -> {
                    check(AirPockets.at(level, bellTop) == null, "the bell kept its pocket after the surface fell");
                    check(AirPockets.at(level, boxMid) == null, "the box kept its pocket after the surface fell");
                })
                .thenSucceed();
    }

    private static void check(boolean ok, String failure) {
        if (!ok) {
            throw new GameTestAssertException(failure);
        }
    }
}
