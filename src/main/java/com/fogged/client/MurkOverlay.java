package com.fogged.client;

import com.fogged.Fogged;
import com.fogged.air.BreathHandler;
import com.fogged.item.FogWalker;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

/**
 * The murk creeping in at the screen's edges while the player breathes it with no working filter, as
 * vanilla's frost does in powder snow, plainer as the air runs out. A worn fog walker shows its own readout
 * instead (FogWalkerHud).
 */
public final class MurkOverlay {
    private static final ResourceLocation OUTLINE =
            ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "textures/misc/murk_outline.png");
    private static final float EASE_PER_SECOND = 2.0F;   // fully in or out in half a second
    private static final float LEAST_STRENGTH = 0.35F;   // with a full air bar, so the cause shows at once
    private static final float LEAST_SLIDER = 0.33F;     // the Distortion Effects slider never hides the cause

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

    // The outline over the whole screen at this alpha, as vanilla's Gui#renderTextureOverlay draws the frost:
    // no depth, so it hides nothing drawn after it.
    private static void draw(GuiGraphics g, Minecraft mc, float strength) {
        double slider = mc.options.screenEffectScale().get();
        assert slider >= 0.0 && strength > 0.0F : "overlay at slider " + slider + ", strength " + strength;
        float alpha = Math.min(1.0F, strength * (float) Math.max(LEAST_SLIDER, slider));
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.enableBlend();
        g.setColor(1.0F, 1.0F, 1.0F, alpha);
        g.blit(OUTLINE, 0, 0, -90, 0.0F, 0.0F, g.guiWidth(), g.guiHeight(), g.guiWidth(), g.guiHeight());
        g.setColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableBlend();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
    }
}
