package com.github.xandergos.terraindiffusionmc.pipeline;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** A finite, non-wrapping tile on the coarse model grid. Files are big-endian and row-major. */
final class ExternalConditioningMap {
    private static final int CHANNELS = 5;
    private static final int MAX_CELLS = 4 * 1024 * 1024;
    private static final float[] MIN = {-12000, -90, 0, 0, 0};
    private static final float[] MAX = {10000, 60, 4000, 25000, 600};
    private final int x0, z0, step, width, height, feather;
    private final float[] samples;
    private final String fingerprint;

    private ExternalConditioningMap(DataInputStream input, MessageDigest digest, long seed) throws IOException {
        if (input.readInt() != 0x5444434d || input.readInt() != 1 || input.readLong() != seed)
            throw new IOException("Expected TDCM version 1 for world seed " + seed);
        x0 = input.readInt();
        z0 = input.readInt();
        step = input.readInt();
        width = input.readInt();
        height = input.readInt();
        feather = input.readInt();
        long cells = (long) width * height;
        if (step < 1 || width < 2 || height < 2 || cells > MAX_CELLS || feather < 0
                || 2L * feather >= Math.min(width, height))
            throw new IOException("Invalid conditioning grid dimensions");
        samples = new float[(int) cells * CHANNELS];
        for (int i = 0; i < samples.length; i++) {
            float value = input.readFloat();
            if (!Float.isFinite(value) || value < MIN[i % CHANNELS] || value > MAX[i % CHANNELS])
                throw new IOException("Invalid conditioning value at index " + i);
            samples[i] = value;
        }
        if (input.read() != -1) throw new IOException("Unexpected trailing conditioning data");
        fingerprint = "tdcm-v1:" + HexFormat.of().formatHex(digest.digest());
    }

    static ExternalConditioningMap open(Path path, long seed) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DataInputStream(new DigestInputStream(
                    new BufferedInputStream(Files.newInputStream(path)), digest))) {
                return new ExternalConditioningMap(input, digest, seed);
            }
        } catch (NoSuchFileException absent) {
            return null;
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Cannot load external conditioning grid " + path, failure);
        }
    }

    String fingerprint() { return fingerprint; }

    void overlay(float[][][] target, int startX, int startZ, int countX, int countZ) {
        for (int z = 0; z < countZ; z++) {
            double gz = ((long) startZ + z - z0) / (double) step;
            if (gz < 0 || gz > height - 1) continue;
            int iz = Math.min((int) gz, height - 2);
            double tz = gz - iz;
            for (int x = 0; x < countX; x++) {
                double gx = ((long) startX + x - x0) / (double) step;
                if (gx < 0 || gx > width - 1) continue;
                int ix = Math.min((int) gx, width - 2);
                double tx = gx - ix;
                double edge = Math.min(Math.min(gx, width - 1 - gx), Math.min(gz, height - 1 - gz));
                double weight = feather == 0 ? 1 : Math.min(1, edge / feather);
                weight = weight * weight * (3 - 2 * weight);
                if (weight == 0) continue;
                int nw = (iz * width + ix) * CHANNELS;
                int sw = nw + width * CHANNELS;
                for (int channel = 0; channel < CHANNELS; channel++) {
                    double north = (1 - tx) * samples[nw + channel] + tx * samples[nw + CHANNELS + channel];
                    double south = (1 - tx) * samples[sw + channel] + tx * samples[sw + CHANNELS + channel];
                    float value = (float) ((1 - tz) * north + tz * south);
                    if (channel == 0) value = Math.copySign((float) Math.sqrt(Math.abs(value)), value);
                    float base = target[channel][z][x];
                    target[channel][z][x] = weight == 1 ? value : (float) (base + weight * (value - base));
                }
            }
        }
    }
}
