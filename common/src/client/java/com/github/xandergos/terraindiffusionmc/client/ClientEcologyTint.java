package com.github.xandergos.terraindiffusionmc.client;

import com.github.xandergos.terraindiffusionmc.world.ecology.EcologyTint;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

/** One immutable surface sample, owned by the received client chunk for its lifetime. */
public interface ClientEcologyTint {
    EcologyTint terrainDiffusion$surfaceTint();

    static EcologyTint capture(LevelChunk chunk) {
        EcologyTint.Builder colors = new EcologyTint.Builder();
        for (int z = 2; z < 16; z += 4) for (int x = 2; x < 16; x += 4) {
            int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            var holder = chunk.getNoiseBiome(x >> 2, y >> 2, z >> 2);
            var key = holder.unwrapKey().orElse(null);
            if (key == null || !ecological(key.location())) continue;
            var biome = holder.value();
            colors.add(biome.getGrassColor(chunk.getPos().getBlockX(x), chunk.getPos().getBlockZ(z)),
                    biome.getFoliageColor());
        }
        return colors.finish();
    }

    static ColorResolver wrap(ColorResolver original, boolean leaves) {
        return (biome, x, z) -> {
            int local = original.getColor(biome, x, z);
            // Voxy's model palette asks for every biome at the synthetic point (0,0).
            // Never bake the loaded spawn chunks into its entire distant landscape.
            if (x == 0 && z == 0) return local;
            Minecraft game = Minecraft.getInstance();
            var level = game == null ? null : game.level;
            if (level == null || !ecological(level.registryAccess().registryOrThrow(Registries.BIOME).getKey(biome)))
                return local;
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
            int cx = (bx - 8) >> 4, cz = (bz - 8) >> 4;
            var chunks = level.getChunkSource();
            return EcologyTint.blend(bx, bz, leaves, local,
                    surface(chunks, cx, cz), surface(chunks, cx + 1, cz),
                    surface(chunks, cx, cz + 1), surface(chunks, cx + 1, cz + 1));
        };
    }

    private static boolean ecological(ResourceLocation id) {
        if (id == null || !id.getNamespace().equals("terrain-diffusion-mc")) return false;
        return switch (id.getPath()) {
            case "ecology/reed_marsh", "ecology/freshwater_swamp", "ecology/mangrove_swamp",
                    "ecology/riparian_forest" -> false;
            default -> id.getPath().startsWith("ecology/");
        };
    }

    private static EcologyTint surface(ClientChunkCache chunks, int x, int z) {
        // ClientChunkCache with requireChunk=false only checks its loaded slot.
        LevelChunk chunk = chunks.getChunk(x, z, ChunkStatus.FULL, false);
        return chunk instanceof ClientEcologyTint tint ? tint.terrainDiffusion$surfaceTint() : null;
    }
}
