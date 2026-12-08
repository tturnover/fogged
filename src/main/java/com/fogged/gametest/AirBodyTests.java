package com.fogged.gametest;

import com.fogged.murk.MurkField;

import com.fogged.air.AirPockets;
import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.block.AirCompressorBlock;
import com.fogged.block.AirCompressorBlockEntity;
import com.fogged.block.AirCompressorCore;
import com.fogged.block.AirCompressorIntakeBlock;
import com.fogged.registry.ModBlocks;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * A compressor's room as an air body ({@link AirPockets}), on the real server tick. A 3x3x3 stone room
 * under the noon surface, an FE compressor in its roof blowing down, its intake on top drawing over the
 * surface. It fills; it keeps its air with the power cut; a door opened at its floor lets the air out
 * slowly, down to the door's top, and pumping cannot push it lower; shut again, it is pumped full; a hole
 * in its roof lets all of it out, slowly. Run with {@code ./gradlew runGameTestServer}.
 */
@GameTestHolder(Fogged.MODID)
@PrefixGameTestTemplate(false)
public final class AirBodyTests {

    private AirBodyTests() {}

    private static final long NOON = 6000L;

    @GameTest(template = "empty", timeoutTicks = 1200, batch = "air_bodies")
    public static void compressorRoomFillsKeepsAndLeaks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        if (!Config.dimensionEnabled(level)) {
            helper.fail("the murk is off in the test world's dimension");
            return;
        }
        level.setDayTime(NOON);
        double surface = MurkField.openSurface(level);
        BlockPos base = helper.absolutePos(BlockPos.ZERO);
        int roof = Mth.floor(surface) - 1; // the roof just under the surface, the intake's mouth over it
        BlockPos o = new BlockPos(base.getX() + 4, roof - 4, base.getZ() + 4); // the shell's corner

