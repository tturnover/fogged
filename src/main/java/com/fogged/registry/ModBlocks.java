package com.fogged.registry;

import java.util.function.Function;
import java.util.function.Supplier;

import com.fogged.Fogged;
import com.fogged.block.AirCompressorBlock;
import com.fogged.block.AirCompressorIntakeBlock;
import com.fogged.block.AirDuctBlock;
import com.fogged.block.FogClearingBlock;
import com.fogged.block.FogDepthBlock;
import com.fogged.block.FogDetectorBlock;
import com.fogged.block.MarkerBlockItem;
import com.fogged.block.FogDetectorExtensionBlock;
import com.fogged.block.NozzleFilterBlock;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Every block in the mod, each declared by one register call that adds its block item; datagen iterates
 * BLOCKS for blockstates, models, loot and lang.
 */
public final class ModBlocks {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(Fogged.MODID);

    // --- Blocks -------------------------------------------------------------
    // Add new blocks below. One line each; datagen produces everything else.

    public static final DeferredBlock<FogDetectorBlock> FOG_DETECTOR =
            register("fog_detector", FogDetectorBlock::new, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.ICE)
                    .strength(2.0F)
                    .sound(SoundType.WOOD)
                    .lightLevel(state -> state.getValue(FogDetectorBlock.LIT) ? 7 : 0) // bulb glows when detecting
                    .noOcclusion());

    // No BlockItem: the extension is not obtainable; it is placed by interacting with a detector.
    public static final DeferredBlock<FogDetectorExtensionBlock> FOG_DETECTOR_EXTENSION =
            registerNoItem("fog_detector_extension", FogDetectorExtensionBlock::new, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.ICE)
                    .strength(2.0F)
                    .sound(SoundType.WOOD)
                    .noOcclusion());

    // Nozzle filter: a create:nozzle turned by clicking it with wool, never an item. A fan's suction opens a
    // breathing sphere; too much airflow reverts it (NozzleFilterBlockEntity).
    public static final DeferredBlock<NozzleFilterBlock> NOZZLE_FILTER =
            registerNoItem("nozzle_filter", NozzleFilterBlock::new, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(2.0F)
                    .sound(SoundType.NETHERITE_BLOCK)
                    .noOcclusion());

    // Air compressor: set in a room's wall it pumps air in, on FE or a Create shaft; same-facing neighbours
    // join into 2x2 and 3x3 units.
    public static final DeferredBlock<AirCompressorBlock> AIR_COMPRESSOR =
            register("air_compressor", AirCompressorBlock::new, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(3.5F, 6.0F)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.METAL)
                    .pushReaction(PushReaction.BLOCK));

    // Air intake: where a compressor draws air, right behind it or at the end of a duct; out of the murk, or
    // with a wool filter.
    public static final DeferredBlock<AirCompressorIntakeBlock> AIR_COMPRESSOR_INTAKE =
            register("air_compressor_intake", AirCompressorIntakeBlock::new, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(3.5F, 6.0F)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.METAL)
                    .pushReaction(PushReaction.BLOCK)
                    .noOcclusion());

    // Air duct: carries a compressor's air to vent from the network's dead ends, joining like a Create fluid
    // pipe.
    public static final DeferredBlock<AirDuctBlock> AIR_DUCT =
            register("air_duct", AirDuctBlock::new, BlockBehaviour.Properties.of()
                    .mapColor(MapColor.METAL)
                    .strength(2.5F, 6.0F)
                    .requiresCorrectToolForDrops()
                    .sound(SoundType.METAL)
                    .noOcclusion()); // a tube, not a cube: neighbours must still draw their faces

    // Fog clearer: an invisible marker like the light block holding a well open in the murk round its column,
    // radius 4..128 by clicking; a depth marker under it sets the floor.
    public static final DeferredBlock<FogClearingBlock> FOG_CLEARING =
            registerMarker("fog_clearing", FogClearingBlock::new);
    public static final DeferredBlock<FogDepthBlock> FOG_DEPTH =
            registerMarker("fog_depth", FogDepthBlock::new);

    // ------------------------------------------------------------------------

    // As vanilla's light block: in place of air, unbreakable but by a creative player, dropping nothing.
    private static <T extends Block> DeferredBlock<T> registerMarker(String name, Function<BlockBehaviour.Properties, T> factory) {
        DeferredBlock<T> block = BLOCKS.registerBlock(name, factory, BlockBehaviour.Properties.of()
                .replaceable()
                .strength(-1.0F, 3600000.8F)
                .mapColor(MapColor.NONE)
                .noLootTable()
                .noOcclusion()
                .noCollission());
        ModItems.ITEMS.registerItem(name, props -> new MarkerBlockItem(block.get(), props), new Item.Properties());
        return block;
    }

    /**
     * Registers a block and its matching simple {@link BlockItem} in one call.
     *
     * @param name     registry path, e.g. {@code "fog_glass"}
     * @param factory  block constructor, usually {@code Block::new}
     * @param props    block behaviour/properties
     */
    public static <T extends Block> DeferredBlock<T> register(
            String name, Function<BlockBehaviour.Properties, T> factory, BlockBehaviour.Properties props) {
        DeferredBlock<T> block = BLOCKS.registerBlock(name, factory, props);
        registerBlockItem(name, block);
        return block;
    }

    /** Registers a block with no {@link BlockItem} (not obtainable as a held item). */
    public static <T extends Block> DeferredBlock<T> registerNoItem(
            String name, Function<BlockBehaviour.Properties, T> factory, BlockBehaviour.Properties props) {
        return BLOCKS.registerBlock(name, factory, props);
    }

    private static <T extends Block> void registerBlockItem(String name, Supplier<T> block) {
        ModItems.ITEMS.registerItem(name, props -> new BlockItem(block.get(), props), new Item.Properties());
    }

    public static void register(IEventBus modEventBus) {
        BLOCKS.register(modEventBus);
    }

    private ModBlocks() {}
}
