package com.fogged.registry;

import com.fogged.Fogged;
import com.fogged.guide.MetTrigger;

import net.minecraft.advancements.CriterionTrigger;
import net.minecraft.core.registries.Registries;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/** The mod's advancement triggers. */
public final class ModTriggers {
    private ModTriggers() {}

    public static final DeferredRegister<CriterionTrigger<?>> TRIGGERS =
            DeferredRegister.create(Registries.TRIGGER_TYPE, Fogged.MODID);

    /** {@code "trigger": "fogged:met"}: a player met one of the murk's mechanics. */
    public static final DeferredHolder<CriterionTrigger<?>, MetTrigger> MET = TRIGGERS.register("met", MetTrigger::new);

    public static void register(IEventBus modEventBus) {
        TRIGGERS.register(modEventBus);
    }
}
