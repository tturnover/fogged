package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.RenderConfig;
import com.fogged.Fogged;
import com.fogged.compat.DistantHorizonsCompatibility;
import com.fogged.compat.IrisCompatibility;
import com.fogged.debug.GpuTimer;

import org.joml.Matrix4f;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

// The murk laid over the finished frame as one full-screen quad that fogs each pixel by the murk on the
// line of sight to it: the world seen through an opening in the surface, all murk fog under a pack (which
// ignores vanilla's fog uniforms), and the surface's shadow beneath it, which no fog can do.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class MurkComposite {
    /** Most steps the volumetric murk takes along a line of sight. */
    public static final int MARCH_STEPS = 96;
    /** Blocks under the surface over which the murk's light dims all the way. */
    public static final float LIGHT_DEPTH = 12.0F;


    private MurkComposite() {
    }

    // Whether this frame's depth was taken before the particles were drawn (see below). Cleared by the
    // pass that consumes it, so a frame that never reaches that stage falls back to taking it itself.
    private static boolean depthTakenEarly;

    /**
     * Draws at AFTER_LEVEL, reading a scene depth copy (taken at AFTER_TRIPWIRE_BLOCKS when it can) and
     * writing none. Under Iris it draws from IrisPipelineMixin's finalize hook instead, as the whole murk
     * fog; Sodium changes nothing, and Distant Horizons LODs are left to DhFarPass, which draws the surface in DH's own pass.
     */
    @SubscribeEvent
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        assert event != null : "no event";
        // Depth taken before the particles, which write depth and would punch clear holes; not under a
        // pack (wrong buffer), nor for the volume seen from inside, where motes must be fogged by their own distance.
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS
                && !IrisCompatibility.shaderPackActive()) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != null && Config.dimensionEnabled(mc.level)
                    && !(volume(false) && MurkField.foggedView(mc.level, mc.gameRenderer.getMainCamera().getPosition()))) {
                SceneDepth.SCENE.capture();
                depthTakenEarly = SceneDepth.SCENE.depthAvailable();
            }
            return;
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || IrisCompatibility.shaderPackActive()) {
            return;
        }
        render(false);
    }

    /** Called from Iris' finalize hook while a pack is active. */
    public static void renderUnderPack() {
        render(true);
    }

    /** Whether the volumetric murk is to be drawn: asked for, and no shader pack in the way. */
    static boolean volume(boolean pack) {
        return !pack && RenderConfig.VOLUMETRIC_MURK.getAsBoolean() && FogShaders.murkComposite() != null;
    }

    // Whether the last frame's pass drew the volumetric murk. Until it has, and as soon as it fails to,
    // the fog uniforms fog the murk's inside as they always did (see FogModifier).
    private static volatile boolean volumeDrawn;

    /** Whether the volumetric murk fogs the murk's inside, so the fog uniforms must leave it be. */
    public static boolean volumeOwnsFog() {
        return volumeDrawn && volume(IrisCompatibility.shaderPackActive());
    }

    private static double lastMs; // wall time of the last pass, for the debug HUD
    public static final GpuTimer gpu = new GpuTimer();

    private static void render(boolean pack) {
        assert RenderSystem.isOnRenderThread() : "composite off the render thread";
        assert Minecraft.getInstance().getMainRenderTarget() != null : "no main target";
        boolean hud = RenderConfig.DEBUG_HUD.getAsBoolean();
        long start = System.nanoTime();
        if (hud) {
            gpu.begin();
        }
        volumeDrawn = renderPass(pack);
        if (hud) {
            gpu.end();
        }
        lastMs = (System.nanoTime() - start) / 1.0e6;
    }

    // Draws the pass; true when it drew the volumetric murk.
    private static boolean renderPass(boolean pack) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !Config.dimensionEnabled(mc.level)) {
            return false;
        }
        boolean volume = volume(pack);
        Camera camera = mc.gameRenderer.getMainCamera();
        boolean inside = MurkField.foggedView(mc.level, camera.getPosition());
        // How deep the surface's shadow on the world beneath gets, scaled by vanilla's Darkness Effect slider
        // (Game design rule 11); the shader draws it pixel by pixel.
        double slider = mc.options.darknessEffectScale().get();
        float darkness = (float) (RenderConfig.MURK_DARKNESS.get() * slider);
        if (inside && !pack && !volume && darkness <= 0.0F) {
            return false; // without a pack the vanilla fog uniforms fog the inside, and nothing is left to dim
        }
        ShaderInstance shader = FogShaders.murkComposite();
        if (shader == null) {
            return false;
        }
        // Depth from a fresh copy, never main's own attachment, which this draws into (undefined: tile
        // garbage on radeonsi); retaken before the particles where that stage fired, else here.
        if (!depthTakenEarly) {
            SceneDepth.SCENE.capture();
        }
        depthTakenEarly = false;
        if (!SceneDepth.SCENE.depthAvailable()) {
            return false;
        }
        int depth = SceneDepth.SCENE.depthTextureId();
        // The pre-water copy from the plane's stage, under a pack or for the volume (SceneDepth.OPAQUE).
        boolean opaqueValid = (pack || volume) && FogPlaneRenderer.lastDrawn() && SceneDepth.OPAQUE.depthAvailable()
                && SceneDepth.OPAQUE.depthTextureId() != 0;
        RenderSystem.enableBlend();
        // Colour blended, main's alpha left alone: this pass's alpha under the surface made the pause
        // screen's blur, which weighs by it, black with the GUI hidden.
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE);
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShaderTexture(0, depth);
        RenderSystem.setShaderTexture(1, opaqueValid ? SceneDepth.OPAQUE.depthTextureId() : depth);
        RenderSystem.setShader(FogShaders::murkComposite);
        bindUniforms(shader, mc, camera, pack, volume, inside, darkness, opaqueValid);
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        bb.addVertex(-1.0F, -1.0F, 0.0F);
        bb.addVertex(1.0F, -1.0F, 0.0F);
        bb.addVertex(1.0F, 1.0F, 0.0F);
        bb.addVertex(-1.0F, 1.0F, 0.0F);
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
        return volume;
    }

    private static final Matrix4f INV_PROJ = new Matrix4f(); // render thread scratch
    private static final Matrix4f INV_VIEW = new Matrix4f();
    private static final float[] MAGENTA = { 1.0F, 0.0F, 1.0F, 1.0F };

    // The composite's uniforms. The projection on RenderSystem is still the world's here, and the view is
    // the camera's rotation (LevelRenderer builds from its conjugate); under a pack, the matrices Iris captured.
    private static void bindUniforms(ShaderInstance shader, Minecraft mc, Camera camera, boolean pack, boolean volume,
            boolean inside, float darkness, boolean opaqueValid) {
        Matrix4f invProj = (pack ? IrisCompatibility.gbufferProjection(INV_PROJ) : INV_PROJ.set(RenderSystem.getProjectionMatrix())).invert();
        Matrix4f invView = pack ? IrisCompatibility.gbufferModelView(INV_VIEW).invert() : INV_VIEW.rotation(camera.rotation());
        float relY = (float) (MurkField.openSurface(mc.level) - camera.getPosition().y);
        float[] c = Config.planeColor();
        if (RenderConfig.DEBUG_VIEW.get() != Config.DebugView.OFF) {
            c = MAGENTA; // any debug view paints this pass magenta
        }
        float far = MurkFog.end();
        shader.safeGetUniform("OpaqueValid").set(opaqueValid ? 1.0F : 0.0F);
        shader.safeGetUniform("InvProjMat").set(invProj);
        shader.safeGetUniform("InvViewMat").set(invView);
        shader.safeGetUniform("MurkColor").set(c[0], c[1], c[2]);
        shader.safeGetUniform("MurkRange").set(MurkFog.startFor(far), far); // as FogModifier sets the vanilla fog
        shader.safeGetUniform("PlaneY").set(relY);
        shader.safeGetUniform("CameraInside").set(inside ? 1.0F : 0.0F);
        shader.safeGetUniform("FogInside").set(pack ? 1.0F : 0.0F); // without a pack vanilla fog does the inside
        shader.safeGetUniform("Darkness").set(darkness);
        shader.safeGetUniform("LodActive").set(DistantHorizonsCompatibility.lodsThisFrame() ? 1.0F : 0.0F);
        shader.safeGetUniform("SceneFog").set(FogPlaneRenderer.lastFogStart(), FogPlaneRenderer.lastFogEnd());
        // The plane's own tighter fog from inside; without a pack the plane fogs itself.
        shader.safeGetUniform("PlaneFogEnd").set(pack && FogPlaneRenderer.lastDrawn() ? MurkFog.surfaceEnd() : 0.0F);
        float reach = MurkFog.visibleReach(mc, camera, inside);
        shader.safeGetUniform("PlaneFade").set(MurkFog.rimStart(reach), reach);
        Vec3 cam = camera.getPosition();
        MurkFrame.bind(shader, cam.x, cam.y, cam.z, true); // the murk starts under sealed rooms' air
        shader.safeGetUniform("PeelDebug").set(RenderConfig.DEBUG_VIEW.get() == Config.DebugView.SHIP_PEEL ? 1.0F : 0.0F);
        shader.safeGetUniform("Volume").set(volume ? 1.0F : 0.0F);
        MurkFrame.bindAir(shader, mc.level, cam, volume);
        if (volume) {
            shader.safeGetUniform("MarchSteps").set(MARCH_STEPS);
            shader.safeGetUniform("LightDepth").set(LIGHT_DEPTH);
        }
    }

    /** Last frame's lastMs, for the debug HUD. */
    public static double lastMs() {
        return lastMs;
    }
}
