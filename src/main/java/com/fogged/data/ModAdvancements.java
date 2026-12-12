package com.fogged.data;

import com.fogged.Fogged;
import com.fogged.guide.MetTrigger;
import com.fogged.guide.MetTrigger.Mechanic;
import com.fogged.registry.ModBlocks;
import com.fogged.registry.ModItems;

import java.util.function.Consumer;

import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.advancements.critereon.ItemUsedOnLocationTrigger;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;
import net.neoforged.neoforge.common.data.AdvancementProvider;
import net.neoforged.neoforge.common.data.ExistingFileHelper;

/**
 * The guiding advancements: one per mechanic, granted when the player first meets it, its description
 * saying what to try next (Game design rule 9). Titles and descriptions are in the language providers.
 */
public final class ModAdvancements implements AdvancementProvider.AdvancementGenerator {
    private static final ResourceLocation BACKGROUND =
            ResourceLocation.withDefaultNamespace("textures/block/tuff.png");

    @Override
    public void generate(HolderLookup.Provider registries, Consumer<AdvancementHolder> saver, ExistingFileHelper files) {
        assert registries != null && saver != null : "nowhere to save advancements";
        AdvancementHolder root = Advancement.Builder.advancement()
                .display(ModItems.FOG_WALKER.get(), title("root"), description("root"), BACKGROUND,
                        AdvancementType.TASK, true, false, false)
                .addCriterion("met", MetTrigger.met(Mechanic.BREATHE_MURK))
                .save(saver, id("root"));
        AdvancementHolder filtered = child(saver, root, "filtered", Items.WHITE_WOOL,
                Advancement.Builder.advancement().addCriterion("met", MetTrigger.met(Mechanic.FILTERED)));
        child(saver, filtered, "clogged", Items.GRAY_WOOL,
                Advancement.Builder.advancement().addCriterion("met", MetTrigger.met(Mechanic.CLOGGED)));
        child(saver, root, "air_below", ModBlocks.AIR_COMPRESSOR.get(),
                Advancement.Builder.advancement().addCriterion("met", MetTrigger.met(Mechanic.AIR_BELOW)));
        child(saver, root, "scoured", Items.DEAD_BUSH,
                Advancement.Builder.advancement().addCriterion("met", MetTrigger.met(Mechanic.SCOURED)));
        child(saver, root, "fog_detector", ModBlocks.FOG_DETECTOR.get(), Advancement.Builder.advancement()
                .addCriterion("placed", ItemUsedOnLocationTrigger.TriggerInstance.placedBlock(ModBlocks.FOG_DETECTOR.get())));
    }

    private static AdvancementHolder child(Consumer<AdvancementHolder> saver, AdvancementHolder parent, String name,
            ItemLike icon, Advancement.Builder builder) {
        assert parent != null && name != null && icon != null : "an advancement without its place";
        builder.parent(parent)
                .display(new ItemStack(icon), title(name), description(name), null, AdvancementType.TASK, true, false, false);
        return builder.save(saver, id(name));
    }

    private static Component title(String name) {
        return Component.translatable("advancements.fogged." + name + ".title");
    }

    private static Component description(String name) {
        return Component.translatable("advancements.fogged." + name + ".description");
    }

    private static String id(String name) {
        return Fogged.MODID + ":guide/" + name;
    }
}
