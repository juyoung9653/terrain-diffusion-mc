package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.world.Realism;
import com.github.xandergos.terraindiffusionmc.world.ecology.Habitat.Fauna;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;

/** Only narrows already successful vanilla animal placements in the TD habitat. */
public final class WildlifeHabitat {
    private WildlifeHabitat() {}

    public static boolean allows(EntityType<?> type, WorldGenLevel level, BlockPos pos) {
        Fauna fauna = group(type);
        if (fauna == null || !Realism.enabled(level) || EcoGroundcoverFeature.ecologyPath(level, pos) == null)
            return true;
        var floor = level.getBlockState(pos.below());
        boolean wet = floor.is(Blocks.MUD) || floor.is(Blocks.MANGROVE_ROOTS);
        boolean snow = floor.is(BlockTags.ICE) || floor.is(Blocks.SNOW_BLOCK)
                || level.getBlockState(pos).is(Blocks.SNOW);
        int shade = 0, drops = 0, samples = 0;
        boolean water = false;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            BlockPos near = pos.relative(dir, 2);
            // SPAWN only requires BIOMES from neighbouring chunks. They may still lack terrain.
            if ((near.getX() >> 4) != (pos.getX() >> 4) || (near.getZ() >> 4) != (pos.getZ() >> 4)) continue;
            samples++;
            int x = near.getX(), z = near.getZ();
            int floorY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (Math.abs(floorY - pos.getY()) > 1) drops++;
            if (level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) > floorY + 1) shade++;
            if (Math.abs(floorY - pos.getY()) <= 2)
                water |= level.getFluidState(new BlockPos(x, floorY - 1, z)).is(FluidTags.WATER);
        }
        float chance = Habitat.suitability(fauna, Math.round(shade * 4f / samples),
                Math.round(drops * 4f / samples), water, wet, snow);
        // Keep neighbouring members of a herd together and leave the vanilla random stream alone.
        return FeatureEcologyMath.coordinateChance(level.getSeed(), Math.floorDiv(pos.getX(), 5),
                Math.floorDiv(pos.getZ(), 5), 0x48455244L + fauna.ordinal(), chance);
    }

    private static Fauna group(EntityType<?> type) {
        if (type == EntityType.COW || type == EntityType.SHEEP) return Fauna.GRAZER;
        if (type == EntityType.HORSE || type == EntityType.DONKEY) return Fauna.HORSE;
        if (type == EntityType.PANDA || type == EntityType.PARROT || type == EntityType.WOLF
                || type == EntityType.FOX) return Fauna.FOREST;
        if (type == EntityType.FROG) return Fauna.AMPHIBIAN;
        if (type == EntityType.POLAR_BEAR) return Fauna.POLAR;
        if (type == EntityType.RABBIT || type == EntityType.ARMADILLO) return Fauna.BURROWER;
        return null;
    }
}
