package com.fogged.compat;

import com.fogged.Config;
import com.fogged.CompatConfig;
import com.fogged.PackConfig;
import com.fogged.AirConfig;
import com.fogged.WorldgenConfig;
import com.fogged.MurkConfig;
import com.fogged.RenderConfig;
import com.fogged.Fogged;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import dev.isxander.yacl3.api.ConfigCategory;
import dev.isxander.yacl3.api.ListOption;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.OptionDescription;
import dev.isxander.yacl3.api.OptionGroup;
import dev.isxander.yacl3.api.YetAnotherConfigLib;
import dev.isxander.yacl3.api.controller.ColorControllerBuilder;
import dev.isxander.yacl3.api.controller.DoubleSliderControllerBuilder;
import dev.isxander.yacl3.api.controller.EnumControllerBuilder;
import dev.isxander.yacl3.api.controller.IntegerSliderControllerBuilder;
import dev.isxander.yacl3.api.controller.StringControllerBuilder;
import dev.isxander.yacl3.api.controller.TickBoxControllerBuilder;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.common.ModConfigSpec;

// The YACL config screen, the only place naming YACL types, used only when FoggedClient finds it loaded.
// Every option binds to Config's spec values and reuses its translation keys, so the screens never disagree.
public final class YaclCompatibility {

    private static final String KEY = "fogged.configuration.";

    private YaclCompatibility() {
    }

    // Null if YACL is present but its API has moved on: the caller falls back to NeoForge's screen
    // rather than taking the whole config UI down with it.
    public static Screen screen(Screen parent) {
        try {
            return build(parent);
        } catch (RuntimeException | LinkageError e) {
            Fogged.LOGGER.warn("Fogged: could not build the YACL config screen; using NeoForge's instead", e);
            return null;
        }
    }

    private static Screen build(Screen parent) {
        return YetAnotherConfigLib.createBuilder()
                .title(Component.translatable("fogged.configuration.title"))
                .category(murk())
                .category(suffocation())
                .category(compressor())
                .category(datapacks())
                .category(compat())
                .category(pillars())
                .category(plane())
                .category(debug())
                .save(() -> {
                    Config.COMMON_SPEC.save();
                    Config.CLIENT_SPEC.save();
                })
                .build()
                .generateScreen(parent);
    }

