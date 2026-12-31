package dev.juyoung.slabtest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import me.cortex.voxy.client.core.IGetVoxyRenderSystem;
import me.cortex.voxy.client.core.VoxyRenderSystem;
import me.cortex.voxy.client.core.model.ModelBakerySubsystem;
import me.cortex.voxy.client.core.model.ModelFactory;
import me.cortex.voxy.client.core.rendering.building.RenderDataFactory;
import me.cortex.voxy.common.util.MemoryBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.lang.reflect.Method;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.concurrent.TimeUnit;

/** Query live baked models. Only synthetic sections owned by this test are meshed. */
@Mod("td_slab_test")
public final class SlabRuntimeProbe {
    private record Site(String name, double x, double y, double z, float yaw, float pitch) {}
    private static final Site[] SITES = {
            new Site("shore", 5565.26, 90, -1587.05, 43f, 25f),
            new Site("grass", 5913.805, 210.95353, -2115.545, 168.9f, 27.3f),
            new Site("snow", 6701.169, 242.46477, -2241.505, 12.9f, 49.2f)
    };
    private static final String WORLD = "TD-Slab-Test";
    private static final String[] MODELS = {
            "air", "Block{minecraft:grass_block}[snowy=false]",
            "Block{terrain_slabs:grass_slab}[generated=true,snowy=false,type=bottom,waterlogged=false]",
            "Block{terrain_slabs:dirt_slab}[generated=true,type=top,waterlogged=false]"
    };
    private static final int[] STRIDE = {1024, 32, 1};
    private static final int[] NEIGHBOR = {2, 3, 4, 5, 0, 1};
    private final Path run = Path.of("").toAbsolutePath().normalize();
    private final JsonObject out = new JsonObject();
    private final LinkedHashSet<String> shoreBiomes = new LinkedHashSet<>();
    private volatile boolean opening, done;
    private volatile Site requested;
    private volatile JsonObject observed;
    private int index, age;
    private long started;

    public SlabRuntimeProbe() {
        if (!run.toString().equals(System.getProperty("td.slabProbe.dir"))
                || !Files.isRegularFile(run.resolve("slab-test-inputs.json"))) return;
        NeoForge.EVENT_BUS.addListener(this::client);
        NeoForge.EVENT_BUS.addListener(this::server);
    }

