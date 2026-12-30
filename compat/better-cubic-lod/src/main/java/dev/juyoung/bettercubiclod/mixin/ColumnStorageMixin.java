package dev.juyoung.bettercubiclod.mixin;

import dev.juyoung.bettercubiclod.PackedRegionFile;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.IOException;
import java.nio.file.Path;

@Mixin(RegionFileStorage.class)
abstract class ColumnStorageMixin {
    @Shadow @Final private RegionStorageInfo info;
    @Shadow @Final private Path folder;
    @Shadow @Final private boolean sync;
    @Shadow @Final private Long2ObjectLinkedOpenHashMap<RegionFile> regionCache;
    @Unique private boolean bettercubiclod$selected;
    @Unique private PackedRegionFile bettercubiclod$columns;

    // ChunkMap constructs its storage before BCC sets up the world. Wait for
    // the first actual IO request and never turn a failed open into an MCA save.
    @Inject(method="getRegionFile", at=@At("HEAD"), cancellable=true)
    private void bettercubiclod$region(ChunkPos pos, CallbackInfoReturnable<RegionFile> result) throws IOException {
        if (!bettercubiclod$selected) {
            if (info.dimension() == Level.OVERWORLD && "chunk".equals(info.type())
                    && folder.endsWith("region")) {
                bettercubiclod$columns = PackedRegionFile.open(info, folder, sync);
                if (bettercubiclod$columns != null) {
                    // Vanilla's flush and close iterate these handles. One entry
                    // owns all packed files, so each is flushed and closed once.
                    regionCache.put(0L, bettercubiclod$columns);
                    System.out.println("[BetterCubicLOD] Reading and writing packed columns at " + folder);
                }
            }
            bettercubiclod$selected = true;
        }
        if (bettercubiclod$columns != null) result.setReturnValue(bettercubiclod$columns);
    }
}
