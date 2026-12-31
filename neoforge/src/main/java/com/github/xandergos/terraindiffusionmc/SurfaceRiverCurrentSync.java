package com.github.xandergos.terraindiffusionmc;

import com.github.xandergos.terraindiffusionmc.client.ClientRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Optional, ordered immediately after the normal Overworld chunk. No vanilla packet changes. */
public record SurfaceRiverCurrentSync(ChunkPos pos, long[] entries) implements CustomPacketPayload {
    private static final Type<SurfaceRiverCurrentSync> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(TerrainDiffusionMc.FML_MOD_ID, "surface_currents"));
    static final StreamCodec<FriendlyByteBuf, SurfaceRiverCurrentSync> CODEC = StreamCodec.of(
            (buffer, message) -> buffer.writeChunkPos(message.pos).writeLongArray(message.entries),
            buffer -> new SurfaceRiverCurrentSync(buffer.readChunkPos(), buffer.readLongArray(null, 16 * 16)));

    @Override public Type<SurfaceRiverCurrentSync> type() { return TYPE; }

    static void register(IEventBus modBus) {
        modBus.addListener(RegisterPayloadHandlersEvent.class, event -> event.registrar("1").optional()
                .playToClient(TYPE, CODEC, (message, context) ->
                        ClientRiverCurrents.receive(context.listener(), message.pos, message.entries)));
        NeoForge.EVENT_BUS.addListener(ChunkWatchEvent.Sent.class, SurfaceRiverCurrentSync::send);
        NeoForge.EVENT_BUS.addListener(ChunkEvent.Load.class, event -> {
            // A full chunk resend can reuse a client LevelChunk, even when no new markers follow.
            if (event.getLevel() != null && event.getLevel().isClientSide()
                    && event.getChunk() instanceof SurfaceRiverCurrents.Holder holder)
                holder.terrainDiffusion$setSurfaceCurrents(null);
        });
    }

    private static void send(ChunkWatchEvent.Sent event) {
        send(event.getPlayer(), event.getLevel(), event.getChunk());
    }

    /** BCC cancels vanilla sendChunk before NeoForge would fire ChunkWatchEvent.Sent. */
    public static void sendCubic(ServerPlayer player, ServerLevel level, ChunkPos pos) {
        if (player.serverLevel() != level) return;
        var chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
        if (chunk != null) send(player, level, chunk);
    }

    private static void send(ServerPlayer player, ServerLevel level, LevelChunk chunk) {
        if (player.serverLevel() != level || !WorldOrogenyRiverState.enabled(level)
                || !player.connection.hasChannel(TYPE)) return;
        long[] entries = SurfaceRiverCurrents.snapshot(chunk);
        if (entries != null && entries.length != 0)
            player.connection.send(new SurfaceRiverCurrentSync(chunk.getPos(), entries));
    }

    /** Only viewers already sent this column need updates. Pending viewers receive the full snapshot later. */
    public static void cubicSectionReady(ServerLevel level, LevelChunk chunk) {
        var storage = ((SurfaceRiverCurrents.Holder) chunk).terrainDiffusion$surfaceCurrents();
        if (storage == null || !storage.takeChanges() || !WorldOrogenyRiverState.enabled(level)) return;
        SurfaceRiverCurrentSync update = null;
        for (var player : level.getChunkSource().chunkMap.getPlayers(chunk.getPos(), false)) {
            if (player.serverLevel() != level || !player.connection.hasChannel(TYPE)) continue;
            if (update == null) update = new SurfaceRiverCurrentSync(chunk.getPos(), SurfaceRiverCurrents.snapshot(chunk));
            player.connection.send(update);
        }
    }
}
