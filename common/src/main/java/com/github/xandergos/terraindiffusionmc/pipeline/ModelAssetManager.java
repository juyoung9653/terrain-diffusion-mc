package com.github.xandergos.terraindiffusionmc.pipeline;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.platform.PlatformPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Type;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Ensures model assets exist locally and match the expected SHA-256 hashes.
 *
 * <p>Assets are downloaded from a pinned Hugging Face commit into the game directory:
 * {@code .minecraft/terrain-diffusion-models}.
 */
public final class ModelAssetManager {
    private static final Logger LOG = LoggerFactory.getLogger(ModelAssetManager.class);
    private static final String MANIFEST_RESOURCE_PATH = "/model-assets-manifest.json";
    private static final long PROGRESS_LOG_THRESHOLD_BYTES = 100L * 1024L * 1024L;
    private static final Path MODEL_DIRECTORY = PlatformPaths.gameDir()
            .resolve("terrain-diffusion-models");
    private static final AtomicBoolean READY = new AtomicBoolean(false);
    private static final String FP16_DECODER_FILE = "decoder_model_fp16.onnx";
    private static final String FP16_DECODER_SHA256 =
            "af32fdd6955f15611c5fe4696f5a6c96dd008657b361f391db1c948739d125ee";
    private static final long FP16_DECODER_BYTES = 56_077_790L;
    private static volatile Path decoderAssetPath;
    private static volatile String decoderIdentity;
    private static final Gson GSON = new Gson();
    private static final Type MANIFEST_TYPE = new TypeToken<ModelAssetManifest>() {}.getType();

    private ModelAssetManager() {
    }

    /**
     * Ensures all required assets are present and verified.
     */
    public static void ensureAssetsReady() {
        if (READY.get()) {
            return;
        }
        synchronized (ModelAssetManager.class) {
            if (READY.get()) {
                return;
            }
            try {
                Files.createDirectories(MODEL_DIRECTORY);
                Path selectedDecoder = selectDecoderAsset();
                ModelAssetManifest manifest = loadManifest();
                String offlineHelpUrl = buildOfflineHelpUrl(manifest);
                boolean shouldValidatePreExistingModels = TerrainDiffusionConfig.validateModel();
                LOG.info("Preparing terrain diffusion model assets in {}", MODEL_DIRECTORY);
                for (Map.Entry<String, ManifestAsset> assetEntry : manifest.assets.entrySet()) {
                    String fileName = assetEntry.getKey();
                    ManifestAsset assetMetadata = assetEntry.getValue();
                    Path localAssetPath = MODEL_DIRECTORY.resolve(fileName);
                    ensureSingleAsset(localAssetPath, assetMetadata, manifest.revision, offlineHelpUrl, shouldValidatePreExistingModels);
                }
                if (selectedDecoder.getFileName().toString().equals(FP16_DECODER_FILE)) {
                    decoderIdentity = "fp16:" + FP16_DECODER_SHA256;
                } else if (shouldValidatePreExistingModels && manifest.assets.containsKey("decoder_model.onnx")) {
                    decoderIdentity = "fp32:" + manifest.assets.get("decoder_model.onnx").sha256;
                }
                LOG.info("Terrain diffusion model assets ready");
                decoderAssetPath = selectedDecoder;
                READY.set(true);
            } catch (RuntimeException runtimeException) {
                throw runtimeException;
            } catch (Exception exception) {
                throw new IllegalStateException("Failed to prepare terrain diffusion model assets", exception);
            }
        }
    }

    /**
     * Returns the local path for an asset in the model directory.
     */
    public static Path resolveAssetPath(String fileName) {
        return MODEL_DIRECTORY.resolve(fileName);
    }

    /** Selects a verified decoder without replacing the downloaded FP32 asset. */
    public static Path resolveDecoderAssetPath() {
        ensureAssetsReady();
        return decoderAssetPath;
    }

