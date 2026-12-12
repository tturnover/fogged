package com.fogged.mixin;

import com.fogged.Config;
import com.fogged.render.FogModifier;
import com.fogged.render.FogPlaneRenderer;
import com.fogged.debug.HookFlags;

import com.mojang.blaze3d.systems.RenderSystem;

import org.lwjgl.opengl.GL11;

import net.minecraft.client.Camera;
import net.minecraft.core.BlockPos;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.LevelReader;

import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Skips the sky, rain and clouds while the camera is on the murk's side, as they render in front of the
// plane. Every injector is require=0, so a renderer that rewrites LevelRenderer degrades to sky showing
// through (FogModifier's fog is the backstop); fired flags live in HookFlags, as a mixin may not add static
// fields.
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {

    // Skip the whole sky pass (sky gradient, sun, moon, stars) while on the fogged side, so none of it
    // shows through the murk under the plane -- e.g. at the faded plane rim or past its edge. The
    // framebuffer is already cleared to the fog colour, so cancelling leaves a uniform murk background.
    @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true, require = 0)
    private void fogged$skipSkyInMurk(Matrix4f frustumMatrix, Matrix4f projectionMatrix, float partialTick,
                                      Camera camera, boolean isFoggy, Runnable skyFogSetup, CallbackInfo ci) {
        HookFlags.skyFired = true;
        // The frame was cleared just before this and nothing has touched the clear value since; the
        // plane fogs into this colour on the dry side (FogPlaneRenderer.frameClearColor).
        GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, FogPlaneRenderer.frameClearColor);
        FogPlaneRenderer.frameClearValid = true;
        Level level = Minecraft.getInstance().level;
        if (level != null && com.fogged.render.AirtightView.viewInMurk(level, camera.getPosition())) {
            // Repaint the background the murk colour before dropping the sky, as a mod at setupColor's RETURN
            // owns the clear colour and left the horizon in its own.
            float[] c = Config.planeColor();
            RenderSystem.clearColor(c[0], c[1], c[2], 1.0F);
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT, Minecraft.ON_OSX);
            ci.cancel();
        }
    }

    @Inject(method = "renderSnowAndRain", at = @At("HEAD"), cancellable = true, require = 0)
    private void fogged$skipWeatherInMurk(LightTexture lightTexture, float partialTick,
                                          double camX, double camY, double camZ, CallbackInfo ci) {
        HookFlags.weatherFired = true;
        Level level = Minecraft.getInstance().level;
        if (level != null && com.fogged.render.AirtightView.viewInMurk(level, new net.minecraft.world.phys.Vec3(camX, camY, camZ))) {
            ci.cancel();
        }
    }

    // tickRain spawns the rain-splash particles on the ground around the camera; suppress them in the
    // murk too, otherwise splashes keep popping under the plane even with the weather pass cancelled.
    @Inject(method = "tickRain", at = @At("HEAD"), cancellable = true, require = 0)
    private void fogged$skipRainSplashesInMurk(Camera camera, CallbackInfo ci) {
        HookFlags.rainTickFired = true;
        Level level = Minecraft.getInstance().level;
        if (level != null && com.fogged.render.AirtightView.viewInMurk(level, camera.getPosition())) {
            ci.cancel();
        }
    }

    // Raise rain splashes to the murk's surface, as the heightmap puts them on the sea floor under it; only
    // raises. Ordinal 0: the second heightmap call picks the rain sound and is left alone.
    @Redirect(method = "tickRain",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/LevelReader;getHeightmapPos"
                            + "(Lnet/minecraft/world/level/levelgen/Heightmap$Types;"
                            + "Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/BlockPos;",
                    ordinal = 0),
            require = 0)
    private BlockPos fogged$splashOnTheMurk(LevelReader reader, Heightmap.Types types, BlockPos pos) {
        HookFlags.splashFired = true;
        BlockPos found = reader.getHeightmapPos(types, pos);
        Level level = Minecraft.getInstance().level;
        if (level == null) {
            return found;
        }
        int plane = com.fogged.render.MurkSurfaces.rainTop(level, found.getX(), found.getZ()); // down a well, its floor
        return plane != Integer.MIN_VALUE && found.getY() < plane
                ? new BlockPos(found.getX(), plane, found.getZ())
                : found;
    }

    // Hide clouds while submerged, or they shine through the plane's faded rim; cancelling the render never
    // touches the player's settings. The player's eye stands in for the camera.
    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true, require = 0)
    private void fogged$skipCloudsInMurk(CallbackInfo ci) {
        HookFlags.cloudsFired = true;
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        var player = mc.player;
        if (level != null && player != null && com.fogged.render.AirtightView.viewInMurk(level, player.getEyePosition())) {
            ci.cancel();
        }
    }

    // Re-assert the murk fog at the head of every terrain layer, as a mod at setupFog's RETURN (Distant
    // Horizons) overwrites it and no stage sits between. Five cheap calls a frame.
    @Inject(method = "renderSectionLayer", at = @At("HEAD"), require = 0)
    private void fogged$enforceMurkFog(net.minecraft.client.renderer.RenderType renderType, double camX,
                                       double camY, double camZ, Matrix4f frustumMatrix,
                                       Matrix4f projectionMatrix, CallbackInfo ci) {
        HookFlags.terrainFogFired = true;
        FogModifier.enforceMurkFog();
        FogModifier.sampleTerrainFog("vanilla");
    }
}
