package com.lickity.core.compat.minecraft;

import com.lickity.core.config.LickityConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Runs {@code LevelRenderer.tickRain(Camera)} every N client ticks instead of every tick. Vanilla uses it
 * to spawn rain splash particles and play the rain sound around the camera. An interval of 1 is vanilla.
 *
 * <p>NeoForge adds a hook at the start of this method that lets a modded dimension tick its own rain. This
 * injection runs before that hook, so the interval applies to such dimensions too.
 *
 * <p>Gated by {@link com.lickity.core.compat.CompatRegistry}. The Fabric class of the same name describes
 * the pattern that new patches should follow.
 */
@Mixin(LevelRenderer.class)
public abstract class RainSplashThrottleMixin {
    /** Ticks seen since the last run. Local to this mixin instance. */
    private int lickity$tickCounter;

    @Inject(method = "tickRain(Lnet/minecraft/client/Camera;)V", at = @At("HEAD"), cancellable = true)
    private void lickity$throttleRainSplash(Camera camera, CallbackInfo ci) {
        int interval = LickityConfig.get().rainSplashInterval;
        if (interval <= 1) {
            return; // 1 = vanilla behavior: every tick
        }
        lickity$tickCounter++;
        if (lickity$tickCounter % interval != 0) {
            ci.cancel();
        }
    }
}
