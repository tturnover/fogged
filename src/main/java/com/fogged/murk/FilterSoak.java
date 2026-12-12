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

/** A polluted filter dropped in water sheds its murk, bubbling, a little every second. */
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
        int step = stack.getOrDefault(ModDataComponents.POLLUTION.get(), 0);
        if (step <= 0) {
            return;
        }
        int left = step - stepsShed(stack.getItem(), level.random);
        if (left != step) {
            ItemStack washed = stack.copy();
            if (left <= 0) {
                washed.remove(ModDataComponents.POLLUTION.get());
            } else {
                washed.set(ModDataComponents.POLLUTION.get(), left);
            }
            item.setItem(washed);
        }
        level.sendParticles(ParticleTypes.BUBBLE, item.getX(), item.getY() + 0.2, item.getZ(), 4, 0.15, 0.1, 0.15, 0.02);
        level.sendParticles(FogScour.steam(), item.getX(), item.getY() + 0.3, item.getZ(), 1, 0.1, 0.05, 0.1, 0.01);
    }

    /**
     * Pollution steps a soaking {@code item} sheds in one second: the clean rate (blocks of murk a second)
     * over its capacity, the leftover fraction rolled as a chance so slow washes still finish.
     */
    public static int stepsShed(Item item, RandomSource rand) {
        assert item != null && rand != null : "a wash without an item";
        double rate = AirConfig.FILTER_CLEAN_RATE.get();
        assert rate >= 0.0 : "negative clean rate " + rate;
        int capacity = AirConfig.filterCapacity(item);
        double steps = rate / (capacity > 0 ? capacity : FilterPollution.NOMINAL_CAPACITY) * ModDataComponents.MAX_POLLUTION;
        int whole = (int) steps;
        return whole + (rand.nextDouble() < steps - whole ? 1 : 0);
    }
}
