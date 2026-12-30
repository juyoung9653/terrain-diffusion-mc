package dev.juyoung.bettercubiclod.mixin;

import dev.fallingcloud.bettercubicchunks.chunk.CubicColumnState;
import dev.fallingcloud.bettercubicchunks.server.BuriedCubes;
import dev.fallingcloud.bettercubicchunks.server.CubicServerLevel;
import dev.juyoung.bettercubiclod.SubsurfacePrefetch;
import dev.juyoung.bettercubiclod.TerrainDimensions;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = CubicServerLevel.class, remap = false)
abstract class SubsurfaceMixin implements SubsurfacePrefetch.Access {
    @Shadow @Final private ServerLevel level;
    @Shadow @Mutable @Final private BuriedCubes buried;
    @Shadow @Final private LongLinkedOpenHashSet pending;
    @Shadow @Final private LongOpenHashSet reachable;
    @Shadow private boolean opensInto(int x, int y, int z, int dx, int dy, int dz) {
        throw new AssertionError();
    }
    @Unique private SubsurfacePrefetch bettercubiclod$subsurface;

    @Override
    public SubsurfacePrefetch bettercubiclod$prefetch() {
        if (bettercubiclod$subsurface == null) {
            bettercubiclod$subsurface = new SubsurfacePrefetch((CubicServerLevel)(Object)this,
                    reachable, this::opensInto);
        }
        return bettercubiclod$subsurface;
    }

    // BCC has updated the player views, but has not drained their ticket changes yet.
    @Inject(method = "updateViewers", at = @At("RETURN"))
    private void bettercubiclod$views(CallbackInfo ci) {
        if (bettercubiclod$subsurface == null && (level.players().isEmpty()
                || !TerrainDimensions.isCubicTerrain(level))) return;
        var state = bettercubiclod$prefetch();
        state.tick();
        // BCC normally leaves this null for generators it cannot query. Provide
        // the existing BCC flood-fill and hold logic with TD's resident heights.
        if (buried == null && state.tracking()) buried = new BuriedCubes(state);
    }

    @Inject(method = "buriedCube", at = @At("HEAD"), cancellable = true)
    private void bettercubiclod$buried(int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        if (bettercubiclod$subsurface != null && bettercubiclod$subsurface.tracking()) {
            cir.setReturnValue(bettercubiclod$subsurface.buried(x, y, z));
        }
    }

    // onWanted can run before a predictive request intersects the player's view.
    // Reuse BCC's normal queue after its own near-view and open-face checks.
    @Inject(method = "schedule", at = @At("HEAD"))
    private void bettercubiclod$release(long tick, long budget, CallbackInfo ci) {
        if (bettercubiclod$subsurface != null) bettercubiclod$subsurface.promote(buried, pending);
    }

    @Inject(method = "finalizeFull", at = @At("RETURN"))
    private void bettercubiclod$completed(long key, LevelChunk column, CubicColumnState state,
                                          int index, CallbackInfo ci) {
        if (bettercubiclod$subsurface != null) bettercubiclod$subsurface.completed(key);
    }
}
