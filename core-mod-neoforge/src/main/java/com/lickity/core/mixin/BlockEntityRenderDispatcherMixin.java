package com.lickity.core.mixin;

import com.lickity.core.config.LickityConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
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
            method = "render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
            at = @At("HEAD"),
            cancellable = true)
    private void lickity$capDistance(BlockEntity blockEntity, float partialTick, PoseStack poseStack,
                                     MultiBufferSource bufferSource, CallbackInfo ci) {
        int distance = LickityConfig.get().blockEntityRenderDistance;
        if (distance <= 0) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.gameRenderer == null) {
            return;
        }
        Vec3 camera = client.gameRenderer.getMainCamera().getPosition();
        double limitSq = (double) distance * distance;
        if (blockEntity.getBlockPos().getCenter().distanceToSqr(camera) > limitSq) {
            ci.cancel();
        }
    }
}
