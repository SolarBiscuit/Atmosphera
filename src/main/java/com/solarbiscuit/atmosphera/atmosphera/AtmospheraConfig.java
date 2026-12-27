package com.solarbiscuit.atmosphera.atmosphera;

import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import com.solarbiscuit.atmosphera.lib.options.ChangeTier;

/** {@code config/Atmosphera/atmosphera-client.toml} and the "Atmosphera" Video Settings page. */
public final class AtmospheraConfig {
    public static AtmosOption<Boolean> lodDepth;
    public static AtmosConfig.FeatureSwitch air;
    public static AtmosOption<Double> biomeFog;
    public static AtmosOption<Double> haze;
    public static AtmosOption<com.solarbiscuit.atmosphera.atmosphera.air.HazePass.Reach> hazeReach;
    public static AtmosOption<Double> hazeLimit;
    public static AtmosOption<Double> rainFog;
    public static AtmosOption<Double> rainHaze;
    public static AtmosOption<Double> sandFog;
    public static AtmosOption<Double> whiteout;
    public static AtmosOption<Double> dawnMist;
    public static AtmosConfig.FeatureSwitch sky;
    public static AtmosOption<Double> skyBrightness;
    public static AtmosOption<Double> skySaturation;
    public static AtmosOption<Integer> horizonBlend;
    public static AtmosOption<Boolean> packSunMoon;
    public static AtmosOption<Double> sunSize;
    public static AtmosOption<Double> moonSize;
    /** 0.12.0: the size of the moon's surface map. */
    public static AtmosOption<com.solarbiscuit.atmosphera.atmosphera.sky.MoonMap.Detail> moonDetail;
    /** 0.12.0: marks a file whose star amount uses the 0.12.0 scale (see Atmosphera.convertStarAmount). */
    public static AtmosOption<Integer> starScale;
    public static AtmosOption<Integer> skyBrightnessScale;
    /** 0.14.0 "Night skies". */
    public static AtmosOption<Boolean> nightStyles;
    public static AtmosOption<com.solarbiscuit.atmosphera.atmosphera.sky.NightSky.Style> nightStyle;
    public static AtmosOption<Double> nightStrength;
    public static AtmosOption<com.solarbiscuit.atmosphera.atmosphera.sky.NightSky.Detail> nightDetail;
    public static AtmosOption<Double> stars;
    public static AtmosOption<Double> starAmount;
    public static AtmosOption<Double> milkyWay;
    public static AtmosOption<Double> airglow;
    public static AtmosOption<Boolean> events;
    public static AtmosOption<Double> eventFrequency;
    public static AtmosOption<Boolean> halo;
    public static AtmosOption<Boolean> sunDogs;
    public static AtmosOption<Boolean> circumzenithalArc;
    public static AtmosOption<Boolean> greenFlash;
    public static AtmosOption<Boolean> rainbow;
    public static AtmosOption<Double> rainbowChance;
    public static AtmosOption<Boolean> fogbow;
    public static AtmosOption<Boolean> lightPillars;
    public static AtmosOption<Double> lightPillarChance;
    public static AtmosOption<Boolean> aurora;
    public static AtmosOption<Double> auroraBrightness;
    /** 0.12.0: the southern aurora. */
    public static AtmosOption<Boolean> auroraAustralis;
    public static AtmosOption<Double> auroraAustralisChance;
    public static AtmosOption<Boolean> noctilucent;
    public static AtmosOption<Double> noctilucentChance;
    public static AtmosOption<Boolean> zodiacalLight;
    public static AtmosOption<Boolean> meteors;
    public static AtmosOption<Boolean> nebula;
    public static AtmosOption<Double> nebulaChance;
    public static AtmosOption<Double> nebulaBrightness;
    public static AtmosOption<Double> nebulaSize;
    public static AtmosOption<Integer> nebulaCount;
    public static AtmosOption<Double> twinkle;
    public static AtmosOption<Double> twinkleSpeed;
    public static AtmosOption<com.solarbiscuit.atmosphera.atmosphera.sky.NebulaImages.Detail> nebulaDetail;
    public static AtmosOption<Boolean> bloodMoon;
    public static AtmosOption<Double> bloodMoonChance;
    public static AtmosOption<java.util.List<? extends String>> forceEvents;

