package com.fogged.data;

import net.neoforged.neoforge.common.data.LanguageProvider;

/** The English names and tooltips of every config option, for both config screens. */
final class ConfigLangEn {
    private final LanguageProvider lang;

    ConfigLangEn(LanguageProvider lang) {
        assert lang != null : "config names without a provider";
        this.lang = lang;
    }

    void addAll() {
        configCommonMurk();
        configWorldChanges();
        configCommonCompressor();
        configCommonPockets();
        configCommonCompat();
        configClientPlane();
        configCommonSuffocation();
        configCommonPillars();
        configClientCompat();
        configClientDebug();
    }

    private void configCommonMurk() {
        cfg("dimensions", "Fogged Dimensions",
                "Dimension ids the murk exists in, one per line. Anywhere unlisted has no murk at all. "
                        + "\"*\" means every dimension.");
        cfg("planeHeightSchedule", "Surface Height Schedule",
                "One \"day=height\" entry per line; the surface eases between them as the days pass.");
        cfg("planeHeightCycle", "Cycle Height Schedule",
                "Loop the schedule back and forth instead of holding the last height forever.");
        cfg("overdayOffsetNoon", "Daily Offset At Noon",
                "Height added to the schedule at noon -- the low point of the daily rise and fall.");
        cfg("overdayOffsetMidnight", "Daily Offset At Midnight",
                "Height added to the schedule at midnight -- the high point of the daily rise and fall.");
        cfg("fogDistance", "Under-Plane Fog Distance",
                "How far you can see (in blocks) once the camera is under the surface. Lower = denser murk.");
    }

    // What the murk does to the world: snuffing, scouring and turning blocks and items.
    private void configWorldChanges() {
        cfg("enableWorldChanges", "Change The World",
                "Master switch over everything the murk does to blocks and items below the surface: "
                        + "putting fire out, taking things, turning them into other things. Off leaves "
                        + "the world exactly as it was built.");
        cfg("worldChangeSkip", "Untouched Layer",
                "How many blocks directly under the surface the murk leaves alone.");
        cfg("worldChangeDelaySeconds", "Working Time",
                "Seconds a block or dropped stack steams under the murk before it changes. 0 changes it "
                        + "at once. Fires and devices go out immediately either way.");
        cfg("enableExtinguish", "Extinguish Fire",
                "The murk puts fire out under the surface: fires vanish, lava freezes, torches fall, "
                        + "and the devices below are unlit and emptied of fuel.");
        cfg("snuffedDevices", "Snuffed Devices",
                "Fire-burning devices the murk puts out: each is unlit, its burn timer zeroed and its "
                        + "fuel ejected.\n"
                        + "One entry per line: a block id, or a block tag with a leading '#'. '*' matches "
                        + "any run of characters and 'minecraft:' may be left off. An entry for a mod you "
                        + "do not have is simply ignored.\n"
                        + "Added to #fogged:snuffed_devices, which is asked whether or not it is named "
                        + "here: that tag holds the burners the murk knows about -- vanilla's, Create's, "
                        + "and Cold Sweat's hearth and boiler, smothered rather than doused so they keep "
                        + "the fuel already in the tank -- shipped in the Device Snuffing datapack.\n"
                        + "furnace\n"
                        + "simulated:*_portable_engine");
        configScourAndTransforms();
    }

