package com.fogged;

import net.neoforged.neoforge.common.ModConfigSpec;

import static com.fogged.ConfigBuilders.*;
import static com.fogged.Config.*;

/** The [clearings] and [pillars] options: stretches the murk stays out of, and the karst towers. */
public final class WorldgenConfig {
    private WorldgenConfig() {
    }

    // Loads the class, which defines its options in the builders; Config calls it in file order.
    static void define() {
        assert COMMON != null && CLIENT != null : "builders before options";
    }

    // ==== common [clearings] : stretches of the world the murk stays out of ====
    static {
        COMMON.comment("Clearings: rare stretches of the world where the murk stands lower or not at all -- a",
                "round crater, or a winding gorge -- found as the world is explored. Each is a pure function of",
                "the world seed, so it is there before anyone gets near it, and changing any of this moves",
                "or removes every clearing at once (they hold no blocks). The world is cut into square",
                "cells; each holds at most one clearing, kept inside it.");
        COMMON.push("clearings");
    }

    public static final ModConfigSpec.BooleanValue CLEARINGS = COMMON
            .comment("Put clearings in the world at all.")
            .define("enableClearings", true);

    public static final ModConfigSpec.IntValue CLEARING_SPACING = COMMON
            .comment("Edge of a clearing's cell, in blocks: on average a clearing per this many blocks square,",
                    "times clearingChance.")
            .defineInRange("clearingSpacing", 1024, 128, 16_384);

    public static final ModConfigSpec.DoubleValue CLEARING_CHANCE = COMMON
            .comment("Share of the cells that hold a clearing.")
            .defineInRange("clearingChance", 0.35, 0.0, 1.0);

    public static final ModConfigSpec.IntValue CLEARING_MIN_RADIUS = COMMON
            .comment("Smallest radius of a clearing, in blocks: a crater's, or how far a gorge reaches each way",
                    "from its line.")
            .defineInRange("clearingMinRadius", 8, 1, 512);

    public static final ModConfigSpec.IntValue CLEARING_MAX_RADIUS = COMMON
            .comment("Largest radius of a clearing, in blocks (at most a quarter of clearingSpacing is used).")
            .defineInRange("clearingMaxRadius", 32, 1, 2048);

