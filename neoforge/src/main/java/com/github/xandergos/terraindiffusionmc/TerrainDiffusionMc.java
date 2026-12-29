package com.github.xandergos.terraindiffusionmc;

import com.github.xandergos.terraindiffusionmc.compat.greeneries.GreeneriesNativeVegetationModifier;
import com.github.xandergos.terraindiffusionmc.compat.lush.LushEcologyVegetationModifier;
import com.github.xandergos.terraindiffusionmc.compat.hybridaquatic.HybridAquaticContinentalnessDensityFunction;
import com.github.xandergos.terraindiffusionmc.world.geology.CaveMinerals;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.repository.PackSource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.registries.RegisterEvent;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(TerrainDiffusionMc.FML_MOD_ID)
public class TerrainDiffusionMc {
    public static final String MOD_ID = "terrain-diffusion-mc";
    public static final String FML_MOD_ID = "terrain_diffusion_mc";
    private static final Logger LOG = LoggerFactory.getLogger(TerrainDiffusionMc.class);
    // BUILT_IN alone auto-enables newly discovered packs, even when alwaysActive is false.
    private static final PackSource OPTIONAL_PRESET = PackSource.create(PackSource.BUILT_IN::decorate, false);
    private final boolean nativeStreams;

    public TerrainDiffusionMc(IEventBus modEventBus) {
        LOG.info("Initializing terrain-diffusion-mc for NeoForge");
        var mods = net.neoforged.fml.loading.FMLLoader.getLoadingModList().getMods();
        com.github.xandergos.terraindiffusionmc.world.river.WorldSurfaceRiverState.setStreamsPresent(
                mods.stream().anyMatch(mod -> "streamsreflowing".equals(mod.getModId())));
        nativeStreams = java.util.stream.Stream.of("streamsreflowing", "reflowing").allMatch(id ->
                mods.stream().anyMatch(mod -> id.equals(mod.getModId())
                        && "3.0.0-pre218".equals(mod.getVersion().toString())));
        if (nativeStreams) {
            com.github.xandergos.terraindiffusionmc.world.ecology.StreamsWetlandCleanup.enable();
            new com.github.xandergos.terraindiffusionmc.compat.streams.StreamsFallGrass();
        }
        com.github.xandergos.terraindiffusionmc.world.ecology.GreeneriesSoilPolicy.setNativeWorldgenPolicyEnabled(
                net.neoforged.fml.loading.FMLLoader.getLoadingModList().getMods().stream()
                        .anyMatch(mod -> "greeneries".equals(mod.getModId())));
        com.github.xandergos.terraindiffusionmc.world.river.WorldNaturalRiverState.setAdapterAvailable(
                net.neoforged.fml.loading.FMLLoader.getLoadingModList().getMods().stream()
                        .anyMatch(mod -> "streamsreflowing".equals(mod.getModId())
                                && com.github.xandergos.terraindiffusionmc.compat.streams.StreamsStructureShieldMixinPlugin
                                .isAuditedVersion(mod.getVersion().toString())),
                com.github.xandergos.terraindiffusionmc.compat.streams.StreamsStructureShieldMixinPlugin.hasNativeTerrainAdapter()
                        ? com.github.xandergos.terraindiffusionmc.world.river.NaturalRiverProfile.STREAMS_2171_VERSION : 1,
                com.github.xandergos.terraindiffusionmc.compat.streams.StreamsStructureShieldMixinPlugin.hasNativeTerrainAdapter()
                        ? com.github.xandergos.terraindiffusionmc.world.river.NaturalRiverProfile.STREAMS_2171_VERSION
                        : com.github.xandergos.terraindiffusionmc.compat.streams.StreamsStructureShieldMixinPlugin.hasPlanformAdapter()
                                ? com.github.xandergos.terraindiffusionmc.world.river.NaturalRiverProfile.STREAMS_2162_VERSION
                                : com.github.xandergos.terraindiffusionmc.world.river.NaturalRiverProfile.LEGACY_ADAPTER_VERSION);
        modEventBus.addListener(this::onRegister);
        modEventBus.addListener(this::onAddPacks);
        SurfaceRiverCurrentSync.register(modEventBus);
        AtmosphereSync.register(modEventBus);
        TerrainDiffusionLifecycle.bootstrap(FMLPaths.CONFIGDIR.get(), FMLPaths.GAMEDIR.get());

        NeoForge.EVENT_BUS.addListener(this::onServerStarting);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) ->
                TerrainDiffusionLifecycle.onPlayerMovementSample(event.getServer()));
        NeoForge.EVENT_BUS.addListener(this::onLevelLoad);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerStopped);
        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
    }


    private void onAddPacks(net.neoforged.neoforge.event.AddPackFindersEvent event) {
        // Opt-in for new worlds. The biome source persists its choices in level.dat.
        event.addPackFinders(ResourceLocation.fromNamespaceAndPath(FML_MOD_ID, "compat/td_independent"),
                net.minecraft.server.packs.PackType.SERVER_DATA,
                net.minecraft.network.chat.Component.translatable("pack.terrain-diffusion-mc.independent"),
                OPTIONAL_PRESET, false,
                net.minecraft.server.packs.repository.Pack.Position.TOP);
        if (net.neoforged.fml.ModList.get().isLoaded("terralith")) {
            event.addPackFinders(ResourceLocation.fromNamespaceAndPath(FML_MOD_ID, "compat/td_realism"),
                    net.minecraft.server.packs.PackType.SERVER_DATA,
                    net.minecraft.network.chat.Component.translatable("pack.terrain-diffusion-mc.realism_legacy"),
                    OPTIONAL_PRESET, false,
                    net.minecraft.server.packs.repository.Pack.Position.TOP);
        }
        // T&T replaces these vanilla tags after TD's ordinary mod resources load.
        // Append through a separately ordered pack, so all tag consumers agree.
        // Keep the pack discoverable after T&T is removed from an existing world.
        event.addPackFinders(ResourceLocation.fromNamespaceAndPath(FML_MOD_ID, "compat/td_village_biomes"),
                net.minecraft.server.packs.PackType.SERVER_DATA,
                net.minecraft.network.chat.Component.literal("Terrain Diffusion village biome compatibility"),
                net.minecraft.server.packs.repository.PackSource.BUILT_IN,
                net.neoforged.fml.ModList.get().isLoaded("t_and_t"),
                net.minecraft.server.packs.repository.Pack.Position.TOP);

        // Core 3 supplies the hydraulic bank styles. Older carvers also read
        // no_bank_grass, so keep these tags out of their saved worlds.
        if (nativeStreams) {
            event.addPackFinders(ResourceLocation.fromNamespaceAndPath(FML_MOD_ID, "compat/td_streams_banks"),
                    net.minecraft.server.packs.PackType.SERVER_DATA,
                    net.minecraft.network.chat.Component.literal("Terrain Diffusion 강변 지형"),
                    net.minecraft.server.packs.repository.PackSource.BUILT_IN, true,
                    net.minecraft.server.packs.repository.Pack.Position.BOTTOM);
        }

        if (net.neoforged.fml.ModList.get().isLoaded("naturalist")) {
            event.addPackFinders(ResourceLocation.fromNamespaceAndPath(FML_MOD_ID, "compat/td_naturalist_habitats"),
                    net.minecraft.server.packs.PackType.SERVER_DATA,
                    net.minecraft.network.chat.Component.literal("Terrain Diffusion Naturalist habitats"),
                    net.minecraft.server.packs.repository.PackSource.BUILT_IN, true,
                    net.minecraft.server.packs.repository.Pack.Position.BOTTOM);
        }
    }

    private void onRegister(RegisterEvent event) {
        event.register(Registries.BLOCK, helper -> CaveMinerals.registerBlocks(helper::register));
        event.register(Registries.ITEM, helper -> CaveMinerals.registerItems(helper::register));
        event.register(Registries.BIOME_SOURCE, helper ->
                TerrainDiffusionLifecycle.registerBiomeSourceCodecs(helper::register));
        event.register(Registries.DENSITY_FUNCTION_TYPE, helper -> {
            TerrainDiffusionLifecycle.registerDensityFunctionCodecs(helper::register);
            helper.register(ResourceLocation.fromNamespaceAndPath(MOD_ID, "hybrid_continentalness"),
                    HybridAquaticContinentalnessDensityFunction.CODEC);
        });
        event.register(Registries.FEATURE, helper ->
                TerrainDiffusionLifecycle.registerEcologyFeatures(helper::register));
        event.register(NeoForgeRegistries.Keys.BIOME_MODIFIER_SERIALIZERS, helper ->
        {
            helper.register(ResourceLocation.fromNamespaceAndPath(MOD_ID, "greeneries_native_vegetation"),
                    GreeneriesNativeVegetationModifier.CODEC);
            helper.register(ResourceLocation.fromNamespaceAndPath(MOD_ID, "lush_ecology_vegetation"),
                    LushEcologyVegetationModifier.CODEC);
        });
    }

    private void onServerStarting(ServerAboutToStartEvent event) {
        if (!TerrainDiffusionLifecycle.isPreviewServer(event.getServer())) TerrainDiffusionLifecycle.onServerStarting();
    }

    private void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel world) {
            TerrainDiffusionLifecycle.onWorldLoad(world);
        }
    }

    private void onServerStopping(ServerStoppingEvent event) {
        if (!TerrainDiffusionLifecycle.isPreviewServer(event.getServer())) TerrainDiffusionLifecycle.onServerStopping(event.getServer());
    }

    private void onServerStopped(ServerStoppedEvent event) {
        if (!TerrainDiffusionLifecycle.isPreviewServer(event.getServer())) TerrainDiffusionLifecycle.onServerStopped(event.getServer());
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        TerrainDiffusionLifecycle.registerCommands(event.getDispatcher());
    }
}
