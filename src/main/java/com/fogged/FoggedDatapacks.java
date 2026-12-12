package com.fogged;

import com.fogged.murk.MurkSequenceRecipe;
import com.fogged.murk.MurkTransformRecipe;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import com.mojang.serialization.MapCodec;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/**
 * The datapacks the mod ships in its jar (datapacks/<name>), offered in the pack list: five conversions with
 * a [datapacks] switch each, Dead Farms as a murk sequence, and three tag packs (Plant Scouring, Device
 * Snuffing, Mushroom Survival). The tag packs have no switch, as emptying a tag in code would refuse other
 * mods' entries too; the pack list is where to say no.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class FoggedDatapacks {
    private FoggedDatapacks() {}

    // The condition each pack's recipes carry, so that the switch in [datapacks] and the pack list
    // itself say the same thing (see PackEnabledCondition).
    private static final DeferredRegister<MapCodec<? extends ICondition>> CONDITIONS =
            DeferredRegister.create(NeoForgeRegistries.Keys.CONDITION_CODECS, Fogged.MODID);

    static {
        CONDITIONS.register("pack_enabled", () -> PackEnabledCondition.CODEC);
    }

    public static void register(IEventBus modEventBus) {
        CONDITIONS.register(modEventBus);
    }

    private static final String[] PACKS = {
            "grass_scourch", "moss_scourch", "copper_oxidation", "silverfish_suffocation", "coal_remover",
            "dead_farms", "plant_scouring", "device_snuffing", "mushroom_survival",
    };

    @SubscribeEvent
    static void addPackFinders(AddPackFindersEvent event) {
        assert event != null : "no event";
        if (event.getPackType() != PackType.SERVER_DATA) {
            return;
        }
        for (String name : PACKS) {
            // Not alwaysActive: the point of moving these out of the config was to leave somewhere to
            // turn them off. A world that has never seen one takes it up the way it takes up any new
            // pack; one where it has been switched off keeps it off.
            event.addPackFinders(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "datapacks/" + name),
                    PackType.SERVER_DATA, Component.translatable("fogged.datapack." + name),
                    PackSource.BUILT_IN, false, Pack.Position.TOP);
        }
    }
}
