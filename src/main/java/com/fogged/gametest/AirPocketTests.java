package com.fogged.gametest;

import com.fogged.murk.MurkField;

import com.fogged.air.AirBody;
import com.fogged.air.AirPockets;
import com.fogged.Config;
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
    private static final long LATE_EVENING = 14000L; // three quarters of the way up from noon

    @GameTest(template = "empty", timeoutTicks = 800)
    public static void murkTrapsAirAndLetsItGo(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (!Config.dimensionEnabled(level) || !Config.ENABLE_AIR_POCKETS.get()) {
            helper.fail("the murk or air pockets are off in the test world's dimension");
            return;
        }
        level.setDayTime(NOON);
        double noonSurface = MurkField.openSurface(level);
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
        // Deprecated for removal with no replacement in 1.21.1 that gives a ServerPlayer in the level.
        @SuppressWarnings("removal")
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.CREATIVE);
        player.moveTo(base.getX() + 8.5, yb + 6.0, base.getZ() + 5.5);

        BlockPos bellTop = bell.offset(2, 3, 2); // highest air cell, under the roof's middle
        double[] bellLine = new double[1];
        double[] bellFull = new double[1];
        BlockPos boxMid = box.offset(2, 2, 2);

        helper.startSequence()
                // Long enough for the sweep to have seen every chunk about the player at noon.
                .thenExecuteAfter(60, () -> {
                    check(AirPockets.at(level, bellTop) == null, "a pocket before the surface rose");
                    level.setDayTime(MIDNIGHT);
                })
                .thenExecuteAfter(160, () -> {
                    double surface = MurkField.openSurface(level);
                    check(surface > yb + 4, "the midnight surface (" + surface + ") is not over the bell");

                    AirBody p = AirPockets.at(level, bellTop);
                    check(p != null, "no pocket in the diving bell");
                    check(!p.sealed(), "the bell's pocket has no lip");
                    check(Math.abs(p.lip() - yb) < 1.0e-6,
                            "bell lip " + p.lip() + ", expected the bottom of its room " + yb);
                    check(p.cells().size() == 36, "bell pocket holds " + p.cells().size() + " cells, not 36");
                    check(p.line() > yb && p.line() < yb + 4,
                            "bell air line " + p.line() + " not inside the room " + yb + ".." + (yb + 4));
                    double full = p.fullness();
                    double floor = AirPockets.MIN_VOLUME;
                    check(full >= floor - 1.0e-6 && full < 1.0,
                            "bell squeezed to " + full + ", expected below 1 and not under " + floor);
                    Vec3 above = new Vec3(bellTop.getX() + 0.5, p.line() + 0.2, bellTop.getZ() + 0.5);
                    Vec3 below = new Vec3(bellTop.getX() + 0.5, p.line() - 0.2, bellTop.getZ() + 0.5);
                    check(AirPockets.isBreathable(level, above), "no air just over the bell's line");
                    check(!AirPockets.isBreathable(level, below), "air just under the bell's line");

                    AirBody q = AirPockets.at(level, boxMid);
                    check(q != null, "no pocket in the sealed box (box chunk " + new net.minecraft.world.level.ChunkPos(boxMid)
                            + ", player chunk " + player.chunkPosition() + ", simulation distance "
                            + level.getServer().getPlayerList().getSimulationDistance() + ")");
                    check(q.sealed(), "the sealed box's pocket has a lip");
                    check(Math.abs(q.fullness() - 1.0) < 1.0e-6, "sealed box squeezed to " + q.fullness());

                    helper.getLevel().getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            String.format("[AirPocketTests] surface %.2f; bell lip %.2f line %.3f air %.2f full %.3f;"
                                    + " box line %.2f full %.3f", surface, p.lip(), p.line(), p.air(), full,
                                    q.line(), q.fullness())));
                    bellLine[0] = p.line();
                    bellFull[0] = full;
                    // Part of the way back down, the lip still under: the squeezed air must not spread
                    // back out.
                    level.setDayTime(LATE_EVENING);
                })
                .thenExecuteAfter(20, () -> {
                    double surface = MurkField.openSurface(level);
                    check(surface > yb && surface < bellLine[0] + 6.0,
                            "the evening surface (" + surface + ") is not between the bell's lip and its midnight depth");
                    AirBody p = AirPockets.at(level, bellTop);
                    check(p != null, "the bell lost its pocket with its lip still under");
                    check(p.line() >= bellLine[0] - 1.0e-6,
                            "the bell's air spread back out as the surface fell: line " + bellLine[0] + " -> " + p.line());
                    check(p.fullness() <= bellFull[0] + 1.0e-6,
                            "the bell's air grew as the surface fell: " + bellFull[0] + " -> " + p.fullness());
                    level.setDayTime(NOON);
                })
                .thenExecuteAfter(20, () -> {
                    check(AirPockets.at(level, bellTop) == null, "the bell kept its pocket after the surface fell");
                    check(AirPockets.at(level, boxMid) == null, "the box kept its pocket after the surface fell");
                })
                .thenSucceed();
    }

    /**
     * Every building {@code /fogged testmap} puts up does what its sign says once the surface rises over
     * it: holds its air above its lip, holds it sealed, or floods.
     */
    @GameTest(template = "empty", timeoutTicks = 800, batch = "pocket_test_map")
    public static void testMapBuildingsDoWhatTheirSignsSay(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        level.setDayTime(NOON);
        int yb = Mth.floor(MurkField.openSurface(level)) + 1;
        double high = com.fogged.murk.MurkSchedule.surfaceAt(MIDNIGHT);
        BlockPos feet = helper.absolutePos(BlockPos.ZERO);
        // The fill tells the murk outside from a shaft's by spreading along the surface up to 1024
        // cells; the test world loads only a few chunks, so load the map's surroundings as a player's
        // view would.
        java.util.List<net.minecraft.world.level.ChunkPos> forced = new java.util.ArrayList<>();
        for (int cx = (feet.getX() - 48) >> 4; cx <= (feet.getX() + 112) >> 4; cx++) {
            for (int cz = (feet.getZ() - 48) >> 4; cz <= (feet.getZ() + 64) >> 4; cz++) {
                level.setChunkForced(cx, cz, true);
                forced.add(new net.minecraft.world.level.ChunkPos(cx, cz));
            }
        }
        java.util.List<com.fogged.debug.PocketTestMap.Probe> probes =
                com.fogged.debug.PocketTestMap.buildAt(level, feet, yb, Mth.ceil(high) + 3);
        // Deprecated for removal with no replacement in 1.21.1 that gives a ServerPlayer in the level.
        @SuppressWarnings("removal")
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.CREATIVE);
        player.moveTo(feet.getX() + 30.5, yb + 8.0, feet.getZ() + 8.5);

        helper.startSequence()
                .thenExecuteAfter(60, () -> level.setDayTime(MIDNIGHT))
                .thenExecuteAfter(200, () -> {
                    StringBuilder wrong = new StringBuilder();
                    for (com.fogged.debug.PocketTestMap.Probe probe : probes) {
                        AirBody p = AirPockets.at(level, probe.top());
                        String got = p == null ? "no pocket"
                                : p.sealed() ? "sealed, full " + p.fullness()
                                : "lip " + p.lip() + ", line " + p.line() + ", full " + p.fullness();
                        boolean ok = switch (probe.expect()) {
                            case FLOODS -> p == null;
                            case SEALED -> p != null && p.sealed() && Math.abs(p.fullness() - 1.0) < 1.0e-6;
                            case LIPPED -> p != null && !p.sealed() && Math.abs(p.lip() - probe.lip()) < 1.0e-6
                                    && p.line() >= probe.lip() && p.line() < probe.top().getY() + 1;
                        };
                        helper.getLevel().getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                "[testmap] " + probe.name() + ": " + got + (ok ? "" : "  <-- expected " + probe.expect()
                                        + (probe.expect() == com.fogged.debug.PocketTestMap.Expect.LIPPED ? " at " + probe.lip() : ""))));
                        if (!ok) {
                            wrong.append(probe.name()).append(" (").append(got).append("); ");
                        }
                    }
                    for (net.minecraft.world.level.ChunkPos c : forced) {
                        level.setChunkForced(c.x, c.z, false);
                    }
                    check(wrong.isEmpty(), "not as signed: " + wrong);
                })
                .thenSucceed();
    }

    private static void check(boolean ok, String failure) {
        if (!ok) {
            throw new GameTestAssertException(failure);
        }
    }
}