    private void client(ClientTickEvent.Post event) {
        if (done) return;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (!opening) {
                if (mc.level != null || !(mc.screen instanceof TitleScreen) || mc.getOverlay() != null) return;
                if (!mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(run)
                        || !mc.getLevelSource().levelExists(WORLD)) return;
                opening = true;
                mc.options.pauseOnLostFocus = false;
                mc.createWorldOpenFlows().openWorld(WORLD, () -> finish(new IllegalStateException("Open failed")));
                return;
            }
            Site s = requested;
            if (s == null || mc.level == null || mc.player == null || mc.screen != null
                    || mc.player.distanceToSqr(s.x, s.y, s.z) > 0.04) return;
            if (++age < 400 || age % 20 != 0) return;
            var renderer = IGetVoxyRenderSystem.getNullable();
            if (renderer == null || !mc.level.hasChunkAt(mc.player.blockPosition())) return;
            var tint = BiomeTintProbe.sample(mc);
            if (s.name.equals("shore") && tint.has("worldSamples")) {
                for (var row : tint.getAsJsonArray("worldSamples"))
                    shoreBiomes.add(row.getAsJsonObject().get("clientBiome").getAsString());
            }
            var result = s.name.equals("shore") ? new JsonObject() : sample(renderer, tint);
            if (result == null) return;
            result.addProperty("renderer", true);
            result.addProperty("clientTicks", age);
            result.addProperty("position", mc.player.blockPosition().toShortString());
            result.add("biomeTint", tint);
            System.out.println("[slab-test] " + s.name + " checked=" + result.get("checked")
                    + " mismatches=" + result.get("mismatches"));
            requested = null;
            observed = result;
        } catch (Throwable t) {
            finish(t);
        }
    }

    private void server(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (done || !opening || !server.isSingleplayer() || server.getPlayerList().getPlayers().isEmpty()) return;
        try {
            if (observed != null) {
                out.add(SITES[index].name, observed);
                observed = null;
                started = 0;
                if (++index == SITES.length) {
                    for (Site s : SITES) {
                        if (s.name.equals("shore")) continue;
                        var result = out.getAsJsonObject(s.name);
                        if (result.get("checked").getAsInt() != 144 || result.get("mismatches").getAsInt() != 0)
                            throw new IllegalStateException("Meshing mismatch at " + s.name);
                    }
                    finish(null);
                    return;
                }
            }
            if (started == 0) {
                if (!server.getWorldPath(LevelResource.ROOT).toRealPath().equals(run.resolve("saves/" + WORLD).toRealPath())
                        || server.overworld().getSeed() != -4529313609545131511L)
                    throw new IllegalStateException("Wrong world");
                var player = server.getPlayerList().getPlayers().getFirst();
                Site s = SITES[index];
                player.setGameMode(GameType.SPECTATOR);
                player.connection.teleport(s.x, s.y, s.z, s.yaw, s.pitch);
                age = 0;
                started = System.nanoTime();
                requested = s;
                System.out.println("[slab-test] awaiting " + s.name);
            } else if (System.nanoTime() - started > TimeUnit.SECONDS.toNanos(180)) {
                throw new IllegalStateException("Voxy model readiness timeout at " + SITES[index].name);
            }
        } catch (Throwable t) {
            finish(t);
        }
    }

    private JsonObject sample(VoxyRenderSystem renderer, JsonObject tint) throws Exception {
        var service = VoxyRenderSystem.class.getDeclaredField("modelService");
        service.setAccessible(true);
        var models = ((ModelBakerySubsystem) service.get(renderer)).factory;
        int[] blocks = new int[4];
        int[] ids = new int[4];
        JsonArray entries = new JsonArray();
        for (var entry : renderer.getEngine().getMapper().getStateEntries()) {
            for (int i = 1; i < MODELS.length; i++) {
                if (!MODELS[i].equals(entry.state.toString()) || !models.hasModelForBlockId(entry.id)) continue;
                blocks[i] = entry.id;
                ids[i] = models.getModelId(entry.id);
                var row = new JsonObject();
                row.addProperty("state", MODELS[i]);
                row.addProperty("blockId", blocks[i]);
                row.addProperty("modelId", ids[i]);
                row.addProperty("hex", Long.toHexString(models.getModelMetadataFromClientId(ids[i])));
                entries.add(row);
            }
        }
        if (blocks[1] == 0 || blocks[2] == 0 || blocks[3] == 0) return null;
        JsonObject result = new JsonObject();
        result.addProperty("geometry", "synthetic sections, live ModelFactory, loaded RenderDataFactory");
        result.add("models", entries);
        StringBuilder emitted = new StringBuilder();
        var errors = new JsonArray();
        // Same case order and geometry as the offline SlabFaces test.
        for (int from = 1; from <= 3; from++) {
            for (int face = 0; face < 6; face++) {
                for (int to = 0; to <= 3; to++) {
                    if (from != 1 && to > 1) continue;
                    boolean visible = to == 0 || (from == 1
                            ? to == 2 && face != 1 || to == 3 && face != 0
                            : from == 2 && face == 1 || from == 3 && face == 0);
                    for (int site = 0; site < 3; site++) {
                        boolean actual = emittedBiome(models, blocks[from], blocks[to], ids[from], face, site, 0) >= 0;
                        if (actual != visible) errors.add(emitted.length());
                        emitted.append(actual ? '1' : '0');
                    }
                }
            }
        }
        result.addProperty("emitted", emitted.toString());
        result.addProperty("checked", emitted.length());
        result.addProperty("mismatches", errors.size());
        result.add("mismatchIndices", errors);
        // Keep the original 144 checks independent of these additional nonzero biome payloads.
        var carried = new JsonArray();
        var registry = renderer.getEngine().getMapper().getBiomeEntries();
        var local = new LinkedHashSet<String>();
        if (tint.has("worldSamples")) for (var row : tint.getAsJsonArray("worldSamples"))
            local.add(row.getAsJsonObject().get("clientBiome").getAsString());
        var choices = new LinkedHashSet<>(local);
        // Cold grassland is ID zero in this save. Use a previously observed shore biome
        // for the extra synthetic cases if no local sample has a nonzero mapper ID.
        choices.addAll(shoreBiomes);
        for (String biome : choices) {
            for (var entry : registry) {
                if (entry == null || entry.id <= 0 || entry.id > 511 || !biome.equals(entry.biome)) continue;
                for (int source : new int[]{1, 2}) {
                    var obs = new JsonObject();
                    obs.addProperty("state", MODELS[source]);
                    obs.addProperty("biome", biome);
                    obs.addProperty("observedAt", local.contains(biome) ? "local" : "shore");
                    obs.addProperty("inputId", entry.id);
                    obs.addProperty("quadId", emittedBiome(models, blocks[source], 0, ids[source], 1, 1, entry.id));
                    carried.add(obs);
                }
                break;
            }
            if (!carried.isEmpty()) break;
        }
        result.add("syntheticBiomeQuads", carried);
        return result;
    }

    private static Method method(String name, Class<?>... types) throws ReflectiveOperationException {
        Method m = RenderDataFactory.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m;
    }

    private static Object read(RenderDataFactory factory, String name) throws ReflectiveOperationException {
        var f = RenderDataFactory.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(factory);
    }

    private static int emittedBiome(ModelFactory models, int from, int to, int expectedModel, int face, int site, int biome)
            throws ReflectiveOperationException {
        var factory = new RenderDataFactory(null, models, false);
        try {
            int direction = (face & 1) == 1 ? 1 : -1;
            int layer = site == 0 ? 16 : ((site == 1) == (direction == 1) ? 31 : 0);
            int index = 16 * (1024 + 32 + 1) + (layer - 16) * STRIDE[face / 2];
            long[] data = new long[32768];
            data[index] = ((long) from << 27) | ((long) biome << 47);
            if (site == 1) {
                ((long[]) read(factory, "neighboringFaces"))[NEIGHBOR[face] * 1024 + 16 * 33] = (long) to << 27;
            } else {
                data[index + direction * STRIDE[face / 2]] = (long) to << 27;
            }
            method("prepareSectionData", long[].class).invoke(factory, (Object) data);
            method("generateYZFaces").invoke(factory);
            method("generateXFaces").invoke(factory);
            int[] counts = (int[]) read(factory, "quadCounters");
            var buffer = ((MemoryBuffer) read(factory, "quadBuffer")).asByteBuffer()
                    .order(ByteOrder.nativeOrder()).asLongBuffer();
            for (int group = 0; group < counts.length; group++) {
                for (int i = 0; i < counts[group]; i++) {
                    long q = buffer.get(group * 65536 + i);
                    int model = (int) (q >>> 26) & 65535;
                    int pos = (int) ((q >>> 21) & 31) + 32 * (int) ((q >>> 11) & 31)
                            + 1024 * (int) ((q >>> 16) & 31);
                    if (pos == index && model == expectedModel && (q & 7) == face) return (int) (q >>> 46) & 511;
                }
            }
            return -1;
        } finally {
            factory.free();
        }
    }

    private synchronized void finish(Throwable failure) {
        if (done) return;
        done = true;
        out.addProperty("status", failure == null ? "passed" : "failed");
        if (failure != null) {
            out.addProperty("failure", failure.toString());
            failure.printStackTrace();
        }
        try {
            Files.writeString(run.resolve("slab-receipt.json"), out.toString(), StandardOpenOption.CREATE_NEW);
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        Minecraft mc = Minecraft.getInstance();
        mc.execute(mc::stop);
    }
}
