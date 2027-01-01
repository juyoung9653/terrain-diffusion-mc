package com.github.xandergos.terraindiffusionmc.diagnostic;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

/** Only raw model predictions. No terrain tiles, biome decisions or world data. */
public final class AiOutputCache {
    private static final int HASH = 32, MAX_BYTES = 64 << 20;
    private static final LongAdder hits = new LongAdder(), misses = new LongAdder(),
            writes = new LongAdder(), corrupt = new LongAdder(), skipped = new LongAdder();
    private static final long BUDGET = 8L << 30;
    private static long used = -1;

    public static void skip() { skipped.increment(); }

    public static boolean enabled() { return System.getProperty("td.aiCacheDir") != null; }

    public static Map<String, Long> report() {
        return Map.of("hits", hits.sum(), "misses", misses.sum(), "writes", writes.sum(),
                "corrupt", corrupt.sum(), "skipped", skipped.sum());
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static void text(MessageDigest hash, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        hash.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
        hash.update(bytes);
    }

    // The actual noise, conditioning, timestep and batch order include the effect of seed and location.
    public static byte[] key(String model, String runtime, Object[][] inputs) {
        MessageDigest hash = digest();
        text(hash, "td-onnx-v1");
        text(hash, model);
        text(hash, runtime);
        for (Object[] input : inputs) {
            text(hash, (String) input[0]);
            long[] shape = (long[]) input[2];
            float[] data = (float[]) input[1];
            ByteBuffer header = ByteBuffer.allocate(8 + shape.length * 8).putInt(shape.length);
            for (long dimension : shape) header.putLong(dimension);
            hash.update(header.putInt(data.length).array());
            ByteBuffer bytes = ByteBuffer.allocate(Math.min(16384, data.length) * 4).order(ByteOrder.LITTLE_ENDIAN);
            var floats = bytes.asFloatBuffer();
            for (int offset = 0; offset < data.length; offset += floats.capacity()) {
                int count = Math.min(floats.capacity(), data.length - offset);
                floats.clear().put(data, offset, count);
                hash.update(bytes.array(), 0, count * 4);
            }
        }
        return hash.digest();
    }

    private static Path path(byte[] key) {
        return Path.of(System.getProperty("td.aiCacheDir")).resolve(HexFormat.of().formatHex(key) + ".bin");
    }

    private static byte[] checksum(byte[] key, byte[] file) {
        MessageDigest hash = digest();
        hash.update(key);
        hash.update(file, HASH, file.length - HASH);
        return hash.digest();
    }

    public static float[] read(byte[] key) {
        Path file = path(key);
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            try {
                long length = Files.size(file);
                if (length > HASH && length <= MAX_BYTES && length % 4 == 0) {
                    byte[] data = Files.readAllBytes(file);
                    if (data.length == length && java.util.Arrays.equals(data, 0, HASH, checksum(key, data), 0, HASH)) {
                        float[] result = new float[(data.length - HASH) / 4];
                        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).position(HASH).asFloatBuffer().get(result);
                        hits.increment();
                        return result;
                    }
                }
                corrupt.increment();
            } catch (IOException unreadable) { corrupt.increment(); }
        }
        misses.increment();
        return null;
    }

    public static synchronized void write(byte[] key, float[] result) {
        if (used >= BUDGET) return;
        if (result.length == 0 || result.length > (MAX_BYTES - HASH) / 4)
            throw new IllegalArgumentException("Unexpected ONNX output length " + result.length);
        byte[] data = new byte[HASH + 4 * result.length];
        ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).position(HASH).asFloatBuffer().put(result);
        System.arraycopy(checksum(key, data), 0, data, 0, HASH);
        Path file = path(key);
        try {
            Files.createDirectories(file.getParent());
            if (used < 0) {
                long total = 0;
                try (var files = Files.newDirectoryStream(file.getParent(), "*.bin")) {
                    for (Path entry : files)
                        if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) total += Files.size(entry);
                }
                used = total;
            }
            if (used + data.length > BUDGET) return;
            Path temp = Files.createTempFile(file.getParent(), "output-", ".tmp");
            try {
                Files.write(temp, data);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                used += data.length;
                writes.increment();
            } finally { Files.deleteIfExists(temp); }
        } catch (IOException failure) {
            used = BUDGET;
            System.err.println("[TD-DENSITY] AI cache writes disabled for this run: " + failure);
        }
    }

    private static class Cuda {
        static final String identity = identify();

        private static String identify() {
            try {
                Process probe = new ProcessBuilder("nvidia-smi", "--query-gpu=uuid,name,driver_version",
                        "--format=csv,noheader").redirectErrorStream(true).start();
                try {
                    if (!probe.waitFor(3, TimeUnit.SECONDS) || probe.exitValue() != 0)
                        throw new IOException("Cannot identify CUDA device");
                    String gpu = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                    if (gpu.isBlank()) throw new IOException("Empty CUDA device identity");
                    return gpu + "/" + System.getenv("CUDA_VISIBLE_DEVICES") + "/" + System.getenv("NVIDIA_TF32_OVERRIDE");
                } finally { probe.destroy(); }
            } catch (IOException failure) {
                System.err.println("[TD-DENSITY] CUDA identity unavailable, using live inference: " + failure);
                return null;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }
    }

    public static String runtime(String provider, String version) {
        if (!provider.equals("CPU") && !(provider.equals("CUDA") && Cuda.identity != null)) return null;
        return String.join("/", provider, version, System.getProperty("os.arch"), System.getProperty("os.version"),
                provider.equals("CUDA") ? Cuda.identity : System.getProperty("os.name"));
    }
}
