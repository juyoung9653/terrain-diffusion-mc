package com.github.xandergos.terraindiffusionmc.pipeline;

import java.util.Arrays;

/** Exercise actual cache, latent scheduling and crop code with batch-sensitive inference. */
public final class RiverPipelineOrderTest {
    private static float[] crop(WorldPipeline pipeline, int x) {
        return pipeline.getElevationCrop(-307, x - 307, 563, x + 563, 0, x, 256, x + 256);
    }

    private static float[][] plane(int row, int col, int height, int width) {
        float[][] values = new float[height][width];
        for (int r = 0; r < height; r++) for (int c = 0; c < width; c++)
            values[r][c] = (float)Math.sin((row + r) * 0.17 + (col + c) * 0.31);
        return values;
    }

    private static void compareCrop(int size, int row, int col, int side, boolean interior) {
        int low = size / 8;
        float[] full = ExactLaplacianCrop.decode(size, size, low, low, row, col, side, side, 5f,
                RiverPipelineOrderTest::plane, RiverPipelineOrderTest::plane);
        float[] actual = ExactLaplacianCrop.decode(size, size, low, low, row, col, side, side, 5f,
                true, RiverPipelineOrderTest::plane, (r, c, h, w) -> {
                    if (interior) assert h < low && w < low;
                    else assert r == 0 && c == 0 && h == low && w == low;
                    return plane(r, c, h, w);
                });
        for (int i = 0; i < full.length; i++)
            assert Float.floatToRawIntBits(full[i]) == Float.floatToRawIntBits(actual[i]) : i;
    }

    private static void profileSwitch(long seed) {
        PipelineModels models = new PipelineModels();
        try (var main = new WorldPipeline(seed, models, 2); var other = new WorldPipeline(seed, models, 3)) {
            float[] previous = crop(main, 0);
            WorldPipeline previousRiver = main.riverInputs();
            main.setSeed(seed, 3);
            assert main.riverInputs() != previousRiver;
            models.net.largest = 0;
            float[] wide = main.get(-29, -37, 248, 277, true)[0];
            var replay = main.realismInput(0, 0, 211, 245);
            float[] expected = replay.apply(RealisticTerrain.Settings.DEFAULT);
            assert Arrays.equals(expected, main.getElevationCrop(-450, -860, 478, 730, 0, 0, 211, 245));
            assert Arrays.equals(expected, main.riverInputs().get(0, 0, 211, 245, false)[0]);
            crop(other, 256);
            assert Arrays.equals(expected, other.get(0, 0, 211, 245, false)[0]);
            for (int z = 0; z < 211; z++) for (int x = 0; x < 245; x++)
                assert wide[(z + 29) * 314 + x + 37] == expected[z * 245 + x] : "seam at " + x + ", " + z;
            assert models.net.largest == 1;
            WorldPipeline profile3 = main.riverInputs();
            main.setSeed(seed, 4);
            assert main.riverInputs() != profile3;
            float[][] terrain = main.surface(0, 0, 211, 245, true, true);
            assert terrain.length == 3 && terrain[2].length == terrain[0].length;
            assert main.get(0, 0, 211, 245, true).length == 2;
            assert Arrays.equals(terrain[0], main.riverInputs().get(0, 0, 211, 245, false)[0]);
            assert Arrays.equals(terrain[0], main.getElevationCrop(-450, -860, 478, 730, 0, 0, 211, 245));
            WorldPipeline profile4 = main.riverInputs();
            main.setSeed(seed, 5);
            assert main.riverInputs() != profile4;
            assert main.realismInput(0, 0, 211, 245).regionalStrata();
            float[][] regional = main.surface(0, 0, 211, 245, true, true);
            assert regional.length == 3 && Arrays.equals(regional[2], terrain[2]);
            assert Arrays.equals(regional[0], main.riverInputs().get(0, 0, 211, 245, false)[0]);
            assert Arrays.equals(regional[0], main.getElevationCrop(-450, -860, 478, 730, 0, 0, 211, 245));
            main.setSeed(seed, 4);
            assert !main.realismInput(0, 0, 211, 245).regionalStrata();
            assert Arrays.deepEquals(terrain, main.surface(0, 0, 211, 245, true, true));
            main.setSeed(seed, 3);
            assert Arrays.equals(expected, main.surface(0, 0, 211, 245, true, true)[0]);
            assert main.surface(0, 0, 211, 245, true, true).length == 2;
            main.setSeed(seed, 2);
            assert Arrays.equals(previous, crop(main, 0)) : "legacy profile did not recover";
        }
    }

