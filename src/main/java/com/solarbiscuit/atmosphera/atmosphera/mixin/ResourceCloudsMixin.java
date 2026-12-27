package com.solarbiscuit.atmosphera.atmosphera.mixin;

import com.solarbiscuit.atmosphera.atmosphera.cloud.GameClouds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ReloadableResourceManager;
import net.minecraft.server.packs.resources.Resource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * 0.25.0: Minecraft's own cloud picture for whoever asks for it (the game, or Xenon, Embeddium and Sodium, which build their clouds
 * from it), while {@link GameClouds} says that a resource pack has emptied it. One comparison for every other file.
 */
@Mixin(ReloadableResourceManager.class)
public abstract class ResourceCloudsMixin {
    @Inject(method = "getResource", at = @At("HEAD"), cancellable = true)
    private void atmosphera$gameClouds(ResourceLocation id, CallbackInfoReturnable<Optional<Resource>> cir) {
        if (GameClouds.restored() && GameClouds.PICTURE.equals(id)) {
            Resource own = GameClouds.minecrafts();
            if (own != null) {
                cir.setReturnValue(Optional.of(own));
            }
        }
    }
}