    private void configScourAndTransforms() {
        cfg("enableScour", "Scour Blocks",
                "The murk takes things out under the surface: everything in the list below, broken "
                        + "without drops, and farmland, which reverts and loses what was planted on it.");
        cfg("scourAllPlants", "Wilt Every Plant",
                "Everything that grows goes under the surface, from any mod, judged by what a block is rather "
                        + "than by its id: flowers, saplings, grasses, crops, mushrooms, vines, leaves. Off leaves "
                        + "the list to name each one.");
        cfg("scouredBlocks", "Scoured Blocks",
                "Extra blocks the murk breaks under the surface, on top of the built-in scour. Broken "
                        + "without drops.\n"
                        + "One block id per entry; '*' matches any run of characters and a leading '#' "
                        + "names a block tag. 'minecraft:' may be left off.\n"
                        + "Added to #fogged:scoured, which is asked whether or not it is named here: that "
                        + "tag holds the plants the murk wilts, shipped in the Plant Scouring datapack. "
                        + "Emptying this list leaves those wilting; turn the pack off, or spare a block "
                        + "with #fogged:scour_immune.\n"
                        + "cobweb\n"
                        + "create:*_casing");
        cfg("enableTransforms", "Enable Transforms",
                "Master switch for the transform list. Off, the murk changes nothing into anything and "
                        + "JEI stops listing the conversions; the list itself is kept.");
        cfg("transforms", "Murk Transforms",
                "What the murk turns things into under the surface -- placed blocks and dropped stacks "
                        + "alike, from one list.\n"
                        + "Syntax: [count] from = [count] to [@depth] [!silent]\n"
                        + "from: a block id, an item id, an id with '*' wildcards, or a '#' tag. "
                        + "'minecraft:' may be left off.\n"
                        + "to: one id. A BLOCK replaces a placed block and keeps the properties they "
                        + "share; an ITEM breaks it and drops instead.\n"
                        + "count: how many a dropped stack gives up, and how many it gets back. 1 to 64. "
                        + "Counts are about stacks: an entry with one does not touch placed blocks, "
                        + "unless it is the number of items a broken block drops.\n"
                        + "@depth: only this far below the surface, in blocks. Moves with the surface. "
                        + "0 to 512.\n"
                        + "!silent: keep it out of JEI. Everything else is listed there.\n"
                        + "coal_ore=stone !silent\n"
                        + "moss_block=coarse_dirt @50\n"
                        + "4 diamond=2 dirt\n"
                        + "#minecraft:leaves=1 stick !silent\n"
                        + "create:*_casing=mud @20");
        cfg("itemTransforms", "Item Transforms",
                "\"from=to\" swaps for dropped items, by item id. All of them are listed in JEI.");
    }

    private void configCommonCompressor() {
        cfg("compressorFillRate", "Fill Rate Per Compressor",
                "Blocks of air per second one compressor pumps in, at full power; one intake supplies just this much. Several in one room add up. A full room keeps its air without power.");
        cfg("intakeFilters", "Intake Filters",
                "What an air intake takes as a filter, and how many blocks of murk it cleans before it clogs: item id or #tag, '=', capacity. Full blocks only.");
        cfg("intakeFilterCleanRate", "Filter Cleaning In Clean Air",
                "Blocks of murk a filter sheds per second out of the murk, in an intake or set down as a block. A clogged filter clears again. 0 = never.");
        cfg("airLeakRate", "Air Lost Through A Hole",
                "Blocks of air per second that go out of a room or pocket through each open face of a hole below its air line, so a bigger hole empties it faster. It goes until the line is up at the hole -- or, open in its roof, until all of it has gone.");
        cfg("intakeDuctLossPercent", "Flow Lost Per Duct",
                "Percent of an intake's flow lost for each duct between it and its compressor. Compounds.");
        cfg("compressorFilterFePerBlock", "FE To Filter, Per Block",
                "FE an FE compressor spends for each block of air it pumps in. A full room costs nothing.");
        cfg("kineticStress", "Stress While Pumping",
                "Stress (SU) a kinetic air compressor puts on its network while it pumps, at any speed. None once its room is full.");
    }

    private void configCommonPockets() {
        cfg("enableAirPockets", "Trapped Air Pockets",
                "When the murk rises over a space holding air -- a house, a diving bell, a cave -- the air stays in it above the top of its lowest opening, with no compressor. Off, only a compressor's room holds air under the surface.");
        cfg("pocketMaxVolume", "Biggest Space That Traps Air",
                "Blocks of room in the biggest space that keeps its air when the murk rises over it. Bigger ones flood.");
    }

