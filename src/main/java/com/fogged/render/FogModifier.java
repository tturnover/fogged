package com.fogged.render;

import com.fogged.Config;
import com.fogged.Fogged;

import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ViewportEvent;

// Replaces the world fog with the murk's short dense fog while the camera is under the surface. It is also
// the backstop if LevelRendererMixin's sky and weather skips fail to apply; with the volumetric murk drawn,
// that pass fogs the inside instead.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public class FogModifier {

    /**
     * Sets the fog uniforms at fog setup, re-asserted at each terrain layer (LevelRendererMixin, or
     * SodiumChunkLayerMixin under Sodium, as Distant Horizons overwrites them); no depth. Under Iris the pack
     * ignores these, so MurkComposite is the murk fog; LOW and receiveCanceled to go over other mods' fog.
     */
    @SubscribeEvent(priority = EventPriority.LOW, receiveCanceled = true)
    static void onRenderFog(ViewportEvent.RenderFog event) {
        if (!cameraInMurk(event.getCamera())) {
            return;
        }
        // Under the surface the murk owns the fog, distance and colour; composing let a shorter biome fog
        // paint the murk in its colour. Above it every other mod's fog is untouched.
        float far = Config.synced(Config.FOG_DISTANCE);
        // The volumetric murk fogs the inside and leaves rooms and spheres clear, so the distances stay the
        // weather's or vanilla's (a storm's fog still shows through the plane's fade); only the colour goes
        // on.
        if (MurkComposite.volumeOwnsFog()) {
            return;
        }
        // Without it, a sealed room under the murk still looks it: its air is breathable, its fog stays.
        event.setNearPlaneDistance(far * 0.25F);
        event.setFarPlaneDistance(far);
        // SPHERE, as the screen-space pass measures plain length; vanilla's CYLINDER reaches 1.41x further
        // looking down, so the two would disagree on the murk's shape.
        event.setFogShape(FogShape.SPHERE);
        // Cancelling is what makes NeoForge apply these at all -- see ClientHooks.onFogRender, which
        // only writes the event's values back when the event was cancelled.
        event.setCanceled(true);
    }

    // LOW for the same reason as onRenderFog: another mod's fog colour (Advanced Weather tints it for
    // every weather) is set first, and in the murk this one goes over it.
    @SubscribeEvent(priority = EventPriority.LOW)
    static void onComputeFogColor(ViewportEvent.ComputeFogColor event) {
        if (!cameraInMurk(event.getCamera())) {
            return;
        }
        // Match the fog to the separation plane's colour so passing under it feels continuous.
        float[] c = Config.planeColor();
        event.setRed(c[0]);
        event.setGreen(c[1]);
        event.setBlue(c[2]);
    }

    /**
     * Forces the murk fog onto the shader uniforms while the camera is in the murk, at the head of the
     * terrain pass as well as by the fog event: a mod injecting at setupFog's RETURN (Distant Horizons)
     * overwrites the event's result, and no stage sits between that and the draw.
     */
    public static void enforceMurkFog() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !cameraInMurk(mc.gameRenderer.getMainCamera())) {
            return;
        }
        float murkEnd = Config.synced(Config.FOG_DISTANCE);
        float[] c = Config.planeColor();
        RenderSystem.setShaderFogColor(c[0], c[1], c[2], 1.0F);
        if (MurkComposite.volumeOwnsFog()) {
            return; // the distances are the weather's or vanilla's then; see onRenderFog
        }
        RenderSystem.setShaderFogStart(murkEnd * 0.25F);
        RenderSystem.setShaderFogEnd(murkEnd);
        RenderSystem.setShaderFogShape(FogShape.SPHERE); // as the event sets it; see there for why
    }

    // The fog as it stood at the last terrain draw, read back off RenderSystem for the debug HUD: it tells a
    // fog that was overwritten from a murk the screen-space pass carries too far.
    private static volatile float lastStart = -1.0F;
    private static volatile float lastEnd = -1.0F;
    private static volatile int lastShape = -1;
    /** Which terrain path sampled it: "vanilla", "sodium", or null when neither hook has run. */
    private static volatile String lastPath;

    /** Record what the terrain shaders are about to fog with. Called from the terrain-pass hooks. */
    public static void sampleTerrainFog(String path) {
        lastStart = RenderSystem.getShaderFogStart();
        lastEnd = RenderSystem.getShaderFogEnd();
        lastShape = RenderSystem.getShaderFogShape().getIndex();
        lastPath = path;
    }

    // True when the camera should get our thick fog: the fogged side of the surface. Normally that is
    // below it (also winning while submerged in real water).
    private static boolean cameraInMurk(Camera cam) {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return false;
        }
        return AirtightView.viewInMurk(level, cam.getPosition()); // clear air under the surface is not in it
    }

    /** Last frame's lastStart, for the debug HUD. */
    public static float lastStart() {
        return lastStart;
    }

    /** Last frame's lastEnd, for the debug HUD. */
    public static float lastEnd() {
        return lastEnd;
    }

    /** Last frame's lastShape, for the debug HUD. */
    public static int lastShape() {
        return lastShape;
    }

    /** Last frame's lastPath, for the debug HUD. */
    public static String lastPath() {
        return lastPath;
    }
}
