package com.fogged.registry;

import com.fogged.Fogged;
import com.fogged.worldgen.KarstPillarsFeature;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Worldgen features: karst_pillars raises tower groups from bedrock to about the murk's high-water mark. It
 * reads Config, so its data is one fixed configured and placed pair added by a biome modifier.
 */
public final class ModFeatures {
    public static final DeferredRegister<Feature<?>> FEATURES =
            DeferredRegister.create(Registries.FEATURE, Fogged.MODID);

    public static final DeferredHolder<Feature<?>, KarstPillarsFeature> KARST_PILLARS =
            FEATURES.register("karst_pillars", () -> new KarstPillarsFeature(NoneFeatureConfiguration.CODEC));

    public static void register(IEventBus modEventBus) {
        FEATURES.register(modEventBus);
    }

    private ModFeatures() {}
}
