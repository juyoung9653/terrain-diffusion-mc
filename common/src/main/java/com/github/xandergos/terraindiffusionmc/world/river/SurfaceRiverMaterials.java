package com.github.xandergos.terraindiffusionmc.world.river;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

/** Surface treatment for a column accepted by the surface-river carver. */
public final class SurfaceRiverMaterials {
    private static final ResourceLocation DESERT =
            ResourceLocation.fromNamespaceAndPath("terrain-diffusion-mc", "ecology/desert");

    private SurfaceRiverMaterials() { }

    public static BlockState bed(BlockState original, long seed, int x, int z,
                                 SurfaceRiverPlan.Sample sample, boolean solidSupport) {
        var column = sample.column();
        if (!column.active() || column.waterY() <= column.groundY()) return original;
        int depth = column.waterY() - column.groundY();
        double patch = SurfaceRiverHydraulics.patch(seed, x, z);
        return material(SurfaceRiverHydraulics.bed(sample.slope(), depth, sample.normalizedOffset(), patch),
                original, solidSupport);
    }

    public static BlockState bank(BlockState original, long seed, int x, int z,
                                  SurfaceRiverPlan.Sample sample, boolean solidSupport) {
        var column = sample.column();
        if (!column.active() || column.waterY() != Integer.MIN_VALUE) return original;
        double patch = SurfaceRiverHydraulics.patch(seed, x, z);
        return material(SurfaceRiverHydraulics.bank(sample.slope(), column.originalGroundY() - column.groundY(), patch),
                original, solidSupport);
    }

    /** Fine deposits collect offshore. Sandy shallows and exposed rock survive at the margins. */
    static BlockState lakeBed(BlockState original, long seed, int x, int z, int scale, int depth, int delta) {
        if (delta > 0 && depth <= 4 * scale) {
            if (delta >= 65) return Blocks.GRAVEL.defaultBlockState();
            if (delta >= 24) return Blocks.SAND.defaultBlockState();
        }
        double patch = SurfaceRiverHydraulics.patch(seed, x, z, scale);
        if (depth > (1 + 2 * patch) * scale) return Blocks.CLAY.defaultBlockState();
        if (original.is(Blocks.SAND) || original.is(Blocks.RED_SAND)
                || patch > .66 && original.is(BlockTags.BASE_STONE_OVERWORLD)) return original;
        if (patch < .20) return Blocks.SAND.defaultBlockState();
        return (patch > .85 ? Blocks.CLAY : Blocks.GRAVEL).defaultBlockState();
    }

    static BlockState bedV2(BlockState original, long seed, int x, int z,
                            SurfaceRiverPlan.Sample sample, boolean solidSupport, double speed) {
        double patch = SurfaceRiverHydraulics.patch(seed, x, z, sample.scale());
        var sediment = SurfaceRiverHydraulics.bedV2(sample.slope(), speed, sample.normalizedOffset(), sample.bend(), patch);
        return bedMaterial(original, solidSupport, sediment, patch);
    }

    static BlockState bedV5(BlockState original, long seed, int x, int z,
                            SurfaceRiverPlan.Sample sample, boolean solidSupport, double speed) {
        int depth = sample.column().waterY() - sample.column().groundY();
        var sediment = sample.rockLedge() ? SurfaceRiverHydraulics.Sediment.ROCK
                : SurfaceRiverMorphology.bedMaterial(seed, x, z, sample.scale(), depth,
                        sample.slope(), speed, sample.normalizedOffset(), sample.bend());
        return bedMaterial(original, solidSupport, sediment, SurfaceRiverHydraulics.patch(seed, x, z, sample.scale()));
    }

    static BlockState bedV7(BlockState original, long seed, int x, int z,
                            SurfaceRiverPlan.Sample sample, boolean solidSupport, double speed) {
        int depth = sample.column().waterY() - sample.column().groundY();
        var sediment = SurfaceRiverChannel.material(seed, x, z, sample, depth, speed);
        return bedMaterial(original, solidSupport, sediment, SurfaceRiverHydraulics.patch(seed, x, z, sample.scale()));
    }

    private static BlockState bedMaterial(BlockState original, boolean solidSupport,
                                          SurfaceRiverHydraulics.Sediment sediment, double patch) {
        if (sediment == SurfaceRiverHydraulics.Sediment.ROCK) {
            if (original.is(BlockTags.BASE_STONE_OVERWORLD)) return original;
            return (patch < .24 ? Blocks.COBBLESTONE : Blocks.STONE).defaultBlockState();
        }
        return material(sediment, original, solidSupport);
    }

