package com.github.xandergos.terraindiffusionmc;

import com.github.xandergos.terraindiffusionmc.client.AtmosphereMath;
import com.github.xandergos.terraindiffusionmc.client.LocalAtmosphere;
import com.github.xandergos.terraindiffusionmc.pipeline.EcologyClassifier;
import com.github.xandergos.terraindiffusionmc.pipeline.WeatherColumns;
import com.github.xandergos.terraindiffusionmc.world.TerrainDiffusionBiomeSources;
import com.github.xandergos.terraindiffusionmc.world.WorldScaleManager;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Same bounded player snapshot in singleplayer and multiplayer. Never transmit the world seed. */
public record AtmosphereSync(int x, int z, int scale, AtmosphereMath.Air air, long[] phase)
        implements CustomPacketPayload {
    private static final Type<AtmosphereSync> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(TerrainDiffusionMc.FML_MOD_ID, "local_weather"));
    private static boolean traceFirst = Boolean.getBoolean("td.weather.trace");
    private static final StreamCodec<FriendlyByteBuf, AtmosphereSync> CODEC = StreamCodec.of((b, message) -> {
        var a = message.air;
        b.writeInt(message.x).writeInt(message.z).writeByte(message.scale);
        b.writeFloat(a.humidity()).writeFloat(a.frost()).writeFloat(a.canopy()).writeFloat(a.pooling())
                .writeFloat(a.windX()).writeFloat(a.windZ()).writeFloat(a.baseY()).writeFloat(a.groundY())
                .writeFloat(a.rainFactor());
        b.writeLongArray(message.phase);
    }, b -> new AtmosphereSync(b.readInt(), b.readInt(), b.readUnsignedByte(),
            new AtmosphereMath.Air(b.readFloat(), b.readFloat(), b.readFloat(), b.readFloat(), b.readFloat(),
                    b.readFloat(), b.readFloat(), b.readFloat(), b.readFloat()), b.readLongArray(null, 32)));

    @Override public Type<AtmosphereSync> type() { return TYPE; }

    static void register(IEventBus modBus) {
        modBus.addListener(RegisterPayloadHandlersEvent.class, event -> event.registrar("1").optional()
                .playToClient(TYPE, CODEC, (message, context) -> LocalAtmosphere.receive(context.listener(), message)));
        NeoForge.EVENT_BUS.addListener(PlayerTickEvent.Post.class, AtmosphereSync::update);
    }

    private static int height(ServerLevel level, int x, int z, int fallback) {
        var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) return fallback;
        int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x & 15, z & 15);
        return y < level.getMinBuildHeight() ? fallback : y;
    }

    private static void update(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.tickCount % 10 != 0) return;
        ServerLevel level = player.serverLevel();
        var connection = (ICommonPacketListener) player.connection;
        if (level.dimension() != Level.OVERWORLD || !connection.hasChannel(TYPE)) return;
        var source = TerrainDiffusionBiomeSources.find(level.getChunkSource().getGenerator().getBiomeSource());
        if (source == null || source.naturalTerrainProfile() != 3 || !source.ecologyShowcase().isEmpty()) return;
        int x = player.getBlockX(), z = player.getBlockZ(), scale = WorldScaleManager.getCurrentScale();
        int y = height(level, x, z, Integer.MIN_VALUE);
        if (y == Integer.MIN_VALUE) return;
        var weather = WeatherColumns.read(x, z);
        var sample = weather.sample();
        if (traceFirst) {
            traceFirst = false;
            com.mojang.logging.LogUtils.getLogger().info("TD weather sending profile=3 cached={} regionalBiomes={}",
                    sample != null, source.regionalBiomeIds());
        }
        if (sample == null) {
            // A revisited saved chunk need not have a model tile in RAM. Read its saved biome directly.
            var chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) return;
            var holder = chunk.getNoiseBiome(x >> 2, y >> 2, z >> 2);
            Biome biome = holder.value();
            var phase = biome.getPrecipitationAt(player.blockPosition().atY(y));
            boolean forest = holder.is(BiomeTags.IS_FOREST) || holder.is(BiomeTags.IS_TAIGA)
                    || holder.is(BiomeTags.IS_JUNGLE);
            boolean marine = holder.is(BiomeTags.IS_OCEAN);
            boolean wet = marine || holder.is(BiomeTags.IS_RIVER)
                    || !chunk.getFluidState(player.blockPosition().atY(y)).isEmpty();
            float moisture = phase == Biome.Precipitation.NONE ? .1f : wet ? 1.65f : forest ? 1.2f : .78f;
            float degrees = phase == Biome.Precipitation.SNOW ? -6 : 20 * biome.getBaseTemperature();
            sample = new EcologyClassifier.Sample(0, forest ? .8f : .2f, degrees, moisture, 0,
                    wet ? .85f : 0, marine ? 1 : 0);
        }
        int r = 16 * scale;
        var air = AtmosphereMath.air(level.getSeed(), level.getGameTime(), x, z, scale, y,
                height(level, x-r, z, y), height(level, x+r, z, y),
                height(level, x, z-r, y), height(level, x, z+r, y), sample);
        connection.send(new AtmosphereSync(x, z, scale, air, weather.phase()));
    }
}
