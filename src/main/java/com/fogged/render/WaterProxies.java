package com.fogged.render;

import com.fogged.compat.IrisCompatibility;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * The water crossing the murk's surface, added to the depth snapshot (SceneDepth) as depth-only boxes,
 * so the plane's soft edge sees a stream or a pool where it meets the surface. Called by
 * {@link FogPlaneRenderer} each frame.
 */
public final class WaterProxies {

    private WaterProxies() {}

    /** Boxes drawn last frame, for the debug overlay. */
    public static int lastBoxes;

    // Add the water crossing the surface to the depth snapshot: every column the waterline map found
    // crossing liquid in at the surface row (a stream, or standing water open to the air -- see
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
    private static final int WATER_PROXY_ROWS = 4;    // rows either side of the surface row

    static void draw(Minecraft mc, Matrix4f view, Vec3 cam, int surfaceRow) {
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
            for (int by = surfaceRow - WATER_PROXY_ROWS; by <= surfaceRow + WATER_PROXY_ROWS; by++) {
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
        lastBoxes = boxes;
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
        return com.fogged.Solidity.isSolid(state) ? -1.0F : 0.0F;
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
}
