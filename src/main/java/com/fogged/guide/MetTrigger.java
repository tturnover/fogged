package com.fogged.guide;

import com.fogged.registry.ModTriggers;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Optional;
import java.util.function.Predicate;

import net.minecraft.advancements.Criterion;
import net.minecraft.advancements.critereon.ContextAwarePredicate;
import net.minecraft.advancements.critereon.EntityPredicate;
import net.minecraft.advancements.critereon.SimpleCriterionTrigger;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@code "trigger": "fogged:met", "conditions": {"mechanic": "<name>"}}: the player has just met one of the
 * murk's mechanics. Advancements are data, so a pack can hang its own on any {@link Mechanic}.
 */
public final class MetTrigger extends SimpleCriterionTrigger<MetTrigger.Instance> {

    /** What a player can meet, by the name advancements use. */
    public enum Mechanic {
        BREATHE_MURK("breathe_murk"),
        FILTERED("filtered"),
        CLOGGED("clogged"),
        AIR_BELOW("air_below"),
        SCOURED("scoured");

        private final String id;
        private final Predicate<Instance> matches; // built once, so firing allocates nothing

        Mechanic(String id) {
            this.id = id;
            this.matches = i -> i.mechanic().equals(id);
        }

        public String id() {
            return id;
        }
    }

    @Override
    public Codec<Instance> codec() {
        return Instance.CODEC;
    }

    /** Tells {@code player}'s advancements they met {@code mechanic}; cheap once those are done. */
    public void fire(ServerPlayer player, Mechanic mechanic) {
        assert player != null && mechanic != null : "met nothing";
        trigger(player, mechanic.matches);
    }

    /** The criterion for advancement datagen. */
    public static Criterion<Instance> met(Mechanic mechanic) {
        return ModTriggers.MET.get().createCriterion(new Instance(Optional.empty(), mechanic.id()));
    }

    public record Instance(Optional<ContextAwarePredicate> player, String mechanic)
            implements SimpleCriterionTrigger.SimpleInstance {
        public static final Codec<Instance> CODEC = RecordCodecBuilder.create(i -> i.group(
                EntityPredicate.ADVANCEMENT_CODEC.optionalFieldOf("player").forGetter(Instance::player),
                Codec.STRING.fieldOf("mechanic").forGetter(Instance::mechanic))
                .apply(i, Instance::new));
    }
}
