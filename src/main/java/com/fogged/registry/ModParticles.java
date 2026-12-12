package com.fogged.registry;

import com.fogged.client.AirParticle;
import com.fogged.client.FoamParticle;

import com.fogged.Fogged;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * puff, a tintable POOF for the nozzle filter (white above the plane, foam-coloured below), and foam, the
 * same idea on campfire smoke for the waterline spray.
 */
public final class ModParticles {
    public static final DeferredRegister<ParticleType<?>> PARTICLE_TYPES =
            DeferredRegister.create(Registries.PARTICLE_TYPE, Fogged.MODID);

    public static final DeferredHolder<ParticleType<?>, ParticleType<ColorParticleOption>> PUFF =
            PARTICLE_TYPES.register("puff", () -> new ParticleType<ColorParticleOption>(false) {
                @Override
                public MapCodec<ColorParticleOption> codec() {
                    return ColorParticleOption.codec(this);
                }

                @Override
                public StreamCodec<? super RegistryFriendlyByteBuf, ColorParticleOption> streamCodec() {
                    return ColorParticleOption.streamCodec(this);
                }
            });

    /** Tinted campfire smoke for the waterline foam; see {@code FoamParticle}. */
    public static final DeferredHolder<ParticleType<?>, ParticleType<ColorParticleOption>> FOAM =
            PARTICLE_TYPES.register("foam", () -> new ParticleType<ColorParticleOption>(false) {
                @Override
                public MapCodec<ColorParticleOption> codec() {
                    return ColorParticleOption.codec(this);
                }

                @Override
                public StreamCodec<? super RegistryFriendlyByteBuf, ColorParticleOption> streamCodec() {
                    return ColorParticleOption.streamCodec(this);
                }
            });

    /**
     * A speck of clean air from an air compressor: small, slow and long-lived, so it can be followed
     * through a room as it pressurizes, or down the path to a leak. See {@code AirParticle}.
     */
    public static final DeferredHolder<ParticleType<?>, ParticleType<ColorParticleOption>> AIR =
            PARTICLE_TYPES.register("air", () -> new ParticleType<ColorParticleOption>(false) {
                @Override
                public MapCodec<ColorParticleOption> codec() {
                    return ColorParticleOption.codec(this);
                }

                @Override
                public StreamCodec<? super RegistryFriendlyByteBuf, ColorParticleOption> streamCodec() {
                    return ColorParticleOption.streamCodec(this);
                }
            });

    public static void register(IEventBus modEventBus) {
        PARTICLE_TYPES.register(modEventBus);
    }

    private ModParticles() {}
}
