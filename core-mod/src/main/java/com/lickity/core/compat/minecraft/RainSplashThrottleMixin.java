package com.lickity.core.compat.minecraft;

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
 * <p>This is a gated patch. It lives under {@code com.lickity.core.compat.minecraft}, so it
 * loads only when {@link com.lickity.core.compat.CompatRegistry} approves it: compat patches are
 * enabled, the {@code minecraft} mod is loaded, and its version is in the range registered for
 * this class. Vanilla is always present, so this patch loads on every supported Minecraft
 * version in that range.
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
 *   <li><b>Gate it.</b> Put the mixin under {@code com.lickity.core.compat.<modid>}, list it in
 *       {@code lickity-compat.mixins.json}, and register it in CompatRegistry.</li>
 * </ol>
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