    static BlockState bankV2(BlockState original, long seed, int x, int z,
                             SurfaceRiverPlan.Sample sample, boolean solidSupport, int cut) {
        double patch = SurfaceRiverHydraulics.patch(seed, x, z, sample.scale());
        return material(SurfaceRiverHydraulics.bankV2(sample.slope(), cut,
                sample.normalizedOffset(), sample.bend(), patch), original, solidSupport);
    }

    static BlockState bankV5(BlockState original, long seed, int x, int z,
                             SurfaceRiverPlan.Sample sample, boolean solidSupport, int cut) {
        return material(SurfaceRiverMorphology.bankMaterial(seed, x, z, sample.scale(), cut,
                sample.slope(), sample.normalizedOffset(), sample.bend()), original, solidSupport);
    }

    static BlockState bankV6(BlockState original, long seed, int x, int z,
                             SurfaceRiverPlan.Sample sample, boolean solidSupport, int cut) {
        var sediment = SurfaceRiverShore.material(seed, x, z, sample, cut);
        return bedMaterial(original, solidSupport, sediment, SurfaceRiverHydraulics.patch(seed, x, z, sample.scale()));
    }

    // TD desert soil is still dirt at CARVERS. The later ecology pass paints
    // exposed soil into sand, but cannot reach the lining under gravel.
    static boolean sandyBank(ChunkAccess chunk, BlockState original, int x, int floor, int z) {
        return original.is(Blocks.SAND) || original.is(Blocks.RED_SAND)
                || original.is(BlockTags.DIRT) && chunk.getNoiseBiome(x >> 2, floor >> 2, z >> 2).is(DESERT);
    }

    static SurfaceRiverHydraulics.Sediment bankSediment(long seed, int x, int z, SurfaceRiverPlan.Sample sample,
                                                        int cut, boolean sandyBank, int cliffHeight) {
        var sediment = SurfaceRiverChannel.bankMaterial(seed, x, z, sample, cut);
        if (cliffHeight > 1 && sediment == SurfaceRiverHydraulics.Sediment.GRAVEL) {
            // A shallow cut near the crest still carries the hillside's soil.
            // Deeper incisions expose the rock face instead of a gravel stair.
            return 2 * cut < cliffHeight ? SurfaceRiverHydraulics.Sediment.ORIGINAL
                    : SurfaceRiverHydraulics.Sediment.ROCK;
        }
        if (sandyBank && sediment == SurfaceRiverHydraulics.Sediment.GRAVEL && !sample.rapids()) {
            // Continue only the coarser parts of submerged shoals onto the bank.
            double gravel = SurfaceRiverChannel.shoalPatch(seed, x, z, sample.scale());
            double shelter = sample.normalizedOffset() * sample.bend() + sample.deposition();
            double energy = SurfaceRiverMorphology.smooth(.01, .06, sample.slope());
            if (gravel < .56 + .13 * shelter - .38 * energy)
                sediment = SurfaceRiverHydraulics.Sediment.SAND;
        }
        return sediment;
    }

    static BlockState bankV7(BlockState original, long seed, int x, int z, SurfaceRiverPlan.Sample sample,
                             boolean solidSupport, SurfaceRiverHydraulics.Sediment sediment, boolean sandyBank) {
        if (sandyBank && sediment == SurfaceRiverHydraulics.Sediment.SAND && original.is(Blocks.RED_SAND))
            return (solidSupport ? Blocks.RED_SAND : Blocks.RED_SANDSTONE).defaultBlockState();
        return bedMaterial(original, solidSupport, sediment, SurfaceRiverHydraulics.patch(seed, x, z, sample.scale()));
    }

    private static BlockState material(SurfaceRiverHydraulics.Sediment sediment, BlockState original,
                                       boolean solidSupport) {
        return switch (sediment) {
            case ORIGINAL -> original;
            case CLAY -> Blocks.CLAY.defaultBlockState();
            case SAND -> (solidSupport ? Blocks.SAND : Blocks.SANDSTONE).defaultBlockState();
            case GRAVEL -> (solidSupport ? Blocks.GRAVEL : Blocks.STONE).defaultBlockState();
            case ROCK -> Blocks.COBBLESTONE.defaultBlockState();
            case COARSE_DIRT -> Blocks.COARSE_DIRT.defaultBlockState();
        };
    }
}
