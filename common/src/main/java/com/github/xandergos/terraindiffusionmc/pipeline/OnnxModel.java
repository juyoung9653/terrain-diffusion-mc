package com.github.xandergos.terraindiffusionmc.pipeline;

import ai.onnxruntime.*;
import ai.onnxruntime.providers.CoreMLFlags;
import ai.onnxruntime.providers.OrtCUDAProviderOptions;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

/**
 * Thin wrapper around ONNX Runtime with aggressive VRAM optimization.
 *
 * <p>With stage offloading enabled, one model occupies the shared GPU slot.
 * Model weights are kept in CPU RAM between inference calls and uploaded to
 * GPU on demand. This keeps peak VRAM to a single model's footprint instead
 * of all three simultaneously. GPU sessions are also released after five minutes
 * without inference, and recreated on demand. Persistent models reload from disk.
 */
public final class OnnxModel implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(OnnxModel.class);
    private static final String OPTIMIZED_MODELS_DIR_NAME = "onnx-cache";
    private static final String GRAPH_DLL = System.getProperty("td.inference.decoderGraphDll", "");
    private static final LongAdder GRAPH_SESSIONS = new LongAdder(), GRAPH_CALLS = new LongAdder(),
            GRAPH_NANOS = new LongAdder(), GRAPH_FALLBACKS = new LongAdder(), GRAPH_CLOSED = new LongAdder();
    private boolean graphDisabled;

    public record DecoderGraphMetrics(long sessions, long calls, long nanos, long fallbacks, long closed) { }

    public static DecoderGraphMetrics decoderGraphMetrics() {
        return new DecoderGraphMetrics(GRAPH_SESSIONS.sum(), GRAPH_CALLS.sum(), GRAPH_NANOS.sum(),
                GRAPH_FALLBACKS.sum(), GRAPH_CLOSED.sum());
    }

    private static final boolean METRICS = Boolean.getBoolean("td.inference.metrics");
    private static final boolean REUSE_DECODER_BUFFERS = !Boolean.getBoolean("td.inference.disableDecoderBufferReuse");
    private static final LongAdder SESSION_ATTEMPTS = new LongAdder();
    private static final LongAdder SESSION_NANOS = new LongAdder();
    private static final LongAdder RUN_ATTEMPTS = new LongAdder();
    private static final LongAdder RUN_NANOS = new LongAdder();
    private static final LongAdder INPUT_NANOS = new LongAdder();
    private static final LongAdder OUTPUT_NANOS = new LongAdder();
    private static final ConcurrentHashMap<String, RunCounters> MODEL_RUNS = new ConcurrentHashMap<>();

    private static final class RunCounters {
        final LongAdder calls = new LongAdder();
        final LongAdder nanos = new LongAdder();
    }

    public record RunMetrics(long calls, long nanos) { }

    /** Keys include the model and batch size; counters are diagnostic and process-local. */
    public static Map<String, RunMetrics> modelRunMetrics() {
        Map<String, RunMetrics> result = new TreeMap<>();
        MODEL_RUNS.forEach((key, value) -> result.put(key, new RunMetrics(value.calls.sum(), value.nanos.sum())));
        return result;
    }

    /** Opt-in wall-clock measurements; native run time includes runtime transfer costs. */
    public record RuntimeMetrics(long sessionAttempts, long sessionNanos, long runAttempts,
                                 long runNanos, long inputNanos, long outputNanos) { }

    public static RuntimeMetrics runtimeMetrics() {
        return new RuntimeMetrics(SESSION_ATTEMPTS.sum(), SESSION_NANOS.sum(), RUN_ATTEMPTS.sum(),
                RUN_NANOS.sum(), INPUT_NANOS.sum(), OUTPUT_NANOS.sum());
    }

    private OrtSession createMeasuredSession(byte[] bytes, OrtSession.SessionOptions options) throws OrtException {
        if (!METRICS) return env.createSession(bytes, options);
        long started = System.nanoTime();
        SESSION_ATTEMPTS.increment();
        try { return env.createSession(bytes, options); }
        finally { SESSION_NANOS.add(System.nanoTime() - started); }
    }

    private static volatile String resolvedInferenceProvider = null;
    private static final AtomicBoolean providerLoggedOnce = new AtomicBoolean(false);
    private static final AtomicBoolean coremlWarnLoggedOnce = new AtomicBoolean(false);
    private static final AtomicBoolean cudaWarnLoggedOnce = new AtomicBoolean(false);
    private static final AtomicBoolean dmlWarnLoggedOnce = new AtomicBoolean(false);
    private static final AtomicBoolean noGpuWarnLoggedOnce = new AtomicBoolean(false);

    // GPU slot: when offload_models=true, only one session is alive at a time.
    private static final Object GPU_SLOT_LOCK = new Object();
    private static OnnxModel gpuSlotHolder = null;
    private static ModelSession activeGpuSession = null;
    private static final Set<OnnxModel> GPU_MODELS = Collections.newSetFromMap(new WeakHashMap<>());
    private static final long GPU_IDLE_NANOS = TimeUnit.MINUTES.toNanos(5);
    private static long lastGpuActivityNanos = System.nanoTime();

    static {
        Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "terrain-diffusion-gpu-idle");
            thread.setDaemon(true);
            return thread;
        }).scheduleWithFixedDelay(OnnxModel::evictIdleGpuSessions, 1, 1, TimeUnit.SECONDS);
    }

    private static void evictIdleGpuSessions() {
        synchronized (GPU_SLOT_LOCK) {
            if (System.nanoTime() - lastGpuActivityNanos < GPU_IDLE_NANOS) return;
            for (OnnxModel model : GPU_MODELS) {
                if (model.gpuSession != null) {
                    model.gpuSession.close();
                    model.gpuSession = null;
                    LOG.info("Unloaded idle GPU model '{}' after 5 minutes", model.name);
                }
            }
            if (activeGpuSession != null) {
                releaseGpuSlot();
                LOG.info("Unloaded idle GPU model slot after 5 minutes");
            }
        }
    }

    private final OrtEnvironment env;
    /**
     * Kept only when a session may need to be recreated. Persistent CPU/GPU
     * sessions own their native model state, so retaining this second Java copy
     * would keep the optimized model reachable for the whole client lifetime.
     */
    private byte[] optimizedModelBytes;
    private final String name;
    private final Path sourceModelPath;
    private final String sourceDigest;
    private String preparedDigest;
    private ModelSession cpuSession;    // non-null in CPU-only mode
    private ModelSession gpuSession;    // non-null when offload_models=false and resident
    private boolean persistentGpu;
    private Path sessionModelPath;
    private boolean untestedCachedBytes;
    private volatile boolean closed;

    private enum SessionMode { CPU, RESIDENT_GPU, OFFLOADED_GPU }

    /** ORT requires options to outlive every session created with them. */
    private static final class ModelSession {
        final OrtSession session;
        final OrtSession.SessionOptions options;
        DecoderBuffers decoder;
        CompactDecoder graph;
        boolean checkedDecoder;

        ModelSession(OrtSession session, OrtSession.SessionOptions options) {
            this.session = session;
            this.options = options;
        }

        void close() {
            if (graph == null) {
                closeLocal();
                return;
            }
            try {
                graph.call(() -> {
                    try { graph.unbind(); }
                    finally { closeLocal(); }
                    return null;
                });
                GRAPH_CLOSED.increment();
                LOG.info("Closed CUDA decoder graph after {} successful calls", graph.calls());
            } finally {
                graph.shutdown();
            }
        }

        private void closeLocal() {
            try {
                try {
                    if (decoder != null) decoder.close();
                } finally {
                    session.close();
                }
            } catch (OrtException e) {
                LOG.warn("Could not close ONNX session", e);
            } finally {
                options.close();
            }
        }
    }

    /** Host-side buffers for the fixed N=1 decoder call. Calls and retirement share GPU_SLOT_LOCK. */
    private static final class DecoderBuffers implements AutoCloseable {
        private static final int SIDE = 256;
        private static final long[] INPUT_SHAPE = {1, 5, SIDE, SIDE};
        private static final long[] OUTPUT_SHAPE = {1, 1, SIDE, SIDE};
        private final FloatBuffer image = direct(5 * SIDE * SIDE), label = direct(1), output = direct(SIDE * SIDE);
        final Map<String, OnnxTensor> feed = new LinkedHashMap<>(), outputs = new LinkedHashMap<>();

        private DecoderBuffers(OrtEnvironment env, String outputName) throws OrtException {
            try {
                feed.put("x", OnnxTensor.createTensor(env, image, INPUT_SHAPE));
                feed.put("noise_labels", OnnxTensor.createTensor(env, label, new long[]{1}));
                outputs.put(outputName, OnnxTensor.createTensor(env, output, OUTPUT_SHAPE));
            } catch (OrtException | RuntimeException | Error failure) {
                close(); throw failure;
            }
        }

        private static FloatBuffer direct(int count) {
            return ByteBuffer.allocateDirect(count * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        }

        static boolean accepts(Object[][] inputs) {
            return inputs.length == 2 && "x".equals(inputs[0][0]) && "noise_labels".equals(inputs[1][0])
                    && java.util.Arrays.equals((long[]) inputs[0][2], INPUT_SHAPE)
                    && ((float[]) inputs[0][1]).length == 5 * SIDE * SIDE
                    && ((long[]) inputs[1][2]).length == 1 && ((long[]) inputs[1][2])[0] == 1
                    && ((float[]) inputs[1][1]).length == 1;
        }

        static DecoderBuffers forSession(OrtSession session, OrtEnvironment env) throws OrtException {
            var inputs = session.getInputInfo();
            var outputs = session.getOutputInfo();
            if (inputs.size() != 2 || !inputs.containsKey("x") || !inputs.containsKey("noise_labels") || outputs.size() != 1) return null;
            var out = outputs.entrySet().iterator().next();
            if (!(inputs.get("x").getInfo() instanceof TensorInfo x)
                    || !(inputs.get("noise_labels").getInfo() instanceof TensorInfo noise)
                    || !(out.getValue().getInfo() instanceof TensorInfo y)
                    || x.type != OnnxJavaType.FLOAT || noise.type != OnnxJavaType.FLOAT || y.type != OnnxJavaType.FLOAT
                    || noise.getShape().length != 1 || noise.getShape()[0] > 1) return null;
            long[] xs = x.getShape(), ys = y.getShape();
            if (xs.length != 4 || ys.length != 4 || xs[1] != 5 || ys[1] != 1) return null;
            String[] xNames = x.getDimensionNames(), yNames = y.getDimensionNames();
            for (int axis : new int[]{0, 2, 3}) {
                if (xs[axis] >= 0 && xs[axis] != INPUT_SHAPE[axis]) return null;
                if (ys[axis] == OUTPUT_SHAPE[axis]) continue;
                if (ys[axis] >= 0 || xs[axis] >= 0 || xNames[axis] == null || xNames[axis].isEmpty()
                        || !xNames[axis].equals(yNames[axis])) return null;
            }
            return new DecoderBuffers(env, out.getKey());
        }

        void fill(Object[][] inputs) {
            image.put(0, (float[]) inputs[0][1]);
            label.put(0, ((float[]) inputs[1][1])[0]);
        }

        float[] copyOutput() {
            float[] values = new float[output.capacity()];
            output.get(0, values);
            return values;
        }

        @Override public void close() {
            feed.values().forEach(OnnxTensor::close);
            outputs.values().forEach(OnnxTensor::close);
        }
    }

    private static final class OptimizedModelLoadResult {
        private final byte[] modelBytes;
        private final Path optimizedModelPath;
        private final boolean loadedFromCache;

        private OptimizedModelLoadResult(byte[] modelBytes, Path optimizedModelPath, boolean loadedFromCache) {
            this.modelBytes = modelBytes;
            this.optimizedModelPath = optimizedModelPath;
            this.loadedFromCache = loadedFromCache;
        }
    }

    public OnnxModel(Path modelFilePath, String name) {
        this(modelFilePath, name, false);
    }

    /** FP16 derivatives must go directly to GPU optimization: CPU optimization promotes Conv back to FP32. */
    public OnnxModel(Path modelFilePath, String name, boolean preoptimizedGpuGraph) {
        this.name = name;
        this.sourceModelPath = modelFilePath.toAbsolutePath().normalize();
        try {
            long start = System.currentTimeMillis();
            this.env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR);
            byte[] sourceModelBytes = Files.readAllBytes(modelFilePath);
            sourceDigest = sha256Hex(sourceModelBytes);
            OptimizedModelLoadResult initialOptimizedModelLoadResult;
            if (preoptimizedGpuGraph) {
                if (!"gpu".equals(TerrainDiffusionConfig.inferenceDevice())) {
                    throw new IllegalArgumentException("Preoptimized GPU graph requires inference.device=gpu");
                }
                LOG.info("Using preoptimized GPU graph for '{}'; skipping CPU graph optimization", name);
                initialOptimizedModelLoadResult = new OptimizedModelLoadResult(sourceModelBytes, null, false);
            } else {
                initialOptimizedModelLoadResult = optimizeModelAtRuntime(sourceModelBytes, false);
            }
            usePreparedModel(initialOptimizedModelLoadResult);
            initializeModelSession(start);
            releaseOptimizedModelBytesAfterPersistentSession();
            synchronized (GPU_SLOT_LOCK) {
                if (cpuSession == null) {
                    persistentGpu = gpuSession != null;
                    GPU_MODELS.add(this);
                    lastGpuActivityNanos = System.nanoTime();
                }
            }
        } catch (Exception e) {
            close();
            throw new RuntimeException("Failed to load ONNX model: " + modelFilePath, e);
        } catch (Error failure) {
            close();
            throw failure;
        }
    }

    /**
     * Offloaded models recreate a GPU session after another model uses the
     * shared slot, so their bytes must remain available. A successfully created
     * CPU session needs no reload; a non-offloaded GPU session reloads from disk
     * after idle eviction. Its mode stays fixed even if configuration later differs.
     */
    private void releaseOptimizedModelBytesAfterPersistentSession() {
        if (cpuSession != null || gpuSession != null) {
            optimizedModelBytes = null;
            LOG.info("Released optimized ONNX model bytes for persistent '{}' session", name);
        }
    }

    /**
     * Optimizes model bytes and caches the optimized file in the config directory.
     * Falls back to the source model bytes if optimization or cache I/O fails.
     */
    private OptimizedModelLoadResult optimizeModelAtRuntime(byte[] sourceModelBytes, boolean forceRebuildFromSource) {
        Path optimizedModelPath = resolveOptimizedModelPath();
        Path temporaryOptimizedModelPath = null;
        try {
            if (!forceRebuildFromSource && Files.exists(optimizedModelPath)) {
                byte[] cachedOptimizedModelBytes = Files.readAllBytes(optimizedModelPath);
                return new OptimizedModelLoadResult(cachedOptimizedModelBytes, optimizedModelPath, true);
            }

            Files.createDirectories(optimizedModelPath.getParent());
            temporaryOptimizedModelPath = Files.createTempFile(optimizedModelPath.getParent(), name + "-", ".onnx");
            try (var optimizationOptions = new OrtSession.SessionOptions()) {
                optimizationOptions.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT);
                optimizationOptions.setOptimizedModelFilePath(temporaryOptimizedModelPath.toAbsolutePath().toString());
                try (OrtSession ignored = createMeasuredSession(sourceModelBytes, optimizationOptions)) {
                    // Session creation materializes the optimized model on disk.
                }
            }
            byte[] optimizedModelBytesFromDisk = Files.readAllBytes(temporaryOptimizedModelPath);
            Files.move(
                    temporaryOptimizedModelPath,
                    optimizedModelPath,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
            );
            LOG.info("Optimized ONNX model '{}' at runtime ({} KB -> {} KB)",
                    name, sourceModelBytes.length / 1024, optimizedModelBytesFromDisk.length / 1024);
            return new OptimizedModelLoadResult(optimizedModelBytesFromDisk, optimizedModelPath, false);
        } catch (Exception optimizationException) {
            LOG.warn("Runtime ONNX optimization failed for '{}', using source model bytes: {}",
                    name, optimizationException.getMessage());
            return new OptimizedModelLoadResult(sourceModelBytes, null, false);
        } finally {
            if (temporaryOptimizedModelPath != null) {
                try {
                    Files.deleteIfExists(temporaryOptimizedModelPath);
                } catch (IOException cleanupError) {
                    LOG.warn("Could not remove temporary ONNX graph {}", temporaryOptimizedModelPath, cleanupError);
                }
            }
        }
    }

    /** Returns the resolved inference provider name, or {@code "unknown"} if not yet determined. */
    public static String getResolvedInferenceProvider() {
        String provider = resolvedInferenceProvider;
        return provider != null ? provider : "unknown";
    }

    private static void setResolvedProviderOnce(String provider) {
        if (resolvedInferenceProvider == null) {
            resolvedInferenceProvider = provider;
        }
        if (providerLoggedOnce.compareAndSet(false, true)) {
            LOG.info("Terrain diffusion inference: {}", provider);
        }
    }

    /**
     * Loads model sessions for the active inference device configuration.
     */
    private void initializeModelSession(long startMillis) throws OrtException, IOException {
        if ("cpu".equals(TerrainDiffusionConfig.inferenceDevice())) {
            cpuSession = openPreparedSession(SessionMode.CPU);
            setResolvedProviderOnce("CPU");
            LOG.info("ONNX model '{}' loaded on CPU ({} KB) in {} ms",
                    name, optimizedModelBytes.length / 1024, System.currentTimeMillis() - startMillis);
            return;
        }
        if (!TerrainDiffusionConfig.offloadModels()) {
            gpuSession = openPreparedSession(SessionMode.RESIDENT_GPU);
            LOG.info("ONNX model '{}' loaded on GPU ({} KB) in {} ms",
                    name, optimizedModelBytes.length / 1024, System.currentTimeMillis() - startMillis);
            return;
        }
        LOG.info("ONNX model '{}' bytes cached in CPU RAM ({} KB) in {} ms",
                name, optimizedModelBytes.length / 1024, System.currentTimeMillis() - startMillis);
    }

    private void usePreparedModel(OptimizedModelLoadResult model) {
        optimizedModelBytes = model.modelBytes;
        if (Integer.getInteger("td.inference.decoderDiskMiB", 0) > 0) {
            preparedDigest = model.optimizedModelPath == null ? sourceDigest : sha256Hex(model.modelBytes);
        }
        sessionModelPath = model.optimizedModelPath == null ? sourceModelPath : model.optimizedModelPath;
        untestedCachedBytes = model.loadedFromCache;
    }

    /** Recover an absent or unreadable derived graph at first use, including lazy GPU acquisition. */
    private ModelSession openPreparedSession(SessionMode mode) throws OrtException, IOException {
        boolean readingDisk = optimizedModelBytes == null;
        try {
            byte[] bytes = readingDisk ? Files.readAllBytes(sessionModelPath) : optimizedModelBytes;
            ModelSession session = openSession(bytes, mode);
            untestedCachedBytes = false;
            return session;
        } catch (NoSuchFileException missing) {
            if (!readingDisk || sessionModelPath.equals(sourceModelPath)) throw missing;
        } catch (OrtException failure) {
            boolean invalidGraph = switch (failure.getCode()) {
                case ORT_INVALID_PROTOBUF, ORT_INVALID_GRAPH, ORT_NO_MODEL -> true;
                default -> false;
            };
            if (!invalidGraph || sessionModelPath.equals(sourceModelPath) || !(untestedCachedBytes || readingDisk))
                throw failure;
        }
        byte[] source = Files.readAllBytes(sourceModelPath);
        if (!sha256Hex(source).equals(sourceDigest))
            throw new IOException("Source ONNX model changed since it was loaded: " + sourceModelPath);
        LOG.warn("Rebuilding the cached ONNX graph for '{}' from {}", name, sourceModelPath);
        OptimizedModelLoadResult rebuilt = optimizeModelAtRuntime(source, true);
        ModelSession session = openSession(rebuilt.modelBytes, mode);
        usePreparedModel(rebuilt);
        if (readingDisk && mode == SessionMode.RESIDENT_GPU) optimizedModelBytes = null;
        return session;
    }

    private ModelSession openSession(byte[] modelBytes, SessionMode mode) throws OrtException {
        if (mode == SessionMode.RESIDENT_GPU && !graphDisabled && !GRAPH_DLL.isBlank()
                && REUSE_DECODER_BUFFERS && "decoder".equals(name)
                && "gpu".equals(TerrainDiffusionConfig.inferenceDevice())
                && "256".equals(System.getProperty("td.inference.decoderSide", "256"))
                && sourceModelPath.equals(sessionModelPath) && CompactDecoder.SHA256.equals(sourceDigest)
                && sourceDigest.equals(sha256Hex(modelBytes))) {
            try {
                System.load(GRAPH_DLL);
                CompactDecoder graph = new CompactDecoder();
                boolean opened = false;
                try {
                    ModelSession session = graph.call(() -> {
                        ModelSession result = openLocalSession(modelBytes, mode, true);
                        try {
                            graph.bind(result.session);
                            result.graph = graph;
                            return result;
                        } finally {
                            if (result.graph == null) result.closeLocal();
                        }
                    });
                    opened = true;
                    GRAPH_SESSIONS.increment();
                    return session;
                } finally {
                    if (!opened) graph.shutdown();
                }
            } catch (RuntimeException | LinkageError failure) {
                disableGraph(failure);
            }
        }
        return openLocalSession(modelBytes, mode, false);
    }

    private void disableGraph(Throwable failure) {
        graphDisabled = true;
        GRAPH_FALLBACKS.increment();
        LOG.warn("Using original decoder after CUDA graph failure", failure);
    }

    private ModelSession openLocalSession(byte[] modelBytes, SessionMode mode, boolean graph) throws OrtException {
        var options = new OrtSession.SessionOptions();
        try {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            if (graph) {
                options.setSymbolicDimensionValue("batch", 1);
                options.setSymbolicDimensionValue("height", 256);
                options.setSymbolicDimensionValue("width", 256);
            }
            if (mode != SessionMode.CPU) {
                addGpuProvider(options, graph);
                if (mode == SessionMode.RESIDENT_GPU && "CoreML".equals(resolvedInferenceProvider)) {
                    throw new OrtException("CoreML requires inference.offload_models=true");
                }
            }
            return new ModelSession(createMeasuredSession(modelBytes, options), options);
        } catch (OrtException | RuntimeException | Error failure) {
            options.close();
            throw failure;
        }
    }

    private void closeLoadedSessions() {
        if (cpuSession != null) {
            cpuSession.close();
            cpuSession = null;
        }
        if (gpuSession != null) {
            gpuSession.close();
            gpuSession = null;
        }
    }

    /**
     * Resolves a deterministic cache file path for an optimized model.
     */
    String sourceFingerprint() { return sourceDigest + "/" + preparedDigest + "/" + resolveOnnxRuntimeVersionTag(); }

    private Path resolveOptimizedModelPath() {
        String sourceModelHashPrefix = sourceDigest.substring(0, 16);
        String runtimeVersionTag = resolveOnnxRuntimeVersionTag();
        String optimizedFileName = name + "-" + runtimeVersionTag + "-" + sourceModelHashPrefix + ".onnx";
        return ModelAssetManager.resolveAssetPath(OPTIMIZED_MODELS_DIR_NAME)
                .resolve(optimizedFileName).toAbsolutePath().normalize();
    }

    /**
     * Returns the ONNX Runtime version used as part of the optimization cache key.
     */
    private static String resolveOnnxRuntimeVersionTag() {
        Package onnxRuntimePackage = OrtEnvironment.class.getPackage();
        String implementationVersion = onnxRuntimePackage == null ? null : onnxRuntimePackage.getImplementationVersion();
        return implementationVersion == null ? "unknown" : implementationVersion;
    }

    /**
     * Computes a lowercase SHA-256 hex string for deterministic cache naming.
     */
    private static String sha256Hex(byte[] inputBytes) {
        try {
            MessageDigest messageDigest = MessageDigest.getInstance("SHA-256");
            byte[] digestBytes = messageDigest.digest(inputBytes);
            StringBuilder hexBuilder = new StringBuilder(digestBytes.length * 2);
            for (byte digestByte : digestBytes) {
                hexBuilder.append(String.format("%02x", digestByte));
            }
            return hexBuilder.toString();
        } catch (NoSuchAlgorithmException noSuchAlgorithmException) {
            throw new IllegalStateException("Missing SHA-256 algorithm", noSuchAlgorithmException);
        }
    }

    /**
     * Run the model with a flat float array for each named input.
     * Each entry in {@code inputs} is (name, float[] data, long[] shape).
     *
     * @return the output tensor as a flat float array
     */
    public float[] run(Object[][] inputs) {
        long requested = METRICS ? System.nanoTime() : 0;
        synchronized (GPU_SLOT_LOCK) {
            if (!METRICS) return runLocked(inputs);
            long start = GenerationTimeline.modelAcquired(requested);
            try { return runLocked(inputs); }
            finally { GenerationTimeline.modelFinished(start); }
        }
    }

    private float[] runLocked(Object[][] inputs) {
        if (closed) {
            throw new IllegalStateException("ONNX model '" + name + "' is closed");
        }
        if (cpuSession != null) {
            return runWithSession(cpuSession, inputs);
        }
        try {
            if (persistentGpu) {
                if (gpuSession == null) {
                    try {
                        gpuSession = openPreparedSession(SessionMode.RESIDENT_GPU);
                        LOG.info("Reloaded GPU model '{}' after idle unload", name);
                    } catch (Exception e) {
                        throw new RuntimeException("Failed to reload GPU model: " + name, e);
                    }
                }
                if (gpuSession.graph != null) {
                    try {
                        return runGraph(gpuSession.graph, inputs);
                    } catch (RuntimeException | LinkageError failure) {
                        reloadAfterGraphFailure(failure);
                    }
                }
                return runWithSession(gpuSession, inputs);
            }
            claimGpuSlot();
            return runWithSession(activeGpuSession, inputs);
        } finally {
            lastGpuActivityNanos = System.nanoTime();
        }
    }

    /** Convenience: run with x, noise_labels, and optional cond tensors. */
    public float[] runModel(float[] x, long[] xShape,
                            float[] noiseLabels,
                            float[][] condInputs, long[][] condShapes) {
        int nCond = condInputs == null ? 0 : condInputs.length;
        Object[][] inputs = new Object[2 + nCond][3];
        inputs[0] = new Object[]{"x", x, xShape};
        inputs[1] = new Object[]{"noise_labels", noiseLabels, new long[]{noiseLabels.length}};
        for (int i = 0; i < nCond; i++)
            inputs[2 + i] = new Object[]{"cond_" + i, condInputs[i], condShapes[i]};
        return run(inputs);
    }

    /**
     * Evicts the current GPU session if this model doesn't hold the slot,
     * then creates a fresh GPU session from CPU-cached weights.
     * Must be called under GPU_SLOT_LOCK.
     */
    private void claimGpuSlot() {
        if (gpuSlotHolder == this) return;

        if (optimizedModelBytes == null) {
            throw new IllegalStateException(
                    "ONNX model '" + name + "' has no recreatable session bytes after close");
        }

        if (activeGpuSession != null) {
            LOG.debug("Evicting '{}' from GPU, loading '{}'",
                    gpuSlotHolder != null ? gpuSlotHolder.name : "?", name);
            releaseGpuSlot();
        }

        try {
            activeGpuSession = openPreparedSession(SessionMode.OFFLOADED_GPU);
            gpuSlotHolder = this;
            LOG.debug("GPU session ready for '{}'", name);
        } catch (OrtException | IOException e) {
            throw new RuntimeException("Failed to create GPU session for: " + name, e);
        }
    }

    private static void releaseGpuSlot() {
        activeGpuSession.close();
        activeGpuSession = null;
        gpuSlotHolder = null;
    }

    private void addGpuProvider(OrtSession.SessionOptions opts, boolean graph) throws OrtException {
        boolean gpuRequired = "gpu".equals(TerrainDiffusionConfig.inferenceDevice());
        boolean added = false;

        try (var cudaOpts = new OrtCUDAProviderOptions(0)) {
            // Only grow the BFC arena by exactly what is needed, never pre-allocate.
            cudaOpts.add("arena_extend_strategy", "kSameAsRequested");
            // Heuristic: fast startup, no exhaustive benchmarking, workspace-efficient.
            cudaOpts.add("cudnn_conv_algo_search", "HEURISTIC");
            cudaOpts.add("do_copy_in_default_stream", "1");
            if (graph) cudaOpts.add("enable_cuda_graph", "1");
            opts.addCUDA(cudaOpts);
            added = true;
            setResolvedProviderOnce("CUDA");
        } catch (Throwable t) {
            if (graph) {
                if (t instanceof Error fatal && !(t instanceof LinkageError)) throw fatal;
                throw new IllegalStateException("CUDA Graph unavailable", t);
            }
            if (cudaWarnLoggedOnce.compareAndSet(false, true)) {
                LOG.warn("CUDA not available: {} - {}. This is expected if you are not using a CUDA build.",
                        t.getClass().getSimpleName(), t.getMessage());
            }
        }

        if (!added) {
            try {
                opts.addDirectML(0);
                added = true;
                setResolvedProviderOnce("DirectML");
            } catch (Throwable t) {
                if (dmlWarnLoggedOnce.compareAndSet(false, true)) {
                    LOG.warn("DirectML not available: {} - {}. This is expected if you are not using a DirectML build.",
                            t.getClass().getSimpleName(), t.getMessage());
                }
            }
        }

        if (!added) {
            try {
                // ENABLE_ON_SUBGRAPH: allow CoreML to handle partial graphs with CPU fallback
                // for unsupported ops, maximising GPU utilisation without requiring full-graph support.
                opts.addCoreML(EnumSet.of(CoreMLFlags.ENABLE_ON_SUBGRAPH));
                added = true;
                setResolvedProviderOnce("CoreML");
            } catch (Throwable t) {
                if (coremlWarnLoggedOnce.compareAndSet(false, true)) {
                    LOG.warn("CoreML not available: {} - {}. This is expected on non-macOS platforms.",
                            t.getClass().getSimpleName(), t.getMessage());
                }
            }
        }
        if (gpuRequired && !added) {
            throw new OrtException(
                    "inference.device=gpu but no GPU provider (CUDA, DirectML, CoreML) is available. " +
                    "Use the appropriate build for your platform or set inference.device=cpu.");
        }
        if (!added) {
            setResolvedProviderOnce("CPU");
            if (noGpuWarnLoggedOnce.compareAndSet(false, true)) {
                LOG.warn("No GPU provider loaded. Check drivers and that the mod jar is the GPU build.");
            }
        }
    }

    private void reloadAfterGraphFailure(Throwable failure) {
        disableGraph(failure);
        ModelSession failed = gpuSession;
        gpuSession = null;
        failed.close();
        try {
            gpuSession = openPreparedSession(SessionMode.RESIDENT_GPU);
        } catch (OrtException | IOException reload) {
            reload.addSuppressed(failure);
            throw new IllegalStateException("Original decoder reload failed", reload);
        }
    }

    /** Returns null if the caller should expand its planes and use the regular model. */
    float[] tryDecoderPlanes(float[] noise, float[] latents, float label) {
        long requested = METRICS ? System.nanoTime() : 0;
        synchronized (GPU_SLOT_LOCK) {
            if (closed || gpuSession == null || gpuSession.graph == null) return null;
            long start = METRICS ? GenerationTimeline.modelAcquired(requested) : 0;
            try {
                return runGraph(gpuSession.graph, noise, latents, label);
            } catch (RuntimeException | LinkageError failure) {
                reloadAfterGraphFailure(failure);
                return null;
            } finally {
                lastGpuActivityNanos = System.nanoTime();
                if (METRICS) GenerationTimeline.modelFinished(start);
            }
        }
    }

    private float[] runGraph(CompactDecoder graph, Object[][] inputs) {
        if (!DecoderBuffers.accepts(inputs)) throw new IllegalArgumentException("Unexpected graph input shape");
        float[] image = (float[]) inputs[0][1];
        float label = ((float[]) inputs[1][1])[0];
        return runGraph(graph, image, null, label);
    }

    private float[] runGraph(CompactDecoder graph, float[] image, float[] latents, float label) {
        long started = System.nanoTime();
        if (METRICS) RUN_ATTEMPTS.increment();
        try {
            float[] result = graph.call(() -> latents == null ? graph.run(image, label)
                    : graph.runPlanes(image, latents, label));
            long elapsed = System.nanoTime() - started;
            GRAPH_CALLS.increment();
            GRAPH_NANOS.add(elapsed);
            if (graph.calls() == 1)
                LOG.info("CUDA decoder graph active, first inference took {} ms", elapsed / 1_000_000.0);
            return result;
        } finally {
            if (METRICS) {
                long elapsed = System.nanoTime() - started;
                RUN_NANOS.add(elapsed);
                var runs = MODEL_RUNS.computeIfAbsent("decoder/batch1", ignored -> new RunCounters());
                runs.calls.increment();
                runs.nanos.add(elapsed);
            }
        }
    }

    private float[] runWithSession(ModelSession modelSession, Object[][] inputs) {
        DecoderBuffers reusable = null;
        Map<String, OnnxTensor> feed = null;
        try {
            long inputStarted = METRICS ? System.nanoTime() : 0;
            if (REUSE_DECODER_BUFFERS && "decoder".equals(name) && DecoderBuffers.accepts(inputs)) {
                if (!modelSession.checkedDecoder) {
                    modelSession.decoder = DecoderBuffers.forSession(modelSession.session, env);
                    modelSession.checkedDecoder = true;
                }
                reusable = modelSession.decoder;
            }
            if (reusable != null) {
                reusable.fill(inputs);
                feed = reusable.feed;
            } else {
                feed = new LinkedHashMap<>();
                for (Object[] inp : inputs) {
                    feed.put((String) inp[0], OnnxTensor.createTensor(env, FloatBuffer.wrap((float[]) inp[1]), (long[]) inp[2]));
                }
            }
            if (METRICS) INPUT_NANOS.add(System.nanoTime() - inputStarted);
            RunCounters modelRuns = null;
            if (METRICS) {
                long[] shape = (long[]) inputs[0][2];
                String key = name + "/batch" + (shape.length == 0 ? 1 : shape[0]);
                modelRuns = MODEL_RUNS.computeIfAbsent(key, ignored -> new RunCounters());
            }
            OrtSession.Result rawResult;
            if (METRICS) RUN_ATTEMPTS.increment();
            long runStarted = METRICS ? System.nanoTime() : 0;
            try { rawResult = reusable == null ? modelSession.session.run(feed) : modelSession.session.run(feed, reusable.outputs); }
            finally {
                if (METRICS) {
                    long elapsed = System.nanoTime() - runStarted;
                    RUN_NANOS.add(elapsed);
                    modelRuns.calls.increment();
                    modelRuns.nanos.add(elapsed);
                }
            }
            try (OrtSession.Result result = rawResult) {
                long outputStarted = METRICS ? System.nanoTime() : 0;
                if (reusable != null) {
                    float[] out = reusable.copyOutput();
                    if (METRICS) OUTPUT_NANOS.add(System.nanoTime() - outputStarted);
                    return out;
                }
                OnnxTensor output = (OnnxTensor) result.get(0);
                FloatBuffer buf = output.getFloatBuffer();
                // ORT copies tensor data into a fresh FloatBuffer. Reuse its whole heap array when available.
                float[] out;
                if (buf.hasArray() && buf.arrayOffset() + buf.position() == 0 && buf.remaining() == buf.array().length) {
                    out = buf.array();
                } else {
                    out = new float[buf.remaining()];
                    buf.get(out);
                }
                if (METRICS) OUTPUT_NANOS.add(System.nanoTime() - outputStarted);
                return out;
            }
        } catch (OrtException e) {
            throw new RuntimeException("ONNX inference failed", e);
        } finally {
            if (reusable == null && feed != null) for (OnnxTensor t : feed.values()) t.close();
        }
    }

    @Override
    public void close() {
        synchronized (GPU_SLOT_LOCK) {
            closed = true;
            GPU_MODELS.remove(this);
            if (gpuSlotHolder == this) releaseGpuSlot();
            closeLoadedSessions();
            optimizedModelBytes = null;
        }
    }
}
