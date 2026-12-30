package com.github.xandergos.terraindiffusionmc;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.ChunkPos;

import java.util.Arrays;

/** Check actual NeoForge wire bounds and consumption without launching a game. */
public final class SurfaceRiverCurrentPacketTest {
    public static void main(String[] args) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        var pos = new ChunkPos(-12345, 54321);
        try {
            long[] entries = new long[256];
            for (int i = 0; i < entries.length; i++) entries[i] = ((long) i << 48) | 0x004010000040003CL;
            SurfaceRiverCurrentSync.CODEC.encode(buffer, new SurfaceRiverCurrentSync(pos, entries));
            var copy = SurfaceRiverCurrentSync.CODEC.decode(buffer);
            if (buffer.isReadable() || !pos.equals(copy.pos()) || !Arrays.equals(entries, copy.entries()))
                throw new AssertionError("chunk coordinates or currents changed");
            buffer.clear();
            buffer.writeChunkPos(pos).writeVarInt(257);
            try {
                SurfaceRiverCurrentSync.CODEC.decode(buffer);
                throw new AssertionError("oversized packet accepted");
            } catch (DecoderException expected) {
                System.out.println("Surface river current packet passed");
            }
        } finally {
            buffer.release();
        }
    }
}
