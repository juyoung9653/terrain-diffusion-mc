package dev.juyoung.bettercubiclod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeGenRegion;
import dev.fallingcloud.bettercubicchunks.server.gen.CubeScratchChunk;
import dev.juyoung.bettercubiclod.TerrainDimensions;
import dev.juyoung.bettercubiclod.UndergroundSlabWindow;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(PlacedFeature.class)
abstract class UndergroundSlabAnchorMixin {
    @Unique private static final ResourceLocation bettercubiclod$slabs =
            ResourceLocation.fromNamespaceAndPath("terrain_slabs","slab_feature");

    // Before ConfiguredFeature.place enters BCC's windowedPlace wrapper.
    // Keep the original generator, order, XZ owner, random context and filters.
    @WrapMethod(method="placeWithContext")
    private boolean bettercubiclod$slabWindow(PlacementContext context, RandomSource random,
                                               BlockPos pos, Operation<Boolean> original) {
        PlacedFeature feature=(PlacedFeature)(Object)this;
        if (feature.placement().isEmpty() && feature.feature().is(bettercubiclod$slabs)
                && context.getLevel() instanceof CubeGenRegion region
                && region.center() instanceof CubeScratchChunk scratch
                && TerrainDimensions.isCubicTerrain(region.getLevel())) {
            var window=UndergroundSlabWindow.begin(region,scratch,pos);
            if (window!=null) {
                try {
                    return original.call(context,random,pos.atY(window.minY()+1));
                } finally {
                    window.end();
                }
            }
        }
        return original.call(context,random,pos);
    }
}
