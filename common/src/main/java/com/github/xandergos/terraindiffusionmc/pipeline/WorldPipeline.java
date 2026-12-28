package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.infinitetensor.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;

/**
 * Java port of terrain_diffusion/inference/world_pipeline.py WorldPipeline.
 *
 * <p>Three stages: coarse (20-step DPM-Solver++), latent (2 flow-matching steps),
 * decoder (1 flow-matching step).  All pixel coordinates are native-resolution space.
 */
public final class WorldPipeline implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(WorldPipeline.class);

    static final int LATENT_COMPRESSION = WorldPipelineModelConfig.latentCompression();
    static final float SIGMA_DATA = EDMScheduler.SIGMA_DATA;

    static final int COARSE_TILE_SIZE   = 64;
    static final int COARSE_TILE_STRIDE = 48;
    static final int LATENT_TILE_SIZE   = 64;
    static final int LATENT_TILE_STRIDE = 32;
    static final int DECODER_TILE_SIZE  = 256;
    static final int DECODER_TILE_STRIDE = 192;

    static final float[] MODEL_MEANS = WorldPipelineModelConfig.coarseMeans();
    static final float[] MODEL_STDS = WorldPipelineModelConfig.coarseStds();

    static final float[] COND_MEANS = {14.99f, 11.65f, 15.87f, 619.26f, 833.12f, 69.40f, 0.66f};
    static final float[] COND_STDS  = {21.72f, 21.78f, 10.40f, 452.29f, 738.09f, 34.59f, 0.47f};

    static final float LOWFREQ_MEAN  = -31.4f;
    static final float LOWFREQ_STD   = 38.6f;
    static final float RESIDUAL_MEAN = WorldPipelineModelConfig.residualMean();
    static final float RESIDUAL_STD  = WorldPipelineModelConfig.residualStd();

    static final float[] COND_SNR  = WorldPipelineModelConfig.conditioningSnr();
    static final int COARSE_POOLING = WorldPipelineModelConfig.coarsePooling();
    static final float[] COND_VALS;  // log(COND_SNR / 8)
    static {
        if (COARSE_POOLING != 1) {
            throw new IllegalStateException("coarse_pooling=" + COARSE_POOLING + " is not supported in the Java pipeline yet");
        }
        COND_VALS = new float[COND_SNR.length];
        for (int i = 0; i < COND_SNR.length; i++) COND_VALS[i] = (float) Math.log(COND_SNR[i] / 8.0);
    }

    // mp_concat scales for 6 tensors of sizes [16, 16, 4, 16, 5, 1] → 58 total
    static final int[] COND_DIMS = {16, 16, 4, 16, 5, 1};
    static final float[] MP_CONCAT_SCALES;
    static final float[] HISTOGRAM_RAW;
    static {
        int sumN = 0; for (int n : COND_DIMS) sumN += n;
        int k = COND_DIMS.length;
        float C = (float) Math.sqrt((double) sumN * k);
        MP_CONCAT_SCALES = new float[k];
        for (int i = 0; i < k; i++) MP_CONCAT_SCALES[i] = C / (float) Math.sqrt(COND_DIMS[i]) / k;
        float[] configuredHistogramRaw = WorldPipelineModelConfig.histogramRaw();
        HISTOGRAM_RAW = configuredHistogramRaw != null ? configuredHistogramRaw : new float[]{0f, 0f, 0f, 0f, 0f};
    }

    private final OnnxModel coarseModel;
    private final OnnxModel baseModel;
    private final OnnxModel decoderModel;
    private final PipelineModels models;
    private final boolean ownsModels;
    private WorldPipeline riverInputs;
    private final String latentSampler;
    private final int decoderSide;
    private final int decoderStride;
    private DecoderDiskCache disk;
    private byte[] diskNamespace;
    private String backendFingerprint;
    private volatile SyntheticMapFactory syntheticMapFactory;
    private volatile long seed;
    private boolean realistic;
    private int terrainProfile;

    private final MemoryTileStore tileStore;
    private final boolean river;
    private final long latentCacheLimitBytes;
    private final int latentBatchSize;

    final InfiniteTensor coarse;
    final InfiniteTensor latents;
    final InfiniteTensor residual;

    /**
     * Uses shared models from PipelineModels (e.g. from mod init).
     * Does not close models on close(). Seed is 64-bit (Python: {@code seed & 0xFFFFFFFFFFFFFFFF}).
     */
    public WorldPipeline(long seed, PipelineModels models) {
        this(seed, models, 0);
    }

    public WorldPipeline(long seed, PipelineModels models, int naturalTerrainProfile) {
        this(seed, models, false, false, naturalTerrainProfile);
    }

    /** Loads its own models (e.g. for tests). Caller must close. */
    public WorldPipeline(long seed) {
        this(seed, 0);
    }

    public WorldPipeline(long seed, int naturalTerrainProfile) {
        this(seed, new PipelineModels(), true, false, naturalTerrainProfile);
        enableDecoderDiskCache();
    }

    private WorldPipeline(long seed, PipelineModels models, boolean ownsModels, boolean river, int profile) {
        this.seed = seed;
        this.terrainProfile = profile;
        this.realistic = profile >= 3 && profile <= 5;
        this.models = models;
        this.ownsModels = ownsModels;
        this.river = river;
        // An atlas may revisit both ends of a basin. Keep its two overlapping
        // latent stages resident across the traversal (341 windows per stage).
        latentCacheLimitBytes = (river ? 32L : 100L) << 20;
        latentBatchSize = river ? 1 : 4;
        coarseModel = models.getCoarseModel();
        baseModel = models.getBaseModel();
        decoderModel = models.getDecoderModel();
        try {
            latentSampler = System.getProperty("td.inference.latentSampler", "blended");
            decoderSide = Integer.parseInt(System.getProperty("td.inference.decoderSide", Integer.toString(DECODER_TILE_SIZE)));
            decoderStride = Integer.parseInt(System.getProperty("td.inference.decoderStride",
                    Integer.toString(decoderSide * 3 / 4)));
            if ((decoderSide != 256 && decoderSide != 512) || decoderStride < decoderSide / 2
                    || decoderStride >= decoderSide || decoderStride % LATENT_COMPRESSION != 0) {
                throw new IllegalArgumentException("Decoder side must be 256 or 512 with a latent-grid aligned overlapping stride");
            }
            syntheticMapFactory = new SyntheticMapFactory(seed, realistic);
            tileStore = new MemoryTileStore();
            coarse = buildCoarseStage();
            latents = buildLatentStage();
            residual = buildDecoderStage();
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /**
     * Called on the existing inference worker only. Which neighbouring windows are
     * already cached changes the base model's batch and can flip drainage at saddles.
     * Keep both latent steps and their decoder outputs separate, sharing only the
     * loaded model sessions. The river atlas already persists the resulting inputs.
     */
    WorldPipeline riverInputs() {
        if (riverInputs == null) riverInputs = new WorldPipeline(seed, models, false, true, terrainProfile);
        return riverInputs;
    }

    private void discardRiverInputs() {
        if (riverInputs != null) {
            riverInputs.close();
            riverInputs = null;
        }
    }

    /** Lightweight seed change (Python change_seed): update seed and synthetic map, clear tile caches. Models stay loaded. */
    public void setSeed(long newSeed) {
        setSeed(newSeed, terrainProfile);
    }

    public void setSeed(long newSeed, int naturalTerrainProfile) {
        boolean nextRealistic = naturalTerrainProfile >= 3 && naturalTerrainProfile <= 5;
        if (newSeed == seed && terrainProfile == naturalTerrainProfile) return;
        SyntheticMapFactory next = new SyntheticMapFactory(newSeed, nextRealistic);
        discardRiverInputs();
        this.seed = newSeed;
        this.terrainProfile = naturalTerrainProfile;
        this.realistic = nextRealistic;
        this.syntheticMapFactory = next;
        tileStore.clearAllCaches();
        if (disk != null) {
            try { diskNamespace = decoderNamespace(); }
            catch (IllegalStateException unavailable) {
                LOG.warn("Could not identify the new seed for decoder caching", unavailable);
                closeDiskCache();
            }
        }
    }

    /** Called for gameplay after binding the world seed, or for a standalone experiment. */
    void enableDecoderDiskCache() {
        int budget = Integer.getInteger("td.inference.decoderDiskMiB", 0);
        if (budget <= 0 || disk != null || decoderSide != DECODER_TILE_SIZE || models.memoryPlan().offload()
                || !"CUDA".equals(OnnxModel.getResolvedInferenceProvider())) return;
        try {
            Process probe = new ProcessBuilder("nvidia-smi", "--query-gpu=uuid,name,driver_version",
                    "--format=csv,noheader").redirectErrorStream(true).start();
            try {
                if (!probe.waitFor(2, TimeUnit.SECONDS) || probe.exitValue() != 0) throw new IOException("GPU identity unavailable");
                backendFingerprint = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                if (backendFingerprint.isEmpty()) throw new IOException("Empty GPU identity");
            } finally { probe.destroy(); }
            diskNamespace = decoderNamespace();
            disk = new DecoderDiskCache(ModelAssetManager.resolveAssetPath("decoder-window-cache/windows-v1.bin"),
                    Math.multiplyExact((long) budget, 1L << 20), Boolean.getBoolean("td.inference.decoderDiskReadOnly"));
        } catch (IOException | RuntimeException failure) {
            LOG.warn("Decoder disk cache unavailable; continuing terrain inference", failure);
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    private byte[] decoderNamespace() {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            String identity = String.join("\n", "init_residual_map-v1", Long.toString(seed), latentSampler,
                    decoderSide + "/" + decoderStride, syntheticMapFactory.conditioningFingerprint(),
                    coarseModel.sourceFingerprint(), baseModel.sourceFingerprint(), decoderModel.sourceFingerprint(),
                    backendFingerprint, String.valueOf(System.getenv("CUDA_VISIBLE_DEVICES")), System.getProperty("java.version"),
                    System.getProperty("os.arch"), System.getProperty("os.version"));
            sha.update(identity.getBytes(StandardCharsets.UTF_8));
            for (String name : List.of("world_pipeline_config.json", "pipeline_data.json"))
                sha.update(Files.readAllBytes(ModelAssetManager.resolveAssetPath(name)));
            for (Class<?> type : List.of(WorldPipeline.class, GaussianNoisePatch.class, PortableRng.class, EDMScheduler.class)) {
                try (var code = type.getResourceAsStream(type.getSimpleName() + ".class")) {
                    if (code == null) throw new IOException("Missing generator code identity: " + type.getName());
                    sha.update(code.readAllBytes());
                }
            }
            return sha.digest();
        } catch (IOException | NoSuchAlgorithmException failure) { throw new IllegalStateException("Cannot identify decoder inputs", failure); }
    }

    // =========================================================================
    // Coarse Stage
    // =========================================================================

    private InfiniteTensor buildCoarseStage() {
        int S = COARSE_TILE_SIZE, ST = COARSE_TILE_STRIDE;
        float[] ww = linearWeightWindow(S);
        TensorWindow outWin = new TensorWindow(new int[]{7, S, S}, new int[]{7, ST, ST});
        return tileStore.getOrCreate("base_coarse_map", new Integer[]{7, null, null},
                (wi, args) -> coarseTile(wi, ww), outWin,
                new InfiniteTensor[]{}, new TensorWindow[]{}, (river ? 2L : 100L) << 20);
    }

    private FloatTensor coarseTile(int[] wi, float[] ww) {
        int S = COARSE_TILE_SIZE, ST = COARSE_TILE_STRIDE;
        int i = wi[1], j = wi[2];
        int i1 = i * ST, j1 = j * ST;

        // Synthetic map conditioning: channels [elev_sqrt, temp, tempStd, precip, precipStd]
        // Python call: synthetic_map_factory(j1, i1, j2, i2)
        // Coordinates are intentionally swapped
        float[][][] syn = syntheticMapFactory.sample(j1, i1, j1 + S, i1 + S);

        // Modify temp channel (index 1): where <= 20, scale toward 20
        for (int r = 0; r < S; r++)
            for (int c = 0; c < S; c++) {
                float v = syn[1][r][c];
                if (v <= 20f) syn[1][r][c] = (v - 20f) * 1.25f + 20f;
            }

        // Normalize with MODEL_MEANS/STDS indices [0,2,3,4,5]
        int[] meanIdx = {0, 2, 3, 4, 5};
        float[] condImg = new float[5 * S * S];
        for (int ch = 0; ch < 5; ch++) {
            float mean = MODEL_MEANS[meanIdx[ch]], std = MODEL_STDS[meanIdx[ch]];
            for (int px = 0; px < S * S; px++)
                condImg[ch * S * S + px] = (syn[ch][px / S][px % S] - mean) / std;
        }

        // Conditioning noise: Gaussian noise (5, S, S)
        float[] condNoise = GaussianNoisePatch.generateFlat(seed, i1, j1, S, S, 5, S, S);

        // cond_img_mixed = cos(t_cond) * normalized + sin(t_cond) * noise
        float[] condMixed = new float[5 * S * S];
        for (int ch = 0; ch < 5; ch++) {
            float cosT = (float) Math.cos(Math.atan(COND_SNR[ch]));
            float sinT = (float) Math.sin(Math.atan(COND_SNR[ch]));
            for (int px = 0; px < S * S; px++) {
                condMixed[ch * S * S + px] = cosT * condImg[ch * S * S + px]
                        + sinT * condNoise[ch * S * S + px];
            }
        }

        // Initial sample: (6, S, S) noise * sigma_max
        EDMScheduler sched = new EDMScheduler(20);
        float[] sample = GaussianNoisePatch.generateFlat(seed + 1, i1, j1, S, S, 6, S, S);
        for (int k = 0; k < sample.length; k++) sample[k] *= sched.sigmas[0];

        // 20-step DPM-Solver++
        float[][] condInputs = new float[5][1];
        long[][] condShapes  = new long[5][1];
        for (int ci = 0; ci < 5; ci++) { condInputs[ci] = new float[]{COND_VALS[ci]}; condShapes[ci] = new long[]{1}; }

        LOG.debug("Coarse model called for chunk ({}, {}) tile pixels [{}, {}]-[{}, {}] (20 steps)", i, j, i1, j1, i1 + S, j1 + S);
        for (int step = 0; step < 20; step++) {
            float sigma  = sched.sigmas[step];
            float cnoise = EDMScheduler.trigflowPreconditionNoise(sigma);
            float[] scaledIn = EDMScheduler.preconditionInputs(sample, sigma);

            float[] xIn = new float[11 * S * S];
            System.arraycopy(scaledIn, 0, xIn, 0, 6 * S * S);
            System.arraycopy(condMixed, 0, xIn, 6 * S * S, 5 * S * S);

            float[] modelOut = coarseModel.runModel(
                    xIn, new long[]{1, 11, S, S}, new float[]{cnoise}, condInputs, condShapes);
            sample = sched.step(modelOut, sample);
        }

        // Denormalize: sample / sigma_data → raw, then * STDS + MEANS
        float[] out = new float[6 * S * S];
        for (int ch = 0; ch < 6; ch++)
            for (int px = 0; px < S * S; px++)
                out[ch * S * S + px] = (sample[ch * S * S + px] / SIGMA_DATA) * MODEL_STDS[ch] + MODEL_MEANS[ch];

        // ch1 = ch0 - ch1 (convert to p5)
        for (int px = 0; px < S * S; px++)
            out[S * S + px] = out[px] - out[S * S + px];

        // The latent model consumes both heights. Shape the physical mean
        // and valley floor together before the overlapping windows are blended.
        if (syntheticMapFactory.proceduralRanges()) {
            for (int r = 0; r < S; r++) for (int c = 0; c < S; c++)
                RealisticTerrainClimate.uplift(seed, j1 + c, i1 + r, out, r * S + c, S * S);
        }

        // Output: (7, S, S) = [6 channels * weight | weight]
        FloatTensor result = new FloatTensor(new int[]{7, S, S});
        for (int ch = 0; ch < 6; ch++)
            for (int px = 0; px < S * S; px++)
                result.data[ch * S * S + px] = out[ch * S * S + px] * ww[px];
        System.arraycopy(ww, 0, result.data, 6 * S * S, S * S);
        return result;
    }

    // =========================================================================
    // Latent Stage
    // =========================================================================

    private InfiniteTensor buildLatentStage() {
        int S = LATENT_TILE_SIZE, ST = LATENT_TILE_STRIDE;
        TensorWindow outWin = new TensorWindow(new int[]{6, S, S}, new int[]{6, ST, ST});
        TensorWindow coarseWin = new TensorWindow(new int[]{7, 4, 4}, new int[]{7, 1, 1}, new int[]{0, -1, -1});
        float[] ww = linearWeightWindow(S);
        float tInit = (float) Math.atan(EDMScheduler.SIGMA_MAX / SIGMA_DATA);
        float interT = (float) Math.atan(0.35f / SIGMA_DATA);
        if (latentSampler.equals("local_two_step")) {
            return tileStore.getOrCreateBatched("local_two_step_latent", new Integer[]{6, null, null},
                    (wis, args) -> {
                        List<FloatTensor> first = latentBatch(wis, null, args.get(0), tInit, 5819, ww);
                        return latentBatch(wis, first, args.get(0), interT, 5820, ww);
                    }, outWin, new InfiniteTensor[]{coarse}, new TensorWindow[]{coarseWin}, latentCacheLimitBytes, latentBatchSize);
        }
        if (!latentSampler.equals("blended") && !latentSampler.equals("one_step"))
            throw new IllegalArgumentException("Unknown td.inference.latentSampler: " + latentSampler);

        InfiniteTensor initLatent = tileStore.getOrCreateBatched(
                "init_latent_map", new Integer[]{6, null, null},
                (wis, args) -> latentBatch(wis, null, args.get(0), tInit, 5819, ww),
                outWin, new InfiniteTensor[]{coarse}, new TensorWindow[]{coarseWin},
                latentCacheLimitBytes, latentBatchSize);

        if (latentSampler.equals("one_step")) return initLatent;
        return tileStore.getOrCreateBatched(
                "step_latent_map_0", new Integer[]{6, null, null},
                (wis, args) -> latentBatch(wis, args.get(0), args.get(1), interT, 5820, ww),
                outWin, new InfiniteTensor[]{initLatent, coarse}, new TensorWindow[]{outWin, coarseWin},
                latentCacheLimitBytes, latentBatchSize);
    }

    private List<FloatTensor> latentBatch(List<int[]> wis, List<FloatTensor> prevSamples,
                                           List<FloatTensor> coarseSlices, float t,
                                           int seedOffset, float[] ww) {
        // As in riverInputs(), a saddle must have the same elevation regardless
        // of which neighbours were in memory when this window was requested.
        // The batch scheduler outlives same-seed world/profile switches.
        if (realistic && wis.size() > 1) {
            List<FloatTensor> results = new ArrayList<>(wis.size());
            for (int b = 0; b < wis.size(); b++) {
                results.addAll(latentBatch(wis.subList(b, b + 1),
                        prevSamples == null ? null : prevSamples.subList(b, b + 1),
                        coarseSlices.subList(b, b + 1), t, seedOffset, ww));
            }
            return results;
        }
        int S = LATENT_TILE_SIZE, ST = LATENT_TILE_STRIDE;
        int batch = wis.size();
        float cosT = (float) Math.cos(t), sinT = (float) Math.sin(t);

        // Intermediate storage: xT per batch element (needed for output step)
        float[][] xTArr = new float[batch][];

        float[] modelInBatch   = new float[batch * 5 * S * S];
        float[] condInputBatch = new float[batch * 58];

        for (int b = 0; b < batch; b++) {
            int[] ctx = wis.get(b);
            int i1 = ctx[1] * ST, j1 = ctx[2] * ST;

            // Build conditioning from coarse slice (7, 4, 4)
            float[] cond58 = buildLatentConditioning(coarseSlices.get(b));
            System.arraycopy(cond58, 0, condInputBatch, b * 58, 58);

            // The noise buffer becomes x_t in place and remains private to this batch.
            float[] xT = GaussianNoisePatch.generateFlat(seed + seedOffset, i1, j1, S, S, 5, S, S);
            int plane = S * S, batchOffset = b * 5 * plane;
            if (prevSamples == null) {
                for (int k = 0; k < xT.length; k++) {
                    xT[k] = cosT * 0f + sinT * (xT[k] * SIGMA_DATA);
                    modelInBatch[batchOffset + k] = xT[k] / SIGMA_DATA;
                }
            } else {
                float[] previous = prevSamples.get(b).data;
                for (int ch = 0; ch < 5; ch++) {
                    int base = ch * plane;
                    for (int px = 0; px < plane; px++) {
                        float weight = previous[5 * plane + px];
                        float sample = weight > 1e-6f ? previous[base + px] / weight * SIGMA_DATA : 0f;
                        int k = base + px;
                        xT[k] = cosT * sample + sinT * (xT[k] * SIGMA_DATA);
                        modelInBatch[batchOffset + k] = xT[k] / SIGMA_DATA;
                    }
                }
            }
            xTArr[b] = xT;
        }

        if (LOG.isDebugEnabled()) {
            String chunkList = wis.stream().map(w -> "(" + w[1] + "," + w[2] + ")").collect(Collectors.joining(", "));
            LOG.debug("Base model called for {} chunks: {}", batch, chunkList);
        }

        float[] noiseLabels = new float[batch];
        Arrays.fill(noiseLabels, t);

        float[] predBatch = baseModel.runModel(
                modelInBatch, new long[]{batch, 5, S, S},
                noiseLabels, new float[][]{condInputBatch}, new long[][]{{batch, 58}});

        // Build outputs: pred = -raw_model_out; sample = cos(t)*xT - sin(t)*sigma_data*pred
        List<FloatTensor> results = new ArrayList<>(batch);
        for (int b = 0; b < batch; b++) {
            float[] xT = xTArr[b];
            FloatTensor out = new FloatTensor(new int[]{6, S, S});
            for (int ch = 0; ch < 5; ch++) {
                int start = ch * S * S;
                for (int px = 0; px < S * S; px++) {
                    int k = start + px;
                    float pred = -predBatch[b * 5 * S * S + k];
                    out.data[k] = ((cosT * xT[k] - sinT * SIGMA_DATA * pred) / SIGMA_DATA) * ww[px];
                }
            }
            System.arraycopy(ww, 0, out.data, 5 * S * S, S * S);
            results.add(out);
        }
        return results;
    }

    /** Build 58-dim conditioning vector from a (7,4,4) coarse tile slice. */
    private float[] buildLatentConditioning(FloatTensor coarseSlice) {
        int N = 4 * 4;
        // Unnormalize: cond[:-1] / cond[-1] for each pixel
        float[] condFlat = new float[6 * N];
        for (int ch = 0; ch < 6; ch++)
            for (int px = 0; px < N; px++) {
                float w = coarseSlice.data[6 * N + px];
                condFlat[ch * N + px] = (w > 1e-6f) ? coarseSlice.data[ch * N + px] / w : 0f;
            }

        // Append mask channel (all ones = (1 - mean) / std normalized)
        float[] condImg7 = new float[7 * N];
        System.arraycopy(condFlat, 0, condImg7, 0, 6 * N);
        float maskNorm = (1.0f - COND_MEANS[6]) / COND_STDS[6];
        for (int px = 0; px < N; px++) condImg7[6 * N + px] = maskNorm;

        // Normalize all 7 channels
        for (int ch = 0; ch < 6; ch++)
            for (int px = 0; px < N; px++) {
                float v = (condFlat[ch * N + px] - COND_MEANS[ch]) / COND_STDS[ch];
                condImg7[ch * N + px] = Float.isNaN(v) ? 0f : v;
            }

        // Extract components
        float[] meansCrop    = new float[16]; System.arraycopy(condImg7, 0,      meansCrop, 0, 16);
        float[] p5Crop       = new float[16]; System.arraycopy(condImg7, 16,     p5Crop,    0, 16);
        float[] maskCrop     = new float[16]; System.arraycopy(condImg7, 6 * 16, maskCrop,  0, 16);
        float[] climateMeans = new float[4];
        for (int ch = 0; ch < 4; ch++) {
            float sum = 0;
            for (int r = 1; r < 3; r++) for (int c = 1; c < 3; c++)
                sum += condImg7[(2 + ch) * 16 + r * 4 + c];
            climateMeans[ch] = sum / 4f;
            if (Float.isNaN(climateMeans[ch])) climateMeans[ch] = 0f;
        }

        float noiseLevelNorm = (0f - 0.5f) * (float) Math.sqrt(12.0);
        float[] histRaw = HISTOGRAM_RAW;

        // mp_concat
        float[] out = new float[58];
        int off = 0;
        off = appendScaled(out, off, meansCrop,    MP_CONCAT_SCALES[0]);
        off = appendScaled(out, off, p5Crop,       MP_CONCAT_SCALES[1]);
        off = appendScaled(out, off, climateMeans, MP_CONCAT_SCALES[2]);
        off = appendScaled(out, off, maskCrop,     MP_CONCAT_SCALES[3]);
        off = appendScaled(out, off, histRaw,      MP_CONCAT_SCALES[4]);
        out[off] = noiseLevelNorm * MP_CONCAT_SCALES[5];
        return out;
    }

    // =========================================================================
    // Decoder Stage
    // =========================================================================

    private InfiniteTensor buildDecoderStage() {
        int S = decoderSide, ST = decoderStride, lc = LATENT_COMPRESSION;
        TensorWindow outWin  = new TensorWindow(new int[]{2, S, S},  new int[]{2, ST, ST});
        TensorWindow inpWin  = new TensorWindow(new int[]{6, S/lc, S/lc}, new int[]{6, ST/lc, ST/lc});
        float[] ww = linearWeightWindow(S);
        float t = (float) Math.atan(EDMScheduler.SIGMA_MAX / SIGMA_DATA);

        return tileStore.getOrCreate("init_residual_map", new Integer[]{2, null, null},
                (wi, args) -> decoderTile(wi, args.get(0), t, ww),
                outWin, new InfiniteTensor[]{latents}, new TensorWindow[]{inpWin}, (river ? 64L : 256L) << 20);
    }

    private FloatTensor decoderTile(int[] wi, FloatTensor latentSlice, float t, float[] ww) {
        byte[] cacheKey = null;
        if (disk != null) {
            cacheKey = DecoderDiskCache.key(diskNamespace, wi, latentSlice);
            FloatTensor restored = disk.read(cacheKey);
            if (restored != null) {
                tileStore.restoreWindow("init_residual_map", wi, restored);
                return restored;
            }
        }
        int S = decoderSide, ST = decoderStride, lc = LATENT_COMPRESSION;
        int Slc = S / lc;
        int i1 = wi[1] * ST, j1 = wi[2] * ST;
        float cosT = (float) Math.cos(t), sinT = (float) Math.sin(t);

        // Unnormalize latents channels 0..3 (4 channels)
        float[] latFlat = new float[4 * Slc * Slc];
        for (int ch = 0; ch < 4; ch++)
            for (int px = 0; px < Slc * Slc; px++) {
                float w = latentSlice.data[5 * Slc * Slc + px];
                latFlat[ch * Slc * Slc + px] = (w > 1e-6f) ? latentSlice.data[ch * Slc * Slc + px] / w : 0f;
            }

        // Nearest-neighbor upsample (4, Slc, Slc) → (4, S, S)
        float[] modelIn = new float[5 * S * S];
        nearestUpsampleInto(latFlat, 4, Slc, Slc, modelIn, S * S, S, S);

        // One flow-matching step (sample starts at zero)
        float[] xT = GaussianNoisePatch.generateFlat(seed + 5819, i1, j1, S, S, 1, S, S);
        for (int k = 0; k < S * S; k++) {
            xT[k] = sinT * xT[k] * SIGMA_DATA;
            modelIn[k] = xT[k] / SIGMA_DATA;
        }

        LOG.debug("Decoder model called for chunk ({}, {}) tile pixels [{}, {}]-[{}, {}]", wi[1], wi[2], i1, j1, i1 + S, j1 + S);
        float[] rawPred = decoderModel.runModel(modelIn, new long[]{1, 5, S, S}, new float[]{t}, null, null);

        // sample = cos(t)*xT - sin(t)*sigma_data*(-rawPred); then / sigma_data
        FloatTensor result = new FloatTensor(new int[]{2, S, S});
        for (int k = 0; k < S * S; k++) {
            float pred = -rawPred[k];  // decoder model output is negated
            float sample = (cosT * xT[k] - sinT * SIGMA_DATA * pred) / SIGMA_DATA;
            result.data[k] = sample * ww[k];
        }
        System.arraycopy(ww, 0, result.data, S * S, S * S);
        if (disk != null) disk.offer(cacheKey, result);
        return result;
    }

    // =========================================================================
    // Public API
    // =========================================================================

    /** Returns the current world seed. */
    public long getSeed() {
        return seed;
    }

    /** Returns the total count of newly computed tensor windows since startup. */
    public long getTotalComputedWindowCount() {
        return tileStore.getTotalComputedWindowCount();
    }

    /**
     * Opt-in, bounded per-stage tensor-window recompute evidence.  Stage IDs are
     * {@code base_coarse_map}, {@code init_latent_map}, {@code step_latent_map_0},
     * and {@code init_residual_map}. It is empty unless
     * {@code td.inference.requestTelemetry=true} was set before creation.
     */
    public java.util.Map<String, java.util.Map<String, Long>> windowTelemetry() {
        return tileStore.windowTelemetry();
    }

    /**
     * Returns a coarse tensor slice with shape [7, ci1-ci0, cj1-cj0].
     * Coordinates are in coarse index units (1 unit = 256 native pixels).
     * Channel 6 is the blend weight; channels 0–5 are weighted sums.
     */
    public FloatTensor getCoarseSlice(int ci0, int cj0, int ci1, int cj1) {
        return coarse.getSlice(new int[]{0, ci0, cj0}, new int[]{7, ci1, cj1});
    }

    /**
     * Returns a broad, coarse-model-only ecology field for block coordinates.
     * This reads cached coarse channels only; it never evaluates native terrain,
     * latent, or decoder stages.  Callers already serialize pipeline reads on
     * LocalTerrainProvider's inference executor, so this creates no executor.
     */
    public BroadEcologyClimate getBroadEcologyClimate(int blockI0, int blockJ0, int blockI1, int blockJ1, int scale) {
        return getCoarseOverview(blockI0, blockJ0, blockI1, blockJ1, scale, 0, true).climate();
    }

    public record CoarseOverview(BroadEcologyClimate climate, FloatTensor raw, int row, int column, int height, int width) { }

    /** One weighted coarse slice for both the broad ecology and the signed relief/lapse hints. */
    CoarseOverview getCoarseOverview(int blockI0, int blockJ0, int blockI1, int blockJ1,
                                    int scale, int lapseHalo, boolean ecology) {
        if (scale <= 0 || blockI1 <= blockI0 || blockJ1 <= blockJ0)
            throw new IllegalArgumentException("invalid broad ecology bounds");
        int stride = 32 * LATENT_COMPRESSION;
        int radius = Math.max(lapseHalo, ecology ? BroadEcologyClimate.smoothingRadius(scale, stride) : 0);
        int minI = BroadEcologyClimate.floorCoarse(blockI0, scale, stride);
        int minJ = BroadEcologyClimate.floorCoarse(blockJ0, scale, stride);
        int maxI = BroadEcologyClimate.floorCoarse(blockI1 - 1, scale, stride) + 1;
        int maxJ = BroadEcologyClimate.floorCoarse(blockJ1 - 1, scale, stride) + 1;
        int rawI0 = minI - radius, rawJ0 = minJ - radius;
        int rawI1 = maxI + radius + 1, rawJ1 = maxJ + radius + 1;
        int h = rawI1 - rawI0, w = rawJ1 - rawJ0, plane = h * w;
        FloatTensor raw = coarse.getSlice(new int[]{0, rawI0, rawJ0}, new int[]{7, rawI1, rawJ1});
        if (!ecology) return new CoarseOverview(null, raw, rawI0, rawJ0, h, w);
        float[] elevation = unweightCoarseChannel(raw.data, plane, 0);
        float[] temperature = unweightCoarseChannel(raw.data, plane, 2);
        float[] precipitation = unweightCoarseChannel(raw.data, plane, 4);
        float[] precipitationCv = unweightCoarseChannel(raw.data, plane, 5);
        var climate = new BroadEcologyClimate(elevation, temperature, precipitation, precipitationCv,
                rawI0, rawJ0, h, w, blockI0, blockJ0, blockI1, blockJ1, scale, stride);
        return new CoarseOverview(climate, raw, rawI0, rawJ0, h, w);
    }

    private static float[] unweightCoarseChannel(float[] data, int plane, int channel) {
        float[] result = new float[plane];
        for (int index = 0; index < plane; index++) {
            float weight = data[6 * plane + index];
            result[index] = weight > 1e-6f ? data[channel * plane + index] / weight : 0f;
        }
        return result;
    }

    /**
     * Get elevation and climate for a bounding box.
     *
     * @return float[2]: [0] = elev (H*W flat), [1] = climate (5*H*W flat, or null)
     */
    public float[][] get(int i1, int j1, int i2, int j2, boolean withClimate) {
        return surface(i1, j1, i2, j2, withClimate, false);
    }

    /** A third plane is only needed for complete or partial surface tiles with terrain traces. */
    float[][] surface(int i1, int j1, int i2, int j2, boolean withClimate, boolean withTrace) {
        int H = i2 - i1, W = j2 - j1;
        float[] traces = realistic && terrainProfile >= 4 && withClimate && withTrace ? new float[H * W] : null;
        float[] elevFlat = realistic ? realismInput(i1, j1, i2, j2).apply(RealisticTerrain.Settings.DEFAULT, traces)
                : computeElev(i1, j1, i2, j2);
        float[] climate = withClimate ? computeClimate(i1, j1, i2, j2, elevFlat, H, W) : null;
        return traces == null ? new float[][]{elevFlat, climate} : new float[][]{elevFlat, climate, traces};
    }

    /** Native-resolution input before local geomorphology, also used by offline replays.
     * Includes the active profile's coarse conditioning, before any gameplay scaling. */
    public RealisticTerrain.Input realismInput(int i1, int j1, int i2, int j2) {
        if (i2 <= i1 || j2 <= j1) throw new IllegalArgumentException("Empty terrain bounds");
        int halo = RealisticTerrain.HALO;
        int r0 = i1 - halo, c0 = j1 - halo, r1 = i2 + halo, c1 = j2 + halo;
        // Two spare latent samples protect the outermost support of the low-pass
        // filter from the decoder's extrapolated edge, even for unaligned crops.
        int extra = 2 * LATENT_COMPRESSION;
        float[] elevation = rawElevationCrop(r0 - extra, c0 - extra, r1 + extra, c1 + extra, r0, c0, r1, c1);
        var region = getCoarseOverview(r0, c0, r1, c1, 1, 2, true);
        if (syntheticMapFactory.proceduralRanges()) {
            MountainRelief.shape(elevation, c0, r0, c1 - c0, r1 - r0, region.raw.data,
                    region.column, region.row, region.width, region.height, 32 * LATENT_COMPRESSION);
        }
        BroadEcologyClimate broad = region.climate;
        float[] temperature = new float[elevation.length], rain = new float[elevation.length];
        for (int z = r0, k = 0; z < r1; z++) for (int x = c0; x < c1; x++, k++) {
            var sample = broad.sample(x, z);
            temperature[k] = sample.temperature() - .006f * (Math.max(0, elevation[k]) - sample.elevation());
            rain[k] = Math.max(0, sample.precipitation());
        }
        return new RealisticTerrain.Input(seed, j1, i1, j2 - j1, i2 - i1,
                WorldPipelineModelConfig.nativeResolution(), elevation, temperature, rain,
                terrainProfile >= 4, terrainProfile == 5);
    }

    /**
     * Evaluate only an elevation crop, keeping the full query's Laplacian coordinates.
     * A smaller independent query is not equivalent: resize rounding depends on its bounds.
     */
    public float[] getElevationCrop(int i1, int j1, int i2, int j2,
                                    int cropI1, int cropJ1, int cropI2, int cropJ2) {
        if (cropI1 < i1 || cropJ1 < j1 || cropI2 > i2 || cropJ2 > j2
                || cropI2 <= cropI1 || cropJ2 <= cropJ1)
            throw new IllegalArgumentException("Elevation crop must fit its reference query");
        if (realistic) return realismInput(cropI1, cropJ1, cropI2, cropJ2).apply(RealisticTerrain.Settings.DEFAULT);
        return rawElevationCrop(i1, j1, i2, j2, cropI1, cropJ1, cropI2, cropJ2);
    }

    private float[] rawElevationCrop(int i1, int j1, int i2, int j2,
                                     int cropI1, int cropJ1, int cropI2, int cropJ2) {
        int lc = LATENT_COMPRESSION;
        float sigma = 5.0f;
        int ks = ((int) (sigma * 2) / 2) * 2 + 1;
        int padHr = (ks / 2 + 1) * lc;
        int pi1 = Math.floorDiv(i1 - padHr, lc) * lc;
        int pj1 = Math.floorDiv(j1 - padHr, lc) * lc;
        int pi2 = -Math.floorDiv(-(i2 + padHr), lc) * lc;
        int pj2 = -Math.floorDiv(-(j2 + padHr), lc) * lc;
        int pH = pi2 - pi1, pW = pj2 - pj1;
        float[] result = ExactLaplacianCrop.decode(pH, pW, pH / lc, pW / lc,
                cropI1 - pi1, cropJ1 - pj1, cropI2 - cropI1, cropJ2 - cropJ1, sigma, river || realistic,
                (r, c, h, w) -> unweightElevation(residual.getSlice(
                        new int[]{0, pi1 + r, pj1 + c}, new int[]{2, pi1 + r + h, pj1 + c + w}),
                        h, w, 0, 1, RESIDUAL_STD, RESIDUAL_MEAN),
                (r, c, h, w) -> unweightElevation(latents.getSlice(
                        new int[]{0, pi1 / lc + r, pj1 / lc + c},
                        new int[]{6, pi1 / lc + r + h, pj1 / lc + c + w}),
                        h, w, 4, 5, LOWFREQ_STD, LOWFREQ_MEAN));
        for (int k = 0; k < result.length; k++) {
            float value = result[k];
            result[k] = (float) (Math.signum(value) * value * value);
        }
        return result;
    }

    private static float[][] unweightElevation(FloatTensor tensor, int h, int w,
                                               int channel, int weightChannel, float std, float mean) {
        float[][] result = new float[h][w];
        int plane = h * w;
        for (int r = 0; r < h; r++) for (int c = 0; c < w; c++) {
            int index = r * w + c;
            float weight = tensor.data[weightChannel * plane + index];
            float value = weight > 1e-6f ? tensor.data[channel * plane + index] / weight : 0f;
            result[r][c] = value * std + mean;
        }
        return result;
    }

    // =========================================================================
    // Elevation
    // =========================================================================

    private float[] computeElev(int i1, int j1, int i2, int j2) {
        int lc = LATENT_COMPRESSION;
        float sigma = 5.0f;
        int ks = ((int) (sigma * 2) / 2) * 2 + 1;
        int padLr = ks / 2 + 1;
        int padHr = padLr * lc;

        // Align padding to lc-pixel grid
        int pi1 = Math.floorDiv(i1 - padHr, lc) * lc;
        int pj1 = Math.floorDiv(j1 - padHr, lc) * lc;
        int pi2 = -Math.floorDiv(-(i2 + padHr), lc) * lc;
        int pj2 = -Math.floorDiv(-(j2 + padHr), lc) * lc;
        int pH = pi2 - pi1, pW = pj2 - pj1;

        // Residual slice (2, pH, pW)
        FloatTensor resSlice = residual.getSlice(new int[]{0, pi1, pj1}, new int[]{2, pi2, pj2});
        float[][] residualP = new float[pH][pW];
        for (int r = 0; r < pH; r++)
            for (int c = 0; c < pW; c++) {
                float w = resSlice.data[pH * pW + r * pW + c];
                float v = (w > 1e-6f) ? resSlice.data[r * pW + c] / w : 0f;
                residualP[r][c] = v * RESIDUAL_STD + RESIDUAL_MEAN;
            }

        // Latent slice (6, lH, lW)
        int lH = pH / lc, lW = pW / lc;
        FloatTensor latSlice = latents.getSlice(
                new int[]{0, pi1 / lc, pj1 / lc}, new int[]{6, pi2 / lc, pj2 / lc});
        float[][] lowfreqP = new float[lH][lW];
        for (int r = 0; r < lH; r++)
            for (int c = 0; c < lW; c++) {
                float w = latSlice.data[5 * lH * lW + r * lW + c];
                float v = (w > 1e-6f) ? latSlice.data[4 * lH * lW + r * lW + c] / w : 0f;
                lowfreqP[r][c] = v * LOWFREQ_STD + LOWFREQ_MEAN;
            }

        float[][] newLowres = LaplacianUtils.laplacianDenoise(residualP, lowfreqP, sigma);
        float[][] elevP = LaplacianUtils.laplacianDecode(residualP, newLowres);

        int oi = i1 - pi1, oj = j1 - pj1, H = i2 - i1, W = j2 - j1;
        float[] flat = new float[H * W];
        for (int r = 0; r < H; r++)
            for (int c = 0; c < W; c++) {
                float es = elevP[oi + r][oj + c];
                flat[r * W + c] = (float) (Math.signum(es) * es * es);
            }
        return flat;
    }

    // =========================================================================
    // Climate
    // =========================================================================

    private float[] computeClimate(int i1, int j1, int i2, int j2,
                                    float[] elevFlat, int H, int W) {
        int lc = LATENT_COMPRESSION;
        int S = 32 * lc;  // native pixels per coarse pixel in stride sense

        int ci1 = Math.floorDiv(i1, S);
        int cj1 = Math.floorDiv(j1, S);
        int ci2 = -Math.floorDiv(-i2, S);
        int cj2 = -Math.floorDiv(-j2, S);

        int win = 15, pad = (win - 1) / 2 + 1;

        FloatTensor coarseSlice = coarse.getSlice(
                new int[]{0, ci1 - pad, cj1 - pad}, new int[]{7, ci2 + pad, cj2 + pad});
        int cH = ci2 + pad - (ci1 - pad);
        int cW = cj2 + pad - (cj1 - pad);

        // Unnormalize all 6 coarse channels
        float[][] coarseMap = new float[6][cH * cW];
        for (int ch = 0; ch < 6; ch++)
            for (int px = 0; px < cH * cW; px++) {
                float w = coarseSlice.data[6 * cH * cW + px];
                coarseMap[ch][px] = (w > 1e-6f) ? coarseSlice.data[ch * cH * cW + px] / w : 0f;
            }

        // Coarse elevation (undo sqrt): max(0, v)^2  — ocean pixels clamp to 0, matching Python
        float[] coarseElev = new float[cH * cW];
        for (int px = 0; px < cH * cW; px++) {
            float v = Math.max(0f, coarseMap[0][px]);
            coarseElev[px] = v * v;
        }

        // Windowed lapse-rate regression
        float[][][] lbt = LaplacianUtils.localBaselineTemperature(
                to2D(coarseMap[2], cH, cW), to2D(coarseElev, cH, cW), win, 0.02f);
        int lH = lbt[0].length, lW = lbt[0][0].length;

        // Central coarse (crop pad pixels from each side)
        int cenPad = win / 2;
        int cenH = cH - 2 * cenPad, cenW = cW - 2 * cenPad;
        float[][][] centralCoarse = new float[6][cenH][cenW];
        for (int ch = 0; ch < 6; ch++) {
            float[][] full = to2D(coarseMap[ch], cH, cW);
            centralCoarse[ch] = cropArray(full, cenPad, cenPad, cenH, cenW);
        }

        // Bilinear upsample to native resolution
        float[] climate = new float[5 * H * W];
        for (int r = 0; r < H; r++) {
            // fractional index into lbt/centralCoarse arrays (matches Python's u = (ii+0.5)/S - ci1 + 0.5)
            float gridY    = (i1 + r + 0.5f) / S - ci1 + 0.5f;
            float cenGridY = gridY;
            for (int c = 0; c < W; c++) {
                float gridX    = (j1 + c + 0.5f) / S - cj1 + 0.5f;
                float cenGridX = gridX;

                float tBase = bilinearSample2D(lbt[0], lH, lW, gridY, gridX);
                float beta  = bilinearSample2D(lbt[1], lH, lW, gridY, gridX);
                float tempReal = tBase + beta * Math.max(0f, elevFlat[r * W + c]);

                climate[r * W + c]             = tempReal;
                climate[H * W + r * W + c]     = bilinearSample2D(centralCoarse[3], cenH, cenW, cenGridY, cenGridX);
                climate[2 * H * W + r * W + c] = bilinearSample2D(centralCoarse[4], cenH, cenW, cenGridY, cenGridX);
                climate[3 * H * W + r * W + c] = bilinearSample2D(centralCoarse[5], cenH, cenW, cenGridY, cenGridX);
                climate[4 * H * W + r * W + c] = beta;
            }
        }
        return climate;
    }

    // =========================================================================
    // Static helpers
    // =========================================================================

    static float[] linearWeightWindow(int size) {
        float[] w = new float[size * size];
        float mid = (size - 1) / 2.0f, eps = 1e-3f;
        for (int r = 0; r < size; r++) {
            float wy = 1f - (1f - eps) * Math.min(1f, Math.abs(r - mid) / mid);
            for (int c = 0; c < size; c++) {
                float wx = 1f - (1f - eps) * Math.min(1f, Math.abs(c - mid) / mid);
                w[r * size + c] = wy * wx;
            }
        }
        return w;
    }

    static int appendScaled(float[] out, int off, float[] arr, float scale) {
        for (float v : arr) out[off++] = v * scale;
        return off;
    }

    static void nearestUpsampleInto(float[] src, int C, int sH, int sW, float[] dst, int offset, int dH, int dW) {
        for (int c = 0; c < C; c++)
            for (int r = 0; r < dH; r++) {
                int sr = r * sH / dH;
                for (int col = 0; col < dW; col++)
                    dst[offset + (c * dH + r) * dW + col] = src[c * sH * sW + sr * sW + col * sW / dW];
            }
    }

    static float[][] to2D(float[] flat, int H, int W) {
        float[][] a = new float[H][W];
        for (int r = 0; r < H; r++) System.arraycopy(flat, r * W, a[r], 0, W);
        return a;
    }

    static float[][] cropArray(float[][] src, int r0, int c0, int H, int W) {
        float[][] out = new float[H][W];
        for (int r = 0; r < H; r++) System.arraycopy(src[r + r0], c0, out[r], 0, W);
        return out;
    }

    static float bilinearSample2D(float[][] src, int H, int W, float gy, float gx) {
        float y = Math.max(0f, Math.min(H - 1f, gy));
        float x = Math.max(0f, Math.min(W - 1f, gx));
        int y0 = (int) y, y1 = Math.min(H - 1, y0 + 1);
        int x0 = (int) x, x1 = Math.min(W - 1, x0 + 1);
        float wy = y - y0, wx = x - x0;
        return (1-wy)*(1-wx)*src[y0][x0] + (1-wy)*wx*src[y0][x1]
             + wy*(1-wx)*src[y1][x0] + wy*wx*src[y1][x1];
    }

    private void closeDiskCache() {
        if (disk != null) {
            try { disk.close(); }
            catch (IOException failure) { LOG.warn("Could not close decoder cache", failure); }
            LOG.info("Decoder disk cache {}", disk.statistics());
            disk = null;
        }
    }

    @Override public void close() {
        discardRiverInputs();
        closeDiskCache();
        if (ownsModels) models.closeModels();
    }
}
