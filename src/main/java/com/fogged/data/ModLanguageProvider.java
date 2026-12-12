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
        zoneWandTranslations();
        add("block.fogged.fog_clearing.radius", "Radius: %s blocks");

        // Custom death messages (keyed by each damage type's message_id).
        // JEI category for the murk's block conversions (see FoggedJeiPlugin); only shown when JEI is in.
        add("fogged.jei.murk_transform", "Murk Conversion");
        add("fogged.jei.murk_sequence", "Murk Sequence");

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
        createTranslations();
        tooltipTranslations();
        datapackTranslations();
    }

    private void createTranslations() {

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
    }

    private void tooltipTranslations() {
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
        add("fogged.tooltip.air_intake.behaviour2", "Needs a _filter_ fitted, which _clogs_ in time: take it out and _wash_ it in water.");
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
        add("advancements.fogged.root.title", "Breathtaking");
        add("advancements.fogged.root.description", "Below the surface the murk steals your breath. Wear a Fog Walker with a filter to breathe in it.");
        add("advancements.fogged.filtered.title", "A Breath of Fresh Wool");
        add("advancements.fogged.filtered.description", "Your filter holds the murk you breathe and clogs in time. Watch its timer by your air bar.");
        add("advancements.fogged.clogged.title", "Clog Day Afternoon");
        add("advancements.fogged.clogged.description", "A clogged filter lets no air through. Wash it: drop it in water, or send it through a Create fan.");
        add("advancements.fogged.air_below.title", "Room to Breathe");
        add("advancements.fogged.air_below.description", "You breathe clean air under the surface. Seal a room and feed it with an Air Compressor to make your own.");
        add("advancements.fogged.scoured.title", "Got Murked");
        add("advancements.fogged.scoured.description", "Things left under the surface change. Keep what you value above it.");
        add("advancements.fogged.fog_detector.title", "Murk My Words");
        add("advancements.fogged.fog_detector.description", "A Fog Detector gives a redstone signal by how deep the murk is over it.");
        add("fogged.tooltip.filter.polluted_name", "Polluted %s");
        add("fogged.tooltip.filter.polluted", "Murk held: %s / %s");
        add("fogged.tooltip.filter.summary", "A _filter_ holding _murk_. Wash it and it _clears_ for use again.");
        add("fogged.tooltip.filter.condition1", "When soaked in water");
        add("fogged.tooltip.filter.behaviour1", "Sheds the _murk_ a little every second: _dropped in_ water, or set down with water _against a side_.");
        add("fogged.tooltip.filter.condition2", "When fan-washed (Create)");
        add("fogged.tooltip.filter.behaviour2", "Comes out _clean_ at once. Wool comes out _white_.");
        add("fogged.tooltip.filter.condition3", "When crafted into a filter");
        add("fogged.tooltip.filter.behaviour3", "The new filter keeps the worst _murk_ that went in: crafting is no _wash_.");
    }

    private void datapackTranslations() {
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
    }

    /** Config-screen translation keys, one per option in {@link com.fogged.Config}. */
    private void addConfigTranslations() {

        add("force_group.fogged.fog_buoyancy", "Fog Buoyancy");
        add("fogged.configuration.title", "Fogged Configs");
        add("fogged.configuration.section.fogged.common.toml", "Fogged Gameplay");
        add("fogged.configuration.section.fogged.common.toml.title", "Fogged Gameplay");
        add("fogged.configuration.section.fogged.client.toml", "Fogged Rendering");
        add("fogged.configuration.section.fogged.client.toml.title", "Fogged Rendering");
        add("fogged.configuration.murk", "Murk");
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
        add("fogged.configuration.group.murkActions", "What The Murk Does");
        add("fogged.configuration.murk.tooltip", "Where the surface sits, how the murk behaves at it, and what it does to the world underneath. Shared by the server and its clients: gameplay, not looks.");
        add("fogged.configuration.suffocation.tooltip", "What the murk does to the things breathing in it -- players and mobs -- and how much worse that gets with depth.");
        add("fogged.configuration.compressor", "Air Compressors");
        add("fogged.configuration.compressor.tooltip", "Air compressors and the rooms they pump: how fast they fill them, how fast a hole lets the air out, and what they run on.");
        add("fogged.configuration.compat.tooltip", "What the murk does inside other mods: to the survival mods that measure a player, and to Sable's ships and contraptions -- whether it floats them, how heavily it carries them, and how it marks where they cut the surface. Each value is read only when its mod is installed.");
        add("fogged.configuration.pillars.tooltip", "Stone towers raised from bedrock to around the murk's high-water mark, in groups. Worldgen: changes here only reach chunks generated afterwards.");
        add("fogged.configuration.layout.tooltip", "Where the groups stand and how often you meet them.");
        add("fogged.configuration.shape.tooltip", "What one tower is built out of, and the range of builds a group draws from.");
        add("fogged.configuration.surface.tooltip", "Everything laid over the bare rock: its bedding, the scree at its foot, and what grows or freezes on it.");
        add("fogged.configuration.plane.tooltip", "The murk's visible surface: its colour, the foam along its waterline, and how it meets the blocks that cross it. Yours alone; a server cannot dictate it.");
        add("fogged.configuration.motes.tooltip", "The specks drifting inside the murk -- the same puff a nozzle filter breathes out, hanging in the air around you so the murk reads as somewhere you are rather than a colour over the lens.");
        add("fogged.configuration.dither.tooltip", "The pixel dither: how the plane thins out around the camera, and the grain of every dithered edge. Under an Iris shader pack this is also how the whole murk is drawn.");
        add("fogged.configuration.vapor.tooltip", "The cold-vapour layer: stacked mist sheets over the surface, terraced by a noise field so the plane never reads as dead flat.");
        add("fogged.configuration.debug.tooltip", "Ways of seeing what the renderer is doing: raw views of the buffers behind the murk, a readout of its state, and whether compatibility trouble is logged.");
        add("fogged.configuration.group.murkActions.tooltip", "Three switches over everything the murk does to blocks and items, each one governing the list of the same name below.");

        new ConfigLangEn(this).addAll();
    }

    // The zone wand: its name, what it says as it is used, and its help lines.
    private void zoneWandTranslations() {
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

    /** One config option: its display name and the tooltip both screens show under it. */
    private void cfg(String key, String name, String tooltip) {
        add("fogged.configuration." + key, name);
        add("fogged.configuration." + key + ".tooltip", tooltip);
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
