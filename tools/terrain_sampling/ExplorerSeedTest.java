package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.explorer.ExplorerServer;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/** Exercises the real explorer routes and provider with the deterministic sampling fixture. */
public final class ExplorerSeedTest {
    public static void main(String[] args) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            LocalTerrainProvider.beginGameplay();
            LocalTerrainProvider.init(17);
            WorldScaleManager.scale = 2;
            URI api = start();
            check("17".equals(json(client, api, "status", null, 200).get("seed").getAsString()), "initial seed");
            json(client, api, "generated_biomes?x=0&z=0&_s=17", null, 409); // no live world bound
            short initial = detailHeight(client, api);
            float gameplay = LocalTerrainProvider.getPipelineData(-1, -1, 1, 1, false)[0][0];
            check(initial == Math.floor(gameplay), "initial detail matches gameplay");
            check("103".equals(set(client, api, "\"103\"")), "set decimal string");
            check(detailHeight(client, api) != initial, "new seed changes detail map");
            check(LocalTerrainProvider.getPipelineData(-1, -1, 1, 1, false)[0][0] == gameplay, "gameplay reseeded");
            WorldScaleManager.scale = 3;
            check(json(client, api, "status", null, 200).get("scale").getAsInt() == 2, "lost preview scale");

            for (String decimal : List.of("0", "-1", "9007199254740993", "-9223372036854775808",
                    "9223372036854775807", "18446744073709551615")) {
                String expected = decimal.startsWith("-") ? Long.toUnsignedString(Long.parseLong(decimal)) : decimal;
                check(expected.equals(set(client, api, decimal)), "inexact JSON number " + decimal);
                check(expected.equals(set(client, api, "\"" + decimal + "\"")), "inexact JSON string " + decimal);
            }
            for (String value : List.of("-9223372036854775809", "18446744073709551616", "1.5", "1e2", "null", "true", "[]")) {
                json(client, api, "seed", "{\"seed\":" + value + "}", 400);
            }
            check("18446744073709551615".equals(json(client, api, "status", null, 200).get("seed").getAsString()),
                    "invalid seed changed preview");
            String random = json(client, api, "new_seed", "", 200).get("seed").getAsString();
            check(random.equals(json(client, api, "status", null, 200).get("seed").getAsString()), "random seed not applied");
            check(LocalTerrainProvider.getSeed() == 17, "random changed gameplay seed");
            float[] fresh = LocalTerrainProvider.getPipelineData(-32, 64, -30, 66, false)[0];

            ExplorerServer.stop();
            LocalTerrainProvider.shutdownGameplay();
            LocalTerrainProvider.beginGameplay();
            LocalTerrainProvider.init(17);
            api = start();
            check(detailHeight(client, api) == initial, "reopened explorer retained the old preview");
            check(Arrays.equals(fresh, LocalTerrainProvider.getPipelineData(-32, 64, -30, 66, false)[0]),
                    "fresh gameplay sample differs after reopen");
            ExplorerServer.stop();
            debugRoutes(client);
            System.out.println("ExplorerSeedTest: PASS");
        } finally {
            ExplorerServer.stop();
            LocalTerrainProvider.shutdownAll();
        }
    }

    private static URI start() throws Exception {
        return URI.create("http://127.0.0.1:" + ExplorerServer.startIfNotRunning() + "/api/");
    }

    private static void debugRoutes(HttpClient client) throws Exception {
        int[] calls = {0};
        var adapter = new ExplorerServer.WorldBiomes() {
            public long worldSeed() { return 17; }
            public ExplorerServer.SurfaceReader openReader() {
                check(LocalTerrainProvider.previewScale() == 3, "debug sample escaped preview");
                return (x, z) -> {
                    calls[0]++;
                    return new ExplorerServer.Surface(z, x < -768 ? "test:left" : "test:right");
                };
            }
            public ExplorerServer.Comparison compare(int x, int z) {
                return new ExplorerServer.Comparison(openReader().at(x, z), new ExplorerServer.Surface(73, "test:stored"), "saved");
            }
        };
        var api = URI.create("http://127.0.0.1:" + ExplorerServer.startIfNotRunning(adapter) + "/api/");
        String route = "detail_biomes?ci=0&cj=-1&pan_i=4&pan_j=0&detail_size=8&_s=17";
        var grid = json(client, api, route, null, 200);
        check(grid.get("x0").getAsInt() == -780 && grid.get("z0").getAsInt() == 0, "scaled grid axes");
        var cells = grid.getAsJsonArray("cells");
        check(cells.size() == 36 && cells.get(2).getAsInt() == 0 && cells.get(3).getAsInt() == 1
                && grid.getAsJsonArray("palette").size() == 2, "grid dimensions or palette order");
        var point = json(client, api, "generated_biomes?x=-769&z=9&_s=17", null, 200);
        check(point.getAsJsonObject("predicted").get("y").getAsInt() == 9
                && point.getAsJsonObject("actual").get("id").getAsString().equals("test:stored"), "lost mismatch");
        json(client, api, route.replace("size=8", "size=1024"), null, 400);
        json(client, api, route.replace("cj=-1", "cj=2147483647"), null, 400);
        json(client, api, route.replace("_s=17", "_s=123"), null, 409);
        set(client, api, "123");
        json(client, api, route, null, 409);
        json(client, api, "generated_biomes?x=0&z=0&_s=123", null, 409);
        check(calls[0] == 37 && LocalTerrainProvider.getSeed() == 17, "unbounded work or reseeded gameplay");
    }

    private static String set(HttpClient client, URI api, String value) throws Exception {
        return json(client, api, "seed", "{\"seed\":" + value + "}", 200).get("seed").getAsString();
    }

    private static JsonObject json(HttpClient client, URI api, String route, String body, int status) throws Exception {
        var request = HttpRequest.newBuilder(api.resolve(route)).timeout(Duration.ofSeconds(10));
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        check(response.statusCode() == status, route + " returned " + response.statusCode() + " " + response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static short detailHeight(HttpClient client, URI api) throws Exception {
        var request = HttpRequest.newBuilder(api.resolve("detail_raw?detail_size=2")).timeout(Duration.ofSeconds(10)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        check(response.statusCode() == 200 && response.body().length == 24, "invalid 2x2 detail response");
        return ByteBuffer.wrap(response.body()).order(ByteOrder.LITTLE_ENDIAN).getShort();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
