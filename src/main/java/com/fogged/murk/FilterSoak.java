package com.fogged.murk;

import com.fogged.AirConfig;
import com.fogged.Fogged;
import com.fogged.registry.ModDataComponents;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

/** A polluted filter dropped in water sheds its murk, bubbling, a little every second, and does not despawn meanwhile. */
@EventBusSubscriber(modid = Fogged.MODID)
public final class FilterSoak {
    private static final int PERIOD = 20; // ticks between washes

    private FilterSoak() {
    }

    @SubscribeEvent
    static void onEntityTick(EntityTickEvent.Post event) {
        if (!(event.getEntity() instanceof ItemEntity item) || !(item.level() instanceof ServerLevel level)) {
            return;
        }
        if ((item.tickCount + item.getId()) % PERIOD != 0 || !item.isInWater()) {
            return;
        }
        ItemStack stack = item.getItem();
        int held = FilterMurk.held(stack);
        if (held <= 0) {
            return;
        }
        item.setExtendedLifetime(); // held back while it soaks, so a slow wash finishes before it despawns
        int left = held - murkShed(level.random);
        if (left != held) {
            ItemStack washed = stack.copy();
            FilterMurk.setHeld(washed, left);
            item.setItem(washed);
        }
        washed(level, item.getX(), item.getY() + 0.2, item.getZ(), 0.15, left <= 0);
    }

    /**
     * What a filter shows each second it is washed at (x, y, z), spread over {@code r}: bubbles and a wisp
     * of the murk it sheds, and a splash once it is clean.
     */
    static void washed(ServerLevel level, double x, double y, double z, double r, boolean clean) {
        assert level != null && r >= 0.0 : "wash shown nowhere";
        level.sendParticles(ParticleTypes.BUBBLE, x, y, z, 4, r, 0.1, r, 0.02);
        level.sendParticles(FogScour.steam(), x, y + 0.1, z, 1, r * 0.7, 0.05, r * 0.7, 0.01);
        if (clean) {
            level.sendParticles(ParticleTypes.SPLASH, x, y + 0.2, z, 12, r, 0.1, r, 0.1);
        }
    }

    /** Blocks of murk a soaking filter sheds in one second: the clean rate, its fraction rolled as a chance. */
    static int murkShed(RandomSource rand) {
        assert rand != null : "a wash without a roll";
        double rate = AirConfig.FILTER_CLEAN_RATE.get();
        assert rate >= 0.0 : "negative clean rate " + rate;
        int whole = (int) rate;
        return whole + (rand.nextDouble() < rate - whole ? 1 : 0);
    }
}
