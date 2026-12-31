package dev.juyoung.cubicsurface.mixin;

import com.github.xandergos.terraindiffusionmc.compat.snow.NaturalSnowCover;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeGenRegion;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeScratchChunk;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.placement.MiscOverworldPlacements;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ChunkGenerator.class)
abstract class SurfaceSnowDecorationMixin {
    @Inject(method = "applyBiomeDecoration", at = @At("TAIL"))
    private void cubicsurface$finishSnowInSurfaceWindow(WorldGenLevel level, ChunkAccess chunk,
                                                       StructureManager structures, CallbackInfo callback) {
        var generator = (ChunkGenerator) (Object) this;
        if (!(level instanceof CubeGenRegion region) || !(chunk instanceof CubeScratchChunk)
                || region.band() != null || region.isStandalone() || region.getLevel().dimension() != Level.OVERWORLD
                || !NaturalSnowCover.isNatural(generator)) return;

        var placed = region.registryAccess().registryOrThrow(Registries.PLACED_FEATURE)
                .get(MiscOverworldPlacements.FREEZE_TOP_LAYER);
        if (placed == null || placed.feature().value().feature() != Feature.FREEZE_TOP_LAYER
                || placed.placement().size() != 1 || placed.placement().getFirst() != BiomeFilter.biome()) return;

        int x0 = chunk.getPos().getMinBlockX();
        int z0 = chunk.getPos().getMinBlockZ();
        var surface = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x0 + x, z0 + z);
                surface.set(x0 + x, y, z0 + z);
                if (y <= level.getMinBuildHeight() || !region.ownsPosition(surface)
                        || !generator.getBiomeGenerationSettings(region.getBiome(surface.below())).hasFeature(placed)) {
                    continue;
                }
                // BCC can reject the original feature at the corner even when
                // this window owns the nearby slope. Reuse TD's idempotent
                // climate/plant placement, with BCC still bounding all writes.
                NaturalSnowCover.finish(region, generator, new BlockPos(x0, y, z0));
                return;
            }
        }
    }
}
