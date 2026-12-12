package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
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
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

// The murk's surface: a camera-centred quad at the open surface, then rooms', wells' and ships' surfaces.
// It writes depth before the water pass, and every soft edge is a Bayer discard, so it never hides what
// can be seen through it.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public class FogPlaneRenderer {
    // Render thread scratch for drawing ship rooms.
    private static final org.joml.Matrix4d SHIP_TO_WORLD = new org.joml.Matrix4d();
    private static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_FACES = new it.unimi.dsi.fastutil.ints.IntArrayList();
    private static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_SIDES = new it.unimi.dsi.fastutil.ints.IntArrayList();
    private static final org.joml.Vector3d SHIP_W = new org.joml.Vector3d();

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
    private static boolean lastBelow;
    private static float lastFadeEnd;
    // Fog state seen at the plane draw, for the debug HUD.
    private static float lastFogStart, lastFogEnd;
    private static int lastFogShape;
    private static final float[] lastFogColor = new float[4];
    // The colour this frame was cleared to, read at renderSky: the dry-side plane fogs into it, not the
    // scene fog colour, since fog mods can set the two apart and the plane's edge then shows as a cut.
    private static final float[] frameClearColor = new float[4];
    private static boolean frameClearValid;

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
    private static int lastHoles;
    private static boolean lastDepthValid;
    private static boolean lastDrawn;
    private static boolean lastThroughPack;
    // Wall times of this stage's handler last frame, for the debug HUD: whole, and its parts.
    private static double lastStageMs;
    private static double lastMapMs;
    private static double lastCaptureMs;
    private static double lastProxyMs;
    public static final GpuTimer gpu = new GpuTimer();

    // This frame's rim (rim()): the quad's half-size, and where its fade starts and ends. Reused each
    // frame, written and read only on the render thread inside onRenderLevelStage.
    private static final float[] RIM = new float[3];
    private static final int RIM_SIZE = 0;
    private static final int RIM_FADE_START = 1;
    private static final int RIM_FADE_END = 2;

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
        boolean hud = Config.DEBUG_HUD.getAsBoolean();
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

        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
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
    private static boolean drawsThisStage(Minecraft mc, RenderLevelStageEvent event) {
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
        if (!Config.RENDER_PLANE.getAsBoolean() || !Config.dimensionEnabled(mc.level)) {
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
    private static float captureScene(Minecraft mc, Matrix4f view, Vec3 cam, double surfaceY, boolean softEdges,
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
     * Into RIM: the quad's half-size and its fade. In the murk it fades over the last fifth of what can be seen;
     * on the dry side only past the last terrain and the fog's end, and inside the far plane, which would cut it.
     */
    private static void rim(Minecraft mc, Camera camera, boolean below) {
        assert Config.planeColor().length >= 3 : "plane colour has no rgb";
        assert mc != null && camera != null : "a frame to measure";
        float reach = visibleReach(mc, camera, below);
        lastFogStart = RenderSystem.getShaderFogStart();
        lastFogEnd = RenderSystem.getShaderFogEnd();
        lastFogShape = RenderSystem.getShaderFogShape().getIndex();
        System.arraycopy(RenderSystem.getShaderFogColor(), 0, lastFogColor, 0, 4);
        if (below) {
            RIM[RIM_SIZE] = mc.options.getEffectiveRenderDistance() * 16.0F + 32.0F;
            RIM[RIM_FADE_START] = reach * 0.8F;
            RIM[RIM_FADE_END] = reach;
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
    private static void drawCore(Minecraft mc, Matrix4f view, Vec3 cam, float relY, boolean below, int holes,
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
    private static void drawFadeMask(Minecraft mc, ShaderInstance shader, float s, float relY, float r, float g, float b) {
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
    private static ShaderInstance bindPlaneShader(Minecraft mc, Vec3 cam, boolean below, int holes,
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

    /**
     * Only in the murk does the surface get the murk fog; above it, the scene fog stays, so the plane
     * dissolves into whatever the world fades to instead of cutting a hard edge at the chunk border.
     */
    private static void planeFog(boolean below, float r, float g, float b) {
        assert r >= 0.0F && g >= 0.0F && b >= 0.0F : "negative fog colour";
        assert r <= 1.0F && g <= 1.0F && b <= 1.0F : "fog colour over one";
        if (below && MurkComposite.volumeOwnsFog()) {
            // The volumetric murk fogs the surface over the camera by the murk in front of it, as it
            // does everything else (murk_composite.fsh): a fog of its own here would be a second one.
            RenderSystem.setShaderFogStart(1.0e6F);
            RenderSystem.setShaderFogEnd(2.0e6F);
        } else if (below) {
            RenderSystem.setShaderFogStart(0.0F);
            RenderSystem.setShaderFogEnd(Config.synced(Config.FOG_DISTANCE) * 0.15F);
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
        shader.safeGetUniform("FoamWidth").set((float) (double) Config.FOAM_WIDTH.get());
        shader.safeGetUniform("DebugView").set(Config.DEBUG_VIEW.get().ordinal());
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

    // The surface past where LODs begin, opaque and depth-written into DH's buffers so DH fogs it as terrain.
    public static void drawFar(Minecraft mc, Vec3 cam, float inner, float outer) {
        assert mc != null && cam != null : "far draw without a frame";
        ShaderInstance shader = FogShaders.fogPlane();
        if (shader == null) {
            return;
        }
        double surfaceY = MurkField.openSurface(mc.level);
        float[] plane = Config.planeColor();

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

        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        RenderSystem.setShaderFogStart(Float.MAX_VALUE / 2.0F); // DH's fog, not ours, and later
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
        drawQuad(outer, (float) (surfaceY - cam.y), plane[0], plane[1], plane[2]);
        RenderSystem.setShaderFogStart(savedFogStart);
        RenderSystem.setShaderFogEnd(savedFogEnd);
    }

    // One camera-centred quad at the surface height, opaque (see the note on config alpha above).
    private static void drawQuad(float s, float relY, float r, float g, float b) {
        float va = 1.0F;
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        bb.addVertex(-s, relY, -s).setColor(r, g, b, va);
        bb.addVertex(-s, relY, s).setColor(r, g, b, va);
        bb.addVertex(s, relY, s).setColor(r, g, b, va);
        bb.addVertex(s, relY, -s).setColor(r, g, b, va);
        BufferUploader.drawWithShader(bb.buildOrThrow());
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
                Config.PLANE_NEAR_DITHER.getAsBoolean() ? 1.0F : 0.0F };
    }

    // The plane under a shader pack: drawn through the pack's own program with our code spliced in, the
    // foam baked into its texture and every soft edge one Bayer discard, so it is lit and fogged like a block.
    private static void drawThroughPack(Minecraft mc, Matrix4f view, Vec3 cam, float relY, boolean below,
            float s, float fadeStart, float fadeEnd, int holes, float depthValid, float r, float g, float b, float partial) {
        // Bail before any render state is touched: the plane IS its colour map, and painting a
        // render-distance-wide quad with texture 0 would black out the world.
        int foamColorTex = WaterlineMap.foamColorTextureId();
        if (foamColorTex == 0) {
            return;
        }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableCull();
        RenderSystem.setShaderTexture(0, foamColorTex);
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);

        // The murk fog on the fogged side, as the core path sets it; whether the pack's fog uniforms
        // follow is the pack's business, but a pack that reads vanilla's fog gets the same answer.
        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        float[] savedFogColor = RenderSystem.getShaderFogColor();
        if (below) {
            RenderSystem.setShaderFogStart(0.0F);
            RenderSystem.setShaderFogEnd(Config.synced(Config.FOG_DISTANCE) * 0.15F);
            RenderSystem.setShaderFogColor(r, g, b, 1.0F);
        }
        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.set(view);
        RenderSystem.applyModelViewMatrix();

        PackPass pass = PACK_PASS;
        pass.cam = cam;
        // World anchoring as the core path does it (see NOISE_ANCHOR there), for the waterline lookup.
        pass.ax = Math.rint(cam.x / NOISE_ANCHOR) * NOISE_ANCHOR;
        pass.az = Math.rint(cam.z / NOISE_ANCHOR) * NOISE_ANCHOR;
        pass.fadeStart = fadeStart;
        pass.fadeEnd = fadeEnd;
        pass.nearDither = nearDither();
        pass.depthValid = depthValid;
        IrisCompatibility.draw(packPlane(cam, relY, s), RenderSystem.getShader(), true,
                pass.surface(below, holes, true));
        drawPackRooms(mc, pass);
        drawPackShips(mc, pass, partial);

        mvStack.popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setShaderFogStart(savedFogStart);
        RenderSystem.setShaderFogEnd(savedFogEnd);
        RenderSystem.setShaderFogColor(savedFogColor[0], savedFogColor[1], savedFogColor[2], savedFogColor[3]);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    // What every surface drawn through the pack this frame shares (packUniforms). One instance, refilled
    // each frame on the render thread.
    private static final class PackPass implements IrisCompatibility.Uniforms {
        Vec3 cam;
        double ax;
        double az;
        float fadeStart;
        float fadeEnd;
        float[] nearDither;
        float depthValid;
        // The one surface about to be drawn, set before each draw.
        private boolean below;
        private int holes;
        private boolean columns;

        PackPass surface(boolean below, int holes, boolean columns) {
            this.below = below;
            this.holes = holes;
            this.columns = columns;
            return this;
        }

        @Override
        public void set(int program) {
            packUniforms(program, this, below, holes, columns);
        }
    }

    private static final PackPass PACK_PASS = new PackPass();

    /**
     * One quad with UVs running past the foam map's footprint, its clamped edge being bare plane colour.
     * One quad, not a 3x3 patch: packs that derive normals from UV derivatives drew the patch's seams.
     */
    private static com.mojang.blaze3d.vertex.MeshData packPlane(Vec3 cam, float relY, float s) {
        assert cam != null : "plane without a camera";
        assert s > 0.0F : "plane half-size " + s;
        float mapSize = Math.max(1.0F, (float) WaterlineMap.size());
        float mx0 = (float) (WaterlineMap.originX() - cam.x);
        float mz0 = (float) (WaterlineMap.originZ() - cam.z);
        float u0 = (-s - mx0) / mapSize;
        float u1 = (s - mx0) / mapSize;
        float v0 = (-s - mz0) / mapSize;
        float v1 = (s - mz0) / mapSize;
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        bb.addVertex(-s, relY, -s).setUv(u0, v0).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(-s, relY, s).setUv(u0, v1).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(s, relY, s).setUv(u1, v1).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(s, relY, -s).setUv(u1, v0).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        return bb.buildOrThrow();
    }

    // The murk's surface at sealed rooms' air lines (see RoomSurfaces): bare plane colour here, without
    // the foam the core path rings them with.
    private static void drawPackRooms(Minecraft mc, PackPass pass) {
        assert mc != null && pass != null : "rooms without a pass";
        assert pass.cam != null : "pass without a camera";
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
        Vec3 cam = pass.cam;
        for (RoomSurfaces.Surface surface : RoomSurfaces.surfaces(mc.level)) {
            double y = surface.y();
            boolean under = cam.y < y;
            int roomHoles = softEdges ? EntityHoles.gather(mc.level, cam, y) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            LocalSurfaces.roomFaces(rb, surface.faces(), cam, y, 1.0F, 1.0F, 1.0F, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    pass.surface(under, roomHoles, false));
        }
    }

    // Ship rooms' surfaces, faces and sides on the ship's grid, likewise bare.
    private static void drawPackShips(Minecraft mc, PackPass pass, float partial) {
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
        Vec3 cam = pass.cam;
        double surface = MurkField.openSurface(mc.level);
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            org.joml.Matrix4d toWorld = ship.faces().isEmpty() && ship.sides().isEmpty() ? null
                    : ShipRooms.toWorld(mc.level, ship, partial, SHIP_TO_WORLD);
            if (toWorld == null) {
                continue;
            }
            it.unimi.dsi.fastutil.ints.IntArrayList f = ShipRooms.submerged(ship.faces(), toWorld, surface, SHIP_FACES);
            it.unimi.dsi.fastutil.ints.IntArrayList sd = ShipRooms.submergedSides(ship.sides(), toWorld, surface, SHIP_SIDES);
            if (f.isEmpty() && sd.isEmpty()) {
                continue;
            }
            double faceY = f.isEmpty() ? ShipRooms.world(toWorld, sd.getInt(0) + 0.5, sd.getInt(1), sd.getInt(2) + 0.5, SHIP_W).y
                    : ShipRooms.world(toWorld, f.getInt(0) + 0.5, f.getInt(1), f.getInt(2) + 0.5, SHIP_W).y;
            boolean under = cam.y < faceY;
            int shipHoles = softEdges ? EntityHoles.gather(mc.level, cam, faceY) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            LocalSurfaces.shipFaces(rb, f, toWorld, cam, true);
            LocalSurfaces.shipSides(rb, sd, toWorld, cam, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    pass.surface(under, shipHoles, false));
        }
    }

    // The uniforms this mod's code spliced into the pack's program reads for the surface. `columns`
    // leaves out where sealed rooms' air runs up through the surface (MurkColumns); a room's own air
    // line is drawn without it.
    private static void packUniforms(int program, PackPass pass, boolean below, int holes, boolean columns) {
        assert pass != null && pass.cam != null : "uniforms without a pass";
        assert holes >= 0 : "negative hole count";
        Vec3 cam = pass.cam;
        double ax = pass.ax;
        double az = pass.az;
        float fadeStart = pass.fadeStart;
        float fadeEnd = pass.fadeEnd;
        float[] nd = pass.nearDither;
        float pixelSize = DITHER_PIXEL_SIZE;
        float depthValid = pass.depthValid;
        IrisCompatibility.uniform1f(program, "fogged_PixelSize", pixelSize);
        IrisCompatibility.uniform1i(program, "fogged_DebugView", Config.DEBUG_VIEW.get().ordinal());
        IrisCompatibility.uniform3f(program, "fogged_WorldOffset", (float) (cam.x - ax), (float) cam.y, (float) (cam.z - az));
        IrisCompatibility.sampler(program, "fogged_Waterline", WaterlineMap.textureId(), 1);
        IrisCompatibility.uniform4f(program, "fogged_WaterlineInfo", (float) (WaterlineMap.originX() - ax),
                (float) (WaterlineMap.originZ() - az), (float) WaterlineMap.size(), WaterlineMap.MAX_DIST);
        IrisCompatibility.uniform2f(program, "fogged_Fade", fadeStart, fadeEnd);
        IrisCompatibility.uniform4f(program, "fogged_NearDither", nd[0], nd[1], nd[2], nd[3]);
        IrisCompatibility.uniform1f(program, "fogged_HolesActive", below ? 1.0F : 0.0F);
        IrisCompatibility.uniform1i(program, "fogged_HoleCount", holes);
        IrisCompatibility.uniform4fv(program, "fogged_Holes", EntityHoles.BUF);
        IrisCompatibility.uniform1f(program, "fogged_DepthValid", depthValid);
        IrisCompatibility.sampler(program, "fogged_SceneDepth", SceneDepth.SCENE.depthTextureId(), 0);
        MurkFrame.bindToPack(program, ax, az, columns);
    }

    // How far the plane may reach on the camera's side: the murk fog's end below it, the render distance
    // above it, and the scene fog's end in a fluid, where a plane past it showed as a hard sheet.
    public static float visibleReach(Minecraft mc, Camera camera, boolean below) {
        if (below && mc.level != null && !AirtightView.viewInMurk(mc.level, camera.getPosition())) {
            below = false;
        }
        float reach = below ? Config.synced(Config.FOG_DISTANCE) : mc.options.getEffectiveRenderDistance() * 16.0F;
        if (camera.getFluidInCamera() != FogType.NONE) {
            reach = Math.min(reach, RenderSystem.getShaderFogEnd());
        }
        // The projection's far plane clips anything past it, so a fade beyond it would end as a hard ring.
        return Math.min(reach, mc.gameRenderer.getDepthFar());
    }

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
