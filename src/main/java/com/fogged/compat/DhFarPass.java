package com.fogged.compat;


import com.fogged.Config;
import com.fogged.CompatConfig;
import com.fogged.RenderConfig;
import com.fogged.Fogged;
import com.fogged.render.FogPlaneRenderer;
import com.fogged.render.FogVapor;

import java.nio.ByteBuffer;

import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeFogRenderEvent;
import com.seibel.distanthorizons.api.methods.events.abstractEvents.DhApiBeforeRenderEvent;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiCancelableEventParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

// The murk past the render distance, drawn inside Distant Horizons' own pass; every DH type in the mod
// is confined here, untouched unless DH is installed (DistantHorizonsCompatibility).
public final class DhFarPass {

    // DH's API 7.1 is mod version 3.3.0, the first to say which way its depth runs. Older than that the
    // depth is read wrong, so the mod behaves as if DH were not here.
    private static final int MIN_API_MAJOR = 7;
    private static final int MIN_API_MINOR = 1;

    // How far past the render distance the quad stays solid before the far pass takes over: vanilla paints
    // over the far pass, so wherever its chunks reach the quad must hide them.
    private static final float HANDOFF_MARGIN = 32.0F;

    // How far under the quad's edge the far pass starts. The two compute that radius from separately
    // interpolated positions, so meeting exactly would leave pixels that belong to neither.
    private static final float HANDOFF_OVERLAP = 1.0F;

    // DH's terrain shader starts LODs this far past its near clip plane, unless it is in LOD-only mode.
    private static final float LOD_CLIP_PADDING = 16.0F;
    // Taken off that, so the quad has handed over before the first LOD fragment can appear.
    private static final float LOD_START_MARGIN = 2.0F;

    // Our copy of LOD depth, taken before the plane writes DH's: a plain blit in DH's own format, keeping
    // reverse Z's precision, which SceneDepth's fixed-point copy would lose out here.
    private static int depthTex;
    private static int depthFbo;
    private static int depthW;
    private static int depthH;

    // Framebuffers of ours, only ever bound long enough to touch DH's textures from outside its pass.
    private static int clearFbo;
    private static int maskFbo;
    private static int maskReturnFbo;
    private static boolean lodsCleared;

    private static boolean failed;

    private DhFarPass() {
    }

    static void register() {
        if (!apiSupported()) {
            Fogged.LOGGER.warn("Fogged: Distant Horizons {} is too old for the murk to reach its LODs (it needs 3.3.0 "
                    + "or newer); the plane stops at the render distance", DhApi.getModVersion());
            return;
        }
        DhApi.events.bind(DhApiBeforeRenderEvent.class, new BeforeRender());
        DhApi.events.bind(DhApiBeforeFogRenderEvent.class, new BeforeFog());
    }

    private static boolean apiSupported() {
        int major = DhApi.getApiMajorVersion();
        return major > MIN_API_MAJOR || (major == MIN_API_MAJOR && DhApi.getApiMinorVersion() >= MIN_API_MINOR);
    }

    /** Whether anything of ours belongs in DH's pass this frame. */
    private static boolean running(Minecraft mc) {
        return !failed && mc.level != null && CompatConfig.DISTANT_HORIZONS.getAsBoolean()
                && Config.dimensionEnabled(mc.level)
                // A pack replaces DH's framebuffer with its own gbuffers, and none of this mod's shaders
                // may draw there (see IrisCompatibility). DH stays as it would be without the mod.
                && !IrisCompatibility.shaderPackActive();
    }

    // Whether the LODs are hidden: the camera in the murk as the fog has it. From clear air, above the
    // surface or in a clearing or room under it, they are drawn with the far surface and walls among them.
    private static boolean inMurk(Minecraft mc, Camera camera) {
        return com.fogged.render.AirtightView.viewInMurk(mc.level, camera.getPosition());
    }

