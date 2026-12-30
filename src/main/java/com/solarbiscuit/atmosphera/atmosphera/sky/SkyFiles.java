package com.solarbiscuit.atmosphera.atmosphera.sky;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.util.List;

/**
 * 0.25.14 (AR-26): what the sky takes from the resource packs apart from its pictures: the list of nebula images, the numbers of
 * the night styles, and the size of the pack's moon. Read once per resource reload, away from the render thread; before, at the
 * first sky of every world (the list alone 13 to 16 ms in a large pack). Leaving a world frees pictures only.
 */
public final class SkyFiles extends SimplePreparableReloadListener<SkyFiles.Read> {
    record Read(List<ResourceLocation> nebulas, NightSky.Meta[] nights, float moonDisc) {
    }

    @Override
    protected Read prepare(ResourceManager manager, ProfilerFiller profiler) {
        return new Read(NebulaImages.find(manager), NightSky.readMeta(manager), SkyPass.packDisc(manager));
    }

    @Override
    protected void apply(Read read, ResourceManager manager, ProfilerFiller profiler) {
        NebulaImages.packsRead(read.nebulas());
        NightSky.packsRead(read.nights());
        SkyPass.packMoonRead(read.moonDisc());
    }
}
