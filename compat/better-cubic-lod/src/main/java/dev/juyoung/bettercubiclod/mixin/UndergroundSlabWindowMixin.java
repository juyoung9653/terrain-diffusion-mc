package dev.juyoung.bettercubiclod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.juyoung.bettercubiclod.UndergroundSlabWindow;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets="net.countered.terrainslabs.generation.SlabFeature",remap=false)
abstract class UndergroundSlabWindowMixin {
    @WrapOperation(method="generateSlabs",at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/WorldGenLevel;getMinBuildHeight()I"))
    private int bettercubiclod$low(WorldGenLevel level,Operation<Integer> original) {
        var window=UndergroundSlabWindow.active(level);
        if (window==null) return original.call(level);
        window.scan();
        return window.minY();
    }

    @WrapOperation(method="generateSlabs",at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/WorldGenLevel;getHeight(Lnet/minecraft/world/level/levelgen/Heightmap$Types;II)I"))
    private int bettercubiclod$high(WorldGenLevel level,Heightmap.Types type,int x,int z,
                                     Operation<Integer> original) {
        int real=original.call(level,type,x,z);
        var window=UndergroundSlabWindow.active(level);
        // Keep the mod's (y == real-1) surface test false for interior blocks.
        return window==null ? real : Math.min(real,window.maxY()+2);
    }

    @WrapOperation(method="setBlockState",at=@At(value="INVOKE",
            target="Lnet/minecraft/world/level/LevelAccessor;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"))
    private boolean bettercubiclod$ownWrites(LevelAccessor level, BlockPos pos, BlockState state,
                                               int flags, Operation<Boolean> original) {
        var window=UndergroundSlabWindow.active(level);
        if (window!=null && !window.permits(pos,state)) return false;
        boolean changed=original.call(level,pos,state,flags);
        if (changed && window!=null) window.wrote();
        return changed;
    }
}
