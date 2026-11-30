package com.github.xandergos.terraindiffusionmc.pipeline;

import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class ExternalConditioningMapTest {
    public static void main(String[] args) throws Exception {
        Path folder = Files.createTempDirectory(Path.of(args[0]), "tdcm-");
        Path file = folder.resolve("-42.tdcm");
        if (ExternalConditioningMap.open(file, -42) != null) throw new AssertionError("absent map");
        write(file, 0);
        var map = ExternalConditioningMap.open(file, -42);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        if (!map.fingerprint().equals("tdcm-v1:" + hash)) throw new AssertionError("fingerprint");
        float[][][] values = new float[5][7][9];
        map.overlay(values, -6, -10, 9, 7);
        close(values[0][1][2], -10);
        close(values[0][1][4], 0);
        close(values[0][3][4], 10);
        close(values[3][3][3], 912.5f);
        close(values[2][5][6], 1022);
        close(values[1][1][1], 0);
        close(values[1][6][6], 0);
        try {
            ExternalConditioningMap.open(file, 42);
            throw new AssertionError("accepted incorrect seed");
        } catch (IllegalStateException expected) {}
        write(file, 1);
        var feather = ExternalConditioningMap.open(file, -42);
        if (feather.fingerprint().equals(map.fingerprint())) throw new AssertionError("changed bytes shared an identity");
        values = new float[5][7][9];
        feather.overlay(values, -6, -10, 9, 7);
        close(values[3][1][2], 0);
        close(values[3][2][3], 453.75f);
        close(values[3][3][4], 915);
        Files.write(file, new byte[] { 1 }, java.nio.file.StandardOpenOption.APPEND);
        try {
            ExternalConditioningMap.open(file, -42);
            throw new AssertionError("accepted trailing data");
        } catch (IllegalStateException expected) {}
        System.out.println("ExternalConditioningMapTest: PASS");
    }

    private static void write(Path file, int feather) throws Exception {
        try (var out = new DataOutputStream(Files.newOutputStream(file))) {
            out.writeInt(0x5444434d);
            out.writeInt(1);
            out.writeLong(-42);
            for (int field : new int[]{-4, -9, 2, 3, 3, feather}) out.writeInt(field);
            for (int z = 0; z < 3; z++) for (int x = 0; x < 3; x++) {
                for (float channel : new float[]{-100 + 100*x + 100*z, 12+x+z, 1000+10*z+x, 900+10*z+5*x, 43+x})
                    out.writeFloat(channel);
            }
        }
    }

    private static void close(float actual, float expected) {
        if (Math.abs(actual - expected) > .001f) throw new AssertionError(actual + " != " + expected);
    }
}
