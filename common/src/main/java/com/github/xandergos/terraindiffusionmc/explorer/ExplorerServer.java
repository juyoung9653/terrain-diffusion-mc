package com.github.xandergos.terraindiffusionmc.explorer;

import com.github.xandergos.terraindiffusionmc.config.TerrainDiffusionConfig;
import com.github.xandergos.terraindiffusionmc.infinitetensor.FloatTensor;
import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.pipeline.WorldPipelineModelConfig;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Embedded terrain explorer HTTP server. Java port of
 * terrain_diffusion/inference/explorer/server.py.
 *
 * <p>Bound to 127.0.0.1 only. All pipeline calls are routed through
 * LocalTerrainProvider's inference thread for thread safety.
 */
public final class ExplorerServer {

    private static final Logger LOG = LoggerFactory.getLogger(ExplorerServer.class);
    private static final Gson GSON = new Gson();

    private static final String[] CHANNEL_NAMES = {"Elev", "p5", "Temp", "T std", "Precip", "Precip CV"};
    private static final float NATIVE_RESOLUTION = WorldPipelineModelConfig.nativeResolution();

    private static volatile ExplorerServer running;
    private final HttpServer server;
    private final ExecutorService requests;
    private final WorldBiomes biomes;
    private final String worldSession = java.util.UUID.randomUUID().toString();
    private volatile LocalTerrainProvider.PreviewSession preview;

    // =========================================================================
    // Lifecycle
    // =========================================================================

    /** Optional live world adapter. Both sampling entry points run in the isolated preview scope. */
    public interface WorldBiomes {
        long worldSeed();
        SurfaceReader openReader();
        Comparison compare(int x, int z) throws Exception;
        default int markerScale() { return 0; }
        default List<Marker> markers() { return List.of(); }
    }
    public record Marker(String kind, int x, int y, int z, String evidence, Integer distance) {}
    @FunctionalInterface public interface SurfaceReader { Surface at(int x, int z); }
    public record Surface(int y, String id) { }
    public record Comparison(Surface predicted, Surface actual, String origin) { }

    public static int startIfNotRunning() throws IOException { return startIfNotRunning(null); }

    public static synchronized int startIfNotRunning(WorldBiomes biomes) throws IOException {
        if (running == null) {
            running = new ExplorerServer(biomes, TerrainDiffusionConfig.explorerPort(),
                    LocalTerrainProvider.getSeed(), WorldScaleManager.getCurrentScale());
            LOG.info("Terrain explorer started at http://127.0.0.1:{}", getPort());
        }
        return getPort();
    }

