package com.fogged.murk;

import com.fogged.Config;
import com.fogged.MurkConfig;
import com.fogged.Fogged;
import com.fogged.compat.BurntCompatibility;
import com.fogged.compat.SableCompatibility;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import com.fogged.registry.ModParticles;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;

import com.fogged.registry.ModTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.block.CropGrowEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * The under-fog scour: below the surface the murk snuffs fire, freezes lava, drowns torches and unmakes
 * farmland, plants and ground by config and datapacks. Terrain is scoured as sent, and later arrivals steam
 * for WORLD_CHANGE_DELAY before turning.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class FogScour {
    private FogScour() {}

    // The whole area around each player is swept once per this many ticks, one slice of its chunks
    // per tick, so the cost is spread out instead of spiking TPS.
    private static final int SCAN_PERIOD = 40;

    // Whether Sable (physics sub-levels) is present, so we also scour blocks riding ships/contraptions.
    private static final boolean SABLE = ModList.get().isLoaded("sable");

    // Blocks found by the sweep or an event and not yet turned: packed position -> ticks left. Per
    // level, dropped with it.
    private static final Map<ServerLevel, Long2IntOpenHashMap> pending = new WeakHashMap<>();

    // Whether the sweep stops on a state, by state id (0 unasked, 1 no, 2 yes): the tag chain was nearly all
    // the sweep's cost, so it is cached and cleared when config, datapacks or tags change.
    private static byte[] touchCache = new byte[0];
    private static List<? extends String> touchScoured;
    private static List<? extends String> touchTransforms;
    private static List<? extends String> touchDevices;
    private static boolean touchAllPlants;
    private static int touchDataVersion;
    private static int touchTagVersion;
    private static volatile int tagVersion;

    // Chunks already swept this tick, so players standing near each other do not each sweep the
    // chunks their squares share.
    private static final LongOpenHashSet sweptThisTick = new LongOpenHashSet();

    // A datapack reload can change what any tag holds, and with it every cached answer.
    @SubscribeEvent
    static void onTagsUpdated(TagsUpdatedEvent event) {
        tagVersion++;
    }

    @SubscribeEvent
    static void onLevelTick(LevelTickEvent.Post event) {
        if (!MurkConfig.ENABLE_WORLD_CHANGES.get()) {
            return;
        }
        if (!(event.getLevel() instanceof ServerLevel level) || !Config.dimensionEnabled(level)) {
            return;
        }
        tickPending(level);

        int phase = (int) (level.getGameTime() % SCAN_PERIOD);
        int top = MurkField.activeTopBlock(level);
        net.minecraft.server.players.PlayerList players = level.getServer().getPlayerList();
        int radius = players.getSimulationDistance();
        int side = 2 * radius + 1;
        sweptThisTick.clear();
        for (ServerPlayer player : level.players()) {
            ChunkPos at = player.chunkPosition();
            // Every chunk of the square gets an index; this tick takes every SCAN_PERIOD-th of them.
            for (int i = phase; i < side * side; i += SCAN_PERIOD) {
                int cx = at.x - radius + i % side;
                int cz = at.z - radius + i / side;
                if (sweptThisTick.add(ChunkPos.asLong(cx, cz))) {
                    scanChunk(level, cx, cz, top, false);
                }
            }
        }

        // Same scour for blocks riding Sable sub-levels (ships / contraptions) under the plane. Run once
        // per sweep to keep it cheap.
        if (SABLE && phase == 0) {
            double activeSurfaceY = MurkField.openSurface(level) - MurkConfig.WORLD_CHANGE_SKIP.getAsInt();
            SableCompatibility.rotSubLevels(level, activeSurfaceY, FogScour::rot);
        }
    }

    /**
     * Scours a chunk's band when it is sent to a player, so terrain arrives scoured, after generation to
     * avoid reentrant edits; the periodic sweep keeps it so.
     */
    @SubscribeEvent
    static void onChunkWatch(ChunkWatchEvent.Sent event) {
        if (!MurkConfig.ENABLE_WORLD_CHANGES.get()) {
            return;
        }
        ServerLevel level = event.getLevel();
        if (!Config.dimensionEnabled(level)) {
            return;
        }
        scanChunk(level, event.getPos().x, event.getPos().z, MurkField.activeTopBlock(level), true);
    }

    // Something set down under the murk is noticed on the spot rather than on the sweep's next pass.
    @SubscribeEvent
    static void onPlace(BlockEvent.EntityPlaceEvent event) {
        notice(event.getLevel(), event.getPos(), event.getPlacedBlock());
    }

    @SubscribeEvent
    static void onGrow(CropGrowEvent.Post event) {
        notice(event.getLevel(), event.getPos(), event.getState());
    }

    private static void notice(LevelAccessor accessor, BlockPos pos, BlockState state) {
        if (!(accessor instanceof ServerLevel level) || !MurkConfig.ENABLE_WORLD_CHANGES.get()
                || !Config.dimensionEnabled(level)) {
            return;
        }
        // Where it floats: a ship's block sits at its plot's height, far over any surface.
        if (PlaneSensor.worldY(level, pos) - 0.5 > MurkField.activeTopBlock(level)) {
            return;
        }
        if (MurkConfig.ENABLE_EXTINGUISH.get() && extinguishable(state)) {
            extinguish(level, pos, state);
        } else if (wantsSlow(level, pos, state)) {
            schedule(level, pos);
        }
    }

    // Walks the band by section, skipping one whose palette holds nothing the murk acts on; at once, or only
    // marking for the slow path.
    private static void scanChunk(ServerLevel level, int cx, int cz, int top, boolean immediate) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
        if (chunk == null) {
            return;
        }
        if (top < chunk.getMinBuildHeight()) {
            return;
        }
        boolean extinguish = MurkConfig.ENABLE_EXTINGUISH.get();
        ensureTouchCache();
        LevelChunkSection[] sections = chunk.getSections();
        int topIndex = Math.min(chunk.getSectionIndex(top), sections.length - 1);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int index = topIndex; index >= 0; index--) {
            LevelChunkSection section = sections[index];
            if (section.hasOnlyAir() || !section.maybeHas(FogScour::touches)) {
                continue;
            }
            int y0 = chunk.getSectionYFromSectionIndex(index) << 4;
            int yMax = Math.min(15, top - y0);
            for (int y = yMax; y >= 0; y--) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        BlockState state = section.getBlockState(x, y, z);
                        if (!touches(state)) {
                            continue;
                        }
                        pos.set((cx << 4) + x, y0 + y, (cz << 4) + z);
                        if (immediate) {
                            rot(level, pos);
                        } else if (extinguish && extinguishable(state)) {
                            extinguish(level, pos, state);
                        } else if (wantsSlow(level, pos, state)) {
                            schedule(level, pos);
                        }
                    }
                }
            }
        }
    }

    // Count the marked blocks down, steaming them meanwhile, and turn each when its time is up. One
    // that has changed into something the murk has no word for in the meantime is let go.
    private static void tickPending(ServerLevel level) {
        assert level != null : "pending without a level";
        Long2IntOpenHashMap marks = pending.get(level);
        if (marks == null || marks.isEmpty()) {
            return;
        }
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        ParticleOptions steam = steam();
        RandomSource rand = level.random;
        ObjectIterator<Long2IntMap.Entry> it = marks.long2IntEntrySet().fastIterator();
        while (it.hasNext()) {
            Long2IntMap.Entry entry = it.next();
            pos.set(entry.getLongKey());
            if (!level.isLoaded(pos)) {
                it.remove();
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (!wantsSlow(level, pos, state) || !MurkField.works(level, pos)) {
                it.remove();
                continue;
            }
            int left = entry.getIntValue() - 1;
            if (left > 0) {
                entry.setValue(left);
                steamSides(level, pos, steam, rand);
                continue;
            }
            it.remove();
            rot(level, pos);
        }
    }

    private static void schedule(ServerLevel level, BlockPos pos) {
        if (!MurkField.works(level, pos)) {
            return; // nothing in breathable air is ever marked, so nothing there steams either
        }
        int delay = MurkConfig.WORLD_CHANGE_DELAY.getAsInt() * 20;
        if (delay <= 0) {
            rot(level, pos);
            return;
        }
        pending.computeIfAbsent(level, l -> new Long2IntOpenHashMap()).putIfAbsent(pos.asLong(), delay);
    }

    /** The murk's steam: the nozzle filter's puff in the foam colour (see NozzleFilterBlockEntity). */
    static ParticleOptions steam() {
        float[] c = Config.foamColor();
        return ColorParticleOption.create(ModParticles.PUFF.get(), c[0], c[1], c[2]);
    }

    // A wisp off one side of the block, drifting up along its face.
    private static void steamSides(ServerLevel level, BlockPos pos, ParticleOptions steam, RandomSource rand) {
        if (rand.nextInt(2) != 0) {
            return; // sparse, as the filter's own emission is
        }
        Direction side = Direction.from2DDataValue(rand.nextInt(4));
        double along = rand.nextDouble();
        double x = pos.getX() + 0.5 + side.getStepX() * 0.55 + side.getStepZ() * (along - 0.5);
        double z = pos.getZ() + 0.5 + side.getStepZ() * 0.55 + side.getStepX() * (along - 0.5);
        double y = pos.getY() + rand.nextDouble();
        level.sendParticles(steam, x, y, z, 0, 0.0, 0.04 + rand.nextDouble() * 0.03, 0.0, 1.0);
    }

    // mayTouch, remembered per state. Only valid after ensureTouchCache in the same tick.
    private static boolean touches(BlockState state) {
        assert state != null : "touch test of no state";
        int id = Block.BLOCK_STATE_REGISTRY.getId(state);
        if (id < 0 || id >= touchCache.length) {
            return mayTouch(state); // a state the registry did not know when the cache was sized
        }
        byte known = touchCache[id];
        if (known == 0) {
            known = mayTouch(state) ? (byte) 2 : (byte) 1;
            touchCache[id] = known;
        }
        return known == 2;
    }

    // Forget every remembered answer when something it was worked out from has changed. The config's
    // lists are replaced wholesale on a reload, so comparing them by identity is enough.
    private static void ensureTouchCache() {
        assert MurkConfig.SCOURED_BLOCKS.get() != null : "no scoured list";
        List<? extends String> scoured = MurkConfig.SCOURED_BLOCKS.get();
        List<? extends String> transforms = MurkConfig.TRANSFORMS.get();
        List<? extends String> devices = MurkConfig.SNUFFED_DEVICES.get();
        boolean allPlants = MurkConfig.SCOUR_ALL_PLANTS.getAsBoolean();
        int dataVersion = ScourRules.dataVersion();
        int tags = tagVersion;
        int size = Block.BLOCK_STATE_REGISTRY.size();
        if (touchCache.length == size && scoured == touchScoured && transforms == touchTransforms
                && devices == touchDevices && allPlants == touchAllPlants
                && dataVersion == touchDataVersion && tags == touchTagVersion) {
            return;
        }
        touchCache = new byte[size];
        touchScoured = scoured;
        touchTransforms = transforms;
        touchDevices = devices;
        touchAllPlants = allPlants;
        touchDataVersion = dataVersion;
        touchTagVersion = tags;
    }

    // Everything the sweep ever stops on: what the config names, and the built-in fire and farmland.
    private static boolean mayTouch(BlockState state) {
        return ScourRules.mayTouch(state) || extinguishable(state)
                || (state.is(Blocks.FARMLAND) && !ScourRules.immune(state));
    }

    // What takes the slow path: a transform, a scoured block, or farmland. Fire is not slow.
    private static boolean wantsSlow(Level level, BlockPos pos, BlockState state) {
        return ScourRules.wants(level, pos, state)
                || (MurkConfig.ENABLE_SCOUR.get() && state.is(Blocks.FARMLAND) && !ScourRules.immune(state));
    }

    // What the murk puts out is a datapack matter now (#fogged:doused, #fogged:knocked_down), bar the
    // lava, whose result depends on whether it is a source block.
    private static boolean extinguishable(BlockState state) {
        return state.is(ModTags.DOUSED) || state.is(ModTags.KNOCKED_DOWN) || state.is(Blocks.LAVA)
                || FogSnuff.isDevice(state) || BurntCompatibility.isBurning(state);
    }

    /** Apply the under-fog scour to one block: the config's rules first, then fire, lava, farmland. */
    private static void rot(Level level, BlockPos pos) {
        if (!MurkField.works(level, pos)) {
            return; // over the dead zone, or breathable air: the murk has no hold on what stands in it
        }
        BlockState state = level.getBlockState(pos);

        // The config's rules first: they are where the vegetation and the ground it grows in are
        // decided, and an entry there overrides what the murk would otherwise do to that block.
        if (ScourRules.apply(level, pos, state)) {
            return;
        }

        if (MurkConfig.ENABLE_EXTINGUISH.get()) {
            if (extinguish(level, pos, state)) {
                return;
            }
        }
        if (MurkConfig.ENABLE_SCOUR.get() && state.is(Blocks.FARMLAND) && !ScourRules.immune(state)) {
            level.setBlock(pos, Blocks.DIRT.defaultBlockState(), Block.UPDATE_ALL);
            BlockPos above = pos.above();
            BlockState planted = level.getBlockState(above);
            if (isFarmPlant(planted) && !ScourRules.immune(planted)) {
                level.destroyBlock(above, false); // remove whatever was planted on it
            }
        }
    }

    // Everything the murk puts out: loose fire, lava, torches and the configured devices. Returns true
    // when this block was one of them and is dealt with.
    private static boolean extinguish(Level level, BlockPos pos, BlockState state) {
        if (!MurkField.works(level, pos)) {
            return false; // a fire inside a filter's sphere burns as one above the surface does
        }
        if (state.is(ModTags.DOUSED)) {
            level.removeBlock(pos, false);
            return true;
        }
        if (state.is(Blocks.LAVA)) {
            BlockState frozen = state.getFluidState().isSource()
                    ? Blocks.OBSIDIAN.defaultBlockState()
                    : Blocks.COBBLESTONE.defaultBlockState();
            level.setBlock(pos, frozen, Block.UPDATE_ALL);
            level.levelEvent(1501, pos, 0); // lava-extinguish fizz
            return true;
        }
        if (state.is(ModTags.KNOCKED_DOWN)) {
            level.destroyBlock(pos, true);
            return true;
        }
        // Fire-burning devices (furnaces, campfires, burners, engines) are drowned rather than broken.
        if (FogSnuff.isDevice(state)) {
            FogSnuff.snuff(level, pos, state);
            return true;
        }
        // Burnt's flames and whatever it has burning, put out its own way (see BurntCompatibility).
        if (BurntCompatibility.isBurning(state)) {
            BurntCompatibility.extinguish(level, pos, state);
            return true;
        }
        return false;
    }

    // The small plants a farm grows, kept only for the farmland rule above -- what the murk wilts in
    // general is scouredBlocks now, and it runs before any of this.
    private static boolean isPlant(BlockState state) {
        return state.is(BlockTags.FLOWERS)
                || state.is(Blocks.SHORT_GRASS)
                || state.is(Blocks.TALL_GRASS)
                || state.is(Blocks.FERN)
                || state.is(Blocks.LARGE_FERN)
                || state.is(Blocks.SWEET_BERRY_BUSH);
    }

    // Anything growing on tilled soil: crops, stems and other small plants/bushes.
    private static boolean isFarmPlant(BlockState state) {
        return state.getBlock() instanceof CropBlock
                || state.getBlock() instanceof StemBlock
                || state.getBlock() instanceof BushBlock
                || isPlant(state);
    }
}
