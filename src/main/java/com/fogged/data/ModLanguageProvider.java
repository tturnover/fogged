package com.fogged.data;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import com.fogged.Fogged;
import com.fogged.registry.ModBlocks;
import com.fogged.registry.ModEntities;
import com.fogged.registry.ModItems;

import net.minecraft.data.PackOutput;
import net.minecraft.world.item.BlockItem;
import net.neoforged.neoforge.common.data.LanguageProvider;

/**
 * Emits {@code assets/fogged/lang/en_us.json} entries for every block and item, deriving a readable
 * display name from the registry path ({@code fog_detector} -&gt; {@code Fog Detector}). Block names come
 * from the block (its {@link BlockItem} shares the same translation key), plain items from the item.
 */
public class ModLanguageProvider extends LanguageProvider {

    // Names that are not just the registry path spelled out -- the filter is sold on what it filters,
    // not on the Create nozzle it replaces.
    private static final Map<String, String> NAMES = Map.of(
            "nozzle_filter", "Fog Filter",
            "air_compressor_intake", "Air Intake",
            "fog_clearing", "Fog Clearer",
            "fog_depth", "Fog Clearer Depth");

    public ModLanguageProvider(PackOutput output) {
        super(output, Fogged.MODID, "en_us");
    }

    @Override
    protected void addTranslations() {
        addConfigTranslations();
        add("block.fogged.fog_clearing.radius", "Radius: %s blocks");

        // Create-style Fogged tooltips (see FoggedTooltip / FoggedTooltips). The "Hold [Shift]" prompt
        // reuses Create's own lang keys at runtime, so only the description bodies live here.

        // The kinetic compressor is only registered with Create, so it is outside ModBlocks: named here.
        add("block.fogged.kinetic_air_compressor", "Kinetic Air Compressor");
        // Create goggles on an air compressor (AirCompressorCore#goggleLines).
        add("fogged.goggles.compressor", "Air Compressor:");
        add("fogged.goggles.losing_rate", ", losing %s/s");
        add("fogged.goggles.room_size", " %s blocks");
        add("fogged.goggles.filling_rate", ", filling %s/s");
        add("fogged.goggles.air", "Air:");
        add("fogged.goggles.air_value", " %s%% full");
        add("fogged.goggles.filters_value", " %s%% polluted, %s clogged");
        add("fogged.goggles.per_second_one", "%s blocks/s");
        add("fogged.goggles.filters", "Filters:");
        add("fogged.goggles.air_out", "Air Out:");
        add("fogged.goggles.not_connected", "Not connected to a compressor");
        add("fogged.goggles.state.off", "No power");
        add("fogged.goggles.state.no_intake", "No air intake");
        add("fogged.goggles.state.unfiltered", "Intake draws murk: fit a filter");
        add("fogged.goggles.state.clogged", "Intake filters clogged: change them");
        add("fogged.goggles.state.stopped", "Stopped by redstone");
        add("fogged.goggles.state.vented", "Open to the air: nothing to hold");
        // Create Display Link sources on a compressor or an intake (AirCompressorDisplaySources).
        add("fogged.display_source.air_compressor_status", "Compressor Status");
        add("fogged.display_source.air_room_fill", "Room Air");
        add("fogged.display_source.air_held", "Air Held");
        add("fogged.display_source.air_flow", "Air Flow");
        add("fogged.display_source.air_filter_pollution", "Filter Pollution");
        add("fogged.display_source.air_clogged_filters", "Clogged Filters");
        // Create goggles on an air intake (GoggledIntakeBlockEntity).
        add("fogged.goggles.intake", "Air Intake:");
        add("fogged.goggles.intake.air", "Drawing:");
        add("fogged.goggles.intake.clean", "Clean air");
        add("fogged.goggles.intake.filtered", "Murk, filtered");
        add("fogged.goggles.intake.murk", "Murk: needs a filter");
        add("fogged.goggles.intake.blocked", "Mouth blocked");
        add("fogged.goggles.intake.unknown", "...");
        add("fogged.goggles.intake.clogged", "Filter clogged");
        add("fogged.goggles.filter", "Filter:");
        add("fogged.goggles.filter.none", "None");
        add("fogged.goggles.filter.polluted", "%s%% polluted");
        add("fogged.goggles.filter.clogged", "Clogged: change it");
        add("fogged.tooltip.nozzle.condition1", "When R-clicked with a Wool Block");
        add("fogged.tooltip.nozzle.behaviour1", "Becomes a _fog filter_: the _Encased Fan's_ speed sets how big its _breathable area_ is.");
        add("fogged.tooltip.fog_detector.summary", "Reads how deep it sits _under the fog_.");
        add("fogged.tooltip.fog_detector.condition1", "When under the fog");
        add("fogged.tooltip.fog_detector.behaviour1", "Emits a _redstone signal_, stronger the _deeper_ it sits.");
        add("fogged.tooltip.fog_detector.condition2", "When R-clicked with another");
        add("fogged.tooltip.fog_detector.behaviour2", "_Stacks_ it taller.");
        add("fogged.tooltip.air_compressor.summary", "Pumps the _murk_ out of a _sealed room_ and keeps it breathable.");
        add("fogged.tooltip.air_compressor.condition1", "When set into a room's wall, outlet in");
        add("fogged.tooltip.air_compressor.behaviour1", "Fills the room with _clean air_ from the outlet outward. Needs an _Air Intake_ on its back, or ducted to it.");
        add("fogged.tooltip.air_compressor.condition2", "When powered");
        add("fogged.tooltip.air_compressor.behaviour2", "Runs on _FE_ into its _sides_. Several in one _room_ add up.");
        add("fogged.tooltip.air_compressor.condition3", "When wrenched on a side (Create)");
        add("fogged.tooltip.air_compressor.behaviour3", "Fits a _shaft socket_, to run off _rotation_ instead.");
        add("fogged.tooltip.air_intake.summary", "Feeds the _compressor_ or _duct_ it is set against, drawing through its _open end_. Bigger compressors want _more intakes_.");
        add("fogged.tooltip.air_intake.condition1", "When out of the murk");
        add("fogged.tooltip.air_intake.behaviour1", "Draws _clean air_.");
        add("fogged.tooltip.air_intake.condition2", "When in the murk");
        add("fogged.tooltip.air_intake.behaviour2", "Needs a _filter_ block fitted, which _clogs_ in time and must be changed.");
        add("fogged.tooltip.air_duct.summary", "Joins its _neighbours_ on its own and runs on straight, just like a _fluid pipe_.");
        add("fogged.tooltip.air_duct.condition1", "When laid from a compressor's outlet");
        add("fogged.tooltip.air_duct.behaviour1", "Carries the air out of its _open ends_.");
        add("fogged.tooltip.air_duct.condition2", "When laid from an intake to a compressor's back");
        add("fogged.tooltip.air_duct.behaviour2", "Brings the _intake's_ air to it.");
        add("fogged.tooltip.fog_walker.none", "None");
        add("fogged.tooltip.fog_walker.summary", "A copper _diving suit_ for the murk. Its _helmet_ takes the _head slot_ as well: leave that empty to wear it.");
        add("fogged.tooltip.fog_walker.condition1", "When worn, head slot empty");
        add("fogged.tooltip.fog_walker.behaviour1", "You breathe the murk through the _fitted filter_, which _fills with murk_ as you do: a block a second, more deeper down. _Clogged_, it lets _no air through anywhere_.");
        add("fogged.tooltip.fog_walker.condition2", "When worn under another helmet");
        add("fogged.tooltip.fog_walker.behaviour2", "Its own helmet _hangs at your side_: _armour_, and nothing more.");
        add("fogged.tooltip.fog_walker.condition3", "When R-clicked with a filter");
        add("fogged.tooltip.fog_walker.behaviour3", "_Fits_ one, swapping out the one in. Any _intake filter_ goes, but those the config forbids.");
        add("fogged.tooltip.fog_walker.condition4", "When R-clicked with an empty hand");
        add("fogged.tooltip.fog_walker.behaviour4", "_Takes the filter out_, as polluted as it is.");
        add("fogged.goggles.air_in", "Air In:");
        add("fogged.goggles.air_in_ok", " %s blocks/s");
        add("fogged.goggles.air_in_short", " %s/%s blocks/s");
        add("fogged.goggles.air_in_none", " no intake");
        add("fogged.goggles.state.blocked", "Outlet walled off");
        add("fogged.goggles.state.oversize", "Room too big to hold");
        add("fogged.goggles.state.leak", "Leaking");
        add("fogged.goggles.state.pressurizing", "Pressurizing");
        add("fogged.goggles.state.sealed", "Full");
        add("fogged.goggles.status", "Status:");
        add("fogged.goggles.room", "Room:");
        add("fogged.goggles.energy_usage", "Energy Usage:");
        add("fogged.goggles.too_slow", "Shaft too slow: needs medium speed");

        // Custom death messages (keyed by each damage type's message_id).
        // JEI category for the murk's block conversions (see FoggedJeiPlugin); only shown when JEI is in.
        add("fogged.jei.murk_transform", "Murk Conversion");
        add("fogged.jei.murk_sequence", "Murk Sequence");
        add("fogged.datapack.grass_scourch", "Grass Scourch");
        add("fogged.datapack.moss_scourch", "Moss Scourch");
        cfg("datapacks", "Conversion Packs",
                "The conversions the mod ships, each as a datapack it carries and a switch here. A switch is read when the datapacks load, so a change takes a /reload or reopening the world. A world can also turn one off in its own pack list, which travels with the world.");
        cfg("grassScourch", "Grass Scourch",
                "Every grassed block goes back to the bare ground under it: grass blocks to coarse dirt, and the same for the grassed stone, deepslate, chalk and peat of the biome mods.");
        cfg("mossScourch", "Moss Scourch",
                "The murk strips moss off what it covers: moss blocks, prismoss, and mossy cobblestone and brick with the stairs, slabs and walls cut from them.");
        cfg("copperOxidation", "Copper Oxidation",
                "The murk is weather, so unwaxed copper under it weathers the whole way through to oxidised. Waxed copper is left alone. The one set shown in JEI.");
        cfg("silverfishSuffocation", "Silverfish Suffocation",
                "Nothing breathes under the murk, silverfish least of all: an infested block comes back as the plain stone it was hiding in.");
        cfg("coalRemover", "Coal Remover",
                "The murk eats coal. Ore goes back to the rock it sat in, any mod's coal ore through the common tag, and a block of coal is taken outright.");
        cfg("deadFarms", "Dead Farms",
                "A farm the murk reaches dies as a reef would: tilled soil with a crop on it turns to dead coral, and the crop to a dead coral plant standing on it. Bare farmland still goes back to dirt.");
        add("fogged.datapack.silverfish_suffocation", "Silverfish Suffocation");
        add("fogged.datapack.coal_remover", "Coal Remover");
        add("fogged.datapack.dead_farms", "Dead Farms");
        add("fogged.datapack.plant_scouring", "Plant Scouring");
        add("fogged.datapack.device_snuffing", "Device Snuffing");
        add("fogged.datapack.mushroom_survival", "Mushroom Survival");
        add("fogged.datapack.copper_oxidation", "Copper Oxidation");

        add("death.attack.fog_suffocation", "%1$s was swallowed by the fog");
        add("death.attack.fog_suffocation.player", "%1$s drowned in the fog while fleeing %2$s");
        add("death.attack.clogged_filter", "%1$s choked on a clogged filter");
        add("death.attack.clogged_filter.player", "%1$s choked on a clogged filter while fleeing %2$s");

        ModBlocks.BLOCKS.getEntries()
                .forEach(holder -> add(holder.get(), name(holder.getId().getPath())));

        ModItems.ITEMS.getEntries().forEach(holder -> {
            if (holder.get() instanceof BlockItem) {
                return; // shares the block's translation key
            }
            add(holder.get(), name(holder.getId().getPath()));
        });

        ModEntities.ENTITY_TYPES.getEntries()
                .forEach(holder -> add(holder.get(), name(holder.getId().getPath())));
    }

