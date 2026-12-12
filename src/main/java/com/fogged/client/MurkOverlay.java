package com.fogged.client;

import com.fogged.Fogged;
import com.fogged.Config;
import com.fogged.air.BreathHandler;
import com.fogged.item.FogWalker;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;

import org.joml.Matrix4f;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/**
 * The murk closing in from the screen's edges while the player breathes it with no working filter, deeper as
 * the air runs out. A worn fog walker shows its own readout instead (FogWalkerHud).
 */
public final class MurkOverlay {
    private static final float EASE_PER_SECOND = 2.0F;   // fully in or out in half a second
    private static final float LEAST_STRENGTH = 0.35F;   // with a full air bar, so the cause shows at once
    private static final float LEAST_SLIDER = 0.33F;     // the Distortion Effects slider never hides the cause
    private static final float MAX_ALPHA = 0.85F;        // the frame at the screen's edge, air all gone
    private static final float INSET = 0.33F;            // how far in the frame reaches, of the shorter side

    private static float shown;

    private MurkOverlay() {
    }

    public static void registerLayer(RegisterGuiLayersEvent event) {
        assert event != null : "no layer event";
        event.registerAbove(VanillaGuiLayers.CAMERA_OVERLAYS,
                ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "murk_overlay"), MurkOverlay::render);
    }

    private static void render(GuiGraphics g, DeltaTracker delta) {
        assert g != null && delta != null : "overlay without graphics";
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        float target = player == null ? 0.0F : strength(player);
        float step = EASE_PER_SECOND * delta.getRealtimeDeltaTicks() / 20.0F;
        shown = target > shown ? Math.min(target, shown + step) : Math.max(target, shown - step);
        if (shown <= 0.0F || mc.options.hideGui) {
            return;
        }
        draw(g, mc, shown);
    }

    // How strongly the murk shows now, 0 when it is not being breathed or a filter takes it.
    private static float strength(LocalPlayer player) {
        if (!BreathHandler.breathingMurk(player) || FogWalker.filtering(player)) {
            return 0.0F;
        }
        float missing = 1.0F - Mth.clamp((float) player.getAirSupply() / player.getMaxAirSupply(), 0.0F, 1.0F);
        return LEAST_STRENGTH + (1.0F - LEAST_STRENGTH) * missing;
    }

    // A frame of the murk's colour, thick at the screen's edge and gone a third of the way in.
    private static void draw(GuiGraphics g, Minecraft mc, float strength) {
        float[] murk = Config.planeColor();
        assert murk != null && murk.length >= 3 : "no murk colour";
        double slider = mc.options.screenEffectScale().get();
        float alpha = MAX_ALPHA * strength * (float) Math.max(LEAST_SLIDER, slider);
        int edge = color(murk, alpha);
        int clear = color(murk, 0.0F);
        float w = g.guiWidth();
        float h = g.guiHeight();
        float in = Math.min(w, h) * INSET;
        Matrix4f m = g.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        band(bb, m, 0, 0, w, 0, w - in, in, in, in, edge, clear);         // top
        band(bb, m, w, h, 0, h, in, h - in, w - in, h - in, edge, clear); // bottom
        band(bb, m, 0, h, 0, 0, in, in, in, h - in, edge, clear);         // left
        band(bb, m, w, 0, w, h, w - in, h - in, w - in, in, edge, clear); // right
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.disableBlend();
    }

    // One side of the frame: two outer corners at the edge colour, two inner ones clear.
    private static void band(BufferBuilder bb, Matrix4f m, float ox0, float oy0, float ox1, float oy1,
            float ix1, float iy1, float ix0, float iy0, int edge, int clear) {
        bb.addVertex(m, ox0, oy0, 0.0F).setColor(edge);
        bb.addVertex(m, ix0, iy0, 0.0F).setColor(clear);
        bb.addVertex(m, ix1, iy1, 0.0F).setColor(clear);
        bb.addVertex(m, ox1, oy1, 0.0F).setColor(edge);
    }

    private static int color(float[] rgb, float alpha) {
        return ((int) (alpha * 255) << 24) | ((int) (rgb[0] * 255) << 16) | ((int) (rgb[1] * 255) << 8)
                | (int) (rgb[2] * 255);
    }
}
