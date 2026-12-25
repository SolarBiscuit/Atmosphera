package com.solarbiscuit.atmosphera.atmosphera.mixin;

import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The hash of the world's seed that the server sends every client (vanilla blends biome borders with it). It gives each
 * world its own clouds, the same for all of its players; the seed itself cannot be told from it.
 */
@Mixin(BiomeManager.class)
public interface BiomeManagerAccessor {
    @Accessor("biomeZoomSeed")
    long atmosphera$zoomSeed();
}
