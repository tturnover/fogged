package com.fogged;

import com.fogged.murk.RuleEntries;
import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;

import static com.fogged.ConfigBuilders.*;
import static com.fogged.Config.*;

/** The [compat] options, common and client: what the murk does inside other mods and how their things are drawn. */
public final class CompatConfig {
    private CompatConfig() {
    }

    // Loads the class, which defines its options in the builders; Config calls it in file order.
    static void define() {
        assert COMMON != null && CLIENT != null : "builders before options";
    }

    // ==== common [compat] : what the murk does inside other mods ====
    static {
        COMMON.comment("What the murk does inside other mods: to the survival mods that measure a player,",
                "and to Sable's ships and contraptions. Each value is read only when its mod is",
                "installed, and does nothing without it.");
        COMMON.push("compat");
    }

    public static final ModConfigSpec.DoubleValue MURK_THIRST_SCALE = COMMON
            .comment("With Thirst Was Taken installed: how fast a player under the surface loses water,",
                    "as a share of the usual rate. The murk is a wet place; 0.25 means a quarter of the",
                    "usual thirst. 1 leaves thirst alone. Nothing happens without that mod.")
            .defineInRange("murkThirstScale", 0.25, 0.0, 1.0);

    public static final ModConfigSpec.DoubleValue MURK_COLDNESS = COMMON
            .comment("With Cold Sweat installed: how much colder it is for a player under the surface, as",
                    "the share of the world's warmth the murk takes away. Warmth here is the world",
                    "temperature's margin above Cold Sweat's minimum habitable temperature, so 0.1667",
                    "(a sixth) takes a sixth of that -- always colder, never below the line the world was",
                    "already at. 0 leaves the temperature alone. Nothing happens without that mod.")
            .defineInRange("murkColdness", 1.0 / 6.0, 0.0, 1.0);

    public static final ModConfigSpec.BooleanValue SABLE_BUOYANCY = COMMON
            .comment("Ships and contraptions float on the murk as they would on water: each float block of",
                    "the hull (see sableFloatBlocks) under the surface is pushed back up by the murk it",
                    "displaces, and what is under it is dragged as through a fluid. Needs Sable.")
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
                    o -> o instanceof String s && RuleEntries.parseFloatBlock(s) != null);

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

    static { COMMON.pop(); }   // [compat]

    // ==== client [compat] : how other mods' things are drawn at the surface ====
    static {
        CLIENT.comment("How other mods' things are drawn where they meet the murk; read only when that mod",
                "is installed. The gameplay half of the same compatibility is in the common config's",
                "own [compat].");
        CLIENT.push("compat");
    }

    public static final ModConfigSpec.BooleanValue SABLE_FOAM = CLIENT
            .comment("Foam around Sable's sub-levels (ships / contraptions) where they cross the surface:",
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

}