    public static final ModConfigSpec.DoubleValue CLEARING_GORGE_CHANCE = COMMON
            .comment("Share of the clearings that are winding gorges rather than round craters.")
            .defineInRange("clearingGorgeChance", 0.5, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue CLEARING_OPEN_CHANCE = COMMON
            .comment("Share of the clearings with no murk in them at all. The rest hold the murk down to",
                    "clearingFloor.")
            .defineInRange("clearingOpenChance", 0.5, 0.0, 1.0);

    public static final ModConfigSpec.IntValue CLEARING_FLOOR = COMMON
            .comment("World Y the murk is held down to in a clearing that is not open all the way down.")
            .defineInRange("clearingFloor", 62, -2048, 4096);

    static { COMMON.pop(); }   // [clearings]

    // ==== common [pillars] : karst towers standing out of the murk ====
    static {
        COMMON.comment("Stone karst towers -- the Ha Long Bay kind -- raised from bedrock up to around the",
                "murk's high-water mark, in scattered groups. Worldgen, so changing any of this only",
                "affects chunks generated afterwards; it never reshapes ground you have already seen.");
        COMMON.push("pillars");
    }

    public static final ModConfigSpec.BooleanValue GENERATE_PILLARS = COMMON
            .comment("Whether pillar groups are generated at all. Off leaves worldgen untouched.")
            .define("generatePillars", true);

    static {
        COMMON.comment("Where the groups stand and how often you meet them.");
        COMMON.push("layout");
    }

    public static final ModConfigSpec.IntValue PILLAR_GROUP_SPACING = COMMON
            .comment("Average distance between one group and the next, in blocks. This is the single",
                    "setting that decides how often you meet them at all, and it is meant to be large:",
                    "a group is a landmark you come across, and at close spacing they stop being a find",
                    "and become the scenery.",
                    "Note how it scales. Groups sit on a grid of this size, so how often you run into one",
                    "as you travel goes with the SQUARE of it: doubling this makes them four times as",
                    "hard to come across, not twice.",
                    "Crests are allowed to run through one another where they happen to meet -- a pair",
                    "that crosses is worth stumbling on -- which is the other reason to keep this well",
                    "above pillarRidgeLengthMax, so that it stays a rarity rather than the rule.")
            .defineInRange("pillarGroupSpacing", 1250, 64, 60000);

    public static final ModConfigSpec.BooleanValue PILLAR_SPAWN_GROUP = COMMON
            .comment("Always put one group within a hundred blocks of the world spawn, whatever the",
                    "spacing is set to. At the default spacing a new world can easily start thousands of",
                    "blocks from the nearest group, and these are most of what the mod has to show.",
                    "Measured from where the game's own spawn search starts -- a spot it works out from",
                    "the seed alone, before any chunk exists, and then walks only a few chunks from to",
                    "find solid ground -- so every chunk agrees on it.")
            .define("pillarSpawnGroup", true);

    public static final ModConfigSpec.DoubleValue PILLAR_RIDGE_CHANCE = COMMON
            .comment("Share of groups that come out as a RIDGE rather than as a cluster of isles, 0 to 1.",
                    "A ridge strings its towers along one line, close enough to run together into a wall",
                    "you can follow; a cluster scatters them over open ground as separate sea stacks.")
            .defineInRange("pillarRidgeChance", 0.33, 0.0, 1.0);

    static { COMMON.pop(); }   // [pillars.layout]

    static {
        COMMON.comment("What one tower is built out of, and the range of builds a group draws from.");
        COMMON.push("shape");
    }

    public static final ModConfigSpec.ConfigValue<String> PILLAR_BLOCK = COMMON
            .comment("Block the towers are built from, by id. The 'minecraft:' namespace may be omitted.",
                    "Falls back to stone if the id names nothing.")
            .define("pillarBlock", "stone");

    public static final ModConfigSpec.DoubleValue PILLAR_RADIUS_MIN = COMMON
            .comment("Thinnest tower, as a radius in blocks.")
            .defineInRange("pillarRadiusMin", 3.0, 1.0, 24.0);

    public static final ModConfigSpec.DoubleValue PILLAR_RADIUS_MAX = COMMON
            .comment("Thickest tower, as a radius in blocks. Clamped up to the minimum if set below it.",
                    "The span from the minimum is what gives a group its range of builds: at the defaults",
                    "the slenderest tower is a sea stack and the boldest is a headland twice the girth.")
            .defineInRange("pillarRadiusMax", 14.0, 1.0, 24.0);

    public static final ModConfigSpec.IntValue PILLAR_TOP_MIN = COMMON
            .comment("Lowest a tower's top may sit, in blocks relative to the murk's high-water mark:",
                    "negative is below it, positive above. Each tower's top is rolled between this and",
                    "pillarTopMax; the defaults let a tower stand up to 20 blocks clear of the surface",
                    "or stop 5 short of it, so most of a group breaks the water and a few lurk just",
                    "under, which is what makes it read as islands rather than a fence.")
            .defineInRange("pillarTopMin", -5, -128, 128);

    public static final ModConfigSpec.IntValue PILLAR_TOP_MAX = COMMON
            .comment("Highest a tower's top may stand above the murk's high-water mark, in blocks. See",
                    "pillarTopMin. Equal to it tops every tower off at exactly that height.")
            .defineInRange("pillarTopMax", 20, 0, 128);

    public static final ModConfigSpec.DoubleValue PILLAR_TILT = COMMON
            .comment("Greatest lean off vertical, in degrees. Each tower leans a random amount up to this,",
                    "in a random direction. 0 stands them all straight up.")
            .defineInRange("pillarTilt", 5.0, 0.0, 20.0);

    static { COMMON.pop(); }   // [pillars.shape]

    static {
        COMMON.comment("Everything laid over the bare rock: its bedding, the scree at its foot, and what grows",
                "or freezes on it.");
        COMMON.push("surface");
    }

    public static final ModConfigSpec.BooleanValue PILLAR_STONE_BANDS = COMMON
            .comment("Band the towers with the vanilla stone variants -- granite, diorite, andesite,",
                    "tuff, deepslate -- following the same strata the flanks step on, so the rock reads",
                    "as bedded layers rather than one grey mass. The beds roll and dip across a tower",
                    "and thin out part-way over it, so they read as rock rather than as painted stripes.",
                    "Ores are not touched here at all: ordinary world generation runs through the towers",
                    "at a later step and seeds them exactly as it seeds any other stone.",
                    "Only applies when pillarBlock is left at stone; any other choice is used as given.")
            .define("pillarStoneBands", true);

    public static final ModConfigSpec.BooleanValue PILLAR_CLIMATE = COMMON
            .comment("Dress each tower to the climate it stands in, instead of giving them all the same",
                    "temperate grass: snow over the level ground and icicles hung from the undercut where",
                    "it is cold, leaves and trailing vines down the flanks with jungle bushes on the flats",
                    "where it is warm and wet. The rock itself is the same everywhere either way.",
                    "Warm needs rainfall as well as heat, so a desert -- the hottest biome there is --",
                    "stays bare rather than being hung with vines.")
            .define("pillarClimate", true);

    public static final ModConfigSpec.BooleanValue PILLAR_GREENERY = COMMON
            .comment("Grass the level ground on a tower -- its cap and its shelves -- and scatter foliage",
                    "over it. Sheer faces are always left as bare stone. Off leaves the whole tower bare.")
            .define("pillarGreenery", true);

    static { COMMON.pop(); }   // [pillars.surface]

    static { COMMON.pop(); }   // [pillars]

}
