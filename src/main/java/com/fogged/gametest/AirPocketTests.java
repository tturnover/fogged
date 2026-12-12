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

    // The two rooms and what the midnight check hands to the evening one.
    private static final class Rooms {
        ServerLevel level;
        ServerPlayer player;
        int yb;
        BlockPos bellTop;
        BlockPos boxMid;
        double bellLine;
        double bellFull;
    }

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
        Rooms t = new Rooms();
        t.level = level;
        t.yb = Mth.floor(noonSurface) + 1; // interiors start just over the noon surface, so nothing is under it yet
        BlockPos bell = new BlockPos(base.getX() + 3, t.yb, base.getZ() + 3);
        BlockPos box = new BlockPos(base.getX() + 11, t.yb - 1, base.getZ() + 3);
        buildBellAndBox(level, bell, box);
        // The search runs about players, so one stands by.
        // Deprecated for removal with no replacement in 1.21.1 that gives a ServerPlayer in the level.
        @SuppressWarnings("removal")
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.CREATIVE);
        player.moveTo(base.getX() + 8.5, t.yb + 6.0, base.getZ() + 5.5);
        t.player = player;
        t.bellTop = bell.offset(2, 3, 2); // highest air cell, under the roof's middle
        t.boxMid = box.offset(2, 2, 2);
        helper.startSequence()
                // Long enough for the sweep to have seen every chunk about the player at noon.
                .thenExecuteAfter(60, () -> {
                    check(AirPockets.at(level, t.bellTop) == null, "a pocket before the surface rose");
                    level.setDayTime(MIDNIGHT);
                })
                .thenExecuteAfter(160, () -> atMidnight(t))
                .thenExecuteAfter(20, () -> inLateEvening(t))
                .thenExecuteAfter(20, () -> {
                    check(AirPockets.at(level, t.bellTop) == null, "the bell kept its pocket after the surface fell");
                    check(AirPockets.at(level, t.boxMid) == null, "the box kept its pocket after the surface fell");
                })
                .thenSucceed();
    }

    // A diving bell (3x3 room four high, open underneath) and a sealed 3x3x3 box, in stone.
    private static void buildBellAndBox(ServerLevel level, BlockPos bell, BlockPos box) {
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                for (int y = 0; y <= 4; y++) {
                    boolean wall = x == 0 || x == 4 || z == 0 || z == 4;
                    if (wall || y == 4) {
                        level.setBlock(bell.offset(x, y, z), Blocks.STONE.defaultBlockState(), 3);
                    }
                    if (wall || y == 0 || y == 4) {
                        level.setBlock(box.offset(x, y, z), Blocks.STONE.defaultBlockState(), 3);
                    }
                }
            }
        }
    }

    // The bell holds squeezed air above its lip, the box full sealed air; then part of the way back down.
    private static void atMidnight(Rooms t) {
        double surface = MurkField.openSurface(t.level);
        check(surface > t.yb + 4, "the midnight surface (" + surface + ") is not over the bell");

        AirBody p = AirPockets.at(t.level, t.bellTop);
        check(p != null, "no pocket in the diving bell");
        check(!p.sealed(), "the bell's pocket has no lip");
        check(Math.abs(p.lip() - t.yb) < 1.0e-6,
                "bell lip " + p.lip() + ", expected the bottom of its room " + t.yb);
        check(p.cells().size() == 36, "bell pocket holds " + p.cells().size() + " cells, not 36");
        check(p.line() > t.yb && p.line() < t.yb + 4,
                "bell air line " + p.line() + " not inside the room " + t.yb + ".." + (t.yb + 4));
        double full = p.fullness();
        double floor = AirPockets.MIN_VOLUME;
        check(full >= floor - 1.0e-6 && full < 1.0,
                "bell squeezed to " + full + ", expected below 1 and not under " + floor);
        Vec3 above = new Vec3(t.bellTop.getX() + 0.5, p.line() + 0.2, t.bellTop.getZ() + 0.5);
        Vec3 below = new Vec3(t.bellTop.getX() + 0.5, p.line() - 0.2, t.bellTop.getZ() + 0.5);
        check(AirPockets.isBreathable(t.level, above), "no air just over the bell's line");
        check(!AirPockets.isBreathable(t.level, below), "air just under the bell's line");

        AirBody q = AirPockets.at(t.level, t.boxMid);
        check(q != null, "no pocket in the sealed box (box chunk " + new net.minecraft.world.level.ChunkPos(t.boxMid)
                + ", player chunk " + t.player.chunkPosition() + ", simulation distance "
                + t.level.getServer().getPlayerList().getSimulationDistance() + ")");
        check(q.sealed(), "the sealed box's pocket has a lip");
        check(Math.abs(q.fullness() - 1.0) < 1.0e-6, "sealed box squeezed to " + q.fullness());

        t.level.getServer().sendSystemMessage(net.minecraft.network.chat.Component.literal(
                String.format("[AirPocketTests] surface %.2f; bell lip %.2f line %.3f air %.2f full %.3f;"
                        + " box line %.2f full %.3f", surface, p.lip(), p.line(), p.air(), full,
                        q.line(), q.fullness())));
        t.bellLine = p.line();
        t.bellFull = full;
        t.level.setDayTime(LATE_EVENING);
    }

    // Its lip still under, the squeezed air must not spread back out; then back to noon.
    private static void inLateEvening(Rooms t) {
        double surface = MurkField.openSurface(t.level);
        check(surface > t.yb && surface < t.bellLine + 6.0,
                "the evening surface (" + surface + ") is not between the bell's lip and its midnight depth");
        AirBody p = AirPockets.at(t.level, t.bellTop);
        check(p != null, "the bell lost its pocket with its lip still under");
        check(p.line() >= t.bellLine - 1.0e-6,
                "the bell's air spread back out as the surface fell: line " + t.bellLine + " -> " + p.line());
        check(p.fullness() <= t.bellFull + 1.0e-6,
                "the bell's air grew as the surface fell: " + t.bellFull + " -> " + p.fullness());
        t.level.setDayTime(NOON);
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
