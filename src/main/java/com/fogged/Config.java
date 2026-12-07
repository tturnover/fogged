package com.fogged;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.ModConfigSpec;

// Mod config, split across two specs. Gameplay (the boundary and what suffocates under it) is COMMON,
// so a server decides it; everything the client draws -- the plane, its vapour and the render debug
// views -- is CLIENT, so it stays a local preference and a server can never dictate someone's visuals.
//
// Every option is a plain scalar, a boolean, an enum or a list of strings. That is deliberate: config
// GUIs (NeoForge's own screen, Configured, and the YACL screen in YaclCompatibility) can edit those
// with a real widget, while the nested TOML tables and mixed numeric lists this used to store could
// only ever be a text box. Colours are stored as ARGB ints for the same reason -- that is what a
// colour picker binds to.
public class Config {

    private static final ModConfigSpec.Builder COMMON = new ModConfigSpec.Builder();
    private static final ModConfigSpec.Builder CLIENT = new ModConfigSpec.Builder();

    // Vertical offset of the visible surface from the breathing boundary. Lowered about 0.4 below the
    // boundary; the plane, fog, foam and breathing checks all use this so they move together and the
    // fog starts exactly at the visible surface.
    //
    // -7/16 exactly, which puts the surface half a snow layer off the eighth-block grid the game builds
    // its thin blocks on: a snow layer's top, a slab's, a carpet's. -0.38 left the plane 0.005 under the
    // top of five-layer snow, close enough that the two fought for the same pixels.
    public static final double PLANE_SURFACE_OFFSET = -7.0 / 16.0;

    // How far under the visible surface a player's eyes go before the murk works on them (breathing,
    // cold, thirst): the head skims the surface unharmed.
    public static final double EFFECTS_DIP = 0.2;


    // ==== Constants mirrored in GLSL shaders (GLSL can't import Java constants -- keep these in sync
    // by hand whenever any one of them changes). Each entry's Java declaration links back to this list.
    //   FogPlaneRenderer.NOISE_ANCHOR (4096.0)
    //     == fog_plane.fsh  NOISE_PERIOD_BLOCKS
    //     == fog_vapor.fsh  NOISE_PERIOD_BLOCKS
    //     == noise_field.fsh  NOISE_PERIOD_BLOCKS
    //     == IrisShaderPatcher's NOISE_PERIOD_BLOCKS header line
    //   FogPlaneRenderer.MAX_ENTITY_HOLES (32)
    //     == fog_plane.fsh  entity-hole loop bound (`for (int i = 0; i < 32; i++)`)
    //     == fog_plane.json / fog_plane.fsh  EntityHoles[128] (== MAX_ENTITY_HOLES * 4)
    //     == fogged_iris.glsl  fogged_Holes[32] / its loop bound
    //   Config.DebugView ordinals
    //     == fog_plane.fsh  DebugView uniform (0 = off, then one branch per constant, in order)
    // WaterlineMap's cellsPerBlock resolution is NOT in this list: it's threaded to the shaders as the
    // FoamPixelsPerBlock/PixelsPerBlock uniforms every frame (see FogPlaneRenderer/FogVapor) precisely
    // so it can change at runtime (waterlineCellsPerBlock) without needing a matching shader edit.
    // ====

    /** What the plane shader draws instead of the plane, for diagnosing the render path. */
    public enum DebugView {
        /** Normal rendering. */
        OFF,
        /** Red = foam edge factor, blue = surface-spot shading. */
        FOAM,
        /** The scene-depth snapshot the soft edge samples: grey = depth, blue = nothing behind. */
        SCENE_DEPTH,
        /** The plane's own opacity: green where it is solid (writes depth), red where it is softened. */
        PLANE_OPACITY,
        /** The per-entity dissolve discs (green), as gated by which side the camera is on. */
        DISSOLVE_HOLES,
        /** The raw waterline map: red = distance to a crossing solid/entity, green = to a plant, blue = to something merely near the surface. */
        WATERLINE_MAP,
        /**
         * The ship rooms' depths (ShipPeel), over the whole screen: red where a line of sight goes into a
         * room's air, green where it comes out, blue where it runs through some.
         */
        SHIP_PEEL
    }

    // Config values below are grouped into TOML categories with push/pop. Those calls sit in static
    // blocks so they run in declaration order, interleaved with the field initializers -- Java runs
    // static initializer blocks and static field initializers top-to-bottom (JLS 12.4.2). The two
    // builders are independent, so COMMON and CLIENT sections can interleave freely.

    // ==== common [boundary] : underwater-breathing boundary ====
    static {
        COMMON.comment("Where the boundary sits, how the murk behaves at it, and what it does to the",
                "world underneath. Everything here is shared by the server and its clients: it is",
                "gameplay, not looks.");
        COMMON.push("boundary");
    }

    public static final ModConfigSpec.ConfigValue<List<? extends String>> DIMENSIONS = COMMON
            .comment("Dimension IDs the murk exists in, one per line. An unlisted dimension has no boundary",
                    "at all -- no fog, no plane, no drowning, nothing scoured -- whatever the rest of this",
                    "config says. IDs may omit the 'minecraft:' namespace; \"*\" means every dimension, and an",
                    "empty list none. The karst towers are worldgen, placed by a biome modifier, so where",
                    "they stand is a datapack matter rather than this list.",
                    "Example: dimensions = [\"minecraft:overworld\", \"the_nether\", \"twilightforest:twilight_forest\"]")
            .defineListAllowEmpty("dimensions", Config::defaultDimensions, () -> "minecraft:overworld",
                    o -> o instanceof String s
                            && (s.trim().equals("*") || ResourceLocation.tryParse(withNamespace(s)) != null));

    public static final ModConfigSpec.ConfigValue<List<? extends String>> PLANE_HEIGHT_SCHEDULE = COMMON
            .comment("Breathing-boundary height over time, one \"day=height\" entry per line. The boundary",
                    "is the Y below which the player breathes as if underwater. Height is linearly",
                    "interpolated between listed days; before the first day it holds the first height,",
                    "after the last day it holds the last. Day is the world day count (dayTime / 24000).",
                    "Example: planeHeightSchedule = [\"0=-30\", \"10=40\", \"80=100\"]")
            .defineListAllowEmpty("planeHeightSchedule", Config::defaultSchedule, () -> "0=0",
                    o -> o instanceof String s && parseScheduleEntry(s) != null);

    public static final ModConfigSpec.BooleanValue PLANE_HEIGHT_CYCLE = COMMON
            .comment("On: loop the schedule back and forth (with default days 0/10/80: 0->10->80->10->0->...).",
                    "Off (default): hold the last height after the last day.")
            .define("planeHeightCycle", false);

    public static final ModConfigSpec.DoubleValue OVERDAY_OFFSET_NOON = COMMON
            .comment("Height offset added on top of the scheduled height at noon -- the low point of the",
                    "daily rise and fall.")
            .defineInRange("overdayOffsetNoon", 0.0, -256.0, 256.0);

    public static final ModConfigSpec.DoubleValue OVERDAY_OFFSET_MIDNIGHT = COMMON
            .comment("Height offset added on top of the scheduled height at midnight -- the high point.",
                    "The boundary eases between the two over the day.")
            .defineInRange("overdayOffsetMidnight", 4.0, -256.0, 256.0);

    public static final ModConfigSpec.IntValue FOG_DISTANCE = COMMON
            .comment("Render distance (in blocks) of the thick fog applied while the camera is below the",
                    "breathing boundary. Lower = denser fog / shorter view, like being underwater.")
            .defineInRange("fogDistance", 24, 4, 256);

    public static final ModConfigSpec.DoubleValue FOG_START_RAISE = COMMON
            .comment("Where the murk starts, measured from the visible plane in blocks: positive begins it",
                    "that far ABOVE the surface, 0 exactly at it, negative that far under it. This is the",
                    "line everything asks about which side of the boundary something is on -- the fog, the",
                    "plane, the weather suppression and mob suffocation all move together with it. The",
                    "breathing boundary itself does not move; that is the plane's own height.")
            .defineInRange("fogStartRaise", 0.15, -8.0, 8.0);

    public static final ModConfigSpec.BooleanValue FLIP_FOG = COMMON
            .comment("Flip the murk fog to the other side of the plane. Default (false) fogs BELOW the",
                    "boundary (underwater-style); true fogs ABOVE it instead. Affects the fog only, not",
                    "the breathing boundary.")
            .define("flipFog", false);

    public static final ModConfigSpec.BooleanValue ENABLE_WORLD_CHANGES = COMMON
            .comment("Whether the murk works on the world at all under the boundary. This is the master",
                    "switch over the three below it -- enableExtinguish, enableScour and",
                    "enableTransforms -- and over dropped stacks turning, so off leaves the world exactly",
                    "as it was built: nothing put out, nothing taken, nothing turned into anything else.",
                    "The fog, the plane, the foam and what the murk does to breathing are not affected;",
                    "this is only about blocks and items.",
                    "(Was submergeWorld, which named the feeling rather than the switch.)")
            .define("enableWorldChanges", true);

    public static final ModConfigSpec.IntValue WORLD_CHANGE_SKIP = COMMON
            .comment("Dead zone: the topmost blocks directly under the boundary the murk leaves alone. The",
                    "shallow layer right beneath the plane stays as it was; everything from this offset",
                    "down to the bottom of the world is worked on. (Was submergeSkip.)")
            .defineInRange("worldChangeSkip", 5, 0, 64);

    public static final ModConfigSpec.IntValue WORLD_CHANGE_DELAY = COMMON
            .comment("Seconds the murk works on a block or a dropped stack before it changes: something",
                    "placed, grown or dropped under the boundary steams from its sides for this long, then",
                    "turns. 0 changes it the moment it is found. Fire, lava, torches and devices go out at",
                    "once regardless, and terrain arriving from outside the loaded area is already worked.")
            .defineInRange("worldChangeDelaySeconds", 3, 0, 60);

    public static final ModConfigSpec.BooleanValue ENABLE_EXTINGUISH = COMMON
            .comment("The murk puts fire out under the boundary: loose fire and soul fire vanish, lava",
                    "freezes to obsidian or cobble with a fizz, torches are knocked down, and every device",
                    "in the list below is unlit, its burn timer zeroed and its fuel ejected. Off leaves all",
                    "of it burning. Needs enableWorldChanges.")
            .define("enableExtinguish", true);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> SNUFFED_DEVICES = COMMON
            .comment("Fire-burning devices the murk puts out: each is unlit, its burn timer zeroed and its",
                    "fuel ejected. Each entry is a block id or, with a leading '#', a block tag. '*' matches",
                    "any run of characters in an id, and the 'minecraft:' namespace may be omitted.",
                    "Needs enableWorldChanges.",
                    "This list is ADDED to #fogged:snuffed_devices, which is asked whether or not it is",
                    "named here: that tag is where the mod keeps the burners it knows about -- vanilla's,",
                    "Create's, Cold Sweat's hearth and boiler -- and where a mod with a burner of its own",
                    "adds it. Emptying this list therefore leaves those still going out; to stop that,",
                    "turn off the Device Snuffing datapack, or take them out of the tag with one of your",
                    "own.",
                    "A device that cannot simply be unlit is still snuffed through this list: Cold Sweat's",
                    "hearth has its tick held by a mixin, which asks this same list which devices are the",
                    "murk's.",
                    "Example: snuffedDevices = [\"furnace\", \"#fogged:snuffed_devices\", \"create:lit_*\"]")
            .defineListAllowEmpty("snuffedDevices", Config::defaultSnuffedDevices, () -> "minecraft:furnace",
                    o -> o instanceof String s && !s.isBlank());