    public static void main(String[] args) {
        compareCrop(976, 360, 360, 256, true);
        compareCrop(976, 359, 359, 258, true);
        compareCrop(944, 344, 344, 256, true);
        compareCrop(976, 121, 419, 117, true);
        compareCrop(976, 0, 360, 256, false);
        compareCrop(976, 360, 720, 256, false);
        long seed = 8984794872968810960L;
        profileSwitch(seed);
        for (String mode : new String[]{"blended", "one_step", "local_two_step"}) {
            System.setProperty("td.inference.latentSampler", mode);
            PipelineModels models = new PipelineModels();
            try (var a = new WorldPipeline(seed, models); var b = new WorldPipeline(seed, models)) {
                float[] before = crop(a, 0);
                crop(b, 256);
                assert !Arrays.equals(before, crop(b, 0)) : "fixture must detect batch order";
                assert models.net.largest == 4;
                long windows = a.getTotalComputedWindowCount();
                models.net.largest = 0;
                var river = a.riverInputs();
                assert river != a && river == a.riverInputs() && river.getTotalComputedWindowCount() == 0;
                float[] left = crop(river, 0), right = crop(river, 256);
                assert Arrays.equals(right, crop(b.riverInputs(), 256)) : mode;
                assert Arrays.equals(left, crop(b.riverInputs(), 0)) : mode;
                assert models.net.largest == 1 && a.getTotalComputedWindowCount() == windows;
                a.setSeed(seed + 1);
                assert a.riverInputs() != river && a.riverInputs().getSeed() == seed + 1;
                assert !Arrays.equals(left, crop(a.riverInputs(), 0));
            }
            assert models.closes == 0;
        }
        System.out.println("RiverPipelineOrderTest passed");
    }
}

final class PipelineModels {
    record MemoryPlan(boolean offload) {}
    MemoryPlan memoryPlan() { return new MemoryPlan(false); }
    final OnnxModel net = new OnnxModel();
    int closes;
    OnnxModel getCoarseModel() { return net; }
    OnnxModel getBaseModel() { return net; }
    OnnxModel getDecoderModel() { return net; }
    void closeModels() { closes++; }
}

final class OnnxModel {
    int largest;
    static String getResolvedInferenceProvider() { return "fixture"; }
    String sourceFingerprint() { return "fixture"; }

    float[] runModel(float[] input, long[] shape, float[] labels, float[][] cond, long[][] dims) {
        int batch = (int)shape[0], size = (int)shape[2];
        if (shape[1] == 11) return new float[6 * size * size];
        if (cond == null) return new float[size * size];
        largest = Math.max(largest, batch);
        int stride = 5 * size * size;
        float[] out = new float[batch * stride];
        for (int b = 0; b < batch; b++)
            Arrays.fill(out, b * stride, (b + 1) * stride, 0.05f * batch + 0.02f * b);
        return out;
    }
}

final class ModelAssetManager {
    static java.nio.file.Path resolveAssetPath(String path) { throw new AssertionError(path); }
}

final class SyntheticMapFactory {
    private final boolean realistic;
    SyntheticMapFactory(long seed, boolean realistic) { this.realistic = realistic; }
    boolean proceduralRanges() { return realistic; }
    String conditioningFingerprint() { return "fixture"; }
    float[][][] sample(int x, int z, int x2, int z2) { return new float[5][z2 - z][x2 - x]; }
}

final class WorldPipelineModelConfig {
    static float nativeResolution() { return 30; }
    static float[] coarseMeans() { return new float[6]; }
    static float[] coarseStds() { return new float[]{1, 1, 1, 1, 1, 1}; }
    static float[] conditioningSnr() { return new float[]{1, 1, 1, 1, 1}; }
    static float[] histogramRaw() { return null; }
    static int latentCompression() { return 8; }
    static int coarsePooling() { return 1; }
    static float residualMean() { return 0; }
    static float residualStd() { return 1; }
}
