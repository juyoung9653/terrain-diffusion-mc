package com.github.xandergos.terraindiffusionmc.diagnostic;

import com.github.xandergos.terraindiffusionmc.world.structure.TemplateGroundProcessor;
import java.lang.reflect.Proxy;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

/** Native processor chain against a read-only sand surface, without generating any chunks. */
final class TemplateGroundChecks {
    private static StructureBlockInfo at(int x,int y,Block block) {
        return new StructureBlockInfo(new BlockPos(x,y,0),block.defaultBlockState(),null);
    }

    static String run() {
        com.github.xandergos.terraindiffusionmc.world.ecology.StructureGroundChecks.run();
        var level=(ServerLevelAccessor)Proxy.newProxyInstance(TemplateGroundChecks.class.getClassLoader(),
                new Class<?>[]{ServerLevelAccessor.class},(proxy,method,args)->switch(method.getName()) {
                    case "getHeight" -> {
                        if ((int)args[1] > 8) throw new AssertionError("height read outside placement clip");
                        yield 65;
                    }
                    case "isOutsideBuildHeight" -> false;
                    case "getBlockState" -> {
                        BlockPos pos=(BlockPos)args[0];
                        if (pos.getX()>8) throw new AssertionError("block read outside placement clip");
                        yield (pos.getY()>64 ? Blocks.AIR : pos.getX()==7 ? Blocks.FARMLAND
                                : pos.getX()==8 ? Blocks.DIRT_PATH : Blocks.SAND).defaultBlockState();
                    }
                    default -> throw new AssertionError("Unexpected template ground query: "+method);
                });
        var source=List.of(at(0,64,Blocks.GRASS_BLOCK),at(1,65,Blocks.DIRT),at(2,63,Blocks.DIRT),
                at(3,64,Blocks.DIRT_PATH),at(4,64,Blocks.FARMLAND),at(5,64,Blocks.STONE_BRICKS),
                at(6,64,Blocks.SAND),at(6,65,Blocks.PISTON),at(7,64,Blocks.DIRT),at(8,65,Blocks.DIRT),
                at(9,64,Blocks.DIRT));
        var settings=new StructurePlaceSettings().setBoundingBox(new BoundingBox(0,0,0,8,128,0));
        var template=new StructureTemplate();
        var result=template.processBlockInfos(level,BlockPos.ZERO,BlockPos.ZERO,
                settings.copy().addProcessor(TemplateGroundProcessor.INSTANCE),source);
        var expected=List.of(at(1,65,Blocks.SAND),source.get(2),source.get(3),source.get(4),source.get(5),
                source.get(6),source.get(7),source.get(10));
        if (!result.equals(expected)) throw new AssertionError("Unexpected ground writes: "+result);
        if (!template.processBlockInfos(level,BlockPos.ZERO,BlockPos.ZERO,
                settings.copy().addProcessor(TemplateGroundProcessor.ROAD),source).equals(source))
            throw new AssertionError("Road template modified");
        return "passed";
    }
}
