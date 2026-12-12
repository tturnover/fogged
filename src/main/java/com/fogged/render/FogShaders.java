package com.fogged.render;

import com.fogged.Fogged;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;

import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;

// Registers a POSITION_COLOR shader that, unlike vanilla's, samples the world fog uniforms so the
// separation plane fades into the distance with the rest of the world (incl. our thick under-fog).
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public class FogShaders {

    // Null until loaded, replaced on every resource reload; read through the getters below.
    private static ShaderInstance fogPlane;
    private static ShaderInstance fogVapor;
    private static ShaderInstance depthCopy;   // copies depth by sampling, so formats need not match
    private static ShaderInstance murkComposite;
    private static ShaderInstance noiseField;

    /** The plane's shader, or null before it loads. */
    public static ShaderInstance fogPlane() {
        return fogPlane;
    }

    /** The mist's shader, or null before it loads. */
    public static ShaderInstance fogVapor() {
        return fogVapor;
    }

    /** SceneDepth's depth-copy shader, or null before it loads. */
    public static ShaderInstance depthCopy() {
        return depthCopy;
    }

    /** MurkComposite's shader, or null before it loads. */
    public static ShaderInstance murkComposite() {
        return murkComposite;
    }

    /** NoiseField's bake shader, or null before it loads. */
    public static ShaderInstance noiseField() {
        return noiseField;
    }

    // Monotonic clock for the surface boil: partial ticks can slip backward between frames, which ran the
    // noise back and forth.
    private static final long ANIM_EPOCH_NS = System.nanoTime();

    public static float animTimeSeconds() {
        return (System.nanoTime() - ANIM_EPOCH_NS) / 1_000_000_000.0F;
    }

    @SubscribeEvent
    static void onRegisterShaders(RegisterShadersEvent event) throws Exception {
        assert event != null : "no event";
        assert event.getResourceProvider() != null : "no resources to load shaders from";
        event.registerShader(
                new ShaderInstance(event.getResourceProvider(),
                        ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "fog_plane"),
                        DefaultVertexFormat.POSITION_COLOR),
                shader -> fogPlane = shader);
        event.registerShader(
                new ShaderInstance(event.getResourceProvider(),
                        ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "fog_vapor"),
                        DefaultVertexFormat.POSITION_TEX_COLOR), // UV: a room sheet's place in its block
                shader -> fogVapor = shader);
        event.registerShader(
                new ShaderInstance(event.getResourceProvider(),
                        ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "depth_copy"),
                        DefaultVertexFormat.POSITION),
                shader -> depthCopy = shader);
        event.registerShader(
                new ShaderInstance(event.getResourceProvider(),
                        ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "murk_composite"),
                        DefaultVertexFormat.POSITION),
                shader -> murkComposite = shader);
        event.registerShader(
                new ShaderInstance(event.getResourceProvider(),
                        ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "noise_field"),
                        DefaultVertexFormat.POSITION),
                shader -> noiseField = shader);
    }
}
