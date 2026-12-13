package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.RenderConfig;
import com.fogged.Fogged;
import com.fogged.compat.DhFarPass;
import com.fogged.compat.DistantHorizonsCompatibility;
import com.fogged.compat.IrisCompatibility;
import com.fogged.debug.AutoPilot;
import com.fogged.debug.GpuTimer;

import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import static com.fogged.render.PlanePackPass.*;
import static com.fogged.render.PlaneUniforms.*;

// The murk's surface: a camera-centred quad at the open surface, then rooms', wells' and ships' surfaces.
// It writes depth before the water pass, and every soft edge is a Bayer discard, so it never hides what
// can be seen through it.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public class FogPlaneRenderer {
    // Render thread scratch for drawing ship rooms.
    static final org.joml.Matrix4d SHIP_TO_WORLD = new org.joml.Matrix4d();
    static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_FACES = new it.unimi.dsi.fastutil.ints.IntArrayList();
    static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_SIDES = new it.unimi.dsi.fastutil.ints.IntArrayList();
    static final org.joml.Vector3d SHIP_W = new org.joml.Vector3d();

    /** Distance from the camera inside which the plane is thinned all the way. */
    public static final float NEAR_DITHER_START = 0.5F;
    /** Distance beyond which the plane is solid again. */
    public static final float NEAR_DITHER_END = 4.0F;
    /** How much of the plane is left right at the camera, 0 to 1. */
    public static final float NEAR_DITHER_MIN_VISIBILITY = 0.25F;
    /** Screen pixels per dither cell. */
    public static final int DITHER_PIXEL_SIZE = 2;


    // World-space anchor tile (blocks) that keeps shader coordinates small far from spawn; must match FogVapor's.
    static final double NOISE_ANCHOR = 4096.0;

    // Last frame's render state, for the debug HUD (FogDebugOverlay) to read back. Written only here.
    static boolean lastBelow;
    static float lastFadeEnd;
    // Fog state seen at the plane draw, for the debug HUD.
    static float lastFogStart, lastFogEnd;
    static int lastFogShape;
    static final float[] lastFogColor = new float[4];
    // The colour this frame was cleared to, read at renderSky: the dry-side plane fogs into it, not the
    // scene fog colour, since fog mods can set the two apart and the plane's edge then shows as a cut.
    static final float[] frameClearColor = new float[4];
    static boolean frameClearValid;

    /** Reads the colour this frame was just cleared to; called at renderSky, before anything else clears. */
    public static void captureClearColor() {
        org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_COLOR_CLEAR_VALUE, frameClearColor);
        frameClearValid = true;
    }

    /** Channel {@code i} (0..3, RGBA) of the colour this frame was cleared to, for the debug HUD. */
    public static float clearColor(int i) {
        assert i >= 0 && i < 4;
        return i >= 0 && i < 4 ? frameClearColor[i] : 0.0F;
    }

    /** Channel {@code i} (0..3, RGBA) of the scene fog colour at the last plane draw, for the debug HUD. */
    public static float lastFogColor(int i) {
        assert i >= 0 && i < 4;
        return i >= 0 && i < 4 ? lastFogColor[i] : 0.0F;
    }
    static int lastHoles;
    static boolean lastDepthValid;
    static boolean lastDrawn;
    static boolean lastThroughPack;
    // Wall times of this stage's handler last frame, for the debug HUD: whole, and its parts.
    static double lastStageMs;
    static double lastMapMs;
    static double lastCaptureMs;
    static double lastProxyMs;
    public static final GpuTimer gpu = new GpuTimer();

    // This frame's rim (rim()): the quad's half-size, and where its fade starts and ends. Reused each
    // frame, written and read only on the render thread inside onRenderLevelStage.
    static final float[] RIM = new float[3];
    static final int RIM_SIZE = 0;
    static final int RIM_FADE_START = 1;
    static final int RIM_FADE_END = 2;

    /**
     * Draws at AFTER_BLOCK_ENTITIES, reading live depth and a soft-edge snapshot and writing depth, so water
     * drawn after is culled by it. Under Iris it goes through the pack (never its shadow pass), Sodium
     * changes nothing, and Distant Horizons gets a fade mask (DhFarPass).
     */
    @SubscribeEvent
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        assert event != null : "no event";
        Minecraft mc = Minecraft.getInstance();
        if (!drawsThisStage(mc, event)) {
            return;
        }
        boolean hud = RenderConfig.DEBUG_HUD.getAsBoolean();
        long stageStart = System.nanoTime();
        if (hud) {
            gpu.begin();
        }
        boolean pack = IrisCompatibility.shaderPackActive();
        lastThroughPack = pack;

        // NeoForge fires this stage before cutout batches (Create's moving parts) are drawn; flushing them
        // puts them in depth before the plane, or they paint over it. (Iris flushes these itself.)
        net.minecraft.client.renderer.RenderBuffers renderBuffers = mc.renderBuffers();
        renderBuffers.bufferSource().endBatch();

        Vec3 cam = event.getCamera().getPosition();
        double surfaceY = MurkField.openSurface(mc.level);
        // On the fogged side of the surface the camera is in the thick murk fog; the plane (and its
        // foam) must be obscured once it is out of that fog's reach.
        boolean below = cam.y < surfaceY;
        lastBelow = below;
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        // Everything the murk's shaders share this frame: zones, rooms, ships, the foam map (MurkFrame).
        // The foam map's radius follows the render distance, to cover the part of the plane in view.
        MurkFrame.update(mc.level, cam, event.getFrustum(), partial, event.getModelViewMatrix(),
                event.getProjectionMatrix(), surfaceY, mc.options.getEffectiveRenderDistance() * 16, pack);
        lastMapMs = MurkFrame.mapMs();

        boolean softEdges = RenderConfig.PLANE_SOFT_OCCLUSION.getAsBoolean();
        float depthValid = captureScene(mc, event.getModelViewMatrix(), cam, surfaceY, softEdges, pack);
        // Per-entity dissolve discs so crossing mobs and machines poke through instead of being
        // hard-cut. They ride the same switch as the depth-buffer fade (planeSoftOcclusion): both are
        // the same idea -- soften what the surface cuts -- and off means a hard cut for everything,
        // with the per-frame entity scan here skipped as well.
        int holes = softEdges ? EntityHoles.gather(mc.level, cam, surfaceY) : 0;
        lastHoles = holes;
        rim(mc, event.getCamera(), below);

        // Camera-relative so the pose matrix maps straight to clip space.
        float relY = (float) (surfaceY - cam.y);
        if (pack) {
            float[] plane = Config.planeColor();
            drawThroughPack(mc, event.getModelViewMatrix(), cam, relY, below, RIM[RIM_SIZE], RIM[RIM_FADE_START],
                    RIM[RIM_FADE_END], holes, depthValid, plane[0], plane[1], plane[2], partial);
        } else {
            drawCore(mc, event.getModelViewMatrix(), cam, relY, below, holes, depthValid, partial);
        }
        lastStageMs = (System.nanoTime() - stageStart) / 1.0e6;
        if (hud) {
            gpu.end();
        }
    }

    // Whether the surface is drawn at this stage of this frame; lastDrawn says so for the debug HUD.
    static boolean drawsThisStage(Minecraft mc, RenderLevelStageEvent event) {
        if (mc.level == null) {
            return false;
        }
        // Iris drives its shadow pass through the level renderer's own methods, not renderLevel, so
        // these stages should never fire inside it -- but a render-distance-wide opaque sheet in a
        // pack's shadow map blacks out the whole world under it, so make sure.
        if (IrisCompatibility.renderingShadowPass()) {
            return false;
        }
        // The plane sat at AFTER_CUTOUT_BLOCKS once, so a Sable sub-level above the surface renders over
        // the fog rather than being painted over by it. Sable draws it well before this stage, so its
        // depth wins the test here; if a future Sable moves its pass past the block entities, revisit.
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            return false;
        }
        if (!RenderConfig.RENDER_PLANE.getAsBoolean() || !Config.dimensionEnabled(mc.level)) {
            lastDrawn = false;
            return false;
        }
        lastDrawn = true;
        return true;
    }

    /**
     * Snapshots scene depth before the plane writes its own, plus water boxes, for the soft edges.
     * Returns 1 when the snapshot can be read, else 0, so the shader never samples stale depth.
     */
    static float captureScene(Minecraft mc, Matrix4f view, Vec3 cam, double surfaceY, boolean softEdges,
            boolean pack) {
        assert mc != null && view != null && cam != null : "a frame to capture";
        lastCaptureMs = 0.0;
        lastProxyMs = 0.0;
        if (pack) {
            SceneDepth.OPAQUE.capture(); // for MurkComposite (see SceneDepth.OPAQUE)
        }
        if (softEdges) {
            long t0 = System.nanoTime();
            SceneDepth.SCENE.capture();
            long t1 = System.nanoTime();
            WaterProxies.draw(mc, view, cam, Mth.floor(surfaceY));
            lastCaptureMs = (t1 - t0) / 1.0e6;
            lastProxyMs = (System.nanoTime() - t1) / 1.0e6;
        }
        float depthValid = softEdges && SceneDepth.SCENE.depthAvailable() ? 1.0F : 0.0F;
        lastDepthValid = depthValid > 0.0F;
        return depthValid;
    }

    /**
     * Into RIM: the quad's half-size and its fade. Below the surface it does not fade;
     * on the dry side only past the last terrain and the fog's end, and inside the far plane, which would cut it.
     */
    static void rim(Minecraft mc, Camera camera, boolean below) {
        assert Config.planeColor().length >= 3 : "plane colour has no rgb";
        assert mc != null && camera != null : "a frame to measure";
        float reach = MurkFog.visibleReach(mc, camera, below);
        lastFogStart = RenderSystem.getShaderFogStart();
        lastFogEnd = RenderSystem.getShaderFogEnd();
        lastFogShape = RenderSystem.getShaderFogShape().getIndex();
        System.arraycopy(RenderSystem.getShaderFogColor(), 0, lastFogColor, 0, 4);
        if (below) {
            // Solid to its edge: it is murk-coloured long before any rim, and a fade only dithered holes in it.
            RIM[RIM_SIZE] = mc.options.getEffectiveRenderDistance() * 16.0F + 32.0F;
            RIM[RIM_FADE_START] = RIM[RIM_SIZE];
            RIM[RIM_FADE_END] = RIM[RIM_SIZE] + 1.0F;
        } else if (DistantHorizonsCompatibility.lodsThisFrame()) {
            // Vanilla's world ends about here, so the quad's only job past it is done, and it stops. Its
            // colour has been DH's own since lodStart (see the shader), so there is no edge to soften.
            RIM[RIM_FADE_START] = DistantHorizonsCompatibility.farInner();
            RIM[RIM_FADE_END] = RIM[RIM_FADE_START] + 0.05F;
            RIM[RIM_SIZE] = RIM[RIM_FADE_END];
        } else {
            float depthFar = mc.gameRenderer.getDepthFar();
            RIM[RIM_FADE_START] = Math.min(Math.max(reach, lastFogEnd), depthFar * 0.7F);
            RIM[RIM_FADE_END] = Math.min(RIM[RIM_FADE_START] * 1.125F, depthFar);
            RIM[RIM_SIZE] = RIM[RIM_FADE_END];
        }
        lastFadeEnd = RIM[RIM_FADE_END];
    }

    /**
     * The surface without a shader pack: the quad, the DH mask, then the local surfaces, under planeFog.
     * Vertices stay camera-relative with the view in ModelViewMat, so the shader can anchor foam in world space.
     */
    static void drawCore(Minecraft mc, Matrix4f view, Vec3 cam, float relY, boolean below, int holes,
            float depthValid, float partial) {
        assert mc != null && view != null && cam != null : "a frame to draw";
        float s = RIM[RIM_SIZE];
        float fadeStart = RIM[RIM_FADE_START];
        float fadeEnd = RIM[RIM_FADE_END];
        // Config alpha (plane[3]) is ignored: the plane is drawn opaque both sides so it always reads as
        // murk (a low config alpha made it look like clear glass up close).
        float[] plane = Config.planeColor();
        float r = plane[0];
        float g = plane[1];
        float b = plane[2];

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest(); // terrain occludes the plane
        RenderSystem.depthMask(true);   // opaque murk: write depth so far-side water is culled by it
        RenderSystem.disableCull();     // visible from both sides
        ShaderInstance shader = bindPlaneShader(mc, cam, below, holes, depthValid, fadeStart, fadeEnd);

        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        float[] savedFogColor = RenderSystem.getShaderFogColor();
        planeFog(below, r, g, b);

        // Put the camera view into RenderSystem's modelview for the draw (its leftover state varies by
        // stage), then emit raw camera-relative vertices so the shader keeps Position world-anchored.
        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.set(view);
        RenderSystem.applyModelViewMatrix();
        if (!AutoPilot.skip("main")) {
            drawQuad(s, relY, r, g, b);
        }
        if (shader != null && DistantHorizonsCompatibility.lodsThisFrame()) {
            drawFadeMask(mc, shader, s, relY, r, g, b);
        }
        if (shader != null) {
            LocalSurfaces.draw(shader, mc, cam, fadeStart, fadeEnd, depthValid, savedFogStart, savedFogEnd, savedFogColor, partial);
        }
        // The volumetric murk's copy is taken only now, with the surface in it: it is there to tell
        // where water stands in front of something (murk_composite.fsh), and taken before the surface
        // it took every pixel of the surface for water too -- flashing it bright as the depth of the
        // far surface wavered.
        if (MurkComposite.volume(false)) {
            SceneDepth.OPAQUE.capture();
        }
        mvStack.popMatrix();
        RenderSystem.applyModelViewMatrix();

        RenderSystem.setShaderFogStart(savedFogStart);
        RenderSystem.setShaderFogEnd(savedFogEnd);
        RenderSystem.setShaderFogColor(savedFogColor[0], savedFogColor[1], savedFogColor[2], savedFogColor[3]);
        // Cold-vapour mist sheets are drawn separately in FogVapor, AFTER the translucent water pass,
        // so the mist veils over water instead of water tracing dark outlines over it.
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    // Distant Horizons' fade mask: the same quad again through the same vertex maths, so it lands on its
    // own depth exactly (DhFarPass).
    static void drawFadeMask(Minecraft mc, ShaderInstance shader, float s, float relY, float r, float g, float b) {
        if (!DhFarPass.beginFadeMask(mc.getMainRenderTarget().getDepthTextureId())) {
            return;
        }
        shader.safeGetUniform("MaskPass").set(1.0F);
        drawQuad(s, relY, r, g, b);
        shader.safeGetUniform("MaskPass").set(0.0F);
        DhFarPass.endFadeMask();
        RenderSystem.enableBlend();
    }

    /**
     * The surface's shader with this frame's uniforms, and its textures: Sampler0 the waterline map
     * (foam rings), Sampler3 the scene depth snapshot for soft edges. The plain position-colour shader
     * if ours failed to load, and then null.
     */
    static ShaderInstance bindPlaneShader(Minecraft mc, Vec3 cam, boolean below, int holes,
            float depthValid, float fadeStart, float fadeEnd) {
        RenderSystem.setShaderTexture(0, WaterlineMap.textureId());
        RenderSystem.setShaderTexture(3, SceneDepth.SCENE.depthTextureId());
        ShaderInstance shader = FogShaders.fogPlane();
        if (shader == null) {
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            return null;
        }
        RenderSystem.setShader(FogShaders::fogPlane);
        setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, below ? 1.0F : 0.0F, below ? 0.0F : 1.0F);
        shader.safeGetUniform("EntityHoleCount").set(holes);
        shader.safeGetUniform("EntityHoles").set(EntityHoles.BUF);
        shader.safeGetUniform("FarInner").set(0.0F);
        // Near-camera dither (see the shader), as the pack path gets it too.
        float[] nd = nearDither();
        shader.safeGetUniform("NearDither").set(nd[0], nd[1], nd[2], nd[3]);
        shader.safeGetUniform("DitherPixelSize").set((float) DITHER_PIXEL_SIZE);
        return shader;
    }

    // The surface past where LODs begin, opaque and depth-written into DH's buffers so DH fogs it as terrain.
    public static void drawFar(Minecraft mc, Vec3 cam, float inner, float outer) {
        assert mc != null && cam != null : "far draw without a frame";
        if (beginFar(mc, cam, inner, outer) == null) {
            return;
        }
        float[] plane = Config.planeColor();
        drawQuad(outer, (float) (MurkField.openSurface(mc.level) - cam.y), plane[0], plane[1], plane[2]);
        endFar();
    }

    private static float savedFarFogStart;
    private static float savedFarFogEnd;

    /** The plane shader set up for DH's pass, or null without it; {@link #endFar} after drawing. */
    static ShaderInstance beginFar(Minecraft mc, Vec3 cam, float inner, float outer) {
        assert mc.level != null : "far draw without a level";
        ShaderInstance shader = FogShaders.fogPlane();
        if (shader == null) {
            return null;
        }
        RenderSystem.disableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableCull();
        RenderSystem.setShaderTexture(0, WaterlineMap.textureId());
        RenderSystem.setShaderTexture(3, SceneDepth.SCENE.depthTextureId());
        RenderSystem.setShader(FogShaders::fogPlane);

        // Its rim only matters with DH's own fade off, where it keeps the sheet from ending in a line.
        setSurfaceUniforms(shader, mc, cam, outer * 0.9F, outer, 0.0F, 0.0F, 0.0F);
        // DH's depth is not the world's: the ship rooms' depths say nothing here, so the cells stand in
        // (setSurfaceUniforms has bound the rest, MurkFrame).
        shader.safeGetUniform("ShipPeel").set(0.0F);
        shader.safeGetUniform("EntityHoleCount").set(0);
        shader.safeGetUniform("NearDither").set(0.0F, 1.0F, 0.0F, 0.0F);
        shader.safeGetUniform("DitherPixelSize").set((float) DITHER_PIXEL_SIZE);
        shader.safeGetUniform("FarInner").set(inner);

        savedFarFogStart = RenderSystem.getShaderFogStart();
        savedFarFogEnd = RenderSystem.getShaderFogEnd();
        RenderSystem.setShaderFogStart(Float.MAX_VALUE / 2.0F); // DH's fog, not ours, and later
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
        return shader;
    }

    static void endFar() {
        RenderSystem.setShaderFogStart(savedFarFogStart);
        RenderSystem.setShaderFogEnd(savedFarFogEnd);
    }

    // One camera-centred quad at the surface height, opaque (see the note on config alpha above).
    static void drawQuad(float s, float relY, float r, float g, float b) {
        float va = 1.0F;
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        bb.addVertex(-s, relY, -s).setColor(r, g, b, va);
        bb.addVertex(-s, relY, s).setColor(r, g, b, va);
        bb.addVertex(s, relY, s).setColor(r, g, b, va);
        bb.addVertex(s, relY, -s).setColor(r, g, b, va);
        BufferUploader.drawWithShader(bb.buildOrThrow());
    }

    static final PackPass PACK_PASS = new PackPass();

    /** Last frame's lastBelow, for the debug HUD. */
    public static boolean lastBelow() {
        return lastBelow;
    }

    /** Last frame's lastFadeEnd, for the debug HUD. */
    public static float lastFadeEnd() {
        return lastFadeEnd;
    }

    /** Last frame's lastFogStart, for the debug HUD. */
    public static float lastFogStart() {
        return lastFogStart;
    }

    /** Last frame's lastFogEnd, for the debug HUD. */
    public static float lastFogEnd() {
        return lastFogEnd;
    }

    /** Last frame's lastFogShape, for the debug HUD. */
    public static int lastFogShape() {
        return lastFogShape;
    }

    /** Last frame's lastHoles, for the debug HUD. */
    public static int lastHoles() {
        return lastHoles;
    }

    /** Last frame's lastDepthValid, for the debug HUD. */
    public static boolean lastDepthValid() {
        return lastDepthValid;
    }

    /** Last frame's lastDrawn, for the debug HUD. */
    public static boolean lastDrawn() {
        return lastDrawn;
    }

    /** Last frame's lastThroughPack, for the debug HUD. */
    public static boolean lastThroughPack() {
        return lastThroughPack;
    }

    /** Last frame's lastStageMs, for the debug HUD. */
    public static double lastStageMs() {
        return lastStageMs;
    }

    /** Last frame's lastMapMs, for the debug HUD. */
    public static double lastMapMs() {
        return lastMapMs;
    }

    /** Last frame's lastCaptureMs, for the debug HUD. */
    public static double lastCaptureMs() {
        return lastCaptureMs;
    }

    /** Last frame's lastProxyMs, for the debug HUD. */
    public static double lastProxyMs() {
        return lastProxyMs;
    }
}
