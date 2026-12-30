package dev.juyoung.bettercubiclod.mixin;

import com.github.xandergos.terraindiffusionmc.pipeline.LocalTerrainProvider;
import com.github.xandergos.terraindiffusionmc.world.river.WorldOrogenyRiverState;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.fallingcloud.bettercubicchunks.core.CubePos;
import dev.fallingcloud.bettercubicchunks.core.CubeStatus;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.ICubicServerLevel;
import dev.fallingcloud.bettercubicchunks.server.tracking.CubeTrackingView;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;

@Mixin(PlayerList.class)
abstract class InitialSpawnMixin {
    @Unique private final Map<ServerPlayer, BlockPos> bettercubiclod$waiting = new IdentityHashMap<>();

    // The constructor's vanilla spawn search can reach the bottom of a still empty
    // column. Only intervene after loading saved data definitively returned empty.
    @ModifyExpressionValue(method = "placeNewPlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/players/PlayerList;load(Lnet/minecraft/server/level/ServerPlayer;)Ljava/util/Optional;"))
    private Optional<CompoundTag> bettercubiclod$initial(Optional<CompoundTag> data, Connection connection,
                                                        ServerPlayer player, CommonListenerCookie cookie) {
        ServerLevel level = player.serverLevel();
        if (data.isPresent() || level.dimension() != Level.OVERWORLD || !WorldOrogenyRiverState.enabled(level)
                || player.getY() > level.getMinBuildHeight() + 1) return data;
        CubicServerLevel cubes = ((ICubicServerLevel)(Object)level).bcc$cubic();
        if (cubes == null) return data;
        BlockPos spawn = level.getSharedSpawnPos();
        int x = spawn.getX(), z = spawn.getZ();
        int y = LocalTerrainProvider.getOrogenyBaseGroundY(x, z);
        var tile = LocalTerrainProvider.getOrogenyWaterTile(x, z);
        if (tile != null && tile.contains(x, z)) {
            int bed = tile.surfaceY[z - tile.minZ][x - tile.minX];
            if (bed != Short.MIN_VALUE) y = bed;
            y = Math.max(y, tile.waterY[z - tile.minZ][x - tile.minX]);
        }
        y = Math.clamp(y, level.getSeaLevel() - 1, level.getMaxBuildHeight() - 11);
        var anchor = new BlockPos(x, y, z);
        int lo = Math.max(level.getMinSection(), (y >> 4) - 1);
        int hi = Math.min(level.getMaxSection() - 1, (y >> 4) + 2);
        int mid = (lo + hi) >> 1;
        cubes.addTemporaryViewer(CubeTrackingView.of(x >> 4, mid, z >> 4, 0, hi - mid, lo, hi), 400L);
        player.moveTo(x + 0.5, y + 9, z + 0.5, player.getYRot(), player.getXRot());
        bettercubiclod$waiting.put(player, anchor);
        System.out.println("[BetterCubicLOD] Initial terrain spawn requested at " + anchor);
        return data;
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void bettercubiclod$finishSpawn(CallbackInfo ci) {
        if (bettercubiclod$waiting.isEmpty()) return;
        var it = bettercubiclod$waiting.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            ServerPlayer player = entry.getKey();
            BlockPos anchor = entry.getValue();
            ServerLevel level = player.serverLevel();
            if (player.isRemoved() || !player.isAlive() || level.dimension() != Level.OVERWORLD
                    || player.tickCount > 1200 || player.connection == null
                    || Math.abs(player.getX() - anchor.getX() - 0.5) > 8
                    || Math.abs(player.getZ() - anchor.getZ() - 0.5) > 8) {
                it.remove();
                continue;
            }
            CubicServerLevel cubes = ((ICubicServerLevel)(Object)level).bcc$cubic();
            if (cubes == null) { it.remove(); continue; }
            BlockPos spot = bettercubiclod$ready(level, player, cubes, anchor);
            if (spot != null || player.getY() < anchor.getY() + 6) {
                BlockPos dest = spot != null ? spot : anchor.above(9);
                player.fallDistance = 0;
                player.setDeltaMovement(Vec3.ZERO);
                player.connection.teleport(dest.getX() + 0.5, dest.getY(), dest.getZ() + 0.5,
                        player.getYRot(), player.getXRot());
            }
            if (spot != null) {
                it.remove();
                System.out.println("[BetterCubicLOD] Initial terrain spawn ready at " + spot);
            }
        }
    }

    @Unique private static BlockPos bettercubiclod$ready(ServerLevel level, ServerPlayer player,
                                                         CubicServerLevel cubes, BlockPos anchor) {
        int cx = anchor.getX() >> 4, cz = anchor.getZ() >> 4, sy = anchor.getY() >> 4;
        int lo = Math.max(level.getMinSection(), sy - 1);
        int hi = Math.min(level.getMaxSection() - 1, sy + 2);
        for (int i = lo; i <= hi; i++)
            if (cubes.statusOf(CubePos.asLong(cx, i, cz)) != CubeStatus.FULL) return null;
        var chunk = level.getChunkSource().getChunkNow(cx, cz);
        if (chunk == null) return null;
        // Prefer the chosen XZ. Only move within the verified chunk for water or hazards.
        BlockPos best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int z = cz << 4; z < (cz << 4) + 16; z++) for (int x = cx << 4; x < (cx << 4) + 16; x++) {
            int dx = x - anchor.getX(), dz = z - anchor.getZ(), dist = dx*dx + dz*dz;
            if (dist >= bestDist) continue;
            for (int y = (hi << 4) + 13; y >= (lo << 4); y--) {
                BlockPos floor = new BlockPos(x, y, z);
                var block = chunk.getBlockState(floor);
                if (block.isAir()) continue;
                if (!block.getFluidState().isEmpty() || block.is(Blocks.MAGMA_BLOCK)
                        || block.is(Blocks.CACTUS) || block.is(Blocks.POWDER_SNOW)
                        || block.is(Blocks.FIRE) || block.is(Blocks.SWEET_BERRY_BUSH)) break;
                var shape = block.getCollisionShape(level, floor);
                if (shape.isEmpty()) continue;
                if (Block.isFaceFull(shape, Direction.UP)
                        && level.noCollision(player, player.getDimensions(player.getPose())
                            .makeBoundingBox(floor.above().getBottomCenter()))) {
                    best = floor.above();
                    if (dist == 0) return best;
                    bestDist = dist;
                }
                break;
            }
        }
        return best;
    }
}
