package com.terrain.chunkprofile.mixin;

import com.terrain.chunkprofile.WeatherAudit;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
abstract class WeatherParticleTraceMixin {
    @Inject(method = "add(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), require = 0)
    private void audit$submitted(Particle particle, CallbackInfo ci) {
        WeatherAudit.submitted(particle);
    }
}