    public static boolean decoderUsesPreoptimizedGpuGraph() {
        return resolveDecoderAssetPath().getFileName().toString().equals(FP16_DECODER_FILE);
    }

    /** Identifies the actual decoder selected for this process, including a custom FP32 graph. */
    public static synchronized String decoderIdentity() {
        ensureAssetsReady();
        if (decoderIdentity == null) {
            try {
                decoderIdentity = "fp32:" + sha256Hex(decoderAssetPath);
            } catch (IOException error) {
                throw new IllegalStateException("Cannot identify the configured decoder: " + decoderAssetPath, error);
            }
        }
        return decoderIdentity;
    }

    private static Path selectDecoderAsset() throws IOException {
        String precision = TerrainDiffusionConfig.decoderPrecision();
        if ("fp32".equals(precision)) {
            LOG.info("Terrain diffusion decoder precision: fp32");
            return resolveAssetPath("decoder_model.onnx");
        }
        Path candidate = resolveAssetPath(FP16_DECODER_FILE);
        // This local derivative has no upstream download URL. Always verify it,
        // even when validation of custom upstream assets has been disabled.
        if (!Files.isRegularFile(candidate) || Files.size(candidate) != FP16_DECODER_BYTES
                || !FP16_DECODER_SHA256.equals(sha256Hex(candidate))) {
            throw new IllegalStateException("FP16 decoder missing or invalid: " + candidate
                    + ". Install the verified optimized FP16 decoder (SHA-256 " + FP16_DECODER_SHA256
                    + ") or set inference.decoder_precision=fp32. No precision fallback was applied.");
        }
        LOG.info("Terrain diffusion decoder precision: fp16 (verified SHA-256 {})", FP16_DECODER_SHA256);
        return candidate;
    }

    private static void ensureSingleAsset(
            Path localAssetPath,
            ManifestAsset assetMetadata,
            String revision,
            String offlineHelpUrl,
            boolean shouldValidatePreExistingModels
    ) throws IOException, InterruptedException {
        if (Files.exists(localAssetPath)) {
            if (!shouldValidatePreExistingModels) {
                LOG.info("Using pre-existing model asset '{}' without SHA validation (validate_model=false)",
                        localAssetPath.getFileName());
                return;
            }
            String existingHash = sha256Hex(localAssetPath);
            if (existingHash.equalsIgnoreCase(assetMetadata.sha256)) {
                LOG.info("Model asset '{}' already present and verified", localAssetPath.getFileName());
                return;
            }
            LOG.warn("Model asset '{}' hash mismatch. Re-downloading expected revision.", localAssetPath.getFileName());
        }
        Path lockPath = localAssetPath.resolveSibling(localAssetPath.getFileName() + ".download.lock");
        try (var channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            // Another process may have published the asset while we waited.
            if (Files.isRegularFile(localAssetPath) && sha256Hex(localAssetPath).equalsIgnoreCase(assetMetadata.sha256)) return;
            downloadAndVerifyAsset(localAssetPath, assetMetadata, revision, offlineHelpUrl);
        }
    }

