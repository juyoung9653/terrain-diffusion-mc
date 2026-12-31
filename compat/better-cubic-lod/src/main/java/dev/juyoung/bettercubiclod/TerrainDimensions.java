package dev.juyoung.bettercubiclod;

import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import java.util.LinkedHashMap;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.WorldDimensions;

public final class TerrainDimensions {
    private static final String TD = "terrain-diffusion-mc";
    private static final String CUBIC = "bettercubiclod";

    private TerrainDimensions() {}

    public static boolean isCubicTerrain(Level level) {
        if (level instanceof net.minecraft.server.level.ServerLevel server
                && dev.fallingcloud.bettercubicchunks.core.CubicDimensions.isCubic(level)
                && com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState.enabled(server)) return true;
        return level.dimensionTypeRegistration().unwrapKey()
                .map(key -> CUBIC.equals(key.location().getNamespace())).orElse(false);
    }

    // Never tag TD's original holders. Existing saves must keep their own storage format.
    public static WorldDimensions forNewWorld(WorldDimensions selected, RegistryAccess registries) {
        var stem = selected.get(LevelStem.OVERWORLD).orElse(null);
        if (stem == null || !(stem.generator() instanceof NoiseBasedChunkGenerator generator)
                || !generator.generatorSettings().unwrapKey()
                        .map(key -> TD.equals(key.location().getNamespace())).orElse(false)) {
            return selected;
        }
        var original = stem.type().unwrapKey().orElse(null);
        if (original == null || !TD.equals(original.location().getNamespace())) return selected;
        var id = ResourceLocation.fromNamespaceAndPath(CUBIC, original.location().getPath());
        var alias = registries.registryOrThrow(Registries.DIMENSION_TYPE).getHolder(id).orElse(null);
        // Compare the full 1.21.1 dimension codec, including light and spawn settings.
        // An updated TD build or datapack may redefine a scale without changing its name.
        if (alias == null || !DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, stem.type().value())
                .getOrThrow().equals(DimensionType.DIRECT_CODEC.encodeStart(JsonOps.INSTANCE, alias.value()).getOrThrow())) {
            LogUtils.getLogger().warn("No matching cubic dimension for {}. Keeping the selected terrain.", original.location());
            return selected;
        }
        var dimensions = new LinkedHashMap<>(selected.dimensions());
        dimensions.put(LevelStem.OVERWORLD, new LevelStem(alias, generator));
        LogUtils.getLogger().info("Using cubic storage {} with the original Terrain Diffusion generator {}", id,
                generator.generatorSettings().unwrapKey().orElseThrow().location());
        return new WorldDimensions(dimensions);
    }
}
