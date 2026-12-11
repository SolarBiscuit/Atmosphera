package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.google.gson.JsonObject;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.util.Map;

/**
 * The clouds' look preset ({@code assets/atmosphera/styles/atmosphera.json}; a resource pack replaces it by shipping the
 * same path). Every value is a live shader uniform. Keys the file leaves out keep {@link #FALLBACK}'s value; sizes are
 * in blocks. 0.17.1: the only style; the SOFT and BLOCKY styles and the {@code style} option were removed (kept in
 * {@code Atmosphera/archive/0.17.0-cloud-styles-and-billow-look}).
 *
 * @param coverage    mean coverage of the low deck at 100% cloud amount (the amount option scales it)
 * @param extinction  optical depth per block of fully dense cloud
 * @param softness    width of the coverage edge: larger is softer, rounder clouds
 * @param detail      how strongly the detail noise erodes the edges (0 = smooth blobs)
 * @param shapeSize   size of one tile of the cloud shape noise
 * @param detailSize  size of one tile of the detail noise
 * @param weatherSize size of one tile of the coverage map (whole cloud fields)
 * @param forward     forward-scattering strength: the silver lining towards the sun (0..1)
 * @param ambient     how much sky light the clouds take in
 * @param powder      darkening of thin edges facing away from the sun (the "powder" effect)
 * @param rainDarken  how much darker clouds get in rain and storms (0..1)
 */
public record CloudStyle(float coverage, float extinction, float softness, float detail, float shapeSize,
                         float detailSize, float weatherSize, float forward, float ambient, float powder,
                         float rainDarken) {
    public static final CloudStyle FALLBACK = new CloudStyle(1.0f, 0.055f, 0.14f, 0.35f, 360f, 72f, 6144f, 0.75f,
            0.85f, 0.6f, 0.55f);

    /** The preset file names the loader reads (one: {@code atmosphera.json}). */
    enum Preset {
        ATMOSPHERA
    }

    private static volatile CloudStyle current = FALLBACK;

    /** The clouds' look. Any thread. */
    public static CloudStyle current() {
        return current;
    }

    static CloudStyle fromJson(JsonObject json, CloudStyle base) {
        // 0.15.1: every value finite and in a range the shader can take (a NaN, Infinity, a zero softness or a negative
        // extinction from a pack went straight into the uniforms). The shipped style is well inside these.
        return new CloudStyle(
                f(json, "coverage", base.coverage, 0f, 2f), f(json, "extinction", base.extinction, 0.001f, 1f),
                f(json, "softness", base.softness, 0.005f, 1f), f(json, "detail", base.detail, 0f, 2f),
                f(json, "shape_size", base.shapeSize, 16f, 1e5f), f(json, "detail_size", base.detailSize, 8f, 1e5f),
                f(json, "weather_size", base.weatherSize, 256f, 1e6f), f(json, "forward", base.forward, 0f, 1f),
                f(json, "ambient", base.ambient, 0f, 4f), f(json, "powder", base.powder, 0f, 2f),
                f(json, "rain_darken", base.rainDarken, 0f, 1f));
    }

    private static float f(JsonObject json, String key, float fallback, float min, float max) {
        float v = com.solarbiscuit.atmosphera.lib.util.JsonPresets.f(json, key, fallback);
        return Float.isFinite(v) ? Math.max(min, Math.min(max, v)) : fallback;
    }

    /** Reads the preset at every resource reload. */
    public static final class Loader extends SimplePreparableReloadListener<Map<Preset, CloudStyle>> {
        @Override
        protected Map<Preset, CloudStyle> prepare(ResourceManager manager, ProfilerFiller profiler) {
            // 0.14.2: AtmospheraLib's preset loader (0.11.0).
            return com.solarbiscuit.atmosphera.lib.util.JsonPresets.load(manager, Atmosphera.MOD_ID, "styles",
                    Preset.class, preset -> true, json -> fromJson(json, FALLBACK), Atmosphera.LOGGER, "Cloud style");
        }

        @Override
        protected void apply(Map<Preset, CloudStyle> loaded, ResourceManager manager, ProfilerFiller profiler) {
            current = loaded.getOrDefault(Preset.ATMOSPHERA, FALLBACK);
            Atmosphera.LOGGER.info("Loaded the cloud style ({}).", loaded.isEmpty() ? "built-in fallback" : "atmosphera.json");
        }
    }
}
