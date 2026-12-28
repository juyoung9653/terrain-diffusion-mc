package com.github.xandergos.terraindiffusionmc.world.ecology;

import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.Sample;

import java.io.*;

/** A single chunk-aligned profile-6 window. Climate and wetland heights come from LocalTerrainProvider. */
public final class FreshForest {
    public static void main(String[] args) throws IOException {
        try (var input = new FileInputStream(args[0])) {
            simulate(input, System.out, java.util.Arrays.copyOfRange(args, 1, args.length));
        }
    }

    public static void simulate(InputStream source, OutputStream target, String[] densities) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(source));
             var out = new PrintStream(new BufferedOutputStream(target))) {
            long seed = in.readLong();
            int x0 = in.readInt(), z0 = in.readInt(), n = in.readInt(), area = n*n;
            var trees = ForestSimulation.readTrees(in);
            var samples = new Sample[area];
            int stride = in.readInt();
            short[][] height = new short[stride][stride];
            for (var row : height) for (int col = 0; col < stride; col++) row[col] = in.readShort();
            short[] levels = new short[stride*stride];
            for (int i = 0; i < levels.length; i++) levels[i] = in.readShort();
            float[] slide = new float[area], recovery = new float[area];
            int[] ground = new int[area], depth = new int[area];
            float[] speed = new float[area];
            boolean[] river = new boolean[area], natural = new boolean[area], swamp = new boolean[area];
            boolean[] scrub = new boolean[area], dirtChange = new boolean[area];
            String[] paths = new String[area], rootPaths = new String[area];
            boolean[] soil = new boolean[area], sand = new boolean[area], dry = new boolean[area];
            for (int i = 0; i < area; i++) {
                ground[i] = in.readShort();
                depth[i] = in.readShort();
                int biome = in.readUnsignedByte(), support = in.readUnsignedByte();
                paths[i] = biomePath(in.readUnsignedByte());
                rootPaths[i] = biomePath(in.readUnsignedByte());
                natural[i] = in.readBoolean();
                river[i] = in.readBoolean();
                scrub[i] = in.readBoolean();
                dirtChange[i] = in.readBoolean();
                samples[i] = new Sample(biome, in.readFloat(), in.readFloat(), in.readFloat(),
                        in.readFloat(), in.readFloat(), in.readFloat());
                slide[i] = in.readFloat();
                speed[i] = in.readFloat();
                float retention = in.readFloat();
                int pad = (stride-n)/2;
                if (depth[i] > 0 && EcologyClassifier.naturalIceCover(x0+i%n, z0+i/n,
                        height[pad+i/n][pad+i%n], samples[i].temperature(), retention)) speed[i] = -1;
                recovery[i] = ForestFloor.treeRecovery(slide[i], Habitat.maturity(seed, x0+i%n, z0+i/n, 1));
                soil[i] = support == 1 || support == 2;
                sand[i] = support == 3;
                dry[i] = support == 1;
            }
            if (in.read() != -1) throw new IOException("Unexpected forest input bytes");
            boolean[] coast = new boolean[area], mangrove = new boolean[area];
            for (int i = 0; i < area; i++) {
                // A swamp oak can use exposed mud, but needs ground on all four sides.
                if (natural[i] && i%n > 0 && i%n < n-1 && i >= n && i < area-n) {
                    swamp[i] = true;
                    mangrove[i] = soil[i] && !dry[i] && samples[i].marineInfluence() >= .45f;
                    for (int j : new int[]{i-1, i+1, i-n, i+n}) {
                        swamp[i] &= natural[j] && ground[j]-depth[j] >= ground[i]-depth[i]-1;
                        mangrove[i] |= depth[j] > 0 && depth[j] <= 2 && speed[j] >= 0
                                && ground[i] <= ground[j] && ground[i] > ground[j]-depth[j];
                    }
                }
                if (!soil[i]) continue;
                var s = samples[i];
                boolean coastal = FeatureEcologyMath.coastalTropicalCanopy(s.temperature(), s.moisture(),
                        s.slope(), s.marineInfluence());
                if (coastal)
                    coast[i] = (i%n>0 && soil[i-1] && ground[i-1]==ground[i]
                            || i%n<n-1 && soil[i+1] && ground[i+1]==ground[i])
                            && (i>=n && soil[i-n] && ground[i-n]==ground[i]
                            || i<area-n && soil[i+n] && ground[i+n]==ground[i]);
            }
            var layer = new ForestReplay.Layers(dry, levels, stride, depth, speed, river, paths, rootPaths,
                    sand, slide, natural, scrub, dirtChange, coast, mangrove, swamp, soil, height, recovery);
            var forest = new ForestSimulation(seed, x0, z0, n, trees, ground, soil, dry, swamp,
                    height, samples, recovery, new TreePlacement(layer));
            out.println(String.join(" ", EcologyClassifier.BIOMES));
            for (String density : densities) {
                forest.grow("fresh", true, Float.parseFloat(density), out);
                out.println("end");
            }
            if (out.checkError()) throw new IOException("Could not write forest output");
        }
    }

    private static String biomePath(int id) {
        return id == 0 ? "" : "ecology/" + EcologyClassifier.BIOMES.get(id-1);
    }

}
