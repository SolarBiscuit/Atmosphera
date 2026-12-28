package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;

import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import com.solarbiscuit.atmosphera.lib.options.ChangeTier;

import java.util.List;

/**
 * The clouds' settings (0.25.0): the group "Clouds" of the Atmosphera page and the section {@code [clouds]} of the file. The
 * passes never read an option: they get plain values, worked out anew only in a frame in which a setting has changed.
 */
public final class CloudOptions {
    /** The names of {@link CloudDome.Quality} for the player. */
    public enum Quality { LOW, MEDIUM, HIGH }

    /** The size of the map the water reads; its width is 128 times 2 to the place in this list. */
    public enum Mirror { AUTO, SMALL, MEDIUM, LARGE }

    /** What the sky shows while these clouds are off. */
    public enum Instead { MINECRAFT, RESOURCE_PACK, NONE }

    public static AtmosConfig.FeatureSwitch clouds;
    public static AtmosOption<Quality> quality;
    public static AtmosOption<Instead> instead;
    public static AtmosOption<Boolean> followVanilla;
    public static AtmosOption<Boolean> hideLodClouds;
    private static AtmosOption<Boolean> near;
    private static AtmosOption<Double> amount;
    private static AtmosOption<Double> size;
    private static AtmosOption<Double> depth;
    private static AtmosOption<Double> opacity;
    private static AtmosOption<Double> brightness;
    private static AtmosOption<Double> color;
    private static AtmosOption<Double> rim;
    private static AtmosOption<Double> haze;
    private static AtmosOption<Double> cumulus;
    private static AtmosOption<Double> small;
    private static AtmosOption<Double> sheets;
    private static AtmosOption<Double> rainDeck;
    private static AtmosOption<Double> towers;
    private static AtmosOption<Integer> height;
    private static AtmosOption<Integer> distance;
    private static AtmosOption<Double> drift;
    private static AtmosOption<Double> life;
    private static AtmosOption<Double> weather;
    private static AtmosOption<Boolean> forecast;
    private static AtmosOption<Double> biomes;
    private static AtmosOption<String> tint;
    private static AtmosOption<Boolean> shadows;
    private static AtmosOption<Double> shadowStrength;
    private static AtmosOption<Boolean> moonShadows;
    private static AtmosOption<Boolean> water;
    private static AtmosOption<Mirror> mirror;
    private static AtmosOption<Double> lightning;
    private static AtmosOption<Integer> reach;
    private static AtmosOption<Double> skybox;
    private static AtmosOption<Double> night;
    private static AtmosOption<Double> rainDark;
    private static AtmosOption<Integer> planet;
    private static AtmosOption<Double> refresh;
    private static AtmosOption<Integer> seed;
    static AtmosOption<List<? extends String>> dimensionsOff;

    /** What a drawn dome is made with: with another one, all of them are drawn anew. */
    record Shape(float height, float density, float curve) {
        static final Shape DEFAULT = new Shape(96f, CloudPass.DENSITY, CloudPass.CURVE);
    }

    /** What the clouds do to the light of the world: shadows 0 = none .. 1 natural. */
    record Links(float shadows, boolean moon, Mirror water, float lightning, float reach, float skybox) {
        static final Links DEFAULT = new Links(0.5f, true, Mirror.AUTO, 1f, 400f, 0.5f);

        /** The width of the map for the water, 0 = none. */
        int mirror(CloudDome.Quality quality) {
            return water == null ? 0 : water == Mirror.AUTO ? quality.mirror() : 128 << water.ordinal();
        }
    }

    /** What only colors the finished picture: it applies in the next frame. */
    record Look(float brightness, float color, float rim, float haze, float night, float rainDark, int tint, float distance) {
        static final Look DEFAULT = new Look(1f, 1f, 1f, 1f, 1f, 1f, 0xFFFFFF, CloudMap.REACH);

        /** Changes a frame's light, which was set for the default look. */
        void apply(CloudLight light, float sunY) {
            float dark = lerp(1f, night, 1f - smoothstep(-0.2f, -0.05f, sunY));
            tone(light.sun, dark);
            tone(light.sky, dark);
            light.sun[3] *= brightness;
            light.sky[3] *= rim;
        }

