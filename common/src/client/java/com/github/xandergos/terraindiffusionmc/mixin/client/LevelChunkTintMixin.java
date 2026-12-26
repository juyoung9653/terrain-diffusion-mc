package com.github.xandergos.terraindiffusionmc.mixin.client;

import com.github.xandergos.terraindiffusionmc.client.ClientEcologyTint;
import com.github.xandergos.terraindiffusionmc.world.ecology.EcologyTint;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelChunk.class)
public abstract class LevelChunkTintMixin implements ClientEcologyTint {
    @Unique private volatile EcologyTint terrainDiffusion$tint;

    @Inject(method = {"replaceWithPacketData", "replaceBiomes"}, at = @At("RETURN"))
    private void terrainDiffusion$updateTint(CallbackInfo ci) {
        terrainDiffusion$tint = ClientEcologyTint.capture((LevelChunk) (Object) this);
    }

    @Override
    public EcologyTint terrainDiffusion$surfaceTint() {
        return terrainDiffusion$tint;
    }
}
