package com.fogged.registry;

import java.util.function.Function;

import com.fogged.Fogged;

import net.minecraft.world.item.Item;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Every standalone item, each declared by one register call; block items come from ModBlocks into the same
 * ITEMS, and datagen emits models and lang.
 */
public final class ModItems {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Fogged.MODID);

    // --- Items --------------------------------------------------------------
    // Add new items below. One line each; datagen produces the model + lang.

    /** The fog walker: a diving suit for the murk, chest slot, its helmet taking the head slot (FogWalker). */
    public static final DeferredItem<com.fogged.item.FogWalkerItem> FOG_WALKER =
            register("fog_walker", com.fogged.item.FogWalkerItem::new, new Item.Properties());

    /** Draws murk zones, for builders (see {@link com.fogged.item.ZoneWandItem}). */
    public static final DeferredItem<com.fogged.item.ZoneWandItem> ZONE_WAND =
            register("zone_wand", com.fogged.item.ZoneWandItem::new, new Item.Properties());

    // ------------------------------------------------------------------------

    public static <T extends Item> DeferredItem<T> register(
            String name, Function<Item.Properties, T> factory, Item.Properties props) {
        return ITEMS.registerItem(name, factory, props);
    }

    public static void register(IEventBus modEventBus) {
        ITEMS.register(modEventBus);
    }

    private ModItems() {}
}
