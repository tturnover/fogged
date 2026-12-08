package com.fogged.render;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.compat.DhFarPass;
import com.fogged.compat.DistantHorizonsCompatibility;
import com.fogged.compat.IrisCompatibility;
import com.fogged.compat.SableCompatibility;
import com.fogged.debug.AutoPilot;
import com.fogged.debug.GpuTimer;
import com.fogged.murk.FogBand;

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
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

// Renders a large flat quad at the breathing boundary, centred on the camera so it reads as an
// "infinite" separation surface. Foam comes from a world-space waterline map (WaterlineMap).
//
// Drawn after terrain, entities, block entities and Flywheel's instanced visuals, but BEFORE the
// translucent water pass. It writes depth, so the passes that follow are depth-tested against it:
// far-side water below is culled by it, while near-side water still blends over it -- which is what
// keeps the plane visible through a lake. Everything already drawn is simply painted over where the
// plane is nearer -- terrain, mobs and machines on the far side all disappear behind the murk the
// same way. Water still reaches the depth snapshot the soft edge reads, as depth-only boxes for the
// streams crossing the boundary (waterDepthProxies), so a fall or a current dissolves the surface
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

    // Period (blocks) of the world-space anchor tile used to keep shader noise/foam coords small and
    // precise far from spawn (see the WorldOffset note below). A power of two and a multiple of the
    // foam/water pixel grid, large enough that its seam is essentially never crossed in play. Must
    // match FogVapor#NOISE_ANCHOR so the two layers anchor identically.
    static final double NOISE_ANCHOR = 4096.0;

    // Entity dissolve discs: entities straddling / near the plane open a hitbox-sized hole in it (see the
    // fog_plane shader) so they poke through the depth-writing plane instead of being hard-cut at it.
    private static final int MAX_ENTITY_HOLES = 32;           // must match the shader's loop bound / array size
    private static final double ENTITY_HOLE_RANGE = 48.0;     // only entities within this horizontal dist get a hole
    private static final double ENTITY_HOLE_VERT = 1.0;       // vertical gap past the hitbox at which the hole closes
    private static final double ENTITY_HOLE_MARGIN = 0.4;     // extra radius past the hitbox so the disc clears the silhouette
    // Reused each frame to avoid per-frame allocation: 4 packed floats per disc (relX, relZ, radius, vgap).
    private static final float[] entityHoleBuf = new float[MAX_ENTITY_HOLES * 4];
    private static final double[] entityHoleDistSq = new double[MAX_ENTITY_HOLES];

    // Sable hulls get the same discs, laid along whatever part of the sub-level meets the plane: one
    // per HULL_HOLE_SPACING blocks of its footprint, each a little wider than the spacing so they
    // overlap into a continuous dissolve instead of a row of separate pits.
    private static final boolean SABLE = ModList.get().isLoaded("sable");
    private static final double HULL_HOLE_SPACING = 3.0;
    private static final double HULL_HOLE_RADIUS = 2.4;

    // Last frame's render state, for the debug HUD (FogDebugOverlay) to read back. Written only here.
    public static double lastSurfaceY;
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
    public static int lastWaterBoxes;
    // Wall times of this stage's handler last frame, for the debug HUD: whole, and its parts.
    public static double lastStageMs;
    public static double lastMapMs;
    public static double lastCaptureMs;
    public static double lastProxyMs;
    public static final GpuTimer gpu = new GpuTimer();

    @SubscribeEvent
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        // Iris drives its shadow pass through the level renderer's own methods, not renderLevel, so
        // these stages should never fire inside it -- but a render-distance-wide opaque sheet in a
        // pack's shadow map blacks out the whole world under it, so make sure.
        if (IrisCompatibility.renderingShadowPass()) {
            return;
        }

        // Draw the plane before the translucent water pass and let it write depth, so it reads as a
        // solid murk barrier: real water on the far side of the plane (deep water below it when looking
        // down, the surface above it when submerged) is depth-culled and hidden, while near-side water
        // still blends over it. Terrain, drawn earlier, occludes the plane normally.
        //
        // AFTER_BLOCK_ENTITIES is the LAST stage before that water pass, and everything opaque that
        // can cross the boundary is already in the depth buffer by then: the entity batches, the
        // block-entity pass, and Flywheel's instanced visuals (it dispatches at the "blockentities"
        // profiler push, just ahead of vanilla's own block entities). Water is not; the streams that
        // matter are added to the snapshot below.
        //
        // The plane sat at AFTER_CUTOUT_BLOCKS for this reason: a Sable sub-level above the boundary
        // has to still render over the fog rather than be painted over by it. It is drawn well before
        // this stage, so its depth wins the test here; if a future Sable version moves its sub-level
        // pass past the block entities that would need revisiting.
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            return;
        }
        if (!Config.RENDER_PLANE.getAsBoolean() || !Config.dimensionEnabled(mc.level)) {
            lastDrawn = false;
            return;
        }
        lastDrawn = true;
        boolean hud = Config.DEBUG_HUD.getAsBoolean();
        long stageStart = System.nanoTime();
        if (hud) {
            gpu.begin();
        }
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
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
        double surfaceY = Config.breathHeight(mc.level) + Config.PLANE_SURFACE_OFFSET;
        // Camera-relative so the pose matrix maps straight to clip space.
        float relY = (float) (surfaceY - cam.y);
        // On the fogged side of the boundary the camera is in the thick murk fog; the plane (and its
        // foam) must be obscured once it is out of that fog's reach. flipFog swaps which side that is.
        boolean below = (cam.y < surfaceY) != Config.synced(Config.FLIP_FOG);
        lastSurfaceY = surfaceY;
        lastBelow = below;

        // Keep the world-space waterline foam map up to date around the camera. Its radius follows the
        // render distance so the foam covers the part of the plane that is actually visible.
        int mapBlocks = mc.options.getEffectiveRenderDistance() * 16;
        // The pack path draws the foam as a texture, so it asks the map for its baked colour copy too.
        // The wells fog_clearing blocks hold open, which run up through the surface.
        ClearWells.update(mc.level, cam, event.getFrustum());
        // And the rooms on Sable ships, which move: their poses are taken afresh every frame.
        ShipRooms.update(mc.level, cam, event.getPartialTick().getGameTimeDeltaPartialTick(false));
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        // Every surface the murk stands at, for the foam map below to take each column at its own.
        MurkSurfaces.update(mc.level, cam, partial);
        long t0 = System.nanoTime();
        WaterlineMap.update(mc.level, cam, Mth.floor(surfaceY), mapBlocks, pack);
        lastMapMs = (System.nanoTime() - t0) / 1.0e6;
        // Where sealed rooms' air runs up through the surface, which is then left out there.
        RoomColumns.update(mc.level, cam);
        // And where each line of sight runs through their air, to the pixel, through the pose Sable drew
        // each ship with (ShipPeel). Read by the plane here and by the volumetric murk after the level.
        ShipPeel.render(mc.level, cam, event.getModelViewMatrix(), event.getProjectionMatrix(), partial);

        // Snapshot the scene depth BEFORE drawing the plane, so the plane and the vapour can soft-fade
        // against occluding geometry (the plane writes depth, so sampling the live depth buffer would
        // be a read/write feedback loop). Water is drawn only after the plane, so on its own the
        // snapshot would never hold it and a fall or a current would be cut hard at the surface: the
        // streams crossing the boundary are drawn into the snapshot afterwards, depth only, as boxes.
        // Skipped when soft occlusion is disabled by config, where capturing it buys nothing this frame.
        //
        // Under a shader pack the snapshot is taken by a fixed-function copy (SceneDepth) and read by
        // the code spliced into the pack's program, where it comes out as a dither around every edge.
        lastCaptureMs = 0.0;
        lastProxyMs = 0.0;
        if (pack) {
            SceneDepth.OPAQUE.capture(); // for MurkComposite (see SceneDepth.OPAQUE)
        }
        if (softEdges) {
            t0 = System.nanoTime();
            SceneDepth.SCENE.capture();
            long t1 = System.nanoTime();
            waterDepthProxies(mc, event.getModelViewMatrix(), cam, Mth.floor(surfaceY));
            lastCaptureMs = (t1 - t0) / 1.0e6;
            lastProxyMs = (System.nanoTime() - t1) / 1.0e6;
        }
        // Degrades to "never occlude" in the shader (see fogged_softOcclusion) rather than sampling
        // stale/garbage depth when occlusion is off or the capture above failed (see SceneDepth).
        float depthValid = softEdges && SceneDepth.SCENE.depthAvailable() ? 1.0F : 0.0F;
        lastDepthValid = depthValid > 0.0F;

        // Per-entity dissolve discs so crossing mobs and machines poke through instead of being
        // hard-cut. They ride the same switch as the depth-buffer fade (planeSoftOcclusion): both are
        // the same idea -- soften what the boundary cuts -- and off means a hard cut for everything,
        // with the per-frame entity scan here skipped as well.
        int holes = softEdges ? gatherEntityHoles(mc.level, cam, surfaceY) : 0;
        lastHoles = holes;

        // Quad half-size, and how the rim goes. In the murk the plane spans the render distance and
        // fades out over the last fifth of what can be seen (visibleReach), so it never shows past
        // where the world fades away. On the dry side the rim fade begins only once the last terrain
        // is gone -- past both the render distance and the scene fog's end -- so it never dithers
        // over terrain that is still crisp; by then the plane is fully fogged into the backdrop
        // (frameClearColor) and the dither only finishes what the fog began. It ends well inside the
        // projection's far plane, or the clip there would leave a straight cut instead of a fade, and
        // the quad runs out to the fade's end (its corners further, already gone).
        float reach = visibleReach(mc, event.getCamera(), below);
        lastFogStart = RenderSystem.getShaderFogStart();
        lastFogEnd = RenderSystem.getShaderFogEnd();
        lastFogShape = RenderSystem.getShaderFogShape().getIndex();
        System.arraycopy(RenderSystem.getShaderFogColor(), 0, lastFogColor, 0, 4);
        float s;
        float fadeStart;
        float fadeEnd;
        if (below) {
            s = mc.options.getEffectiveRenderDistance() * 16.0F + 32.0F;
            fadeStart = reach * 0.8F;
            fadeEnd = reach;
        } else if (DistantHorizonsCompatibility.lodsThisFrame()) {
            // Vanilla's world ends about here, so the quad's only job past it is done, and it stops. Its
            // colour has been DH's own since lodStart (see the shader), so there is no edge to soften.
            fadeStart = DistantHorizonsCompatibility.farInner();
            fadeEnd = fadeStart + 0.05F;
            s = fadeEnd;
        } else {
            float depthFar = mc.gameRenderer.getDepthFar();
            fadeStart = Math.min(Math.max(reach, lastFogEnd), depthFar * 0.7F);
            fadeEnd = Math.min(fadeStart * 1.125F, depthFar);
            s = fadeEnd;
        }
        lastFadeEnd = fadeEnd;

        float[] plane = Config.planeColor();
        float r = plane[0];
        float g = plane[1];
        float b = plane[2];
        // Config alpha (plane[3]) is ignored: the plane is drawn opaque both sides so it always reads
        // as murk (a low config alpha made it look like clear glass up close).

        if (pack) {
            drawThroughPack(mc, event.getModelViewMatrix(), cam, relY, below, s, fadeStart, fadeEnd, holes, depthValid, r, g, b, partial);
            lastStageMs = (System.nanoTime() - stageStart) / 1.0e6;
            if (hud) {
                gpu.end();
            }
            return;
        }

        // The shader anchors foam in world space via worldXZ = Position.xz + WorldOffset, so the
        // Position attribute must stay raw camera-relative coords with the camera rotation living in
        // ModelViewMat. The PoseStack's top matrix is only the camera view at some stages;
        // getModelViewMatrix() is the camera view at every stage. Push it onto RenderSystem's
        // modelview and emit the quad untransformed.
        Matrix4f view = event.getModelViewMatrix();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest(); // terrain occludes the plane
        RenderSystem.depthMask(true);   // opaque murk: write depth so far-side water is culled by it
        RenderSystem.disableCull();     // visible from both sides

        // Sampler0 = waterline map (foam rings). Sampler3 = scene depth snapshot for soft edges.
        RenderSystem.setShaderTexture(0, WaterlineMap.textureId());
        RenderSystem.setShaderTexture(3, SceneDepth.SCENE.depthTextureId());

        // Our shader once loaded; fall back to the plain one otherwise.
        ShaderInstance shader = FogShaders.FOG_PLANE;
        if (shader != null) {
            RenderSystem.setShader(() -> shader);
            setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, below ? 1.0F : 0.0F, below ? 0.0F : 1.0F);
            shader.safeGetUniform("EntityHoleCount").set(holes);
            shader.safeGetUniform("EntityHoles").set(entityHoleBuf);
            shader.safeGetUniform("FarInner").set(0.0F);
            // Near-camera dither (see the shader), as the pack path gets it too.
            float[] nd = nearDither();
            shader.safeGetUniform("NearDither").set(nd[0], nd[1], nd[2], nd[3]);
            shader.safeGetUniform("DitherPixelSize").set((float) Config.DITHER_PIXEL_SIZE.getAsInt());
        } else {
            RenderSystem.setShader(GameRenderer::getPositionColorShader);
        }

        // Only force our green murk fog when actually IN the murk (below the plane): there it reaches
        // full within a few blocks so the ceiling reads as murk. Above the plane -- dry OR underwater --
        // we leave the vanilla scene fog, so the plane dissolves into whatever the world fades to (the
        // horizon/world-edge fog when dry, the water fog when submerged) instead of tinting the far view
        // its own colour or cutting a hard edge at the loaded-chunk boundary.
        float far = Config.synced(Config.FOG_DISTANCE);
        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        float[] savedFogColor = RenderSystem.getShaderFogColor();
        if (below && MurkComposite.volumeOwnsFog()) {
            // The volumetric murk fogs the surface over the camera by the murk in front of it, as it
            // does everything else (murk_composite.fsh): a fog of its own here would be a second one.
            RenderSystem.setShaderFogStart(1.0e6F);
            RenderSystem.setShaderFogEnd(2.0e6F);
        } else if (below) {
            RenderSystem.setShaderFogStart(0.0F);
            RenderSystem.setShaderFogEnd(far * 0.15F);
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

        // Put the camera view into RenderSystem's modelview for the draw (its leftover state varies by
        // stage), then emit raw camera-relative vertices so the shader keeps Position world-anchored.
        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.set(view);
        RenderSystem.applyModelViewMatrix();

        if (!AutoPilot.skip("main")) {
            drawQuad(s, relY, r, g, b);
        }
        if (shader != null && DistantHorizonsCompatibility.lodsThisFrame()
                && DhFarPass.beginFadeMask(mc.getMainRenderTarget().getDepthTextureId())) {
            // The same quad again through the same vertex maths, so it lands on its own depth exactly.
            shader.safeGetUniform("MaskPass").set(1.0F);
            drawQuad(s, relY, r, g, b);
            shader.safeGetUniform("MaskPass").set(0.0F);
            DhFarPass.endFadeMask();
            RenderSystem.enableBlend();
        }
        if (shader != null) {
            drawRoomSurfaces(shader, mc, cam, fadeStart, fadeEnd, depthValid, savedFogStart, savedFogEnd, savedFogColor, partial);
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
        lastStageMs = (System.nanoTime() - stageStart) / 1.0e6;
        if (hud) {
            gpu.end();
        }
    }

    // The murk's surface where it meets sealed rooms' air from below (RoomSurfaces): the plane's own
    // draw at each height the faces stand at, its foam from the faces' edges (LocalSurface), and fogged
    // as the camera's surroundings are -- the fog this frame was set up with -- rather than with the
    // tighter fog the plane takes from inside the murk.
    private static void drawRoomSurfaces(ShaderInstance shader, Minecraft mc, Vec3 cam, float fadeStart, float fadeEnd,
            float depthValid, float fogStart, float fogEnd, float[] fogColor, float partial) {
        java.util.List<RoomSurfaces.Surface> surfaces = RoomSurfaces.surfaces(mc.level);
        if (surfaces.isEmpty() && ShipRooms.ships().isEmpty() && ClearWells.wells().isEmpty()) {
            return;
        }
        float start = RenderSystem.getShaderFogStart();
        float end = RenderSystem.getShaderFogEnd();
        float[] color = RenderSystem.getShaderFogColor().clone();
        RenderSystem.setShaderFogStart(fogStart);
        RenderSystem.setShaderFogEnd(fogEnd);
        RenderSystem.setShaderFogColor(fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
        float[] plane = Config.planeColor();
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
        for (RoomSurfaces.Surface surface : AutoPilot.skip("rooms") ? java.util.List.<RoomSurfaces.Surface>of() : surfaces) {
            double y = surface.y();
            boolean under = cam.y < y;
            setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, under ? 1.0F : 0.0F, under ? 0.0F : 1.0F);
            shader.safeGetUniform("ColumnInfo").set(0.0F, 0.0F, 0.0F); // these are the air's own edge
            ClearWells.apply(shader, 0.0, 0.0, 0.0, 0.0, false);
            shader.safeGetUniform("LocalSurface").set(1.0F);
            int holes = softEdges ? gatherEntityHoles(mc.level, cam, y) : 0;
            shader.safeGetUniform("EntityHoleCount").set(holes);
            shader.safeGetUniform("EntityHoles").set(entityHoleBuf);
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            roomFaces(bb, surface.faces(), cam, y, plane[0], plane[1], plane[2], false);
            BufferUploader.drawWithShader(bb.buildOrThrow());
        }
        // Rooms on ships: their faces turned with the ship, so each keeps to the ship's grid. Their colour
        // rides in ColorModulator, their place in their block in the vertex colour (see the shader).
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            if (ship.faces().isEmpty() && ship.sides().isEmpty() || AutoPilot.skip("ships")) {
                continue;
            }
            org.joml.Matrix4d toWorld = ShipRooms.toWorld(mc.level, ship, partial);
            if (toWorld == null) {
                continue;
            }
            it.unimi.dsi.fastutil.ints.IntArrayList f = ShipRooms.submerged(ship.faces(), toWorld, FogBand.surfaceY(mc.level));
            it.unimi.dsi.fastutil.ints.IntArrayList sd = ShipRooms.submergedSides(ship.sides(), toWorld, FogBand.surfaceY(mc.level));
            if (f.isEmpty() && sd.isEmpty()) {
                continue;
            }
            double faceY = f.isEmpty() ? ShipRooms.world(toWorld, sd.getInt(0) + 0.5, sd.getInt(1), sd.getInt(2) + 0.5).y
                    : ShipRooms.world(toWorld, f.getInt(0) + 0.5, f.getInt(1), f.getInt(2) + 0.5).y;
            boolean under = cam.y < faceY;
            setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, under ? 1.0F : 0.0F, under ? 0.0F : 1.0F);
            shader.safeGetUniform("ColumnInfo").set(0.0F, 0.0F, 0.0F);
            ClearWells.apply(shader, 0.0, 0.0, 0.0, 0.0, false);
            shader.safeGetUniform("LocalSurface").set(2.0F);
            org.joml.Matrix4f local = shipLocal(toWorld, cam, f.isEmpty() ? sd : f);
            shader.safeGetUniform("ShipLocal").set(local);
            shader.safeGetUniform("ShipWorld").set(new org.joml.Matrix4f(local).invert());
            int holes = softEdges ? gatherEntityHoles(mc.level, cam, faceY) : 0;
            shader.safeGetUniform("EntityHoleCount").set(holes);
            shader.safeGetUniform("EntityHoles").set(entityHoleBuf);
            RenderSystem.setShaderColor(plane[0], plane[1], plane[2], 1.0F);
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            shipFaces(bb, f, toWorld, cam, false);
            if (AutoPilot.skip("redsides") && !sd.isEmpty()) {
                if (!f.isEmpty()) {
                    BufferUploader.drawWithShader(bb.buildOrThrow());
                }
                RenderSystem.setShaderColor(1.0F, 0.0F, 0.0F, 1.0F);
                bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            }
            shipSides(bb, sd, toWorld, cam, false);
            sideDepth(true);
            BufferUploader.drawWithShader(bb.buildOrThrow());
            sideDepth(false);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
        // The wells fog_clearing blocks hold open: the surface stepping down into each, drawn as a ship
        // room's is, a piece per floor height of each group of wells run together (ClearWells), its sides
        // up to the open surface or the shallower floor next to it.
        for (ClearWells.Well well : AutoPilot.skip("rooms") ? java.util.List.<ClearWells.Well>of() : ClearWells.wells()) {
            boolean under = cam.y < well.floor();
            setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, under ? 1.0F : 0.0F, under ? 0.0F : 1.0F);
            shader.safeGetUniform("ColumnInfo").set(0.0F, 0.0F, 0.0F);
            ClearWells.apply(shader, 0.0, 0.0, 0.0, 0.0, false);
            // 3: a ship room's kind of surface, but on the world's grid, so it takes the foam map too.
            shader.safeGetUniform("LocalSurface").set(3.0F);
            int holes = softEdges ? gatherEntityHoles(mc.level, cam, well.floor()) : 0;
            shader.safeGetUniform("EntityHoleCount").set(holes);
            shader.safeGetUniform("EntityHoles").set(entityHoleBuf);
            RenderSystem.setShaderColor(plane[0], plane[1], plane[2], 1.0F);
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            wellSurface(bb, well, cam, ClearWells.surface());
            sideDepth(true);
            BufferUploader.drawWithShader(bb.buildOrThrow());
            sideDepth(false);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
        shader.safeGetUniform("LocalSurface").set(0.0F);
        RenderSystem.setShaderFogStart(start);
        RenderSystem.setShaderFogEnd(end);
        RenderSystem.setShaderFogColor(color[0], color[1], color[2], color[3]);
    }

    // One height's faces (x, z, neighbour bits in threes) as camera-relative quads. The core path packs
    // the neighbour bits into the vertex alpha for the shader; the pack path, whose colour is a texture,
    // points every UV off the foam map's footprint instead, where it holds the bare plane colour.
    private static void roomFaces(BufferBuilder bb, it.unimi.dsi.fastutil.ints.IntArrayList faces, Vec3 cam, double y,
            float r, float g, float b, boolean pack) {
        float ry = (float) (y + MurkSurfaces.LIFT - cam.y); // over its height, off any block face (MurkSurfaces)
        for (int i = 0; i < faces.size(); i += 3) {
            float x0 = (float) (faces.getInt(i) - cam.x);
            float z0 = (float) (faces.getInt(i + 1) - cam.z);
            float a = faces.getInt(i + 2) / 255.0F;
            float[][] corners = { {x0, z0}, {x0, z0 + 1.0F}, {x0 + 1.0F, z0 + 1.0F}, {x0 + 1.0F, z0} };
            for (float[] c : corners) {
                if (pack) {
                    bb.addVertex(c[0], ry, c[1]).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    bb.addVertex(c[0], ry, c[1]).setColor(r, g, b, a);
                }
            }
        }
    }

    // One ship room's faces (x, y, z, neighbour bits in fours, plot coordinates), each corner carried
    // through the ship's pose to camera-relative world. The core path puts the corner's place in its
    // block in the vertex colour's red and green and the neighbour bits in its alpha; the pack path, as
    // roomFaces, points the UVs off the foam map.
    private static void shipFaces(BufferBuilder bb, it.unimi.dsi.fastutil.ints.IntArrayList faces,
            org.joml.Matrix4d toWorld, Vec3 cam, boolean pack) {
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        // Which blocks round each face, two out every way, are wall -- no face of its at the same height --
        // in 24 bits over red, green and alpha (blue 0: a face, not a side): the shader takes the true
        // distance to the nearest from them, so the foam rings the room's walls as the open surface rings
        // a block, two blocks in, and not only in the blocks along the wall.
        it.unimi.dsi.fastutil.longs.LongOpenHashSet at = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        for (int i = 0; i < faces.size(); i += 4) {
            at.add(net.minecraft.core.BlockPos.asLong(faces.getInt(i), faces.getInt(i + 1), faces.getInt(i + 2)));
        }
        for (int i = 0; i < faces.size(); i += 4) {
            int x = faces.getInt(i), y = faces.getInt(i + 1), z = faces.getInt(i + 2);
            int walls = 0, bit = 0;
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    if (!at.contains(net.minecraft.core.BlockPos.asLong(x + dx, y, z + dz))) {
                        walls |= 1 << bit;
                    }
                    bit++;
                }
            }
            float r = (walls & 255) / 255.0F, g = (walls >> 8 & 255) / 255.0F, a = (walls >> 16 & 255) / 255.0F;
            for (float[] c : corners) {
                // In doubles: the plot is tens of millions of blocks out, where a float cannot tell x
                // from x + 1, and the face came out with no area.
                org.joml.Vector3d w = ShipRooms.world(toWorld, x + (double) c[0], y + MurkSurfaces.LIFT, z + (double) c[1]);
                float px = (float) (w.x - cam.x), py = (float) (w.y - cam.y), pz = (float) (w.z - cam.z);
                if (pack) {
                    bb.addVertex(px, py, pz).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    bb.addVertex(px, py, pz).setColor(r, g, 0.0F, a);
                }
            }
        }
    }

    // Camera-relative world to the ship's own grid, for the shader to lay a room's surface out on its blocks
    // (fog_plane.vsh): the plot's, less a whole number of 4096-block tiles near the room, so a float holds it
    // -- the same grid the mist over it is laid out on (FogVapor: plot mod 4096), so the two line up.
    private static org.joml.Matrix4f shipLocal(org.joml.Matrix4d toWorld, Vec3 cam, it.unimi.dsi.fastutil.ints.IntArrayList cells) {
        double bx = Math.floor(cells.getInt(0) / 4096.0) * 4096.0, bz = Math.floor(cells.getInt(2) / 4096.0) * 4096.0;
        org.joml.Matrix4d m = new org.joml.Matrix4d().translation(-bx, 0.0, -bz)
                .mul(new org.joml.Matrix4d(toWorld).invert()).translate(cam.x, cam.y, cam.z);
        return new org.joml.Matrix4f(m);
    }

    // A ship room's or a well's surface stands its sides on the walls round it, in the plane of the blocks'
    // faces: drawn pulled a little toward the camera, they win the pixel from the wall they lie on instead
    // of fighting it. (Its faces lie LIFT over the blocks' tops and are clear of them either way.)
    private static void sideDepth(boolean on) {
        if (on) {
            RenderSystem.enablePolygonOffset();
            RenderSystem.polygonOffset(-1.0F, -4.0F);
        } else {
            RenderSystem.polygonOffset(0.0F, 0.0F);
            RenderSystem.disablePolygonOffset();
        }
    }

    // One ship room's sides (x, y, z, side, bits in fives; ShipRooms.sides), as shipFaces draws its
    // faces: the corner's place across the side and down it in the vertex colour, so the foam rings the
    // ends it has no side next to.
    private static void shipSides(BufferBuilder bb, it.unimi.dsi.fastutil.ints.IntArrayList sides,
            org.joml.Matrix4d toWorld, Vec3 cam, boolean pack) {
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        org.joml.Vector3d w = new org.joml.Vector3d();
        for (int i = 0; i < sides.size(); i += 5) {
            int x = sides.getInt(i), y = sides.getInt(i + 1), z = sides.getInt(i + 2), d = sides.getInt(i + 3);
            float a = (sides.getInt(i + 4) & 255) / 255.0F;
            for (float[] c : corners) {
                // On the wall: drawn pulled toward the camera (sideDepth), so it never fights the block's face.
                ShipRooms.sideCorner(x, y, z, d, c[0], c[1], 0.0, w);
                w.y += MurkSurfaces.LIFT; // with the faces it joins (MurkSurfaces)
                toWorld.transformPosition(w);
                float px = (float) (w.x - cam.x), py = (float) (w.y - cam.y), pz = (float) (w.z - cam.z);
                if (pack) {
                    bb.addVertex(px, py, pz).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    // b: standing (fog_plane.vsh), and over half its place on the ship's grid (ShipRooms.sideCode).
                    bb.addVertex(px, py, pz).setColor(c[0], 1.0F - c[1], (128 + ShipRooms.sideCode(x, y, z, d) + 0.5F) / 255.0F, a);
                }
            }
        }
    }

    // One well's surface (ClearWells), as shipFaces and shipSides draw a ship room's: its floor's rim a
    // block at a time with its foam bits, the rest of its floor in runs along X with none, and its sides
    // each one quad from the floor up to the open surface, so its flow runs down the whole of it.
    private static void wellSurface(BufferBuilder bb, ClearWells.Well well, Vec3 cam, double surface) {
        float fy = (float) (well.floor() + MurkSurfaces.LIFT - cam.y); // off the block face (MurkSurfaces)
        if (well.floor() > cam.y - 4096.0) { // a well with no floor has none to draw
            it.unimi.dsi.fastutil.ints.IntArrayList rim = well.rim();
            float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
            for (int i = 0; i < rim.size(); i += 7) {
                float x0 = (float) (rim.getInt(i) - cam.x), z0 = (float) (rim.getInt(i + 1) - cam.z);
                float a = (rim.getInt(i + 6) & 255) / 255.0F;
                for (float[] c : corners) {
                    bb.addVertex(x0 + c[0], fy, z0 + c[1]).setColor(c[0], c[1], 0.0F, a);
                }
            }
            it.unimi.dsi.fastutil.ints.IntArrayList strips = well.strips();
            for (int i = 0; i < strips.size(); i += 3) {
                float x0 = (float) (strips.getInt(i) - cam.x), x1 = (float) (strips.getInt(i + 1) - cam.x);
                float z0 = (float) (strips.getInt(i + 2) - cam.z);
                bb.addVertex(x0, fy, z0).setColor(0.5F, 0.5F, 0.0F, 0.0F);
                bb.addVertex(x0, fy, z0 + 1.0F).setColor(0.5F, 0.5F, 0.0F, 0.0F);
                bb.addVertex(x1, fy, z0 + 1.0F).setColor(0.5F, 0.5F, 0.0F, 0.0F);
                bb.addVertex(x1, fy, z0).setColor(0.5F, 0.5F, 0.0F, 0.0F);
            }
        }
        float top = (float) (surface - cam.y);
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        org.joml.Vector3d w = new org.joml.Vector3d();
        it.unimi.dsi.fastutil.ints.IntArrayList sides = well.sides();
        double[] runs = new double[64];
        for (int i = 0; i < sides.size(); i += 4) {
            int x = sides.getInt(i), z = sides.getInt(i + 1), d = sides.getInt(i + 2), to = sides.getInt(i + 3);
            // Up to the open surface, or to the shallower floor of a well it runs into.
            float up = to == ClearWells.OPEN ? top : (float) (to + MurkSurfaces.LIFT - cam.y);
            float bottom = Math.max(fy, up - 4096.0F);
            // Only where the murk stands behind it: a room's or a pocket's air there clears the wall, as
            // it cuts the surface (MurkSurfaces.murkRuns).
            net.minecraft.core.Direction n = ShipRooms.SIDES[d];
            int count = MurkSurfaces.murkRuns(x + n.getStepX(), z + n.getStepZ(), bottom + cam.y, up + cam.y, runs);
            for (int r = 0; r < count; r++) {
                float lo = (float) (runs[2 * r] - cam.y), hi = (float) (runs[2 * r + 1] - cam.y);
                for (float[] c : corners) {
                    ShipRooms.sideCorner(x, 0, z, d, c[0], 0.0, 0.0, w);
                    float py = c[1] == 0.0F ? lo : hi;
                    // g: how far down the whole wall, 0 at its top, so its flow runs on across a gap. a: 1,
                    // its top meeting the ring round the edge it falls from -- the open surface's round the
                    // hole, or the shallower floor's round its drop (fog_plane.fsh).
                    bb.addVertex((float) (w.x - cam.x), py, (float) (w.z - cam.z))
                            .setColor(c[0], (up - py) / Math.max(up - bottom, 1.0e-3F), 1.0F, 1.0F);
                }
            }
        }
    }

    // What the surface shader needs whichever pass is drawing it: the quad here, or the far pass.
    private static void setSurfaceUniforms(ShaderInstance shader, Minecraft mc, Vec3 cam, float fadeStart, float fadeEnd,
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
        RoomColumns.apply(shader, ax, az);
        ClearWells.apply(shader, ax, 0.0, az, FogBand.bandTopY(mc.level) + 1, true);
        ShipRooms.applyCells(shader);
        ShipPeel.apply(shader);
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
        double surfaceY = Config.breathHeight(mc.level) + Config.PLANE_SURFACE_OFFSET;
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
        // DH's depth is not the world's: the ship rooms' depths say nothing here, so the lookup stands in.
        ShipRooms.applyCells(shader);
        shader.safeGetUniform("ShipPeel").set(0.0F);
        shader.safeGetUniform("EntityHoleCount").set(0);
        shader.safeGetUniform("NearDither").set(0.0F, 1.0F, 0.0F, 0.0F);
        shader.safeGetUniform("DitherPixelSize").set((float) Config.DITHER_PIXEL_SIZE.getAsInt());
        shader.safeGetUniform("FarInner").set(inner);

        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        RenderSystem.setShaderFogStart(Float.MAX_VALUE / 2.0F); // DH's fog, not ours, and later
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
        drawQuad(outer, (float) (surfaceY - cam.y), plane[0], plane[1], plane[2]);
        RenderSystem.setShaderFogStart(savedFogStart);
        RenderSystem.setShaderFogEnd(savedFogEnd);
    }

    // One camera-centred quad at the boundary height, opaque (see the note on config alpha above).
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

    // Add the water crossing the boundary to the depth snapshot: every column the waterline map found
    // crossing liquid in at the boundary row (a stream, or standing water open to the air -- see
    // WaterlineMap), within reach of the camera, as one depth-only box per liquid block a few rows
    // either side of the surface -- the rows the soft edge can see. Drawn
    // straight into the snapshot's target, depth-tested against what it already holds, so the live
    // depth buffer is never touched and the plane and the real water pass sort exactly as before.
    //
    // Re-rendering the whole translucent layer for this was tried and was far too dear at a large
    // render distance; a few dozen boxes cost nothing. Each box's top is the fluid surface as the
    // liquid renderer draws it -- the four corner heights averaged from the neighbours, so a spreading
    // current is a ramp and not a stair -- and a fall is the full block. Anything else the soft edge
    // reads as a step the water does not have, and lets the murk show at the mismatch.
    private static final int WATER_PROXY_RANGE = 48;  // blocks from the camera, horizontally
    private static final int WATER_PROXY_ROWS = 4;    // rows either side of the boundary row

    private static void waterDepthProxies(Minecraft mc, Matrix4f view, Vec3 cam, int boundaryY) {
        int count = WaterlineMap.flowingColumnCount();
        if (count == 0 || !SceneDepth.SCENE.beginOverlay()) {
            return;
        }
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int boxes = 0;
        for (int i = 0; i < count; i++) {
            int bx = WaterlineMap.flowingColumnX(i);
            int bz = WaterlineMap.flowingColumnZ(i);
            if (Math.abs(bx + 0.5 - cam.x) > WATER_PROXY_RANGE || Math.abs(bz + 0.5 - cam.z) > WATER_PROXY_RANGE) {
                continue;
            }
            for (int by = boundaryY - WATER_PROXY_ROWS; by <= boundaryY + WATER_PROXY_ROWS; by++) {
                pos.set(bx, by, bz);
                FluidState fluid = mc.level.getFluidState(pos);
                if (fluid.isEmpty()) {
                    continue;
                }
                float x0 = (float) (bx - cam.x);
                float y0 = (float) (by - cam.y);
                float z0 = (float) (bz - cam.z);
                fluidCorners(mc.level, pos, fluid.getType(), corners);
                box(bb, x0, y0, z0, x0 + 1.0F, z0 + 1.0F, corners);
                boxes++;
            }
        }
        lastWaterBoxes = boxes;
        if (boxes > 0) {
            Matrix4fStack mvStack = RenderSystem.getModelViewStack();
            mvStack.pushMatrix();
            mvStack.set(view);
            RenderSystem.applyModelViewMatrix();
            RenderSystem.disableCull();
            RenderSystem.setShader(GameRenderer::getPositionShader);
            // Vanilla's position shader; under a pack Iris hands out its own replacement, whose apply()
            // binds the pack's framebuffer, so the draw is rebound to the snapshot in between.
            IrisCompatibility.drawInto(bb.buildOrThrow(), RenderSystem.getShader(), SceneDepth.SCENE.frameBufferId());
            RenderSystem.enableCull();
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
        } else {
            bb.build(); // nothing emitted: release the builder
        }
        SceneDepth.SCENE.endOverlay();
    }

    // Scratch for fluidCorners: the surface height at the block's NW, SW, SE and NE corners.
    private static final float[] corners = new float[4];

    // A fluid block's four corner heights as LiquidBlockRenderer computes them (its getHeight /
    // calculateAverageHeight, corner order as its top-face vertices): a block with the same fluid
    // above is full; otherwise each corner averages the own height with the two edge neighbours and
    // the diagonal, weighting anything at 0.8 or above ten times, so a current ramps down smoothly.
    private static void fluidCorners(ClientLevel level, BlockPos pos, Fluid fluid, float[] out) {
        float own = fluidHeight(level, pos, fluid);
        if (own >= 1.0F) {
            java.util.Arrays.fill(out, 1.0F);
            return;
        }
        float n = fluidHeight(level, pos.north(), fluid);
        float s = fluidHeight(level, pos.south(), fluid);
        float e = fluidHeight(level, pos.east(), fluid);
        float w = fluidHeight(level, pos.west(), fluid);
        out[0] = cornerHeight(level, fluid, own, n, w, pos.north().west()); // NW (x0, z0)
        out[1] = cornerHeight(level, fluid, own, s, w, pos.south().west()); // SW (x0, z1)
        out[2] = cornerHeight(level, fluid, own, s, e, pos.south().east()); // SE (x1, z1)
        out[3] = cornerHeight(level, fluid, own, n, e, pos.north().east()); // NE (x1, z0)
    }

    // LiquidBlockRenderer#getHeight: 1 under more of the same fluid, the fluid's own height in it,
    // 0 in air and anything else non-solid, -1 (ignored) in a solid.
    private static float fluidHeight(ClientLevel level, BlockPos pos, Fluid fluid) {
        var state = level.getBlockState(pos);
        var fluidState = state.getFluidState();
        if (fluid.isSame(fluidState.getType())) {
            return fluid.isSame(level.getBlockState(pos.above()).getFluidState().getType()) ? 1.0F : fluidState.getOwnHeight();
        }
        return state.isSolid() ? -1.0F : 0.0F;
    }

    // LiquidBlockRenderer#calculateAverageHeight with addWeightedHeight inlined.
    private static float cornerHeight(ClientLevel level, Fluid fluid, float own, float edge1, float edge2, BlockPos diagonal) {
        if (edge1 >= 1.0F || edge2 >= 1.0F) {
            return 1.0F;
        }
        cornerSum = 0.0F;
        cornerWeight = 0.0F;
        if (edge1 > 0.0F || edge2 > 0.0F) {
            float d = fluidHeight(level, diagonal, fluid);
            if (d >= 1.0F) {
                return 1.0F;
            }
            weigh(d);
        }
        weigh(own);
        weigh(edge2);
        weigh(edge1);
        return cornerSum / cornerWeight;
    }

    private static float cornerSum;
    private static float cornerWeight;

    private static void weigh(float h) {
        if (h >= 0.8F) {
            cornerSum += h * 10.0F;
            cornerWeight += 10.0F;
        } else if (h >= 0.0F) {
            cornerSum += h;
            cornerWeight += 1.0F;
        }
    }

    // A fluid block as depth-only geometry: flat bottom, the top through the four corner heights (a
    // bilinear quad, as the liquid renderer draws it), sides up to the corners. Culling is off, so
    // winding is free.
    private static void box(BufferBuilder bb, float x0, float y0, float z0, float x1, float z1, float[] c) {
        float nw = y0 + c[0];
        float sw = y0 + c[1];
        float se = y0 + c[2];
        float ne = y0 + c[3];
        bb.addVertex(x0, y0, z0); bb.addVertex(x1, y0, z0); bb.addVertex(x1, y0, z1); bb.addVertex(x0, y0, z1); // bottom
        bb.addVertex(x0, nw, z0); bb.addVertex(x0, sw, z1); bb.addVertex(x1, se, z1); bb.addVertex(x1, ne, z0); // top
        bb.addVertex(x0, y0, z0); bb.addVertex(x0, nw, z0); bb.addVertex(x1, ne, z0); bb.addVertex(x1, y0, z0); // north
        bb.addVertex(x0, y0, z1); bb.addVertex(x1, y0, z1); bb.addVertex(x1, se, z1); bb.addVertex(x0, sw, z1); // south
        bb.addVertex(x0, y0, z0); bb.addVertex(x0, y0, z1); bb.addVertex(x0, sw, z1); bb.addVertex(x0, nw, z0); // west
        bb.addVertex(x1, y0, z0); bb.addVertex(x1, ne, z0); bb.addVertex(x1, se, z1); bb.addVertex(x1, y0, z1); // east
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
        float start = (float) (double) Config.NEAR_DITHER_START.get();
        float end = Math.max((float) (double) Config.NEAR_DITHER_END.get(), start + 0.01F);
        return new float[] { start, end, (float) (double) Config.NEAR_DITHER_MIN_VISIBILITY.get(),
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
        float far = Config.synced(Config.FOG_DISTANCE);
        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        float[] savedFogColor = RenderSystem.getShaderFogColor();
        if (below) {
            RenderSystem.setShaderFogStart(0.0F);
            RenderSystem.setShaderFogEnd(far * 0.15F);
            RenderSystem.setShaderFogColor(r, g, b, 1.0F);
        }

        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.set(view);
        RenderSystem.applyModelViewMatrix();

        // One quad for the whole plane, its UVs running off the foam map's footprint and out past
        // [0,1] wherever the plane reaches further. The map's texture is CLAMP_TO_EDGE (see
        // WaterlineMap.newFoamColorTexture), so everything beyond the footprint samples the same border
        // texels a pinned UV would have -- "far water", i.e. bare plane colour. Vertex colour stays
        // white: all colour is in the map.
        //
        // This was a 3x3 patch, on the grounds that one quad would put |u| in the tens of thousands and
        // lose the foam's alignment to float32 interpolation. It does not: u is (x - mx0) / mapSize with
        // x camera-relative, so at a 32-chunk render distance it spans -2.33 to 3.33, and the worst case
        // the clamps allow (a 48-block map) reaches 11.8 -- where float32 resolves about 1.4e-6 against
        // a texel of 1/192, some three thousand times finer than the foam needs.
        //
        // What the patch did cost was three different UV gradients on one surface: both coordinates
        // moving across the centre quad, one across each edge quad, neither across the corners. A pack
        // that reads anything off the albedo's screen-space derivatives -- Complementary derives normals
        // that way -- shades those three regimes differently, and the plane came out with a plus and
        // four corners drawn on it in a 3x3 around the player. One quad has one gradient everywhere.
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

        float[] nd = nearDither();
        float pixelSize = Config.DITHER_PIXEL_SIZE.getAsInt();
        // World anchoring as the core path does it (see NOISE_ANCHOR there), for the waterline lookup.
        double ax = Math.rint(cam.x / NOISE_ANCHOR) * NOISE_ANCHOR;
        double az = Math.rint(cam.z / NOISE_ANCHOR) * NOISE_ANCHOR;
        IrisCompatibility.draw(bb.buildOrThrow(), RenderSystem.getShader(), true,
                program -> packUniforms(program, cam, ax, az, fadeStart, fadeEnd, nd, pixelSize, below, holes, depthValid, true));

        // The murk's surface at sealed rooms' air lines (see drawRoomSurfaces): bare plane colour here,
        // without the foam the core path rings them with.
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
        for (RoomSurfaces.Surface surface : RoomSurfaces.surfaces(mc.level)) {
            double y = surface.y();
            boolean under = cam.y < y;
            int roomHoles = softEdges ? gatherEntityHoles(mc.level, cam, y) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            roomFaces(rb, surface.faces(), cam, y, 1.0F, 1.0F, 1.0F, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    program -> packUniforms(program, cam, ax, az, fadeStart, fadeEnd, nd, pixelSize, under, roomHoles,
                            depthValid, false));
        }
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            org.joml.Matrix4d toWorld = ship.faces().isEmpty() && ship.sides().isEmpty() ? null
                    : ShipRooms.toWorld(mc.level, ship, partial);
            if (toWorld == null) {
                continue;
            }
            it.unimi.dsi.fastutil.ints.IntArrayList f = ShipRooms.submerged(ship.faces(), toWorld, FogBand.surfaceY(mc.level));
            it.unimi.dsi.fastutil.ints.IntArrayList sd = ShipRooms.submergedSides(ship.sides(), toWorld, FogBand.surfaceY(mc.level));
            if (f.isEmpty() && sd.isEmpty()) {
                continue;
            }
            double faceY = f.isEmpty() ? ShipRooms.world(toWorld, sd.getInt(0) + 0.5, sd.getInt(1), sd.getInt(2) + 0.5).y
                    : ShipRooms.world(toWorld, f.getInt(0) + 0.5, f.getInt(1), f.getInt(2) + 0.5).y;
            boolean under = cam.y < faceY;
            int shipHoles = softEdges ? gatherEntityHoles(mc.level, cam, faceY) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            shipFaces(rb, f, toWorld, cam, true);
            shipSides(rb, sd, toWorld, cam, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    program -> packUniforms(program, cam, ax, az, fadeStart, fadeEnd, nd, pixelSize, under, shipHoles,
                            depthValid, false));
        }

        mvStack.popMatrix();
        RenderSystem.applyModelViewMatrix();

        RenderSystem.setShaderFogStart(savedFogStart);
        RenderSystem.setShaderFogEnd(savedFogEnd);
        RenderSystem.setShaderFogColor(savedFogColor[0], savedFogColor[1], savedFogColor[2], savedFogColor[3]);

        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    // The uniforms this mod's code spliced into the pack's program reads for the surface. `columns`
    // leaves out where sealed rooms' air runs up through the surface (RoomColumns); a room's own air
    // line is drawn without it.
    private static void packUniforms(int program, Vec3 cam, double ax, double az, float fadeStart, float fadeEnd,
            float[] nd, float pixelSize, boolean below, int holes, float depthValid, boolean columns) {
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
        IrisCompatibility.uniform4fv(program, "fogged_Holes", entityHoleBuf);
        IrisCompatibility.uniform1f(program, "fogged_DepthValid", depthValid);
        IrisCompatibility.sampler(program, "fogged_SceneDepth", SceneDepth.SCENE.depthTextureId(), 0);
        if (columns) {
            RoomColumns.applyToPack(program, ax, az);
            ShipRooms.applyToPack(program);
        } else {
            IrisCompatibility.uniform3f(program, "fogged_ColumnInfo", 0.0F, 0.0F, 0.0F);
            IrisCompatibility.uniform1i(program, "fogged_ShipCount", 0);
        }
    }

    // Distance at which the world fades away on the camera's side, i.e. how far the plane (and the
    // vapour above it) may reach before it must be gone. Below the boundary that wall is the murk fog;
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

    // Fill entityHoleBuf with up to MAX_ENTITY_HOLES dissolve discs for entities near the plane, packed as
    // (camera-relative X, camera-relative Z, horizontal radius, vertical gap). An entity qualifies when its
    // hitbox is within ENTITY_HOLE_VERT of the plane vertically and ENTITY_HOLE_RANGE of the camera
    // horizontally. On overflow the farthest disc is dropped so the nearest ones survive. Returns the count.
    //
    // Queried via an AABB bounded to ENTITY_HOLE_RANGE/ENTITY_HOLE_VERT (mirroring WaterlineMap's entity
    // query) rather than level.entitiesForRendering(), which scans every rendering entity in the whole
    // loaded world every frame regardless of how far it is from the boundary.
    //
    // The camera's own entity is excluded. A disc centred on the player is a hole that follows them
    // around -- the surface opening up wherever they stand, and closing behind them -- which is the one
    // shape this is not for. Everything else crossing the boundary still gets one.
    private static int gatherEntityHoles(ClientLevel level, Vec3 cam, double surfaceY) {
        int count = 0;
        final double rangeSq = ENTITY_HOLE_RANGE * ENTITY_HOLE_RANGE;
        double vertMargin = ENTITY_HOLE_VERT + 4.0; // generous margin for tall mobs/boats straddling the plane
        AABB area = new AABB(cam.x - ENTITY_HOLE_RANGE, surfaceY - vertMargin, cam.z - ENTITY_HOLE_RANGE,
                cam.x + ENTITY_HOLE_RANGE, surfaceY + vertMargin, cam.z + ENTITY_HOLE_RANGE);
        for (Entity e : level.getEntities(Minecraft.getInstance().getCameraEntity(), area, e -> true)) {
            AABB b = e.getBoundingBox();
            // Vertical gap from the plane to the entity's box (0 while it straddles); skip once it clears.
            double vgap = Math.max(0.0, Math.max(surfaceY - b.maxY, b.minY - surfaceY));
            if (vgap > ENTITY_HOLE_VERT) {
                continue;
            }
            double dx = (b.minX + b.maxX) * 0.5 - cam.x;
            double dz = (b.minZ + b.maxZ) * 0.5 - cam.z;
            double dSq = dx * dx + dz * dz;
            if (dSq > rangeSq) {
                continue;
            }
            double radius = 0.5 * Math.max(b.maxX - b.minX, b.maxZ - b.minZ) + ENTITY_HOLE_MARGIN;
            count = addHole(count, dx, dz, dSq, radius, vgap);
        }

        // Sable ships and contraptions are not entities, so the query above never sees them; their
        // discs are sampled off the hulls themselves (see SableCompatibility.sampleHoles). Added after
        // the entities so that, with more discs than slots, the nearest of the two sets survive
        // together rather than a big hull crowding every mob out.
        if (SABLE) {
            final int[] held = { count };
            SableCompatibility.sampleHoles(level, surfaceY, ENTITY_HOLE_VERT, HULL_HOLE_SPACING,
                    HULL_HOLE_RADIUS, cam.x, cam.z, ENTITY_HOLE_RANGE,
                    (worldX, worldZ, radius, gap) -> {
                        double hx = worldX - cam.x;
                        double hz = worldZ - cam.z;
                        double dSq = hx * hx + hz * hz;
                        if (dSq <= rangeSq) {
                            held[0] = addHole(held[0], hx, hz, dSq, radius, gap);
                        }
                    });
            count = held[0];
        }
        return count;
    }

    // Take one disc into the buffer: a free slot while there is one, else the farthest disc held, and
    // only if this one is nearer than it. Returns the new count.
    private static int addHole(int count, double dx, double dz, double dSq, double radius, double vgap) {
        int slot;
        if (count < MAX_ENTITY_HOLES) {
            slot = count++;
        } else {
            int farthest = 0;
            for (int i = 1; i < MAX_ENTITY_HOLES; i++) {
                if (entityHoleDistSq[i] > entityHoleDistSq[farthest]) {
                    farthest = i;
                }
            }
            if (dSq >= entityHoleDistSq[farthest]) {
                return count;
            }
            slot = farthest;
        }
        entityHoleDistSq[slot] = dSq;
        entityHoleBuf[slot * 4] = (float) dx;
        entityHoleBuf[slot * 4 + 1] = (float) dz;
        entityHoleBuf[slot * 4 + 2] = (float) radius;
        entityHoleBuf[slot * 4 + 3] = (float) vgap;
        return count;
    }
}
