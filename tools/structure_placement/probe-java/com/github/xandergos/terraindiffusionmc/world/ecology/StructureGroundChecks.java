package com.github.xandergos.terraindiffusionmc.world.ecology;

import static com.github.xandergos.terraindiffusionmc.world.ecology.EcoSurfaceFeature.*;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.GenerationStep.Decoration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** Exercise the dry pass separately from native template processing. */
public final class StructureGroundChecks {
    public static void run() {
        var top = new BlockPos(1857, 77, 405);
        var box = new BoundingBox(1856, 77, 404, 1860, 81, 409);
        var street = new StructureProtection(box, null, Decoration.SURFACE_STRUCTURES, false);
        var early = new StructureProtection(box, Set.of(top.east().asLong()), Decoration.RAW_GENERATION, false);
        var unknown = new StructureProtection(box, null, Decoration.LOCAL_MODIFICATIONS, false);
        if (dryGround(List.of(street), top) != DryGround.SURFACE_ONLY
                || dryGround(List.of(street), top.west(2)) != DryGround.NORMAL
                || dryGround(List.of(early), top) != DryGround.SURFACE_ONLY
                || dryGround(List.of(street, early), top.east()) != DryGround.PROTECTED
                || dryGround(List.of(unknown, street), top) != DryGround.PROTECTED
                || dryGround(List.of(unknown), top.below(2)) != DryGround.SURFACE_ONLY
                || !intersectsStructureEnvelope(List.of(street), top)
                || !intersectsSedimentProtection(List.of(early), top))
            throw new AssertionError("Incorrect structure ground protection");

        var writes = new ArrayList<BlockPos>();
        var level = (WorldGenLevel) Proxy.newProxyInstance(StructureGroundChecks.class.getClassLoader(),
                new Class<?>[]{WorldGenLevel.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getBlockState" -> {
                        BlockPos pos = (BlockPos) args[0];
                        if (pos.equals(top.above().east())) yield Blocks.POPPY.defaultBlockState();
                        if (pos.equals(top.below())) yield Blocks.DIRT.defaultBlockState();
                        yield (pos.equals(top) ? Blocks.GRASS_BLOCK : Blocks.AIR).defaultBlockState();
                    }
                    case "setBlock" -> {
                        if (args[1] != Blocks.SAND.defaultBlockState()) throw new AssertionError("Not local sand");
                        yield writes.add((BlockPos) args[0]);
                    }
                    default -> throw new AssertionError("Unexpected dry ground query: " + method);
                });
        var turf = Blocks.GRASS_BLOCK.defaultBlockState();
        for (var block : List.of(Blocks.DIRT_PATH, Blocks.FARMLAND, Blocks.GRAVEL, Blocks.STONE_BRICKS))
            if (paintStructureGround(level, top, 77, block.defaultBlockState(), Blocks.SAND))
                throw new AssertionError("Repainted " + block);
        if (paintStructureGround(level, top, 78, turf, Blocks.SAND)
                || paintStructureGround(level, top.east(), 77, turf, Blocks.SAND)
                || paintStructureGround(level, top.west(), 77, turf, Blocks.SAND)
                || !paintStructureGround(level, top, 77, turf, Blocks.SAND)
                || !writes.equals(List.of(top))) throw new AssertionError("Unexpected surface writes: " + writes);
    }
}
