package com.fogged;

import com.fogged.air.AirtightSync;
import com.fogged.client.AirCompressorRenderer;
import com.fogged.client.AirIntakeRenderer;
import com.fogged.client.AirParticle;
import com.fogged.client.FoamParticle;
import com.fogged.client.FogDetectorLogModel;
import com.fogged.client.FogWalkerHud;
import com.fogged.client.MurkOverlay;
import com.fogged.client.FogWalkerLayer;
import com.fogged.client.FogWalkerModels;
import com.fogged.client.PuffParticle;
import com.fogged.compat.DistantHorizonsCompatibility;
import com.fogged.compat.YaclCompatibility;
import com.fogged.debug.AirtightDebugRenderer;
import com.fogged.murk.FilterPollution;

import com.fogged.registry.ModBlockEntities;
import com.fogged.registry.ModEntities;
import com.fogged.registry.ModParticles;
import com.fogged.rig.RigAssets;
import com.fogged.rig.RiggedRenderer;

import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

// This class will not load on dedicated servers. Accessing client side code from here is safe.
@Mod(value = Fogged.MODID, dist = Dist.CLIENT)
public class FoggedClient {
    public FoggedClient(IEventBus modEventBus, ModContainer container) {
        assert modEventBus != null && container != null : "client built without a bus or container";
        assert Fogged.MODID.equals(container.getModId()) : "built for another mod";
        // Rendering config is client-only: it never reaches a server and a server never overrides it.
        ConfigMigration.run(); // once, whichever entry point runs first
        container.registerConfig(ModConfig.Type.CLIENT, Config.CLIENT_SPEC);

        // Config screen, reached from the Mods screen. YACL when it is installed, NeoForge's own
        // screen otherwise -- both edit the same specs, so neither is the source of truth.
        container.registerExtensionPoint(IConfigScreenFactory.class, FoggedClient::configScreen);

        modEventBus.addListener(FoggedClient::registerParticleProviders);
        modEventBus.addListener(FoggedClient::modifyBakingResult);
        modEventBus.addListener(FoggedClient::registerRenderers);
        modEventBus.addListener((EntityRenderersEvent.AddLayers e) -> FogWalkerLayer.addLayers(e));
        modEventBus.addListener(FogWalkerHud::registerLayer);
        modEventBus.addListener(MurkOverlay::registerLayer);
        modEventBus.addListener(FoggedClient::registerReloadListeners);
        modEventBus.addListener(FilterPollution.Client::registerDecorations);
        AirtightDebugRenderer.init(); // hooks the airtight payloads up to the client
        // The server's gameplay values (ConfigSync) belong to that connection only.
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            Config.acceptServerValues(null);
            AirtightSync.clearClient();
            com.fogged.zone.MurkZones.clearClient();
        });
        DistantHorizonsCompatibility.register();
        if (RigAssets.live()) {
            // Dev client only (see RigAssets): picks up a new Blockbench export without F3+T.
            NeoForge.EVENT_BUS.addListener(RigAssets::onClientTick);
        }
    }

    // Rigged entities: one line each, naming the model under assets/fogged/geo/entity/.
    private static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        assert event != null : "no event";
        assert ModBlockEntities.AIR_COMPRESSOR != null : "block entities not registered";
        event.registerBlockEntityRenderer(ModBlockEntities.AIR_COMPRESSOR.get(), AirCompressorRenderer::new);
        event.registerBlockEntityRenderer(ModBlockEntities.AIR_COMPRESSOR_INTAKE.get(), AirIntakeRenderer::new);
        if (ModList.get().isLoaded("create")) {
            com.fogged.create.CreateClient.registerRenderers(event);
        }
        event.registerEntityRenderer(ModEntities.PLODDER.get(),
                ctx -> new RiggedRenderer<>(ctx, ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "plodder")));
        event.registerEntityRenderer(ModEntities.TRUDGER.get(),
                ctx -> new RiggedRenderer<>(ctx, ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "trudger")));
        event.registerEntityRenderer(ModEntities.SNAP_DOG.get(),
                ctx -> new RiggedRenderer<>(ctx, ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "snap_dog")));
    }

    // Rig models, animations and tuning load with the resources, so F3+T picks up a new export.
    private static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(RigAssets.INSTANCE);
        event.registerReloadListener(FogWalkerModels.INSTANCE);
    }

    // YACL is optional: the ModList check stays here so YaclCompatibility (and every YACL class it
    // names) is only ever loaded when YACL is actually installed. Same isolation as SableCompatibility.
    private static Screen configScreen(ModContainer container, Screen parent) {
        if (ModList.get().isLoaded("yet_another_config_lib_v3")) {
            Screen screen = YaclCompatibility.screen(parent);
            if (screen != null) {
                return screen;
            }
        }
        return new ConfigurationScreen(container, parent);
    }

    // Bind the colour-tintable particles to their renderers: puff reuses the vanilla POOF sprites (the
    // nozzle filter emits it white above the fog plane and foam-coloured below), foam the cosy
    // campfire smoke sprites for the waterline spray.
    private static void registerParticleProviders(RegisterParticleProvidersEvent event) {
        event.registerSpriteSet(ModParticles.PUFF.get(), PuffParticle.Provider::new);
        event.registerSpriteSet(ModParticles.FOAM.get(), FoamParticle.Provider::new);
        event.registerSpriteSet(ModParticles.AIR.get(), AirParticle.Provider::new);
    }

    // Wrap the fog-detector / extension models so their pole retextures to the column's chosen log.
    private static void modifyBakingResult(ModelEvent.ModifyBakingResult event) {
        ResourceLocation detector = ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "fog_detector");
        ResourceLocation extension = ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "fog_detector_extension");
        for (var entry : event.getModels().entrySet()) {
            ModelResourceLocation loc = entry.getKey();
            if (loc.id().equals(detector) || loc.id().equals(extension)) {
                entry.setValue(new FogDetectorLogModel(entry.getValue()));
            }
        }
    }
}