    public static final ModConfigSpec.BooleanValue ENABLE_SCOUR = COMMON
            .comment("The murk takes things out under the boundary: everything in the list below, broken",
                    "without drops, and farmland, which reverts to dirt and takes whatever was planted on",
                    "it. Off leaves them all standing. Needs enableWorldChanges.")
            .define("enableScour", true);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> SCOURED_BLOCKS = COMMON
            .comment("Blocks the murk takes out under the boundary, broken without drops. The vegetation",
                    "it wilts lives here rather than in code, so a pack can spare a plant or wilt one of",
                    "its own; fires, lava, torches, devices and farmland are still built in.",
                    "Each entry is a block id or, with a leading '#', a block tag. '*' matches any run of",
                    "characters in an id, and the 'minecraft:' namespace may be omitted.",
                    "This list is ADDED to #fogged:scoured, which is asked whether or not it is named",
                    "here: that tag is where the mod keeps the plants it wilts, and where another mod adds",
                    "its own. Emptying this list therefore leaves those still wilting; to stop that, turn",
                    "off the Plant Scouring datapack, or spare a block with #fogged:scour_immune.",
                    "Needs enableWorldChanges.",
                    "Example: scouredBlocks = [\"cobweb\", \"#minecraft:banners\", \"create:*_casing\"]")
            .defineListAllowEmpty("scouredBlocks", Config::defaultScouredBlocks, () -> "minecraft:cobweb",
                    o -> o instanceof String s && !s.isBlank());

    public static final ModConfigSpec.BooleanValue SCOUR_ALL_PLANTS = COMMON
            .comment("Everything that grows goes under the boundary, whatever mod it is from and whatever",
                    "it is called: flowers, saplings, grasses, crops, mushrooms, vines, kelp, cane, bamboo,",
                    "cactus and leaves, judged by what a block IS rather than by its id -- so a plant from",
                    "Biomes O' Plenty or Oh The Biomes We've Gone wilts like a vanilla one without being",
                    "listed. Off leaves the list above to name each one. Needs enableScour.")
            .define("scourAllPlants", true);

    public static final ModConfigSpec.BooleanValue ENABLE_TRANSFORMS = COMMON
            .comment("Master switch for the transforms list below: off and the murk changes nothing into",
                    "anything -- no copper weathering, no coal ore going back to stone, no dropped stack",
                    "turning over. The list is left as it is, so this can be flipped back without losing",
                    "it, and JEI stops listing the conversions while it is off. What the murk takes",
                    "outright (scouredBlocks) and what it snuffs are not affected. Needs enableWorldChanges.")
            .define("enableTransforms", true);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> TRANSFORMS = COMMON
            .comment("What the murk turns things into under the boundary, one entry per line. One list for",
                    "everything: blocks it finds placed, and stacks dropped in it.",
                    "",
                    "  [count] from = [count] to [@depth] [!silent]",
                    "",
                    "FROM: a block id, an item id, an id with '*' wildcards, or a '#' tag -- or several of",
                    "  those separated by commas, which is one line for a whole family. Every other part of",
                    "  the line applies to the whole of it: one count, one depth, one !silent, covering each",
                    "  id in the list. Whatever it names",
                    "  is converted -- placed blocks if it names a block, dropped stacks if it names an",
                    "  item, both if it names both. The 'minecraft:' namespace may be left off.",
                    "TO: one id, no wildcards and no tag. Name a BLOCK and a placed block is replaced by it,",
                    "  keeping every property the two share (a stair its facing, a door its hinge). Name an",
                    "  ITEM that is not a block and the placed block breaks and drops it instead.",
                    "COUNTS: a number before either id. \"4 diamond=2 dirt\" takes four out of a dropped",
                    "  stack and leaves two, over and over, while at least four are left; a remainder stays",
                    "  as it was. Both default to 1, and neither may exceed 64.",
                    "  Counts are about STACKS. An entry that asks for several of something, or gives back",
                    "  several of a block, does not touch placed blocks at all -- you cannot take four of",
                    "  a block that is standing there, nor put three in the space it occupies, and the",
                    "  murk is not going to break it to make the numbers work. What is standing is left to",
                    "  the rules below. The one exception is a count on an ITEM target: that is how many",
                    "  drop when the block breaks, which is what such an entry asks for anyway.",
                    "@N: only convert at least N blocks BELOW the surface. Measured from the surface, so it",
                    "  moves with the boundary rather than sitting at a fixed Y. Default 0, anywhere the",
                    "  scour reaches; at most 512.",
                    "!silent: keep this one out of JEI. Everything else is listed there under \"Murk",
                    "  Conversion\", with any depth it asks for drawn on the picture.",
                    "",
                    "Examples:",
                    "  \"minecraft:coal_ore=minecraft:stone !silent\"   ore back to the rock it sat in",
                    "  \"copper_block=oxidized_copper\"                 weathered right through, listed in JEI",
                    "  \"moss_block=coarse_dirt @50\"                   only fifty blocks down or deeper",
                    "  \"4 minecraft:diamond=2 minecraft:dirt\"         four diamonds become two dirt",
                    "  \"#minecraft:leaves=1 minecraft:stick !silent\"  every leaf breaks into one stick",
                    "  \"create:*_casing=minecraft:mud @20\"            wildcards match a whole family",
                    "  \"copper_block,exposed_copper=oxidized_copper\"  so do commas, for what globs cannot",
                    "",
                    "SEQUENCES: blocks standing on one another, joined by '+' from the bottom up, turn",
                    "  together -- and only together, so a rule can hang on what a block stands under or on.",
                    "  Each '+' on the left needs one on the right, giving what that block becomes; '~' on",
                    "  the right leaves that one as it is, so it is only a condition. No counts. Sequences",
                    "  go before every other entry, and are found from whichever of their blocks the murk",
                    "  reaches first.",
                    "  \"farmland+#crops=dead_brain_coral_block+dead_brain_coral\"  a farm dies as a reef",
                    "  \"#sand+cactus=~+dead_bush\"                     a cactus on sand dries to a bush",
                    "  A datapack can say more -- blocks beside each other, facing any way -- as a",
                    "  fogged:murk_sequence recipe: {\"type\": \"fogged:murk_sequence\", \"rotate\": true,",
                    "  \"pattern\": [{\"from\": \"#logs\"}, {\"offset\": [1, 0, 0], \"from\": \"torch\",",
                    "  \"to\": \"stick\"}]} -- a part with no \"to\" is a condition, and one with no",
                    "  \"offset\" sits on top of the one before it.",
                    "",
                    "Applied before the built-in scour, so an entry here overrides what the murk would",
                    "otherwise do to that block. A transform whose result matches another rule is itself",
                    "converted on the next pass, so do not point one at something another rule takes.",
                    "Empty by default: everything the mod itself turns over is in its own datapacks now",
                    "(Grass Scourch, Moss Scourch, Copper Oxidation, Silverfish Suffocation, Coal",
                    "Remover), each one a switch in the pack list rather than lines to delete here.",
                    "A datapack or another mod can ship conversions of its own instead of asking for this",
                    "list to be edited: a recipe file, data/<namespace>/recipe/<name>.json, of type",
                    "fogged:murk_transform, with the same parts under JSON names --",
                    "{\"type\": \"fogged:murk_transform\", \"from\": [\"minecraft:copper_block\"],",
                    " \"to\": \"minecraft:oxidized_copper\", \"depth\": 0, \"silent\": false}.",
                    "They reload with /reload and are shown in JEI like these. Where both name the same",
                    "block this list wins, so a pack can always argue with what a mod ships.",
                    "Needs enableWorldChanges.")
            .defineListAllowEmpty("transforms", Config::defaultTransforms,
                    () -> "minecraft:coal_ore=minecraft:stone !silent",
                    o -> o instanceof String s
                            && (isSequence(s) ? parseSequence(s) != null : parseTransform(s) != null));

