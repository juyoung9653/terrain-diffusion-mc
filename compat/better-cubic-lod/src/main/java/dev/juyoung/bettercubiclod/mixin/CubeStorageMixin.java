package dev.juyoung.bettercubiclod.mixin;

import dev.fallingcloud.bettercubicchunks.server.storage.CubeStorage;
import dev.fallingcloud.bettercubicchunks.storage.CubeRegionFile;
import dev.juyoung.bettercubiclod.PackedCubeStore;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Map;

/** Keep BCC 0.1.10's queue, read-your-writes checks and single-threaded IO lifecycle. */
@Mixin(value=CubeStorage.class, remap=false)
abstract class CubeStorageMixin {
    @Shadow @Final private Map<Long,byte[]> pendingWrites;
    @Shadow @Final private static byte[] TOMBSTONE;
    @Unique private PackedCubeStore bettercubiclod$packed;

    @Inject(method="<init>", at=@At("RETURN"))
    private void bettercubiclod$select(Path directory, CubeRegionFile.Compressor compressor, String dimension,
                                       CallbackInfo ci) {
        if (!"overworld".equals(dimension)) return;
        try {
            bettercubiclod$packed = PackedCubeStore.open(directory);
            if (bettercubiclod$packed != null) {
                int width = bettercubiclod$packed.width();
                System.out.println("[BetterCubicLOD] Packed storage v" + (width == 1 ? 1 : 2)
                        + ": " + width + "x" + width + "x4 cubes per group");
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot select cubic storage for " + directory, e);
        }
    }

    @Inject(method="lambda$load$1", at=@At(value="INVOKE",
            target="Ldev/fallingcloud/bettercubicchunks/server/storage/CubeStorage;region(III)Ldev/fallingcloud/bettercubicchunks/storage/CubeRegionFile;"),
            cancellable=true)
    private void bettercubiclod$read(long key, int x, int y, int z, CallbackInfoReturnable<byte[]> result) {
        if (bettercubiclod$packed == null) return;
        try {
            result.setReturnValue(bettercubiclod$packed.read(x,y,z));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to load packed cube " + key, e);
        }
    }

    @Inject(method="writePending", at=@At("HEAD"), cancellable=true)
    private void bettercubiclod$store(long key, int x, int y, int z, CallbackInfo ci) {
        if (bettercubiclod$packed == null) return;
        ci.cancel();
        byte[] value = pendingWrites.get(key);
        if (value == null) return;
        try {
            bettercubiclod$packed.write(x,y,z,value == TOMBSTONE ? null : value);
            pendingWrites.remove(key,value);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to store packed cube " + key, e);
        }
    }

    @Inject(method="lambda$synchronize$4", at=@At("HEAD"))
    private void bettercubiclod$sync(boolean flush, CallbackInfo ci) {
        if (bettercubiclod$packed == null || !flush) return;
        try {
            bettercubiclod$packed.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to sync packed cubes",e);
        }
    }

    @Inject(method="lambda$close$5", at=@At("HEAD"))
    private void bettercubiclod$close(CallbackInfo ci) {
        if (bettercubiclod$packed == null) return;
        try {
            bettercubiclod$packed.close();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to close packed cubes",e);
        }
    }
}
