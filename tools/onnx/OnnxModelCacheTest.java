import com.github.xandergos.terraindiffusionmc.pipeline.OnnxModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;

public class OnnxModelCacheTest {
    private static final byte[] SOURCE = Base64.getDecoder().decode(
            "CAg6OQoOCgF4CgF4EgF5IgNBZGQSBXNtb2tlWg8KAXgSCgoICAESBAoCCAFiDwoBeRIKCggIARIECgIIAUICEA0=");
    private static final byte[] BROKEN = {(byte) 0xff, (byte) 0xff, (byte) 0xff};

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args[0]);
        Path source = directory.resolve("model.onnx");
        Files.write(source, SOURCE);
        try (OnnxModel model = new OnnxModel(source, "test")) {
            requireOutput(model);
        }
        Path cache;
        try (var files = Files.list(directory.resolve("onnx-cache"))) {
            cache = files.filter(path -> path.getFileName().toString().endsWith(".onnx")).findFirst().orElseThrow();
        }
        for (String mode : new String[]{"cpu", "offloaded", "resident"}) {
            System.setProperty("test.mode", mode);
            Files.write(cache, BROKEN);
            try (OnnxModel model = new OnnxModel(source, "test")) {
                if (mode.equals("offloaded") && !Arrays.equals(Files.readAllBytes(cache), BROKEN))
                    throw new AssertionError("offloaded graph was eagerly validated");
                requireOutput(model);
                if (Arrays.equals(Files.readAllBytes(cache), BROKEN))
                    throw new AssertionError("cache was not repaired in " + mode);
                if (mode.equals("resident")) {
                    var lastActivity = OnnxModel.class.getDeclaredField("lastGpuActivityNanos");
                    lastActivity.setAccessible(true);
                    lastActivity.setLong(null, System.nanoTime() - java.util.concurrent.TimeUnit.MINUTES.toNanos(6));
                    var evict = OnnxModel.class.getDeclaredMethod("evictIdleGpuSessions");
                    evict.setAccessible(true);
                    evict.invoke(null);
                    Files.delete(cache);
                    requireOutput(model);
                    if (!Files.isRegularFile(cache)) throw new AssertionError("idle reload did not restore missing cache");
                }
            }
        }
        byte[] before = Files.readAllBytes(cache);
        var timestamp = Files.getLastModifiedTime(cache);
        System.setProperty("test.mode", "require-gpu");
        try {
            new OnnxModel(source, "test").close();
            throw new AssertionError("CPU runtime accepted a required GPU");
        } catch (RuntimeException expected) {
            if (!Arrays.equals(Files.readAllBytes(cache), before) || !timestamp.equals(Files.getLastModifiedTime(cache)))
                throw new AssertionError("provider failure rewrote a valid cache", expected);
        }
        System.out.println("PASS ONNX eager and lazy cache recovery, missing idle graph, provider failure, and detached outputs");
    }

    private static void requireOutput(OnnxModel model) {
        float[] first = model.run(new Object[][] {{"x", new float[]{3.5f}, new long[]{1}}});
        float[] second = model.run(new Object[][] {{"x", new float[]{-2}, new long[]{1}}});
        if (first == second || first.length != 1 || first[0] != 7f || second[0] != -4f)
            throw new AssertionError("unexpected model outputs");
    }
}
