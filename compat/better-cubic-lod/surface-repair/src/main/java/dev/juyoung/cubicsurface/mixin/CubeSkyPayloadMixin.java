package dev.juyoung.cubicsurface.mixin;

import dev.fallingcloud.bettercubicchunks.net.CubeDataPayload;
import dev.juyoung.cubicsurface.SparseSkyPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

@Mixin(value = CubeDataPayload.class, remap = false)
abstract class CubeSkyPayloadMixin {
    @Inject(method = "of", at = @At("RETURN"), cancellable = true)
    private static void cubicsurface$sendInheritedSky(LevelChunk chunk, int index,
            LevelLightEngine light, int absentNeighbours, CallbackInfoReturnable<CubeDataPayload> callback) {
        var payload = callback.getReturnValue();
        if (payload.skyLight().isPresent() || !chunk.getLevel().dimensionType().hasSkyLight()) return;
        var sections = chunk.getSections();
        if (sections[index].hasOnlyAir() && (index == 0 || sections[index - 1].hasOnlyAir())
                && (index == sections.length - 1 || sections[index + 1].hasOnlyAir())) return;

        int minX = chunk.getPos().getMinBlockX();
        int minY = chunk.getSectionYFromSectionIndex(index) << 4;
        int minZ = chunk.getPos().getMinBlockZ();
        var sky = light.getLayerListener(LightLayer.SKY);
        var pos = new BlockPos.MutableBlockPos();
        // With no DataLayer of its own, BCC reads this whole vertical section
        // from the bottom of the next stored layer, or from its open-sky value.
        byte[] samples = SparseSkyPayload.encode((x, z) -> sky.getLightValue(pos.set(minX + x, minY, minZ + z)));
        callback.setReturnValue(new CubeDataPayload(payload.dimension(), payload.cubeKey(), payload.sectionData(),
                Optional.of(samples), payload.blockLight(), payload.blockEntities(), absentNeighbours));
    }
}
