package dev.juyoung.bettercubiclod;

import com.mojang.logging.LogUtils;
import dev.fallingcloud.bettercubicchunks.chunk.EmptyCubeSection;
import dev.fallingcloud.bettercubicchunks.chunk.ICubicColumn;
import dev.fallingcloud.bettercubicchunks.client.ClientCubeHandler;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.net.CubeDataPayload;
import me.cortex.voxy.client.config.VoxyConfig;
import me.cortex.voxy.common.world.service.VoxelIngestService;
import me.cortex.voxy.commonImpl.WorldIdentifier;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

/** Loaded only on clients with Voxy. Both callbacks run on the client thread. */
public final class VoxyBridge {
    private static boolean reported;
    // The client may receive a newer packet or an unload while the light
    // callback for this key is still queued. The token is per level and cube.
    private static final Map<ClientLevel, Map<Long, CubeDataPayload>> pending = new WeakHashMap<>();

    private VoxyBridge() {}

    public static Runnable afterLighting(ClientLevel level, LevelChunkSection section,
                                         CubeDataPayload packet, Runnable applyLight) {
        long key = packet.cubeKey();
        int x = CubePos.x(key), y = CubePos.y(key), z = CubePos.z(key);
        if (!enabled(section, y)) return applyLight;
        var requests = pending.computeIfAbsent(level, ignored -> new HashMap<>());
        requests.put(key, packet);
        return () -> {
            try {
                applyLight.run();
                if (requests.get(key) != packet || !enabled(section, y) || !CubicConfig.voxyBridgeEnabled()
                        || ClientCubeHandler.isLightPending(level, x, y, z)) return;
                // Never generate a missing chunk. Replaced or released columns
                // can leave callbacks referring to sections no longer visible.
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null || !received(chunk, section, y)) return;
                // BCC has queued both layers, but the light engine may still be
                // draining. Use the exact arrays supplied by this accepted packet.
                var pos = SectionPos.of(x, y, z);
                send(level, section, key, packetLight(level, pos, LightLayer.BLOCK, packet.blockLight()),
                        packetLight(level, pos, LightLayer.SKY, packet.skyLight()));
            } finally {
                if (requests.get(key) == packet) requests.remove(key);
            }
        };
    }

    // BCC first installs a column shell. A materialized section in that shell
    // can still be waiting for its first packet. A received empty section, on
    // the other hand, must erase a previously stored block. Never infer either
    // from the surface height: exposed cliffs and late cave cubes are independent.
    public static boolean received(LevelChunk chunk, LevelChunkSection section, int y) {
        int index = chunk.getSectionIndexFromSectionY(y);
        var sections = chunk.getSections();
        if (index < 0 || index >= sections.length || sections[index] != section) return false;
        var column = (ICubicColumn) chunk;
        if (!column.bcc$isCubic()) return true;
        var state = column.bcc$state();
        return state != null && state.isValidIndex(index) && state.status(index) == CubeStatus.FULL
                && state.wasGenerated(index) && !column.bcc$isSentinel(index);
    }

    public static void leaving(ClientLevel level, LevelChunk chunk, long key) {
        var requests = pending.get(level);
        if (requests != null) requests.remove(key);
        int y = CubePos.y(key);
        var section = chunk.getSections()[chunk.getSectionIndexFromSectionY(y)];
        if (!enabled(section, y) || !received(chunk, section, y)
                || ClientCubeHandler.isLightPending(level, CubePos.x(key), y, CubePos.z(key))) {
            return;
        }
        var pos = SectionPos.of(CubePos.x(key), y, CubePos.z(key));
        var light = level.getLightEngine();
        var block = light.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos);
        var sky = light.getLayerListener(LightLayer.SKY).getDataLayerData(pos);
        send(level, section, key, block == null ? null : block.copy(), sky == null ? null : sky.copy());
    }

    private static boolean enabled(LevelChunkSection section, int y) {
        return VoxyConfig.CONFIG.enabled && VoxyConfig.CONFIG.ingestEnabled
                && VoxyHeight.canIngest(y, EmptyCubeSection.isSentinel(section));
    }

    private static DataLayer packetLight(ClientLevel level, SectionPos pos, LightLayer layer, Optional<byte[]> payload) {
        var data = payload.orElse(null);
        if (data == null) {
            // An omitted layer leaves the client's current layer intact. A
            // zero-length payload instead explicitly clears it.
            var current = level.getLightEngine().getLayerListener(layer).getDataLayerData(pos);
            return current == null ? null : current.copy();
        }
        return data.length == 0 ? new DataLayer() : new DataLayer(data.clone());
    }

    private static void send(ClientLevel level, LevelChunkSection section, long key, DataLayer block, DataLayer sky) {
        var id = WorldIdentifier.of(level);
        if (id == null) return;
        // Voxy consumes this asynchronously. Client block updates mutate states, but 1.21.1
        // replaces the read-only biome container on new packets.
        var snapshot = new LevelChunkSection(section.getStates().copy(), section.getBiomes());
        int x = CubePos.x(key), y = CubePos.y(key), z = CubePos.z(key);
        if (VoxelIngestService.rawIngest(id, snapshot, x, y, z, block, sky)
                && !reported && !snapshot.hasOnlyAir()) {
            reported = true;
            LogUtils.getLogger().info("BCC -> Voxy accepted {} cube ({}, {}, {})", level.dimension().location(), x, y, z);
        }
    }
}
