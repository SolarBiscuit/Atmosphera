package com.solarbiscuit.atmosphera.atmosphera;

import com.solarbiscuit.atmosphera.atmosphera.air.AirData;
import com.solarbiscuit.atmosphera.atmosphera.air.AirFog;
import com.solarbiscuit.atmosphera.atmosphera.air.HazePass;
import com.solarbiscuit.atmosphera.atmosphera.sky.BowPass;
import com.solarbiscuit.atmosphera.atmosphera.sky.MoonMap;
import com.solarbiscuit.atmosphera.atmosphera.sky.MoonOverlay;
import com.solarbiscuit.atmosphera.atmosphera.sky.NebulaImages;
import com.solarbiscuit.atmosphera.atmosphera.sky.NightSky;
import com.solarbiscuit.atmosphera.atmosphera.sky.SkyEvents;
import com.solarbiscuit.atmosphera.atmosphera.sky.SkyPass;
import com.solarbiscuit.atmosphera.lib.client.AtmosLifecycle;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;

/** Atmosphera's client part (0.19.0, split out of {@link Atmosphera}): all of the mod, as it does nothing on a server. */
final class AtmospheraClient {
    private AtmospheraClient() {
    }

    static void init(IEventBus modBus) {
        AtmospheraConfig.register();
        SkyPass.register();
        // 0.14.1: the left world is let go at once.
        AtmosLifecycle.onLeave(Atmosphera.MOD_ID, (dimension, disconnect) -> {
            SkyEvents.forgetLevel();
            AirFog.forgetLevel();
        });
        AirFog.register();
        // 0.9.0: the blood moon on skybox moons; 0.7.0: /atmosphera skyeffect (a client command).
        MoonOverlay.register();
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent e) -> AtmospheraCommand.register(e.getDispatcher()));
        // 0.6.0: /atmosphera reload shaders (and the reload key) rebuilds Atmosphera's programs and tables too.
        AtmosLifecycle.onShaderReload(Atmosphera.MOD_ID, AtmospheraClient::release);
        // 0.19.0: images still being decoded or uploaded are native memory, which nothing else frees
        AtmosLifecycle.onShutdown(Atmosphera.MOD_ID, AtmospheraClient::release);
        modBus.addListener((RegisterClientReloadListenersEvent e) -> {
            e.registerReloadListener(new AirData.Loader());
            e.registerReloadListener(new NebulaImages.Loader());
            e.registerReloadListener(new MoonMap.Loader());
            e.registerReloadListener(new NightSky.Loader());
        });
    }

    private static void release() {
        SkyPass.release();
        HazePass.release();
        BowPass.release();
        MoonOverlay.release();
    }
}