    private static void downloadAndVerifyAsset(Path localAssetPath, ManifestAsset assetMetadata, String revision, String offlineHelpUrl) throws IOException, InterruptedException {
        String name = localAssetPath.getFileName().toString();
        Path part = localAssetPath.resolveSibling(name + "." + assetMetadata.sha256 + ".part");
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
            LOG.info("Downloading model asset '{}' ({})", name, humanReadableBytes(assetMetadata.sizeBytes));
            if (Files.exists(part) && Files.size(part) >= assetMetadata.sizeBytes) {
                if (Files.size(part) == assetMetadata.sizeBytes && sha256Hex(part).equalsIgnoreCase(assetMetadata.sha256)) {
                    Files.move(part, localAssetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    return;
                }
                Files.delete(part);
            }
            boolean usedPartial = Files.isRegularFile(part) && Files.size(part) > 0;
            for (;;) {
                transferAsset(client, assetMetadata, part, name);
                String downloadedHash = sha256Hex(part);
                if (downloadedHash.equalsIgnoreCase(assetMetadata.sha256)) break;
                Files.deleteIfExists(part);
                if (!usedPartial)
                    throw new IOException("SHA-256 mismatch for " + name + ". Expected " + assetMetadata.sha256 + " but got " + downloadedHash);
                LOG.warn("Checksum failed after resuming '{}', restarting its download", name);
                usedPartial = false;
            }
            Files.move(part, localAssetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            LOG.info("Downloaded and verified model asset '{}'", name);
        } catch (Exception exception) {
            if (isOfflineError(exception)) {
                throw new IllegalStateException(
                        "Terrain Diffusion models are missing and must be downloaded while online. " +
                                "Connect to the internet and restart Minecraft. Direct download: " + offlineHelpUrl +
                                " (revision " + revision + ")",
                        exception);
            }
            if (exception instanceof IOException ioException) {
                throw ioException;
            }
            if (exception instanceof InterruptedException interruptedException) {
                throw interruptedException;
            }
            throw new IllegalStateException("Failed downloading model asset: " + localAssetPath.getFileName(), exception);
        }
    }


    private static void transferAsset(HttpClient client, ManifestAsset asset, Path part, String name)
            throws IOException, InterruptedException {
        long offset = Files.exists(part) ? Files.size(part) : 0;
        for (;;) {
            var request = HttpRequest.newBuilder(URI.create(asset.url)).header("Accept-Encoding", "identity").GET();
            if (offset > 0) request.header("Range", "bytes=" + offset + "-");
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                int status = response.statusCode();
                long end = asset.sizeBytes;
                if (status == 200) {
                    offset = 0;
                } else if (status == 206) {
                    end = rangeEnd(response.headers().firstValue("Content-Range").orElse(""), offset, asset.sizeBytes);
                } else if (status == 416) {
                    end = -1;
                } else {
                    throw new IOException("Asset " + name + " returned HTTP " + status);
                }
                if (end < 0) {
                    if (offset == 0) throw new IOException("Invalid byte range for " + name);
                    offset = 0;
                    continue;
                }
                var mode = offset == 0 ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND;
                try (var out = Files.newOutputStream(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE, mode)) {
                    copyWithProgress(body, out, name, asset.sizeBytes, offset, end);
                }
                if (end == asset.sizeBytes) return;
                offset = end;
            }
        }
    }

