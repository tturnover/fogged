package com.fogged;

import com.fogged.air.AirtightSync;
import com.fogged.compat.ColdSweatCompatibility;
import com.fogged.compat.SableBuoyancy;
import com.fogged.debug.AirtightDebug;
import com.fogged.murk.FilterPollution;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import com.fogged.registry.ModBlockEntities;
import com.fogged.registry.ModBlocks;
import com.fogged.registry.ModEntities;
import com.fogged.registry.ModFeatures;
import com.fogged.registry.ModItems;
import com.fogged.registry.ModParticles;
import com.fogged.registry.ModRecipes;
import com.fogged.registry.ModStructurePieces;
import com.fogged.registry.ModStructures;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.ModContainer;

// The value here should match an entry in the META-INF/neoforge.mods.toml file
@Mod(Fogged.MODID)
public class Fogged {
    // Define mod id in a common place for everything to reference
    public static final String MODID = "fogged";
    // Directly reference a slf4j logger
    public static final Logger LOGGER = LogUtils.getLogger();

    // The constructor for the mod class is the first code that is run when your mod is loaded.
    // FML will recognize some parameter types like IEventBus or ModContainer and pass them in automatically.
    public Fogged(IEventBus modEventBus, ModContainer modContainer) {
        assert modEventBus != null && modContainer != null : "mod built without a bus or container";
        assert MODID.equals(modContainer.getModId()) : "built for another mod";
        // Registries are declared in one place each (ModBlocks / ModItems); datagen reads them.
        ModBlocks.register(modEventBus);
        ModItems.register(modEventBus);
        com.fogged.registry.ModDataComponents.register(modEventBus);
        com.fogged.registry.ModArmorMaterials.register(modEventBus);
        com.fogged.registry.ModAttachments.register(modEventBus);
        ModBlockEntities.register(modEventBus);
        ModEntities.register(modEventBus);
        ModParticles.register(modEventBus);
        ModRecipes.register(modEventBus);
        com.fogged.registry.ModTriggers.register(modEventBus);
        FoggedDatapacks.register(modEventBus);
        modEventBus.addListener(AirtightDebug::registerPayloads);
        modEventBus.addListener(AirtightSync::registerPayloads);
        modEventBus.addListener(com.fogged.zone.MurkZones::registerPayloads);
        modEventBus.addListener(FilterPollution::registerPayloads);
        ModFeatures.register(modEventBus);
        ModStructures.register(modEventBus);
        ModStructurePieces.register(modEventBus);

        // Gameplay config only. Everything the client draws lives in a CLIENT spec registered from
        // FoggedClient, so a server never dictates someone's visuals.
        ConfigMigration.run(); // an older version's settings, moved before NeoForge reads the files
        modContainer.registerConfig(ModConfig.Type.COMMON, Config.COMMON_SPEC);
        // ...and the parts of it a client reads, sent over so it draws the server's murk (see ConfigSync).
        ConfigSync.register(modEventBus);

        // Cold Sweat is optional; its classes are named only inside ColdSweatCompatibility, which this
        // check keeps from ever loading without it.
        if (ModList.get().isLoaded("cold_sweat")) {
            ColdSweatCompatibility.register(NeoForge.EVENT_BUS);
        }

        // Create: the kinetic air compressor, whose classes (com.fogged.create) name Create's own, so
        // they are only touched when it is installed.
        if (ModList.get().isLoaded("create")) {
            com.fogged.create.CreateContent.register(modEventBus);
        }

        // Same isolation for Sable: only SableBuoyancy and SableCompatibility name its classes, and
        // neither is touched unless it is installed.
        if (ModList.get().isLoaded("sable")) {
            SableBuoyancy.register(modEventBus);
        }
    }
}
