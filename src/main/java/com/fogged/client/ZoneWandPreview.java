package com.fogged.client;

import com.fogged.Fogged;
import com.fogged.item.ZoneWandItem;
import com.fogged.registry.ModDataComponents;
import com.fogged.zone.Clearings;
import com.fogged.zone.MurkZone;
import com.fogged.zone.MurkZones;
import com.fogged.zone.ZoneDraft;
import com.fogged.zone.ZoneShape;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import java.util.OptionalDouble;

import org.joml.Matrix4f;
import org.joml.Matrix4fStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * While the zone wand ({@link ZoneWandItem}) is held: the zone being drawn (its points, and its edge
 * laid on the murk, or on the ground where that is higher), and the edges of every zone already near, so you can see what you are adding to.
 * Saved zones are white, the world's own clearings yellow, zones held by a block grey; a zone that holds
 * the murk down also shows its floor, fainter.
 */
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class ZoneWandPreview {

    private ZoneWandPreview() {}

    private static final int DRAFT = 0xFF40E0D0;
    private static final int SAVED = 0xFFF0F0F0;
    private static final int CLEARING = 0xFFE0C040;
    private static final int OWNED = 0xFF909090;
    /** How far about the player zones are shown, in blocks. */
    private static final int REACH = 256;

    private static final RenderType LINES = RenderType.create("fogged_zone_wand_lines",
            DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 1 << 14, false, false,
            RenderType.CompositeState.builder()
                    .setShaderState(RenderStateShard.RENDERTYPE_LINES_SHADER)
                    .setLineState(new RenderStateShard.LineStateShard(OptionalDouble.of(2.0)))
                    .setLayeringState(RenderStateShard.VIEW_OFFSET_Z_LAYERING)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setCullState(RenderStateShard.NO_CULL)
                    .setDepthTestState(RenderStateShard.NO_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .createCompositeState(false));

    private static ItemStack heldWand(LocalPlayer player) {
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack stack = player.getItemInHand(hand);
            if (stack.getItem() instanceof ZoneWandItem) {
                return stack;
            }
        }
        return null;
    }

    // After the level and the murk at that stage, so the lines sit over the murk.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) {
            return;
        }
        ItemStack wand = heldWand(player);
        if (wand == null) {
            return;
        }
        ZoneDraft draft = wand.getOrDefault(ModDataComponents.ZONE_DRAFT.get(), ZoneDraft.EMPTY);

        // As AirtightDebugRenderer: the view on RenderSystem's modelview, camera-relative positions.
        Vec3 cam = event.getCamera().getPosition();
        Matrix4fStack view = RenderSystem.getModelViewStack();
        view.pushMatrix();
        view.set(event.getModelViewMatrix());
        RenderSystem.applyModelViewMatrix();
        Matrix4f m = new Matrix4f().translation((float) -cam.x, (float) -cam.y, (float) -cam.z);
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer lines = buffers.getBuffer(LINES);
        Ground ground = new Ground(level, com.fogged.murk.MurkField.openSurface(level) + 0.1);

        int px = Mth.floor(player.getX()), pz = Mth.floor(player.getZ());
        for (MurkZone z : MurkZones.near(level, px - REACH, pz - REACH, px + REACH, pz + REACH)) {
            int argb = z.id() == Clearings.ID ? CLEARING : z.id() == MurkZone.OWNED ? OWNED : SAVED;
            outline(lines, m, z.shape(), ground, null, argb);
            if (!z.clear()) {
                outline(lines, m, z.shape(), ground, (double) z.floor(), argb & 0x60FFFFFF);
            }
        }

        ZoneShape shape = draft.shape();
        if (shape != null) {
            outline(lines, m, shape, ground, null, DRAFT);
            if (!draft.clear()) {
                outline(lines, m, shape, ground, (double) draft.floor(), DRAFT & 0x80FFFFFF);
            }
            long prev = 0;
            boolean first = true;
            for (long p : draft.points()) {
                post(lines, m, p, DRAFT);
                if (!first) {
                    segment(lines, m, BlockPos.getX(prev) + 0.5F, BlockPos.getY(prev) + 1.5F, BlockPos.getZ(prev) + 0.5F,
                            BlockPos.getX(p) + 0.5F, BlockPos.getY(p) + 1.5F, BlockPos.getZ(p) + 0.5F, DRAFT & 0x80FFFFFF);
                }
                prev = p;
                first = false;
            }
        }

        buffers.endBatch(LINES);
        view.popMatrix();
        RenderSystem.applyModelViewMatrix();
    }

    // Where an edge is drawn at a column: on the open murk's surface, where the cut will show, or on the
    // ground where that stands above it (or where the chunk is not loaded, at the surface).
    private record Ground(ClientLevel level, double surface) {
        double at(double x, double z) {
            int bx = Mth.floor(x), bz = Mth.floor(z);
            if (!level.hasChunk(bx >> 4, bz >> 4)) {
                return surface;
            }
            return Math.max(surface, level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz) + 0.05);
        }
    }

    // A shape's edge, as a ring of points x,z; each laid on the ground, or all at height `y`.
    private static void outline(VertexConsumer vc, Matrix4f m, ZoneShape shape, Ground ground, Double y, int argb) {
        assert vc != null && m != null && shape != null : "outline of nothing";
        assert ground != null : "outline without ground";
        switch (shape) {
            case ZoneShape.Circle c -> ring(vc, m, c.x() + 0.5, c.z() + 0.5, c.radius(), ground, y, argb);
            case ZoneShape.Box b -> {
                double x0 = b.minX(), z0 = b.minZ(), x1 = b.maxX() + 1.0, z1 = b.maxZ() + 1.0;
                path(vc, m, new double[] { x0, x1, x1, x0, x0 }, new double[] { z0, z0, z1, z1, z0 }, ground, y, argb);
            }
            case ZoneShape.Spline s -> {
                double[] lx = s.lineX(), lz = s.lineZ();
                int n = lx.length;
                double r = s.radius();
                double[] ax = new double[n], az = new double[n], bx = new double[n], bz = new double[n];
                for (int i = 0; i < n; i++) {
                    int i0 = Math.max(0, i - 1), i1 = Math.min(n - 1, i + 1);
                    double dx = lx[i1] - lx[i0], dz = lz[i1] - lz[i0];
                    double len = Math.max(1.0E-6, Math.hypot(dx, dz));
                    double nx = -dz / len * r, nz = dx / len * r;
                    ax[i] = lx[i] + 0.5 + nx;
                    az[i] = lz[i] + 0.5 + nz;
                    bx[i] = lx[i] + 0.5 - nx;
                    bz[i] = lz[i] + 0.5 - nz;
                }
                path(vc, m, ax, az, ground, y, argb);
                path(vc, m, bx, bz, ground, y, argb);
                // Round ends, as the zone is.
                ring(vc, m, lx[0] + 0.5, lz[0] + 0.5, r, ground, y, argb);
                ring(vc, m, lx[n - 1] + 0.5, lz[n - 1] + 0.5, r, ground, y, argb);
            }
        }
    }

    private static void ring(VertexConsumer vc, Matrix4f m, double cx, double cz, double r, Ground ground, Double y, int argb) {
        int n = Mth.clamp((int) (r * 2.0), 16, 128);
        double[] xs = new double[n + 1], zs = new double[n + 1];
        for (int i = 0; i <= n; i++) {
            double a = i * Math.PI * 2.0 / n;
            xs[i] = cx + Math.cos(a) * r;
            zs[i] = cz + Math.sin(a) * r;
        }
        path(vc, m, xs, zs, ground, y, argb);
    }

    // A polyline, broken into pieces of at most a block so it follows the ground.
    private static void path(VertexConsumer vc, Matrix4f m, double[] xs, double[] zs, Ground ground, Double y, int argb) {
        assert vc != null && m != null && ground != null : "path without a buffer";
        assert xs.length == zs.length : "path xs and zs differ";
        for (int i = 0; i + 1 < xs.length; i++) {
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(xs[i + 1] - xs[i], zs[i + 1] - zs[i])));
            double x0 = xs[i], z0 = zs[i];
            double y0 = y != null ? y : ground.at(x0, z0);
            for (int k = 1; k <= steps; k++) {
                double t = (double) k / steps;
                double x1 = Mth.lerp(t, xs[i], xs[i + 1]), z1 = Mth.lerp(t, zs[i], zs[i + 1]);
                double y1 = y != null ? y : ground.at(x1, z1);
                segment(vc, m, (float) x0, (float) y0, (float) z0, (float) x1, (float) y1, (float) z1, argb);
                x0 = x1;
                z0 = z1;
                y0 = y1;
            }
        }
    }

    // A clicked point: a post standing on the block.
    private static void post(VertexConsumer vc, Matrix4f m, long p, int argb) {
        float x = BlockPos.getX(p) + 0.5F, y = BlockPos.getY(p) + 1.0F, z = BlockPos.getZ(p) + 0.5F;
        segment(vc, m, x, y, z, x, y + 2.0F, z, argb);
        segment(vc, m, x - 0.3F, y + 0.02F, z, x + 0.3F, y + 0.02F, z, argb);
        segment(vc, m, x, y + 0.02F, z - 0.3F, x, y + 0.02F, z + 0.3F, argb);
    }

    private static void segment(VertexConsumer vc, Matrix4f m, float x0, float y0, float z0,
            float x1, float y1, float z1, int argb) {
        float nx = x1 - x0, ny = y1 - y0, nz = z1 - z0;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1.0E-4F) {
            return;
        }
        nx /= len;
        ny /= len;
        nz /= len;
        vc.addVertex(m, x0, y0, z0).setColor(argb).setNormal(nx, ny, nz);
        vc.addVertex(m, x1, y1, z1).setColor(argb).setNormal(nx, ny, nz);
    }
}