        private void tone(float[] rgb, float dark) {
            float gray = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
            for (int c = 0; c < 3; c++) {
                float part = (tint >> 16 - 8 * c & 255) / 255f;
                rgb[c] = Math.max(0f, gray + (rgb[c] - gray) * color) * part * dark;
            }
        }
    }

    private static long seen;
    private static CloudClimate.Settings settings = CloudClimate.Settings.DEFAULT;
    private static Shape shape = Shape.DEFAULT;
    private static Look look = Look.DEFAULT;
    private static Links links = Links.DEFAULT;
    private static CloudDome.Quality tier = CloudDome.Quality.MEDIUM;

    private CloudOptions() {
    }

    /** Declares the options, in the order of the file and the screen. */
    public static void declare(AtmosConfig config) {
        config.section("clouds", "Clouds", "Clouds: heaped fair-weather clouds with depth, light and shade, and a gray cover in rain. They replace the "
                + "game's own. Off under a shaderpack (it draws its own) and under Fabulous graphics.");
        config.cost("LOW 0.08 to 0.17 ms and MEDIUM 0.08 to 0.27 ms of GPU time, the most close to rain clouds. Off: nothing.");
        clouds = config.featureSwitch("enabled", true, "Atmosphera clouds",
                "Draws Atmosphera's clouds in place of the game's. Off: see \"Clouds when off\".");
        instead = config.choice("when_off", Instead.MINECRAFT, ChangeTier.LIVE, "Clouds when off",
                "What the sky shows while Atmosphera clouds are off. The game's own clouds also need Video Settings > Clouds on Fast or Fancy.",
                "the game's clouds, also when a resource pack such as Dramatic Skies has emptied their picture.",
                "the game's clouds just as the resource packs have them, so none with such a pack.",
                "no clouds at all.");
        config.cost("video memory: LOW 19 MB, MEDIUM 35 MB, HIGH about 60 MB. GPU time: see Atmosphera clouds.");
        quality = config.choice("quality", Quality.MEDIUM, ChangeTier.LIVE, "Cloud quality",
                "How sharp the clouds are. Their shapes and places stay the same.",
                "softer, renewed twice a second; clouds close to you stay soft.",
                "sharper, renewed four times a second, with detail in the clouds round you.",
                "the sharpest, with twice the detail in the clouds round you.");
        near = config.toggle("close_detail", true, ChangeTier.LIVE, "Detail close up",
                "Draws the clouds within 192 blocks anew each frame, for flying through and past them. Off: they stay soft, and cost less. "
                        + "LOW never does it.");

        config.subheading("look", "Look");
        amount = config.percent("amount", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Cloud amount",
                "How much of the sky clouds cover in fair weather. Rain always brings more.");
        size = config.percent("size", 1.0, 0.5, 2.0, ChangeTier.LIVE, "Cloud size",
                "How wide single clouds are. Smaller ones are more in number.");
        depth = config.percent("depth", 1.0, 0.4, 1.6, ChangeTier.LIVE, "Cloud depth",
                "How tall the clouds grow.");
        opacity = config.percent("opacity", 1.0, 0.25, 2.0, ChangeTier.LIVE, "Cloud thickness",
                "How opaque the clouds are: low values let the sky through, high ones give hard outlines.");
        brightness = config.percent("brightness", 1.0, 0.25, 2.0, ChangeTier.LIVE, "Cloud brightness",
                "Scales the light on the clouds.");
        color = config.percent("color", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Cloud color",
                "How strongly sunsets, the sky and the moon color the clouds. 0% is gray.");
        rim = config.percent("bright_edges", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Bright edges",
                "The glow of thin cloud round the sun and the moon.");
        haze = config.percent("haze", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Cloud haze",
                "How much far clouds fade into the sky. 0% keeps them clear out to the horizon.");

        config.subheading("kinds", "Kinds of clouds");
        cumulus = config.percent("cumulus", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Cumulus",
                "The heaped clouds of fair weather. 0% leaves none; storms still build their towers.");
        small = config.percent("small_clouds", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Small clouds",
                "The small, low heaps between the large ones.");
        sheets = config.percent("stratus", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Stratus",
                "Flat sheets in very damp air, on some dry days. 0% leaves none, 200% brings them on many days.");
        rainDeck = config.percent("rain_clouds", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Rain clouds",
                "The gray cover that closes the sky while it rains. 0%: rain falls from the other clouds.");
        towers = config.percent("storm_towers", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Storm towers",
                "Tall clouds in a thunderstorm. 0% leaves the rain's gray cover alone.");

        config.subheading("place", "Place and motion");
        height = config.slider("height", 96, -64, 400, 8, ChangeTier.LIVE, "Cloud height",
                "Blocks from the game's own cloud height up to the base of these clouds. The game's is 192 unless another mod changes it.");
        distance = config.slider("distance", 5200, 1500, 5200, 100, ChangeTier.LIVE, "Cloud distance",
                "How far clouds are drawn (blocks).");
        drift = config.percent("drift", 1.0, 0.0, 4.0, ChangeTier.LIVE, "Drift speed",
                "How fast the clouds drift: 100% is about 2.5 blocks a second.");
        life = config.percent("life_speed", 1.0, 0.0, 4.0, ChangeTier.LIVE, "Cloud life speed",
                "How fast clouds grow and fade: one lasts about half an hour at 100%. 0% keeps each as it is.");

        config.subheading("light", "Light on the world");
        shadows = config.toggle("shadows", true, ChangeTier.LIVE, "Cloud shadows",
                "Clouds throw their shadow on the land, far land, water, entities and light shafts, and hide the sun's rays and lens flare. Needs the mod Lumis.");
        shadowStrength = config.percent("shadow_strength", 0.5, 0.0, 1.0, ChangeTier.LIVE, "Cloud shadow strength",
                "How dark the shadows are. 100% is natural: no direct sunlight under a thick cloud. Low sun makes them fade.");

        water = config.toggle("in_water", true, ChangeTier.LIVE, "Clouds in water",
                "Lakes, the sea, puddles and far water mirror the clouds. Needs the mod Torrente (or Lumis for wet ground).");
        lightning = config.percent("lightning", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Lightning in clouds",
                "How brightly a bolt lights the clouds round it. The game's \"Hide Lightning Flashes\" turns it off too.");

        config.subheading("weather", "Weather and other mods");
        weather = config.percent("weather", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Weather's effect",
                "How much rain and thunder change the clouds. 0%: always fair-weather clouds.");
        forecast = config.toggle("forecast", true, ChangeTier.LIVE, "Clouds before rain",
                "Clouds gather up to a minute and a half before rain that is on its way. The mod Stratos on the server tells when it comes.");
        biomes = config.percent("biomes", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Biome's effect",
                "How much the land matters: fewer clouds over deserts, more over jungles. 0%: the same everywhere.");
        followVanilla = config.toggle("follow_video_settings", false, ChangeTier.LIVE, "Follow Video Settings",
                "Atmosphera's clouds go off too while Video Settings > Clouds is off.");
        hideLodClouds = config.toggle("hide_distant_horizons_clouds", true, ChangeTier.LIVE, "Hide Distant Horizons' clouds",
                "Distant Horizons draws a cloud layer of its own. It is hidden while Atmosphera's clouds show; its setting is never changed.");

        config.fileOnly(true);
        moonShadows = config.toggle("moon_shadows", true, ChangeTier.LIVE, "Cloud shadows from the moon",
                "Clouds throw shadows in moonlight too.");
        config.cost("video memory: SMALL 0.25 MB, MEDIUM 1 MB, LARGE 4 MB.");
        mirror = config.choice("water_map", Mirror.AUTO, ChangeTier.LIVE, "Size of the clouds in water",
                "How sharp the mirrored clouds are.",
                "by the cloud quality: SMALL on LOW, else MEDIUM.",
                "256 x 128 points for the whole sky.",
                "512 x 256.",
                "1024 x 512.");
        reach = config.slider("lightning_reach", 400, 100, 1500, 50, ChangeTier.LIVE, "Reach of lightning",
                "How far a bolt lights the clouds round it (blocks).");
        skybox = config.percent("skybox_color", 0.5, 0.0, 1.0, ChangeTier.LIVE, "Skybox color on clouds",
                "Over a skybox of a resource pack, such as Dramatic Skies, the clouds take this much of its light. 0%: they keep Atmosphera's own.");
        tint = config.color("tint", "#FFFFFF", ChangeTier.LIVE, "Cloud tint", "A color every cloud is multiplied by. White changes nothing.");
        night = config.percent("night_brightness", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Night cloud brightness",
                "How bright the clouds are at night, on top of the brightness above.");
        rainDark = config.percent("rain_darkness", 1.0, 0.0, 1.0, ChangeTier.LIVE, "Rain cloud darkness",
                "How much rain takes the sunlight off the clouds. 0% leaves them as bright as in fair weather.");
        planet = config.slider("planet_radius", 60000, 20000, 1000000, 1000, ChangeTier.LIVE, "Horizon curve",
                "Radius (blocks) of the curve on which far clouds sink to the horizon. The larger, the flatter.");
        config.cost("in proportion: 2.0 draws the sky twice as often, for about twice the GPU time of the far clouds.");
        refresh = config.percent("refresh", 1.0, 0.5, 2.0, ChangeTier.LIVE, "Cloud renewal",
                "How often the far clouds are drawn anew, as a multiple of what the quality does.");
        seed = config.slider("seed", 0, 0, 1000000, 1, ChangeTier.LIVE, "Cloud seed",
                "Another number, another arrangement of clouds. Players with the same number see the same clouds.");
        dimensionsOff = config.stringList("dimensions_off", List.of(), ChangeTier.LIVE, "Dimensions without these clouds",
                "Dimensions that keep their own clouds, by name: for example [\"twilightforest:twilight_forest\"]. Dimensions without a sky like the "
                        + "Overworld's never get Atmosphera's clouds.");
        config.fileOnly(false);
    }

