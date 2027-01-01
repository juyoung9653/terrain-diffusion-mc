package com.github.xandergos.terraindiffusionmc.world.structure;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

/** Placement-local: do not recolor palettes, resample the biome, or edit already generated chunks. */
public final class TemplateGroundProcessor extends StructureProcessor {
    private static final Set<Block> SOILS = TemplateGroundRules.SOILS.stream()
            .map(name -> BuiltInRegistries.BLOCK.get(ResourceLocation.withDefaultNamespace(name)))
            .collect(Collectors.toUnmodifiableSet());
    public static final TemplateGroundProcessor INSTANCE = new TemplateGroundProcessor();
    // SinglePoolElement knows the resource name; the generic StructureTemplate call does not.
    public static final TemplateGroundProcessor ROAD = new TemplateGroundProcessor();
    private TemplateGroundProcessor() {}

    @Override
    public List<StructureBlockInfo> finalizeProcessing(ServerLevelAccessor level, BlockPos offset, BlockPos pivot,
            List<StructureBlockInfo> source, List<StructureBlockInfo> placed, StructurePlaceSettings settings) {
        var clip = settings.getBoundingBox();
        if (this == ROAD || clip == null || source.size() != placed.size()) return placed;
        // Use the actual transformed palette after native processors. Do not touch columns
        // shared with buildings, farm beds or processor output, even underneath the floor.
        Set<Long> protectedColumns = new HashSet<>();
        List<Integer> soil = new ArrayList<>();
        for (int i=0; i<placed.size(); i++) {
            var info = placed.get(i);
            if (!clip.isInside(info.pos())) continue;
            var local = source.get(i);
            if (local.nbt() == null && info.nbt() == null && local.state() == info.state()) {
                if (info.state().isAir() || info.state().getBlock() instanceof BushBlock) continue;
                if (SOILS.contains(info.state().getBlock())) {
                    soil.add(i);
                    continue;
                }
            }
            protectedColumns.add(StructureTerrain.key(info.pos().getX(),info.pos().getZ()));
        }
        ArrayList<StructureBlockInfo> result = null;
        for (int i : soil) {
            var pos = placed.get(i).pos();
            if (protectedColumns.contains(StructureTerrain.key(pos.getX(),pos.getZ()))) continue;
            int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG,pos.getX(),pos.getZ()) - 1;
            if (pos.getY() != y && pos.getY() != y+1) continue;
            BlockPos ground = pos.atY(y);
            if (!clip.isInside(ground) || level.isOutsideBuildHeight(ground)) continue;
            var existing = level.getBlockState(ground);
            boolean natural = StructureTerrain.natural(existing);
            boolean protectedSurface = existing.is(Blocks.DIRT_PATH) || existing.is(Blocks.FARMLAND);
            boolean fill = pos.getY() > y;
            var action = TemplateGroundRules.action(pos.getY(),y,fill && level.getBlockState(pos).isAir(),
                    protectedSurface,natural,fill && natural && existing.isFaceSturdy(level,ground,Direction.UP));
            if (action == TemplateGroundRules.Action.NATIVE) continue;
            if (result == null) result = new ArrayList<>(placed);
            // Omit surface writes to retain the exact state. Copy it only for a supported
            // one-block fill; never recolor an unsupported ledge into falling sand/gravel.
            result.set(i,action == TemplateGroundRules.Action.KEEP ? null : new StructureBlockInfo(pos,existing,null));
        }
        if (result == null) return placed;
        result.removeIf(java.util.Objects::isNull);
        return result;
    }

    @Override protected StructureProcessorType<?> getType() {
        throw new UnsupportedOperationException("Template ground processor is placement-only");
    }
}