    private ExplorerServer(WorldBiomes biomes, int port, long seed, int scale) throws IOException {
        this.biomes = biomes;
        server = HttpServer.create();
        route("/", ExplorerServer::handleRoot);
        route("/api/status", this::handleStatus);
        route("/api/seed", this::handleSeed);
        route("/api/new_seed", this::handleNewSeed);
        route("/api/coarse.png", ExplorerServer::handleCoarsePng);
        route("/api/coarse_data.json", ExplorerServer::handleCoarseData);
        route("/api/coarse_stats", ExplorerServer::handleCoarseStats);
        route("/api/detail.png", ExplorerServer::handleDetailPng);
        route("/api/detail_raw", ExplorerServer::handleDetailRaw);
        route("/api/detail_biomes", this::handleDetailBiomes);
        route("/api/generated_biomes", this::handleGeneratedBiomes);
        route("/api/world_markers", this::handleWorldMarkers);
        // Single-thread executor matches Python's threaded=False
        requests = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "terrain-explorer-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(command -> requests.execute(() -> {
            LocalTerrainProvider.PreviewSession current = preview;
            if (current == null) return;
            try { current.run(command); }
            catch (CancellationException closed) {
                LOG.debug("Ignoring explorer request from a stopped world");
            } catch (Exception failure) {
                LOG.warn("Explorer request failed", failure);
            }
        }));
        preview = LocalTerrainProvider.createPreviewSession(seed, scale);
        try {
            server.bind(new InetSocketAddress("127.0.0.1", port), 0);
            server.start();
        } catch (IOException | RuntimeException failure) {
            shutdown();
            throw failure;
        }
    }

    public static synchronized void stop() {
        if (running != null) {
            running.shutdown();
            running = null;
            LOG.info("Terrain explorer stopped.");
        }
    }

    private void shutdown() {
        synchronized (this) {
            preview.close();
            preview = null;
        }
        server.stop(0);
        requests.shutdownNow();
    }

    private synchronized void selectSeed(long seed) {
        if (preview == null) throw new CancellationException("Explorer stopped");
        if (preview.seed() == seed) return;
        LocalTerrainProvider.PreviewSession old = preview;
        preview = LocalTerrainProvider.createPreviewSession(seed, old.scale(), old.naturalTerrainProfile(), old.independentBiomes());
        old.close();
    }

    public static boolean isRunning() {
        return running != null;
    }

    public static int getPort() {
        ExplorerServer current = running;
        return current == null ? -1 : current.server.getAddress().getPort();
    }

    // =========================================================================
    // Handlers — direct port of server.py routes
    // =========================================================================

    /** GET / → serve index.html */
    private static void handleRoot(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try (InputStream in = ExplorerServer.class.getResourceAsStream(
                "/assets/terrain-diffusion-mc/explorer/index.html")) {
            if (in == null) {
                sendError(ex, 404, "index.html not found");
                return;
            }
            byte[] body = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
        } finally {
            ex.close();
        }
    }

    /** GET /api/status → {seed, channels, native_resolution, scale} */
    private void handleStatus(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("seed", Long.toUnsignedString(LocalTerrainProvider.getSeed()));
            resp.put("channels", Arrays.asList(CHANNEL_NAMES));
            resp.put("native_resolution", NATIVE_RESOLUTION);
            resp.put("scale", WorldScaleManager.getCurrentScale());
            if (biomes != null) resp.put("world_seed", Long.toUnsignedString(biomes.worldSeed()));
            if (biomes != null && biomes.markerScale() == WorldScaleManager.getCurrentScale())
                resp.put("marker_session", worldSession);
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            resp.put("td_biomes", biomes != null);
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendError(ex, 500, e.getMessage());
        }
    }

    /** Reject foreign pages before even a map image request can schedule terrain work. */
    private void route(String path, HttpHandler handler) {
        server.createContext(path, ex -> {
            ex.getResponseHeaders().set("X-Frame-Options", "DENY");
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Cross-Origin-Resource-Policy", "same-origin");
            if (!path.equals(ex.getRequestURI().getRawPath())) sendError(ex, 404, "Unknown map endpoint");
            else if (!localRequest(ex)) sendError(ex, 403, "Use the local explorer");
            else handler.handle(ex);
        });
    }

    private static boolean localRequest(HttpExchange ex) {
        String host = ex.getRequestHeaders().getFirst("Host");
        String origin = ex.getRequestHeaders().getFirst("Origin");
        String site = ex.getRequestHeaders().getFirst("Sec-Fetch-Site");
        int port = ex.getLocalAddress().getPort();
        return ex.getRemoteAddress().getAddress().isLoopbackAddress()
                && (("127.0.0.1:" + port).equals(host) || ("localhost:" + port).equals(host)
                    || port == 80 && ("127.0.0.1".equals(host) || "localhost".equals(host)))
                && (site == null || site.equals("same-origin") || site.equals("none"))
                && (origin == null || origin.equals("http://" + host));
    }

    /** An old browser tab must not inherit another world using the same port and seed. */
    private void handleWorldMarkers(HttpExchange ex) throws IOException {
        if (!worldSession.equals(ex.getRequestHeaders().getFirst("X-TD-World"))) {
            sendError(ex, 403, "This map belongs to a different world session");
            return;
        }
        var query = parseQuery(ex.getRequestURI());
        if (!debugAvailable(ex, query)) return;
        int scale = WorldScaleManager.getCurrentScale();
        if (biomes.markerScale() != scale || !Integer.toString(scale).equals(query.get("scale"))) {
            sendError(ex, 409, "World scale changed");
            return;
        }
        sendJson(ex, 200, Map.of("seed", Long.toUnsignedString(biomes.worldSeed()),
                "scale", scale, "markers", biomes.markers()));
    }

    /** Accept exact signed or unsigned decimal seeds, including the string returned by status. */
    private void handleSeed(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("POST")) { send405(ex); return; }
        try {
            JsonObject data = GSON.fromJson(readBody(ex, 1024), JsonObject.class);
            JsonElement value = data == null ? null : data.get("seed");
            if (value == null || !value.isJsonPrimitive() || !value.getAsString().matches("-?[0-9]+")) {
                sendError(ex, 400, "Enter a decimal integer seed");
                return;
            }
            String decimal = value.getAsString();
            long seed = decimal.startsWith("-") ? Long.parseLong(decimal) : Long.parseUnsignedLong(decimal);
            selectSeed(seed);
            sendJson(ex, 200, Map.of("seed", Long.toUnsignedString(seed)));
        } catch (NumberFormatException e) {
            sendError(ex, 400, "Seed is outside the 64-bit range");
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /** POST /api/new_seed → {seed} */
    private void handleNewSeed(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("POST")) { send405(ex); return; }
        try {
            long seed = ThreadLocalRandom.current().nextLong();
            selectSeed(seed);
            sendJson(ex, 200, Map.of("seed", Long.toUnsignedString(seed)));
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /**
     * GET /api/coarse.png — port of coarse_png() + _coarse_channel().
     * Query params: channel, ci0, ci1, cj0, cj1, ch{0,2,3,4,5}_min/max
     * Response headers: X-Vmin, X-Vmax
     */
    private static void handleCoarsePng(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int channel = getInt(q, "channel", 0);
            int ci0 = getInt(q, "ci0", -50), ci1 = getInt(q, "ci1", 50);
            int cj0 = getInt(q, "cj0", -50), cj1 = getInt(q, "cj1", 50);

            float[] data = coarseChannel(ci0, ci1, cj0, cj1, channel);
            int H = ci1 - ci0, W = cj1 - cj0;

            // Precipitation: log1p(max(v,0)) before normalizing (matches Python)
            float[] display = data.clone();
            if (channel == 4) {
                for (int i = 0; i < display.length; i++)
                    display[i] = (float) Math.log1p(Math.max(0f, display[i]));
            }
            float vmin = nanMin(display), vmax = nanMax(display);
            if (vmax == vmin) vmax = vmin + 1f;

            // Viridis colormap
            float[][] rgba = new float[4][H * W];
            for (int i = 0; i < H * W; i++) {
                float t = (display[i] - vmin) / (vmax - vmin);
                float[] rgb = Colormaps.viridis(clamp01(t));
                rgba[0][i] = rgb[0]; rgba[1][i] = rgb[1]; rgba[2][i] = rgb[2]; rgba[3][i] = 1f;
            }

            // Optional filter: dim non-matching pixels to 30% (matches Python rgba[~mask, :3] *= 0.3)
            int[] filterChs = {0, 2, 3, 4, 5};
            boolean filterActive = false;
            for (int ch : filterChs) {
                if (q.containsKey("ch" + ch + "_min") || q.containsKey("ch" + ch + "_max")) {
                    filterActive = true; break;
                }
            }
            if (filterActive) {
                boolean[] mask = new boolean[H * W];
                Arrays.fill(mask, true);
                for (int ch : filterChs) {
                    Float lo = getFloat(q, "ch" + ch + "_min");
                    Float hi = getFloat(q, "ch" + ch + "_max");
                    if (lo == null && hi == null) continue;
                    float[] chData = coarseChannel(ci0, ci1, cj0, cj1, ch);
                    for (int i = 0; i < H * W; i++) {
                        if (lo != null && chData[i] < lo) mask[i] = false;
                        if (hi != null && chData[i] > hi) mask[i] = false;
                    }
                }
                for (int i = 0; i < H * W; i++) {
                    if (!mask[i]) {
                        rgba[0][i] *= 0.3f; rgba[1][i] *= 0.3f; rgba[2][i] *= 0.3f;
                    }
                }
            }

            byte[] png = toPng(rgba, H, W);
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.getResponseHeaders().set("X-Vmin", String.format("%.3f", vmin));
            ex.getResponseHeaders().set("X-Vmax", String.format("%.3f", vmax));
            ex.getResponseHeaders().set("Access-Control-Expose-Headers", "X-Vmin, X-Vmax");
            ex.sendResponseHeaders(200, png.length);
            ex.getResponseBody().write(png);
        } catch (Exception e) {
            LOG.error("coarse.png error", e);
            sendError(ex, 400, e.getMessage());
        } finally {
            ex.close();
        }
    }

    /**
     * GET /api/coarse_data.json — port of coarse_data().
     * Returns all 6 channel values as 2D arrays for client-side hover.
     */
    private static void handleCoarseData(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int ci0 = getInt(q, "ci0", -50), ci1 = getInt(q, "ci1", 50);
            int cj0 = getInt(q, "cj0", -50), cj1 = getInt(q, "cj1", 50);
            int H = ci1 - ci0, W = cj1 - cj0;

            Map<String, Object> channels = new LinkedHashMap<>();
            for (int ch = 0; ch < CHANNEL_NAMES.length; ch++) {
                float[] flat = coarseChannel(ci0, ci1, cj0, cj1, ch);
                channels.put(CHANNEL_NAMES[ch], roundedGrid(flat, H, W, 2));
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ci0", ci0); resp.put("ci1", ci1);
            resp.put("cj0", cj0); resp.put("cj1", cj1);
            resp.put("channels", channels);
            sendJson(ex, 200, resp);
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /** GET /api/coarse_stats — port of coarse_stats(). */
    private static void handleCoarseStats(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int ci0 = getInt(q, "ci0", -50), ci1 = getInt(q, "ci1", 50);
            int cj0 = getInt(q, "cj0", -50), cj1 = getInt(q, "cj1", 50);

            Map<String, Object> stats = new LinkedHashMap<>();
            for (int ch = 0; ch < CHANNEL_NAMES.length; ch++) {
                float[] data = coarseChannel(ci0, ci1, cj0, cj1, ch);
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("name", CHANNEL_NAMES[ch]);
                entry.put("min", round3(nanMin(data)));
                entry.put("max", round3(nanMax(data)));
                stats.put(String.valueOf(ch), entry);
            }
            sendJson(ex, 200, stats);
        } catch (Exception e) {
            sendError(ex, 400, e.getMessage());
        }
    }

    /**
     * GET /api/detail.png — port of detail_png().
     * Query params: ci, cj, detail_size, pan_i, pan_j, mode
     */
    private static void handleDetailPng(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int ci         = getInt(q, "ci", 0);
            int cj         = getInt(q, "cj", 0);
            int detailSize = boundedDetailSize(q);
            int panI       = getInt(q, "pan_i", 0);
            int panJ       = getInt(q, "pan_j", 0);
            String mode    = q.getOrDefault("mode", "relief");

            int centerI = ci * 256 + panI;
            int centerJ = cj * 256 + panJ;
            int half    = detailSize / 2;

            float[][] out = LocalTerrainProvider.getPipelineData(
                    centerI - half, centerJ - half, centerI + half, centerJ + half,
                    mode.equals("temperature"));
            float[] elevFlat  = out[0];
            float[] climate   = out[1];
            int H = detailSize, W = detailSize;

            float[][] rgba;
            if (mode.equals("elevation")) {
                float vmin = nanMin(elevFlat), vmax = nanMax(elevFlat);
                if (vmax == vmin) vmax = vmin + 1f;
                rgba = applyColormap1D(elevFlat, H, W, vmin, vmax, "terrain");
            } else if (mode.equals("temperature") && climate != null) {
                // climate[0] = temperature channel (H*W floats)
                float[] temp = Arrays.copyOfRange(climate, 0, H * W);
                float vmin = nanMin(temp), vmax = nanMax(temp);
                if (vmax == vmin) vmax = vmin + 1f;
                rgba = applyColormap1D(temp, H, W, vmin, vmax, "rdbu_r");
            } else {
                // relief mode (default)
                float[][] reliefRgb = ReliefMap.getReliefMap(elevFlat, H, W, 90.0);
                rgba = new float[4][H * W];
                for (int i = 0; i < H * W; i++) {
                    rgba[0][i] = reliefRgb[0][i];
                    rgba[1][i] = reliefRgb[1][i];
                    rgba[2][i] = reliefRgb[2][i];
                    rgba[3][i] = 1f;
                }
            }

            byte[] png = toPng(rgba, H, W);
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.sendResponseHeaders(200, png.length);
            ex.getResponseBody().write(png);
        } catch (Exception e) {
            LOG.error("detail.png error", e);
            sendError(ex, 400, e.getMessage());
        } finally {
            ex.close();
        }
    }

    /**
     * GET /api/detail_raw — port of detail_raw().
     * Binary: int16-LE elevation (H*W*2 bytes) + float32-LE temperature (H*W*4 bytes).
     * Headers: X-Height, X-Width, X-Has-Temp.
     */
    private static void handleDetailRaw(HttpExchange ex) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return; }
        try {
            Map<String, String> q = parseQuery(ex.getRequestURI());
            int ci         = getInt(q, "ci", 0);
            int cj         = getInt(q, "cj", 0);
            int detailSize = boundedDetailSize(q);
            int panI       = getInt(q, "pan_i", 0);
            int panJ       = getInt(q, "pan_j", 0);

            int centerI = ci * 256 + panI;
            int centerJ = cj * 256 + panJ;
            int half    = detailSize / 2;
            int H = detailSize, W = detailSize;

            float[][] out = LocalTerrainProvider.getPipelineData(
                    centerI - half, centerJ - half, centerI + half, centerJ + half, true);
            float[] elevFlat = out[0];
            float[] climate  = out[1];

            // Elevation → int16 LE (matching Python: clip(floor(elev), -32768, 32767).astype('<i2'))
            ByteBuffer elevBuf = ByteBuffer.allocate(H * W * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (float e : elevFlat) {
                short s = (short) Math.max(-32768, Math.min(32767, (int) Math.floor(e)));
                elevBuf.putShort(s);
            }

            boolean hasTemp = climate != null;
            byte[] payload;
            if (hasTemp) {
                // Temperature = climate[0..H*W] as float32 LE
                ByteBuffer tempBuf = ByteBuffer.allocate(H * W * 4).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < H * W; i++) tempBuf.putFloat(climate[i]);
                payload = new byte[elevBuf.capacity() + tempBuf.capacity()];
                System.arraycopy(elevBuf.array(), 0, payload, 0, elevBuf.capacity());
                System.arraycopy(tempBuf.array(), 0, payload, elevBuf.capacity(), tempBuf.capacity());
            } else {
                payload = elevBuf.array();
            }

            ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
            ex.getResponseHeaders().set("X-Height", String.valueOf(H));
            ex.getResponseHeaders().set("X-Width", String.valueOf(W));
            ex.getResponseHeaders().set("X-Has-Temp", hasTemp ? "1" : "0");
            ex.getResponseHeaders().set("Access-Control-Expose-Headers", "X-Height, X-Width, X-Has-Temp");
            ex.sendResponseHeaders(200, payload.length);
            ex.getResponseBody().write(payload);
        } catch (Exception e) {
            LOG.error("detail_raw error", e);
            sendError(ex, 400, e.getMessage());
        } finally {
            ex.close();
        }
    }

    // Debug requests run inside the HTTP thread's PreviewSession, including virtual calls
    // through a modded biome source. Never pass that binding to the Minecraft tick thread.
    private boolean debugAvailable(HttpExchange ex, Map<String, String> q) throws IOException {
        if (!ex.getRequestMethod().equalsIgnoreCase("GET")) { send405(ex); return false; }
        long seed = LocalTerrainProvider.getSeed();
        if (biomes == null || seed != biomes.worldSeed() || !Long.toUnsignedString(seed).equals(q.get("_s"))) {
            sendError(ex, 409, "현재 월드의 시드와 지형 설정에서만 바이옴을 확인할 수 있습니다.");
            return false;
        }
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        return true;
    }

    private static int checkedBlock(long block) {
        if (block < -30_000_000 || block >= 30_000_000) throw new IllegalArgumentException("월드 좌표 범위를 벗어났습니다.");
        return (int) block;
    }

    /** A maximum of 32 x 32 surface samples. No world chunk reads on this path. */
    private void handleDetailBiomes(HttpExchange ex) throws IOException {
        var q = parseQuery(ex.getRequestURI());
        if (!debugAvailable(ex, q)) return;
        try {
            int scale = WorldScaleManager.getCurrentScale(), size = boundedDetailSize(q);
            int blocks = size * scale;
            if (blocks > 128 || (blocks & 3) != 0) throw new IllegalArgumentException("지원하지 않는 바이옴 지도 크기입니다.");
            int x0 = checkedBlock((Integer.parseInt(q.get("cj")) * 256L + Integer.parseInt(q.get("pan_j")) - size / 2) * scale);
            int z0 = checkedBlock((Integer.parseInt(q.get("ci")) * 256L + Integer.parseInt(q.get("pan_i")) - size / 2) * scale);
            checkedBlock((long) x0 + blocks - 1); checkedBlock((long) z0 + blocks - 1);
            int width = blocks / 4;
            int[] cells = new int[width * width];
            Map<String, Integer> palette = new LinkedHashMap<>();
            SurfaceReader reader = biomes.openReader();
            for (int r = 0; r < width; r++) for (int c = 0; c < width; c++) {
                String id = reader.at(x0 + c * 4, z0 + r * 4).id();
                cells[r * width + c] = palette.computeIfAbsent(id, ignored -> palette.size());
            }
            sendJson(ex, 200, Map.of("x0", x0, "z0", z0, "width", width, "step", 4,
                    "palette", palette.keySet(), "cells", cells));
        } catch (Exception e) {
            LOG.debug("Explorer biome grid failed", e);
            sendError(ex, 400, e.getMessage());
        }
    }

    /** Hover: one exact block column. Query loaded data on the tick thread; do disk IO off it. */
    private void handleGeneratedBiomes(HttpExchange ex) throws IOException {
        var q = parseQuery(ex.getRequestURI());
        if (!debugAvailable(ex, q)) return;
        try {
            int x = checkedBlock(Integer.parseInt(q.get("x"))), z = checkedBlock(Integer.parseInt(q.get("z")));
            sendJson(ex, 200, biomes.compare(x, z));
        } catch (Exception e) {
            LOG.debug("Explorer biome comparison failed", e);
            sendError(ex, 400, e.getMessage());
        }
    }

    // =========================================================================
    // Coarse channel helper — port of _coarse_channel() in server.py
    // =========================================================================

    /**
     * Return the given channel of the coarse map in real units.
     * Channels 0 and 1: undo signed-sqrt (sign(v) * v^2).
     */
    private static float[] coarseChannel(int ci0, int ci1, int cj0, int cj1, int channel) throws Exception {
        FloatTensor slice = LocalTerrainProvider.getPipelineCoarse(ci0, cj0, ci1, cj1);
        int H = ci1 - ci0, W = cj1 - cj0;
        float[] result = new float[H * W];
        for (int i = 0; i < H * W; i++) {
            float w   = slice.data[6 * H * W + i];
            float raw = (w > 1e-8f) ? slice.data[channel * H * W + i] / w : 0f;
            // Channels 0 (elev) and 1 (p5): signed-sqrt → real units via sign(v)*v^2
            result[i] = (channel <= 1) ? (float) (Math.signum(raw) * raw * raw) : raw;
        }
        return result;
    }

    // =========================================================================
    // PNG rendering
    // =========================================================================

    /** Encode RGBA channels (float[4][H*W]) to a PNG byte array. */
    private static byte[] toPng(float[][] rgba, int H, int W) throws IOException {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        for (int r = 0; r < H; r++) {
            for (int c = 0; c < W; c++) {
                int idx = r * W + c;
                int ri = (int) (clamp01(rgba[0][idx]) * 255f + 0.5f);
                int gi = (int) (clamp01(rgba[1][idx]) * 255f + 0.5f);
                int bi = (int) (clamp01(rgba[2][idx]) * 255f + 0.5f);
                int ai = (int) (clamp01(rgba[3][idx]) * 255f + 0.5f);
                img.setRGB(c, r, (ai << 24) | (ri << 16) | (gi << 8) | bi);
            }
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static float[][] applyColormap1D(float[] data, int H, int W, float vmin, float vmax, String cmap) {
        float[][] rgba = new float[4][H * W];
        for (int i = 0; i < H * W; i++) {
            float t = (data[i] - vmin) / (vmax - vmin);
            float[] rgb;
            switch (cmap) {
                case "terrain": rgb = Colormaps.terrain(clamp01(t)); break;
                case "rdbu_r":  rgb = Colormaps.rdBuR(clamp01(t));   break;
                default:        rgb = Colormaps.viridis(clamp01(t)); break;
            }
            rgba[0][i] = rgb[0]; rgba[1][i] = rgb[1]; rgba[2][i] = rgb[2]; rgba[3][i] = 1f;
        }
        return rgba;
    }

    // =========================================================================
    // HTTP utilities
    // =========================================================================

    private static void sendJson(HttpExchange ex, int status, Object obj) throws IOException {
        byte[] body = GSON.toJson(obj).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(body); }
        ex.close();
    }

    private static void sendError(HttpExchange ex, int status, String msg) throws IOException {
        Map<String, String> err = new HashMap<>();
        err.put("error", msg != null ? msg : "unknown error");
        sendJson(ex, status, err);
    }

    private static void send405(HttpExchange ex) throws IOException {
        sendError(ex, 405, "Method Not Allowed");
    }

    private static String readBody(HttpExchange ex, int maxBytes) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] buf = in.readNBytes(maxBytes + 1);
            if (buf.length > maxBytes) throw new IOException("Request body too large");
            return new String(buf, StandardCharsets.UTF_8);
        }
    }

    private static Map<String, String> parseQuery(URI uri) {
        Map<String, String> map = new HashMap<>();
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) return map;
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                map.put(pair.substring(0, eq), pair.substring(eq + 1));
            } else {
                map.put(pair, "");
            }
        }
        return map;
    }

    // =========================================================================
    // Math utilities
    // =========================================================================

    private static float nanMin(float[] arr) {
        float min = Float.MAX_VALUE;
        for (float v : arr) if (!Float.isNaN(v) && v < min) min = v;
        return min == Float.MAX_VALUE ? 0f : min;
    }

    private static float nanMax(float[] arr) {
        float max = -Float.MAX_VALUE;
        for (float v : arr) if (!Float.isNaN(v) && v > max) max = v;
        return max == -Float.MAX_VALUE ? 0f : max;
    }

    private static float clamp01(float v) {
        return Math.min(1f, Math.max(0f, v));
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    /** Rounded 2-D list for coarse_data JSON (np.round equivalent). */
    private static List<List<Double>> roundedGrid(float[] flat, int H, int W, int decimals) {
        double factor = Math.pow(10, decimals);
        List<List<Double>> grid = new ArrayList<>(H);
        for (int r = 0; r < H; r++) {
            List<Double> row = new ArrayList<>(W);
            for (int c = 0; c < W; c++) {
                row.add(Math.round(flat[r * W + c] * factor) / factor);
            }
            grid.add(row);
        }
        return grid;
    }

    private static int getInt(Map<String, String> q, String key, int def) {
        String v = q.get(key);
        if (v == null) return def;
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return def; }
    }

    /** Matches the fixed 1024px detail plane served by the bundled explorer UI. */
    private static int boundedDetailSize(Map<String, String> q) {
        int size = getInt(q, "detail_size", 1024);
        if (size < 1 || size > 1024) throw new IllegalArgumentException("detail_size must be 1..1024");
        return size;
    }

    private static Float getFloat(Map<String, String> q, String key) {
        String v = q.get(key);
        if (v == null) return null;
        try { return Float.parseFloat(v); } catch (NumberFormatException e) { return null; }
    }
}
