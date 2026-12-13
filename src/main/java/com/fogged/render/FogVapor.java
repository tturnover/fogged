package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.RenderConfig;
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
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import static com.fogged.render.VaporShipSheets.*;
import static com.fogged.render.VaporWellSheets.*;
import static com.fogged.render.VaporPackPass.*;

// Cold-vapour mist over the murk's surface: stacked sheets, each kept only where a world-anchored noise
// field reaches its threshold, so they nest into terraces, mirrored both sides of the surface.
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
    static final float[] BOTH_SIDES = { 1.0F, -1.0F };
    static final float[] CLEAR_ONLY = { 1.0F };

    private FogVapor() {
    }

    /**
     * Draws at AFTER_TRANSLUCENT_BLOCKS (and AFTER_BLOCK_ENTITIES under water, LOW so the plane runs first),
     * depth-tested against live depth and SceneDepth.SCENE, writing none. Under Iris it goes through the pack
     * (never its shadow pass), Sodium changes nothing, and Distant Horizons gets a far copy from DhFarPass.
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (!RenderConfig.RENDER_PLANE.getAsBoolean() || RenderConfig.VAPOR_STRENGTH.get() <= 0.0) {
            return;
        }
        // Drawn before the water pass (water veils the mist) and after it (the mist veils water), so the layer
        // stays continuous across a shoreline without knowing where the water ends.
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
        // Same fade range the plane uses (see MurkFog#visibleReach).
        float fogFar = MurkFog.visibleReach(mc, event.getCamera(), below);

        // Monotonic clock so the boil never runs backward (see FogShaders#animTimeSeconds).
        double timeSeconds = FogShaders.animTimeSeconds();

        // The depth snapshot the plane took this frame (see SceneDepth): the streams crossing the
        // surface in it, the plane not, so the mist fades against a fall the way the surface does
        // and never against the surface it rides on.
        SceneDepth depth = SceneDepth.SCENE;

        // Raw camera-relative vertices with the view in the matrix, so the noise stays anchored to the world.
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

    static void render(Matrix4f view, Vec3 cam, double surfaceY, float relY, float fogFar,
            boolean below, double timeSeconds, SceneDepth depth) {
        boolean time = RenderConfig.DEBUG_HUD.getAsBoolean() && depth == SceneDepth.SCENE && over;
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

    static boolean over; // which copy render() is drawing this call, for the timer above

    // How a copy drawn into DH's buffers differs (see drawFar): the distances it fades in and out over,
    // how far its sheets reach, and whether it is at the coarse far scale.
    // One far copy's fades; two reused instances, set each frame (render thread only).
    static final class Far {
        private float fadeIn, fadeInEnd, fadeOut, fadeOutEnd, outer;
        private final boolean coarse;

        Far(boolean coarse) {
            this.coarse = coarse;
        }

        Far set(float fadeIn, float fadeInEnd, float fadeOut, float fadeOutEnd, float outer) {
            this.fadeIn = fadeIn;
            this.fadeInEnd = fadeInEnd;
            this.fadeOut = fadeOut;
            this.fadeOutEnd = fadeOutEnd;
            this.outer = outer;
            return this;
        }

        float fadeIn() { return fadeIn; }
        float fadeInEnd() { return fadeInEnd; }
        float fadeOut() { return fadeOut; }
        float fadeOutEnd() { return fadeOutEnd; }
        float outer() { return outer; }
        boolean coarse() { return coarse; }
    }

    static final Far FAR_FINE = new Far(false);
    static final Far FAR_COARSE = new Far(true);
    static final Far FAR_WALLS = new Far(false); // the walls' own, from where LODs begin (FarWalls.sheets)

    // The far copy's noise and pixels are this much coarser, as near-scale wisps only shimmer far off; a
    // power of two so the field still tiles.
    static final float FAR_COARSENESS = 8.0F;

    /**
     * The mist over LODs into DH's buffers, where the plane's depth hides its far side. One copy takes over
     * from the near mist at lodStart at the same scale, then hands over to a coarse one.
     */
    public static void drawFar(Minecraft mc, Vec3 cam, float handOff, float outer) {
        assert mc != null && cam != null : "far draw without a frame";
        if (RenderConfig.VAPOR_STRENGTH.get() <= 0.0) {
            return;
        }
        double surfaceY = MurkField.openSurface(mc.level);
        float bandEnd = handOff * DistantHorizonsCompatibility.HANDOFF_BAND;
        FAR_FINE.set(handOff - 0.05F, handOff, handOff, bandEnd, bandEnd);
        FAR_COARSE.set(handOff, bandEnd, MurkFog.rimStart(outer), outer, outer);
        float relY = (float) (surfaceY - cam.y);
        renderCore(RenderSystem.getModelViewStack(), cam, surfaceY, relY, outer, false,
                FogShaders.animTimeSeconds(), SceneDepth.SCENE, FAR_FINE);
        renderCore(RenderSystem.getModelViewStack(), cam, surfaceY, relY, outer, false,
                FogShaders.animTimeSeconds(), SceneDepth.SCENE, FAR_COARSE);
        float lodStart = DistantHorizonsCompatibility.lodStart();
        FAR_WALLS.set(lodStart - 0.05F, lodStart, MurkFog.rimStart(outer), outer, outer);
        renderCore(RenderSystem.getModelViewStack(), cam, surfaceY, relY, outer, false,
                FogShaders.animTimeSeconds(), SceneDepth.SCENE, FAR_WALLS);
    }

    static void renderCore(Matrix4f view, Vec3 cam, double surfaceY, float relY, float fogFar,
            boolean below, double timeSeconds, SceneDepth depth, Far far) {
        ShaderInstance shader = FogShaders.fogVapor();
        int sheets = SHEETS;
        if (shader == null || sheets <= 0) {
            return;
        }
        float va = Config.vaporColor()[3]; // overall strength multiplier
        Minecraft mc = Minecraft.getInstance();
        // With LODs past the rim the near copy stops where they can begin; see drawFar. The far copy is drawn
        // whenever the LODs are (the camera out of the murk, either side of the surface).
        boolean handsOver = far == null && DistantHorizonsCompatibility.lodsThisFrame();
        if (handsOver) {
            // Out over the band the surface eases into DH's image over, as the far copy shows through it.
            fogFar = DistantHorizonsCompatibility.farInner();
        }
        float fadeFrom = far != null ? far.fadeOut()
                : handsOver ? fogFar - DistantHorizonsCompatibility.LOD_BLEND : MurkFog.rimStart(fogFar);
        float fadeTo = far != null ? far.fadeOutEnd() : fogFar;
        float reach = far != null ? far.outer()
                : handsOver ? fogFar : Math.min(mc.options.getEffectiveRenderDistance() * 16.0F, fogFar);

        float depthValid = beginState(far, depth);
        RenderSystem.setShader(FogShaders::fogVapor);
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

        drawSheets(shader, mc, cam, relY, reach, sheets, va, far, handsOver);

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
    // Every sheet of one copy into a buffer and drawn: the open murk's, or the far walls' for their own copy,
    // then the rooms' and wells' in the near one, which run to vanilla's edge rather than the hand-off.
    private static void drawSheets(ShaderInstance shader, Minecraft mc, Vec3 cam, float relY, float reach, int sheets,
            float va, Far far, boolean handsOver) {
        assert shader != null && sheets > 0 : "sheets without a shader";
        double spacing = UNDULATION / sheets;
        // A sheet's lift off its surface from its threshold, for where the open mist runs in over a well.
        shader.safeGetUniform("SheetLift").set(0.3F, (float) (spacing * (sheets + 1)));
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        if (far == FAR_WALLS) {
            // From where the LODs begin, as DH fades its image in over vanilla's from there.
            FarWalls.sheets(bb, cam, sheets, spacing, va, far.fadeIn());
        } else {
            openSheets(bb, relY, reach, sheets, spacing, va, far);
        }
        if (handsOver) {
            // The rooms' and wells' mist stands in vanilla's world, which the LODs do not draw: it reaches
            // to that world's edge, where the far walls' takes over, not to where the LODs begin.
            BufferUploader.drawWithShader(bb.buildOrThrow());
            float edge = DistantHorizonsCompatibility.farInner();
            shader.safeGetUniform("PlaneFadeStart").set(edge - 0.05F);
            shader.safeGetUniform("PlaneFadeEnd").set(edge);
            bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        }
        if (far == null) {
            roomSheets(bb, cam, sheets, spacing, va, mc.getTimer().getGameTimeDeltaPartialTick(false));
            wellSheets(bb, cam, sheets, spacing, va);
        }
        drawOrDrop(bb);
    }

    private static void drawOrDrop(BufferBuilder bb) {
        com.mojang.blaze3d.vertex.MeshData mesh = bb.build();
        if (mesh != null) {
            BufferUploader.drawWithShader(mesh);
        }
    }

    static float beginState(Far far, SceneDepth depth) {
        assert RenderSystem.isOnRenderThread() : "vapor state off the render thread";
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
        return far == null && RenderConfig.PLANE_SOFT_OCCLUSION.getAsBoolean() && depth.depthAvailable() ? 1.0F : 0.0F;
    }

    // The vapour shader's uniforms for one copy (far null for the near one): world anchoring, the
    // baked noise, the foam map it thins on, its fade, the scene depth, and the frame's shared state.
    static void bindUniforms(ShaderInstance shader, Minecraft mc, Vec3 cam, float relY, Far far,
            float depthValid, float fadeFrom, float fadeTo) {
        assert shader != null && cam != null : "a shader and a camera are needed";
        float[] vapor = Config.vaporColor();
        // Anchored to a tile near the camera, as the plane is (NOISE_ANCHOR), so the snapped noise holds still.
        double ax = Math.rint(cam.x / FogPlaneRenderer.NOISE_ANCHOR) * FogPlaneRenderer.NOISE_ANCHOR;
        double az = Math.rint(cam.z / FogPlaneRenderer.NOISE_ANCHOR) * FogPlaneRenderer.NOISE_ANCHOR;
        shader.safeGetUniform("WorldOffset").set((float) (cam.x - ax), (float) cam.y, (float) (cam.z - az));
        shader.safeGetUniform("WispScale").set(far != null && far.coarse() ? WISP_SCALE / FAR_COARSENESS : WISP_SCALE);
        // The baked terrace field (see NoiseField): one texel per pixel instead of the noise itself.
        RenderSystem.setShaderTexture(1, NoiseField.textureId());
        PlaneUniforms.setNoiseUniforms(shader, ax, az);
        // Must match the waterline map's actual resolution (Config.waterlineCellsPerBlock) so the vapour's
        // pixel-snap grid lines up with the plane's foam grid.
        shader.safeGetUniform("PixelsPerBlock").set(far != null && far.coarse()
                ? WaterlineMap.cellsPerBlock() / FAR_COARSENESS : (float) WaterlineMap.cellsPerBlock());
        if (far != null && far.coarse()) {
            shader.safeGetUniform("NoiseValid").set(0.0F); // baked at the near scale, and a long way off
        }
        shader.safeGetUniform("FarFadeIn").set(far != null ? far.fadeIn() : 0.0F, far != null ? far.fadeInEnd() : 0.0F);
        if (far == null) {
            DistantHorizonsCompatibility.applyUniforms(shader); // LodActive, and the LOD depth for one in front
        } else {
            shader.safeGetUniform("LodActive").set(DistantHorizonsCompatibility.lodsThisFrame() ? 1.0F : 0.0F);
        }
        // Where the foam map sits and how its stored distance scales -- the same values the plane
        // passes, anchored to the same tile, or the two would disagree about where the ring is.
        shader.safeGetUniform("WaterlineOrigin").set((float) (WaterlineMap.originX() - ax),
                (float) (WaterlineMap.originZ() - az));
        shader.safeGetUniform("WaterlineSize").set((float) WaterlineMap.size());
        shader.safeGetUniform("WaterlineMaxDist").set(WaterlineMap.MAX_DIST);
        shader.safeGetUniform("FoamPixelsPerBlock").set((float) WaterlineMap.cellsPerBlock());
        shader.safeGetUniform("FoamWidth").set((float) (double) RenderConfig.FOAM_WIDTH.get());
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
    static void dissolve(Far far, boolean below, boolean handsOver, float fogFar, float sceneFogEnd) {
        float dissolveEnd = far == null && !below && sceneFogEnd > 0.0F ? Math.min(fogFar, sceneFogEnd) : fogFar;
        if (handsOver) {
            // Thinned to nothing on the way to the far copy, the two would leave a ring of clear air.
            RenderSystem.setShaderFogStart(dissolveEnd * 2.0F);
            RenderSystem.setShaderFogEnd(dissolveEnd * 3.0F);
        } else {
            RenderSystem.setShaderFogStart(MurkFog.startFor(dissolveEnd));
            RenderSystem.setShaderFogEnd(dissolveEnd);
        }
    }

    /**
     * The open murk's sheets into one buffer, each sheet's threshold in Color.r and alpha in Color.a
     * (fog_vapor.fsh). Mirrored through the surface, so the layer does not flip when the camera crosses it.
     */
    static void openSheets(BufferBuilder bb, float relY, float reach, int sheets, double spacing,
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

    static final RowCells ROW = new RowCells(); // reused per row, render thread only
    static final org.joml.Matrix4d SHIP_TO_WORLD = new org.joml.Matrix4d();
    static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_SIDES = new it.unimi.dsi.fastutil.ints.IntArrayList();
    static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_FACES = new it.unimi.dsi.fastutil.ints.IntArrayList();

    static ClearWells.Well wellCellsFor;
    static final it.unimi.dsi.fastutil.longs.LongOpenHashSet[] wellSides = {
            new it.unimi.dsi.fastutil.longs.LongOpenHashSet(), new it.unimi.dsi.fastutil.longs.LongOpenHashSet(),
            new it.unimi.dsi.fastutil.longs.LongOpenHashSet(), new it.unimi.dsi.fastutil.longs.LongOpenHashSet() };
    static final ShipRoomGeometry.SideCells WELL_CELLS = new ShipRoomGeometry.SideCells() {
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

    // A face's corners, north-west first, round as its quad is drawn.
    static final float[][] CORNERS = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };

    // One sheet's pack uniforms, reused for every sheet (render thread only).
    static final SheetUniforms SHEET = new SheetUniforms();

}
