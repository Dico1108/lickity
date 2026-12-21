package com.lickity.core.mixin;

import com.lickity.core.config.LickityConfig;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips rendering block entities (chests, signs, beacons, ...) farther than the configured
 * distance from the camera. This only reduces draw work. It does not reveal anything that
 * the normal view would hide.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Inject(
            method = "render(Lnet/minecraft/block/entity/BlockEntity;FLnet/minecraft/client/util/math/MatrixStack;Lnet/minecraft/client/render/VertexConsumerProvider;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void lickity$capDistance(BlockEntity blockEntity, float tickDelta, MatrixStack matrices,
                                     VertexConsumerProvider vertexConsumers, CallbackInfo ci) {
        int distance = LickityConfig.get().blockEntityRenderDistance;
        if (distance <= 0) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.gameRenderer == null) {
            return;
        }
        Vec3d camera = client.gameRenderer.getCamera().getPos();
        double limitSq = (double) distance * distance;
        if (blockEntity.getPos().toCenterPos().squaredDistanceTo(camera) > limitSq) {
            ci.cancel();
        }
    }
}
