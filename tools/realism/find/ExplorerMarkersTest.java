package com.github.xandergos.terraindiffusionmc.pipeline;

import com.github.xandergos.terraindiffusionmc.explorer.ExplorerServer;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;

/** Exercises the actual loopback route. A terrain lookup would fail this fixture. */
public final class ExplorerMarkersTest {
    private static final String QUERY = "world_markers?_s=17&scale=2";

    public static void main(String[] args) throws Exception {
        int[] reads = {0};
        var adapter = new ExplorerServer.WorldBiomes() {
            public long worldSeed() { return 17; }
            public int markerScale() { return 2; }
            public ExplorerServer.SurfaceReader openReader() { throw new AssertionError("sampled terrain"); }
            public ExplorerServer.Comparison compare(int x, int z) { throw new AssertionError("read chunk"); }
            public List<ExplorerServer.Marker> markers() {
                reads[0]++;
                return List.of(new ExplorerServer.Marker("salt_cave", -24, 41, 900, "blocks", 413),
                        new ExplorerServer.Marker("lake", 32, 65, -861, "model", null));
            }
        };
        try (var client = HttpClient.newHttpClient()) {
            LocalTerrainProvider.beginGameplay();
            LocalTerrainProvider.init(17);
            WorldScaleManager.scale = 2;
            WorldScaleManager.profile = 3;
            URI api = open(adapter);
            String session = session(client, api);
            var otherPage = HttpRequest.newBuilder(api.resolve("new_seed")).header("Origin", "https://example.invalid")
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assert client.send(otherPage, HttpResponse.BodyHandlers.discarding()).statusCode() == 403;
            var foreignImage = HttpRequest.newBuilder(api.resolve("coarse.png"))
                    .header("Sec-Fetch-Site", "cross-site").build();
            assert client.send(foreignImage, HttpResponse.BodyHandlers.discarding()).statusCode() == 403;
            query(client, api, "world_markers/extra", session, 404);
            query(client, api, QUERY, "old", 403);
            query(client, api, QUERY.replace("scale=2", "scale=3"), session, 409);
            query(client, api, QUERY.replace("_s=17", "_s=18"), session, 409);
            var valid = query(client, api, QUERY, session, 200);
            var hits = JsonParser.parseString(valid).getAsJsonObject().getAsJsonArray("markers");
            assert hits.size() == 2 && hits.get(0).getAsJsonObject().get("x").getAsInt() == -24;
            assert hits.get(0).getAsJsonObject().get("evidence").getAsString().equals("blocks");
            var seedChange = HttpRequest.newBuilder(api.resolve("seed")).POST(
                    HttpRequest.BodyPublishers.ofString("{\"seed\":\"18\"}")).build();
            assert client.send(seedChange, HttpResponse.BodyHandlers.ofString()).statusCode() == 200;
            query(client, api, QUERY, session, 409);
            ExplorerServer.stop();
            api = open(adapter);
            query(client, api, QUERY, session, 403);
            query(client, api, QUERY, session(client, api), 200);
            assert reads[0] == 2;
            System.out.println("PASS marker route, stale sessions, seed and scale changes");
        } finally {
            ExplorerServer.stop();
            LocalTerrainProvider.shutdownAll();
        }
    }

    private static URI open(ExplorerServer.WorldBiomes adapter) throws Exception {
        return URI.create("http://127.0.0.1:" + ExplorerServer.startIfNotRunning(adapter) + "/api/");
    }

    private static String session(HttpClient client, URI api) throws Exception {
        return JsonParser.parseString(query(client, api, "status", "", 200))
                .getAsJsonObject().get("marker_session").getAsString();
    }

    private static String query(HttpClient client, URI api, String path, String session, int expected) throws Exception {
        var request = HttpRequest.newBuilder(api.resolve(path)).timeout(Duration.ofSeconds(5));
        if (!session.isEmpty()) request.header("X-TD-World", session);
        var result = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assert result.statusCode() == expected : path + " returned " + result.statusCode();
        return result.body();
    }
}
