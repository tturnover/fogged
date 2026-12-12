package com.fogged.registry;

import com.fogged.Fogged;

import net.minecraft.world.item.CreativeModeTabs;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;

/**
 * Puts fogged's items in vanilla's creative tabs where their kind lives (the detector with redstone), not a
 * tab of its own. The extension and nozzle filter have no items.
 */
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class ModCreativeTabs {

    @SubscribeEvent
    static void onBuildTabContents(BuildCreativeModeTabContentsEvent event) {
        assert event != null : "no event";
        assert event.getTabKey() != null : "a tab with no key";
        if (event.getTabKey() == CreativeModeTabs.REDSTONE_BLOCKS) {
            event.accept(ModBlocks.FOG_DETECTOR.get());
            event.accept(ModBlocks.AIR_COMPRESSOR.get());
            event.accept(ModBlocks.AIR_COMPRESSOR_INTAKE.get());
            event.accept(ModBlocks.AIR_DUCT.get());
        } else if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            // Markers, as vanilla's light block is -- but out where they can be found without operator
            // tools switched on.
            event.accept(ModBlocks.FOG_CLEARING.get());
            event.accept(ModBlocks.FOG_DEPTH.get());
            event.accept(ModItems.ZONE_WAND.get());
        } else if (event.getTabKey() == CreativeModeTabs.COMBAT) {
            event.accept(ModItems.FOG_WALKER.get()); // armour, with the rest of it
        }
    }

    private ModCreativeTabs() {}
}
