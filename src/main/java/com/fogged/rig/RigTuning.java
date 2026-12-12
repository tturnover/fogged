package com.fogged.rig;

import com.google.gson.JsonObject;

import net.minecraft.resources.ResourceLocation;

/**
 * The numbers behind a rig, from {@code assets/<ns>/rigs/<entity>.json}: every field optional, the file
 * too. Each field is described in blockbench/README.md ("Tuning file").
 */
public record RigTuning(
        ResourceLocation texture,
        String idle,
        String walk,
        String walkBack,
        String strafeLeft,
        String strafeRight,
        String turnLeft,
        String turnRight,
        String run,
        String jump,
        float runSpeed,
        float runThreshold,
        float walkSpeed,
        float walkThreshold,
        float turnSpeed,
        float turnThreshold,
        float blendTime,
        float maxStep,
        float reachDown,
        float bodySmoothing,
        float footSmoothing,
        float tiltSmoothing,
        float ease,
        float plantLow,
        float plantHigh,
        float shadowRadius) {

    public static RigTuning parse(ResourceLocation id, JsonObject o) {
        assert id != null : "tuning of no rig";
        assert id.getPath() != null && !id.getPath().isEmpty() : "rig id with no path";
        String name = id.getPath();
        return new RigTuning(
                o != null && o.has("texture") ? ResourceLocation.parse(o.get("texture").getAsString())
                        : ResourceLocation.fromNamespaceAndPath(id.getNamespace(), "textures/entity/" + name + ".png"),
                string(o, "idle", "animation." + name + ".idle"),
                string(o, "walk", "animation." + name + ".walk"),
                string(o, "walk_back", "animation." + name + ".walk_back"),
                string(o, "strafe_left", "animation." + name + ".strafe_left"),
                string(o, "strafe_right", "animation." + name + ".strafe_right"),
                string(o, "turn_left", "animation." + name + ".turn_left"),
                string(o, "turn_right", "animation." + name + ".turn_right"),
                string(o, "run", "animation." + name + ".run"),
                string(o, "jump", "animation." + name + ".jump"),
                number(o, "run_speed", 0),
                number(o, "run_threshold", 0),
                number(o, "walk_speed", 0),
                number(o, "walk_threshold", 0.3f),
                number(o, "turn_speed", 0),
                number(o, "turn_threshold", 25),
                number(o, "blend_time", 0.25f),
                number(o, "max_step", -1),
                number(o, "reach_down", 3),
                number(o, "body_smoothing", 8),
                number(o, "foot_smoothing", 12),
                number(o, "tilt_smoothing", 6),
                number(o, "ease", 8),
                number(o, "plant_low", 0.5f),
                number(o, "plant_high", 3),
                number(o, "shadow_radius", 0.8f));
    }

    RigTuning withTexture(ResourceLocation texture) {
        return new RigTuning(texture, idle, walk, walkBack, strafeLeft, strafeRight, turnLeft, turnRight,
                run, jump, runSpeed, runThreshold, walkSpeed, walkThreshold, turnSpeed, turnThreshold, blendTime, maxStep, reachDown,
                bodySmoothing, footSmoothing, tiltSmoothing, ease, plantLow, plantHigh, shadowRadius);
    }

    private static String string(JsonObject o, String key, String fallback) {
        return o != null && o.has(key) ? o.get(key).getAsString() : fallback;
    }

    private static float number(JsonObject o, String key, float fallback) {
        return o != null && o.has(key) ? o.get(key).getAsFloat() : fallback;
    }
}
