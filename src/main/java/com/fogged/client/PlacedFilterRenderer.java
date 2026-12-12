package com.fogged.client;

import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.Fogged;
import com.fogged.compat.IrisCompatibility;
import com.fogged.compat.SableClientCompat;
import com.fogged.murk.FilterPollution;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import it.unimi.dsi.fastutil.longs.Long2FloatMap;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;

import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import net.neoforged.neoforge.event.level.ChunkEvent;

/**
 * Tints a placed polluted filter toward grime by its wear, by drawing the block again over itself pulled
 * forward by polygon offset. Which blocks and how worn come from FilterPollution.PlacedTint.
 */
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class PlacedFilterRenderer {

    private static final boolean SABLE = net.neoforged.fml.ModList.get().isLoaded("sable");

    /** How far from the camera a placed filter is shaded, in blocks. */
    private static final double RANGE = 96.0;

    private static final RenderType TINT = RenderType.create("fogged_placed_filter",
            DefaultVertexFormat.BLOCK, VertexFormat.Mode.QUADS, 4096, true, false,
            RenderType.CompositeState.builder()
                    .setLightmapState(RenderStateShard.LIGHTMAP)
                    .setShaderState(RenderStateShard.RENDERTYPE_CUTOUT_SHADER)
                    .setTextureState(RenderStateShard.BLOCK_SHEET)
                    .setLayeringState(RenderStateShard.POLYGON_OFFSET_LAYERING)
                    .createCompositeState(true));

    private static ClientLevel shownFor;

    // With the block entities, before water and the translucent pass: a filter under a lake is shaded
    // and then covered by the water like the block itself.
    @SubscribeEvent
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level != shownFor) {
            FilterPollution.clearClientTint(); // another world: what was told of the last one is gone
            shownFor = level;
        }
        if (level == null || FilterPollution.clientTint().isEmpty() || IrisCompatibility.renderingShadowPass()) {
            return;
        }
        Vec3 cam = event.getCamera().getPosition();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        int grime = AirConfig.filterPollutionColor();
        BlockRenderDispatcher blocks = mc.getBlockRenderer();
        RandomSource random = RANDOM;
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();

        // As AirtightDebugRenderer: the view onto RenderSystem's modelview, camera-relative positions.
        Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.set(event.getModelViewMatrix());
        RenderSystem.applyModelViewMatrix();
        VertexConsumer out = buffers.getBuffer(TINT);
        PoseStack pose = POSE;
        BlockPos.MutableBlockPos pos = POS;
        Matrix4f poseMatrix = pose.last().pose();
        for (Long2ObjectMap.Entry<Long2FloatOpenHashMap> chunk : FilterPollution.clientTint().long2ObjectEntrySet()) {
            for (Long2FloatMap.Entry e : chunk.getValue().long2FloatEntrySet()) {
                pos.set(e.getLongKey());
                BlockState state = level.getBlockState(pos);
                if (state.getRenderShape() != RenderShape.MODEL) {
                    continue;
                }
                Matrix4d m = place(level, pos, cam, partial);
                if (m == null) {
                    continue;
                }
                // White when clean, all the way to the grime colour clogged, as in an intake.
                float t = e.getFloatValue();
                int r = (int) (255 + (((grime >> 16) & 0xFF) - 255) * t);
                int g = (int) (255 + (((grime >> 8) & 0xFF) - 255) * t);
                int b = (int) (255 + ((grime & 0xFF) - 255) * t);
                poseMatrix.set(m);
                net.minecraft.client.renderer.block.ModelBlockRenderer model = blocks.getModelRenderer();
                model.tesselateBlock(level, blocks.getBlockModel(state), state, pos, pose,
                        TINTED.set(out, r, g, b), true, random, state.getSeed(pos), OverlayTexture.NO_OVERLAY,
                        ModelData.EMPTY, null);
            }
        }
        buffers.endBatch(TINT);
        view.popMatrix();
        RenderSystem.applyModelViewMatrix();
    }

    // The camera-relative place of the filter at pos, on a Sable ship where the ship has it this frame;
    // null past RANGE. Fills PLACE.
    private static Matrix4d place(ClientLevel level, BlockPos pos, Vec3 cam, float partial) {
        Matrix4d m = PLACE.translation(-cam.x, -cam.y, -cam.z);
        Matrix4d ship = SABLE ? SableClientCompat.plotToWorld(level, pos, partial, SHIP) : null;
        if (ship != null) {
            m.mul(ship);
        }
        m.translate(pos.getX(), pos.getY(), pos.getZ());
        double dx = m.m30(), dy = m.m31(), dz = m.m32();
        return dx * dx + dy * dy + dz * dz > RANGE * RANGE ? null : m;
    }

    // Unloaded on the client: the server sends it again with the chunk.
    @SubscribeEvent
    static void onChunkUnload(ChunkEvent.Unload event) {
        if (event.getLevel().isClientSide()) {
            net.minecraft.world.level.ChunkPos chunk = event.getChunk().getPos();
            FilterPollution.forgetClientChunk(chunk.toLong());
        }
    }

    @SubscribeEvent
    static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        FilterPollution.clearClientTint();
        shownFor = null;
    }

    // Render thread scratch, reused for every filter drawn.
    private static final RandomSource RANDOM = RandomSource.create();
    private static final PoseStack POSE = new PoseStack();
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    private static final Matrix4d PLACE = new Matrix4d();
    private static final Matrix4d SHIP = new Matrix4d();
    private static final Tinted TINTED = new Tinted();

    /** Passes vertices on with their colour multiplied by a tint. */
    private static final class Tinted implements VertexConsumer {
        private VertexConsumer out;
        private int r, g, b;

        Tinted set(VertexConsumer out, int r, int g, int b) {
            this.out = out;
            this.r = r;
            this.g = g;
            this.b = b;
            return this;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            out.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            out.setColor(red * r / 255, green * g / 255, blue * b / 255, alpha);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            out.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            out.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            out.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            out.setNormal(x, y, z);
            return this;
        }
    }

    private PlacedFilterRenderer() {}
}