    static { COMMON.pop(); }   // [boundary]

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
                    "boundary moved off it.")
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

    static { COMMON.pop(); }   // [datapacks]

    // Keyed by the pack's folder name, which is what its recipes name in their condition (see
    // PackEnabledCondition). Declared after the switches so they are assigned by the time it is built.
    private static final java.util.Map<String, ModConfigSpec.BooleanValue> PACK_SWITCHES = java.util.Map.of(
            "grass_scourch", PACK_GRASS_SCOURCH,
            "moss_scourch", PACK_MOSS_SCOURCH,
            "copper_oxidation", PACK_COPPER_OXIDATION,
            "silverfish_suffocation", PACK_SILVERFISH_SUFFOCATION,
            "coal_remover", PACK_COAL_REMOVER,
            "dead_farms", PACK_DEAD_FARMS);

    /**
     * Whether one of the mod's own conversion packs is switched on here. A pack this does not know is
     * allowed: the switches are the mod's own, and a pack someone else added is theirs to manage.
     */
    public static boolean packEnabled(String pack) {
        ModConfigSpec.BooleanValue value = PACK_SWITCHES.get(pack);
        return value == null || value.get();
    }

    // ==== common [compat] : what the murk does inside other mods ====
    static {
        COMMON.comment("What the murk does inside other mods: to the survival mods that measure a player,",
                "and to Sable's ships and contraptions. Each value is read only when its mod is",
                "installed, and does nothing without it.");
        COMMON.push("compat");
    }

    public static final ModConfigSpec.DoubleValue MURK_THIRST_SCALE = COMMON
            .comment("With Thirst Was Taken installed: how fast a player under the boundary loses water,",
                    "as a share of the usual rate. The murk is a wet place; 0.25 means a quarter of the",
                    "usual thirst. 1 leaves thirst alone. Nothing happens without that mod.")
            .defineInRange("murkThirstScale", 0.25, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue MURK_COLDNESS = COMMON
            .comment("With Cold Sweat installed: how much colder it is for a player under the boundary, as",
                    "the share of the world's warmth the murk takes away. Warmth here is the world",
                    "temperature's margin above Cold Sweat's minimum habitable temperature, so 0.1667",
                    "(a sixth) takes a sixth of that -- always colder, never below the line the world was",
                    "already at. 0 leaves the temperature alone. Nothing happens without that mod.")
            .defineInRange("murkColdness", 1.0 / 6.0, 0.0, 1.0);

    public static final ModConfigSpec.BooleanValue SABLE_BUOYANCY = COMMON
            .comment("Ships and contraptions float on the murk as they would on water: each float block of",
                    "the hull (see sableFloatBlocks) under the surface is pushed back up by the murk it",
                    "displaces, and what is under it is dragged as through a fluid. Ignored while flipFog",
                    "is on -- murk overhead is no surface to float on. Needs Sable.")
            .define("sableBuoyancy", true);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> SABLE_FLOAT_BLOCKS = COMMON
            .comment("The blocks that hold a ship up, and how strongly each one does, as \"block=strength\":",
                    "only these displace murk, so a hull floats on what it is built to float on and the rest",
                    "of what is on board is only weight. Strength multiplies sableMurkDensity for that block",
                    "alone -- 2 lifts twice as hard as 1, 0.5 half -- and may be left off for 1.",
                    "Strength may also be \"weight\" (or \"mass\"), which is Sable's own mass for that block:",
                    "the block then carries exactly itself, whatever a pack has weighed it at, so a heavy",
                    "block lifts as much as it costs. \"weight*2\" carries twice itself, \"weight*0.5\" half,",
                    "and a hull of blocks written \"weight\" hangs wherever it is left however it is built.",
                    "Each entry is a block id or, with a leading '#', a block tag. '*' matches any run of",
                    "characters in an id (tags are matched whole), and the 'minecraft:' namespace may be",
                    "omitted. Where entries overlap the strongest wins. An empty list floats nothing.",
                    "The default is wool, named here so it can be argued with, plus the mod's own",
                    "#fogged:floats, which ships empty for a mod with a hull material of its own to add",
                    "itself to. Anything joining that tag floats at strength 1; a strength other than 1 has",
                    "to be written here, since a tag cannot carry one.",
                    "Example: sableFloatBlocks = [\"#minecraft:wool=1\", \"oak_planks=weight\", \"create:*_casing=weight*2\"]")
            .defineListAllowEmpty("sableFloatBlocks", Config::defaultSableFloatBlocks, () -> "#minecraft:wool=1",
                    o -> o instanceof String s && parseFloatBlock(s) != null);

    public static final ModConfigSpec.DoubleValue SABLE_MURK_DENSITY = COMMON
            .comment("How dense the murk is, in Sable's units, where a plain block has mass 1 and volume 1:",
                    "one submerged float block holds up this much of the ship's mass, so at 1.5 every three",
                    "blocks of wool carry four plain blocks' worth. Raise it to float a ship on less wool.",
                    "0 is no buoyancy.")
            .defineInRange("sableMurkDensity", 1.5, 0.0, 64.0);

    public static final ModConfigSpec.DoubleValue SABLE_MURK_DRAG = COMMON
            .comment("How much of a submerged hull's speed the murk takes per second, at the point where all",
                    "of its float blocks are under. At 0 it is frictionless and a ship dropped in bobs",
                    "forever. Only hulls: what swims and walks through the murk is not held back by it.")
            .defineInRange("sableMurkDrag", 2.0, 0.0, 20.0);

    public static final ModConfigSpec.DoubleValue SABLE_MURK_SPIN_DRAG = COMMON
            .comment("The same for a submerged hull's spin: what stops a ship rolling on once the murk has",
                    "righted it.")
            .defineInRange("sableMurkSpinDrag", 3.0, 0.0, 20.0);

    public static final ModConfigSpec.IntValue SABLE_BUOYANCY_PROBES = COMMON
            .comment("How many float blocks of one hull the murk is measured against at most; a ship with more",
                    "sampled instead of walked block by block. The cost ceiling per ship per physics step,",
                    "not a size limit: lower it if ships cost too much tick time, raise it if a large hull",
                    "floats unevenly.")
            .defineInRange("sableBuoyancyProbes", 512, 16, 8192);

    static { COMMON.pop(); }   // [compat]

    // ==== client [compat] : how other mods' things are drawn at the boundary ====
    static {
        CLIENT.comment("How other mods' things are drawn where they meet the murk; read only when that mod",
                "is installed. The gameplay half of the same compatibility is in the common config's",
                "own [compat].");
        CLIENT.push("compat");
    }

    public static final ModConfigSpec.BooleanValue SABLE_FOAM = CLIENT
            .comment("Foam around Sable's sub-levels (ships / contraptions) where they cross the boundary:",
                    "the painted ring over the whole of what a hull touches, and spray along its waterline.",
                    "Needs Sable.")
            .define("sableFoam", true);

    public static final ModConfigSpec.BooleanValue DISTANT_HORIZONS = CLIENT
            .comment("Carry the murk out over Distant Horizons' LODs: the surface, its foam and the mist",
                    "reach them and are cut by them, and they are hidden while the camera is in the murk.",
                    "Off, the surface stops at the render distance and LODs are drawn as if it were not",
                    "there. Needs Distant Horizons 3.3.0 or newer, and no shader pack.")
            .define("distantHorizons", true);

    static { CLIENT.pop(); }   // [compat]

    // ==== common [suffocation] : what the murk does to the things breathing in it ====
    static {
        COMMON.comment("What the murk does to the things breathing in it -- players and mobs -- and how",
                "much worse that gets with depth.");
        COMMON.push("suffocation");
    }

    public static final ModConfigSpec.BooleanValue PLAYER_SUFFOCATION = COMMON
            .comment("Whether players drown under the breathing boundary: their air bar drains at",
                    "airLossPerTick and runs out into drowning damage. Off lets them breathe under the",
                    "fog freely, leaving only the fog itself. Mobs are unaffected either way.")
            .define("playerSuffocation", true);

    public static final ModConfigSpec.IntValue AIR_LOSS_PER_TICK = COMMON
            .comment("Air a player loses per tick (out of 300) while below the breathing boundary.",
                    "Higher = drown faster.")
            .defineInRange("airLossPerTick", 1, 1, 300);

    public static final ModConfigSpec.BooleanValue DEPTH_SCALING = COMMON
            .comment("Make the murk bite harder the deeper you go: air drains faster and nozzle-filter",
                    "breathing spheres shrink, by depthScalingPercent for every depthScalingBlocks below",
                    "the boundary. Off = the same everywhere below it.")
            .define("depthScaling", true);

    public static final ModConfigSpec.DoubleValue DEPTH_SCALING_BLOCKS = COMMON
            .comment("How many blocks below the boundary count as one step of depth. Each step makes the",
                    "murk bite harder by depthScalingPercent: air drains faster and nozzle-filter",
                    "breathing spheres shrink. Smaller = the depth tells on you sooner.",
                    "No effect with depthScaling off.")
            .defineInRange("depthScalingBlocks", 5.0, 0.0, 512.0);

    public static final ModConfigSpec.DoubleValue DEPTH_SCALING_PERCENT = COMMON
            .comment("Per depth step, the percent air loss goes up by and the nozzle-filter sphere radius",
                    "goes down by. The steps compound (default 5 blocks / 5%: -10 blocks = air x1.05^2,",
                    "radius x0.95^2), and partial steps count, so the change is gradual.")
            .defineInRange("depthScalingPercent", 5.0, 0.0, 100.0);

    public static final ModConfigSpec.BooleanValue MOB_SUFFOCATION = COMMON
            .comment("Whether the murk suffocates non-allowed mobs: they cannot spawn on the fogged side",
                    "and take damage once they have been under it past mobSuffocateDelaySeconds.",
                    "Off lets any mob live under the fog. Players are unaffected either way.")
            .define("mobSuffocation", true);

    public static final ModConfigSpec.BooleanValue MOB_SPAWNS_IN_SPHERES = COMMON
            .comment("Whether nozzle-filter breathing spheres are exempt from the spawn ban above: on,",
                    "a mob may spawn inside a sphere under the fog like anywhere above the boundary, and",
                    "only starts suffocating once it leaves. Off keeps the ban over the whole fogged side.",
                    "No effect with mobSuffocation off.")
            .define("mobSpawnsInBreathingSpheres", true);

    public static final ModConfigSpec.BooleanValue MOB_ESCAPE = COMMON
            .comment("Whether a non-allowed mob caught under the fog runs for air: it heads for the nearest",
                    "nozzle-filter breathing sphere, or climbs towards the boundary when none is near.",
                    "This is an ordinary AI goal driving the mob's own pathfinding, so modded mobs handle it",
                    "with their own movement. Off = mobs stay put and drown where they stand.",
                    "No effect with mobSuffocation off.")
            .define("mobEscape", true);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> ALLOWED_MOBS = COMMON
            .comment("What is allowed to live under the fog (on the murk side of the boundary). Anything",
                    "NOT listed cannot spawn there and starts taking damage after mobSuffocateDelaySeconds",
                    "submerged. Each entry is an entity-type id or, with a leading '#', an entity-type tag,",
                    "and the 'minecraft:' namespace may be omitted.",
                    "The default is the warden, named here so it can be argued with, plus the mod's own",
                    "#fogged:breathes_murk, which ships empty for a mod whose creature belongs down there",
                    "to add itself to. A pack that wants the sea to live can add #minecraft:aquatic in one",
                    "line rather than naming every fish.",
                    "Example: allowedMobs = [\"#fogged:breathes_murk\", \"#minecraft:aquatic\", \"axolotl\"]")
            .defineListAllowEmpty("allowedMobs", Config::defaultAllowedMobs, () -> "minecraft:cod",
                    o -> o instanceof String s && !s.isBlank()
                            && ResourceLocation.tryParse(withNamespace(s.startsWith("#") ? s.substring(1) : s)) != null);

    public static final ModConfigSpec.IntValue MOB_SUFFOCATE_DELAY = COMMON
            .comment("Seconds a non-allowed mob can stay under the fog before it starts taking damage.")
            .defineInRange("mobSuffocateDelaySeconds", 5, 0, 600);

    public static final ModConfigSpec.DoubleValue MOB_SUFFOCATE_DAMAGE = COMMON
            .comment("Damage dealt to a non-allowed mob each second once it has been under the fog past",
                    "the delay. 2.0 = one heart per second.")
            .defineInRange("mobSuffocateDamage", 2.0, 0.0, 1000.0);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> FOG_WALKER_FILTER_BLACKLIST = COMMON
            .comment("Intake filters (intakeFilters) that will not fit into a fog walker: each entry an item",
                    "id or, with a leading '#', an item tag. A fitted filter catches one block of murk per",
                    "second its wearer breathes the murk through it -- faster deeper down, as the air loss",
                    "goes (depthScaling) -- so its capacity is how many seconds it lasts at the boundary.",
                    "Clogged, it lets no air through anywhere until it is changed.",
                    "Example: fogWalkerFilterBlacklist = [\"minecraft:sponge\", \"#minecraft:wool\"]")
            .defineListAllowEmpty("fogWalkerFilterBlacklist", () -> List.of(), () -> "minecraft:sponge",
                    o -> o instanceof String str && ResourceLocation.tryParse(
                            withNamespace(str.trim().startsWith("#") ? str.trim().substring(1) : str.trim())) != null);

    /** True when {@code stack} is an intake filter the blacklist lets into a fog walker. */
    public static boolean fitsFogWalker(net.minecraft.world.item.ItemStack stack) {
        if (filterCapacity(stack) < 0) {
            return false;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        for (String raw : synced(FOG_WALKER_FILTER_BLACKLIST)) {
            String s = raw.trim();
            boolean tag = s.startsWith("#");
            ResourceLocation entry = ResourceLocation.tryParse(withNamespace(tag ? s.substring(1) : s));
            if (entry != null && (tag ? stack.is(TagKey.create(Registries.ITEM, entry)) : entry.equals(id))) {
                return false;
            }
        }
        return true;
    }

    static { COMMON.pop(); }   // [suffocation]

    // ==== common [compressor] : air compressors and the sealed rooms they hold ====
    static {
        COMMON.comment("Air compressors: set one into the wall of a sealed room, outlet in, with an air intake",
                "on its back (or ducted to it) drawing from outside the murk or through a wool filter, and it",
                "pumps the murk out. Duct cells count as room. The room fills from the outlet outward and is",
                "breathable wherever the air has reached; a leak, or a room too big to hold, floods it.",
                "A wall seals where a block's collision shape covers the whole face between two cells.");
        COMMON.push("compressor");
    }

    public static final ModConfigSpec.IntValue COMPRESSOR_VOLUME = COMMON
            .comment("Blocks of room one compressor holds at full power; several opening into one room add",
                    "up (two hold 200 at the default). A room bigger than the compressors hold",
                    "keeps air in its top, down as far as they reach; only the space under the murk's",
                    "surface counts.")
            .defineInRange("compressorVolumePerFace", 100, 8, 1_000_000);

    public static final ModConfigSpec.IntValue COMPRESSOR_FILL_RATE = COMMON
            .comment("Blocks of room one compressor pressurizes per second, scaled by power like the",
                    "volume. The room is breathable wherever the air has reached so far. One intake supplies",
                    "just this much air: one intake to a compressor fills at full speed (less for ducts",
                    "between, intakeDuctLossPercent, and through a filter for depth, depthScalingPercent).")
            .defineInRange("compressorFillRate", 80, 1, 100_000);

    public static final ModConfigSpec.DoubleValue COMPRESSOR_DRAIN_RATE = COMMON
            .comment("Blocks of a sealed room's air lost per second when no clean air comes in -- no intake,",
                    "intakes in the murk unfiltered, filters clogged -- or while it is too big for its",
                    "compressors. A redstone signal stopping them vents it ten times as fast, to cycle an",
                    "airlock. Always farthest from the outlet first; the room fills back up after.",
                    "0 = the room keeps its air for as long as its compressors run.")
            .defineInRange("compressorDrainRate", 2.0, 0.0, 100_000.0);

    /** How much faster a redstone stop vents a room than it drains starved of air. */
    public static final double VENT_FACTOR = 10.0;

    public static final ModConfigSpec.DoubleValue COMPRESSOR_BREACH_STALL = COMMON
            .comment("Seconds a breach stalls a room's compressors at the least: a door opened onto the murk, a",
                    "wall broken, a ship lifted off the room it roofed. The stall doubles for every",
                    "compressorBreachStallDoubling blocks of air the room held when it went, up to ten minutes.",
                    "Stalled, they pump nothing, and the room cannot be filled again until they have spooled",
                    "back up. Air let out slowly costs nothing -- a room starved of air, or vented by redstone",
                    "like an airlock. 0 = a breach costs nothing.")
            .defineInRange("compressorBreachStall", 10.0, 0.0, 600.0);

    public static final ModConfigSpec.IntValue COMPRESSOR_BREACH_STALL_DOUBLING = COMMON
            .comment("Blocks of air lost in a breach that double its stall. At the defaults a 100 block room",
                    "stalls 20 seconds, 300 blocks 80 seconds, and 600 or more the full ten minutes.")
            .defineInRange("compressorBreachStallDoubling", 100, 1, 1_000_000);

    public static final ModConfigSpec.DoubleValue INTAKE_DUCT_LOSS = COMMON
            .comment("Percent of an intake's flow lost for every air duct between it and its compressor.",
                    "Compounds: 20 ducts at 2 percent leave two thirds of it.")
            .defineInRange("intakeDuctLossPercent", 2.0, 0.0, 100.0);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> INTAKE_FILTERS = COMMON
            .comment("What an air intake takes as a filter, and how much it holds: each entry an item id or,",
                    "with a leading '#', an item tag, then '=' and its capacity -- the blocks of murk it cleans",
                    "out of the air before it is clogged and must be changed. 0 = never clogs. Only items that",
                    "place a full block count, whatever is listed. The first entry that matches wins. The",
                    "air a compressor draws is shared among its intakes by their flow; an intake drawing",
                    "clean air out of the murk pollutes no filter.",
                    "Example: intakeFilters = [\"#minecraft:wool=2000\", \"minecraft:sponge=8000\"]")
            .defineListAllowEmpty("intakeFilters", () -> List.of("#minecraft:wool=2000"), () -> "minecraft:white_wool=2000",
                    o -> o instanceof String s && parseFilter(s) != null);

    public static final ModConfigSpec.DoubleValue FILTER_CLEAN_RATE = COMMON
            .comment("Blocks of murk a filter sheds per second out of the murk -- in an intake whose mouth is",
                    "out of it, or set down as a block above it: pollution degrades in clean air, and a",
                    "clogged filter clears and lets air through again. 0 = filters stay as dirty as they are.")
            .defineInRange("intakeFilterCleanRate", 5.0, 0.0, 100_000.0);

    /**
     * The colour a filter darkens toward as it fills with murk, 0xRRGGBB: the murk's own -- the fog plane's
     * colour ({@link #PLANE_COLOR}) -- so a polluted filter shows the murk caught in it. Client side.
     */
    public static int filterPollutionColor() {
        float[] c = planeColor();
        return ((int) (c[0] * 255) << 16) | ((int) (c[1] * 255) << 8) | (int) (c[2] * 255);
    }

    private record FilterEntry(ResourceLocation id, boolean tag, int capacity) {}

    // "id=capacity" or "#tag=capacity"; null when it does not read.
    private static FilterEntry parseFilter(String raw) {
        String s = raw.trim();
        int eq = s.lastIndexOf('=');
        if (eq <= 0) {
            return null;
        }
        boolean tag = s.startsWith("#");
        ResourceLocation id = ResourceLocation.tryParse(withNamespace(s.substring(tag ? 1 : 0, eq).trim()));
        int capacity;
        try {
            capacity = Integer.parseInt(s.substring(eq + 1).trim());
        } catch (NumberFormatException e) {
            return null;
        }
        return id == null || capacity < 0 ? null : new FilterEntry(id, tag, capacity);
    }

    private static List<? extends String> cachedFilterList;
    private static List<FilterEntry> filterEntries = List.of();

    /**
     * The capacity of {@code stack} as an intake filter, in blocks of murk ({@link #INTAKE_FILTERS}): 0
     * for one that never clogs, -1 when it is no filter at all -- not listed, or not a full block.
     */
    public static int filterCapacity(net.minecraft.world.item.ItemStack stack) {
        if (stack.isEmpty() || !(stack.getItem() instanceof net.minecraft.world.item.BlockItem block)
                || !block.getBlock().defaultBlockState().isCollisionShapeFullBlock(
                        net.minecraft.world.level.EmptyBlockGetter.INSTANCE, net.minecraft.core.BlockPos.ZERO)) {
            return -1;
        }
        List<? extends String> raw = INTAKE_FILTERS.get();
        if (raw != cachedFilterList) {
            List<FilterEntry> entries = new ArrayList<>();
            for (String s : raw) {
                FilterEntry e = parseFilter(s);
                if (e != null) {
                    entries.add(e);
                }
            }
            filterEntries = List.copyOf(entries);
            cachedFilterList = raw;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        for (FilterEntry e : filterEntries) {
            if (e.tag() ? stack.is(TagKey.create(Registries.ITEM, e.id())) : e.id().equals(id)) {
                return e.capacity();
            }
        }
        return -1;
    }

    public static final ModConfigSpec.DoubleValue COMPRESSOR_HOLD_FE = COMMON
            .comment("FE an FE compressor spends per tick for every block of room it holds. A room of",
                    "1000 blocks at 0.5 costs 500 FE a tick. One that cannot be paid in full holds that share",
                    "of its room, and lets the room go when it is too big for what is left.")
            .defineInRange("compressorHoldFePerBlock", 0.5, 0.0, 1000.0);

    public static final ModConfigSpec.DoubleValue COMPRESSOR_FILTER_FE = COMMON
            .comment("FE an FE compressor spends, once, for every block of room it pumps the murk out of.",
                    "Filling stops while it cannot pay, and carries on when it can.")
            .defineInRange("compressorFilterFePerBlock", 2.0, 0.0, 100000.0);

    public static final ModConfigSpec.DoubleValue KINETIC_STRESS_PER_BLOCK = COMMON
            .comment("Stress (SU) a kinetic air compressor puts on its network for every block of room it",
                    "holds -- the same at any speed: a 1000-block room at 0.5 costs 500 SU. Filling a room",
                    "costs four times holding it, so the load drops once the room is full. It runs at",
                    "Create's medium speed or faster, and not at all below. Only with Create installed.")
            .defineInRange("kineticStressPerBlock", 0.5, 0.0, 1000.0);

    public static final ModConfigSpec.DoubleValue AIRTIGHT_GRACE = COMMON
            .comment("Seconds a player keeps breathing a sealed room's air after leaving it -- out of the",
                    "door, or the room flooding round them. It fades out exponentially, so a doorway or",
                    "a door swinging does not flicker the air bar. 0 = the murk bites the moment they leave.")
            .defineInRange("airtightGraceSeconds", 2.0, 0.0, 60.0);

    static { COMMON.pop(); }   // [compressor]

    // ==== common [pockets] : air the rising murk traps on its own ====
    static {
        COMMON.comment("Air pockets: the murk is heavier than air, so when its surface rises over a space that",
                "holds air -- a house, a diving bell, a cave -- the air stays in it, as it does in a diving",
                "bell, without any compressor. It keeps above the top of the space's lowest opening; a space",
                "with no opening at all keeps all of it. The deeper the pocket's air lies, the more the murk",
                "squeezes it, down to a floor; an air compressor in it pushes the murk back out.");
        COMMON.push("pockets");
    }

    public static final ModConfigSpec.BooleanValue ENABLE_AIR_POCKETS = COMMON
            .comment("Trap air in the spaces the rising murk closes off. Off, only a compressor's room holds air",
                    "under the surface, as before.")
            .define("enableAirPockets", true);

    public static final ModConfigSpec.DoubleValue POCKET_DEPTH_PER_ATMOSPHERE = COMMON
            .comment("Blocks of murk over a pocket's air line that add one more atmosphere of pressure on it.",
                    "Air takes up as much less room as the pressure is more (Boyle's law): one of these deep,",
                    "a pocket's air is squeezed into half its room -- or as far as pocketMinVolume lets it.",
                    "Lower squeezes pockets harder, closer to the surface.")
            .defineInRange("pocketDepthPerAtmosphere", 24.0, 1.0, 1024.0);

    public static final ModConfigSpec.DoubleValue POCKET_MIN_VOLUME = COMMON
            .comment("The least share of the room its trapped air first took up that a pocket's air is",
                    "squeezed into, however deep it goes. 0.75 = the murk floods at most the bottom quarter of",
                    "it. 1 = air is never squeezed.")
            .defineInRange("pocketMinVolume", 0.75, 0.05, 1.0);

    public static final ModConfigSpec.IntValue POCKET_MAX_VOLUME = COMMON
            .comment("Blocks of room in the biggest space that traps air. A bigger one -- a cave system, a",
                    "whole mountain hollowed out -- floods as before.")
            .defineInRange("pocketMaxVolume", 4096, 1, 262_144);

    public static final ModConfigSpec.IntValue POCKET_SCAN_BUDGET = COMMON
            .comment("Blocks of room the search for trapped air walks per tick, at most. A rising surface",
                    "over a whole town is worked through over several ticks rather than all in one.")
            .defineInRange("pocketScanBudget", 20_000, 256, 1_000_000);

    static { COMMON.pop(); }   // [pockets]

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

    public static final ModConfigSpec.IntValue PILLAR_RIDGE_LENGTH_MIN = COMMON
            .comment("Shortest a ridge may run, in blocks, end to end.")
            .defineInRange("pillarRidgeLengthMin", 400, 32, 20000);

    public static final ModConfigSpec.IntValue PILLAR_RIDGE_LENGTH_MAX = COMMON
            .comment("Longest a ridge may run, in blocks. Clamped up to the minimum if set below it.",
                    "A ridge is free to be longer than the spacing between groups -- it is laid out from",
                    "its own midpoint rather than inside a patch -- so a long one will run past its",
                    "neighbours, which is what makes it read as a coastline rather than a clump.")
            .defineInRange("pillarRidgeLengthMax", 1000, 32, 20000);

    public static final ModConfigSpec.IntValue PILLAR_ISLE_RADIUS = COMMON
            .comment("How far from its middle a cluster of isles scatters its towers, in blocks.")
            .defineInRange("pillarIsleRadius", 80, 16, 2000);

    public static final ModConfigSpec.DoubleValue PILLAR_DENSITY = COMMON
            .comment("How thickly a CLUSTER packs its isles, 0 to 1 -- the chance that any one spot in it",
                    "raises a tower. Ridges ignore this: a crest is continuous by definition, and only",
                    "notches itself here and there.")
            .defineInRange("pillarDensity", 0.45, 0.0, 1.0);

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

    public static final ModConfigSpec.IntValue PILLAR_LEDGES = COMMON
            .comment("Most flat shelves a tower may carry on its flanks. Each is a level bench a few",
                    "blocks thick jutting from one side, which is where the greenery below gets a footing;",
                    "0 leaves the flanks sheer.")
            .defineInRange("pillarLedges", 4, 0, 12);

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

    public static final ModConfigSpec.IntValue PILLAR_BASE_EROSION = COMMON
            .comment("How far a tower's debris skirt spreads where it meets the ground, in blocks.",
                    "Without one a tower is a shape stamped through the landscape, meeting it at a hard",
                    "vertical seam that reads as a build rather than as rock; the skirt is the scree that",
                    "would have come off it, piled where it fell so the two run into each other.",
                    "It beds on the sea floor, not on the water or the ice above it, so a tower standing",
                    "out of a lake or a frozen ocean gets its skirt down where the rock is.",
                    "0 leaves the seam bare.")
            .defineInRange("pillarBaseErosion", 6, 0, 16);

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

    public static final ModConfigSpec.IntValue PILLAR_GREENERY_DEPTH = COMMON
            .comment("How far below the murk's high-water mark greenery still grows, in blocks. Deeper",
                    "shelves are left bare: the murk scours flora under the boundary anyway, so growing it",
                    "down there only to have it stripped is wasted worldgen.")
            .defineInRange("pillarGreeneryDepth", 24, 0, 384);

    static { COMMON.pop(); }   // [pillars.surface]

    static { COMMON.pop(); }   // [pillars]

    // ==== client [plane] : separation plane (and its cold-vapour layer) ====
    static {
        CLIENT.comment("The murk's visible surface: its colour, the foam along its waterline, and how it",
                "meets the blocks that cross it. Client-side, so a server cannot dictate any of it.");
        CLIENT.push("plane");
    }

    public static final ModConfigSpec.BooleanValue RENDER_PLANE = CLIENT
            .comment("Whether to render the semi-transparent separation plane at the breathing boundary.")
            .define("renderPlane", true);

    public static final ModConfigSpec.IntValue PLANE_COLOR = CLIENT
            .comment("Separation plane colour, as a packed ARGB integer (a colour picker edits this",
                    "directly). The alpha channel is ignored: the plane is always drawn opaque so it",
                    "reads as the same dense fog you see beneath it. Default is hex FF406440.")
            .defineInRange("planeColor", 0xFF406440, Integer.MIN_VALUE, Integer.MAX_VALUE);

    public static final ModConfigSpec.IntValue FOAM_COLOR = CLIENT
            .comment("Foam colour, as a packed ARGB integer. Alpha scales how strongly the foam shows.",
                    "Default is hex FF70947A.")
            .defineInRange("foamColor", 0xFF70947A, Integer.MIN_VALUE, Integer.MAX_VALUE);

    public static final ModConfigSpec.DoubleValue FOAM_WIDTH = CLIENT
            .comment("How far (in blocks) the white foam reaches from where the plane meets blocks and",
                    "entities. 0 disables the foam; larger = wider foam band around every edge.")
            .defineInRange("foamWidth", 2.25, 0.0, 8.0);

    public static final ModConfigSpec.DoubleValue FOAM_REACH = CLIENT
            .comment("How far (in blocks) above and below the plane something still raises foam. At the",
                    "plane itself the ring is full strength and it fades to nothing at this distance, so",
                    "a block or a mob just clear of the surface still marks it, faintly. 0 restricts the",
                    "foam to what the plane actually cuts through.",
                    "Note that the plane sits at a fractional height inside its block row, so a reach",
                    "under ~0.65 will not reach the block row below it at all.")
            .defineInRange("foamReach", 1.0, 0.0, 4.0);

    public static final ModConfigSpec.BooleanValue PLANE_SOFT_OCCLUSION = CLIENT
            .comment("Soft-fade the plane and vapour against the silhouettes of blocks, mobs and machines",
                    "instead of a hard depth cut (uses a per-frame scene-depth snapshot -- see SceneDepth),",
                    "and open a soft disc around everything crossing the boundary -- entities, and Sable's",
                    "ships and contraptions -- so it is not sliced by the surface. Water counts like a block",
                    "here: a fall or a current crossing the boundary dissolves the surface around it too.",
                    "Off skips the snapshot and the per-frame crossing scan both (a small perf win) and cuts",
                    "every edge hard.",
                    "This reads the depth buffer of whatever framebuffer the pipeline is drawing into, which",
                    "other rendering mods and shader packs are free to move or replace: where that fails the",
                    "fade is wrong, or the whole plane is. Turn it off first when the murk looks wrong under",
                    "another rendering mod.")
            .define("planeSoftOcclusion", true);

    public static final ModConfigSpec.DoubleValue MURK_DARKNESS = CLIENT
            .comment("The surface's shadow, 0 to 1: how much darker the world under the boundary is drawn,",
                    "by how deep under it each thing lies (full a few blocks down), seen from either side,",
                    "so sunlit ground and a shader pack's sunlight do not stay bright under the murk.",
                    "0 leaves the lighting alone.")
            .defineInRange("murkDarkness", 0.35, 0.0, 1.0);

    public static final ModConfigSpec.BooleanValue VOLUMETRIC_MURK = CLIENT
            .comment("Draw the murk under the surface as a volume the line of sight is marched through, rather",
                    "than as plain distance fog: the air in sealed rooms (on Sable ships too) and in nozzle",
                    "filters' spheres is left clear, and the murk's darkness is in the murk itself, deepening",
                    "with depth, instead of dimming everything under the surface. Without a shader pack only;",
                    "off is the plain distance fog.")
            .define("volumetricMurk", true);

    public static final ModConfigSpec.IntValue MURK_MARCH_STEPS = CLIENT
            .comment("Most steps the volumetric murk takes along a line of sight (half a block each, longer",
                    "far off). Fewer is cheaper; too few and the far murk is judged by fewer samples.")
            .defineInRange("murkMarchSteps", 96, 16, 256);

    public static final ModConfigSpec.DoubleValue MURK_LIGHT_DEPTH = CLIENT
            .comment("With volumetricMurk: how many blocks under the surface the murk's light is dimmed all",
                    "the way (by murkDarkness), easing in from the surface.")
            .defineInRange("murkLightDepth", 12.0, 1.0, 64.0);

    public static final ModConfigSpec.IntValue WATERLINE_CELLS_PER_BLOCK = CLIENT
            .comment("Sub-block resolution of the foam distance-field grid (see WaterlineMap), in cells",
                    "per block. Lower trades a coarser foam ring for a smaller grid: halving this quarters",
                    "the cost of every per-tick foam pass (recompute / chamfer / ease / upload).")
            .defineInRange("waterlineCellsPerBlock", 4, 1, 4);

    // ---- client [plane.dither] : the screen-door dither ----
    static {
        CLIENT.comment("The pixel dither: how the plane thins out around the camera, and the grain of every",
                "dithered edge. Under an Iris shader pack this is also how the whole murk is drawn.");
        CLIENT.push("dither");
    }

    public static final ModConfigSpec.BooleanValue PLANE_NEAR_DITHER = CLIENT
            .comment("Dissolve the plane into a pixel dither as the camera comes close to it, so the",
                    "surface opens up around the eye instead of snapping in as a hard sheet the moment",
                    "the head crosses it. The same near-camera dither Block Dithering gives blocks.")
            .define("planeNearDither", true);

    public static final ModConfigSpec.DoubleValue NEAR_DITHER_START = CLIENT
            .comment("Distance from the camera (in blocks) inside which the plane is thinned all the way",
                    "down to nearDitherMinVisibility.")
            .defineInRange("nearDitherStart", 0.5, 0.0, 32.0);

    public static final ModConfigSpec.DoubleValue NEAR_DITHER_END = CLIENT
            .comment("Distance from the camera (in blocks) beyond which the plane is solid again. Clamped",
                    "up to nearDitherStart if set below it.")
            .defineInRange("nearDitherEnd", 4.0, 0.0, 64.0);

    public static final ModConfigSpec.DoubleValue NEAR_DITHER_MIN_VISIBILITY = CLIENT
            .comment("How much of the plane is left right at the camera, 0 to 1: 0 opens it fully, 1",
                    "never thins it at all.")
            .defineInRange("nearDitherMinVisibility", 0.25, 0.0, 1.0);

    public static final ModConfigSpec.IntValue DITHER_PIXEL_SIZE = CLIENT
            .comment("Screen pixels per dither cell. 1 is a fine screen-door; larger is chunkier and",
                    "closer to the blocky look of the foam.")
            .defineInRange("ditherPixelSize", 2, 1, 8);

    static { CLIENT.pop(); }   // [plane.dither]

    // ---- client [plane.vapor] : cold-vapour ("liquid nitrogen") layer ----
    static {
        CLIENT.comment("The cold-vapour layer: stacked mist sheets over the surface, terraced by a noise",
                "field so the plane never reads as dead flat.");
        CLIENT.push("vapor");
    }

    public static final ModConfigSpec.DoubleValue VAPOR_OFFSET_RED = CLIENT
            .comment("Red offset from the plane colour to the vapour colour (-1..1, added then clamped),",
                    "so the vapour tracks the plane but still reads distinct.")
            .defineInRange("vaporColorOffsetRed", 0.45, -1.0, 1.0);

    public static final ModConfigSpec.DoubleValue VAPOR_OFFSET_GREEN = CLIENT
            .comment("Green offset from the plane colour to the vapour colour (-1..1).")
            .defineInRange("vaporColorOffsetGreen", 0.50, -1.0, 1.0);

    public static final ModConfigSpec.DoubleValue VAPOR_OFFSET_BLUE = CLIENT
            .comment("Blue offset from the plane colour to the vapour colour (-1..1). The defaults together",
                    "lighten the plane colour toward an icy white-blue.")
            .defineInRange("vaporColorOffsetBlue", 0.55, -1.0, 1.0);

    public static final ModConfigSpec.DoubleValue VAPOR_STRENGTH = CLIENT
            .comment("Overall vapour strength (alpha). Lower for a fainter mist, 0 to hide it entirely.")
            .defineInRange("vaporStrength", 0.95, 0.0, 1.0);

    public static final ModConfigSpec.IntValue VAPOR_SHEETS = CLIENT
            .comment("Number of stacked mist sheets over the plane. Each is a grid that rises and falls",
                    "(see vaporUndulation) so the plane never looks dead flat. More sheets = thicker, more",
                    "layered mist (and a touch more cost).",
                    "0 is how the mist is turned off: nothing is drawn and nothing is computed for it.")
            .defineInRange("vaporSheets", 5, 0, 8);

    public static final ModConfigSpec.DoubleValue VAPOR_UNDULATION = CLIENT
            .comment("Maximum height (in blocks) the mist sheets rise off the plane, giving the flat plane",
                    "rolling rises and falls. 0 = flat sheets.")
            .defineInRange("vaporUndulation", 1.5, 0.0, 16.0);

    public static final ModConfigSpec.BooleanValue VAPOR_UNDERSIDE = CLIENT
            .comment("Hang the mist sheets under the plane as well as over it, mirrored. On, the layer looks",
                    "the same from either side and does not flip across as you cross the boundary. Off (the",
                    "default), the mist sits on top only: from beneath, the murk is a clean ceiling. Distinct",
                    "from vaporUnderwater, which is about the water pass rather than the side of the plane.")
            .define("vaporUnderside", false);

    public static final ModConfigSpec.BooleanValue VAPOR_UNDERWATER = CLIENT
            .comment("Draw a second copy of the mist before the water pass, so water composites OVER it",
                    "and the layer reads as lying beneath the surface of a lake instead of floating on",
                    "top of it. The copy after the water pass is always drawn; together they keep the mist",
                    "continuous across a shoreline. Off = the single pass over water, and half the cost.")
            .define("vaporUnderwater", true);

    static { CLIENT.pop(); }   // [plane.vapor]

    // ---- client [plane.motes] : specks adrift inside the murk ----
    static {
        CLIENT.comment("The specks drifting inside the murk -- the same puff the nozzle filter breathes out,",
                "hanging in the air around the camera so the murk reads as something you are inside of",
                "rather than a colour over the lens.");
        CLIENT.push("motes");
    }

    public static final ModConfigSpec.IntValue MOTES_PER_TICK = CLIENT
            .comment("How many specks are cast into the murk each tick while the camera is inside it. Each",
                    "one lives about half a second, so this is roughly a tenth of how many hang in the air",
                    "at once. 0 leaves the murk empty.")
            .defineInRange("motesPerTick", 6, 0, 64);

    public static final ModConfigSpec.DoubleValue MOTES_RANGE = CLIENT
            .comment("How far out from the camera specks are cast, in blocks, capped at the murk's own fog",
                    "distance -- past that they would be cast into fog too thick to show them.")
            .defineInRange("motesRange", 12.0, 1.0, 64.0);

    public static final ModConfigSpec.DoubleValue MOTES_DRIFT = CLIENT
            .comment("How fast a speck drifts, in blocks per tick. The drift is mostly sideways with a",
                    "slight sink, so the murk looks like it is settling rather than boiling. 0 leaves them",
                    "hanging still.")
            .defineInRange("motesDrift", 0.01, 0.0, 0.5);

    static { CLIENT.pop(); }   // [plane.motes]

    static { CLIENT.pop(); }   // [plane]

    // ==== client [debug] : diagnostics for the render path ====
    static {
        CLIENT.comment("Ways of seeing what the renderer is doing: raw views of the buffers behind the",
                "murk, a readout of its state, and whether compatibility trouble is logged.");
        CLIENT.push("debug");
    }

    public static final ModConfigSpec.EnumValue<DebugView> DEBUG_VIEW = CLIENT
            .comment("Replace the separation plane with a raw view of one of the buffers that feed it.",
                    "OFF renders normally. FOAM shows the foam edge (red) and surface spots (blue).",
                    "SCENE_DEPTH shows the depth snapshot the soft edge samples -- flat blue means",
                    "nothing is being read. PLANE_OPACITY shows where the plane is solid (green, writes",
                    "depth) versus softened (red). DISSOLVE_HOLES shows the per-entity discs (green).",
                    "WATERLINE_MAP shows the raw foam distance field. SHIP_PEEL tints the whole screen by",
                    "where lines of sight go into (red) and come out of (green) Sable ship rooms' air, blue",
                    "where they run through some.")
            .defineEnum("debugView", DebugView.OFF);

    public static final ModConfigSpec.BooleanValue DEBUG_HUD = CLIENT
            .comment("Draw a text readout of the render state in the corner of the screen: boundary height,",
                    "which side the camera is on, the plane's fade range, whether the scene-depth snapshot",
                    "was captured, how many entity dissolve holes are active, and the foam map's size.")
            .define("debugHud", false);

    public static final ModConfigSpec.BooleanValue LOG_RENDER_COMPAT_WARNINGS = CLIENT
            .comment("Log a one-time warning when this mod detects it can't work correctly with the",
                    "current rendering setup (e.g. the scene-depth snapshot failed, or a sky/weather-",
                    "suppression hook never fired) -- see SceneDepth and LevelRendererMixin. These are",
                    "diagnostics only; turning this off does not change any fallback behaviour, only",
                    "whether it is logged.")
            .define("logRenderCompatWarnings", true);

    static { CLIENT.pop(); }   // [debug]

    static final ModConfigSpec COMMON_SPEC = COMMON.build();
    static final ModConfigSpec CLIENT_SPEC = CLIENT.build();

    // --- dynamic breathing-boundary height ---

    private static final int TICKS_PER_DAY = 24000;
    private static final int NOON_TICK = 6000; // dayTime 0 = sunrise (06:00), so noon is 6000 ticks in

    // Boundary snaps to this vertical step (blocks). Quantizing the continuous height keeps the plane
    // resting at a fixed Y between steps so it does not z-fight as the schedule/offset drift sub-block.
    private static final double HEIGHT_STEP = 0.25;

    // One-entry memo: breathHeight depends only on the level's day-time, but it is called for every
    // entity every tick (MobSuppressor) and for many blocks in the under-fog scour sweep. Caching it
    // per (level, dayTime) collapses all of a tick's calls to a single computation.
    private static Level cachedHeightLevel;
    private static long cachedHeightDayTime = Long.MIN_VALUE;
    private static double cachedHeight;

    // Boundary Y at the world's current time: scheduled height for the day plus the time-of-day offset,
    // snapped to HEIGHT_STEP so the boundary moves in discrete jumps instead of continuous drift.
    public static double breathHeight(Level level) {
        long dayTime = level.getDayTime();
        if (level == cachedHeightLevel && dayTime == cachedHeightDayTime) {
            return cachedHeight;
        }
        double result = breathHeightAt(dayTime);
        cachedHeightLevel = level;
        cachedHeightDayTime = dayTime;
        cachedHeight = result;
        return result;
    }

    /** The breathing boundary at world day-time {@code dayTime}, as {@link #breathHeight} gives it then. */
    public static double breathHeightAt(long dayTime) {
        double day = (double) dayTime / TICKS_PER_DAY;
        int timeOfDay = (int) Math.floorMod(dayTime, TICKS_PER_DAY);
        double raw = scheduledHeight(day) + overdayOffset(timeOfDay);
        return Math.round(raw / HEIGHT_STEP) * HEIGHT_STEP;
    }

    /**
     * The highest the breathing boundary ever gets: the tallest height in the schedule plus the larger
     * of the two overday offsets. This is the murk's high-water mark, and what the karst towers are
     * sized against (see {@code KarstPillarsFeature}).
     *
     * <p>Deliberately independent of the world clock, unlike {@link #breathHeight}. Worldgen happens
     * once, whenever a chunk is first reached, so sizing towers against the CURRENT boundary would make
     * their height depend on how far into the game the player was when they walked that way. Against
     * the schedule's peak, every group in the world is cut to the same line no matter when it is found.
     */
    public static double maxBreathHeight() {
        ensureSchedule();
        double peak = Double.NEGATIVE_INFINITY;
        for (double h : schedHeights) {
            peak = Math.max(peak, h);
        }
        if (peak == Double.NEGATIVE_INFINITY) {
            peak = 0.0; // empty schedule: breathHeight() falls back the same way
        }
        return peak + Math.max(synced(OVERDAY_OFFSET_NOON), synced(OVERDAY_OFFSET_MIDNIGHT));
    }

    /**
     * World Y of the murk's visible surface -- the top of the separation plane.
     *
     * <p>{@link Integer#MIN_VALUE} when there is nothing there to land on: the plane is not being
     * drawn, or flipFog has put the murk overhead, where it is a ceiling rather than a floor. Callers
     * that treat the plane as ground should check for that rather than assume a surface exists.
     */
    public static int planeSurfaceY(Level level) {
        if (!dimensionEnabled(level) || !RENDER_PLANE.getAsBoolean() || synced(FLIP_FOG)) {
            return Integer.MIN_VALUE;
        }
        return (int) Math.ceil(breathHeight(level) + PLANE_SURFACE_OFFSET);
    }

    /**
     * True when a player whose eyes are at world height {@code eyeY} is breathing the murk: EFFECTS_DIP
     * under the surface, as {@link BreathHandler} judges it. Gameplay's side of the line, without the
     * visual fogStartRaise that {@link #fogged} folds in for the camera.
     */
    public static boolean eyesUnderSurface(Level level, double eyeY) {
        return dimensionEnabled(level)
                && eyeY < breathHeight(level) + PLANE_SURFACE_OFFSET - EFFECTS_DIP;
    }

    // True when a camera at world height y is on the fogged side of the boundary (the thick murk side).
    // Normally that is below the boundary; flipFog moves it to the side above. Shared by the fog
    // override, the separation plane and the weather suppression so they all agree on the murk side.
    public static boolean fogged(Level level, double y) {
        if (!dimensionEnabled(level)) {
            return false;
        }
        double fogLine = breathHeight(level) + PLANE_SURFACE_OFFSET + synced(FOG_START_RAISE);
        return (y < fogLine) != synced(FLIP_FOG);
    }

    // --- depth scaling ---

    // How many depthScalingBlocks steps deep world height y sits below the boundary. 0 at or above the
    // boundary; fractional, so the scaling below eases in instead of jumping at every step.
    private static double depthSteps(Level level, double y) {
        if (!synced(DEPTH_SCALING) || !dimensionEnabled(level)) {
            return 0.0;
        }
        double step = synced(DEPTH_SCALING_BLOCKS);
        if (step <= 0.0) {
            return 0.0;
        }
        double below = breathHeight(level) + PLANE_SURFACE_OFFSET - y;
        return below <= 0.0 ? 0.0 : below / step;
    }

    // Air-loss multiplier at world height y: compounds +percent per step of depth.
    public static double depthAirFactor(Level level, double y) {
        double steps = depthSteps(level, y);
        return steps <= 0.0 ? 1.0 : Math.pow(1.0 + synced(DEPTH_SCALING_PERCENT) / 100.0, steps);
    }

    // Breathing-sphere radius multiplier at world height y: compounds -percent per step of depth, so a
    // filter far under the boundary reaches deep enough only for a stub of a sphere (or none at all).
    public static double depthRadiusFactor(Level level, double y) {
        double steps = depthSteps(level, y);
        if (steps <= 0.0) {
            return 1.0;
        }
        return Math.pow(Math.max(0.0, 1.0 - synced(DEPTH_SCALING_PERCENT) / 100.0), steps);
    }

    // Linear interpolation of the day -> height schedule, clamped flat outside the listed range.
    private static double scheduledHeight(double day) {
        ensureSchedule();
        double[] days = schedDays;
        double[] heights = schedHeights;
        if (days.length == 0) {
            return 0.0;
        }
        // Cycle mode: fold the day count into a triangle wave over [first, last] so the height
        // ping-pongs instead of holding flat. The folded day stays in range for the interpolation below.
        if (synced(PLANE_HEIGHT_CYCLE) && days.length >= 2) {
            double lo = days[0];
            double span = days[days.length - 1] - lo;
            if (span > 0.0) {
                double period = 2.0 * span;
                double m = (day - lo) - period * Math.floor((day - lo) / period); // mod, in [0, period)
                day = lo + (m <= span ? m : period - m);                          // reflect second half
            }
        }
        if (day <= days[0]) {
            return heights[0];
        }
        int last = days.length - 1;
        if (day >= days[last]) {
            return heights[last];
        }
        for (int i = 0; i < last; i++) {
            if (day <= days[i + 1]) {
                double t = (day - days[i]) / (days[i + 1] - days[i]);
                return heights[i] + t * (heights[i + 1] - heights[i]);
            }
        }
        return heights[last];
    }

    // Offset eased from the noon value to the midnight value and back over one day.
    private static double overdayOffset(int timeOfDay) {
        double min = synced(OVERDAY_OFFSET_NOON);
        double max = synced(OVERDAY_OFFSET_MIDNIGHT);
        // f = 0 at noon (6000), 1 at midnight (18000); smooth cosine in between.
        double f = (1.0 - Math.cos(2.0 * Math.PI * (timeOfDay - NOON_TICK) / TICKS_PER_DAY)) / 2.0;
        return min + (max - min) * f;
    }

    private static List<String> defaultSchedule() {
        return new ArrayList<>(List.of("0=-30", "10=40", "80=100"));
    }

    // Parsed schedule, sorted ascending by day. Re-parsed when the underlying list changes.
    private static List<? extends String> cachedScheduleRaw;
    private static double[] schedDays = new double[0];
    private static double[] schedHeights = new double[0];

    private static void ensureSchedule() {
        List<? extends String> raw = synced(PLANE_HEIGHT_SCHEDULE);
        if (raw == cachedScheduleRaw) {
            return;
        }
        cachedScheduleRaw = raw;
        List<double[]> entries = new ArrayList<>();
        for (String s : raw) {
            double[] parsed = parseScheduleEntry(s);
            if (parsed != null) {
                entries.add(parsed);
            }
        }
        entries.sort((a, b) -> Double.compare(a[0], b[0]));
        schedDays = new double[entries.size()];
        schedHeights = new double[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            schedDays[i] = entries.get(i)[0];
            schedHeights[i] = entries.get(i)[1];
        }
    }

    // Parses one "day=height" entry into {day, height}, or null if malformed.
    private static double[] parseScheduleEntry(String entry) {
        int eq = entry.indexOf('=');
        if (eq < 0) {
            return null;
        }
        try {
            return new double[] {
                    Double.parseDouble(entry.substring(0, eq).trim()),
                    Double.parseDouble(entry.substring(eq + 1).trim()) };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // Wool is what a ship floats on by default: cheap, dyeable, and a hull built of it reads as a
    // float rather than as structure.
    // Wool alone: cheap, dyeable, and a hull built of it reads as a float rather than as structure.
    // What else floats is a pack's business -- Sable's own #sable:super_light and #sable:weightless are
    // there to be added with "=weight" by anyone who wants everything light to carry itself.
    // Wool by name for the same reason as the warden: it is this mod's choice of hull material, so it
    // belongs where a player can argue with it. #fogged:floats ships empty, for a mod with a hull
    // material of its own to add itself to -- at strength 1, since a tag cannot carry a number.
    private static List<String> defaultSableFloatBlocks() {
        return new ArrayList<>(List.of("#minecraft:wool=1", "#fogged:floats=1"));
    }

    // --- dimension set ---

    private static List<String> defaultDimensions() {
        return new ArrayList<>(List.of("minecraft:overworld"));
    }

    private static List<? extends String> cachedDimensionList;
    private static Set<ResourceLocation> dimensionIds = Set.of();
    private static boolean everyDimension;

    private static void ensureDimensions() {
        List<? extends String> raw = synced(DIMENSIONS);
        if (raw == cachedDimensionList) {
            return;
        }
        cachedDimensionList = raw;
        boolean all = false;
        Set<ResourceLocation> ids = new HashSet<>();
        for (String s : raw) {
            if (s.trim().equals("*")) {
                all = true;
                continue;
            }
            ResourceLocation id = ResourceLocation.tryParse(withNamespace(s));
            if (id != null) {
                ids.add(id);
            }
        }
        everyDimension = all;
        dimensionIds = ids;
    }

    /**
     * True when the murk exists in this level's dimension at all. Everything that reads the boundary is
     * behind this, so elsewhere the mod may as well not be installed.
     *
     * <p>Not memoized per level, unlike {@link #breathHeight}: it is one set lookup, and a memo would
     * have to hold a reference to whichever level asked last.
     */
    public static boolean dimensionEnabled(Level level) {
        if (level == null) {
            return false;
        }
        ensureDimensions();
        return everyDimension || dimensionIds.contains(level.dimension().location());
    }

    // --- allowed-mob set ---

    // The warden by name, so that whoever disagrees can take it out here rather than having to write a
    // datapack, and the mod's own tag alongside it for a mod whose creature belongs down there to join.
    // The tag ships empty: it is an opening for other people, not a hiding place for this mod's
    // choices. (The mod's own mobs are auto-allowed by namespace in mobAllowedUnderFog.)
    private static List<String> defaultAllowedMobs() {
        return new ArrayList<>(List.of("minecraft:warden", "#fogged:breathes_murk"));
    }

    // The burners the murk knows about are in #fogged:snuffed_devices, which FogSnuff asks whether or
    // not this list names it, so nothing here has to. What is left is the glob: a tag names blocks one
    // by one and cannot match a family that may not be installed to be enumerated.
    private static List<String> defaultSnuffedDevices() {
        return new ArrayList<>(List.of("simulated:*_portable_engine"));
    }


    // Empty, and meant to be. What the murk wilts is #fogged:scoured, which ScourRules asks whether or
    // not this list names it; the mod's own answer is shipped in the Plant Scouring datapack, and a mod
    // that wants its plant taken joins the tag. This list is what one world adds on top.
    private static List<String> defaultScouredBlocks() {
        return new ArrayList<>();
    }

    // Empty, and meant to be. Every conversion the mod ships is one of its own datapacks now -- Grass
    // Scourch, Moss Scourch, Copper Oxidation, Silverfish Suffocation, Coal Remover (see
    // FoggedDatapacks) -- because each is a set that is answered yes or no, and a pack is one switch
    // where this list was a dozen lines to delete. What is left here is the world's own: what a player
    // wants converted in THIS world and nowhere else.
    private static List<String> defaultTransforms() {
        return new ArrayList<>();
    }

    /** Deepest a transform may ask to be, in blocks below the surface. Past the world's own height. */
    static final int MAX_TRANSFORM_DEPTH = 512;
    /** Most a transform may take from a stack, or leave in its place. A stack is 64 at the widest. */
    static final int MAX_TRANSFORM_COUNT = 64;

    private static final String FLAG_SILENT = "!silent";

    /**
     * One parsed line of {@link #TRANSFORMS}: "[N ]from=[M ]to [@depth] [!silent]".
     *
     * <p>{@code from} keeps its '#' (a tag) or its '*' wildcards; both ids have had a namespace filled
     * in. Counts are 1 unless the line says otherwise, and are about stacks -- a placed block is one
     * block and ignores them.
     */
    record Transform(int fromCount, List<String> from, int toCount, String to, int depth, boolean silent) {}

    /**
     * Parse one transform line, or return null if it is not usable -- which is what the config
     * validator tests, so a malformed line is rejected at load rather than ignored later.
     *
     * <p>Neither '@', '!' nor a space can appear in a resource location, so none of the three markers
     * can ever be part of an id.
     */
    static Transform parseTransform(String rawEntry) {
        String entry = rawEntry.trim();
        boolean silent = false;
        int flag = entry.toLowerCase(java.util.Locale.ROOT).indexOf(FLAG_SILENT);
        if (flag >= 0) {
            silent = true;
            entry = (entry.substring(0, flag) + entry.substring(flag + FLAG_SILENT.length())).trim();
        }
        if (entry.indexOf('!') >= 0) {
            return null; // some other flag: a typo, not something to quietly drop
        }

        int depth = 0;
        int at = entry.lastIndexOf('@');
        if (at >= 0) {
            Integer parsed = number(entry.substring(at + 1), MAX_TRANSFORM_DEPTH);
            if (parsed == null) {
                return null;
            }
            depth = parsed;
            entry = entry.substring(0, at).trim();
        }

        int eq = entry.indexOf('=');
        if (eq <= 0 || eq == entry.length() - 1) {
            return null;
        }
        String[] left = side(entry.substring(0, eq), true);
        String[] right = side(entry.substring(eq + 1), false);
        if (left == null || right == null) {
            return null;
        }
        // The left may name several things at once, comma-separated: one line for a whole family,
        // where the alternative is the same target written out a dozen times.
        List<String> from = new ArrayList<>();
        for (String part : left[1].split(",", -1)) {
            String id = idOrTag(part.trim(), true);
            if (id == null) {
                return null;
            }
            from.add(id);
        }
        return new Transform(Integer.parseInt(left[0]), List.copyOf(from),
                Integer.parseInt(right[0]), right[1], depth, silent);
    }

    /** Whether a {@link #TRANSFORMS} line is a column of blocks rather than one: it has a '+'. */
    static boolean isSequence(String entry) {
        return entry.indexOf('+') >= 0;
    }

    /** What a sequence line writes for a block it leaves as it is. */
    private static final String KEEP = "~";

    /**
     * Parse one '+' line of {@link #TRANSFORMS} -- "a+b[+...]=x+y[+...] [@depth] [!silent]", the bottom
     * block first -- into the same {@link MurkSequenceRecipe} a datapack would write for that column, or
     * null if it is not usable. Neither '+' nor '~' can appear in a resource location, so neither can be
     * mistaken for part of an id.
     */
    static MurkSequenceRecipe parseSequence(String rawEntry) {
        String entry = rawEntry.trim();
        boolean silent = false;
        int flag = entry.toLowerCase(java.util.Locale.ROOT).indexOf(FLAG_SILENT);
        if (flag >= 0) {
            silent = true;
            entry = (entry.substring(0, flag) + entry.substring(flag + FLAG_SILENT.length())).trim();
        }
        if (entry.indexOf('!') >= 0) {
            return null;
        }
        int depth = 0;
        int at = entry.lastIndexOf('@');
        if (at >= 0) {
            Integer parsed = number(entry.substring(at + 1), MAX_TRANSFORM_DEPTH);
            if (parsed == null) {
                return null;
            }
            depth = parsed;
            entry = entry.substring(0, at).trim();
        }
        int eq = entry.indexOf('=');
        if (eq <= 0 || eq == entry.length() - 1 || entry.indexOf('=', eq + 1) >= 0) {
            return null;
        }
        String[] left = entry.substring(0, eq).split("\\+", -1);
        String[] right = entry.substring(eq + 1).split("\\+", -1);
        if (left.length != right.length || left.length < 2 || left.length > MurkSequenceRecipe.MAX_PARTS) {
            return null; // one target per block, and a column of one is an ordinary line
        }
        List<MurkSequenceRecipe.Part> parts = new ArrayList<>();
        boolean changes = false;
        for (int i = 0; i < left.length; i++) {
            List<String> from = new ArrayList<>();
            for (String part : left[i].split(",", -1)) {
                String id = idOrTag(part.trim(), true);
                if (id == null) {
                    return null; // a count, a stray space or an empty slot: none is a block
                }
                from.add(id);
            }
            String target = right[i].trim();
            java.util.Optional<String> to;
            if (target.equals(KEEP)) {
                to = java.util.Optional.empty();
            } else {
                String id = idOrTag(target, false);
                if (id == null) {
                    return null;
                }
                to = java.util.Optional.of(id);
                changes = true;
            }
            parts.add(new MurkSequenceRecipe.Part(java.util.Optional.empty(), List.copyOf(from), to));
        }
        return changes ? new MurkSequenceRecipe(List.copyOf(parts), depth, false, silent) : null;
    }

    // One side of the '=': an optional count, then an id. Returns {count, id} or null.
    private static String[] side(String raw, boolean isFrom) {
        String text = raw.trim();
        int count = 1;
        int space = text.indexOf(' ');
        if (space > 0) {
            Integer parsed = number(text.substring(0, space), MAX_TRANSFORM_COUNT);
            if (parsed != null && parsed >= 1) {
                count = parsed;
                text = text.substring(space + 1).trim();
            }
            // A leading token that is not a count is left where it is: the only other thing a space can
            // separate is the ids of a comma-separated list, written out with room to breathe.
        }
        // Whitespace inside the list is fine -- "a, b, c" reads better than "a,b,c" -- but nowhere else.
        text = text.replace(" ", "");
        if (text.isEmpty()) {
            return null;
        }
        if (isFrom) {
            return new String[] { Integer.toString(count), text }; // ids are checked one by one above
        }
        if (text.indexOf(',') >= 0) {
            return null; // the target has to be one concrete thing
        }
        String id = idOrTag(text, false);
        return id == null ? null : new String[] { Integer.toString(count), id };
    }

    /** What "float as hard as you weigh" is written as in {@link #SABLE_FLOAT_BLOCKS}. */
    private static final String FLOAT_WEIGHT = "weight";
    private static final String FLOAT_MASS = "mass"; // Sable's own name for it, taken as a synonym

    /**
     * One parsed line of {@link #SABLE_FLOAT_BLOCKS}: "block[=strength]", where block keeps its '#' (a
     * tag) or its '*' wildcards and has had a namespace filled in.
     *
     * <p>Strength is how hard that block floats, as a multiple of the murk's own density; it is 1 when
     * the line does not say. Zero is allowed -- it names a block the murk explicitly does not lift,
     * which is how one entry is taken back out of a tag that covers it.
     *
     * <p>With {@code byWeight} the strength is instead that multiple of the block's OWN mass, as Sable
     * weighs it, worked out per block when the hull is measured. A block then carries its own weight in
     * the murk: one written "=weight" neither sinks nor lifts whatever it is made of, and the multiple
     * says how much more than itself it holds up.
     */
    record FloatBlock(String id, double strength, boolean byWeight) {}

    /**
     * Parse one float-block line, or null if it is not usable -- what the config validator tests, so a
     * malformed line is refused at load rather than silently ignored later.
     *
     * <p>'=' cannot appear in a resource location, so it can only ever be the strength's separator, and
     * '*' cannot appear to the right of one, so there it can only be the weight's multiplier.
     */
    static FloatBlock parseFloatBlock(String rawEntry) {
        String entry = rawEntry.trim();
        double strength = 1.0;
        boolean byWeight = false;
        int eq = entry.indexOf('=');
        if (eq >= 0) {
            String[] factors = entry.substring(eq + 1).split("\\*", -1);
            for (String raw : factors) {
                String factor = raw.trim().toLowerCase(java.util.Locale.ROOT);
                if (factor.equals(FLOAT_WEIGHT) || factor.equals(FLOAT_MASS)) {
                    if (byWeight) {
                        return null; // "weight*weight" is not a thing
                    }
                    byWeight = true;
                    continue;
                }
                try {
                    strength *= Double.parseDouble(factor);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            if (!Double.isFinite(strength) || strength < 0.0) {
                return null;
            }
            entry = entry.substring(0, eq).trim();
        }
        String id = idOrTag(entry, true);
        return id == null ? null : new FloatBlock(id, strength, byWeight);
    }

    // One id, with its namespace filled in: a '#' tag or a '*' glob on the left, one plain id on the
    // right. Null if it is not usable there.
    private static String idOrTag(String raw, boolean isFrom) {
        if (raw.isEmpty()) {
            return null;
        }
        if (raw.startsWith("#")) {
            if (!isFrom) {
                return null; // a tag names many things; there is nothing to turn INTO
            }
            String id = withNamespace(raw.substring(1));
            return ResourceLocation.tryParse(id) == null ? null : "#" + id;
        }
        String id = withNamespace(raw);
        if (!isFrom && id.indexOf('*') >= 0) {
            return null;
        }
        if (id.indexOf('*') < 0 && ResourceLocation.tryParse(id) == null) {
            return null;
        }
        return id;
    }

    private static Integer number(String raw, int max) {
        try {
            int value = Integer.parseInt(raw.trim());
            return value < 0 || value > max ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Turn an id with '*' wildcards into a regex for that id shape; everything but '*' is literal.
     * Shared by every config list that matches block ids ({@link FogSnuff}, {@link ScourRules}).
     */
    static java.util.regex.Pattern idGlob(String s) {
        StringBuilder sb = new StringBuilder();
        for (String part : s.split("\\*", -1)) {
            if (sb.length() > 0) {
                sb.append(".*");
            }
            sb.append(java.util.regex.Pattern.quote(part));
        }
        return java.util.regex.Pattern.compile(sb.toString());
    }

    // A bare "cod" is treated as "minecraft:cod" so the config stays terse.
    static String withNamespace(String s) {
        s = s.trim();
        return s.indexOf(':') >= 0 ? s : "minecraft:" + s;
    }

    private static List<? extends String> cachedMobsList;
    private static Set<ResourceLocation> allowedMobIds = new HashSet<>();
    // Kept as keys rather than resolved: what a tag holds comes from datapacks and changes on a reload
    // without this list changing.
    private static List<TagKey<EntityType<?>>> allowedMobTags = List.of();

    private static void ensureAllowedMobs() {
        List<? extends String> raw = ALLOWED_MOBS.get();
        if (raw == cachedMobsList) {
            return;
        }
        cachedMobsList = raw;
        Set<ResourceLocation> ids = new HashSet<>();
        List<TagKey<EntityType<?>>> tags = new ArrayList<>();
        for (String entry : raw) {
            String s = entry.trim();
            if (s.isEmpty()) {
                continue;
            }
            boolean isTag = s.startsWith("#");
            ResourceLocation id = ResourceLocation.tryParse(withNamespace(isTag ? s.substring(1) : s));
            if (id == null) {
                continue;
            }
            if (isTag) {
                tags.add(TagKey.create(Registries.ENTITY_TYPE, id));
            } else {
                ids.add(id);
            }
        }
        allowedMobIds = ids;
        allowedMobTags = List.copyOf(tags);
    }

    // True if the given entity type may live under the fog. The mod's own mobs (fogged: namespace) are
    // always allowed -- they belong in the murk and shouldn't need listing (or a config edit to survive).
    // Everything else must be on the allowedMobs list; unregistered types are never allowed.
    public static boolean mobAllowedUnderFog(EntityType<?> type) {
        ensureAllowedMobs();
        ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (id == null) {
            return false;
        }
        if (id.getNamespace().equals(Fogged.MODID) || allowedMobIds.contains(id)) {
            return true;
        }
        for (TagKey<EntityType<?>> tag : allowedMobTags) {
            if (type.builtInRegistryHolder().is(tag)) {
                return true;
            }
        }
        return false;
    }

    // --- colour helpers ---

    // These are read every frame by the renderers, so the unpacked result is cached and only rebuilt
    // when the packed config value actually changes -- avoids per-frame float[] garbage. The returned
    // arrays are shared and treated as read-only by every caller.
    private static int planeColorRaw = 0;
    private static float[] planeColorCache;

    public static float[] planeColor() {
        int packed = PLANE_COLOR.getAsInt();
        if (planeColorCache == null || packed != planeColorRaw) {
            planeColorRaw = packed;
            planeColorCache = unpackArgb(packed);
        }
        return planeColorCache;
    }

    private static int foamColorRaw = 0;
    private static float[] foamColorCache;

    // Also read server-side (FogScour/ItemScour steam, nozzle filter puffs), where the CLIENT config is
    // never loaded on a dedicated server -- reading it there throws, so fall back to the default colour.
    public static float[] foamColor() {
        int packed = CLIENT_SPEC.isLoaded() ? FOAM_COLOR.getAsInt() : FOAM_COLOR.getDefault();
        if (foamColorCache == null || packed != foamColorRaw) {
            foamColorRaw = packed;
            foamColorCache = unpackArgb(packed);
        }
        return foamColorCache;
    }

    // Vapour colour = plane colour + per-channel offset (clamped), with the configured strength as alpha.
    private static float[] vaporColorCache;
    private static float[] planeColorForVapor;
    private static double vaporOffsetRaw = Double.NaN;
    private static double vaporStrengthRaw = Double.NaN;

    public static float[] vaporColor() {
        float[] plane = planeColor();
        double dr = VAPOR_OFFSET_RED.get();
        double dg = VAPOR_OFFSET_GREEN.get();
        double db = VAPOR_OFFSET_BLUE.get();
        double strength = VAPOR_STRENGTH.get();
        // One cheap fingerprint of the three offsets: they only ever change together, from the config.
        double offsetKey = dr * 4.0 + dg * 2.0 + db;
        if (vaporColorCache == null || plane != planeColorForVapor || offsetKey != vaporOffsetRaw
                || strength != vaporStrengthRaw) {
            planeColorForVapor = plane;
            vaporOffsetRaw = offsetKey;
            vaporStrengthRaw = strength;
            vaporColorCache = new float[] {
                    clamp01(plane[0] + (float) dr),
                    clamp01(plane[1] + (float) dg),
                    clamp01(plane[2] + (float) db),
                    (float) strength };
        }
        return vaporColorCache;
    }

    private static float clamp01(float v) {
        return v < 0.0F ? 0.0F : Math.min(v, 1.0F);
    }

    /** Unpacks a packed ARGB int into {@code float[]{r, g, b, a}} in 0..1. */
    static float[] unpackArgb(int packed) {
        return new float[] {
                ((packed >> 16) & 0xFF) / 255.0F,
                ((packed >> 8) & 0xFF) / 255.0F,
                (packed & 0xFF) / 255.0F,
                ((packed >>> 24) & 0xFF) / 255.0F };
    }

    // --- the server's values, on a remote client ---
    //
    // NeoForge only syncs SERVER-type configs, and this spec is COMMON, so without help a client
    // connected to a dedicated server would draw the murk from its OWN fogged-common.toml: a server
    // that moved the boundary or changed the dimension list would have players see the surface in
    // one place and suffocate at another. ConfigSync sends the gameplay values the client also reads
    // (to draw, or to predict breathing before the server corrects it); every such read goes through
    // synced(), which prefers the server's copy while one is held. Never set on a server, or on the
    // client of an integrated server -- that client shares this very spec with its own server.

    /** The gameplay options a client reads, and so the ones a server sends it. */
    static final List<ModConfigSpec.ConfigValue<?>> SYNCED = List.of(
            DIMENSIONS, PLANE_HEIGHT_SCHEDULE, PLANE_HEIGHT_CYCLE,
            OVERDAY_OFFSET_NOON, OVERDAY_OFFSET_MIDNIGHT,
            FOG_DISTANCE, FOG_START_RAISE, FLIP_FOG,
            PLAYER_SUFFOCATION, AIR_LOSS_PER_TICK, FOG_WALKER_FILTER_BLACKLIST,
            DEPTH_SCALING, DEPTH_SCALING_BLOCKS, DEPTH_SCALING_PERCENT);

    private static volatile Map<ModConfigSpec.ConfigValue<?>, Object> serverValues;

    /** {@code value}'s setting: the server's while one is held (see above), this side's own otherwise. */
    @SuppressWarnings("unchecked")
    public static <T> T synced(ModConfigSpec.ConfigValue<T> value) {
        Map<ModConfigSpec.ConfigValue<?>, Object> server = serverValues;
        if (server != null) {
            Object v = server.get(value);
            if (v != null) {
                return (T) v;
            }
        }
        return value.get();
    }

    /**
     * Takes the server's values (keyed by dotted config path), or drops them with {@code null}. A value
     * that fails its option's own validation -- a newer server's option, say -- is skipped, so that
     * option falls back to this side's file rather than trusting it.
     */
    static void acceptServerValues(Map<String, Object> byPath) {
        if (byPath == null) {
            serverValues = null;
        } else {
            Map<ModConfigSpec.ConfigValue<?>, Object> accepted = new IdentityHashMap<>();
            for (ModConfigSpec.ConfigValue<?> value : SYNCED) {
                Object v = byPath.get(String.join(".", value.getPath()));
                if (v != null && value.getSpec().test(v)) {
                    accepted.put(value, v);
                }
            }
            serverValues = accepted;
        }
        cachedHeightLevel = null; // the boundary height is memoized per day time; the schedule may differ
    }
}