    private void configCommonCompat() {
        cfg("sableBuoyancy", "Float Ships On The Murk",
                "Ships and contraptions float on the murk as they would on water: every float block under "
                        + "the surface is pushed back up by the murk it displaces. Ignored while the murk "
                        + "is flipped overhead.");
        cfg("sableFloatBlocks", "Blocks That Float",
                "The blocks that hold a ship up and how hard each one does, as \"block=strength\" -- wool by "
                        + "default. Strength multiplies the murk's density for that block alone and may be left off "
                        + "for 1; 0 takes a block back out of a tag that covers it. \"weight\" uses Sable's "
                        + "mass for the block, so it carries exactly itself, and \"weight*2\" twice that. "
                        + "Only listed blocks lift; everything else on board is weight. Ids, '#tags', globs.\n"
                        + "Wool by default, named in the list itself; the mod's own #fogged:floats ships "
                        + "empty, for another mod's hull material to add itself to at strength 1.");
        cfg("sableMurkDensity", "Murk Density",
                "How dense the murk is, in Sable's units, where a plain block has mass 1 and volume 1: one "
                        + "submerged float block holds up this much of the ship's mass. Raise it to float a "
                        + "ship on less wool. 0 is no buoyancy.");

        cfg("sableMurkDrag", "Murk Drag",
                "How much of a submerged hull's speed the murk takes per second, at the point where all "
                        + "its float blocks are under. 0 and a ship dropped in bobs forever. Hulls only.");
        cfg("murkThirstScale", "Thirst Under the Murk",
                "With Thirst Was Taken: how fast a player under the surface loses water, as a share of "
                        + "the usual rate. The murk is a wet place; 0.25 is a quarter of the usual thirst. "
                        + "1 leaves thirst alone. Does nothing without that mod.");
        cfg("murkColdness", "Cold Under the Murk",
                "With Cold Sweat: how much colder it is for a player under the surface, as the share of "
                        + "the world's warmth the murk takes away. Warmth is the world temperature's margin "
                        + "above Cold Sweat's minimum habitable temperature, so a sixth takes a sixth of "
                        + "that -- always colder, never below where the world already was. 0 leaves the "
                        + "temperature alone. Does nothing without that mod.");
    }

    private void configClientPlane() {
        cfg("motesPerTick", "Specks Per Tick",
                "How many specks are cast into the murk each tick while you are inside it. Each lives about "
                        + "half a second, so this is roughly a tenth of what hangs in the air at once. 0 "
                        + "leaves the murk empty.");
        cfg("renderPlane", "Render Separation Plane",
                "Draw the murk's surface.");
        cfg("planeColor", "Plane Colour",
                "Colour of the murk surface. Its alpha is ignored -- the plane always draws opaque.");
        cfg("foamColor", "Foam Colour",
                "Colour of the foam ring around everything crossing the surface. Alpha scales how strongly it shows.");
        cfg("foamWidth", "Foam Width",
                "How far the foam reaches (in blocks) from every edge. 0 disables it.");
        cfg("planeSoftOcclusion", "Soft Occlusion Edge",
                "Dissolve the plane against blocks, mobs, machines and flowing water instead of cutting them "
                        + "hard at the surface, and open a soft disc around everything crossing it, ships "
                        + "and contraptions included. It reads the scene's depth buffer, which other "
                        + "rendering mods can move or replace, so turn it off first if the murk looks wrong.");
        cfg("murkDarkness", "Murk Darkness",
                "The surface's shadow: how much darker the world under the surface is drawn, by how deep under "
                        + "it each thing lies, from either side. 0 leaves the lighting alone.");
        cfg("volumetricMurk", "Volumetric Murk",
                "Draw the murk under the surface as a volume: the air in sealed rooms and nozzle filters' "
                        + "spheres stays clear, and the murk darkens with depth instead of dimming everything "
                        + "under the surface. Without a shader pack only.");
        cfg("planeNearDither", "Near-Camera Dither",
                "Dissolve the plane into a pixel dither as the camera comes close, so the surface opens "
                        + "up around the eye instead of snapping in as a hard sheet when the head crosses it.");
        cfg("vaporStrength", "Vapour Strength",
                "Overall mist alpha. 0 hides the vapour entirely.");
    }

