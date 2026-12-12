package com.fogged.render;

import com.fogged.Config;
import com.fogged.RenderConfig;
import com.fogged.compat.IrisCompatibility;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.phys.Vec3;
import static com.fogged.render.VaporShipSheets.*;
import static com.fogged.render.VaporWellSheets.*;
import static com.fogged.render.FogVapor.*;

/** The vapour drawn through a shader pack's program, with its uniforms set for Iris. */
final class VaporPackPass {
    private VaporPackPass() {
    }

    // The mist under a shader pack, through the pack's program with our code spliced in. The pack owns colour
    // and takes no alpha, so each sheet is its own draw with threshold and alpha as uniforms.
    static void renderThroughPack(Matrix4f view, Vec3 cam, float relY, float fogFar, double timeSeconds,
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
        float depthValid = RenderConfig.PLANE_SOFT_OCCLUSION.getAsBoolean() && depth.depthAvailable() ? 1.0F : 0.0F;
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
                        SHEET.set(cam, ax, az, fogFar, time, threshold, baseA, depthValid, depthTex));
            }
        }

        mvStack.popMatrix();
        RenderSystem.applyModelViewMatrix();

        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    static final class SheetUniforms implements IrisCompatibility.Uniforms {
        private Vec3 cam;
        private double ax, az;
        private float fogFar, time, threshold, baseA, depthValid;
        private int depthTex;

        SheetUniforms set(Vec3 cam, double ax, double az, float fogFar, float time, float threshold, float baseA,
                float depthValid, int depthTex) {
            this.cam = cam;
            this.ax = ax;
            this.az = az;
            this.fogFar = fogFar;
            this.time = time;
            this.threshold = threshold;
            this.baseA = baseA;
            this.depthValid = depthValid;
            this.depthTex = depthTex;
            return this;
        }

        @Override
        public void set(int program) {
            packUniforms(program, cam, ax, az, fogFar, time, threshold, baseA, depthValid, depthTex);
        }
    }

    // The uniforms this mod's code spliced into the pack's program reads for one sheet of mist.
    static void packUniforms(int program, Vec3 cam, double ax, double az, float fogFar, float time,
        float threshold, float baseA, float depthValid, int depthTex) {
        float worldX = (float) (cam.x - ax);
        float worldZ = (float) (cam.z - az);
        float pixelSize = FogPlaneRenderer.DITHER_PIXEL_SIZE;
        float pixelsPerBlock = WaterlineMap.cellsPerBlock();
        IrisCompatibility.uniform1f(program, "fogged_PixelSize", pixelSize);
        IrisCompatibility.uniform3f(program, "fogged_WorldOffset", worldX, (float) cam.y, worldZ);
        IrisCompatibility.uniform1f(program, "fogged_Time", time);
        IrisCompatibility.uniform2f(program, "fogged_Fade", MurkFog.rimStart(fogFar), fogFar);
        IrisCompatibility.uniform4f(program, "fogged_Vapor", threshold, baseA, WISP_SCALE, pixelsPerBlock);
        IrisCompatibility.sampler(program, "fogged_Noise", NoiseField.textureId(), 2);
        IrisCompatibility.uniform4f(program, "fogged_NoiseInfo", (float) (NoiseField.originX() - ax),
                (float) (NoiseField.originZ() - az), NoiseField.valid() ? NoiseField.cells() : 0.0F,
                NoiseField.cellsPerBlock());
        // The same dissolve range the core path sets as the shader fog.
        IrisCompatibility.uniform2f(program, "fogged_VaporFog", MurkFog.startFor(fogFar), fogFar);
        IrisCompatibility.uniform1f(program, "fogged_DepthValid", depthValid);
        IrisCompatibility.sampler(program, "fogged_SceneDepth", depthTex, 0);
        IrisCompatibility.sampler(program, "fogged_Waterline", WaterlineMap.textureId(), 1);
        IrisCompatibility.uniform4f(program, "fogged_WaterlineInfo", (float) (WaterlineMap.originX() - ax),
                (float) (WaterlineMap.originZ() - az), (float) WaterlineMap.size(), WaterlineMap.MAX_DIST);
        MurkFrame.bindToPack(program, ax, az, true);
    }

}
