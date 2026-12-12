package com.fogged.debug;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.RenderConfig;
import com.fogged.Fogged;
import com.fogged.compat.DistantHorizonsCompatibility;
import com.fogged.compat.SodiumCompatibility;
import com.fogged.render.FoamSites;
import com.fogged.render.FogModifier;
import com.fogged.render.FogPlaneRenderer;
import com.fogged.render.FogVapor;
import com.fogged.render.MurkComposite;
import com.fogged.render.ShipPeel;
import com.fogged.render.WaterlineMap;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

// Text readout of the render state, drawn while debugHud is on. Everything here is read back from the
// last frame's plane draw (FogPlaneRenderer's last* fields) and from the buffers that feed it, so the
// HUD reports what actually happened rather than recomputing its own answer and possibly disagreeing.
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class FogDebugOverlay {

    private static final int LINE_HEIGHT = 10;
    private static final int MARGIN = 4;
    private static final int OK = 0xFF7BE87B;
    private static final int BAD = 0xFFE87B7B;
    private static final int PLAIN = 0xFFE0E0E0;

    private FogDebugOverlay() {
    }

    @SubscribeEvent
    static void onRenderGui(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (!RenderConfig.DEBUG_HUD.getAsBoolean() || mc.options.hideGui || mc.level == null || mc.player == null) {
            return;
        }
        // The vanilla debug screen owns this corner; don't fight it for the same pixels.
        if (mc.getDebugOverlay().showDebugScreen()) {
            return;
        }
        Vec3 cam = mc.gameRenderer.getMainCamera().getPosition();
        boolean fogged = MurkField.foggedView(mc.level, cam);
        List<Line> lines = new ArrayList<>();
        lines.add(new Line("Fogged  view=" + RenderConfig.DEBUG_VIEW.get(), PLAIN));
        lines.add(new Line(String.format("surface %.2f  here %.2f  camera %.2f", MurkField.openSurface(mc.level),
                MurkField.surface(mc.level, cam.x, cam.z), cam.y), PLAIN));
        lines.add(new Line(fogged ? "camera: murk side" : "camera: dry side", PLAIN));
        lines.add(FogPlaneRenderer.lastDrawn()
                ? new Line(String.format("plane on  %s  fade end %.0f",
                        FogPlaneRenderer.lastBelow() ? "below" : "above", FogPlaneRenderer.lastFadeEnd()), OK)
                : new Line(Config.dimensionEnabled(mc.level)
                        ? "plane off (renderPlane)"
                        : "plane off (dimension not in the dimensions list)", BAD));
        lines.add(new Line(String.format("scene fog %.0f..%.0f shape %d  colour %.0f %.0f %.0f  clear %.0f %.0f %.0f",
                FogPlaneRenderer.lastFogStart(), FogPlaneRenderer.lastFogEnd(), FogPlaneRenderer.lastFogShape(),
                FogPlaneRenderer.lastFogColor(0) * 255, FogPlaneRenderer.lastFogColor(1) * 255, FogPlaneRenderer.lastFogColor(2) * 255,
                FogPlaneRenderer.clearColor(0) * 255, FogPlaneRenderer.clearColor(1) * 255, FogPlaneRenderer.clearColor(2) * 255), PLAIN));
        if (FogPlaneRenderer.lastThroughPack()) {
            lines.add(new Line("drawn through the Iris shader pack", PLAIN));
        }
        lines.add(RenderConfig.PLANE_SOFT_OCCLUSION.getAsBoolean()
                ? new Line(FogPlaneRenderer.lastDepthValid()
                        ? "scene depth: captured" : "scene depth: UNAVAILABLE",
                        FogPlaneRenderer.lastDepthValid() ? OK : BAD)
                : new Line("scene depth: off (planeSoftOcclusion)", PLAIN));
        if (DistantHorizonsCompatibility.lodsThisFrame()) {
            lines.add(new Line(String.format("LODs: far plane from %.0f", DistantHorizonsCompatibility.farInner()), OK));
        }
        lines.add(new Line(ShipPeel.lastRooms() > 0
                ? "ship peel: " + ShipPeel.lastRooms() + " rooms" + (ShipPeel.lastInside() ? ", camera inside" : "")
                : "ship peel: " + ShipPeel.lastState(), ShipPeel.lastRooms() > 0 ? OK : PLAIN));
        lines.add(new Line("entity holes " + FogPlaneRenderer.lastHoles() + "/32  water boxes "
                + com.fogged.render.WaterProxies.lastBoxes() + " of " + WaterlineMap.flowingColumnCount() + " columns", PLAIN));
        timingLines(lines);
        lines.add(new Line("foam sites in " + FoamSites.cachedChunks() + " chunks", PLAIN));
        lines.add(new Line("vapor " + (RenderConfig.VAPOR_STRENGTH.get() > 0.0
                ? FogVapor.SHEETS + " sheets"
                        + (FogVapor.UNDERSIDE ? " both sides" : "")
                        + (FogVapor.UNDERWATER ? " x2 (under water)" : "")
                : "off (vaporStrength 0)"), PLAIN));
        lines.add(fogLine());
        lines.add(mixinLine());
        int y = MARGIN;
        GuiGraphics g = event.getGuiGraphics();
        for (Line line : lines) {
            g.drawString(mc.font, line.text, MARGIN, y, line.color);
            y += LINE_HEIGHT;
        }
    }

    // What the plane, vapour, composite and foam map cost, CPU and GPU, and the map's size.
    private static void timingLines(List<Line> lines) {
        assert lines != null : "timings into no list";
        assert FogPlaneRenderer.gpu != null : "no plane timer";
        lines.add(new Line(String.format("cpu plane stage %.2f ms = map %.2f + depth copy %.2f + water boxes %.2f + rest",
                FogPlaneRenderer.lastStageMs(), FogPlaneRenderer.lastMapMs(), FogPlaneRenderer.lastCaptureMs(),
                FogPlaneRenderer.lastProxyMs()), PLAIN));
        lines.add(new Line(String.format("gpu plane stage %.2f ms  vapor (over) %.2f ms  murk composite %.2f ms (cpu %.2f)",
                FogPlaneRenderer.gpu.lastMs, FogVapor.gpu.lastMs, MurkComposite.gpu.lastMs, MurkComposite.lastMs()), PLAIN));
        lines.add(new Line(String.format("map cpu: rescan reseed %.2f + chamfer %.2f ms; tick stamp %.2f + ease %.2f + upload %.2f ms",
                WaterlineMap.lastReseedMs(), WaterlineMap.lastChamferMs(), WaterlineMap.lastStampMs(),
                WaterlineMap.lastEaseMs(), WaterlineMap.lastUploadMs()), PLAIN));
        float[] fade = WaterlineMap.fadeRadii();
        lines.add(new Line(String.format("waterline %d blk @ %d cells/blk  tex %d  fade %.0f..%.0f blk",
                WaterlineMap.size(), WaterlineMap.cellsPerBlock(), WaterlineMap.textureId(),
                fade[0], fade[1]), PLAIN));
    }

    // The fog the terrain shaders were handed at the last terrain draw against what the config asks: it
    // tells a hook that lost (FogModifier, SodiumCompatibility) from the screen-space pass. Shape matters too.
    private static Line fogLine() {
        assert Minecraft.getInstance().gameRenderer != null : "no renderer";
        String path = FogModifier.lastPath();
        if (path == null) {
            return new Line("terrain fog: no terrain hook has run"
                    + (SodiumCompatibility.loaded() ? " (Sodium loaded)" : ""), BAD);
        }
        float want = com.fogged.render.MurkFog.end();
        net.minecraft.client.Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        boolean fogged = MurkField.foggedView(Minecraft.getInstance().level, camera.getPosition());
        // The volumetric murk fogs the inside itself, and FogModifier then leaves the distances to the
        // weather or vanilla (for the world over the surface): any fog is the one wanted then.
        boolean volume = MurkComposite.volumeOwnsFog();
        // Off the murk side the fog is somebody else's and a mismatch means nothing.
        boolean matches = !fogged || volume
                || Math.abs(FogModifier.lastEnd() - want) < 0.01F && FogModifier.lastShape() == 0;
        String wanted = volume ? "weather's (volume fogs)" : String.format("%.1f..%.1f sphere", want * 0.25F, want);
        return new Line(String.format("terrain fog (%s): %.1f..%.1f %s  want %s",
                path, FogModifier.lastStart(), FogModifier.lastEnd(),
                FogModifier.lastShape() == 0 ? "sphere" : FogModifier.lastShape() == 1 ? "cylinder" : "?",
                wanted), matches ? OK : BAD);
    }

    // Which of the sky/weather/cloud suppression injectors have actually run this session. A hook that
    // never fires means another mod restructured LevelRenderer past it (see LevelRendererMixin), which
    // shows up in game as sky or rain bleeding through the murk.
    private static Line mixinLine() {
        assert HookFlags.Hook.values().length > 0 : "no hooks";
        assert Minecraft.getInstance() != null : "no client";
        String text = "hooks:"
                + flag(" sky", HookFlags.fired(HookFlags.Hook.SKY))
                + flag(" weather", HookFlags.fired(HookFlags.Hook.WEATHER))
                + flag(" rain", HookFlags.fired(HookFlags.Hook.RAIN_TICK))
                + flag(" clouds", HookFlags.fired(HookFlags.Hook.CLOUDS))
                + flag(" splash", HookFlags.fired(HookFlags.Hook.SPLASH))
                + (SodiumCompatibility.loaded() ? flag(" sodium", HookFlags.fired(HookFlags.Hook.SODIUM_FOG)) : "")
                + (MixinHealthCheck.ADVANCED_WEATHER ? flag(" aw-shelter", HookFlags.fired(HookFlags.Hook.ADVANCED_WEATHER_SHELTER))
                        + flag(" aw-sky", HookFlags.fired(HookFlags.Hook.ADVANCED_WEATHER_SKY))
                        + flag(" aw-hail", HookFlags.fired(HookFlags.Hook.ADVANCED_WEATHER_HAIL)) : "")
                + (MixinHealthCheck.PARTICLE_RAIN ? flag(" pr-height", HookFlags.fired(HookFlags.Hook.PARTICLE_RAIN_HEIGHT))
                        + flag(" pr-drops", HookFlags.fired(HookFlags.Hook.PARTICLE_RAIN_WEATHER)) : "");
        boolean all = HookFlags.fired(HookFlags.Hook.SKY) && HookFlags.fired(HookFlags.Hook.WEATHER)
                && HookFlags.fired(HookFlags.Hook.RAIN_TICK) && HookFlags.fired(HookFlags.Hook.CLOUDS)
                && !SodiumCompatibility.hookMissing();
        return new Line(text, all ? OK : BAD);
    }

    private static String flag(String name, boolean fired) {
        return name + (fired ? "+" : "-");
    }

    private record Line(String text, int color) {
    }
}
