package com.fogged.compat;

import com.fogged.Config;
import com.fogged.Fogged;

import org.joml.Matrix4f;

import net.minecraft.client.renderer.ShaderInstance;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

// What the rest of the mod knows about Distant Horizons this frame, naming no DH type so it loads without
// DH. LODs never reach the main depth buffer, so the near quad, past where LODs can begin, takes DH's
// finished colour instead of testing LOD depth, which DH's anti-aliasing makes flicker.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class DistantHorizonsCompatibility {

    private static final boolean INSTALLED = ModList.get().isLoaded("distanthorizons");

    // How far past farInner the near mist runs, fading out as the far mist fades in, as a multiple of it.
    public static final float HANDOFF_BAND = 1.125F;

    /** Blocks before vanilla's edge over which the near surface and mist ease into DH's (fog_plane.fsh LOD_BLEND). */
    public static final float LOD_BLEND = 48.0F;

    // All render thread: set by DhFarPass during the solid layer, read later in the same frame.
    private static boolean lodsThisFrame;
    private static int depthTexture;
    private static int colorTexture;
    private static float clearDepth;
    private static float lodStart;
    private static float farInner;
    private static final Matrix4f invViewProj = new Matrix4f();
    // How far DH drew LODs out to: this frame's as DH reports it, and the last finished frame's for readers.
    private static float lodReachFrame;
    private static float lodReach;

    private DistantHorizonsCompatibility() {
    }

    /** Hook into DH, when it is here and new enough. Called once while the client is constructed. */
    public static void register() {
        if (INSTALLED) {
            DhFarPass.register();
        }
    }

    /** Whether LODs were drawn this frame and the plane reaches them, so the shaders may ask about them. */
    public static boolean lodsThisFrame() {
        return lodsThisFrame;
    }

    /** Blocks out to which DH drew LODs last frame; 0 when it drew none. */
    public static float lodReach() {
        return lodReach;
    }

    static void publishReach(float blocks) {
        assert blocks >= 0.0F : "LOD reach " + blocks;
        lodReachFrame = blocks;
    }

    /** Radius at which the quad stops. Past lodStart it only shows DH's colour, so nothing changes here. */
    public static float farInner() {
        return farInner;
    }

    /** Distance from the camera at which LODs can begin this frame, and the surface is DH's. */
    public static float lodStart() {
        return lodStart;
    }

    static void publish(int depthTexture, int colorTexture, float clearDepth, float lodStart, float farInner,
            Matrix4f invViewProj) {
        DistantHorizonsCompatibility.depthTexture = depthTexture;
        DistantHorizonsCompatibility.colorTexture = colorTexture;
        DistantHorizonsCompatibility.clearDepth = clearDepth;
        DistantHorizonsCompatibility.lodStart = lodStart;
        DistantHorizonsCompatibility.farInner = farInner;
        DistantHorizonsCompatibility.invViewProj.set(invViewProj);
        lodsThisFrame = true;
    }

    /** Point a shader's LOD uniforms at this frame's snapshot, or switch them off. */
    public static void applyUniforms(ShaderInstance shader) {
        shader.safeGetUniform("LodActive").set(lodsThisFrame ? 1.0F : 0.0F);
        if (!lodsThisFrame) {
            return;
        }
        com.mojang.blaze3d.systems.RenderSystem.setShaderTexture(4, depthTexture);
        com.mojang.blaze3d.systems.RenderSystem.setShaderTexture(5, colorTexture);
        shader.safeGetUniform("LodStart").set(lodStart);
        shader.safeGetUniform("LodClearDepth").set(clearDepth);
        shader.safeGetUniform("LodInvViewProj").set(invViewProj);
    }

    // Everything above is only good for the frame that made it: DH can stop drawing at any moment (its
    // renderer switched off, the world still loading), and the shaders must not go on reading the last
    // snapshot it left. Last of everything at AFTER_LEVEL, as the murk's composite reads it there too.
    @SubscribeEvent(priority = net.neoforged.bus.api.EventPriority.LOWEST)
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            lodsThisFrame = false;
            lodReach = lodReachFrame;
            lodReachFrame = 0.0F;
        }
    }
}