    private static void fail(String what, Throwable e) {
        failed = true;
        Fogged.LOGGER.warn("Fogged: could not {} Distant Horizons; the plane stops at the render distance", what, e);
    }

    // In the murk every LOD would be fogged out, so DH's pass is cancelled and the murk-coloured background
    // shows; DH's textures are cleared too, or its later vanilla-fade pass fades the last LODs drawn.
    private static final class BeforeRender extends DhApiBeforeRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<DhApiRenderParam> event) {
            assert event != null : "no event";
            Minecraft mc = Minecraft.getInstance();
            try {
                if (running(mc)) {
                    publishReach();
                }
                if (!running(mc) || !inMurk(mc, mc.gameRenderer.getMainCamera())) {
                    lodsCleared = false;
                    return;
                }
                if (lodsCleared || clearLodTextures()) {
                    lodsCleared = true;
                    event.cancelEvent();
                }
            } catch (RuntimeException | LinkageError e) {
                fail("hide the LODs of", e);
            }
        }
    }

    /**
     * Draws the surface, its walls round every cut (FarWalls) and the mist at DhApiBeforeFogRenderEvent, after
     * DH's opaque terrain and water, testing and writing DH's own depth (reverse Z, its matrices), so DH's
     * fog, fade and apply pass carry them like LODs. From clear air on either side of the surface; not under
     * Iris, whose gbuffers replace DH's framebuffer; Sodium changes nothing.
     */
    private static final class BeforeFog extends DhApiBeforeFogRenderEvent {
        @Override
        public void beforeRender(DhApiCancelableEventParam<EventParam> event) {
            assert event != null : "no event";
            assert RenderSystem.isOnRenderThread() : "DH pass off the render thread";
            Minecraft mc = Minecraft.getInstance();
            try {
                if (drawsHere(mc)) {
                    draw(mc, event.value.getRenderParam());
                }
            } catch (RuntimeException | LinkageError e) {
                fail("draw the plane into", e);
            }
        }
    }

    private static boolean drawsHere(Minecraft mc) {
        return running(mc) && !inMurk(mc, mc.gameRenderer.getMainCamera()) && RenderConfig.RENDER_PLANE.getAsBoolean()
                && DhApi.Delayed.renderProxy.getRenderingApi() == EDhApiRenderingApi.OPEN_GL;
    }

    // The LODs' reach, so the murk's shape is kept that far out (MurkFog.shapeReach).
    private static void publishReach() {
        com.seibel.distanthorizons.api.interfaces.config.client.IDhApiGraphicsConfig graphics = DhApi.Delayed.configs.graphics();
        Integer chunks = graphics.chunkRenderDistance().getValue();
        DistantHorizonsCompatibility.publishReach(chunks == null || chunks <= 0 ? 0.0F : chunks * 16.0F);
    }

    private static void draw(Minecraft mc, DhApiRenderParam param) {
        IDhApiRenderProxy proxy = DhApi.Delayed.renderProxy;
        com.seibel.distanthorizons.api.interfaces.config.client.IDhApiGraphicsConfig graphics = DhApi.Delayed.configs.graphics();
        Integer chunks = graphics.chunkRenderDistance().getValue();
        if (chunks == null || chunks <= 0) {
            return;
        }
        RenderTarget main = mc.getMainRenderTarget();
        snapshotDepth(main.width, main.height);

        Camera camera = mc.gameRenderer.getMainCamera();
        Vec3 cam = camera.getPosition();
        Matrix4f view = joml(param.dhModelViewMatrix, VIEW);
        Matrix4f proj = joml(param.dhProjectionMatrix, PROJ);

        float reach = com.fogged.render.MurkFog.visibleReach(mc, camera, false);
        float inner = reach + HANDOFF_MARGIN;
        float outer = chunks * 16.0F;
        float lodStart = param.nearClipPlane + LOD_CLIP_PADDING - LOD_START_MARGIN;
        DhApiResult<Integer> color = proxy.getDhColorTextureGlId();
        if (!color.success || color.payload == null || color.payload <= 0) {
            return;
        }
        DistantHorizonsCompatibility.publish(depthTex, color.payload, proxy.getDepthDirection().farDepth, lodStart, inner, new Matrix4f(proj).mul(view).invert());

        GlState saved = GlState.enter(proj, view);
        try {
            // The surface and mist from where the near quad starts easing into them, short of vanilla's edge;
            // the walls from where LODs begin, as DH fades its image in over vanilla's from there.
            float handOff = inner - DistantHorizonsCompatibility.LOD_BLEND;
            FogPlaneRenderer.drawFar(mc, cam, handOff - HANDOFF_OVERLAP, outer);
            com.fogged.render.FarWalls.drawFar(mc, cam, lodStart - HANDOFF_OVERLAP, outer);
            FogVapor.drawFar(mc, cam, handOff, outer);
        } finally {
            saved.leave();
        }
    }

    // What Blaze3D's draw path assumes about a pass it was not told of, set to DH's matrices and put back
    // as DH left it; the VAO first, as BufferUploader remembers the last buffer it bound.
    private static final GlState STATE = new GlState();

    private static final class GlState {
        private int vao;
        private int program;
        private int depthFunc;
        private int blendSrc;
        private int blendDst;
        private int blendSrcAlpha;
        private int blendDstAlpha;
        private boolean blend;
        private boolean cull;
        private final Matrix4f proj = new Matrix4f();
        private VertexSorting sorting;

        // One state, reused: the far pass runs once a frame, on the render thread.
        static GlState enter(Matrix4f proj, Matrix4f view) {
            assert proj != null && view != null : "enter without matrices";
            assert RenderSystem.isOnRenderThread() : "GL state off the render thread";
            GlState g = STATE;
            g.vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            g.program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            g.depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
            g.blendSrc = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
            g.blendDst = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
            g.blendSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
            g.blendDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
            g.blend = GL11.glIsEnabled(GL11.GL_BLEND);
            g.cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
            BufferUploader.invalidate();
            g.proj.set(RenderSystem.getProjectionMatrix());
            g.sorting = RenderSystem.getVertexSorting();
            RenderSystem.setProjectionMatrix(proj, VertexSorting.DISTANCE_TO_ORIGIN);
            Matrix4fStack mvStack = RenderSystem.getModelViewStack();
            mvStack.pushMatrix();
            mvStack.set(view);
            RenderSystem.applyModelViewMatrix();
            return g;
        }

        void leave() {
            assert RenderSystem.isOnRenderThread() : "GL state off the render thread";
            assert proj != null : "leave without the saved projection";
            Matrix4fStack mvStack = RenderSystem.getModelViewStack();
            mvStack.popMatrix();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(proj, sorting);
            BufferUploader.invalidate();
            GL30.glBindVertexArray(vao);
            GL20.glUseProgram(program);
            RenderSystem.depthFunc(depthFunc);
            RenderSystem.depthMask(true);
            GlStateManager._blendFuncSeparate(blendSrc, blendDst, blendSrcAlpha, blendDstAlpha);
            if (blend) {
                RenderSystem.enableBlend();
            } else {
                RenderSystem.disableBlend();
            }
            if (cull) {
                RenderSystem.enableCull();
            } else {
                RenderSystem.disableCull();
            }
            RenderSystem.activeTexture(GL30.GL_TEXTURE0);
        }
    }

    /**
     * Aims the next draw at DH's colour alpha under vanilla's depth, false with no such texture: DH's
     * vanilla fade skips alpha 0, so the quad stamps 0 there, or DH fades it into the LOD ocean as a disc.
     */
    public static boolean beginFadeMask(int mainDepthTexture) {
        assert mainDepthTexture >= 0 : "depth texture " + mainDepthTexture;
        DhApiResult<Integer> color = DhApi.Delayed.renderProxy.getDhColorTextureGlId();
        if (!color.success || color.payload == null || color.payload <= 0 || mainDepthTexture == 0) {
            return false;
        }
        maskReturnFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (maskFbo == 0) {
            maskFbo = GlStateManager.glGenFramebuffers();
        }
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, maskFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, color.payload, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, mainDepthTexture, 0);
        RenderSystem.disableBlend();
        RenderSystem.depthMask(false);
        RenderSystem.colorMask(false, false, false, true);
        return true;
    }

    public static void endFadeMask() {
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.depthMask(true);
        // Let go of vanilla's depth texture: it is reallocated on a resize, and this would hold it.
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, 0, 0);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, maskReturnFbo);
    }

    private static final Matrix4f VIEW = new Matrix4f(); // render thread scratch for draw
    private static final Matrix4f PROJ = new Matrix4f();

    // DH's matrices are row-major fields; JOML's constructor takes columns.
    private static Matrix4f joml(DhApiMat4f m, Matrix4f out) {
        return out.set(
                m.m00, m.m10, m.m20, m.m30,
                m.m01, m.m11, m.m21, m.m31,
                m.m02, m.m12, m.m22, m.m32,
                m.m03, m.m13, m.m23, m.m33);
    }

    private static void snapshotDepth(int w, int h) {
        assert w > 0 && h > 0 : "depth " + w + "x" + h;
        assert RenderSystem.isOnRenderThread() : "depth snapshot off the render thread";
        int source = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (depthTex == 0 || w != depthW || h != depthH) {
            allocateDepth(w, h);
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, source);
        }
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, source);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, depthFbo);
        GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, source);
    }

    private static void allocateDepth(int w, int h) {
        assert w > 0 && h > 0 : "depth " + w + "x" + h;
        assert RenderSystem.isOnRenderThread() : "depth texture off the render thread";
        if (depthTex != 0) {
            GlStateManager._deleteTexture(depthTex);
            GlStateManager._glDeleteFramebuffers(depthFbo);
        }
        depthTex = GlStateManager._genTexture();
        GlStateManager._bindTexture(depthTex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_DEPTH_COMPONENT32F, w, h, 0, GL11.GL_DEPTH_COMPONENT,
                GL11.GL_FLOAT, (ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL30.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL30.GL_CLAMP_TO_EDGE);
        depthFbo = GlStateManager.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, depthFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTex, 0);
        GL11.glDrawBuffer(GL11.GL_NONE);
        GL11.glReadBuffer(GL11.GL_NONE);
        depthW = w;
        depthH = h;
    }

    // Returns false when DH has no textures yet, in which case there is nothing for the fade to read
    // either, and LODs are left to draw this frame rather than cancelled over a texture we never saw.
    private static boolean clearLodTextures() {
        assert RenderSystem.isOnRenderThread() : "LOD clear off the render thread";
        IDhApiRenderProxy proxy = DhApi.Delayed.renderProxy;
        DhApiResult<Integer> color = proxy.getDhColorTextureGlId();
        DhApiResult<Integer> depth = proxy.getDhDepthTextureGlId();
        if (!color.success || !depth.success || color.payload == null || depth.payload == null
                || color.payload <= 0 || depth.payload <= 0) {
            return false;
        }
        int bound = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (clearFbo == 0) {
            clearFbo = GlStateManager.glGenFramebuffers();
        }
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, clearFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, color.payload, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depth.payload, 0);
        float[] murk = Config.planeColor();
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.depthMask(true);
        GL11.glClearColor(murk[0], murk[1], murk[2], 0.0F);
        GL11.glClearDepth(proxy.getDepthDirection().farDepth);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glClearDepth(1.0); // vanilla sets its clear colour before every clear, but not this
        if (scissor) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
        }
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, bound);
        return true;
    }
}