    private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)", Pattern.CASE_INSENSITIVE);

    /** Returns the exclusive end only for a contiguous range of the pinned asset. */
    private static long rangeEnd(String header, long offset, long total) {
        var match = CONTENT_RANGE.matcher(header.trim());
        if (!match.matches()) return -1;
        try {
            long first = Long.parseLong(match.group(1)), last = Long.parseLong(match.group(2));
            return first == offset && last >= first && last < total && Long.parseLong(match.group(3)) == total ? last + 1 : -1;
        } catch (NumberFormatException invalid) {
            return -1;
        }
    }

    private static boolean isOfflineError(Exception exception) {
        Throwable current = exception;
        while (current != null) {
            if (current instanceof ConnectException
                    || current instanceof UnknownHostException
                    || current instanceof SocketTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static ModelAssetManifest loadManifest() {
        try (InputStream manifestStream = ModelAssetManager.class.getResourceAsStream(MANIFEST_RESOURCE_PATH);
             InputStreamReader manifestReader = new InputStreamReader(Objects.requireNonNull(manifestStream), StandardCharsets.UTF_8)) {
            ModelAssetManifest modelAssetManifest = GSON.fromJson(manifestReader, MANIFEST_TYPE);
            if (modelAssetManifest == null || modelAssetManifest.assets == null || modelAssetManifest.assets.isEmpty()) {
                throw new IllegalStateException("Model asset manifest is empty: " + MANIFEST_RESOURCE_PATH);
            }
            return modelAssetManifest;
        } catch (Exception exception) {
            throw new IllegalStateException("Failed to load model asset manifest from " + MANIFEST_RESOURCE_PATH, exception);
        }
    }

    private static String buildOfflineHelpUrl(ModelAssetManifest manifest) {
        return "https://huggingface.co/" + manifest.repositorySlug + "/tree/" + manifest.revision;
    }

    private static void copyWithProgress(
            InputStream responseStream,
            OutputStream fileOutputStream,
            String fileName,
            long expectedSizeBytes, long downloadedBytes, long end
    ) throws IOException {
        boolean shouldLogProgress = expectedSizeBytes >= PROGRESS_LOG_THRESHOLD_BYTES;
        byte[] copyBuffer = new byte[256 * 1024];
        int nextProgressPercent = expectedSizeBytes > 0 ? (int)(downloadedBytes * 10 / expectedSizeBytes + 1) * 10 : 10;
        int readCount;
        while ((readCount = responseStream.read(copyBuffer)) != -1) {
            if (readCount > end - downloadedBytes) throw new IOException("Response exceeds the advertised size for " + fileName);
            fileOutputStream.write(copyBuffer, 0, readCount);
            downloadedBytes += readCount;
            if (shouldLogProgress && expectedSizeBytes > 0) {
                int completedPercent = (int) ((downloadedBytes * 100L) / expectedSizeBytes);
                while (completedPercent >= nextProgressPercent && nextProgressPercent <= 100) {
                    LOG.info("Downloading '{}'... {}% ({}/{})",
                            fileName,
                            nextProgressPercent,
                            humanReadableBytes(downloadedBytes),
                            humanReadableBytes(expectedSizeBytes));
                    nextProgressPercent += 10;
                }
            }
        }
        if (downloadedBytes != end) throw new IOException("Incomplete download for " + fileName + ": " + downloadedBytes + "/" + end);
        if (!shouldLogProgress) {
            LOG.info("Downloading '{}'... {} downloaded",
                    fileName, humanReadableBytes(downloadedBytes));
        }
    }

    private static String sha256Hex(Path localFilePath) throws IOException {
        MessageDigest messageDigest = createSha256Digest();
        try (InputStream fileStream = Files.newInputStream(localFilePath);
             DigestInputStream digestInputStream = new DigestInputStream(fileStream, messageDigest)) {
            byte[] readBuffer = new byte[64 * 1024];
            while (digestInputStream.read(readBuffer) != -1) {
                // Streaming digest update happens inside DigestInputStream.
            }
        }
        return toHex(messageDigest.digest());
    }

    private static MessageDigest createSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException noSuchAlgorithmException) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", noSuchAlgorithmException);
        }
    }

    private static String toHex(byte[] digestBytes) {
        StringBuilder hexBuilder = new StringBuilder(digestBytes.length * 2);
        for (byte digestByte : digestBytes) {
            hexBuilder.append(String.format("%02x", digestByte));
        }
        return hexBuilder.toString();
    }

    private static String humanReadableBytes(long byteCount) {
        if (byteCount < 1024L) {
            return byteCount + " B";
        }
        double kibibytes = byteCount / 1024.0;
        if (kibibytes < 1024.0) {
            return String.format("%.1f KiB", kibibytes);
        }
        double mebibytes = kibibytes / 1024.0;
        if (mebibytes < 1024.0) {
            return String.format("%.1f MiB", mebibytes);
        }
        double gibibytes = mebibytes / 1024.0;
        return String.format("%.2f GiB", gibibytes);
    }

    private static final class ModelAssetManifest {
        String repositorySlug;
        String revision;
        Map<String, ManifestAsset> assets;
    }

    private static final class ManifestAsset {
        String sha256;
        long sizeBytes;
        String url;
    }
}
