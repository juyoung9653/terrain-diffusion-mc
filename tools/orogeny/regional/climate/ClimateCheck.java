package com.github.xandergos.terraindiffusionmc.pipeline;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier.*;

/** Read actual pre-classification values saved by LocalTerrainProvider, with identical land on both sides. */
public final class ClimateCheck {
    private static void require(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static Sample slope(float high, float sun, float valley) {
        return selectRegional(-6, 4, high, .24f, 8, 340, 500,
                Float.POSITIVE_INFINITY, 0, .2f, valley, 0, .2f, sun).sample();
    }

    private static void test() {
        var south = slope(650, 1, 0);
        var north = slope(650, -1, 0);
        require(south.temperature() > north.temperature() && south.moisture() < north.moisture(), "exposure");
        require(slope(1600, 0, 0).temperature() < slope(500, 0, 0).temperature() - 5, "height");
        require(slope(650, 1, .6f).equals(slope(650, -1, .6f)), "shelter");
        int changedInside = 0, changedAcross = 0;
        for (int z = -128; z < 128; z++) for (int x = -128; x < 128; x++) {
            float t = -1.5f;
            boolean legacy = naturalSnowCover(x, z, 0, t, 0, false);
            boolean modern = naturalSnowCover(x, z, 0, t, 0, true);
            require(naturalIceCover(x, z, 0, t, 0, true) == modern, "snow and ice disagree");
            require(naturalSnowCover(x, z, 0, t, 0) == legacy, "legacy changed");
            require(naturalSnowCover(x & ~1, z & ~1, 0, t, 0) == legacy, "legacy grid");
            require(naturalSnowCover(2*x, 2*z, 0, t, 0) == modern, "not per column");
            if (naturalSnowCover(x+1, z, 0, t, 0, true) != modern) {
                if ((x & 1) == 0) changedInside++; else changedAcross++;
            }
        }
        require(Math.abs(changedAcross - changedInside) < 700 && changedInside > 15000, "2x2 grouping remains");
        System.out.printf("Passed exposure/height/shelter and 65536 snow/ice decisions, even/odd transitions %d/%d%n",
                changedInside, changedAcross);
    }

    private static boolean snow(int x, int z, float elevation, float retention, Sample sample, boolean perBlock) {
        return naturalSnowCover(x, z, elevation, sample.temperature(), retention, perBlock);
    }

    private static void compare(Path path, float spacing) throws IOException {
        Path result = path.resolveSibling(path.getFileName().toString().replace(".bin", "-view.bin"));
        Path separate = path.resolveSibling(path.getFileName().toString().replace(".bin", "-only-view.bin"));
        boolean climate = path.getFileName().toString().startsWith("climate");
        require(!result.equals(path), "expected *.bin input");
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path), 1<<20));
             var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(result), 1<<20));
             var one = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(separate), 1<<20))) {
            int x0 = in.readInt(), z0 = in.readInt(), w = in.readInt(), h = in.readInt(), step = in.readInt();
            require(w > 0 && h > 0 && step > 0 && Files.size(path) == 20L + 76L*w*h, "capture layout");
            for (int value : new int[]{x0,z0,w,h,step}) {
                out.writeInt(value);
                one.writeInt(value);
            }
            float[] halo = new float[9];
            int changed = 0, snowA = 0, snowB = 0, snowDither = 0;
            for (int j = 0; j < h; j++) for (int i = 0; i < w; i++) {
                int x = in.readInt(), z = in.readInt();
                require(x == x0 + i*step && z == z0 + j*step, "unexpected coordinate at " + x + "," + z);
                float elevation = in.readFloat(), slope = in.readFloat(), temperature = in.readFloat();
                float rain = in.readFloat(), region = in.readFloat(), distance = in.readFloat();
                float openWater = in.readFloat(), relief = in.readFloat(), valley = in.readFloat();
                float marine = in.readFloat(), alpine = in.readFloat(), retention = in.readFloat();
                halo[5] = in.readFloat(); halo[3] = in.readFloat();
                halo[7] = in.readFloat(); halo[1] = in.readFloat();
                int y = in.readInt();
                var a = select(x,z,elevation,slope,temperature,rain,region,distance,openWater,relief,valley,marine,alpine);
                var b = selectRegional(x,z,elevation,slope,temperature,rain,region,distance,openWater,relief,
                        valley,marine,alpine,sunExposure(halo,4,3,spacing));
                require(a.terrainBiomeId() == b.terrainBiomeId(), "coast changed");
                var old = a.sample();
                var next = b.sample();
                boolean oldSnow = snow(x,z,elevation,retention,old,false);
                boolean newSnow = snow(x,z,elevation,retention,next,true);
                if (old.biomeId() != next.biomeId()) changed++;
                if (oldSnow) snowA++;
                if (newSnow) snowB++;
                if (oldSnow != snow(x,z,elevation,retention,old,true)) snowDither++;
                out.writeShort(y);
                out.writeByte(old.biomeId());
                out.writeByte(next.biomeId());
                out.writeBoolean(oldSnow);
                out.writeBoolean(newSnow);
                one.writeShort(y);
                one.writeByte(old.biomeId());
                one.writeByte(climate ? next.biomeId() : old.biomeId());
                one.writeBoolean(oldSnow);
                one.writeBoolean(snow(x,z,elevation,retention,climate ? next : old,!climate));
            }
            require(in.read() == -1, "trailing data");
            System.out.printf("%s (%dx%d stride %d) changed labels %d snow %d -> %d, dither alone changed %d%n",
                    path.getFileName(), w,h,step,changed,snowA,snowB,snowDither);
        }
    }

    public static void main(String[] args) throws IOException {
        test();
        float spacing = Float.parseFloat(args[0]);
        for (int i = 1; i < args.length; i++) compare(Path.of(args[i]),spacing);
    }
}
