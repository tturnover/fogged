package com.fogged.compat;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.CompatConfig;

import java.util.function.Function;

import com.momosoftworks.coldsweat.api.temperature.modifier.TempModifier;
import com.momosoftworks.coldsweat.api.util.Temperature;
import com.momosoftworks.coldsweat.config.ConfigSettings;

import net.minecraft.world.entity.LivingEntity;

/**
 * Cold Sweat's world temperature under the murk: a share (murkColdness) of the warmth above Cold Sweat's
 * minimum habitable temperature is taken, never colder than that line or the world itself. On every player,
 * idle while their eyes are above, as Cold Sweat saves modifier lists.
 */
public final class MurkTempModifier extends TempModifier {

    private static final Function<Double, Double> UNCHANGED = t -> t;

    @Override
    protected Function<Double, Double> calculate(LivingEntity entity, Temperature.Trait trait) {
        if (trait != Temperature.Trait.WORLD || !MurkField.breathing(entity)) {
            return UNCHANGED; // a filter's air is as warm as the air above the surface
        }
        double keep = 1.0 - CompatConfig.MURK_COLDNESS.get();
        if (keep >= 1.0) {
            return UNCHANGED;
        }
        double min = ConfigSettings.MIN_TEMP.get();
        return t -> t <= min ? t : min + keep * (t - min);
    }
}
