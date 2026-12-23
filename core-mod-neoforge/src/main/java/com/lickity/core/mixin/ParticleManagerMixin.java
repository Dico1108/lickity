package com.lickity.core.mixin;

import com.lickity.core.config.LickityConfig;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.Queue;

/**
 * Caps the number of live particles. When the limit is reached, new particles are dropped
 * before they are added. Particles are cosmetic and do not affect gameplay.
 *
 * <p>The class keeps the Fabric build's name because both builds share lickity-core.mixins.json.
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleManagerMixin {
    @Shadow
    @Final
    private Map<ParticleRenderType, Queue<Particle>> particles;

    @Inject(method = "add(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), cancellable = true)
    private void lickity$capParticles(Particle particle, CallbackInfo ci) {
        int limit = LickityConfig.get().particleLimit;
        if (limit <= 0) {
            return;
        }
        int total = 0;
        for (Queue<Particle> queue : particles.values()) {
            total += queue.size();
        }
        if (total >= limit) {
            ci.cancel();
        }
    }
}
