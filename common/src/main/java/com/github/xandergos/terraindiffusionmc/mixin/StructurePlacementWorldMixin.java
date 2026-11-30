package com.github.xandergos.terraindiffusionmc.mixin;

import com.github.xandergos.terraindiffusionmc.config.StructurePlacementConfig;
import com.github.xandergos.terraindiffusionmc.TerrainDiffusionLifecycle;
import com.github.xandergos.terraindiffusionmc.pipeline.ModelAssetManager;
import com.github.xandergos.terraindiffusionmc.world.WorldDecoderIdentity;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.storage.LevelResource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftServer.class)
public abstract class StructurePlacementWorldMixin {
    @Inject(method = "createLevels", at = @At("HEAD"))
    private void terrainDiffusion$pinStructureRules(CallbackInfo ci) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        LevelStem overworld = server.registryAccess().registryOrThrow(Registries.LEVEL_STEM).get(LevelStem.OVERWORLD);
        if (overworld != null && TerrainDiffusionBiomeSources.isTerrainDiffusion(overworld.generator().getBiomeSource())) {
            if (!TerrainDiffusionLifecycle.isPreviewServer(server)) {
                String decoder = ModelAssetManager.decoderIdentity();
                boolean newWorld = !server.getWorldData().overworldData().isInitialized();
                if (!WorldDecoderIdentity.check(server.getWorldPath(LevelResource.ROOT), decoder, newWorld)) {
                    com.mojang.logging.LogUtils.getLogger().warn("Existing TD world has no recorded decoder. Current is {}. "
                            + "After verifying this world's original model, use /td-decoder confirm to record it.", decoder);
                }
            }
            StructurePlacementConfig.bindWorld(server.registryAccess().registryOrThrow(Registries.STRUCTURE),
                    server.getWorldPath(LevelResource.ROOT));
            var registry = server.registryAccess().registryOrThrow(Registries.STRUCTURE);
            com.github.xandergos.terraindiffusionmc.world.structure.SavedStructureIndex.load(registry,
                    server.getWorldPath(LevelResource.ROOT), StructurePlacementConfig.snapshotFor(registry));
        }
    }
}
