package com.fogged;

import com.fogged.murk.RuleEntries;
import java.util.List;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.ModConfigSpec;

import static com.fogged.ConfigBuilders.*;
import static com.fogged.Config.*;

/** The [murk] options: where the surface sits, how it behaves, and what it does to the world under it. */
public final class MurkConfig {
    private MurkConfig() {
    }

    // Loads the class, which defines its options in the builders; Config calls it in file order.
    static void define() {
        assert COMMON != null && CLIENT != null : "builders before options";
    }

    // ==== common [murk] : the murk's surface, and what it does under it ====
    static {
        COMMON.comment("Where the surface sits, how the murk behaves at it, and what it does to the",
                "world underneath. Everything here is shared by the server and its clients: it is",
                "gameplay, not looks.");
        COMMON.push("murk");
    }

    public static final ModConfigSpec.ConfigValue<List<? extends String>> DIMENSIONS = COMMON
            .comment("Dimension IDs the murk exists in, one per line. An unlisted dimension has no murk",
                    "at all -- no fog, no plane, no drowning, nothing scoured -- whatever the rest of this",
                    "config says. IDs may omit the 'minecraft:' namespace; \"*\" means every dimension, and an",
                    "empty list none. The karst towers are worldgen, placed by a biome modifier, so where",
                    "they stand is a datapack matter rather than this list.",
                    "Example: dimensions = [\"minecraft:overworld\", \"the_nether\", \"twilightforest:twilight_forest\"]")
            .defineListAllowEmpty("dimensions", Config::defaultDimensions, () -> "minecraft:overworld",
                    o -> o instanceof String s
                            && (s.trim().equals("*") || ResourceLocation.tryParse(RuleEntries.withNamespace(s)) != null));

    public static final ModConfigSpec.ConfigValue<List<? extends String>> PLANE_HEIGHT_SCHEDULE = COMMON
            .comment("Breathing-surface height over time, one \"day=height\" entry per line. The surface",
                    "is the Y below which the player breathes as if underwater. Height is linearly",
                    "interpolated between listed days; before the first day it holds the first height,",
                    "after the last day it holds the last. Day is the world day count (dayTime / 24000).",
                    "Example: planeHeightSchedule = [\"0=-30\", \"10=40\", \"80=100\"]")
            .defineListAllowEmpty("planeHeightSchedule", Config::defaultSchedule, () -> "0=0",
                    o -> o instanceof String s && com.fogged.murk.MurkSchedule.parse(s) != null);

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
                    "The surface eases between the two over the day.")
            .defineInRange("overdayOffsetMidnight", 4.0, -256.0, 256.0);

    public static final ModConfigSpec.IntValue FOG_DISTANCE = COMMON
            .comment("Render distance (in blocks) of the thick fog applied while the camera is below the",
                    "surface. Lower = denser fog / shorter view, like being underwater.")
            .defineInRange("fogDistance", 24, 4, 256);

    public static final ModConfigSpec.BooleanValue ENABLE_WORLD_CHANGES = COMMON
            .comment("Whether the murk works on the world at all under the surface. This is the master",
                    "switch over the three below it -- enableExtinguish, enableScour and",
                    "enableTransforms -- and over dropped stacks turning, so off leaves the world exactly",
                    "as it was built: nothing put out, nothing taken, nothing turned into anything else.",
                    "The fog, the plane, the foam and what the murk does to breathing are not affected;",
                    "this is only about blocks and items.",
                    "(Was submergeWorld, which named the feeling rather than the switch.)")
            .define("enableWorldChanges", true);

    public static final ModConfigSpec.IntValue WORLD_CHANGE_SKIP = COMMON
            .comment("Dead zone: the topmost blocks directly under the surface the murk leaves alone. The",
                    "shallow layer right beneath the plane stays as it was; everything from this offset",
                    "down to the bottom of the world is worked on. (Was submergeSkip.)")
            .defineInRange("worldChangeSkip", 5, 0, 64);

    public static final ModConfigSpec.IntValue WORLD_CHANGE_DELAY = COMMON
            .comment("Seconds the murk works on a block or a dropped stack before it changes: something",
                    "placed, grown or dropped under the surface steams from its sides for this long, then",
                    "turns. 0 changes it the moment it is found. Fire, lava, torches and devices go out at",
                    "once regardless, and terrain arriving from outside the loaded area is already worked.")
            .defineInRange("worldChangeDelaySeconds", 3, 0, 60);

    public static final ModConfigSpec.BooleanValue ENABLE_EXTINGUISH = COMMON
            .comment("The murk puts fire out under the surface: loose fire and soul fire vanish, lava",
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
            .comment("The murk takes things out under the surface: everything in the list below, broken",
                    "without drops, and farmland, which reverts to dirt and takes whatever was planted on",
                    "it. Off leaves them all standing. Needs enableWorldChanges.")
            .define("enableScour", true);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> SCOURED_BLOCKS = COMMON
            .comment("Blocks the murk takes out under the surface, broken without drops. The vegetation",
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
            .comment("Everything that grows goes under the surface, whatever mod it is from and whatever",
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
            .comment("What the murk turns things into under the surface, one entry per line. One list for",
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
                    "  moves with the surface rather than sitting at a fixed Y. Default 0, anywhere the",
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
                            && (RuleEntries.isSequence(s) ? RuleEntries.parseSequence(s) != null : RuleEntries.parseTransform(s) != null));

    static { COMMON.pop(); }   // [murk]

}
