package dev.juyoung.tradetest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.fallingcloud.bettercubicchunks.chunk.EmptyCubeSection;
import dev.fallingcloud.bettercubicchunks.client.ClientCubeHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import java.nio.file.Files;

/** Runs only inside the disposable copy of the reported world. No chunk requests from the probe. */
final class LightProbe {
    private record Site(String name, double x, double y, double z, float yaw, float pitch,
                        int minY, int maxY, int[][] chunks) {}
    private static final Site[] SITES = {
        new Site("grass", 5913.805, 210.95353, -2115.545, 168.9f, 27.3f, 128, 175,
                new int[][]{{368,-138}, {367,-144}, {367,-138}, {369,-138}}),
        new Site("snow", 6701.169, 242.46477, -2241.505, 12.9f, 49.2f, 176, 239,
                new int[][]{{417,-139}, {416,-139}, {418,-139}, {417,-138}})
    };
    private static final JsonObject result = new JsonObject();
    private static int index;
    private static long started;
    private static volatile Site requested;
    private static volatile JsonObject completed;
    private static Site current;
    private static int age, stable;
    private static boolean capturing;
    private static JsonArray samples;
    private static int firstStable;
    private static JsonObject lod;

    static JsonObject tick(MinecraftServer server) throws Exception {
        if (server.overworld().getSeed() != -4529313609545131511L)
            throw new IllegalStateException("Unexpected test seed");
        if (completed != null) {
            result.add(SITES[index].name, completed);
            completed = null;
            if (++index == SITES.length) {
                result.addProperty("status", "passed");
                return result;
            }
            started = 0;
        }
        if (started == 0) {
            var p = server.getPlayerList().getPlayers().getFirst();
            Site s = SITES[index];
            p.setGameMode(GameType.SPECTATOR);
            p.connection.teleport(s.x, s.y, s.z, s.yaw, s.pitch);
            started = System.nanoTime();
            requested = s;
        } else if (System.nanoTime() - started > 150_000_000_000L) {
            throw new IllegalStateException("Timed out at " + SITES[index].name + " " + samples);
        }
        return null;
    }

    static void clientTick(Minecraft mc) {
        Site site = requested;
        if (site == null || mc.level == null || mc.player == null || mc.screen != null) return;
        if (current != site) {
            current = site;
            age = stable = 0;
            firstStable = 0;
            capturing = false;
            samples = null;
            lod = null;
        }
        if (mc.player.distanceToSqr(site.x,site.y,site.z) > 0.04) return;
        String filename = "td-check-" + site.name + ".png";
        if (capturing) {
            if (Files.isRegularFile(mc.gameDirectory.toPath().resolve("screenshots").resolve(filename))
                    && saved == site) {
                JsonObject done = new JsonObject();
                done.add("chunks", samples);
                done.addProperty("filename", filename);
                done.addProperty("clientTicks", age);
                done.addProperty("firstStableTick", firstStable);
                done.add("voxySlabs", lod);
                requested = null;
                completed = done;
            }
            return;
        }
        if (++age < 60 || age % 10 != 0) return;
        samples = new JsonArray();
        boolean ok = true;
        for (int[] pair : site.chunks) {
            JsonObject row = measure(mc, site, pair[0], pair[1]);
            if (row == null) { stable = 0; return; }
            samples.add(row);
            ok &= row.get("openSky").getAsInt() == 256 && row.get("shaded").getAsInt() > 0;
            if (site.name.equals("snow")) ok &= row.get("snow").getAsInt() == 256;
            else ok &= row.get("snow").getAsInt() == 0 && row.get("plants").getAsInt() > 0;
        }
        if (age % 100 == 0) System.out.println("Surface check " + site.name + " " + samples);
        if (!ok) { stable = 0; return; }
        if (++stable < 4) return;
        // Keep the original measurements, then let distant meshes settle before the LOD observation.
        if (firstStable == 0) {
            firstStable = age;
            System.out.println("Surface first stable " + site.name + " " + samples);
        }
        if (age - firstStable < 400) return;
        lod = VoxySlabProbe.sample(mc);
        capturing = true;
        Screenshot.grab(mc.gameDirectory, filename, mc.getMainRenderTarget(), m -> saved = site);
    }

    private static volatile Site saved;

    private static JsonObject measure(Minecraft mc, Site site, int cx, int cz) {
        var level = mc.level;
        var chunk = level.getChunkSource().getChunkNow(cx, cz);
        if (chunk == null) return null;
        for (int cy = site.minY >> 4; cy <= site.maxY >> 4; cy++) {
            var section = chunk.getSection(chunk.getSectionIndex(cy << 4));
            if (EmptyCubeSection.isSentinel(section) || ClientCubeHandler.isLightPending(level,cx,cy,cz)) return null;
        }
        int snow = 0, open = 0, shaded = 0, plants = 0;
        var pos = new BlockPos.MutableBlockPos();
        for (int z = cz*16; z < cz*16+16; z++) for (int x = cx*16; x < cx*16+16; x++) {
            int y = site.maxY;
            while (y > site.minY && chunk.getBlockState(pos.set(x,y,z)).isAir()) y--;
            if (y <= site.minY + 5 || y == site.maxY) return null;
            var state = chunk.getBlockState(pos);
            boolean plant = state.is(Blocks.SHORT_GRASS) || state.is(Blocks.FERN) || state.is(Blocks.TALL_GRASS);
            if (plant) plants++;
            if (state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK)
                    || BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("snowrealmagic")) snow++;
            if ((!plant || level.getBrightness(LightLayer.SKY, pos) == 15)
                    && level.getBrightness(LightLayer.SKY, pos.set(x,y+1,z)) == 15) open++;
            if (level.getBrightness(LightLayer.SKY, pos.set(x,y-5,z)) == 0) shaded++;
        }
        JsonObject row = new JsonObject();
        row.addProperty("x",cx); row.addProperty("z",cz);
        row.addProperty("openSky",open); row.addProperty("shaded",shaded);
        row.addProperty("snow",snow); row.addProperty("plants",plants);
        return row;
    }
}
