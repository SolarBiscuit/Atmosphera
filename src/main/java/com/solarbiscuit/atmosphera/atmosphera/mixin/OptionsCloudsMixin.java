package com.solarbiscuit.atmosphera.atmosphera.mixin;

import com.solarbiscuit.atmosphera.atmosphera.cloud.CloudPass;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 0.24.0: hides the game's (and Xenon's) clouds while Atmosphera draws its own: the setting reads OFF, so {@code LevelRenderer}
 * never calls {@code renderClouds}, whoever would draw them. The option itself (what Video Settings shows and saves) stays
 * as it is, and so does what a shader pack sets: Atmosphera's clouds are off under one. 0.25.0: also while the player wants no
 * clouds at all.
 */
@Mixin(Options.class)
public abstract class OptionsCloudsMixin {
    @Inject(method = "getCloudsType", at = @At("HEAD"), cancellable = true)
    private void atmosphera$hideVanillaClouds(CallbackInfoReturnable<CloudStatus> cir) {
        if (CloudPass.hidesGameClouds()) {
            cir.setReturnValue(CloudStatus.OFF);
        }
    }
}
