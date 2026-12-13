package com.fogged.render;

import com.fogged.Config;
import com.fogged.MurkConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.material.FogType;

/**
 * The murk's fog and fade distances: every pass reads them here, and fogged_murkfog.glsl draws the
 * curves, so the plane, vapour, volume and terrain fog all end in the same place.
 */
public final class MurkFog {
    private MurkFog() {
    }

    // Fog starts a quarter of the way to its end, as vanilla's own murk-like fogs do.
    private static final float START_RATIO = 0.25F;
    // From inside, the surface fogs out sooner than the murk around it, so it never shows as a sheet.
    private static final float SURFACE_RATIO = 0.15F;
    // The rim fades over the last fifth of the reach.
    private static final float RIM_RATIO = 0.8F;

    /** Where the murk's fog is full, in blocks (the synced fog distance). */
    public static float end() {
        return Config.synced(MurkConfig.FOG_DISTANCE);
    }

    /** Where the murk's fog begins. */
    public static float start() {
        return startFor(end());
    }

    /** Where a fog that is full at {@code end} begins. */
    public static float startFor(float end) {
        assert end >= 0.0F : "fog end " + end;
        return end * START_RATIO;
    }

    /** Where the surface seen from inside the murk is fogged out. */
    public static float surfaceEnd() {
        return end() * SURFACE_RATIO;
    }

    /** Where a rim that is gone at {@code reach} starts to fade. */
    public static float rimStart(float reach) {
        assert reach >= 0.0F : "reach " + reach;
        return reach * RIM_RATIO;
    }

    /**
     * How far out the murk's shape (its wells and cuts) is kept: the render distance with a margin, or as
     * far as Distant Horizons draws LODs, which the surface reaches too.
     */
    public static float shapeReach(Minecraft mc) {
        assert mc != null : "reach without a client";
        float vanilla = mc.options.getEffectiveRenderDistance() * 16.0F + 64.0F;
        return Math.max(vanilla, com.fogged.compat.DistantHorizonsCompatibility.lodReach());
    }

    /**
     * How far the surface may reach on the camera's side: the murk fog's end below it, the render distance
     * above it, and the scene fog's end in a fluid, where a surface past it showed as a hard sheet.
     */
    public static float visibleReach(Minecraft mc, Camera camera, boolean below) {
        assert mc != null && camera != null : "reach without a frame";
        boolean murkSide = below && (mc.level == null || AirtightView.viewInMurk(mc.level, camera.getPosition()));
        float reach = murkSide ? end() : mc.options.getEffectiveRenderDistance() * 16.0F;
        if (camera.getFluidInCamera() != FogType.NONE) {
            reach = Math.min(reach, RenderSystem.getShaderFogEnd());
        }
        // The projection's far plane clips anything past it, so a fade beyond it would end as a hard ring.
        return Math.min(reach, mc.gameRenderer.getDepthFar());
    }
}
