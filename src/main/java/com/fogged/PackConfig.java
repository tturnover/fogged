package com.fogged;

import java.util.Map;
import net.neoforged.neoforge.common.ModConfigSpec;

import static com.fogged.ConfigBuilders.*;
import static com.fogged.Config.*;

/** The [datapacks] switches for the conversion packs fogged ships. */
public final class PackConfig {
    private PackConfig() {
    }

    // Loads the class, which defines its options in the builders; Config calls it in file order.
    static void define() {
        assert COMMON != null && CLIENT != null : "builders before options";
    }

    // ==== common [datapacks] : the mod's own conversion packs ====
    static {
        COMMON.comment("The conversions the mod itself ships, each as a datapack it carries inside it and",
                "a switch here. They are the same fogged:murk_transform recipe files any other mod",
                "would write, so a pack can override one of them line by line; these switches are for",
                "turning a whole set off without going near a pack list.",
                "A switch is read when the datapacks are loaded, so changing one takes a /reload (or",
                "reopening the world) to show. Turning a pack off in the world's own pack list does the",
                "same thing and outlives this file, which is what a server wants.");
        COMMON.push("datapacks");
    }

    public static final ModConfigSpec.BooleanValue PACK_GRASS_SCOURCH = COMMON
            .comment("Grass Scourch: every grassed block goes back to the bare ground under it -- grass",
                    "blocks to coarse dirt, and the same for the grassed stone, deepslate, chalk and peat",
                    "of the biome mods. Coarse dirt rather than dirt, which would re-grass the moment the",
                    "surface moved off it.")
            .define("grassScourch", true);

    public static final ModConfigSpec.BooleanValue PACK_MOSS_SCOURCH = COMMON
            .comment("Moss Scourch: the murk strips moss off what it covers -- moss blocks, prismoss, and",
                    "mossy cobblestone and brick with the stairs, slabs and walls cut from them.")
            .define("mossScourch", true);

    public static final ModConfigSpec.BooleanValue PACK_COPPER_OXIDATION = COMMON
            .comment("Copper Oxidation: the murk is weather, so every unwaxed copper block under it",
                    "weathers the whole way through to oxidised. Waxed copper is left alone -- wax is what",
                    "stops the weather getting at it. The only set of the five shown in JEI: someone who",
                    "finds their roof green should be able to look up why.")
            .define("copperOxidation", true);

    public static final ModConfigSpec.BooleanValue PACK_SILVERFISH_SUFFOCATION = COMMON
            .comment("Silverfish Suffocation: nothing breathes under the murk, silverfish least of all, so",
                    "an infested block comes back as the plain stone it was hiding in.")
            .define("silverfishSuffocation", true);

    public static final ModConfigSpec.BooleanValue PACK_COAL_REMOVER = COMMON
            .comment("Coal Remover: the murk eats coal. Ore goes back to the rock it sat in -- stone or",
                    "deepslate, and any other mod's coal ore through the #c:ores/coal tag -- and a block of",
                    "coal is taken outright, which this pack arranges by adding it to #fogged:scoured.")
            .define("coalRemover", true);

    public static final ModConfigSpec.BooleanValue PACK_DEAD_FARMS = COMMON
            .comment("Dead Farms: a farm the murk reaches dies as a reef would. Tilled soil with a crop on",
                    "it turns to dead coral, and the crop to a dead coral plant standing on it -- one",
                    "fogged:murk_sequence recipe, the two blocks judged together. Bare farmland still goes",
                    "back to dirt. Shown in JEI.")
            .define("deadFarms", true);

    // The tag packs: each fills a tag of its own, asked only while its switch here is on (ModTags).

    public static final ModConfigSpec.BooleanValue PACK_PLANT_SCOURING = COMMON
            .comment("Plant Scouring: what the murk wilts under the boundary -- leaves, flowers, saplings, the",
                    "grasses, and the mosses and hanging growth of the biome mods. Off, only what",
                    "scouredBlocks and #fogged:scoured name is taken.")
            .define("plantScouring", true);

    public static final ModConfigSpec.BooleanValue PACK_DEVICE_SNUFFING = COMMON
            .comment("Device Snuffing: the fire-burning devices the murk puts out -- vanilla's furnaces and",
                    "campfires, Create's blaze burner, Cold Sweat's hearth and boiler. Off, only what",
                    "snuffedDevices and #fogged:snuffed_devices name is put out.")
            .define("deviceSnuffing", true);

    public static final ModConfigSpec.BooleanValue PACK_MUSHROOM_SURVIVAL = COMMON
            .comment("Mushroom Survival: mushrooms and fungi grow on under the boundary rather than wilt --",
                    "vanilla's, and Regions Unexplored's bioshrooms. Off, they are scoured like any plant.")
            .define("mushroomSurvival", true);

    static { COMMON.pop(); }   // [datapacks]

    // Keyed by the pack's folder name, which is what its recipes name in their condition (see
    // PackEnabledCondition). Declared after the switches so they are assigned by the time it is built.
    private static final java.util.Map<String, ModConfigSpec.BooleanValue> PACK_SWITCHES = java.util.Map.of(
            "grass_scourch", PACK_GRASS_SCOURCH,
            "moss_scourch", PACK_MOSS_SCOURCH,
            "copper_oxidation", PACK_COPPER_OXIDATION,
            "silverfish_suffocation", PACK_SILVERFISH_SUFFOCATION,
            "coal_remover", PACK_COAL_REMOVER,
            "dead_farms", PACK_DEAD_FARMS,
            "plant_scouring", PACK_PLANT_SCOURING,
            "device_snuffing", PACK_DEVICE_SNUFFING,
            "mushroom_survival", PACK_MUSHROOM_SURVIVAL);

    /**
     * Whether one of the mod's own conversion packs is switched on here. A pack this does not know is
     * allowed: the switches are the mod's own, and a pack someone else added is theirs to manage.
     */
    public static boolean packEnabled(String pack) {
        ModConfigSpec.BooleanValue value = PACK_SWITCHES.get(pack);
        return value == null || value.get();
    }

}