        // Spreading along the murk's surface to tell the murk outside from a shaft's needs the chunks
        // round about loaded.
        java.util.List<ChunkPos> forced = new java.util.ArrayList<>();
        for (int cx = (o.getX() - 40) >> 4; cx <= (o.getX() + 40) >> 4; cx++) {
            for (int cz = (o.getZ() - 40) >> 4; cz <= (o.getZ() + 40) >> 4; cz++) {
                level.setChunkForced(cx, cz, true);
                forced.add(new ChunkPos(cx, cz));
            }
        }
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = -3; x <= 7; x++) {
            for (int z = -3; z <= 7; z++) {
                for (int y = -1; y <= 8; y++) {
                    BlockState b = Blocks.AIR.defaultBlockState();
                    boolean shell = x >= 0 && x <= 4 && z >= 0 && z <= 4 && y >= 0 && y <= 4;
                    boolean inside = x >= 1 && x <= 3 && z >= 1 && z <= 3 && y >= 1 && y <= 3;
                    if (shell && !inside) {
                        b = Blocks.STONE.defaultBlockState();
                    }
                    level.setBlock(at.set(o.getX() + x, o.getY() + y, o.getZ() + z), b, 3);
                }
            }
        }
        BlockPos compressor = o.offset(2, 4, 2);
        level.setBlock(compressor, ModBlocks.AIR_COMPRESSOR.get().defaultBlockState()
                .setValue(AirCompressorBlock.FACING, Direction.DOWN), 3);
        level.setBlock(compressor.above(), ModBlocks.AIR_COMPRESSOR_INTAKE.get().defaultBlockState()
                .setValue(AirCompressorIntakeBlock.FACING, Direction.DOWN), 3);

        // FE in through a side, every tick, while it is on.
        boolean[] powered = { true };
        helper.onEachTick(() -> {
            if (powered[0] && level.getBlockEntity(compressor) instanceof AirCompressorBlockEntity be) {
                be.energyStorage(Direction.EAST).receiveEnergy(1000, false);
            }
        });

        BlockPos top = o.offset(2, 3, 2);    // the top middle of the room, right under the outlet
        BlockPos door = o.offset(0, 1, 2);   // a block of wall at the floor
        BlockPos hole = o.offset(1, 4, 1);   // a block of roof
        int lip = roof - 2;                  // the top of the door: the bottom of the air it keeps
        double[] held = new double[1];

        helper.startSequence()
                .thenExecuteAfter(80, () -> {
                    AirPockets.Pocket p = AirPockets.at(level, top);
                    check(p != null, "no air body in the room (compressor " + state(level, compressor) + ")");
                    check(p.sealed(), "the room's body has a lip: " + p.lip());
                    check(p.cells().size() == 27, "the room's body holds " + p.cells().size() + " cells, not 27");
                    check(p.fullness() > 0.999, "the room filled only to " + p.fullness());
                    check(AirPockets.isBreathable(level, Vec3.atCenterOf(o.offset(2, 1, 2))), "no air at the room's floor");
                    check(state(level, compressor) == AirCompressorCore.State.SEALED,
                            "a full room's compressor says " + state(level, compressor));
                    held[0] = p.air();
                    powered[0] = false;
                })
                .thenExecuteAfter(200, () -> {
                    AirPockets.Pocket p = AirPockets.at(level, top);
                    check(p != null, "the room lost its body with the power cut");
                    check(Math.abs(p.air() - held[0]) < 1.0e-6, "the room's air went from " + held[0] + " to "
                            + p.air() + " with the power cut");
                    check(state(level, compressor) == AirCompressorCore.State.OFF,
                            "an unpowered compressor says " + state(level, compressor));
                    level.setBlock(door, Blocks.AIR.defaultBlockState(), 3);
                    powered[0] = true;
                })
                .thenExecuteAfter(10, () -> {
                    AirPockets.Pocket p = AirPockets.at(level, top);
                    check(p != null, "a door at the floor let all the air out at once");
                    check(p.leaking(), "the air under the door's top is not going out");
                    check(Math.abs(p.lip() - lip) < 1.0e-6, "lip " + p.lip() + ", expected the door's top " + lip);
                    check(p.air() < held[0] && p.air() > held[0] - 9.0, "half a second after the door opened the air is "
                            + p.air() + " of " + held[0] + ": it should be going, a little at a time");
                    check(state(level, compressor) == AirCompressorCore.State.LEAK,
                            "a leaking room's compressor says " + state(level, compressor));
                })
                .thenExecuteAfter(100, () -> {
                    AirPockets.Pocket p = AirPockets.at(level, top);
                    check(p != null, "the air over the door's top went too");
                    check(!p.leaking(), "the air is still going out with its line at " + p.line());
                    check(p.cells().size() == 18, "the room's body holds " + p.cells().size()
                            + " cells with the door open, not the 18 over its top");
                    check(Math.abs(p.line() - lip) < 1.0e-6, "the line is at " + p.line() + ", not the door's top " + lip);
                    check(AirPockets.at(level, o.offset(2, 1, 2)) == null, "the floor under the door's top kept its air");
                    check(state(level, compressor) == AirCompressorCore.State.SEALED,
                            "a compressor that cannot push the air below a door says " + state(level, compressor));
                    level.setBlock(door, Blocks.STONE.defaultBlockState(), 3);
                })
                .thenExecuteAfter(80, () -> {
                    AirPockets.Pocket p = AirPockets.at(level, top);
                    check(p != null && p.sealed(), "the door shut did not seal the room again: "
                            + (p == null ? "no body" : "id " + p.id() + ", " + p.cells().size() + " cells, lip " + p.lip()
                                    + ", line " + p.line() + ", air " + p.air() + ", drains " + p.drains())
                            + "; compressor " + state(level, compressor)
                            + "; at the floor " + AirPockets.at(level, o.offset(2, 1, 2)));
                    check(p.cells().size() == 27, "the room shut holds " + p.cells().size() + " cells, not 27");
                    check(p.fullness() > 0.999, "the room shut was pumped up only to " + p.fullness());
                    held[0] = p.air();
                    level.setBlock(hole, Blocks.AIR.defaultBlockState(), 3);
                })
                .thenExecuteAfter(10, () -> {
                    AirPockets.Pocket p = AirPockets.at(level, top);
                    check(p != null, "a hole in the roof let all the air out at once");
                    check(p.drains(), "a room with a hole in its roof keeps its air");
                    check(p.air() < held[0], "the air is not going out of the hole in the roof");
                })
                .thenExecuteAfter(240, () -> {
                    check(AirPockets.at(level, top) == null, "the room kept air with a hole in its roof");
                    for (ChunkPos c : forced) {
                        level.setChunkForced(c.x, c.z, false);
                    }
                })
                .thenSucceed();
    }

    private static AirCompressorCore.State state(ServerLevel level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof AirCompressorBlockEntity be ? be.core().state() : null;
    }

    private static void check(boolean ok, String failure) {
        if (!ok) {
            throw new GameTestAssertException(failure);
        }
    }
}
