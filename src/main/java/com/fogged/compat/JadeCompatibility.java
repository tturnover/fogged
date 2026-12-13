package com.fogged.compat;

import com.fogged.AirConfig;
import com.fogged.Fogged;
import com.fogged.murk.FilterPollution;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import snownee.jade.api.BlockAccessor;
import snownee.jade.api.IBlockComponentProvider;
import snownee.jade.api.IServerDataProvider;
import snownee.jade.api.ITooltip;
import snownee.jade.api.IWailaClientRegistration;
import snownee.jade.api.IWailaCommonRegistration;
import snownee.jade.api.IWailaPlugin;
import snownee.jade.api.WailaPlugin;
import snownee.jade.api.config.IPluginConfig;

/**
 * Jade's look-at panel shows how much murk a filter set down as a block holds, the line its item's tooltip
 * shows. Jade finds this class by its annotation and loads it only when Jade is there.
 */
@WailaPlugin
public final class JadeCompatibility implements IWailaPlugin {

    private static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "placed_filter");
    private static final String HELD = "murk";

    @Override
    public void register(IWailaCommonRegistration registration) {
        assert registration != null : "no Jade registration";
        // Any block: which ones are filters is the config's to say, so the provider asks per block.
        registration.registerBlockDataProvider(PlacedFilter.INSTANCE, Block.class);
    }

    @Override
    public void registerClient(IWailaClientRegistration registration) {
        assert registration != null : "no Jade registration";
        registration.registerBlockComponent(PlacedFilter.INSTANCE, Block.class);
    }

    private enum PlacedFilter implements IBlockComponentProvider, IServerDataProvider<BlockAccessor> {
        INSTANCE;

        @Override
        public boolean shouldRequestData(BlockAccessor accessor) {
            return AirConfig.filterCapacity(accessor.getBlock().asItem()) > 0;
        }

        @Override
        public void appendServerData(CompoundTag data, BlockAccessor accessor) {
            Level level = accessor.getLevel();
            if (data == null || level == null) {
                return;
            }
            int held = FilterPollution.placedMurk(level, accessor.getPosition());
            if (held > 0) {
                data.putInt(HELD, held);
            }
        }

        @Override
        public void appendTooltip(ITooltip tooltip, BlockAccessor accessor, IPluginConfig config) {
            CompoundTag data = accessor.getServerData();
            int capacity = AirConfig.filterCapacity(accessor.getBlock().asItem());
            if (data == null || capacity <= 0 || !data.contains(HELD)) {
                return;
            }
            int held = Math.min(data.getInt(HELD), capacity);
            tooltip.add(Component.translatable("fogged.tooltip.filter.polluted", held, capacity));
        }

        @Override
        public ResourceLocation getUid() {
            return UID;
        }
    }
}
