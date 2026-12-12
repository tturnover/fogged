package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.compat.DistantHorizonsCompatibility;
import com.fogged.compat.IrisCompatibility;
import com.fogged.debug.GpuTimer;

import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

// Cold-vapour ("liquid nitrogen") layer of terraced mist steps over the separation plane: stacked flat
// sheets gated by a shared world-anchored noise field, where each higher layer only appears where the
// noise is higher, so they nest into discrete noise-shaped steps. The otherwise dead-flat plane gains
// blocky terraces, faint and stacked so a grazing line of sight reads them as "overall variation far
// from the player". Pixel-snapped by the fog_vapor shader to match the plane's blocky look.
//
// The sheets hang on BOTH sides of the surface, mirrored, so the layer looks the same from above and
// below and does not flip at a crossing.
//
// Drawn at up to two stages (see onRenderLevelStage): one after the water pass so the mist veils over
// water, and one before it so water veils over the mist. Together they keep the layer continuous
// where a lake meets the shore.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class FogVapor {
    /** Stacked mist sheets over the plane. */
    public static final int SHEETS = 5;
    /** Most height the mist sheets rise off the plane, in blocks. */
    public static final double UNDULATION = 1.5;
    /** Whether the mist hangs under the plane too, mirrored. */
    public static final boolean UNDERSIDE = false;
    /** Whether a second copy of the mist draws before water, so a lake's surface lies over it. */
    public static final boolean UNDERWATER = true;


    // World-space frequency of the terrace/wisp noise. Chosen so NOISE_ANCHOR * WISP_SCALE (4096 *
    // 0.09375 = 384) is a whole number: the tileable noise wraps at that integer lattice period, so the
    // wisps repeat exactly with the anchor -> no seam.
    static final float WISP_SCALE = 0.09375F;

    // The two faces of the surface, in the order they are drawn: the clear side first (see the sheet
    // loop), then the murk's own, which vaporUnderside decides whether to draw at all.
    private static final float[] BOTH_SIDES = { 1.0F, -1.0F };
    private static final float[] CLEAR_ONLY = { 1.0F };

    private FogVapor() {
    }

    // LOW priority so that at the plane's own stage the plane has already run: two handlers on one
    // stage are otherwise ordered by registration, and the mist has to veil OVER the murk (and read
    // the depth snapshot the plane captures there), not be painted out by it.
    @SubscribeEvent(priority = EventPriority.LOW)
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (!Config.RENDER_PLANE.getAsBoolean() || Config.VAPOR_STRENGTH.get() <= 0.0) {
            return;
        }
        // The mist is drawn at up to TWO stages, and the same sheets at that.
        //
        // AFTER_TRANSLUCENT_BLOCKS is after the water pass: terrain, plane and water are all in the
        // buffers, so the mist veils over them. That copy alone floats on top of a lake.
        //
        // AFTER_BLOCK_ENTITIES is the plane's own stage, before the water pass, so water composites
        // over the mist instead and it reads as lying beneath the surface. Drawing BOTH is what makes
        // the layer continuous across a shoreline: over land the first copy shows, under a lake the
        // second, and neither has to know where the water ends.
        over = event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS;
        boolean under = event.getStage() == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES
                && UNDERWATER;
        if (!over && !under) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !Config.dimensionEnabled(mc.level)) {
            return;
        }
        if (IrisCompatibility.renderingShadowPass()) {
            return; // see FogPlaneRenderer: nothing of this mod's belongs in a pack's shadow map
        }

        Vec3 cam = event.getCamera().getPosition();
        double surfaceY = MurkField.openSurface(mc.level);
        float relY = (float) (surfaceY - cam.y);
        boolean below = cam.y < surfaceY;
        // Same fade range the plane uses (see FogPlaneRenderer#visibleReach).
        float fogFar = FogPlaneRenderer.visibleReach(mc, event.getCamera(), below);

        // Monotonic clock so the boil never runs backward (see FogShaders#animTimeSeconds).
        double timeSeconds = FogShaders.animTimeSeconds();

        // The depth snapshot the plane took this frame (see SceneDepth): the streams crossing the
        // surface in it, the plane not, so the mist fades against a fall the way the surface does
        // and never against the surface it rides on.
        SceneDepth depth = SceneDepth.SCENE;

        // Use the camera view matrix (reliable at every stage) and emit raw camera-relative vertices,
        // so the shader can world-anchor the noise via Position + WorldOffset. Baking the pose into the
        // vertices instead would leave Position in view space, making the noise swim/flicker with the
        // camera. Mirrors FogPlaneRenderer.
        render(event.getModelViewMatrix(), cam, surfaceY, relY, fogFar, below, timeSeconds, depth);
    }

    // view       : camera view matrix (raw camera-relative vertices are anchored to world in the shader)
    // cam        : camera world position
    // surfaceY   : world Y of the visible plane surface
    // relY       : surfaceY - cam.y (camera-relative plane height)
    // fogFar     : distance at which the world fades out on the visible side (== plane PlaneFadeEnd)
    // below      : camera on the fogged side of the surface
    // timeSeconds: smooth game time in seconds for the drift animation
    // depth      : the scene-depth snapshot for this copy's soft occlusion edge
    public static final GpuTimer gpu = new GpuTimer(); // the over-water copy only, for the debug HUD

    private static void render(Matrix4f view, Vec3 cam, double surfaceY, float relY, float fogFar,
            boolean below, double timeSeconds, SceneDepth depth) {
        boolean time = Config.DEBUG_HUD.getAsBoolean() && depth == SceneDepth.SCENE && over;
        if (time) {
            gpu.begin();
        }
        try {
            if (IrisCompatibility.shaderPackActive()) {
                renderThroughPack(view, cam, relY, fogFar, timeSeconds, depth);
                return;
            }
            renderCore(view, cam, surfaceY, relY, fogFar, below, timeSeconds, depth, null);
        } finally {
            if (time) {
                gpu.end();
            }
        }
    }

    private static boolean over; // which copy render() is drawing this call, for the timer above

    // How a copy drawn into DH's buffers differs (see drawFar): the distances it fades in and out over,
    // how far its sheets reach, and whether it is at the coarse far scale.
    private record Far(float fadeIn, float fadeInEnd, float fadeOut, float fadeOutEnd, float outer, boolean coarse) {
    }

    // How much coarser the far copy's noise is than the near one's, and its pixels with it. At the near
    // scale a wisp is a few pixels wide a few hundred blocks out and then under one: what reads as
    // terraces up close only shimmers. Past that the mist wants to be big slow shapes. A power of two, so
    // NOISE_ANCHOR * the scale stays a whole number and the field still tiles (see WISP_SCALE).
    private static final float FAR_COARSENESS = 8.0F;

    /**
     * The mist over LODs, into DH's buffers (see DhFarPass, which has set the matrices and leaves the
     * depth function as DH had it). The plane is already in that depth buffer, so the sheets hanging on
     * its far side are simply hidden, and only the clear side is drawn.
     *
     * <p>Two copies. The near mist cannot go past lodStart, because it would have to ask where the LODs
     * are (see the note in DistantHorizonsCompatibility), so one copy here takes over from it there at
     * the same scale, with no change for the eye to catch, and hands over in turn to the coarse one.
     */
    public static void drawFar(Minecraft mc, Vec3 cam, float lodStart, float outer) {
        if (Config.VAPOR_STRENGTH.get() <= 0.0) {
            return;
        }
        double surfaceY = MurkField.openSurface(mc.level);
        float bandEnd = lodStart * DistantHorizonsCompatibility.HANDOFF_BAND;
        Far[] copies = {
                new Far(lodStart - 0.05F, lodStart, lodStart, bandEnd, bandEnd, false),
                new Far(lodStart, bandEnd, outer * 0.8F, outer, outer, true)
        };
        for (Far far : copies) {
            renderCore(RenderSystem.getModelViewStack(), cam, surfaceY, (float) (surfaceY - cam.y), outer, false,
                    FogShaders.animTimeSeconds(), SceneDepth.SCENE, far);
        }
    }

    private static void renderCore(Matrix4f view, Vec3 cam, double surfaceY, float relY, float fogFar,
            boolean below, double timeSeconds, SceneDepth depth, Far far) {
        ShaderInstance shader = FogShaders.FOG_VAPOR;
        int sheets = SHEETS;
        if (shader == null || sheets <= 0) {
            return;
        }
        float va = Config.vaporColor()[3]; // overall strength multiplier
        Minecraft mc = Minecraft.getInstance();
        // With LODs past the rim the near copy stops where they can begin; see drawFar.
        boolean handsOver = far == null && !below && DistantHorizonsCompatibility.lodsThisFrame();
        if (handsOver) {
            fogFar = DistantHorizonsCompatibility.lodStart();
        }
        float fadeFrom = far != null ? far.fadeOut() : handsOver ? fogFar - 0.05F : fogFar * 0.8F;
        float fadeTo = far != null ? far.fadeOutEnd() : fogFar;
        float reach = far != null ? far.outer()
                : handsOver ? fogFar : Math.min(mc.options.getEffectiveRenderDistance() * 16.0F, fogFar);

        float depthValid = beginState(far, depth);
        RenderSystem.setShader(() -> shader);
        bindUniforms(shader, mc, cam, relY, far, depthValid, fadeFrom, fadeTo);
        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        dissolve(far, below, handsOver, fogFar, savedFogEnd);

        // The camera view into RenderSystem's modelview, and raw camera-relative vertices, so Position
        // stays world-anchorable in the shader (see the note at the call site).
        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.set(view);
        RenderSystem.applyModelViewMatrix();

        double spacing = UNDULATION / sheets;
        // A sheet's lift off its surface from its threshold, for where the open mist runs in over a well.
        shader.safeGetUniform("SheetLift").set(0.3F, (float) (spacing * (sheets + 1)));
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        openSheets(bb, relY, reach, sheets, spacing, va, far);
        if (far == null) {
            roomSheets(bb, cam, sheets, spacing, va, mc.getTimer().getGameTimeDeltaPartialTick(false));
            wellSheets(bb, cam, sheets, spacing, va);
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());

        mvStack.popMatrix();
        RenderSystem.applyModelViewMatrix();

        RenderSystem.setShaderFogStart(savedFogStart);
        RenderSystem.setShaderFogEnd(savedFogEnd);

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    // Blend, depth and cull for the mist, and its textures: Sampler0 the waterline map, so the mist
    // thins on the same foam ring the surface draws; Sampler3 the scene depth snapshot for the soft
    // occlusion edge. Returns DepthValid: 0 makes the shader never occlude when occlusion is off or the
    // capture this frame failed (see SceneDepth), as FogPlaneRenderer gates its own.
    private static float beginState(Far far, SceneDepth depth) {
        assert depth != null : "a depth snapshot is needed";
        RenderSystem.enableBlend();
        if (far != null) {
            // Blended colour, but DH's alpha left alone: its far fade and apply pass read that channel.
            RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA,
                    GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ZERO,
                    GlStateManager.DestFactor.ONE);
        } else {
            RenderSystem.defaultBlendFunc();
        }
        RenderSystem.enableDepthTest(); // terrain / the plane occlude the vapour
        RenderSystem.depthMask(false);  // translucent: never writes depth
        RenderSystem.disableCull();     // seen from both sides
        RenderSystem.setShaderTexture(0, WaterlineMap.textureId());
        RenderSystem.setShaderTexture(3, depth.depthTextureId());
        return far == null && Config.PLANE_SOFT_OCCLUSION.getAsBoolean() && depth.depthAvailable() ? 1.0F : 0.0F;
    }

    // The vapour shader's uniforms for one copy (far null for the near one): world anchoring, the
    // baked noise, the foam map it thins on, its fade, the scene depth, and the frame's shared state.
    private static void bindUniforms(ShaderInstance shader, Minecraft mc, Vec3 cam, float relY, Far far,
            float depthValid, float fadeFrom, float fadeTo) {
        assert shader != null && cam != null : "a shader and a camera are needed";
        float[] vapor = Config.vaporColor();
        // Anchor world coords to a tile near the camera so the floor()-snapped wisp noise stays precise
        // far from spawn instead of boiling/flickering. Same period as the plane (see NOISE_ANCHOR).
        // Round (not floor) so anchor seams fall at +/-NOISE_ANCHOR/2, not on x=0 / z=0 -- a floor
        // put a seam on spawn, so crossing 0 flipped the anchor and made the snapped noise jump.
        double ax = Math.rint(cam.x / FogPlaneRenderer.NOISE_ANCHOR) * FogPlaneRenderer.NOISE_ANCHOR;
        double az = Math.rint(cam.z / FogPlaneRenderer.NOISE_ANCHOR) * FogPlaneRenderer.NOISE_ANCHOR;
        shader.safeGetUniform("WorldOffset").set((float) (cam.x - ax), (float) cam.y, (float) (cam.z - az));
        shader.safeGetUniform("WispScale").set(far != null && far.coarse() ? WISP_SCALE / FAR_COARSENESS : WISP_SCALE);
        // The baked terrace field (see NoiseField): one texel per pixel instead of the noise itself.
        RenderSystem.setShaderTexture(1, NoiseField.textureId());
        FogPlaneRenderer.setNoiseUniforms(shader, ax, az);
        // Must match the waterline map's actual resolution (Config.waterlineCellsPerBlock) so the vapour's
        // pixel-snap grid lines up with the plane's foam grid.
        shader.safeGetUniform("PixelsPerBlock").set(far != null && far.coarse()
                ? WaterlineMap.cellsPerBlock() / FAR_COARSENESS : (float) WaterlineMap.cellsPerBlock());
        if (far != null && far.coarse()) {
            shader.safeGetUniform("NoiseValid").set(0.0F); // baked at the near scale, and a long way off
        }
        shader.safeGetUniform("FarFadeIn").set(far != null ? far.fadeIn() : 0.0F, far != null ? far.fadeInEnd() : 0.0F);
        shader.safeGetUniform("LodActive").set(DistantHorizonsCompatibility.lodsThisFrame() ? 1.0F : 0.0F);
        // Where the foam map sits and how its stored distance scales -- the same values the plane
        // passes, anchored to the same tile, or the two would disagree about where the ring is.
        shader.safeGetUniform("WaterlineOrigin").set((float) (WaterlineMap.originX() - ax),
                (float) (WaterlineMap.originZ() - az));
        shader.safeGetUniform("WaterlineSize").set((float) WaterlineMap.size());
        shader.safeGetUniform("WaterlineMaxDist").set(WaterlineMap.MAX_DIST);
        shader.safeGetUniform("FoamPixelsPerBlock").set((float) WaterlineMap.cellsPerBlock());
        shader.safeGetUniform("FoamWidth").set((float) (double) Config.FOAM_WIDTH.get());
        shader.safeGetUniform("PlaneFadeStart").set(fadeFrom);
        shader.safeGetUniform("PlaneFadeEnd").set(fadeTo);
        // Framebuffer size so the shader maps gl_FragCoord into the scene-depth snapshot.
        shader.safeGetUniform("ScreenSize").set((float) mc.getMainRenderTarget().width, (float) mc.getMainRenderTarget().height);
        shader.safeGetUniform("DepthValid").set(depthValid);
        // Overall vapour tint, shared by every sheet: Color's rgb channels are repurposed below to pack
        // per-sheet data instead (see the sheet loop), so the tint now travels as a uniform.
        shader.safeGetUniform("VaporColor").set(vapor[0], vapor[1], vapor[2]);
        MurkFrame.bind(shader, ax, 0.0, az, far == null); // in DH's buffers the peel is not this frame's
        shader.safeGetUniform("SurfaceRelY").set(relY);
        shader.safeGetUniform("DitherPixelSize").set((float) FogPlaneRenderer.DITHER_PIXEL_SIZE);
    }

    // Fade the vapour out across the visible range (the shader dissolves its alpha by FogStart/End; it
    // keeps its own vertex colour, so no fog colour is needed here). On the dry side that range is cut
    // to where the scene fog actually ends -- another fog mod may end the terrain well short of the
    // render distance, and the mist must not hang over sky past it.
    private static void dissolve(Far far, boolean below, boolean handsOver, float fogFar, float sceneFogEnd) {
        float dissolveEnd = far == null && !below && sceneFogEnd > 0.0F ? Math.min(fogFar, sceneFogEnd) : fogFar;
        if (handsOver) {
            // Thinned to nothing on the way to the far copy, the two would leave a ring of clear air.
            RenderSystem.setShaderFogStart(dissolveEnd * 2.0F);
            RenderSystem.setShaderFogEnd(dissolveEnd * 3.0F);
        } else {
            RenderSystem.setShaderFogStart(dissolveEnd * 0.25F);
            RenderSystem.setShaderFogEnd(dissolveEnd);
        }
    }

    /**
     * The open murk's sheets into bb: equally spaced flat planes from just over the surface up to the
     * configured height, each a single big quad that the shader keeps only where the noise field reaches
     * its rising threshold, so the planes nest into terraced steps.
     *
     * <p>All of them go into one buffer, drawn in one call. Each still needs its own StepThreshold, a
     * per-vertex value: rather than a vertex attribute of its own, it rides in Color.r (0..1, plenty for
     * a smoothstep with a 0.12-wide band) and the sheet's alpha in Color.a; Color.g says whose a sheet
     * is (0 here). See fog_vapor.fsh for the unpacking.
     *
     * <p>Every sheet is emitted twice by default, mirrored through the surface: the mist clings to both
     * faces of the plane rather than only the one the camera happens to be on. It used to follow the
     * camera, which flipped the whole layer across the surface at the instant of a crossing -- the one
     * moment both sides are in view at once. The hidden side is hidden by the plane's own depth.
     */
    private static void openSheets(BufferBuilder bb, float relY, float reach, int sheets, double spacing,
            float va, Far far) {
        assert sheets > 0 && reach > 0.0F : "sheets to lay out";
        for (float face : far == null && UNDERSIDE ? BOTH_SIDES : CLEAR_ONLY) {
            float side = face;
            for (int i = 0; i < sheets; i++) {
                // Bottom plane carries most of the alpha (so the mist reads up close, face-on); higher
                // planes fall off fast so grazing overlaps at distance don't pile into a solid wall.
                float baseA = va * 0.5F * (float) Math.pow(0.55, i);
                if (far != null && UNDERWATER) {
                    // The near copy is drawn at two stages, so it lies twice over. The far one is drawn
                    // once, and this is the same density without a second screen of noise.
                    baseA = 1.0F - (1.0F - baseA) * (1.0F - baseA);
                }
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                float y = relY + side * (float) (0.3 + (i + 1) * spacing);
                bb.addVertex(-reach, y, -reach).setUv(0.0F, 0.0F).setColor(threshold, 0.0F, 0.0F, baseA);
                bb.addVertex(-reach, y, reach).setUv(0.0F, 0.0F).setColor(threshold, 0.0F, 0.0F, baseA);
                bb.addVertex(reach, y, reach).setUv(0.0F, 0.0F).setColor(threshold, 0.0F, 0.0F, baseA);
                bb.addVertex(reach, y, -reach).setUv(0.0F, 0.0F).setColor(threshold, 0.0F, 0.0F, baseA);
            }
        }
    }

    // The mist over the murk's surface inside every body of air near the player (RoomSurfaces), and in
    // every ship room's air (ShipRooms): the same stacked sheets at the same heights off their surface
    // as the open murk's, so a moonpool's mist stands as high as the mist outside it. Over each face a
    // sheet is left out where it would be up in the roof.
    // Color.g says whose a sheet is: 0 the open murk's, 1 a room's in the world, 0.8 a ship room's lying
    // over its surface, 0.6 one standing off a side of it (ShipRooms.sides) -- the shader leaves a room's
    // in the room air it cuts the open surface's mist out of, and a ship room's in the ship's own air.
    // Each carries, as the surface's own faces do (fog_plane.fsh, localEdgeDist), its place in its
    // block in its UV and which of its edges meet a wall in Color.b, and the shader thins it to those
    // edges on the block's own pixel grid: where it meets the room's walls, whichever way it is seen.
    private static void roomSheets(BufferBuilder bb, Vec3 cam, int sheets, double spacing, float va, float partial) {
        Minecraft mc = Minecraft.getInstance();
        for (RoomSurfaces.Surface surface : RoomSurfaces.surfaces(mc.level)) {
            double line = surface.y();
            it.unimi.dsi.fastutil.ints.IntArrayList faces = surface.faces();
            it.unimi.dsi.fastutil.ints.IntArrayList ceilings = surface.ceilings();
            for (int i = 0; i < sheets; i++) {
                float a = va * 0.5F * (float) Math.pow(0.55, i);
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                double wy = line + 0.3 + (i + 1) * spacing;
                float y = (float) (wy - cam.y);
                for (int f = 0, k = 0; f < faces.size(); f += 3, k++) {
                    if (wy > ceilings.getInt(k) - 0.02) {
                        continue;
                    }
                    float x0 = (float) (faces.getInt(f) - cam.x);
                    float z0 = (float) (faces.getInt(f + 1) - cam.z);
                    float bits = faces.getInt(f + 2) / 255.0F;
                    for (float[] c : CORNERS) {
                        bb.addVertex(x0 + c[0], y, z0 + c[1]).setUv(c[0], c[1]).setColor(threshold, 1.0F, bits, a);
                    }
                }
            }
        }
        double surfaceY = MurkField.openSurface(mc.level);
        org.joml.Vector3d w = new org.joml.Vector3d();
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            if (ship.faces().isEmpty() && ship.sides().isEmpty()) {
                continue;
            }
            org.joml.Matrix4d toWorld = ShipRooms.toWorld(mc.level, ship, partial);
            if (toWorld == null) {
                continue;
            }
            // Each sheet of the mist is the surface lifted by its height off it, step and all: over a
            // lower face it stops that far short of the side, over an upper face it runs that far out
            // past the step's top, and standing off the side that far back into the air it climbs from
            // the lower face's sheet to the upper one's -- so the three meet edge to edge instead of
            // running through each other. (ShipRooms.steps marks where the faces and sides meet.)
            it.unimi.dsi.fastutil.ints.IntArrayList sides = ShipRooms.submergedSides(ship.sides(), toWorld, surfaceY);
            shipSideSheets(bb, cam, ship, toWorld, sides, sheets, spacing, va, w);
            shipFaceSheets(bb, cam, ship, toWorld, ShipRooms.submerged(ship.faces(), toWorld, surfaceY),
                    sheets, spacing, va, w);
        }
    }

    // A ship's sides, per direction (north, east, south west) as cells: all of them, or only the feet of
    // steps (bit 512).
    private static it.unimi.dsi.fastutil.longs.LongOpenHashSet[] sideSets(ShipRooms.Ship ship, boolean feetOnly) {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet[] sets = new it.unimi.dsi.fastutil.longs.LongOpenHashSet[4];
        for (int k = 0; k < 4; k++) {
            sets[k] = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        }
        it.unimi.dsi.fastutil.ints.IntArrayList all = ship.sides();
        for (int f = 0; f < all.size(); f += 5) {
            if (!feetOnly || (all.getInt(f + 4) & 512) != 0) {
                sets[all.getInt(f + 3)].add(net.minecraft.core.BlockPos.asLong(all.getInt(f), all.getInt(f + 1), all.getInt(f + 2)));
            }
        }
        return sets;
    }

    // How many of a ship room's cells run on from `cell` towards `way` (not counting it), 15 at most.
    private static int airRun(ShipRooms.Ship ship, long cell, net.minecraft.core.Direction way) {
        int n = 0;
        long at = net.minecraft.core.BlockPos.offset(cell, way);
        for (; n < 15 && ship.cells().contains(at); n++) {
            at = net.minecraft.core.BlockPos.offset(at, way);
        }
        return n;
    }

    // A ship room's cells and sides on one row, as ShipRooms.sideEnds asks after them.
    private static ShipRooms.SideCells sideCells(ShipRooms.Ship ship, it.unimi.dsi.fastutil.longs.LongOpenHashSet[] has, int row) {
        return new ShipRooms.SideCells() {
            public boolean inside(int cx, int cz) {
                return ship.cells().contains(net.minecraft.core.BlockPos.asLong(cx, row, cz));
            }

            public boolean side(int cx, int cz, int cd) {
                return has[cd].contains(net.minecraft.core.BlockPos.asLong(cx, row, cz));
            }
        };
    }

    // A ship room's standing sheets, off its submerged sides.
    private static void shipSideSheets(BufferBuilder bb, Vec3 cam, ShipRooms.Ship ship, org.joml.Matrix4d toWorld,
            it.unimi.dsi.fastutil.ints.IntArrayList sides, int sheets, double spacing, float va, org.joml.Vector3d w) {
        // Which sides there are, for where each sheet's ends meet its neighbours' (ShipRooms.sideEnds).
        it.unimi.dsi.fastutil.longs.LongOpenHashSet[] has = sideSets(ship, false);
        double[] span = new double[2];
        // Standing sheets, drawn as the fog falling down over the step (fog_vapor.fsh), and lighter than
        // the lying ones: from the room they are seen face-on, through all of them at once. Each runs
        // round the corners to meet the next side's, so none is thinned to its ends (bits 0).
        for (int f = 0; f < sides.size(); f += 5) {
            int x = sides.getInt(f), sy = sides.getInt(f + 1), z = sides.getInt(f + 2), d = sides.getInt(f + 3);
            int sideBits = sides.getInt(f + 4);
            float bits = 0.0F;
            ShipRooms.SideCells around = sideCells(ship, has, sy);
            // How far the air runs back from the side, and up over it, a step's height at most.
            int depth = 1 + airRun(ship, net.minecraft.core.BlockPos.asLong(x, sy, z), ShipRooms.SIDES[d].getOpposite());
            int top = sy + 1 + airRun(ship, net.minecraft.core.BlockPos.asLong(x, sy, z), net.minecraft.core.Direction.UP);
            for (int i = 0; i < sheets; i++) {
                double out = 0.3 + (i + 1) * spacing;
                if (out > depth - 0.02) {
                    break;
                }
                double v0 = (sideBits & 512) != 0 ? px(out) : 0.0;
                // Under a step's top (256) it stops as far below the top as it stands off the side, as the
                // lying sheet over the step stops as far back from the edge as it is lifted: the stack ends on
                // a slope down over the edge, the mist falling over it.
                double v1 = Math.min((sideBits & 256) != 0 ? 1.0 - px(out) : 1.0, top - sy - 0.02);
                if (v1 - v0 < pixel()) {
                    continue; // thinner than a pixel: a sliver off the grid
                }
                float a = va * 0.3F * (float) Math.pow(0.55, i);
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                ShipRooms.sideEnds(x, z, d, out, around, span);
                if (span[1] - span[0] < 0.02) {
                    continue; // in a corner, under the sheets round it
                }
                for (float[] c : CORNERS) {
                    double v = c[1] == 0.0F ? v0 : v1;
                    double u = c[0] == 0.0F ? span[0] : span[1];
                    ShipRooms.sideCorner(x, sy, z, d, u, 0.5, out, w);
                    w.y = sy + v;
                    toWorld.transformPosition(w);
                    // UV x: its row times 64, then where along its line, one on so it never goes under 0.
                    bb.addVertex((float) (w.x - cam.x), (float) (w.y - cam.y), (float) (w.z - cam.z))
                            .setUv((sy & 3) * 64 + (ShipRooms.sideAlong(x, z, d) & 31) + 1.0F + (float) u, (float) (1.0 - v))
                            .setColor(threshold, 0.6F, bits, a); // its place on the ship's grid (fog_vapor.fsh)
                }
            }
        }
    }

    // A ship room's lying sheets, over its submerged faces.
    private static void shipFaceSheets(BufferBuilder bb, Vec3 cam, ShipRooms.Ship ship, org.joml.Matrix4d toWorld,
            it.unimi.dsi.fastutil.ints.IntArrayList faces, int sheets, double spacing, float va, org.joml.Vector3d w) {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet[] feet = sideSets(ship, true);
        net.minecraft.core.Direction[] dirs = ShipRooms.SIDES;
        for (int f = 0; f < faces.size(); f += 4) {
            int x = faces.getInt(f), fy = faces.getInt(f + 1), z = faces.getInt(f + 2);
            int faceBits = faces.getInt(f + 3);
            float bits = (faceBits & 255) / 255.0F;
            long cell = net.minecraft.core.BlockPos.asLong(x, fy, z);
            int top = fy + 1 + airRun(ship, cell, net.minecraft.core.Direction.UP);
            for (int i = 0; i < sheets; i++) {
                double lift = 0.3 + (i + 1) * spacing;
                double py = fy + lift;
                if (py > top - 0.02) {
                    break;
                }
                // How far in from each edge (north, east, south, west) the sheet keeps: short of a
                // step's foot this face or the next one along runs into, out past a step's top.
                double[] in = new double[4];
                for (int k = 0; k < 4; k++) {
                    if ((faceBits & (256 << k)) != 0) {
                        in[k] = px(lift); // back from the step's top by its lift (the slope over the edge)
                        continue;
                    }
                    long ahead = cell;
                    for (int n = 0; n < 2; n++) {
                        if (feet[k].contains(ahead)) {
                            in[k] = Math.max(0.0, px(lift - n));
                            break;
                        }
                        ahead = net.minecraft.core.BlockPos.offset(ahead, dirs[k]);
                        if (!ship.cells().contains(ahead)) {
                            break;
                        }
                    }
                }
                double x0 = in[3], x1 = 1.0 - in[1], z0 = in[0], z1 = 1.0 - in[2];
                if (x1 - x0 < pixel() || z1 - z0 < pixel()) {
                    continue;
                }
                float a = va * 0.5F * (float) Math.pow(0.55, i);
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                double[][] corners = { {x0, z0}, {x0, z1}, {x1, z1}, {x1, z0} };
                for (double[] c : corners) {
                    // In doubles: the plot is tens of millions of blocks out (see FogPlaneRenderer.shipFaces).
                    toWorld.transformPosition(x + c[0], py, z + c[1], w);
                    // 0.75: a ship's lying sheet. UV: its block on the ship's grid (x, z mod 4096) times 8,
                    // and 4 on, plus its place in the block -- so the shader lays the mist out on the
                    // ship's blocks, turned with it (fog_vapor.fsh).
                    bb.addVertex((float) (w.x - cam.x), (float) (w.y - cam.y), (float) (w.z - cam.z))
                            .setUv((float) ((x & 4095) * 8 + 4 + c[0]), (float) ((z & 4095) * 8 + 4 + c[1]))
                            .setColor(threshold, 0.75F, bits, a);
                }
            }
        }
    }

    // The mist in the wells fog_clearing blocks hold open (ClearWells), drawn as a ship room's is: lying
    // over the well's floor, kept as far short of its sides as it is lifted, and standing that far off
    // its sides, from that far up the floor to that far over the open surface, where the open mist runs
    // that far in over the well to meet it (fog_vapor.fsh).
    private static void wellSheets(BufferBuilder bb, Vec3 cam, int sheets, double spacing, float va) {
        double surface = ClearWells.surface();
        org.joml.Vector3d w = new org.joml.Vector3d();
        double[] span = new double[2];
        double[] runs = new double[64];
        for (ClearWells.Well well : ClearWells.wells()) {
            int fy = well.floor();
            boolean floored = fy > cam.y - 4096.0;
            for (int i = 0; i < sheets; i++) {
                double lift = 0.3 + (i + 1) * spacing;
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                if (floored && fy + lift < surface) {
                    wellFloorSheet(bb, cam, well, fy, lift, threshold, va * 0.5F * (float) Math.pow(0.55, i));
                }
                // Standing off the sides, each up to what it rises to: the open surface or a shallower floor.
                double v0 = floored ? fy + lift : surface - 4096.0;
                wellSideSheet(bb, cam, well, surface, v0, lift, threshold, va * 0.3F * (float) Math.pow(0.55, i),
                        w, span, runs);
            }
        }
    }

    // One of a well's lying sheets, `lift` over its floor at `fy`: over each block of floor (rim) and
    // the strips between.
    private static void wellFloorSheet(BufferBuilder bb, Vec3 cam, ClearWells.Well well, int fy, double lift,
            float threshold, float a) {
        float y = (float) (fy + lift - cam.y);
        it.unimi.dsi.fastutil.ints.IntArrayList rim = well.rim();
        for (int f = 0; f < rim.size(); f += 7) {
            // How far in from each edge (north, east, south, west): short of a side by the lift,
            // less the blocks of floor between it and the side.
            double[] in = new double[4];
            for (int k = 0; k < 4; k++) {
                int ahead = rim.getInt(f + 2 + k);
                // Where the floor drops to a deeper one, back from the edge by the lift: with the
                // deeper floor's sheets stopping as far under it as they stand off its side, the
                // stack ends on a slope down over the edge.
                in[k] = px(ahead < 0 ? Math.min(lift, 0.98) : Math.max(0.0, lift - ahead));
            }
            double x0 = in[3], x1 = 1.0 - in[1], z0 = in[0], z1 = 1.0 - in[2];
            if (x1 - x0 < pixel() || z1 - z0 < pixel()) {
                continue;
            }
            float bits = (rim.getInt(f + 6) & 255) / 255.0F;
            float bx = (float) (rim.getInt(f) - cam.x), bz = (float) (rim.getInt(f + 1) - cam.z);
            double[][] corners = { {x0, z0}, {x0, z1}, {x1, z1}, {x1, z0} };
            for (double[] c : corners) {
                bb.addVertex(bx + (float) c[0], y, bz + (float) c[1]).setUv((float) c[0], (float) c[1])
                        .setColor(threshold, 0.8F, bits, a);
            }
        }
        it.unimi.dsi.fastutil.ints.IntArrayList strips = well.strips();
        for (int f = 0; f < strips.size(); f += 3) {
            float x0 = (float) (strips.getInt(f) - cam.x), x1 = (float) (strips.getInt(f + 1) - cam.x);
            float z0 = (float) (strips.getInt(f + 2) - cam.z);
            bb.addVertex(x0, y, z0).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
            bb.addVertex(x0, y, z0 + 1.0F).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
            bb.addVertex(x1, y, z0 + 1.0F).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
            bb.addVertex(x1, y, z0).setUv(0.5F, 0.5F).setColor(threshold, 0.8F, 0.0F, a);
        }
    }

    // One of a well's standing sheets, `lift` off its sides, from `v0` up; w, span and runs are scratch.
    private static void wellSideSheet(BufferBuilder bb, Vec3 cam, ClearWells.Well well, double surface, double v0,
            double lift, float threshold, float a, org.joml.Vector3d w, double[] span, double[] runs) {
        it.unimi.dsi.fastutil.ints.IntArrayList sides = well.sides();
        for (int f = 0; f < sides.size(); f += 4) {
            int x = sides.getInt(f), z = sides.getInt(f + 1), d = sides.getInt(f + 2), to = sides.getInt(f + 3);
            // As far under what it rises to as it stands off the side (the slope over the edge).
            double v1 = (to == ClearWells.OPEN ? surface : Math.min(to, surface)) - px(lift);
            if (v1 - v0 < pixel()) {
                continue;
            }
            float bits = 0.0F;
            ShipRooms.sideEnds(x, z, d, lift, wellCells(well), span);
            if (span[1] - span[0] < 0.02) {
                continue; // in a corner, under the sheets round it
            }
            // Only where the murk stands behind its side: not across a room's or a pocket's air.
            net.minecraft.core.Direction n = ShipRooms.SIDES[d];
            int count = MurkSurfaces.murkRuns(x + n.getStepX(), z + n.getStepZ(), v0, v1, runs);
            for (int r = 0; r < count; r++) {
                if (runs[2 * r + 1] - runs[2 * r] < pixel()) {
                    continue;
                }
                for (float[] c : CORNERS) {
                    double v = c[1] == 0.0F ? runs[2 * r] : runs[2 * r + 1];
                    ShipRooms.sideCorner(x, 0, z, d, c[0] == 0.0F ? span[0] : span[1], 0.5, lift, w);
                    bb.addVertex((float) (w.x - cam.x), (float) (v - cam.y), (float) (w.z - cam.z))
                            // UV: blocks down from its top (the roll over the edge), and how far down it.
                            .setUv((float) (v1 - v), (float) ((v1 - v) / (v1 - v0))).setColor(threshold, 0.65F, bits, a); // a well's: on the world's grid
                }
            }
        }
    }

    // The columns round a well's sides, for where its standing sheets meet at the corners: open where a
    // well holds a floor, and the sides from its list, looked up by column and side.
    private static ShipRooms.SideCells wellCells(ClearWells.Well well) {
        if (wellCellsFor != well) {
            wellCellsFor = well;
            for (int k = 0; k < 4; k++) {
                wellSides[k].clear();
            }
            for (int f = 0; f < well.sides().size(); f += 4) {
                wellSides[well.sides().getInt(f + 2)].add(net.minecraft.core.BlockPos.asLong(
                        well.sides().getInt(f), 0, well.sides().getInt(f + 1)));
            }
        }
        return WELL_CELLS;
    }

    private static ClearWells.Well wellCellsFor;
    private static final it.unimi.dsi.fastutil.longs.LongOpenHashSet[] wellSides = {
            new it.unimi.dsi.fastutil.longs.LongOpenHashSet(), new it.unimi.dsi.fastutil.longs.LongOpenHashSet(),
            new it.unimi.dsi.fastutil.longs.LongOpenHashSet(), new it.unimi.dsi.fastutil.longs.LongOpenHashSet() };
    private static final ShipRooms.SideCells WELL_CELLS = new ShipRooms.SideCells() {
        public boolean inside(int x, int z) {
            // Open to the sheet: a well's column no higher than the floor it stands on. A shallower floor's
            // column is a step it stands off, not room to run on into.
            int f = ClearWells.floorAt(x, z);
            return f != Integer.MIN_VALUE && f <= wellCellsFor.floor();
        }

        public boolean side(int x, int z, int d) {
            return wellSides[d].contains(net.minecraft.core.BlockPos.asLong(x, 0, z));
        }
    };

    // The mist's pixel (the foam map's cell): where a sheet is cut short of an edge the cut is snapped to
    // it, so no sheet ends partway into a pixel or shows as a sliver thinner than one.
    private static double pixel() {
        return 1.0 / Math.max(1, WaterlineMap.cellsPerBlock());
    }

    private static double px(double v) {
        return Math.round(v / pixel()) * pixel();
    }

    // A face's corners, north-west first, round as its quad is drawn.
    private static final float[][] CORNERS = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };

    // The mist under an Iris shader pack, through the pack's replacement for vanilla's position_color
    // shader -- lit and fogged by the pack, and carrying this mod's spliced-in code (IrisShaderPatcher;
    // IrisCompatibility for the draw). The pack's program owns the colour, so the vertex colour is the
    // plain vapour tint; the noise terraces, the chunky texture, the two fades and the sheet's alpha
    // are folded into one coverage in the spliced code and come out as a Bayer discard, since a pack's
    // program cannot be handed an alpha. That also means the sheets cannot be batched: the per-sheet
    // threshold and alpha that ride in Color for fog_vapor.fsh would tint the mist here, so they go as
    // uniforms, one draw per sheet. Never writes depth, like the core path. The foam thinning is left
    // out: it reads the waterline map, which this program does not have.
    private static void renderThroughPack(Matrix4f view, Vec3 cam, float relY, float fogFar, double timeSeconds,
            SceneDepth depth) {
        float[] vapor = Config.vaporColor();
        float va = vapor[3];
        int sheets = SHEETS;
        double undulation = UNDULATION;
        if (sheets <= 0) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        float reach = Math.min(mc.options.getEffectiveRenderDistance() * 16.0F, fogFar);

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.set(view);
        RenderSystem.applyModelViewMatrix();

        double ax = Math.rint(cam.x / FogPlaneRenderer.NOISE_ANCHOR) * FogPlaneRenderer.NOISE_ANCHOR;
        double az = Math.rint(cam.z / FogPlaneRenderer.NOISE_ANCHOR) * FogPlaneRenderer.NOISE_ANCHOR;
        // The clock the fallback evaluation runs at: the texture's own, so the seam is invisible.
        float time = NoiseField.valid() ? NoiseField.time() : (float) timeSeconds;
        float depthValid = Config.PLANE_SOFT_OCCLUSION.getAsBoolean() && depth.depthAvailable() ? 1.0F : 0.0F;
        int depthTex = depth.depthTextureId();

        double spacing = undulation / sheets;
        for (float face : UNDERSIDE ? BOTH_SIDES : CLEAR_ONLY) {
            float side = face;
            for (int i = 0; i < sheets; i++) {
                float baseA = va * 0.5F * (float) Math.pow(0.55, i);
                float threshold = (i + 1.0F) / (sheets + 1.0F);
                float y = relY + side * (float) (0.3 + (i + 1) * spacing);
                BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                bb.addVertex(-reach, y, -reach).setColor(vapor[0], vapor[1], vapor[2], 1.0F);
                bb.addVertex(-reach, y, reach).setColor(vapor[0], vapor[1], vapor[2], 1.0F);
                bb.addVertex(reach, y, reach).setColor(vapor[0], vapor[1], vapor[2], 1.0F);
                bb.addVertex(reach, y, -reach).setColor(vapor[0], vapor[1], vapor[2], 1.0F);
                IrisCompatibility.draw(bb.buildOrThrow(), RenderSystem.getShader(), false,
                        program -> packUniforms(program, cam, ax, az, fogFar, time, threshold, baseA, depthValid, depthTex));
            }
        }

        mvStack.popMatrix();
        RenderSystem.applyModelViewMatrix();

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    // The uniforms this mod's code spliced into the pack's program reads for one sheet of mist.
    private static void packUniforms(int program, Vec3 cam, double ax, double az, float fogFar, float time,
        float threshold, float baseA, float depthValid, int depthTex) {
        float worldX = (float) (cam.x - ax);
        float worldZ = (float) (cam.z - az);
        float pixelSize = FogPlaneRenderer.DITHER_PIXEL_SIZE;
        float pixelsPerBlock = WaterlineMap.cellsPerBlock();
        IrisCompatibility.uniform1f(program, "fogged_PixelSize", pixelSize);
        IrisCompatibility.uniform3f(program, "fogged_WorldOffset", worldX, (float) cam.y, worldZ);
        IrisCompatibility.uniform1f(program, "fogged_Time", time);
        IrisCompatibility.uniform2f(program, "fogged_Fade", fogFar * 0.8F, fogFar);
        IrisCompatibility.uniform4f(program, "fogged_Vapor", threshold, baseA, WISP_SCALE, pixelsPerBlock);
        IrisCompatibility.sampler(program, "fogged_Noise", NoiseField.textureId(), 2);
        IrisCompatibility.uniform4f(program, "fogged_NoiseInfo", (float) (NoiseField.originX() - ax),
                (float) (NoiseField.originZ() - az), NoiseField.valid() ? NoiseField.cells() : 0.0F,
                NoiseField.cellsPerBlock());
        // The same dissolve range the core path sets as the shader fog.
        IrisCompatibility.uniform2f(program, "fogged_VaporFog", fogFar * 0.25F, fogFar);
        IrisCompatibility.uniform1f(program, "fogged_DepthValid", depthValid);
        IrisCompatibility.sampler(program, "fogged_SceneDepth", depthTex, 0);
        IrisCompatibility.sampler(program, "fogged_Waterline", WaterlineMap.textureId(), 1);
        IrisCompatibility.uniform4f(program, "fogged_WaterlineInfo", (float) (WaterlineMap.originX() - ax),
                (float) (WaterlineMap.originZ() - az), (float) WaterlineMap.size(), WaterlineMap.MAX_DIST);
        MurkFrame.bindToPack(program, ax, az, true);
    }
}
