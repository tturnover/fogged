package com.fogged.registry;

import com.fogged.Fogged;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

/**
 * The mod's own tags, so mods and datapacks join in without config edits. Most reach the game through the
 * config lists that name them; the constants are the tags the code asks directly.
 */
public final class ModTags {
    private ModTags() {}

    /** Blocks the murk takes out under the surface -- the default of {@code scouredBlocks}. */
    public static final TagKey<Block> SCOURED = blockTag("scoured");

    /**
     * Blocks the scour never touches, beating scouredBlocks and scourAllPlants, so a pack spares one plant
     * without switching the rule off. Transforms still apply.
     */
    public static final TagKey<Block> SCOUR_IMMUNE = blockTag("scour_immune");

    /**
     * Blocks the murk puts out, removed without drops (fire by default), so a mod's flame can join by tag.
     * Lava isn't here, as its result depends on being a source.
     */
    public static final TagKey<Block> DOUSED = blockTag("doused");

    /** Blocks the murk knocks down, dropping what they would when broken. The torches by default. */
    public static final TagKey<Block> KNOCKED_DOWN = blockTag("knocked_down");

    /** Fire-burning devices the murk puts out -- the default of {@code snuffedDevices}. */
    public static final TagKey<Block> SNUFFED_DEVICES = blockTag("snuffed_devices");

    // The mod's own tag packs each fill a tag of their own, asked only while the pack's switch in
    // [datapacks] is on (PackConfig#packEnabled): a tag file cannot carry the condition the recipe packs use.

    /** Plant Scouring's plants: scoured as {@link #SCOURED} is, while its switch is on. */
    public static final TagKey<Block> PACK_PLANT_SCOURING = blockTag("packs/plant_scouring");

    /** Device Snuffing's burners: snuffed as {@link #SNUFFED_DEVICES} are, while its switch is on. */
    public static final TagKey<Block> PACK_DEVICE_SNUFFING = blockTag("packs/device_snuffing");

    /** Mushroom Survival's fungi: immune as {@link #SCOUR_IMMUNE} is, while its switch is on. */
    public static final TagKey<Block> PACK_MUSHROOM_SURVIVAL = blockTag("packs/mushroom_survival");

    /**
     * Blocks that never seal an airtight room, whatever their collision says: solid to walk into but
     * full of gaps -- leaves, fences and their gates, iron bars, scaffolding. Everything else seals by
     * its collision shape (see {@link com.fogged.air.AirFill}).
     */
    public static final TagKey<Block> LETS_AIR_THROUGH = blockTag("lets_air_through");

    /** Blocks that hold a hull up in the murk -- the default of {@code sableFloatBlocks}. */
    public static final TagKey<Block> FLOATS = blockTag("floats");

    /**
     * What a Create nozzle can be filtered with. Defaults to {@code #minecraft:wool}; the filter
     * remembers a dye colour rather than the item, so media whose id does not end in {@code _wool}
     * makes a white filter and returns white wool when broken.
     */
    public static final TagKey<Item> FILTER_MEDIA = itemTag("filter_media");

    /** Entity types that live under the surface -- the default of {@code allowedMobs}. */
    public static final TagKey<EntityType<?>> BREATHES_MURK =
            TagKey.create(Registries.ENTITY_TYPE, id("breathes_murk"));

    private static TagKey<Block> blockTag(String path) {
        return TagKey.create(Registries.BLOCK, id(path));
    }

    private static TagKey<Item> itemTag(String path) {
        return TagKey.create(Registries.ITEM, id(path));
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(Fogged.MODID, path);
    }
}
