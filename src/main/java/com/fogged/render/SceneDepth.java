package com.fogged.render;

import com.fogged.Fogged;
import com.fogged.compat.IrisCompatibility;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;

// A per-frame copy of the scene depth from whichever framebuffer is bound for drawing (Fabulous and other
// renderers move it off main), taken before the plane, which writes depth, so the plane and vapour can
// soft-fade at what hides them. Copied by a shader, as a blit fails when another mod changes the depth format.
public final class SceneDepth {

    public static final SceneDepth SCENE = new SceneDepth();
    // The same moment's copy without streams, for MurkComposite: what lies behind a pixel of water.
    public static final SceneDepth OPAQUE = new SceneDepth();

    private TextureTarget copy;
    private int w;
    private int h;

    // Whether the last capture actually produced usable depth data. FogPlaneRenderer/FogVapor mirror
    // this into a shader uniform so soft occlusion degrades to "never occlude" instead of sampling
    // garbage when it's false, rather than the mod rendering incorrectly or spamming GL errors forever.
    private boolean depthAvailable = true;
    private static boolean loggedFailure = false;

    // Framebuffer the last capture read from (0 = the default framebuffer), so the capture can rebind
    // what it found rather than forcing main back into place.
    private int sourceFbo;

    private SceneDepth() {
    }

    // Depth texture of the framebuffer currently bound for drawing, or 0 if it has none we can sample
    // (no depth attachment at all, or a renderbuffer -- renderbuffers cannot be bound as a texture).
    private int boundDepthTexture() {
        sourceFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        if (sourceFbo == 0) {
            return 0; // the default framebuffer's depth is never a texture we can sample
        }
        int type = GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT, GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (type != GL11.GL_TEXTURE) {
            return 0; // no depth attachment, or a renderbuffer (which cannot be bound as a texture)
        }
        return GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT, GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
    }

    public boolean depthAvailable() {
        return depthAvailable;
    }

    // Copy the current depth buffer into this snapshot's own target. Must be called on the render thread.
    public void capture() {
        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        int mw = main.width;
        int mh = main.height;
        boolean resized = copy == null || mw != w || mh != h;
        if (resized) {
            if (copy != null) {
                copy.destroyBuffers();
            }
            copy = new TextureTarget(mw, mh, true, false);
            copy.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            w = mw;
            h = mh;
            depthAvailable = true; // retry after every resize, in case a prior failure was transient
        }
        // Prefer the bound target's own depth; fall back to main's only when it has none to sample.
        int depthTex = boundDepthTexture();
        if (depthTex == 0) {
            depthTex = main.getDepthTextureId();
        }
        if (depthTex == 0) {
            depthAvailable = false;
            logFailureOnce("no framebuffer in the pipeline exposes a sampleable depth texture");
            return;
        }
        // Under a pack Iris turns off writes for shaders not its own, so the depth_copy draw does nothing;
        // the pack's gbuffer carries main's depth, copied the fixed-function way, which converts formats.
        if (IrisCompatibility.shaderPackActive()) {
            copyFixedFunction(depthTex, mw, mh, resized);
            return;
        }
        ShaderInstance shader = FogShaders.depthCopy();
        if (shader == null) {
            depthAvailable = false; // shader not loaded/compiled yet; nothing to draw with this frame
            return;
        }
        copyWithShader(shader, depthTex, mw, mh);
        // Checked once per resize, as glGetError forces a driver sync, a hitch every frame.
        if (resized) {
            int err = GL11.glGetError();
            if (err != GL11.GL_NO_ERROR) {
                depthAvailable = false;
                logFailureOnce("GL error " + err + " while copying scene depth");
            }
        }
    }

    // Depth only into copy, every fragment, culling off (the quad is back-facing and terrain leaves culling
    // on); then back to whatever was bound, not main, so another renderer's target is kept.
    private void copyWithShader(ShaderInstance shader, int depthTex, int mw, int mh) {
        assert shader != null && copy != null : "copy without a shader or target";
        assert mw > 0 && mh > 0 : "main target " + mw + "x" + mh;
        copy.bindWrite(true);
        RenderSystem.colorMask(false, false, false, false);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_ALWAYS);
        RenderSystem.disableCull();
        RenderSystem.setShaderTexture(0, depthTex);
        RenderSystem.setShader(FogShaders::depthCopy);
        Tesselator tess = Tesselator.getInstance();
        BufferBuilder bb = tess.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        bb.addVertex(-1.0F, -1.0F, 0.0F);
        bb.addVertex(-1.0F, 1.0F, 0.0F);
        bb.addVertex(1.0F, 1.0F, 0.0F);
        bb.addVertex(1.0F, -1.0F, 0.0F);
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.depthFunc(GL11.GL_LEQUAL); // vanilla default
        RenderSystem.enableCull();
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, sourceFbo);
        GlStateManager._viewport(0, 0, mw, mh);
    }

    private void copyFixedFunction(int depthTex, int mw, int mh, boolean resized) {
        assert copy != null : "copy without a target";
        assert mw > 0 && mh > 0 : "main target " + mw + "x" + mh;
        // A pack rendering at a scaled resolution has a smaller depth than main; the shaders map
        // gl_FragCoord against the main size, so a copy of that would be read at the wrong scale.
        GlStateManager._bindTexture(depthTex);
        int sw = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int sh = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        if (sw != mw || sh != mh) {
            depthAvailable = false;
            logFailureOnce("the shader pack renders the world at a different resolution than the screen");
            return;
        }
        int readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sourceFbo);
        GlStateManager._bindTexture(copy.getDepthTextureId());
        GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 0, 0, mw, mh);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
        if (resized) {
            int err = GL11.glGetError();
            if (err != GL11.GL_NO_ERROR) {
                depthAvailable = false;
                logFailureOnce("GL error " + err + " while copying the shader pack's scene depth");
            }
        }
    }

    // Binds this snapshot's target, depth-tested and colour off, so more depth can be laid in after the
    // capture (WaterProxies#draw); false with no usable snapshot. endOverlay puts back what was bound.
    public boolean beginOverlay() {
        assert RenderSystem.isOnRenderThread() : "overlay off the render thread";
        if (!depthAvailable || copy == null) {
            return false;
        }
        overlayFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, copy.frameBufferId);
        GlStateManager._viewport(0, 0, w, h);
        RenderSystem.colorMask(false, false, false, false);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        return true;
    }

    private int overlayFbo;

    public void endOverlay() {
        RenderSystem.colorMask(true, true, true, true);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, overlayFbo);
        GlStateManager._viewport(0, 0, w, h);
    }

    /** The snapshot's own framebuffer, for a draw that must be rebound to it after a shader's apply(). */
    public int frameBufferId() {
        return copy == null ? 0 : copy.frameBufferId;
    }

    public int depthTextureId() {
        return copy == null ? 0 : copy.getDepthTextureId();
    }

    private static void logFailureOnce(String reason) {
        if (loggedFailure) {
            return;
        }
        loggedFailure = true;
        Fogged.LOGGER.warn("Fogged: scene-depth capture unavailable ({}) -- the fog plane/vapour will "
                + "render without soft occlusion edges against terrain. This usually means another "
                + "installed mod has changed how the main render target's depth buffer works.", reason);
    }
}
