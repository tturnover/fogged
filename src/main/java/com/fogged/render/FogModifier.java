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

// Replaces the world fog with a short, dense fog whenever the camera is below the murk's
// surface, so being "under" the plane looks like a low render distance (underwater-ish).
//
// This fog is also the deliberate visual backstop for LevelRendererMixin's sky/weather/cloud
// suppression: that mixin is require=0 and can silently fail to apply under a renderer that
// restructures LevelRenderer (see its comment). FOG_DISTANCE is kept short/dense enough that an
// un-suppressed sky or rain reads as a faint smudge through dense murk rather than a jarring reveal --
// don't decouple this fog from "below the surface" without preserving that margin. With the
// volumetric murk (MurkComposite) that backstop is the murk pass itself, which fogs the sky's pixels
// too, so these uniforms then keep the weather's or vanilla's distances (in the murk's colour) --
// only once the pass has drawn, and back to the murk fog the frame after it stops.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public class FogModifier {

    // LOW priority: run after any other mod's own RenderFog listener, so what we override is whatever
    // that mod already computed rather than a stale vanilla default. receiveCanceled: a mod applies its
    // own fog by cancelling this event (Advanced Weather does, in any foggy weather), and a cancelled
    // event skips every later listener that has not asked for it -- the murk's fog would go missing
    // under the surface whenever the weather was foggy.
    @SubscribeEvent(priority = EventPriority.LOW, receiveCanceled = true)
    static void onRenderFog(ViewportEvent.RenderFog event) {
        if (!cameraInMurk(event.getCamera())) {
            return;
        }
        // On the fogged side the murk OWNS the fog -- distance and colour both. This used to compose,
        // taking whichever was tighter and leaving another mod's fog alone otherwise, which reads as
        // politeness but is wrong here: the murk is the whole point of being under the surface, and a
        // biome fog that happens to be shorter (IMB11's Fog does this) left the world under the plane
        // fogged in that biome's colour with the murk nowhere in it. Above the surface every other
        // mod's fog is untouched.
        float far = Config.synced(Config.FOG_DISTANCE);
        // The volumetric murk fogs the inside itself, and leaves sealed rooms and breathing spheres
        // clear, which no fog uniform can: the distances are then not the murk's to set. They stay
        // whatever the weather or vanilla made them, so the world over the surface, seen up through
        // the plane's dither fade, keeps a storm's fog (Advanced Weather) and its fade at the render
        // distance. Pushing them out past anything drawn, as this once did, showed that world sharp
        // and clear under any weather. The colour still goes on (onComputeFogColor): with the sky
        // skipped the backdrop is the murk's colour, and that fog fades into it.
        if (MurkComposite.volumeOwnsFog()) {
            return;
        }
        // Without it, a sealed room under the murk still looks it: its air is breathable, its fog stays.
        event.setNearPlaneDistance(far * 0.25F);
        event.setFarPlaneDistance(far);
        // The shape too, and SPHERE on purpose. Vanilla hands the terrain fog CYLINDER
        // (FogRenderer.setupFog), whose distance is max(length(xz), abs(y)) -- so a line of sight
        // running down at 45 degrees only reaches fogDistance after 1.41 * fogDistance of actual
        // travel, and the murk ends up further away looking down than looking level. The screen-space
        // pass measures plain length() (murk_composite.fsh), so with a cylinder here the two halves of
        // the murk disagree on its shape: a sphere under a shader pack, a cylinder without one.
        // A sphere is also what "fogDistance blocks of murk in every direction" means.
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
     * Force the murk fog onto the shader uniforms while the camera is in the murk. Called at the head
     * of the terrain pass (see LevelRendererMixin) as well as through the ordinary fog event.
     *
     * <p>The event alone is not enough. NeoForge fires it from inside {@code FogRenderer.setupFog}, and
     * a mod injecting at that method's RETURN runs afterwards and simply writes over the result --
     * Distant Horizons does exactly this to suppress vanilla fog, and it is a common enough shape that
     * it is not worth chasing one mod at a time. There is no render stage between the terrain fog setup
     * and the terrain draw, so the last word has to be taken at the draw itself.
     *
     * <p>Overrides rather than composes, matching the event listener: in the murk this fog is the
     * effect, not a suggestion.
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

    // The fog state as it stood at the last terrain draw, for the debug HUD -- read back off
    // RenderSystem rather than recomputed, so what shows is what the terrain shaders were actually
    // handed. A murk that reaches further than fogDistance has to be one of two things: this saying
    // something other than fogDistance (someone overwrote the fog, or the hook that re-asserts it
    // never ran), or this saying fogDistance and the murk still reaching further, which puts it in the
    // screen-space pass instead. Sampled at the draw because there is no later point where the value
    // is still the terrain's.
    public static volatile float lastStart = -1.0F;
    public static volatile float lastEnd = -1.0F;
    public static volatile int lastShape = -1;
    /** Which terrain path sampled it: "vanilla", "sodium", or null when neither hook has run. */
    public static volatile String lastPath;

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
}
