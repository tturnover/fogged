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

// Renders a large flat quad at the surface, centred on the camera so it reads as an
// "infinite" separation surface. Foam comes from a world-space waterline map (WaterlineMap).
//
// Drawn after terrain, entities, block entities and Flywheel's instanced visuals, but BEFORE the
// translucent water pass. It writes depth, so the passes that follow are depth-tested against it:
// far-side water below is culled by it, while near-side water still blends over it -- which is what
// keeps the plane visible through a lake. Everything already drawn is simply painted over where the
// plane is nearer -- terrain, mobs and machines on the far side all disappear behind the murk the
// same way. Water still reaches the depth snapshot the soft edge reads, as depth-only boxes for the
// streams crossing the surface (WaterProxies), so a fall or a current dissolves the surface
// exactly like a block does.
//
// One depth-writing draw, in which everything the shader softens -- the occlusion dissolve, the
// dissolve holes, the near-camera dither, the far rim and camera-height falloff -- is a Bayer
// discard rather than alpha (see the shader for why): a pixel either survives, solid, and writes
// depth, or is dropped and writes nothing, so the plane never occludes what the player can see
// through it.
//
// Under an Iris shader pack none of this mod's shaders may draw (see IrisCompatibility), so the plane
// goes through the pack's own program instead (drawThroughPack): the same one depth-writing draw,
// its colour a baked foam map and its softening the same Bayer discard, by code spliced into that
// program.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public class FogPlaneRenderer {
    /** Distance from the camera inside which the plane is thinned all the way. */
    public static final float NEAR_DITHER_START = 0.5F;
    /** Distance beyond which the plane is solid again. */
    public static final float NEAR_DITHER_END = 4.0F;
    /** How much of the plane is left right at the camera, 0 to 1. */
    public static final float NEAR_DITHER_MIN_VISIBILITY = 0.25F;
    /** Screen pixels per dither cell. */
    public static final int DITHER_PIXEL_SIZE = 2;


    // Period (blocks) of the world-space anchor tile used to keep shader noise/foam coords small and
    // precise far from spawn (see the WorldOffset note below). A power of two and a multiple of the
    // foam/water pixel grid, large enough that its seam is essentially never crossed in play. Must
    // match FogVapor#NOISE_ANCHOR so the two layers anchor identically.
    static final double NOISE_ANCHOR = 4096.0;

    // Last frame's render state, for the debug HUD (FogDebugOverlay) to read back. Written only here.
    public static boolean lastBelow;
    public static float lastFadeEnd;
    // Fog state seen at the plane draw, for the debug HUD.
    public static float lastFogStart, lastFogEnd;
    public static int lastFogShape;
    public static final float[] lastFogColor = new float[4];
    // The colour this frame's framebuffer was cleared to, read back at renderSky (LevelRendererMixin)
    // while the GL clear value still holds it. Below the true horizon, where the plane's far reaches
    // are seen, nothing is drawn over the clear, so that is the backdrop the dry-side plane has to fog
    // into. It is not always the shader fog colour: IMB11's Fog writes the two from different places
    // (a clearColor wrap and shadowed fogRed/Green/Blue) and they disagree, so a plane fogged with the
    // scene colour stood against the backdrop as a hard straight cut. Vanilla terrain at full fog has
    // the same seam; the plane's dead-straight edge just made it read.
    public static final float[] frameClearColor = new float[4];
    public static boolean frameClearValid;
    public static int lastHoles;
    public static boolean lastDepthValid;
    public static boolean lastDrawn;
    public static boolean lastThroughPack;
    // Wall times of this stage's handler last frame, for the debug HUD: whole, and its parts.
    public static double lastStageMs;
    public static double lastMapMs;
    public static double lastCaptureMs;
    public static double lastProxyMs;
    public static final GpuTimer gpu = new GpuTimer();

    // This frame's rim (rim()): the quad's half-size, and where its fade starts and ends. Reused each
    // frame, written and read only on the render thread inside onRenderLevelStage.
    private static final float[] RIM = new float[3];
    private static final int RIM_SIZE = 0;
    private static final int RIM_FADE_START = 1;
    private static final int RIM_FADE_END = 2;

    /**
     * The murk's surface: one quad at the open surface, then the local surfaces (rooms, wells, ships).
     *
     * <ul>
     * <li><b>Stage:</b> AFTER_BLOCK_ENTITIES, the last before translucent terrain, so all opaque geometry
     *     that can cross the surface is in the depth buffer, and water, drawn after, is depth-culled by
     *     the surface where it lies beyond it.</li>
     * <li><b>Depth:</b> reads the live depth buffer (terrain occludes the surface) and a snapshot of it
     *     taken first (SceneDepth.SCENE, plus water proxies) for soft edges; writes depth, opaque.
     *     Takes SceneDepth.OPAQUE for MurkComposite after drawing.</li>
     * <li><b>Iris</b> with a pack: drawn through the pack's own programs instead (drawThroughPack),
     *     never in its shadow pass. <b>Sodium:</b> no change; its terrain is in the depth buffer as
     *     vanilla's is. <b>Distant Horizons:</b> the dry-side quad stops where vanilla's world ends, and
     *     a second draw masks DH's fade (DhFarPass).</li>
     * </ul>
     */
    @SubscribeEvent
    static void onRenderLevelStage(RenderLevelStageEvent event) {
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

        // Flush what the block-entity pass has only buffered so far. NeoForge fires this stage after
        // the solid and sheet batches are drawn but before the rest -- RenderType.cutout() among them,
        // which is what Create's kinetic renderers put their moving parts in -- and vanilla only
        // draws those just before the translucent terrain. Until they are drawn they are in neither
        // the depth buffer nor the snapshot taken below, so they were painted after the plane, over
        // it, crisp through every dithered hole. (Iris flushes these itself.)
        mc.renderBuffers().bufferSource().endBatch();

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
        lastMapMs = MurkFrame.mapMs;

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
     * Snapshot the scene depth BEFORE drawing the plane, so the plane and the vapour can soft-fade
     * against occluding geometry (the plane writes depth, so sampling the live depth buffer would be a
     * read/write feedback loop). Water is drawn only after the plane, so on its own the snapshot would
     * never hold it and a fall or a current would be cut hard at the surface: the streams crossing the
     * surface are drawn into the snapshot afterwards, depth only, as boxes. Skipped when soft occlusion
     * is off, where capturing it buys nothing this frame.
     *
     * <p>Under a shader pack the snapshot is taken by a fixed-function copy (SceneDepth) and read by the
     * code spliced into the pack's program, where it comes out as a dither around every edge.
     *
     * @return 1 when the snapshot is there to read, else 0: the shader then never occludes
     *     (fogged_softOcclusion) rather than sample stale depth.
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
     * The quad's half-size, and how the rim goes, into RIM. In the murk the plane spans the render
     * distance and fades out over the last fifth of what can be seen (visibleReach), so it never shows
     * past where the world fades away. On the dry side the rim fade begins only once the last terrain is
     * gone -- past both the render distance and the scene fog's end -- so it never dithers over terrain
     * that is still crisp; by then the plane is fully fogged into the backdrop (frameClearColor) and the
     * dither only finishes what the fog began. It ends well inside the projection's far plane, or the
     * clip there would leave a straight cut instead of a fade, and the quad runs out to the fade's end
     * (its corners further, already gone).
     */
    private static void rim(Minecraft mc, Camera camera, boolean below) {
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
     * The surface without a shader pack: the quad, its DH mask, then the local surfaces, under the fog
     * the side the camera is on wants (planeFog), restored after.
     *
     * <p>The shader anchors foam in world space via worldXZ = Position.xz + WorldOffset, so the Position
     * attribute stays raw camera-relative with the camera rotation in ModelViewMat. The PoseStack's top
     * matrix is only the camera view at some stages; the event's model-view matrix is the camera view at
     * every stage, so it goes onto RenderSystem's model-view and the quad is emitted untransformed.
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
        ShaderInstance shader = FogShaders.FOG_PLANE;
        if (shader == null) {
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
            return null;
        }
        RenderSystem.setShader(() -> shader);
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
     * The fog the surface is drawn under. Only our green murk fog when actually IN the murk (below the
     * plane): there it reaches full within a few blocks so the ceiling reads as murk. Above the plane --
     * dry OR underwater -- the vanilla scene fog stays, so the plane dissolves into whatever the world
     * fades to (the horizon fog when dry, the water fog when submerged) instead of tinting the far view
     * its own colour or cutting a hard edge at the loaded-chunk boundary.
     */
    private static void planeFog(boolean below, float r, float g, float b) {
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
        // Anchor world-space coords to a large tile near the camera (see NOISE_ANCHOR): the shader
        // floors worldXZ onto a pixel grid, and full world coords far from spawn lose float32
        // precision, so the snapped noise/foam boils and flickers as the camera moves sub-block.
        // Both WorldOffset and WaterlineOrigin shift by the same anchor, so foam UVs stay exact.
        // Round (not floor) so the anchor tiles are centred on the origin: their seams fall at
        // +/-NOISE_ANCHOR/2, NOT at 0. A floor here put a seam exactly on x=0 / z=0, so crossing
        // spawn flipped the anchor and made the snapped noise jump. Rounding keeps the whole
        // -2048..2048 spawn region on one tile.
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

    // The surface from where LODs begin, into DH's buffers (see DhFarPass, which has set the
    // matrices and leaves the depth function as DH had it). It is opaque, like the quad, and written
    // to depth so DH's fog takes it as terrain; the foam is the LOD foam, the map being a long way
    // behind. There is nothing here to dissolve against and no fog of its own, DH's coming after.
    public static void drawFar(Minecraft mc, Vec3 cam, float inner, float outer) {
        ShaderInstance shader = FogShaders.FOG_PLANE;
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
        RenderSystem.setShader(() -> shader);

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

    // The plane under an Iris shader pack. Vanilla's position_tex_color shader is Iris' replacement
    // for it, the pack's gbuffers_textured program, so the draw is lit, shadowed and fogged by the
    // pack like any block -- and that program carries this mod's shaping code (IrisShaderPatcher),
    // switched on for this draw alone and fed here (IrisCompatibility#draw). All the shading the pack's
    // program can be handed is texture times vertex colour, so the foam arrives baked into the
    // texture (WaterlineMap's foam colour map); the rim fade, the entity discs and the near dither
    // arrive as uniforms and come out as one Bayer discard. One pass, depth writes on: a discard is
    // all-or-nothing per pixel, so nothing see-through ever writes depth and the two-pass split the
    // core shader needs does not arise. The soft occlusion reads this mod's depth snapshot from a
    // texture unit of its own. Only the surface spots stay out: they are colour, which the pack owns.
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
                program -> packUniforms(program, pass, below, holes, true));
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
    private static final class PackPass {
        Vec3 cam;
        double ax;
        double az;
        float fadeStart;
        float fadeEnd;
        float[] nearDither;
        float depthValid;
    }

    private static final PackPass PACK_PASS = new PackPass();

    /**
     * One quad for the whole plane, its UVs running off the foam map's footprint and out past [0,1]
     * wherever the plane reaches further. The map's texture is CLAMP_TO_EDGE (see
     * WaterlineMap.newFoamColorTexture), so everything beyond the footprint samples the same border
     * texels a pinned UV would have -- "far water", i.e. bare plane colour. Vertex colour stays white:
     * all colour is in the map.
     *
     * <p>This was a 3x3 patch, on the grounds that one quad would put |u| in the tens of thousands and
     * lose the foam's alignment to float32 interpolation. It does not: u is (x - mx0) / mapSize with x
     * camera-relative, so at a 32-chunk render distance it spans -2.33 to 3.33, and the worst case the
     * clamps allow (a 48-block map) reaches 11.8 -- where float32 resolves about 1.4e-6 against a texel
     * of 1/192, some three thousand times finer than the foam needs.
     *
     * <p>What the patch did cost was three different UV gradients on one surface: both coordinates moving
     * across the centre quad, one across each edge quad, neither across the corners. A pack that reads
     * anything off the albedo's screen-space derivatives -- Complementary derives normals that way --
     * shades those three regimes differently, and the plane came out with a plus and four corners drawn
     * on it in a 3x3 around the player. One quad has one gradient everywhere.
     */
    private static com.mojang.blaze3d.vertex.MeshData packPlane(Vec3 cam, float relY, float s) {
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
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
        Vec3 cam = pass.cam;
        for (RoomSurfaces.Surface surface : RoomSurfaces.surfaces(mc.level)) {
            double y = surface.y();
            boolean under = cam.y < y;
            int roomHoles = softEdges ? EntityHoles.gather(mc.level, cam, y) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            LocalSurfaces.roomFaces(rb, surface.faces(), cam, y, 1.0F, 1.0F, 1.0F, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    program -> packUniforms(program, pass, under, roomHoles, false));
        }
    }

    // Ship rooms' surfaces, faces and sides on the ship's grid, likewise bare.
    private static void drawPackShips(Minecraft mc, PackPass pass, float partial) {
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
        Vec3 cam = pass.cam;
        double surface = MurkField.openSurface(mc.level);
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            org.joml.Matrix4d toWorld = ship.faces().isEmpty() && ship.sides().isEmpty() ? null
                    : ShipRooms.toWorld(mc.level, ship, partial);
            if (toWorld == null) {
                continue;
            }
            it.unimi.dsi.fastutil.ints.IntArrayList f = ShipRooms.submerged(ship.faces(), toWorld, surface);
            it.unimi.dsi.fastutil.ints.IntArrayList sd = ShipRooms.submergedSides(ship.sides(), toWorld, surface);
            if (f.isEmpty() && sd.isEmpty()) {
                continue;
            }
            double faceY = f.isEmpty() ? ShipRooms.world(toWorld, sd.getInt(0) + 0.5, sd.getInt(1), sd.getInt(2) + 0.5).y
                    : ShipRooms.world(toWorld, f.getInt(0) + 0.5, f.getInt(1), f.getInt(2) + 0.5).y;
            boolean under = cam.y < faceY;
            int shipHoles = softEdges ? EntityHoles.gather(mc.level, cam, faceY) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            LocalSurfaces.shipFaces(rb, f, toWorld, cam, true);
            LocalSurfaces.shipSides(rb, sd, toWorld, cam, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    program -> packUniforms(program, pass, under, shipHoles, false));
        }
    }

    // The uniforms this mod's code spliced into the pack's program reads for the surface. `columns`
    // leaves out where sealed rooms' air runs up through the surface (MurkColumns); a room's own air
    // line is drawn without it.
    private static void packUniforms(int program, PackPass pass, boolean below, int holes, boolean columns) {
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

    // Distance at which the world fades away on the camera's side, i.e. how far the plane (and the
    // vapour above it) may reach before it must be gone. Below the surface that wall is the murk fog;
    // above it the render distance -- except with the camera in a fluid, where the vanilla scene fog
    // ends the view much sooner (and closer still in the seconds after diving, while water vision ramps
    // up). Without that clamp a plane far below the camera stayed a hard, depth-writing sheet across
    // water the eye reads as empty: submerging over sections that were still rebuilding painted the
    // whole gap murk, with a straight horizon cut where the plane ran out.
    //
    // Under the surface but stood in clear air -- a fog_clearing well, a room, a breathing sphere -- the
    // camera sees as from over it: no murk round it to end the view, so the surface it looks across (a
    // well's sides, the open surface over a moonpool) reaches as far as the world does.
    public static float visibleReach(Minecraft mc, Camera camera, boolean below) {
        if (below && mc.level != null && !AirtightView.viewInMurk(mc.level, camera.getPosition())) {
            below = false;
        }
        float reach = below ? Config.synced(Config.FOG_DISTANCE) : mc.options.getEffectiveRenderDistance() * 16.0F;
        if (camera.getFluidInCamera() != FogType.NONE) {
            reach = Math.min(reach, RenderSystem.getShaderFogEnd());
        }
        // Hard ceiling: the projection's own far plane. GameRenderer.getDepthFar() is
        // renderDistance * 4 -- 768 blocks at 12 chunks -- and geometry past it is clipped away
        // entirely, so a reach beyond this does not draw more plane, it just moves the fade out to
        // where the quad has already been cut off and leaves a hard ring at the far plane instead of a
        // fade. Mods that stretch the view (Distant Horizons draws its LODs with its own extended
        // projection) do not move ours, so this is the real limit rather than a guess.
        return Math.min(reach, mc.gameRenderer.getDepthFar());
    }
}
