package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.BroadEcologyClimate;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.ClimateWindow;
import com.github.xandergos.terraindiffusionmc.pipeline.ShoreClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.RealisticTerrain;

import java.io.*;

/** Climate potential on the exact archived surface. There are no blocks, structures or river cuts. */
final class ClimatePreview {
    private record Region(int x0, int z0, int n, float[] root, float[] heat, float[] rain) {
        static Region read(DataInputStream in, int x, int z, int n) throws IOException {
            float[] root = readPlane(in, n);
            // RangeSurvey stored signed metres instead of the original signed square root.
            for (int i = 0; i < root.length; i++)
                root[i] = Math.copySign((float) Math.sqrt(Math.abs(root[i])), root[i]);
            readPlane(in, n); // second height field, unused by ecological climate
            return new Region(x, z, n, root, readPlane(in, n), readPlane(in, n));
        }

        BroadEcologyClimate window(int x, int z, int side) {
            return new BroadEcologyClimate(root, heat, rain, new float[n*n],
                    z0, x0, n, n, z, x, z+side, x+side, 1, 256);
        }
    }

    public static void main(String[] args) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(System.in));
             var out = new BufferedOutputStream(System.out)) {
            long seed = in.readLong();
            int cx = in.readInt(), cz = in.readInt(), cells = in.readInt();
            var original = Region.read(in, cx, cz, cells);
            var realistic = Region.read(in, cx, cz, cells);
            for (int job = Integer.parseInt(args[0]); job > 0; job--) {
                int x = in.readInt(), z = in.readInt(), n = in.readInt();
                boolean local = in.readBoolean();
                var region = realistic.window(x, z, n);
                float[] before = readPlane(in, n);
                float[] erosionTemp = local ? readPlane(in, n) : null;
                float[] erosionRain = local ? readPlane(in, n) : null;
                float[] after = readPlane(in, n);
                out.write(classify(seed, x, z, n, before, local ? region : original.window(x, z, n), false));
                out.write(classify(seed, x, z, n, after, region, true));
                if (local) for (int i = 0; i < n*n; i++) {
                    var b = region.sample(x+i%n, z+i/n);
                    // Check the archive against WorldPipeline.realismInput. Never apply
                    // the independent lapse correction to that already adjusted plane.
                    float expected = b.temperature() - .006f * (Math.max(0, before[i]) - b.elevation());
                    if (Math.abs(expected - erosionTemp[i]) > .01f
                            || Math.abs(Math.max(0, b.precipitation()) - erosionRain[i]) > .1f)
                        throw new IOException("Mismatched regional climate at " + (x+i%n) + ", " + (z+i/n));
                }
            }
            if (in.read() != -1) throw new IOException("Unexpected climate input");
        }
    }

    private static float[] readPlane(DataInputStream in, int n) throws IOException {
        float[] a = new float[n*n];
        for (int i = 0; i < a.length; i++) {
            a[i] = in.readFloat();
            if (!Float.isFinite(a[i])) throw new IOException("Non-finite source value");
        }
        return a;
    }

    private static byte[] classify(long seed, int x0, int z0, int n, float[] metres,
                                   BroadEcologyClimate region, boolean compare) {
        short[][] height = new short[n][n];
        for (int i = 0; i < metres.length; i++)
            height[i/n][i%n] = (short) Math.clamp((int) Math.floor(metres[i]), -32768, 32767);
        var window = new ClimateWindow(seed, x0, z0, n, metres);
        byte[] bytes = new byte[n*n*(compare ? 6 : 5)];
        for (int r = 0; r < n; r++) for (int c = 0; c < n; c++) {
            int i = r*n+c, j = 5*i;
            var b = region.sample(x0+c, z0+r);
            var selection = window.select(i, x0+c, z0+r, metres[i], b);
            var s = selection.sample();
            float retention = window.retention[i];
            bytes[j] = temperature(s.temperature());
            bytes[j+1] = unit(s.moisture() * .5f);
            bytes[j+2] = unit(EcologyClassifier.naturalSnowCoverage(s.temperature(), retention));
            bytes[j+3] = (byte) surface(selection, retention, height, c, r, seed, x0+c, z0+r);
            bytes[j+4] = unit(s.treeCover());
            if (compare) bytes[5*n*n+i] = temperature(EcologyClassifier.localTemperature(
                    metres[i], b.temperature(), b.elevation()));
        }
        return bytes;
    }

    private static final int SOIL = 0, GRAVEL = 16, SAND = 32, MORAINE = 64, ICE = 128, FIRN = 192, ROCK = 255;

    // Ecological shore, glacier and soil rules predict the substrate. The game also
    // checks placed blocks, quart biome boundaries, wet channels and structure protection.
    private static int surface(EcologyClassifier.Selection selection, float retention, short[][] height,
                               int c, int r, long seed, int x, int z) {
        int h = height[r][c];
        var s = selection.sample();
        if (s.biomeId() == 0) return switch (selection.terrainBiomeId()) {
            case ShoreClassifier.SHINGLE -> GRAVEL;
            case ShoreClassifier.BEACH, ShoreClassifier.SNOWY_BEACH -> SAND;
            case ShoreClassifier.STONY_SHORE -> ROCK;
            default -> SOIL; // underwater
        };
        var ice = GlacialSurface.column(s, retention, h, seed, x, z, 1);
        if (ice.thickness() > 0) return switch (ice.cap()) {
            case ICE, FISSURE -> ICE;
            case FIRN -> FIRN;
            case MORAINE -> MORAINE;
            case BEDROCK -> ROCK;
        };
        var material = FeatureEcologyMath.surfaceMaterial(s.temperature(), s.moisture(),
                s.slope(), s.treeCover(), h, seed, x, z, 1);
        int ground = switch (material) {
            case STONE -> ROCK;
            case GRAVEL -> GRAVEL;
            case SAND -> SAND;
            default -> SOIL;
        };
        // WeatheredSurface only shapes dry uplands above the sea-level block.
        int topY = 62 + Math.floorDiv(h, 30);
        if (topY <= 63 || s.biomeId() >= 20 || s.wetness() > .15f || s.marineInfluence() > .15f
                || ground == SAND && s.marineInfluence() >= .05f)
            return ground;
        float patch = FeatureEcologyMath.broadPatch(seed ^ 0x534150524F4CL, x, z, 10);
        // Preserve this model's existing mineral and glacier covers. Only an upland
        // soil palette suggesting stone can be replaced by a thin weathered cap.
        if (ground == ROCK && !CliffProfile.retainsSoil(s.biomeId(), s.slope(),
                s.temperature(), s.moisture(), patch)) return ROCK;
        var cliff = CliffProfile.at(height, c, r, 30, 1);
        if (cliff.talus(patch)) {
            int debris = Hillslope.at(height, c, r, 30).debrisHeight(s, seed, x, z, false);
            boolean moss = s.temperature() > 3 && s.moisture() > .9f && patch > .78f;
            return !moss && debris == 0 && cliff.fall() < .42f + .2f * patch ? GRAVEL : ROCK;
        }
        if (ground == SAND) return cliff.exposed(s.slope(), RealisticTerrain.rockHardness(seed, x, z, h), patch)
                ? ROCK : SAND;
        float hardness = CliffProfile.bedStrength(seed, x, z, h);
        if (cliff.weatheredDepth(s.slope(), s.temperature(), s.moisture(), hardness, patch,
                Hillslope.soilDepth(s, hardness, patch)) == 0) return ROCK;
        return ground == ROCK ? SOIL : ground;
    }

    private static byte temperature(float t) { return (byte) Math.clamp(Math.round(t * 2) + 128, 0, 255); }
    private static byte unit(float x) { return (byte) Math.clamp(Math.round(x * 255), 0, 255); }
}
