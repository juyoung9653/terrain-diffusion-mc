package com.github.xandergos.terraindiffusionmc.pipeline;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Replays signed, adjacent and distant terrain crops through the actual three models. */
public final class PipelineWindowBenchmark {
    private record Site(String id, int row, int col, int size) {}
    private static final Path OUTPUT = Path.of(System.getProperty("td.bench.output"));

    private static void writeFloats(Path path, float[] values) throws IOException {
        ByteBuffer raw = ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        raw.asFloatBuffer().put(values);
        Files.write(path, raw.array());
    }

    /** Hook in the disposable benchmark copy, immediately before the real base model call. */
    public static void baseInput(int batch, float[] x, float[] label, float[] cond) {
        if (!Boolean.getBoolean("td.bench.saveBase")) return;
        Path input = OUTPUT.resolve("base-" + batch + "-x.f32");
        if (Files.exists(input)) return;
        try {
            writeFloats(input, x);
            writeFloats(OUTPUT.resolve("base-" + batch + "-label.f32"), label);
            writeFloats(OUTPUT.resolve("base-" + batch + "-cond.f32"), cond);
        } catch (IOException e) { throw new IllegalStateException(e); }
    }

    public static void main(String[] args) throws Exception {
        long seed = 1018612869571620377L;
        Files.createDirectories(OUTPUT);
        List<Site> sites = new ArrayList<>(List.of(new Site("woodland",-1024,-240,256),
                new Site("boundary",-1024,16,256), new Site("ocean",16384,16384,256),
                new Site("small",-8192,4096,32)));
        if (Boolean.getBoolean("td.bench.reverse")) Collections.reverse(sites);
        Map<String,Object> result = new LinkedHashMap<>();
        List<Object> measurements = new ArrayList<>();
        try (WorldPipeline pipeline = new WorldPipeline(seed)) {
            for (Site site : sites) {
                int i = site.row(), j = site.col(), n = site.size(), h = 218;
                long started = System.nanoTime();
                long before = pipeline.getTotalComputedWindowCount();
                float[] height = pipeline.getElevationCrop(i-h, j-h, i+n+h, j+n+h, i, j, i+n, j+n);
                long elapsed = System.nanoTime() - started;
                for (float v : height) if (!Float.isFinite(v)) throw new AssertionError(site.id + " is nonfinite");
                writeFloats(OUTPUT.resolve(site.id() + ".f32"), height);
                measurements.add(Map.of("site",site.id(),"side",n,"ms",elapsed / 1e6,
                        "computed",pipeline.getTotalComputedWindowCount()-before));
            }
            result.put("windows", pipeline.windowTelemetry());
        }
        result.put("sites",measurements);
        result.put("operations",OnnxModel.modelRunMetrics());
        result.put("timing",OnnxModel.runtimeMetrics());
        Files.writeString(OUTPUT.resolve("measurement.json"), new Gson().toJson(result));
    }
}
