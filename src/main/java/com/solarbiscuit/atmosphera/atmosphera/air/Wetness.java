package com.solarbiscuit.atmosphera.atmosphera.air;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;

import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.world.Weather;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * How heavy the weather is, 0..1, for the sky, the fog and the haze, so they agree (0.6.4; its own class since 0.18.0).
 * Vanilla's rain level always reaches 1, so the level alone would make every shower as dark as a downpour: it is
 * multiplied by the rain's intensity, with thunder raising it to a full downpour. The intensity comes from the lib's
 * Weather service when a weather mod (Stratos) states it, otherwise it is {@link #ORDINARY}.
 */
public final class Wetness {
    /** Ordinary rain without a weather mod. */
    private static final float ORDINARY = 0.8f;
    private static final Weather.Sample WEATHER = new Weather.Sample();
    private static long frame = Long.MIN_VALUE;
    private static float intensity = ORDINARY;

    private Wetness() {
    }

    /** The weather's weight now. Render thread; the weather is read once a frame. */
    public static float now(ClientLevel level, float partialTick) {
        float rain = level.getRainLevel(partialTick);
        long current = AtmosClient.frame();
        if (current != frame) {
            frame = current;
            Weather.current(level, partialTick, WEATHER);
            intensity = WEATHER.modelled && rain > 0.05f ? clamp01(WEATHER.intensity / rain) : ORDINARY;
        }
        return clamp01(rain) * clamp01(intensity + (1f - intensity) * clamp01(level.getThunderLevel(partialTick)));
    }
}