    private void configCommonSuffocation() {
        cfg("playerSuffocation", "Player Suffocation",
                "Players drown under the surface: air drains, then drowning damage.");
        cfg("airLossPerTick", "Air Loss Per Tick",
                "Air a player loses per tick, out of 300. Higher = drown faster.");
        cfg("depthScaling", "Depth Scaling",
                "The murk bites harder the deeper you go: air drains faster and breathing spheres shrink.");
        cfg("depthScalingBlocks", "Depth Step",
                "How many blocks below the surface make up one step of scaling. 0 disables it.");
        cfg("depthScalingPercent", "Depth Step Percent",
                "Per step: air loss up by this percent, nozzle-filter sphere radius down by it. Steps compound.");
        cfg("mobSuffocation", "Mob Suffocation",
                "Non-allowed mobs cannot spawn in the murk and take damage once they linger there.");
        cfg("mobSpawnsInBreathingSpheres", "Mobs Spawn In Breathing Spheres",
                "Nozzle-filter spheres are exempt from the spawn ban: mobs spawn inside them as they would above the surface.");
        cfg("mobEscape", "Mobs Flee The Murk",
                "Suffocating mobs run for the nearest breathing sphere, or climb towards the surface.");
        cfg("fogWalkerFilterBlacklist", "Fog Walker Filter Blacklist",
                "Intake filters that will not fit into a fog walker: an item id per line, or an item tag with a "
                        + "leading '#'. A fitted filter catches one block of murk per second its wearer breathes "
                        + "the murk through it, faster deeper down, so its capacity is how many seconds it lasts "
                        + "just under the surface.");
        cfg("allowedMobs", "Mobs Allowed Under The Fog",
                "What may live in the murk: an entity-type id per line, or an entity-type tag with a "
                        + "leading '#'. The 'minecraft:' namespace may be omitted. The default is the "
                        + "warden, named so it can be argued with, plus #fogged:breathes_murk, which ships "
                        + "empty for other mods to join. #minecraft:aquatic lets the sea live down there in "
                        + "one line.");
        cfg("mobSuffocateDelaySeconds", "Mob Suffocation Delay",
                "Seconds a non-allowed mob survives in the murk before it starts taking damage.");
        cfg("mobSuffocateDamage", "Mob Suffocation Damage",
                "Damage dealt each second once the delay is up. 2.0 = one heart.");
    }

    private void configCommonPillars() {
        cfg("generatePillars", "Generate Karst Pillars",
                "Raise groups of stone towers from bedrock towards the murk's high-water mark.");
        cfg("pillarBlock", "Pillar Block",
                "Block id the towers are built from. Falls back to stone if the id names nothing.");
        cfg("pillarGroupSpacing", "Pillar Group Spacing",
                "Average distance in blocks between one group of towers and the next. Higher means you meet them far less often.");
        cfg("pillarSpawnGroup", "Group At Spawn",
                "Always place one group within a hundred blocks of the world spawn, however rare they are set to be elsewhere.");
        cfg("pillarRidgeChance", "Pillar Ridges",
                "Share of groups that string their towers along one line, as a ridge, instead of scattering them as a cluster of isles.");
        cfg("pillarRadiusMin", "Thinnest Pillar",
                "Radius in blocks of the thinnest tower.");
        cfg("pillarRadiusMax", "Thickest Pillar",
                "Radius in blocks of the thickest tower.");
        cfg("pillarGreenery", "Pillar Greenery",
                "Grass the level ground on a tower -- its cap and its shelves -- and scatter foliage over it. Sheer faces stay bare.");
        cfg("pillarClimate", "Pillar Climate Dressing",
                "Snow and icicles on cold towers, leaves and vines and bushes on warm wet ones, grass on the rest.");
        cfg("pillarStoneBands", "Pillar Stone Bands",
                "Band the towers with granite, diorite, andesite, tuff and deepslate. The beds roll, dip and thin out rather than running as stripes.");
        cfg("pillarTopMin", "Pillar Top, Lowest",
                "Lowest a tower's top may sit, in blocks relative to the murk's high-water mark: negative "
                        + "is below it, positive above. Each top is rolled between this and the highest.");
        cfg("pillarTopMax", "Pillar Top, Highest",
                "Highest a tower's top may stand above the murk's high-water mark, in blocks. Equal to "
                        + "the lowest tops every tower off at exactly that height.");
        cfg("pillarTilt", "Pillar Lean",
                "Greatest lean off vertical, in degrees. Each tower leans a random amount up to this.");
    }

    private void configClientCompat() {
        cfg("sableFoam", "Sable Sub-Level Foam",
                "Also ring Sable ships and contraptions with foam. No effect without Sable installed.");
        cfg("distantHorizons", "Murk Over Distant Horizons",
                "Carry the surface, its foam and the mist out over Distant Horizons' LODs, and hide them while in the murk. Needs Distant Horizons 3.3.0 or newer, and no shader pack.");
    }

    private void configClientDebug() {
        cfg("debugView", "Render Debug View",
                "Replace the plane with a raw view of one of the buffers behind it.");
        cfg("debugHud", "Debug Readout",
                "Draw the render state (surface, fade range, depth capture, hole count) in the corner.");
    }

    /** One config option: its display name and the tooltip both screens show under it. */
    private void cfg(String key, String name, String tooltip) {
        lang.add("fogged.configuration." + key, name);
        lang.add("fogged.configuration." + key + ".tooltip", tooltip);
    }

}
