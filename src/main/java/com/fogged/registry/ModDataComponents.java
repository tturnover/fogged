package com.fogged.registry;

import com.fogged.Fogged;
import com.mojang.serialization.Codec;

import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Data components the mod puts on item stacks. */
public final class ModDataComponents {
    public static final DeferredRegister.DataComponents COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, Fogged.MODID);

    /** The most a filter's {@link #POLLUTION} goes: clogged. The same steps the intake shows. */
    public static final int MAX_POLLUTION = 7;

    /**
     * A filter's pollution in steps 1..MAX_POLLUTION (none when clean), steps so filters stack: rounded up as
     * it comes out, averaged when merged. Shown as a bar and a tooltip line.
     */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<Integer>> POLLUTION =
            COMPONENTS.registerComponentType("pollution", b -> b
                    .persistent(Codec.intRange(1, MAX_POLLUTION))
                    .networkSynchronized(ByteBufCodecs.VAR_INT));

    /** The filter fitted into a fog walker, and how full of murk it is (FogWalker). */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<com.fogged.item.FogWalker.SuitFilter>> SUIT_FILTER =
            COMPONENTS.registerComponentType("suit_filter", b -> b
                    .persistent(com.fogged.item.FogWalker.SuitFilter.CODEC)
                    .networkSynchronized(com.fogged.item.FogWalker.SuitFilter.STREAM_CODEC)
                    .cacheEncoding());

    /** The zone being drawn with the zone wand (ZoneWandItem). */
    public static final DeferredHolder<DataComponentType<?>, DataComponentType<com.fogged.zone.ZoneDraft>> ZONE_DRAFT =
            COMPONENTS.registerComponentType("zone_draft", b -> b
                    .persistent(com.fogged.zone.ZoneDraft.CODEC)
                    .networkSynchronized(com.fogged.zone.ZoneDraft.STREAM_CODEC)
                    .cacheEncoding());

    public static void register(IEventBus modEventBus) {
        COMPONENTS.register(modEventBus);
    }

    private ModDataComponents() {}
}
