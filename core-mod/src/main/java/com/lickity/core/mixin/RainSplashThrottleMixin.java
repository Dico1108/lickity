package com.lickity.core.mixin;

import com.lickity.core.config.LickityConfig;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.WorldRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * EXAMPLE PATCH: the pattern every Lickity performance patch should follow.
 *
 * <p>Target: vanilla {@code WorldRenderer.tickRainSplashing(Camera)}. Vanilla runs it every
 * client tick while it rains, spawning splash particles around the camera. Rain splashes are
 * cosmetic, so running the work every N ticks instead of every tick cuts the cost without
 * changing anything that affects gameplay.
 *
 * <p>The pattern:
 * <ol>
 *   <li><b>Target exactly.</b> Check the method name and descriptor against the mapped jar
 *       (for example with {@code javap -p}). A wrong descriptor fails at runtime, not at build.</li>
 *   <li><b>Make the default match vanilla.</b> The config value 1 means "run every tick", so the
 *       out-of-box behavior is unchanged.</li>
 *   <li><b>Cancel only the work you are throttling.</b> Use {@code cancellable = true} and
 *       {@code ci.cancel()} at {@code HEAD}. Never change the arguments or return values.</li>
 *   <li><b>Keep state local.</b> A plain counter field on the mixin is enough. Don't store
 *       references to world objects.</li>
 * </ol>
 *
 * <p>This class is a core mixin, so it always applies. Patches for other mods go under
 * {@code com.lickity.core.compat.<modid>} and must be registered in CompatRegistry.
 */
@Mixin(WorldRenderer.class)
public abstract class RainSplashThrottleMixin {
    /** Ticks seen since the last run. Local to this mixin instance. */
    private int lickity$tickCounter;

    @Inject(method = "tickRainSplashing(Lnet/minecraft/client/render/Camera;)V", at = @At("HEAD"), cancellable = true)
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
