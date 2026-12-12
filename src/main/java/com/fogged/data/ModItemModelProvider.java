package com.fogged.data;

import com.fogged.Fogged;
import com.fogged.registry.ModItems;

import net.minecraft.data.PackOutput;
import net.minecraft.world.item.BlockItem;
import net.neoforged.neoforge.client.model.generators.ItemModelProvider;
import net.neoforged.neoforge.common.data.ExistingFileHelper;

/**
 * Item models for standalone items (item/generated from textures/item/<name>.png); block items get theirs
 * from ModBlockStateProvider.
 */
public class ModItemModelProvider extends ItemModelProvider {
    public ModItemModelProvider(PackOutput output, ExistingFileHelper exFileHelper) {
        super(output, Fogged.MODID, exFileHelper);
    }

    @Override
    protected void registerModels() {
        ModItems.ITEMS.getEntries().forEach(holder -> {
            if (holder.get() instanceof BlockItem) {
                return; // handled by the block state provider
            }
            if (holder.get() instanceof com.fogged.item.ZoneWandItem) {
                handheldItem(holder.get()); // held like a tool
                return;
            }
            basicItem(holder.get());
        });
    }
}
