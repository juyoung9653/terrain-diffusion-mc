package dev.juyoung.bettercubiclod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.storage.CubeStorage;
import dev.fallingcloud.bettercubicchunks.storage.CubeRegionFile;
import dev.juyoung.bettercubiclod.PackedColumnStore;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Mixin(value=CubicServerLevel.class, remap=false)
abstract class ColumnWorldMixin {
    // Compare the directory BEFORE CubeStorage creates its marker. An old
    // cube-only world with an empty region directory must retain vanilla MCA.
    @WrapOperation(method="<init>", at=@At(value="NEW",
            target="dev/fallingcloud/bettercubicchunks/server/storage/CubeStorage"))
    private CubeStorage bettercubiclod$newColumns(Path cubes, CubeRegionFile.Compressor compressor,
            String dimension, Operation<CubeStorage> original, @Local(argsOnly=true) ServerLevel level)
            throws IOException {
        boolean fresh = level.dimension() == Level.OVERWORLD && cubes.endsWith("cubes")
                && Boolean.parseBoolean(System.getProperty("bettercubiclod.packColumns", "true"))
                && level.dimensionTypeRegistration().unwrapKey().map(key -> switch (key.location().getNamespace()) {
                    case "bettercubiclod", "terrain-diffusion-mc" -> true;
                    default -> false;
                }).orElse(false);
        if (fresh && !Files.notExists(cubes)) {
            try (var entries = Files.newDirectoryStream(cubes)) {
                fresh = !entries.iterator().hasNext();
            }
        }
        CubeStorage storage = original.call(cubes, compressor, dimension);
        if (fresh && PackedColumnStore.enableNewWorld(cubes.resolveSibling("region"))) {
            System.out.println("[BetterCubicLOD] Enabled 4x4 column groups for new cubic overworld");
        }
        return storage;
    }
}