    /**
     * Reads the options; true when one of them has changed the clouds. Once a frame: about thirty cached reads, and nothing
     * is allocated unless something changed.
     */
    static boolean update() {
        long now = 1L;
        for (AtmosOption<Double> o : Numbers.ALL) {
            now = now * 31L + Float.floatToRawIntBits(o.get().floatValue());
        }
        now = now * 31L + height.get();
        now = now * 31L + distance.get();
        now = now * 31L + planet.get();
        now = now * 31L + seed.get();
        now = now * 31L + tint.rgb();
        now = now * 31L + quality.get().ordinal() * 4 + (near.get() ? 2 : 0) + (forecast.get() ? 1 : 0);
        now = now * 31L + (shadows.get() ? 2 : 0) + (moonShadows.get() ? 1 : 0);
        now = now * 31L + (water.get() ? 8 : 0) + mirror.get().ordinal();
        now = now * 31L + reach.get();
        if (now == seen) {
            return false;
        }
        seen = now;
        settings = new CloudClimate.Settings(f(amount), f(depth), f(size), f(drift), f(life), f(weather), f(biomes),
                new CloudClimate.Kinds(f(cumulus), f(small), f(sheets), f(rainDeck), f(towers)), forecast.get(), seed.get());
        shape = new Shape(height.get(), CloudPass.DENSITY * f(opacity), 1f / planet.get());
        look = new Look(f(brightness), f(color), f(rim), f(haze), f(night), f(rainDark), tint.rgb(), distance.get());
        links = new Links(shadows.get() ? f(shadowStrength) : 0f, moonShadows.get(), water.get() ? mirror.get() : null, f(lightning),
                reach.get(), f(skybox));
        tier = tier(quality.get()).with(near.get(), f(refresh));
        return true;
    }

    private static float f(AtmosOption<Double> option) {
        return option.get().floatValue();
    }

    /** Set up at the first use, when every option is there. */
    private static final class Numbers {
        static final List<AtmosOption<Double>> ALL = List.of(amount, size, depth, opacity, brightness, color, rim, haze, cumulus,
                small, sheets, rainDeck, towers, drift, life, weather, biomes, night, rainDark, refresh, shadowStrength, lightning, skybox);
    }

    static CloudDome.Quality tier(Quality name) {
        return switch (name) {
            case LOW -> CloudDome.Quality.LOW;
            case MEDIUM -> CloudDome.Quality.MEDIUM;
            case HIGH -> CloudDome.Quality.HIGH;
        };
    }

    static CloudClimate.Settings settings() {
        return settings;
    }

    static Shape shape() {
        return shape;
    }

    static Look look() {
        return look;
    }

    static Links links() {
        return links;
    }

    static CloudDome.Quality tier() {
        return tier;
    }
}
