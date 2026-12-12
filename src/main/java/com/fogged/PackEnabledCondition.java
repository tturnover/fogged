package com.fogged;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.neoforged.neoforge.common.conditions.ICondition;

/**
 * Every recipe in one of the mod's own datapacks carries this: it loads only while that pack's [datapacks]
 * switch is on. A server turns a pack off in the pack list, a player in the config screen; either takes
 * effect at the next /reload.
 */
public record PackEnabledCondition(String pack) implements ICondition {

    public static final MapCodec<PackEnabledCondition> CODEC = RecordCodecBuilder.mapCodec(instance ->
            instance.group(Codec.STRING.fieldOf("pack").forGetter(PackEnabledCondition::pack))
                    .apply(instance, PackEnabledCondition::new));

    @Override
    public boolean test(IContext context) {
        return PackConfig.packEnabled(pack);
    }

    @Override
    public MapCodec<? extends ICondition> codec() {
        return CODEC;
    }
}
