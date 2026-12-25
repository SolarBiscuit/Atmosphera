package com.solarbiscuit.atmosphera.atmosphera.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.solarbiscuit.atmosphera.atmosphera.cloud.CloudPass;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 0.23.0: the GPU time of the clouds the game (or Xenon) draws, as {@code vanilla_clouds} in the GPU timers: what
 * Atmosphera's own clouds are compared with. Round the call in {@code renderLevel}, so it holds for whoever draws them.
 * Does nothing while the timers are off. Optional ({@code require = 0}).
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererCloudsMixin {
    @Unique
    private static final String ATMOSPHERA$CLOUDS =
            "Lnet/minecraft/client/renderer/LevelRenderer;renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;FDDD)V";

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = ATMOSPHERA$CLOUDS), require = 0)
    private void atmosphera$cloudsBegin(PoseStack pose, float partialTick, long nanos, boolean outline, Camera camera,
                                        GameRenderer game, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        CloudPass.gameDraws();
        GpuTimers.begin("vanilla_clouds");
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = ATMOSPHERA$CLOUDS, shift = At.Shift.AFTER), require = 0)
    private void atmosphera$cloudsEnd(PoseStack pose, float partialTick, long nanos, boolean outline, Camera camera,
                                      GameRenderer game, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        GpuTimers.end("vanilla_clouds");
    }
}