    private static ConfigCategory murk() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "murk"))
                .tooltip(Component.translatable(KEY + "murk.tooltip"))
                .group(strings("dimensions", MurkConfig.DIMENSIONS))
                .group(strings("planeHeightSchedule", MurkConfig.PLANE_HEIGHT_SCHEDULE))
                .option(bool("planeHeightCycle", MurkConfig.PLANE_HEIGHT_CYCLE))
                .option(dbl("overdayOffsetNoon", MurkConfig.OVERDAY_OFFSET_NOON, -64.0, 64.0, 0.25))
                .option(dbl("overdayOffsetMidnight", MurkConfig.OVERDAY_OFFSET_MIDNIGHT, -64.0, 64.0, 0.25))
                .option(integer("fogDistance", MurkConfig.FOG_DISTANCE, 4, 256, 1))
                .option(bool("enableWorldChanges", MurkConfig.ENABLE_WORLD_CHANGES))
                .option(integer("worldChangeSkip", MurkConfig.WORLD_CHANGE_SKIP, 0, 64, 1))
                .option(integer("worldChangeDelaySeconds", MurkConfig.WORLD_CHANGE_DELAY, 0, 60, 1))
                // The three switches together, under one heading, and then the three lists they govern
                // in the same order. They cannot be interleaved with their lists: a category renders
                // every loose option BEFORE any of its groups, and a list IS a group.
                .group(OptionGroup.createBuilder()
                        .name(Component.translatable(KEY + "group.murkActions"))
                        .description(describe("group.murkActions"))
                        .option(bool("enableExtinguish", MurkConfig.ENABLE_EXTINGUISH))
                        .option(bool("enableScour", MurkConfig.ENABLE_SCOUR))
                        .option(bool("scourAllPlants", MurkConfig.SCOUR_ALL_PLANTS))
                        .option(bool("enableTransforms", MurkConfig.ENABLE_TRANSFORMS))
                        .build())
                .group(strings("snuffedDevices", MurkConfig.SNUFFED_DEVICES))
                .group(strings("scouredBlocks", MurkConfig.SCOURED_BLOCKS))
                .group(strings("transforms", MurkConfig.TRANSFORMS))
                .build();
    }

    private static ConfigCategory suffocation() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "suffocation"))
                .tooltip(Component.translatable(KEY + "suffocation.tooltip"))
                .option(bool("playerSuffocation", AirConfig.PLAYER_SUFFOCATION))
                .option(integer("airLossPerTick", AirConfig.AIR_LOSS_PER_TICK, 1, 300, 1))
                .option(bool("depthScaling", AirConfig.DEPTH_SCALING))
                .option(dbl("depthScalingBlocks", AirConfig.DEPTH_SCALING_BLOCKS, 0.0, 128.0, 1.0))
                .option(dbl("depthScalingPercent", AirConfig.DEPTH_SCALING_PERCENT, 0.0, 100.0, 0.5))
                .option(bool("mobSuffocation", AirConfig.MOB_SUFFOCATION))
                .option(bool("mobSpawnsInBreathingSpheres", AirConfig.MOB_SPAWNS_IN_SPHERES))
                .option(bool("mobEscape", AirConfig.MOB_ESCAPE))
                .option(integer("mobSuffocateDelaySeconds", AirConfig.MOB_SUFFOCATE_DELAY, 0, 600, 1))
                .option(dbl("mobSuffocateDamage", AirConfig.MOB_SUFFOCATE_DAMAGE, 0.0, 40.0, 0.5))
                .group(strings("allowedMobs", AirConfig.ALLOWED_MOBS))
                .group(strings("fogWalkerFilterBlacklist", AirConfig.FOG_WALKER_FILTER_BLACKLIST))
                .build();
    }

    private static ConfigCategory compressor() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "compressor"))
                .tooltip(Component.translatable(KEY + "compressor.tooltip"))
                .option(integer("compressorFillRate", AirConfig.COMPRESSOR_FILL_RATE, 1, 2_000, 1))
                .option(dbl("airLeakRate", AirConfig.AIR_LEAK_RATE, 0.5, 100.0, 0.5))
                .option(dbl("intakeDuctLossPercent", AirConfig.INTAKE_DUCT_LOSS, 0.0, 25.0, 0.5))
                .option(dbl("intakeFilterCleanRate", AirConfig.FILTER_CLEAN_RATE, 0.0, 100.0, 0.5))
                .option(dbl("compressorFilterFePerBlock", AirConfig.COMPRESSOR_FILTER_FE, 0.0, 100.0, 0.5))
                .option(dbl("kineticStress", AirConfig.KINETIC_STRESS, 0.0, 4096.0, 16.0))
                .option(bool("enableAirPockets", AirConfig.ENABLE_AIR_POCKETS))
                .option(integer("pocketMaxVolume", AirConfig.POCKET_MAX_VOLUME, 16, 32_768, 16))
                .group(strings("intakeFilters", AirConfig.INTAKE_FILTERS))
                .build();
    }

    // The mod's own conversion packs, one switch each. The packs themselves are datapacks, so a world
    // can also turn one off in its own pack list; these are the same answer given from the mods menu.
    private static ConfigCategory datapacks() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "datapacks"))
                .tooltip(Component.translatable(KEY + "datapacks.tooltip"))
                .option(bool("grassScourch", PackConfig.PACK_GRASS_SCOURCH))
                .option(bool("mossScourch", PackConfig.PACK_MOSS_SCOURCH))
                .option(bool("copperOxidation", PackConfig.PACK_COPPER_OXIDATION))
                .option(bool("silverfishSuffocation", PackConfig.PACK_SILVERFISH_SUFFOCATION))
                .option(bool("coalRemover", PackConfig.PACK_COAL_REMOVER))
                .option(bool("deadFarms", PackConfig.PACK_DEAD_FARMS))
                .option(bool("plantScouring", PackConfig.PACK_PLANT_SCOURING))
                .option(bool("deviceSnuffing", PackConfig.PACK_DEVICE_SNUFFING))
                .option(bool("mushroomSurvival", PackConfig.PACK_MUSHROOM_SURVIVAL))
                .build();
    }

    private static ConfigCategory compat() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "compat"))
                .tooltip(Component.translatable(KEY + "compat.tooltip"))
                .option(dbl("murkThirstScale", CompatConfig.MURK_THIRST_SCALE, 0.0, 1.0, 0.05))
                .option(dbl("murkColdness", CompatConfig.MURK_COLDNESS, 0.0, 1.0, 0.05))
                .option(bool("sableFoam", CompatConfig.SABLE_FOAM))
                .option(bool("sableBuoyancy", CompatConfig.SABLE_BUOYANCY))
                .option(dbl("sableMurkDensity", CompatConfig.SABLE_MURK_DENSITY, 0.0, 8.0, 0.05))
                .option(dbl("sableMurkDrag", CompatConfig.SABLE_MURK_DRAG, 0.0, 20.0, 0.25))
                .group(strings("sableFloatBlocks", CompatConfig.SABLE_FLOAT_BLOCKS))
                .build();
    }

    private static ConfigCategory plane() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "plane"))
                .tooltip(Component.translatable(KEY + "plane.tooltip"))
                .option(bool("renderPlane", RenderConfig.RENDER_PLANE))
                // Plane alpha is ignored by the renderer (it always draws opaque), so don't offer it.
                .option(color("planeColor", RenderConfig.PLANE_COLOR, false))
                .option(color("foamColor", RenderConfig.FOAM_COLOR, true))
                .option(dbl("foamWidth", RenderConfig.FOAM_WIDTH, 0.0, 8.0, 0.25))
                .option(bool("planeSoftOcclusion", RenderConfig.PLANE_SOFT_OCCLUSION))
                .option(dbl("murkDarkness", RenderConfig.MURK_DARKNESS, 0.0, 1.0, 0.05))
                .option(bool("volumetricMurk", RenderConfig.VOLUMETRIC_MURK))
                .group(OptionGroup.createBuilder()
                        .name(Component.translatable(KEY + "motes"))
                        .description(describe("motes"))
                        .option(integer("motesPerTick", RenderConfig.MOTES_PER_TICK, 0, 64, 1))
                        .build())
                .group(OptionGroup.createBuilder()
                        .name(Component.translatable(KEY + "dither"))
                        .description(describe("dither"))
                        .option(bool("planeNearDither", RenderConfig.PLANE_NEAR_DITHER))
                        .build())
                .group(OptionGroup.createBuilder()
                        .name(Component.translatable(KEY + "vapor"))
                        .description(describe("vapor"))
                        .option(dbl("vaporStrength", RenderConfig.VAPOR_STRENGTH, 0.0, 1.0, 0.05))
                        .build())
                .build();
    }

    private static ConfigCategory pillars() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "pillars"))
                .tooltip(Component.translatable(KEY + "pillars.tooltip"))
                .option(bool("generatePillars", WorldgenConfig.GENERATE_PILLARS))
                .group(OptionGroup.createBuilder()
                        .name(Component.translatable(KEY + "layout"))
                        .description(describe("layout"))
                        .option(integer("pillarGroupSpacing", WorldgenConfig.PILLAR_GROUP_SPACING, 64, 60000, 500))
                        .option(bool("pillarSpawnGroup", WorldgenConfig.PILLAR_SPAWN_GROUP))
                        .option(dbl("pillarRidgeChance", WorldgenConfig.PILLAR_RIDGE_CHANCE, 0.0, 1.0, 0.05))
                        .build())
                .group(OptionGroup.createBuilder()
                        .name(Component.translatable(KEY + "shape"))
                        .description(describe("shape"))
                        .option(text("pillarBlock", WorldgenConfig.PILLAR_BLOCK))
                        .option(dbl("pillarRadiusMin", WorldgenConfig.PILLAR_RADIUS_MIN, 1.0, 24.0, 0.5))
                        .option(dbl("pillarRadiusMax", WorldgenConfig.PILLAR_RADIUS_MAX, 1.0, 24.0, 0.5))
                        .option(integer("pillarTopMin", WorldgenConfig.PILLAR_TOP_MIN, -128, 128, 1))
                        .option(integer("pillarTopMax", WorldgenConfig.PILLAR_TOP_MAX, 0, 128, 1))
                        .option(dbl("pillarTilt", WorldgenConfig.PILLAR_TILT, 0.0, 20.0, 0.5))
                        .build())
                .group(OptionGroup.createBuilder()
                        .name(Component.translatable(KEY + "surface"))
                        .description(describe("surface"))
                        .option(bool("pillarStoneBands", WorldgenConfig.PILLAR_STONE_BANDS))
                        .option(bool("pillarClimate", WorldgenConfig.PILLAR_CLIMATE))
                        .option(bool("pillarGreenery", WorldgenConfig.PILLAR_GREENERY))
                        .build())
                .build();
    }

    private static ConfigCategory debug() {
        return ConfigCategory.createBuilder()
                .name(Component.translatable(KEY + "debug"))
                .tooltip(Component.translatable(KEY + "debug.tooltip"))
                .option(Option.<Config.DebugView>createBuilder()
                        .name(Component.translatable(KEY + "debugView"))
                        .description(describe("debugView"))
                        .binding(RenderConfig.DEBUG_VIEW.getDefault(), RenderConfig.DEBUG_VIEW, RenderConfig.DEBUG_VIEW::set)
                        .controller(opt -> EnumControllerBuilder.create(opt).enumClass(Config.DebugView.class))
                        .build())
                .option(bool("debugHud", RenderConfig.DEBUG_HUD))
                .option(bool("distantHorizons", CompatConfig.DISTANT_HORIZONS))
                .build();
    }

    // --- option builders -------------------------------------------------------------------------

    private static Option<Boolean> bool(String key, ModConfigSpec.BooleanValue value) {
        return Option.<Boolean>createBuilder()
                .name(Component.translatable(KEY + key))
                .description(describe(key))
                .binding(value.getDefault(), value, value::set)
                .controller(TickBoxControllerBuilder::create)
                .build();
    }

    private static Option<String> text(String key, ModConfigSpec.ConfigValue<String> value) {
        return Option.<String>createBuilder()
                .name(Component.translatable(KEY + key))
                .description(describe(key))
                .binding(value.getDefault(), value, value::set)
                .controller(StringControllerBuilder::create)
                .build();
    }

    private static Option<Integer> integer(String key, ModConfigSpec.IntValue value, int min, int max, int step) {
        return Option.<Integer>createBuilder()
                .name(Component.translatable(KEY + key))
                .description(describe(key))
                .binding(value.getDefault(), value, value::set)
                .controller(opt -> IntegerSliderControllerBuilder.create(opt).range(min, max).step(step))
                .build();
    }

    private static Option<Double> dbl(String key, ModConfigSpec.DoubleValue value,
                                      double min, double max, double step) {
        return Option.<Double>createBuilder()
                .name(Component.translatable(KEY + key))
                .description(describe(key))
                .binding(value.getDefault(), value, value::set)
                .controller(opt -> DoubleSliderControllerBuilder.create(opt).range(min, max).step(step))
                .build();
    }

    // Packed ARGB int <-> java.awt.Color, which is what YACL's picker binds to. allowAlpha(false) hides
    // the alpha slider for colours whose alpha the renderer ignores; the stored alpha is left untouched.
    private static Option<Color> color(String key, ModConfigSpec.IntValue value, boolean alpha) {
        Supplier<Color> get = () -> new Color(value.getAsInt(), true);
        Consumer<Color> set = c -> value.set(c.getRGB());
        return Option.<Color>createBuilder()
                .name(Component.translatable(KEY + key))
                .description(describe(key))
                .binding(new Color(value.getDefault(), true), get, set)
                .controller(opt -> ColorControllerBuilder.create(opt).allowAlpha(alpha))
                .build();
    }

    // Lists are groups, copied in and out as YACL returns its own list; lists past COLLAPSE_FROM entries
    // start folded so they don't bury the options.
    private static final int COLLAPSE_FROM = 5;

    private static ListOption<String> strings(String key, ModConfigSpec.ConfigValue<List<? extends String>> value) {
        assert key != null && !key.isEmpty() : "option without a key";
        assert value != null : "option without a value";
        return ListOption.<String>createBuilder()
                .collapsed(value.get().size() >= COLLAPSE_FROM)
                .name(Component.translatable(KEY + key))
                .description(describe(key))
                .binding(new ArrayList<>(value.getDefault()),
                        () -> new ArrayList<>(value.get()),
                        list -> value.set(new ArrayList<>(list)))
                .controller(StringControllerBuilder::create)
                .initial("")
                .build();
    }

    private static OptionDescription describe(String key) {
        return OptionDescription.of(Component.translatable(KEY + key + ".tooltip"));
    }
}