    /** Config-screen translation keys, one per option in {@link com.fogged.Config}. */
    private void addConfigTranslations() {

        add("force_group.fogged.fog_buoyancy", "Fog Buoyancy");
        add("fogged.configuration.title", "Fogged Configs");
        add("fogged.configuration.section.fogged.common.toml", "Fogged Gameplay");
        add("fogged.configuration.section.fogged.common.toml.title", "Fogged Gameplay");
        add("fogged.configuration.section.fogged.client.toml", "Fogged Rendering");
        add("fogged.configuration.section.fogged.client.toml.title", "Fogged Rendering");
        add("fogged.configuration.boundary", "Boundary");
        add("fogged.configuration.suffocation", "Suffocation");
        add("fogged.configuration.compat", "Other Mods");
        add("fogged.configuration.pillars", "Karst Pillars");
        add("fogged.configuration.layout", "Where They Stand");
        add("fogged.configuration.shape", "How They Are Built");
        add("fogged.configuration.surface", "What Covers Them");
        add("fogged.configuration.plane", "Separation Plane");
        add("fogged.configuration.motes", "Drifting Specks");
        add("fogged.configuration.dither", "Pixel Dither");
        add("fogged.configuration.vapor", "Cold Vapour");
        add("fogged.configuration.debug", "Debug");
        cfg("dimensions", "Fogged Dimensions",
                "Dimension ids the murk exists in, one per line. Anywhere unlisted has no boundary at all. "
                        + "\"*\" means every dimension.");
        cfg("planeHeightSchedule", "Boundary Height Schedule",
                "One \"day=height\" entry per line; the boundary eases between them as the days pass.");
        cfg("planeHeightCycle", "Cycle Height Schedule",
                "Loop the schedule back and forth instead of holding the last height forever.");
        cfg("overdayOffsetNoon", "Daily Offset At Noon",
                "Height added to the schedule at noon -- the low point of the daily rise and fall.");
        cfg("overdayOffsetMidnight", "Daily Offset At Midnight",
                "Height added to the schedule at midnight -- the high point of the daily rise and fall.");
        cfg("fogDistance", "Under-Plane Fog Distance",
                "How far you can see (in blocks) once the camera is under the boundary. Lower = denser murk.");
        cfg("fogStartRaise", "Murk Start Offset",
                "Where the murk begins, from the plane: above it, 0 at it, or below it.");
        cfg("flipFog", "Flip Fog Side",
                "Put the murk above the boundary instead of below it. Does not move the breathing boundary.");
        cfg("enableWorldChanges", "Change The World",
                "Master switch over everything the murk does to blocks and items below the boundary: "
                        + "putting fire out, taking things, turning them into other things. Off leaves "
                        + "the world exactly as it was built.");
        cfg("worldChangeSkip", "Untouched Layer",
                "How many blocks directly under the boundary the murk leaves alone.");
        cfg("worldChangeDelaySeconds", "Working Time",
                "Seconds a block or dropped stack steams under the murk before it changes. 0 changes it "
                        + "at once. Fires and devices go out immediately either way.");
        add("fogged.configuration.group.murkActions", "What The Murk Does");
        add("fogged.configuration.boundary.tooltip", "Where the boundary sits, how the murk behaves at it, and what it does to the world underneath. Shared by the server and its clients: gameplay, not looks.");
        add("fogged.configuration.suffocation.tooltip", "What the murk does to the things breathing in it -- players and mobs -- and how much worse that gets with depth.");
        add("fogged.configuration.compressor", "Air Compressors");
        add("fogged.configuration.compressor.tooltip", "Air compressors and the rooms they pump: how fast they fill them, how fast a hole lets the air out, and what they run on.");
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
        cfg("airtightGraceSeconds", "Air Carried Out Of A Room",
                "Seconds a player keeps breathing a sealed room's air after leaving it. It fades out, so doorways and swinging doors don't flicker the air bar. 0 = none.");
        cfg("enableAirPockets", "Trapped Air Pockets",
                "When the murk rises over a space holding air -- a house, a diving bell, a cave -- the air stays in it above the top of its lowest opening, with no compressor. Off, only a compressor's room holds air under the surface.");
        cfg("pocketDepthPerAtmosphere", "Depth Per Atmosphere",
                "Blocks of murk over a pocket's air line that add one atmosphere of pressure. One of these deep, its air is squeezed into half its room, as far as the floor below allows. Lower squeezes harder.");
        cfg("pocketMinVolume", "Least A Pocket Is Squeezed To",
                "The least share of its trapped room a pocket's air is squeezed into, however deep. 0.75 = the murk floods at most its bottom quarter. 1 = never squeezed.");
        cfg("pocketMaxVolume", "Biggest Space That Traps Air",
                "Blocks of room in the biggest space that keeps its air when the murk rises over it. Bigger ones flood.");
        cfg("pocketScanBudget", "Trapped Air Search Per Tick",
                "Blocks of room the search for trapped air walks per tick, at most, so a surface rising over a town is spread over several ticks.");
        add("fogged.configuration.compat.tooltip", "What the murk does inside other mods: to the survival mods that measure a player, and to Sable's ships and contraptions -- whether it floats them, how heavily it carries them, and how it marks where they cut the surface. Each value is read only when its mod is installed.");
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
        cfg("sableMurkSpinDrag", "Murk Spin Drag",
                "The same for a submerged hull's spin -- what stops a ship rolling on once the murk has "
                        + "righted it.");
        cfg("sableBuoyancyProbes", "Hull Sample Limit",
                "How many float blocks of one hull the murk is measured against at most. A ship with more "
                        + "is sampled instead, so this is the cost per ship per physics step, not a size limit.");
        add("fogged.configuration.pillars.tooltip", "Stone towers raised from bedrock to around the murk's high-water mark, in groups. Worldgen: changes here only reach chunks generated afterwards.");
        add("fogged.configuration.layout.tooltip", "Where the groups stand and how often you meet them.");
        add("fogged.configuration.shape.tooltip", "What one tower is built out of, and the range of builds a group draws from.");
        add("fogged.configuration.surface.tooltip", "Everything laid over the bare rock: its bedding, the scree at its foot, and what grows or freezes on it.");
        add("fogged.configuration.plane.tooltip", "The murk's visible surface: its colour, the foam along its waterline, and how it meets the blocks that cross it. Yours alone; a server cannot dictate it.");
        add("fogged.configuration.motes.tooltip", "The specks drifting inside the murk -- the same puff a nozzle filter breathes out, hanging in the air around you so the murk reads as somewhere you are rather than a colour over the lens.");
        cfg("motesPerTick", "Specks Per Tick",
                "How many specks are cast into the murk each tick while you are inside it. Each lives about "
                        + "half a second, so this is roughly a tenth of what hangs in the air at once. 0 "
                        + "leaves the murk empty.");
        cfg("motesRange", "Speck Range",
                "How far out from you specks are cast, in blocks, capped at the murk's own fog distance.");
        cfg("motesDrift", "Speck Drift",
                "How fast a speck drifts, in blocks per tick -- mostly sideways with a slight sink. 0 leaves "
                        + "them hanging still.");
        add("fogged.configuration.dither.tooltip", "The pixel dither: how the plane thins out around the camera, and the grain of every dithered edge. Under an Iris shader pack this is also how the whole murk is drawn.");
        add("fogged.configuration.vapor.tooltip", "The cold-vapour layer: stacked mist sheets over the surface, terraced by a noise field so the plane never reads as dead flat.");
        add("fogged.configuration.debug.tooltip", "Ways of seeing what the renderer is doing: raw views of the buffers behind the murk, a readout of its state, and whether compatibility trouble is logged.");
        add("fogged.configuration.group.murkActions.tooltip", "Three switches over everything the murk does to blocks and items, each one governing the list of the same name below.");
        cfg("murkThirstScale", "Thirst Under the Murk",
                "With Thirst Was Taken: how fast a player under the boundary loses water, as a share of "
                        + "the usual rate. The murk is a wet place; 0.25 is a quarter of the usual thirst. "
                        + "1 leaves thirst alone. Does nothing without that mod.");
        cfg("murkColdness", "Cold Under the Murk",
                "With Cold Sweat: how much colder it is for a player under the boundary, as the share of "
                        + "the world's warmth the murk takes away. Warmth is the world temperature's margin "
                        + "above Cold Sweat's minimum habitable temperature, so a sixth takes a sixth of "
                        + "that -- always colder, never below where the world already was. 0 leaves the "
                        + "temperature alone. Does nothing without that mod.");
        cfg("enableExtinguish", "Extinguish Fire",
                "The murk puts fire out under the boundary: fires vanish, lava freezes, torches fall, "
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
        cfg("enableScour", "Scour Blocks",
                "The murk takes things out under the boundary: everything in the list below, broken "
                        + "without drops, and farmland, which reverts and loses what was planted on it.");
        cfg("scourAllPlants", "Wilt Every Plant",
                "Everything that grows goes under the boundary, from any mod, judged by what a block is rather "
                        + "than by its id: flowers, saplings, grasses, crops, mushrooms, vines, leaves. Off leaves "
                        + "the list to name each one.");
        cfg("scouredBlocks", "Scoured Blocks",
                "Extra blocks the murk breaks under the boundary, on top of the built-in scour. Broken "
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
                "What the murk turns things into under the boundary -- placed blocks and dropped stacks "
                        + "alike, from one list.\n"
                        + "Syntax: [count] from = [count] to [@depth] [!silent]\n"
                        + "from: a block id, an item id, an id with '*' wildcards, or a '#' tag. "
                        + "'minecraft:' may be left off.\n"
                        + "to: one id. A BLOCK replaces a placed block and keeps the properties they "
                        + "share; an ITEM breaks it and drops instead.\n"
                        + "count: how many a dropped stack gives up, and how many it gets back. 1 to 64. "
                        + "Counts are about stacks: an entry with one does not touch placed blocks, "
                        + "unless it is the number of items a broken block drops.\n"
                        + "@depth: only this far below the surface, in blocks. Moves with the boundary. "
                        + "0 to 512.\n"
                        + "!silent: keep it out of JEI. Everything else is listed there.\n"
                        + "coal_ore=stone !silent\n"
                        + "moss_block=coarse_dirt @50\n"
                        + "4 diamond=2 dirt\n"
                        + "#minecraft:leaves=1 stick !silent\n"
                        + "create:*_casing=mud @20");
        cfg("itemTransforms", "Item Transforms",
                "\"from=to\" swaps for dropped items, by item id. All of them are listed in JEI.");
        cfg("playerSuffocation", "Player Suffocation",
                "Players drown under the boundary: air drains, then drowning damage.");
        cfg("airLossPerTick", "Air Loss Per Tick",
                "Air a player loses per tick, out of 300. Higher = drown faster.");
        cfg("depthScaling", "Depth Scaling",
                "The murk bites harder the deeper you go: air drains faster and breathing spheres shrink.");
        cfg("depthScalingBlocks", "Depth Step",
                "How many blocks below the boundary make up one step of scaling. 0 disables it.");
        cfg("depthScalingPercent", "Depth Step Percent",
                "Per step: air loss up by this percent, nozzle-filter sphere radius down by it. Steps compound.");
        cfg("mobSuffocation", "Mob Suffocation",
                "Non-allowed mobs cannot spawn in the murk and take damage once they linger there.");
        cfg("mobSpawnsInBreathingSpheres", "Mobs Spawn In Breathing Spheres",
                "Nozzle-filter spheres are exempt from the spawn ban: mobs spawn inside them as they would above the boundary.");
        cfg("mobEscape", "Mobs Flee The Murk",
                "Suffocating mobs run for the nearest breathing sphere, or climb towards the boundary.");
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
        cfg("pillarRidgeLengthMin", "Shortest Ridge",
                "Shortest a ridge may run, end to end, in blocks.");
        cfg("pillarRidgeLengthMax", "Longest Ridge",
                "Longest a ridge may run, in blocks. A ridge may be longer than the spacing between groups.");
        cfg("pillarIsleRadius", "Isle Cluster Radius",
                "How far from its middle a cluster scatters its isles, in blocks.");
        cfg("pillarDensity", "Isle Density",
                "How thickly a cluster packs its isles. Ridges ignore this -- a crest is continuous.");
        cfg("pillarRadiusMin", "Thinnest Pillar",
                "Radius in blocks of the thinnest tower.");
        cfg("pillarRadiusMax", "Thickest Pillar",
                "Radius in blocks of the thickest tower.");
        cfg("pillarLedges", "Pillar Shelves",
                "Most flat benches a tower may carry on its flanks. These are what greenery grows on.");
        cfg("pillarGreenery", "Pillar Greenery",
                "Grass the level ground on a tower -- its cap and its shelves -- and scatter foliage over it. Sheer faces stay bare.");
        cfg("pillarGreeneryDepth", "Pillar Greenery Depth",
                "How far below the murk's high-water mark greenery still grows. Deeper shelves are left bare.");
        cfg("pillarClimate", "Pillar Climate Dressing",
                "Snow and icicles on cold towers, leaves and vines and bushes on warm wet ones, grass on the rest.");
        cfg("pillarBaseErosion", "Pillar Base Erosion",
                "How far the scree skirt spreads where a tower meets the ground, so it runs into the landscape instead of being stamped through it.");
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
        cfg("fogWalkerFilterBlacklist", "Fog Walker Filter Blacklist",
                "Intake filters that will not fit into a fog walker: an item id per line, or an item tag with a "
                        + "leading '#'. A fitted filter catches one block of murk per second its wearer breathes "
                        + "the murk through it, faster deeper down, so its capacity is how many seconds it lasts "
                        + "at the boundary.");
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
        cfg("renderPlane", "Render Separation Plane",
                "Draw the murk surface at the breathing boundary.");
        cfg("planeColor", "Plane Colour",
                "Colour of the murk surface. Its alpha is ignored -- the plane always draws opaque.");
        cfg("foamColor", "Foam Colour",
                "Colour of the foam ring around everything crossing the surface. Alpha scales how strongly it shows.");
        cfg("foamWidth", "Foam Width",
                "How far the foam reaches (in blocks) from every edge. 0 disables it.");
        cfg("foamReach", "Foam Reach",
                "How far above and below the plane something still raises foam. Full strength at the "
                        + "plane, fading to nothing at this distance. 0 restricts the foam to what the "
                        + "plane actually cuts through. The plane sits at a fractional height in its "
                        + "block row, so a reach under about 0.65 never reaches the row below it.");
        cfg("sableFoam", "Sable Sub-Level Foam",
                "Also ring Sable ships and contraptions with foam. No effect without Sable installed.");
        cfg("planeSoftOcclusion", "Soft Occlusion Edge",
                "Dissolve the plane against blocks, mobs, machines and flowing water instead of cutting them "
                        + "hard at the boundary, and open a soft disc around everything crossing it, ships "
                        + "and contraptions included. It reads the scene's depth buffer, which other "
                        + "rendering mods can move or replace, so turn it off first if the murk looks wrong.");
        cfg("murkDarkness", "Murk Darkness",
                "The surface's shadow: how much darker the world under the boundary is drawn, by how deep under "
                        + "it each thing lies, from either side. 0 leaves the lighting alone.");
        cfg("volumetricMurk", "Volumetric Murk",
                "Draw the murk under the surface as a volume: the air in sealed rooms and nozzle filters' "
                        + "spheres stays clear, and the murk darkens with depth instead of dimming everything "
                        + "under the surface. Without a shader pack only.");
        cfg("murkMarchSteps", "Murk March Steps",
                "Most steps the volumetric murk takes along a line of sight. Fewer is cheaper.");
        cfg("murkLightDepth", "Murk Light Depth",
                "How many blocks under the surface the murk's light is fully dimmed (by Murk Darkness).");
        cfg("waterlineCellsPerBlock", "Foam Grid Resolution",
                "Cells per block in the foam distance field. Lower is coarser foam and noticeably cheaper.");
        cfg("planeNearDither", "Near-Camera Dither",
                "Dissolve the plane into a pixel dither as the camera comes close, so the surface opens "
                        + "up around the eye instead of snapping in as a hard sheet when the head crosses it.");
        cfg("nearDitherStart", "Dither Start Distance",
                "Inside this many blocks of the camera the plane is thinned all the way to its minimum visibility.");
        cfg("nearDitherEnd", "Dither End Distance",
                "Beyond this many blocks the plane is solid again.");
        cfg("nearDitherMinVisibility", "Dither Minimum Visibility",
                "How much of the plane is left right at the camera: 0 opens it fully, 1 never thins it.");
        cfg("ditherPixelSize", "Dither Pixel Size",
                "Screen pixels per dither cell. 1 is a fine screen-door; larger is chunkier, closer to the foam's look.");
        cfg("vaporColorOffsetRed", "Vapour Red Offset",
                "Red added to the plane colour to get the vapour colour.");
        cfg("vaporColorOffsetGreen", "Vapour Green Offset",
                "Green added to the plane colour to get the vapour colour.");
        cfg("vaporColorOffsetBlue", "Vapour Blue Offset",
                "Blue added to the plane colour to get the vapour colour.");
        cfg("vaporStrength", "Vapour Strength",
                "Overall mist alpha. 0 hides the vapour entirely.");
        cfg("vaporSheets", "Vapour Sheets",
                "How many mist sheets are stacked over the plane.");
        cfg("vaporUndulation", "Vapour Undulation",
                "How high (in blocks) the mist sheets rise off the plane. 0 = flat.");
        cfg("vaporUnderside", "Mist Under The Plane",
                "Mirror the mist sheets below the surface too, so the layer reads the same from either side.");
        cfg("vaporUnderwater", "Mist Under Water",
                "Also draw the mist before the water pass, so a lake veils it instead of it floating on top.");
        cfg("debugView", "Render Debug View",
                "Replace the plane with a raw view of one of the buffers behind it.");
        cfg("debugHud", "Debug Readout",
                "Draw the render state (boundary, fade range, depth capture, hole count) in the corner.");
        cfg("distantHorizons", "Murk Over Distant Horizons",
                "Carry the surface, its foam and the mist out over Distant Horizons' LODs, and hide them while in the murk. Needs Distant Horizons 3.3.0 or newer, and no shader pack.");
        cfg("logRenderCompatWarnings", "Log Compatibility Warnings",
                "Log once when this mod detects it cannot work with the current rendering setup.");
    }

    /** One config option: its display name and the tooltip both screens show under it. */
    private void cfg(String key, String name, String tooltip) {
        add("fogged.configuration." + key, name);
        add("fogged.configuration." + key + ".tooltip", tooltip);
        add("item.fogged.zone_wand", "Zone Wand");
        add("fogged.zone_wand.point", "Point %s at %s %s %s");
        add("fogged.zone_wand.full", "The wand holds at most %s points");
        add("fogged.zone_wand.removed", "Removed zone %s");
        add("fogged.zone_wand.nothing", "No points drawn, and no saved zone here");
        add("fogged.zone_wand.made_clear", "Zone %s made: no murk in it");
        add("fogged.zone_wand.made_floor", "Zone %s made: murk held down to y %s");
        add("fogged.zone_wand.mode_clear", "Mode: clear the murk away");
        add("fogged.zone_wand.mode_floor", "Mode: hold the murk down to the lowest block clicked");
        add("fogged.zone_wand.radius", "Radius %s");
        add("fogged.zone_wand.state", "Radius %s, %s points, %s");
        add("fogged.zone_wand.state_clear", "clears the murk");
        add("fogged.zone_wand.state_floor", "holds the murk down");
        add("fogged.zone_wand.help1", "Use on a block: add a point");
        add("fogged.zone_wand.help2", "Sneak + use on a block: make the zone (no points: remove the zone there)");
        add("fogged.zone_wand.help3", "Use in the air: next radius");
        add("fogged.zone_wand.help4", "Sneak + use in the air: clear or hold down");
    }

    /** Display name for a registry path: the listed name if there is one, else the path spelled out. */
    static String name(String path) {
        return NAMES.getOrDefault(path, titleCase(path));
    }

    private static String titleCase(String path) {
        return Arrays.stream(path.split("_"))
                .map(w -> w.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1))
                .collect(Collectors.joining(" "));
    }
}
