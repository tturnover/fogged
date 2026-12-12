package com.fogged.render;

import com.fogged.Config;
import com.fogged.RenderConfig;
import com.fogged.compat.DistantHorizonsCompatibility;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.phys.Vec3;
import static com.fogged.render.PlanePackPass.*;
import static com.fogged.render.FogPlaneRenderer.*;

/** The surface plane's shader uniforms shared by every pass that draws it: surface, noise, dither and fog. */
final class PlaneUniforms {
    private PlaneUniforms() {
    }

    /**
     * Only in the murk does the surface get the murk fog; above it, the scene fog stays, so the plane
     * dissolves into whatever the world fades to instead of cutting a hard edge at the chunk border.
     */
    static void planeFog(boolean below, float r, float g, float b) {
        assert r >= 0.0F && g >= 0.0F && b >= 0.0F : "negative fog colour";
        assert r <= 1.0F && g <= 1.0F && b <= 1.0F : "fog colour over one";
        if (below && MurkComposite.volumeOwnsFog()) {
            // The volumetric murk fogs the surface over the camera by the murk in front of it, as it
            // does everything else (murk_composite.fsh): a fog of its own here would be a second one.
            RenderSystem.setShaderFogStart(1.0e6F);
            RenderSystem.setShaderFogEnd(2.0e6F);
        } else if (below) {
            RenderSystem.setShaderFogStart(0.0F);
            RenderSystem.setShaderFogEnd(MurkFog.surfaceEnd());
            RenderSystem.setShaderFogColor(r, g, b, 1.0F); // plane colour, like the fog beneath it
        } else if (DistantHorizonsCompatibility.lodsThisFrame()) {
            // The far pass is unfogged where it meets the quad, DH's fog starting far beyond, so the
            // quad has to be too or the two end in different colours whenever vanilla fog is on.
            RenderSystem.setShaderFogStart(Float.MAX_VALUE / 2.0F);
            RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
        } else if (frameClearValid) {
            // The backdrop's colour, not the scene fog's -- see frameClearColor.
            RenderSystem.setShaderFogColor(frameClearColor[0], frameClearColor[1], frameClearColor[2], 1.0F);
        }
    }

    // What the surface shader needs whichever pass is drawing it: the quad here, or the far pass.
    static void setSurfaceUniforms(ShaderInstance shader, Minecraft mc, Vec3 cam, float fadeStart, float fadeEnd,
            float depthValid, float holesActive, float foamFog) {
        double ax = Math.rint(cam.x / NOISE_ANCHOR) * NOISE_ANCHOR;
        double az = Math.rint(cam.z / NOISE_ANCHOR) * NOISE_ANCHOR;
        // Float32 world coords far from spawn make the snapped noise boil, so coords are anchored to a tile
        // (NOISE_ANCHOR), rounded so its seams fall at +/-2048 rather than on spawn.
        shader.safeGetUniform("WorldOffset").set((float) (cam.x - ax), (float) cam.y, (float) (cam.z - az));
        shader.safeGetUniform("FoamWidth").set((float) (double) RenderConfig.FOAM_WIDTH.get());
        shader.safeGetUniform("DebugView").set(RenderConfig.DEBUG_VIEW.get().ordinal());
        // The baked noise fields, for the surface spots (see NoiseField).
        RenderSystem.setShaderTexture(1, NoiseField.textureId());
        setNoiseUniforms(shader, ax, az);
        float[] foam = Config.foamColor();
        shader.safeGetUniform("FoamColor").set(foam[0], foam[1], foam[2], foam[3]);
        // Where the waterline map sits in the world, and how its stored distance is scaled.
        shader.safeGetUniform("WaterlineOrigin").set((float) (WaterlineMap.originX() - ax), (float) (WaterlineMap.originZ() - az));
        shader.safeGetUniform("WaterlineSize").set((float) WaterlineMap.size());
        shader.safeGetUniform("WaterlineMaxDist").set(WaterlineMap.MAX_DIST);
        // Foam/spot pixel-snap grid must match the map's actual resolution (Config.waterlineCellsPerBlock).
        shader.safeGetUniform("FoamPixelsPerBlock").set((float) WaterlineMap.cellsPerBlock());
        shader.safeGetUniform("PlaneFadeStart").set(fadeStart);
        shader.safeGetUniform("PlaneFadeEnd").set(fadeEnd);
        // Framebuffer size so the shader maps gl_FragCoord into the scene-depth snapshot.
        shader.safeGetUniform("ScreenSize").set((float) mc.getMainRenderTarget().width, (float) mc.getMainRenderTarget().height);
        shader.safeGetUniform("DepthValid").set(depthValid);
        // Dissolve holes only on the fogged side: from the dry side they'd be a clear window down
        // through the murk. On the fogged side the revealed content is hidden by the murk fog.
        shader.safeGetUniform("HolesActive").set(holesActive);
        shader.safeGetUniform("FoamFog").set(foamFog);
        MurkFrame.bind(shader, ax, 0.0, az, true);
        DistantHorizonsCompatibility.applyUniforms(shader);
    }

    // Hand a core shader the baked noise fields (see NoiseField): where the texture sits, anchored as
    // the shader's worldXZ is, and the clock it was baked at for the shader's fallback to match.
    static void setNoiseUniforms(ShaderInstance shader, double ax, double az) {
        boolean valid = NoiseField.valid();
        shader.safeGetUniform("NoiseValid").set(valid ? 1.0F : 0.0F);
        shader.safeGetUniform("NoiseOrigin").set((float) (NoiseField.originX() - ax), (float) (NoiseField.originZ() - az));
        shader.safeGetUniform("NoiseCells").set((float) NoiseField.cells());
        shader.safeGetUniform("NoiseCellsPerBlock").set((float) NoiseField.cellsPerBlock());
        shader.safeGetUniform("NoiseTime").set(valid ? NoiseField.time() : FogShaders.animTimeSeconds());
        shader.safeGetUniform("WispScale").set(FogVapor.WISP_SCALE);
    }

    // The near-camera dither's shader parameters: start, end, min visibility, enabled. The end is kept
    // past the start so the smoothstep between them is well defined.
    static float[] nearDither() {
        float start = NEAR_DITHER_START;
        float end = Math.max(NEAR_DITHER_END, start + 0.01F);
        return new float[] { start, end, NEAR_DITHER_MIN_VISIBILITY,
                RenderConfig.PLANE_NEAR_DITHER.getAsBoolean() ? 1.0F : 0.0F };
    }

}