    private AtmospheraConfig() {
    }

    static void register() {
        AtmosConfig config = AtmosConfig.create(Atmosphera.MOD_ID, "Atmosphera");
        com.solarbiscuit.atmosphera.atmosphera.cloud.CloudOptions.declare(config);
        config.section("air", "Air and fog", "The air: biome fog, weather fog, dawn mist and distant haze. While the mod Atmospherics is "
                + "installed, that mod keeps the fog unless enabled_respect_overlap below is false.");
        config.cost("0.02 to 0.04 ms of GPU time for the haze; more when much distant terrain is in view.");
        air = config.featureSwitch("enabled", true, "Atmosphera air",
                "Fog colored and thickened by the biomes around you (green-gray swamps, dusty deserts, cool taiga, "
                        + "blue sea air), drawn in by rain, with mist at dawn, and a haze over distant terrain and LODs.");
        biomeFog = config.percent("biome_fog", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Biome fog",
                "How strongly biomes color and thicken the fog. 0% leaves the game's fog.");
        haze = config.percent("haze", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Distant haze",
                "How hazy far terrain and LODs look. 0% turns the haze off.");
        // 0.22.0: the haze's curve was the same 2,600 blocks for every view distance.
        hazeReach = config.choice("haze_reach", com.solarbiscuit.atmosphera.atmosphera.air.HazePass.Reach.VIEW, ChangeTier.LIVE, "Haze distance",
                "How far into the distance clear air lets you see.",
                "the haze stretches with how far the LODs reach (NeoVoxy, Voxy, Distant Horizons), so a farther view is really seen. Up "
                        + "to 256 chunks it is the same as FIXED.",
                "half the light is lost after 2,600 blocks, whatever the view distance.");
        hazeLimit = config.percent("haze_limit", 0.85, 0.3, 1.0, ChangeTier.LIVE, "Thickest haze",
                "How much of the farthest land clear air may hide, so mountains keep an outline. Rain, sandstorms and blizzards may hide "
                        + "it all, and the edge of the LODs always fades out.");
        // 0.22.0 (AR-22): one percentage for each kind of weather fog; it was the switch weather_fog for the first and the third.
        rainFog = config.percent("rain_fog", 1.0, 0.0, 1.5, ChangeTier.LIVE, "Rain and storm fog",
                "How much rain and thunder draw the fog in and gray it. 0% turns it off.");
        rainHaze = config.percent("rain_haze", 0.5, 0.0, 1.5, ChangeTier.LIVE, "Distant haze in rain",
                "How much rain and thunder thicken the distant haze. 0% leaves it as in clear weather.");
        sandFog = config.percent("sand_fog", 1.0, 0.0, 1.5, ChangeTier.LIVE, "Sandstorm fog",
                "How much a sandstorm tints the fog and draws it in. 0% turns it off.");
        whiteout = config.percent("whiteout", 1.0, 0.0, 1.5, ChangeTier.LIVE, "Blizzard whiteout",
                "How much heavy snow and blizzards whiten the fog and draw it in, with Stratos's snow. 0% turns it off.");
        dawnMist = config.percent("dawn_mist", 1.0, 0.0, 1.5, ChangeTier.LIVE, "Dawn mist",
                "Mist low over water and wet ground around sunrise, lifting as the sun climbs. 0% turns it off.");

        // 0.16.2: was distant_horizons_depth (renamed in the file by Atmosphera.renameLodDepth). 0.18.0: still the key
        // view.lod_depth, so a saved choice stays, but shown with the fog.
        config.section("view", "Air and fog", "How the air treats distant terrain.");
        config.group("air", "Air and fog");
        lodDepth = config.toggle("lod_depth", true, ChangeTier.LIVE, "LOD terrain depth",
                "Haze stops at LOD terrain that is not in the game's depth (Distant Horizons). NeoVoxy's LODs are always in it.");

        config.section("sky", "Sky", "The sky: an atmosphere that scatters light like the real one, with sun, moon and stars.");
        config.cost("0.02 to 0.04 ms of GPU time.");
        sky = config.featureSwitch("enabled", true, "Atmosphera sky",
                "Replaces vanilla's sky with Atmosphera's: blue overhead, hazy at the horizon, true sunsets and twilight, "
                        + "the Earth's shadow, a starry night. Off under a shaderpack (it draws its own).");
        skyBrightness = config.percent("brightness", 1.0, 0.25, 4.0, ChangeTier.LIVE, "Sky brightness",
                "Exposure of the daylight sky: higher is brighter.");
        config.fileOnly(true);
        skyBrightnessScale = config.slider("brightness_scale", 2, 1, 2, 1, ChangeTier.LIVE, "Sky brightness scale",
                "Marks which scale the sky brightness in this file uses, so that it is converted only once. Leave it as it is.");
        config.fileOnly(false);
        skySaturation = config.percent("saturation", 1.0, 0.0, 1.5, ChangeTier.LIVE, "Sky saturation",
                "How colorful the sky is. 0% is gray.");
        horizonBlend = config.slider("horizon_blend", 6, 0, 20, 1, ChangeTier.LIVE, "Horizon haze",
                "How far above the horizon (degrees) the sky fades into the fog color, so distant terrain meets the "
                        + "sky without a seam (biome fog from Atmospherics comes through).");
        packSunMoon = config.toggle("pack_sun_moon", true, ChangeTier.LIVE, "Resource pack moon",
                "Use the resource pack's moon texture instead of Atmosphera's own moon. For its sun: Lumis, Sun style, "
                        + "Resource pack.");
        sunSize = config.percent("sun_size", 1.0, 0.25, 4.0, ChangeTier.LIVE, "Sun size",
                "100% is a disc 1.5 degrees across (the real sun is half that; vanilla's is far larger).");
        moonSize = config.percent("moon_size", 1.0, 0.25, 4.0, ChangeTier.LIVE, "Moon size",
                "100% is a disc 2.3 degrees across.");
        config.cost("video memory only: about 6 MB for MEDIUM and HIGH, a quarter of that for LOW.");
        moonDetail = config.choice("moon_detail", com.solarbiscuit.atmosphera.atmosphera.sky.MoonMap.Detail.HIGH, ChangeTier.LIVE,
                "Moon detail", "Size of the surface map of Atmosphera's own moon (NASA's Lunar Reconnaissance Orbiter photos of the near "
                        + "side). Not used while the resource pack's moon is on.",
                "1024 pixels across.", "2048 pixels across, the map's own size.",
                "as MEDIUM, and a resource pack's larger map is kept up to 4096.");
        config.group("night_sky", "Stars and night sky");
        stars = config.percent("stars", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Star brightness", "Brightness of the stars.");
        twinkle = config.percent("twinkle", 0.4, 0.0, 1.0, ChangeTier.LIVE, "Star twinkle",
                "How much the stars twinkle: most near the horizon, less for the brightest.");
        twinkleSpeed = config.percent("twinkle_speed", 0.5, 0.1, 2.0, ChangeTier.LIVE, "Twinkle speed",
                "How fast the stars twinkle (50%: a slow shimmer).");
        starAmount = config.percent("star_amount", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Star amount",
                "How many stars there are. 100% is a clear country sky, 300% a mountain-top sky; 0% hides them.");
        config.fileOnly(true);
        starScale = config.slider("star_scale", 2, 1, 2, 1, ChangeTier.LIVE, "Star amount scale",
                "Marks which scale the star amount in this file uses, so that it is converted only once. Leave it as it is.");
        config.fileOnly(false);
        nightStyles = config.toggle("night_styles", true, ChangeTier.LIVE, "Night sky styles",
                "Each night sky has a style from real photographs that fills the whole sky: violet, blue, teal or ember, most with "
                        + "the Milky Way, standing still while the stars turn. A style lasts 14 to 28 nights (about 21), the same for "
                        + "everyone on a server. Off: the plain procedural night sky.");
        nightStyle = config.choice("night_style", com.solarbiscuit.atmosphera.atmosphera.sky.NightSky.Style.AUTO,
                ChangeTier.LIVE, "Night sky style", "Which night sky to show while \"Night sky styles\" is on.",
                "a new one every few weeks.", "the plain night sky without a photograph.", "blue and violet with a rosy glow.",
                "a silver Milky Way on black.", "purple to blue.", "deep teal without the Milky Way.",
                "pale blue, crowded with stars.", "glowing blue veils on dark blue.", "dark blue, the Milky Way low in the sky.",
                "dark, with a rose-colored Milky Way.");
        nightStrength = config.percent("night_strength", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Night sky photo strength",
                "How bright the photograph's sky is.");
        config.cost("video memory only, up to: LOW 5 MB, MEDIUM 21 MB, HIGH and ULTRA 85 MB.");
        nightDetail = config.choice("night_detail", com.solarbiscuit.atmosphera.atmosphera.sky.NightSky.Detail.ULTRA,
                ChangeTier.LIVE, "Night sky detail", "The largest size the night sky picture is kept at.",
                "1024 pixels.", "2048 pixels.", "4096 pixels.", "the picture's own size: 4096 pixels, up to 6144 from a resource pack.");
        milkyWay = config.percent("milky_way", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Milky Way",
                "Brightness of the faint band of the galaxy.");
        airglow = config.percent("airglow", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Airglow",
                "The faint green and amber glow low in a dark night sky.");

        config.section("events", "Sky events", "The sky's occasional sights. Which days and nights have them depends on the in-game day, so "
                + "every player on a server sees the same ones. The command /atmosphera skyeffect <name> on|off|auto shows one at will.");
        config.cost("up to about 0.05 ms of GPU time while an aurora or a nebula shows.");
        events = config.toggle("enabled", true, ChangeTier.LIVE, "Sky events",
                "Halos and sun dogs, rainbows, light pillars, auroras, noctilucent clouds, meteors, nebulae and the blood "
                        + "moon appear now and then. Off: none of them (the command still lists them).");
        config.headerSwitch(events);
        eventFrequency = config.percent("frequency", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Sky event frequency",
                "How often the chance events come, as a multiple of each one's own chance. 100% keeps them rare.");
        config.subheading("day", "Day");
        halo = config.toggle("halo", true, ChangeTier.LIVE, "Halo",
                "A faint ring about 19 degrees round the sun on some clear days.");
        sunDogs = config.toggle("sun_dogs", true, ChangeTier.LIVE, "Sun dogs",
                "Bright spots left and right of a low sun, on rare clear days (about 1 in 100).");
        circumzenithalArc = config.toggle("circumzenithal_arc", true, ChangeTier.LIVE, "Circumzenithal arc",
                "A short rainbow-colored arc high overhead, with the sun 5 to 31 degrees up, on a few clear days.");
        greenFlash = config.toggle("green_flash", true, ChangeTier.LIVE, "Green flash",
                "The last sliver of the setting or rising sun flashes green, at about one sunset in ten.");
        rainbow = config.toggle("rainbow", true, ChangeTier.LIVE, "Rainbow",
                "A rainbow opposite a low sun when a shower ends (and a pale moonbow by a bright moon), now and then.");
        rainbowChance = config.percent("rainbow_chance", 0.025, 0.0, 1.0, ChangeTier.LIVE, "Rainbow chance",
                "The chance that a shower's end leaves a rainbow.");
        fogbow = config.toggle("fogbow", true, ChangeTier.LIVE, "Fogbow",
                "A broad white bow opposite a low sun in dawn mist, on a few mornings.");
        lightPillars = config.toggle("light_pillars", true, ChangeTier.LIVE, "Light pillars",
                "Columns of light over distant lights on cold, clear nights in snowy biomes, and over a sun at the "
                        + "horizon there.");
        lightPillarChance = config.percent("light_pillar_chance", 0.10, 0.0, 1.0, ChangeTier.LIVE, "Light pillar chance",
                "The share of nights with light pillars in snowy biomes (10% is one night in ten).");
        config.subheading("night", "Night");
        aurora = config.toggle("aurora", true, ChangeTier.LIVE, "Aurora",
                "Curtains of green and red light in the northern night sky. Often in snowy biomes and high up, following "
                        + "an activity that rises and falls over several days; elsewhere only in the strongest storms.");
        auroraBrightness = config.percent("aurora_brightness", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Aurora brightness",
                "Brightness of the aurora.");
        auroraAustralis = config.toggle("aurora_australis", true, ChangeTier.LIVE, "Aurora Australis",
                "The southern aurora: a low band of pink, red and violet light over the southern horizon. Very rare, and "
                        + "only in icy biomes (snowy plains, frozen peaks, ice spikes) on a dark, clear night.");
        auroraAustralisChance = config.percent("aurora_australis_chance", 0.04, 0.0, 1.0, ChangeTier.LIVE,
                "Aurora Australis chance", "The share of dark nights in icy biomes with the southern aurora (4% is one in 25).");
        noctilucent = config.toggle("noctilucent", true, ChangeTier.LIVE, "Noctilucent clouds",
                "Rippled blue-white clouds low over the horizon in deep twilight, on some evenings and mornings in "
                        + "snowy biomes.");
        noctilucentChance = config.percent("noctilucent_chance", 0.08, 0.0, 1.0, ChangeTier.LIVE,
                "Noctilucent cloud chance", "The share of twilights with noctilucent clouds in snowy biomes.");
        zodiacalLight = config.toggle("zodiacal_light", true, ChangeTier.LIVE, "Zodiacal light",
                "A faint cone of light along the sun's path, on about one dark, clear night in four.");
        meteors = config.toggle("meteors", true, ChangeTier.LIVE, "Meteors",
                "A shooting star now and then on dark nights, and a meteor shower on a few nights.");
        nebula = config.toggle("nebula", true, ChangeTier.LIVE, "Nebulae",
                "On some clear nights a nebula shows among the stars: a real telescope image (Hubble and Webb), a "
                        + "different one and in a different place each time. Resource packs can add their own.");
        nebulaChance = config.percent("nebula_chance", 0.20, 0.0, 1.0, ChangeTier.LIVE, "Nebula chance",
                "The share of clear nights with a nebula (20% is one night in five).");
        nebulaBrightness = config.percent("nebula_brightness", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Nebula brightness",
                "100% is vivid, like a long-exposure photograph; about 25% is what the eye would see.");
        nebulaSize = config.percent("nebula_size", 1.0, 0.5, 2.0, ChangeTier.LIVE, "Nebula size",
                "How much of the sky a nebula covers: 100% is 18 to 72 degrees across, most about 34.");
        nebulaCount = config.slider("nebula_count", 3, 1, 3, 1, ChangeTier.LIVE, "Nebula count",
                "The most nebulae on one night: a second shows on about 30% of nebula nights, a third on 10%.");
        config.cost("video memory only, while a nebula shows: about 21 MB for MEDIUM and HIGH, 5 MB for LOW.");
        nebulaDetail = config.choice("nebula_detail", com.solarbiscuit.atmosphera.atmosphera.sky.NebulaImages.Detail.HIGH,
                ChangeTier.LIVE, "Nebula detail",
                "The resolution a nebula's image is kept at.",
                "1024 pixels.", "2048 pixels, the images' own size.",
                "as MEDIUM, and a resource pack's larger image is kept up to 4096.");
        bloodMoon = config.toggle("blood_moon", true, ChangeTier.LIVE, "Blood moon",
                "On a rare full-moon night the moon passes through the Earth's shadow and turns copper red (Atmosphera's "
                        + "moon, the resource pack's, vanilla's and skybox moons alike).");
        bloodMoonChance = config.percent("blood_moon_chance", 0.01, 0.0, 1.0, ChangeTier.LIVE, "Blood moon chance",
                "The share of full-moon nights with a lunar eclipse.");
        forceEvents = config.stringList("force", java.util.List.of(), ChangeTier.LIVE, "Forced sky events",
                "Effects to show whatever the day's luck says, by the names of /atmosphera skyeffect: for example "
                        + "[\"aurora\", \"nebula:3\"] (the third nebula image), or \"-rainbow\" to keep one off. Like the command, "
                        + "but kept across sessions; the command wins while it is used.");
        config.register();
    }
}
