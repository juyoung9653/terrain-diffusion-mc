package com.github.xandergos.terraindiffusionmc.pipeline;

import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Audit the real quantile transform, without evaluating any ONNX model. */
public final class ConditioningAudit {
    private static final long SEED = 8984794872968810960L;

    public static void main(String[] args) throws Exception {
        var original = new SyntheticMapFactory(SEED, false);
        var ranges = new SyntheticMapFactory(SEED, true);
        assert !original.proceduralRanges() && ranges.proceduralRanges();
        assert !original.conditioningFingerprint().equals(ranges.conditioningFingerprint());
        var a = original.sample(-256, -256, 256, 256);
        var b = ranges.sample(-256, -256, 256, 256);
        int ocean = 0, high = 0, lifted = 0, newHigh = 0;
        for (int z = 0; z < 512; z++) for (int x = 0; x < 512; x++) {
            float before = a[0][z][x], after = b[0][z][x];
            assert Float.isFinite(after) && (after < 0) == (before < 0);
            if (before < 0) ocean++;
            else assert after >= before : "a pre-existing highland was suppressed";
            if (before * Math.abs(before) >= -250 && before * Math.abs(before) <= 80) assert before == after;
            if (before >= 50) high++;
            if (after >= 50) newHigh++;
            if (after > before && before >= 0) lifted++;
        }
        assert newHigh > high && lifted > 1000 && lifted < (512 * 512 - ocean) / 2;
        System.out.printf("Synthetic conditioning only: ocean=%d, original >=2500m=%d, revised=%d, lifted=%d%n",
                ocean, high, newHigh, lifted);
        var part = ranges.sample(-87,-34,56,43);
        for (int ch = 0; ch < 5; ch++) for (int z = 0; z < 77; z++) for (int x = 0; x < 143; x++)
            assert part[ch][z][x] == b[ch][z + 222][x + 169] : "tile edge in field " + ch;

        Path map = ModelAssetManager.resolveAssetPath("conditioning/" + SEED + ".tdcm");
        Files.createDirectories(map.getParent());
        try (var out = new DataOutputStream(Files.newOutputStream(map, java.nio.file.StandardOpenOption.CREATE_NEW))) {
            out.writeInt(0x5444434d);
            out.writeInt(1);
            out.writeLong(SEED);
            for (int i : new int[]{-5,-5,2,7,7,2}) out.writeInt(i);
            for (int i = 0; i < 49; i++)
                for (float f : new float[]{1500, 6, 410, 920, 44}) out.writeFloat(f);
        }
        var custom = new SyntheticMapFactory(SEED, true);
        assert !custom.proceduralRanges();
        assert Arrays.deepEquals(new SyntheticMapFactory(SEED, false).sample(-20,-20,20,20),
                custom.sample(-20,-20,20,20)) : "external map, feather or fallback changed";
        System.out.println("ConditioningAudit passed");
    }
}

/** Test process uses temporary copies of the two configuration files only. */
final class ModelAssetManager {
    static Path resolveAssetPath(String name) { return Path.of(name); }
    static void ensureAssetsReady() {}
}
