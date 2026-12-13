package com.fogged.client;

import com.fogged.AirConfig;
import com.fogged.Fogged;

import com.fogged.registry.ModBlocks;
import com.fogged.registry.ModDataComponents;

import java.util.List;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

/**
 * Tooltip additions in FoggedTooltip's format: the wool conversion note under Create's nozzle (matched by id,
 * so silent without Create) and the fog detector's section.
 */
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class FoggedTooltips {

    private static final boolean CREATE = net.neoforged.fml.ModList.get().isLoaded("create");

    private static final ResourceLocation CREATE_NOZZLE =
            ResourceLocation.fromNamespaceAndPath("create", "nozzle");

    // LOWEST so we run after Create's own tooltip modifier (it also uses ItemTooltipEvent); by then the
    // full tooltip -- summary, Ponder hint, advanced lines -- exists, so we can slot in above the Ponder.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    static void onTooltip(ItemTooltipEvent event) {
        assert event != null : "no event";
        assert event.getToolTip() != null : "no tooltip list";
        ItemStack stack = event.getItemStack();
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        int polluted = stack.getOrDefault(ModDataComponents.POLLUTION.get(), 0);
        if (polluted > 0) {
            addFilterLines(event, stack, id, polluted);
            return;
        }

        if (CREATE_NOZZLE.equals(id)) {
            // Under Create's own summary and sections, as one more of them.
            FoggedTooltip.appendShiftSections(event.getToolTip(), id, true, null,
                    "fogged.tooltip.nozzle.condition1", "fogged.tooltip.nozzle.behaviour1");
        } else if (stack.is(ModBlocks.FOG_DETECTOR.get().asItem())) {
            FoggedTooltip.appendShiftSections(event.getToolTip(), id, false, "fogged.tooltip.fog_detector.summary",
                    "fogged.tooltip.fog_detector.condition1", "fogged.tooltip.fog_detector.behaviour1",
                    "fogged.tooltip.fog_detector.condition2", "fogged.tooltip.fog_detector.behaviour2");
        } else if (stack.is(ModBlocks.AIR_COMPRESSOR.get().asItem())) {
            compressorLines(event.getToolTip(), id);
        } else if (stack.is(ModBlocks.AIR_COMPRESSOR_INTAKE.get().asItem())) {
            FoggedTooltip.appendShiftSections(event.getToolTip(), id, false, "fogged.tooltip.air_intake.summary",
                    "fogged.tooltip.air_intake.condition1", "fogged.tooltip.air_intake.behaviour1",
                    "fogged.tooltip.air_intake.condition2", "fogged.tooltip.air_intake.behaviour2");
        } else if (stack.is(ModBlocks.AIR_DUCT.get().asItem())) {
            FoggedTooltip.appendShiftSections(event.getToolTip(), id, false, "fogged.tooltip.air_duct.summary");
        } else if (stack.is(com.fogged.registry.ModItems.FOG_WALKER.get())) {
            FoggedTooltip.appendShiftSections(event.getToolTip(), id, false, "fogged.tooltip.fog_walker.summary",
                    "fogged.tooltip.fog_walker.condition1", "fogged.tooltip.fog_walker.behaviour1",
                    "fogged.tooltip.fog_walker.condition2", "fogged.tooltip.fog_walker.behaviour2");
        }
    }

    private FoggedTooltips() {}

    // A polluted filter: named so, the murk it holds (advanced tooltips only, as vanilla shows durability), and how to wash it.
    private static void addFilterLines(ItemTooltipEvent event, ItemStack stack, ResourceLocation id, int polluted) {
        assert polluted > 0 && polluted <= ModDataComponents.MAX_POLLUTION : "pollution step " + polluted;
        List<Component> lines = event.getToolTip();
        if (!lines.isEmpty()) {
            lines.set(0, Component.translatable("fogged.tooltip.filter.polluted_name", lines.get(0)));
        }
        int capacity = AirConfig.filterCapacity(stack);
        if (event.getFlags().isAdvanced() && capacity > 0) {
            int held = Math.round((float) polluted / ModDataComponents.MAX_POLLUTION * capacity);
            lines.add(idLine(lines, id), Component.translatable("fogged.tooltip.filter.polluted", held, capacity));
        }
        boolean ownPrompt = FoggedTooltip.hasShiftHint(lines); // Create's filter: its own summary stays
        String summary = ownPrompt ? null : "fogged.tooltip.filter.summary";
        if (CREATE) { // the fan only washes with Create there
            FoggedTooltip.appendShiftSections(lines, id, ownPrompt, summary,
                    "fogged.tooltip.filter.condition1", "fogged.tooltip.filter.behaviour1",
                    "fogged.tooltip.filter.condition2", "fogged.tooltip.filter.behaviour2");
        } else {
            FoggedTooltip.appendShiftSections(lines, id, ownPrompt, summary,
                    "fogged.tooltip.filter.condition1", "fogged.tooltip.filter.behaviour1");
        }
    }

    // The compressor; its wrench section only where Create's wrench is.
    private static void compressorLines(List<Component> lines, ResourceLocation id) {
        assert lines != null && id != null : "no tooltip";
        if (CREATE) {
            FoggedTooltip.appendShiftSections(lines, id, false, "fogged.tooltip.air_compressor.summary",
                    "fogged.tooltip.air_compressor.condition1", "fogged.tooltip.air_compressor.behaviour1",
                    "fogged.tooltip.air_compressor.condition2", "fogged.tooltip.air_compressor.behaviour2",
                    "fogged.tooltip.air_compressor.condition3", "fogged.tooltip.air_compressor.behaviour3");
        } else {
            FoggedTooltip.appendShiftSections(lines, id, false, "fogged.tooltip.air_compressor.summary",
                    "fogged.tooltip.air_compressor.condition1", "fogged.tooltip.air_compressor.behaviour1",
                    "fogged.tooltip.air_compressor.condition2", "fogged.tooltip.air_compressor.behaviour2");
        }
    }

    // Where vanilla's advanced registry-id line is, else the end: durability sits just above it.
    private static int idLine(List<Component> lines, ResourceLocation id) {
        assert lines != null && id != null : "no tooltip to search";
        String text = id.toString();
        for (int i = 1; i < lines.size(); i++) {
            if (lines.get(i).getString().equals(text)) {
                return i;
            }
        }
        return lines.size();
    }
}
