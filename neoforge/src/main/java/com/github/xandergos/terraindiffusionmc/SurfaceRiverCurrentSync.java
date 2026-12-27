package com.github.xandergos.terraindiffusionmc;

import com.github.xandergos.terraindiffusionmc.client.ClientRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.SurfaceRiverCurrents;
import com.github.xandergos.terraindiffusionmc.world.river.WorldSurfaceRiverState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.ChunkWatchEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Optional, ordered immediately after the normal Overworld chunk. No vanilla packet changes. */
record SurfaceRiverCurrentSync(ChunkPos pos, long[] entries) implements CustomPacketPayload {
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
        var player = event.getPlayer();
        if (player.serverLevel() != event.getLevel() || WorldSurfaceRiverState.version(event.getLevel()) < 9
                || !player.connection.hasChannel(TYPE)) return;
        long[] entries = SurfaceRiverCurrents.snapshot(event.getChunk());
        if (entries != null && entries.length != 0)
            player.connection.send(new SurfaceRiverCurrentSync(event.getPos(), entries));
    }
}
