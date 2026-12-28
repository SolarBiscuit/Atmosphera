package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;

import com.solarbiscuit.atmosphera.atmosphera.sky.SkyModel;

/**
 * The light on the clouds at one moment (0.24.0): where it comes from, its color, the sky's own light and how bright the
 * picture shows them. The same model of the air as the sky and the light on the ground, so a sunset has one color.
 * No game objects; one instance is filled anew each frame.
 */
public final class CloudLight {
    /** The brightness at which the sky pass shows the day (its EXPOSURE). */
    private static final float DAY = 14f;
    /** The flattest light (its height, 0..1) the clouds' own shade is worked out for; flatter rays would cross the whole map. */
    private static final float FLATTEST = 0.17f;

    /** Towards the sun, or the moon at night: for the glow round it. */
    public final float[] glow = new float[3];
    /** The same for the shade inside the clouds, never flatter than {@link #FLATTEST}. */
    public final float[] shade = new float[3];
    /** Light on the clouds, rgb, and the exposure. */
    public final float[] sun = new float[4];
    /** The sky's light on the clouds, rgb, and the strength of the bright rim. */
    public final float[] sky = new float[4];

    /** The light is the sun's, not the moon's. */
    public boolean day;

    /**
     * Over another mod's skybox: a part of the sky's light on the clouds takes the color of its fog, as the screen shows it.
     *
     * @param part 0 none .. 1 all
     */
    public void skybox(float r, float g, float b, float part) {
        if (part <= 0f) {
            return;
        }
        for (int c = 0; c < 3; c++) {
            double shown = Math.pow(Math.min(0.97f, Math.max(0f, c == 0 ? r : c == 1 ? g : b)), 2.2);
            sky[c] = lerp(sky[c], (float) (-Math.log(1.0 - shown) / sun[3]), part);
        }
    }

    private final float[] zenith = new float[3];
    private final float[] horizon = new float[3];

    /**
     * @param sunX    towards the sun, unit length
     * @param height  the clouds' middle in km over the sea
     * @param moon    the moon's brightness by its phase, 0..1
     * @param rain    0..1; thick weather lets less light through
     */
    public void set(float sunX, float sunY, float sunZ, double height, float moon, float rain, float exposure) {
        day = SkyModel.sunlight(height, sunY, sun) && Math.max(sun[0], Math.max(sun[1], sun[2])) > 1e-3f || sunY > 0f;
        float side = day ? 1f : -1f;
        glow[0] = sunX * side;
        glow[1] = sunY * side;
        glow[2] = sunZ * side;
        float up = Math.max(FLATTEST, glow[1]);
        float flat = (float) Math.sqrt((1f - up * up) / Math.max(1e-6f, glow[0] * glow[0] + glow[2] * glow[2]));
        shade[0] = glow[0] * flat;
        shade[1] = up;
        shade[2] = glow[2] * flat;
        SkyModel.zenith(sunY, zenith);
        SkyModel.horizon(sunY, horizon);
        float through = 1f - 0.8f * clamp01(rain);
        // the red light from under the horizon ends softly, at 1.8 degrees; the sky's model lifts faint light and then stops
        float last = 0.21f * smoothstep(-0.031f, -0.009f, sunY);

        float night = 1f - smoothstep(-0.2f, -0.05f, sunY);
        // the moon's light grows as it rises, when the last of the sun's is gone
        float moonlight = 2.4e-4f * smoothstep(0.06f, 0.35f, -sunY) * (0.12f + 0.88f * moon);
        for (int c = 0; c < 3; c++) {
            sun[c] = (day ? sun[c] * last : moonlight * (c == 0 ? 0.72f : c == 1 ? 0.84f : 1f)) * through;
            float air = 1.35f * (0.55f * zenith[c] + 0.45f * horizon[c]);
            float dark = 1.6e-5f * (c == 0 ? 0.7f : c == 1 ? 0.85f : 1.25f) * (0.6f + 0.4f * moon);
            sky[c] = air * lerp(1f, 0.72f, clamp01(rain)) + dark * night;
        }
        sun[3] = DAY * (1f + 7f * smoothstep(-0.01f, -0.12f, sunY)) * exposure;
        sky[3] = 1f - 0.85f * clamp01(rain);
    }
}
