package com.github.xandergos.terraindiffusionmc.world;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider.HeightmapData;
import com.github.xandergos.terraindiffusionmc.hydrology.OrogenyWaterTile;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.Codec;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;


public class TerrainDiffusionDensityFunction implements DensityFunction {

    public static final MapCodec<TerrainDiffusionDensityFunction> CODEC =
            Codec.intRange(1, 2).optionalFieldOf("terrain_profile", 1)
                    .xmap(TerrainDiffusionDensityFunction::new, TerrainDiffusionDensityFunction::terrainProfile);

    public static final TerrainDiffusionDensityFunction INSTANCE =
            new TerrainDiffusionDensityFunction();

    private final int terrainProfile;

    public TerrainDiffusionDensityFunction() { this(1); }
    public TerrainDiffusionDensityFunction(int terrainProfile) {
        if (terrainProfile < 1 || terrainProfile > 2) throw new IllegalArgumentException("Unsupported terrain profile");
        this.terrainProfile = terrainProfile;
    }
    public int terrainProfile() { return terrainProfile; }
    private int height(short meters) {
        return HeightConverter.convertToMinecraftHeight(meters, WorldScaleManager.getCurrentScale(), terrainProfile);
    }

    @Override
    public double compute(DensityFunction.FunctionContext pos) {
        int x = pos.blockX();
        int z = pos.blockZ();
        int y = pos.blockY();

        int channelHeight = orogenyHeight(x, z);
        if (channelHeight != Integer.MIN_VALUE) return channelHeight - y;

        int sampledHeight = LocalTerrainProvider.scopedGroundHeight(x, z);
        if (sampledHeight != Integer.MIN_VALUE) {
            return height((short) sampledHeight) - y;
        }

        int tileSize = LocalTerrainProvider.sampleTileSize();
        int tileShift = Integer.numberOfTrailingZeros(tileSize);

        int tileX = x >> tileShift;
        int tileZ = z >> tileShift;

        int blockStartX = tileX << tileShift;
        int blockStartZ = tileZ << tileShift;

        int blockEndX = blockStartX + tileSize;
        int blockEndZ = blockStartZ + tileSize;

        HeightmapData data = LocalTerrainProvider.getInstance()
                .fetchGroundHeightmap(blockStartZ, blockStartX, blockEndZ, blockEndX);

        if (data == null || data.heightmap == null) {
            return 0.0;
        }

        int localX = Math.max(0, Math.min(data.width - 1, x - blockStartX));
        int localZ = Math.max(0, Math.min(data.height - 1, z - blockStartZ));

        int targetHeight = height(
                data.heightmap[localZ][localX]
        );

        return targetHeight - y;
    }

    private int orogenyHeight(int x, int z) {
        int recent = LocalTerrainProvider.recentDensityHeight(x, z, terrainProfile);
        if (recent != Integer.MIN_VALUE) return recent;
        OrogenyWaterTile tile = LocalTerrainProvider.getOrogenyWaterTile(x, z);
        if (tile == null) return Integer.MIN_VALUE;
        short surface = tile.surfaceY[z - tile.minZ][x - tile.minX];
        return surface == OrogenyWaterTile.NONE ? Integer.MIN_VALUE : surface + 1;
    }

    private static final class FillContext {
        int blockStartX, blockStartZ, blockEndX, blockEndZ;
        HeightmapData data;

        void update(int x, int z) {
            if (x < blockStartX || x >= blockEndX || z < blockStartZ || z >= blockEndZ) init(x, z);
        }

        void init(int x, int z) {
            int tileSize = LocalTerrainProvider.sampleTileSize();
            int tileShift = Integer.numberOfTrailingZeros(tileSize);

            int tileX = x >> tileShift;
            int tileZ = z >> tileShift;

            this.blockStartX = tileX << tileShift;
            this.blockStartZ = tileZ << tileShift;
            this.blockEndX = blockStartX + tileSize;
            this.blockEndZ = blockStartZ + tileSize;

            this.data = LocalTerrainProvider.getInstance()
                .fetchGroundHeightmap(blockStartZ, blockStartX, blockEndZ, blockEndX);
        }
    }

    @Override
    public void fillArray(double[] densities, DensityFunction.ContextProvider applier) {
        if (densities.length == 0) return;

        FillContext ctx = new FillContext();
        int previousX = 0, previousZ = 0, targetHeight = Integer.MIN_VALUE;
        for (int i = 0; i < densities.length; i++) {
            var pos = applier.forIndex(i);
            int x = pos.blockX(), z = pos.blockZ();
            if (i == 0 || x != previousX || z != previousZ) {
                previousX = x;
                previousZ = z;
                int channelHeight = orogenyHeight(x, z);
                if (channelHeight != Integer.MIN_VALUE) {
                    targetHeight = channelHeight;
                    densities[i] = targetHeight - pos.blockY();
                    continue;
                }
                int meters = LocalTerrainProvider.scopedGroundHeight(x, z);
                if (meters == Integer.MIN_VALUE) {
                    ctx.update(x, z);
                    HeightmapData data = ctx.data;
                    if (data != null && data.heightmap != null) {
                        int localX = Math.clamp(x - ctx.blockStartX, 0, data.width - 1);
                        int localZ = Math.clamp(z - ctx.blockStartZ, 0, data.height - 1);
                        meters = data.heightmap[localZ][localX];
                    }
                }
                targetHeight = meters == Integer.MIN_VALUE ? Integer.MIN_VALUE : height((short) meters);
            }
            densities[i] = targetHeight == Integer.MIN_VALUE ? 0.0 : targetHeight - pos.blockY();
        }
    }

    @Override
    public DensityFunction mapAll(DensityFunction.Visitor visitor) {
        return visitor.apply(this);
    }

    @Override
    public double minValue() {
        // Both profiles return an integer height minus the sample Y. The legacy
        // profile can also be sampled far above its surface in a tall dimension.
        return Integer.MIN_VALUE;
    }

    @Override
    public double maxValue() {
        return Integer.MAX_VALUE;
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return KeyDispatchDataCodec.of(CODEC);
    }
}
