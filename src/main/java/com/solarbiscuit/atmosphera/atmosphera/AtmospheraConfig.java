package com.solarbiscuit.atmosphera.atmosphera;

import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosOption;
import com.solarbiscuit.atmosphera.lib.options.ChangeTier;

/** {@code config/Atmosphera/atmosphera-client.toml} and the "Atmosphera" Video Settings page. */
public final class AtmospheraConfig {
    /**
     * Cost tier of the cloud march (0.17.0 "Billow": LOW is the HIGH of 0.16 and earlier). 0.17.1 "Billow II": every
     * tier has LOW's look; MEDIUM and HIGH are LOW scaled up, about 4x and 8x its march work (pixels x steps):
     * MEDIUM marches every pixel (4x the pixels of LOW's half resolution), HIGH every pixel with twice the steps. The
     * 0.17.0 MEDIUM/HIGH (32/48 steps, 6/8 light samples, a look of their own) are in
     * {@code Atmosphera/archive/0.17.0-cloud-styles-and-billow-look}.
     * Divisor: the march runs at 1/divisor of the screen's width and height, and at most at {@code capLines} lines (the
     * divisor grows on taller screens: at 4K, LOW marches 1/3 and MEDIUM and HIGH 1/2). The light march keeps 4 steps
     * on every tier, about 190 blocks into the deck (see {@code CloudGlsl.atmosphera_lightGrowth}).
     */
    public enum Quality {
        /** Half resolution, 18 steps, 4 light samples: the 0.16 HIGH (default). */
        LOW(2, 720, 18, 4, 6, 6, 512, 6, true, true),
        /** Full resolution (up to 1440 lines), 18 steps, 4 light samples: LOW at 4x the pixels. */
        MEDIUM(1, 1440, 18, 4, 6, 6, 512, 6, true, true),
        /** Full resolution (up to 1440 lines), 36 steps, 4 light samples: MEDIUM with twice the steps (8x LOW). */
        HIGH(1, 1440, 36, 4, 12, 6, 512, 6, true, true);

        public final int divisor;
        public final int capLines;
        public final int steps;
        public final int lightSteps;
        /** Base steps through the volumetric altocumulus (more on long paths). */
        public final int altoSteps;
        /** Steps of the cloud shadow map along the sun. */
        public final int shadowSteps;
        public final int shadowResolution;
        /** Steps of the cloud map for the sky view (reflections). */
        public final int mapSteps;
        public final boolean detail;
        public final boolean temporal;

        Quality(int divisor, int capLines, int steps, int lightSteps, int altoSteps, int shadowSteps,
                int shadowResolution, int mapSteps, boolean detail, boolean temporal) {
            this.divisor = divisor;
            this.capLines = capLines;
            this.steps = steps;
            this.lightSteps = lightSteps;
            this.altoSteps = altoSteps;
            this.shadowSteps = shadowSteps;
            this.shadowResolution = shadowResolution;
            this.mapSteps = mapSteps;
            this.detail = detail;
            this.temporal = temporal;
        }
    }

    public static AtmosConfig.FeatureSwitch clouds;
    public static AtmosOption<Quality> quality;
    public static AtmosOption<Double> coverage;
    public static AtmosOption<Double> stratusAmount;
    public static AtmosOption<Double> altocumulusAmount;
    public static AtmosOption<Double> cirrusAmount;
    public static AtmosOption<Double> density;
    public static AtmosOption<Integer> lowBase;
    public static AtmosOption<Integer> lowThickness;
    /** 0.17.2 (AR-11): heaped cumulus on or off (sheets, rain decks and storm clouds stay). */
    public static AtmosOption<Boolean> lowDeck;
    /** 0.17.7 (AR-16): a switch for every cloud type. */
    public static AtmosOption<Boolean> stratocumulus;
    public static AtmosOption<Boolean> stratus;
    public static AtmosOption<Boolean> nimbostratus;
    public static AtmosOption<Boolean> cumulonimbus;
    public static AtmosOption<Boolean> cirrocumulus;
    public static AtmosOption<Boolean> midDeck;
    public static AtmosOption<Integer> midHeight;
    public static AtmosOption<Boolean> highDeck;
    public static AtmosOption<Integer> highHeight;
    public static AtmosOption<Double> drift;
    public static AtmosOption<Double> shear;
    public static AtmosOption<Boolean> weather;
    public static AtmosOption<Integer> farDistance;
    public static AtmosOption<Integer> curvature;
    public static AtmosOption<Double> brightness;
    public static AtmosOption<String> tint;
    public static AtmosOption<Boolean> levelCloudColor;
    public static AtmosOption<Boolean> followVanilla;
    public static AtmosOption<Boolean> dhCloudOverride;
    public static AtmosOption<Boolean> lodDepth;
    public static AtmosOption<Integer> debug;
    public static AtmosConfig.FeatureSwitch shadows;
    public static AtmosOption<Boolean> lodCloudShadows;
    public static AtmosOption<Boolean> marchNear;
    public static AtmosOption<Boolean> marchThirdOctave;
    public static AtmosOption<Boolean> altoVolume;
    /** 0.17.8 (AR-15): MEDIUM and HIGH march one pixel in four each frame and rebuild the rest from earlier frames. */
    public static AtmosOption<Boolean> quarterMarch;
    public static AtmosOption<Boolean> stormShapes;
    public static AtmosOption<Boolean> rainShafts;
    public static AtmosOption<Boolean> lightning;
    public static AtmosOption<Boolean> regional;
    public static AtmosConfig.FeatureSwitch air;
    public static AtmosOption<Double> biomeFog;
    public static AtmosOption<Double> haze;
    public static AtmosOption<Boolean> weatherFog;
    public static AtmosOption<Boolean> morningMist;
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
    public static AtmosOption<Integer> qualityScale;
    public static AtmosOption<Integer> skyBrightnessScale;
    /** 0.13.0 "Cloud life". */
    public static AtmosOption<Double> lifeSpeed;
    public static AtmosOption<Double> cirrocumulusAmount;
    public static AtmosOption<Boolean> forecast;
    /** 0.16.0 "Living sky": clouds from Stratos's synoptic field when the server sends one. */
    public static AtmosOption<Boolean> fieldClouds;
    public static AtmosOption<Boolean> towersOutsideThunder;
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
    public static AtmosOption<Boolean> mammatus;
    public static AtmosOption<java.util.List<? extends String>> forceEvents;

    private AtmospheraConfig() {
    }

    static void register() {
        AtmosConfig config = AtmosConfig.create(Atmosphera.MOD_ID, "Atmosphera");
        config.section("clouds", "Clouds", "Clouds: weather-driven decks of volumetric cumulus, sheets and towers, with altocumulus "
                + "and cirrus above.");
        clouds = config.featureSwitch("enabled", true, "Atmosphera clouds",
                "Replaces vanilla's clouds with Atmosphera's. Off under a shaderpack (it draws its own) and under "
                        + "Fabulous graphics.");
        quality = config.choice("quality", Quality.LOW, ChangeTier.LIVE, "Cloud quality",
                "LOW: volumetric clouds at half the resolution, smoothed over frames (the HIGH of 0.16 and earlier). "
                        + "MEDIUM: the same clouds at full resolution, sharper, about one and a half times LOW's cost. HIGH: full "
                        + "resolution with twice the steps, about twice LOW's cost.");
        config.fileOnly(true);
        qualityScale = config.slider("quality_scale", 2, 1, 2, 1, ChangeTier.LIVE, "Cloud quality scale",
                "Atmosphera 0.17.0 moved the cloud quality tiers up (LOW is the old HIGH); 2 marks this file as "
                        + "converted. Leave it as it is.");
        config.fileOnly(false);
        coverage = config.percent("coverage", 0.5, 0.0, 1.0, ChangeTier.LIVE, "Cumulus amount",
                "How much of the sky the low heaped clouds cover in clear weather: 50% gives scattered fair-weather "
                        + "cumulus, 100% an unbroken layer. Rain and storms add more.");
        stratusAmount = config.percent("stratus_amount", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Stratus amount",
                "How much of the low cloud is flat sheets (stratus) rather than heaps: 0% none in fair weather, 100% "
                        + "the default (some in cold biomes), 200% grey layers on most days. Rain is stratus anyway.");
        altocumulusAmount = config.percent("altocumulus_amount", 1.0, 0.0, 2.0, ChangeTier.LIVE,
                "Altocumulus amount", "How much of the sky the middle layer of rippled cloud covers.");
        cirrusAmount = config.percent("cirrus_amount", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Cirrus amount",
                "How much of the sky the high, wispy ice clouds cover.");
        cirrocumulusAmount = config.percent("cirrocumulus_amount", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Cirrocumulus amount",
                "High rippled fields of tiny cloudlets (a mackerel sky), most often as cirrus thickens before rain.");
        lifeSpeed = config.percent("life_speed", 1.0, 0.0, 4.0, ChangeTier.LIVE, "Cloud life speed",
                "Clouds slowly swell and thin as they drift: about 10 minutes growing and 10 fading at 100% (400%: a "
                        + "time-lapse). 0% keeps every cloud as it is.");
        forecast = config.toggle("forecast", true, ChangeTier.LIVE, "Clouds follow the forecast",
                "With Stratos on the server, the sky builds towards the coming weather: cirrus and a mackerel sky, then a "
                        + "lowering grey deck before rain, towering cumulonimbus before a storm; after rain the deck breaks up.");
        fieldClouds = config.toggle("field_clouds", true, ChangeTier.LIVE, "Clouds from the weather field",
                "With Stratos on the server, the clouds come from its weather field: they drift, grow, split and turn "
                        + "into other kinds with the weather, and every player sees the same clouds. Off: the clouds of "
                        + "earlier versions.");
        towersOutsideThunder = config.toggle("towers_outside_thunder", true, ChangeTier.LIVE, "Towers before storms",
                "Cumulonimbus towers and anvils grow while a storm is coming, not only once it thunders.");
        density = config.percent("density", 0.7, 0.2, 2.0, ChangeTier.LIVE, "Cloud thickness",
                "How opaque the clouds are (70% by default).");
        weather = config.toggle("follow_weather", true, ChangeTier.LIVE, "Clouds follow the weather",
                "Rain turns the sky into a low grey sheet, thunder builds towering storm clouds, dry biomes have fewer "
                        + "clouds and cold ones flatter ones. Off: always fair-weather clouds.");

        config.section("decks", "Cloud layers", "Cloud decks: heights and motion.");
        lowDeck = config.toggle("low_deck", true, ChangeTier.LIVE, "Cumulus",
                "Heaped low clouds, from fair-weather cumulus to towering ones. Off: none, but rain decks, stratus and "
                        + "storm clouds still form with the weather.");
        // 0.17.7 (AR-16): a switch for every cloud type.
        stratocumulus = config.toggle("stratocumulus", true, ChangeTier.LIVE, "Stratocumulus",
                "Broad, flat-topped low clouds in rolls, most after rain and in cold biomes. Off: those skies keep "
                        + "heaped cumulus instead.");
        stratus = config.toggle("stratus", true, ChangeTier.LIVE, "Stratus",
                "Grey low sheets in dry weather (cold biomes, and more with the Stratus amount). Off: no sheets "
                        + "outside rain.");
        nimbostratus = config.toggle("nimbostratus", true, ChangeTier.LIVE, "Nimbostratus",
                "The thick grey rain deck that closes the sky while it rains. Off: rain falls from whatever other "
                        + "clouds are on, darkened, with no grey deck.");
        cumulonimbus = config.toggle("cumulonimbus", true, ChangeTier.LIVE, "Cumulonimbus",
                "Towering storm clouds with anvils, in thunder and before storms, and the shelf cloud ahead of them. "
                        + "Off: storms bring rain and lightning without towers.");
        lowBase = config.slider("low_base", 200, 120, 400, 5, ChangeTier.LIVE, "Low cloud base",
                "World height of the base of the low clouds (vanilla clouds are at 192).");
        lowThickness = config.slider("low_thickness", 260, 40, 600, 10, ChangeTier.LIVE, "Low cloud depth",
                "How tall the low clouds can grow (in blocks). Storm towers use all of it.");
        midDeck = config.toggle("mid_deck", true, ChangeTier.LIVE, "Altocumulus",
                "A thin middle layer of rippled cloud above the low clouds.");
        midHeight = config.slider("mid_height", 650, 300, 1200, 10, ChangeTier.LIVE, "Altocumulus height",
                "World height of the middle layer.");
        highDeck = config.toggle("high_deck", true, ChangeTier.LIVE, "Cirrus",
                "High, wispy ice clouds, sheared by the faster wind aloft.");
        cirrocumulus = config.toggle("cirrocumulus", true, ChangeTier.LIVE, "Cirrocumulus",
                "High rippled fields of tiny cloudlets (a mackerel sky), most often as cirrus thickens before rain. "
                        + "Separate from Cirrus since 0.17.7.");
        highHeight = config.slider("high_height", 1100, 600, 2400, 20, ChangeTier.LIVE, "Cirrus height",
                "World height of the cirrus.");
        drift = config.percent("drift", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Drift speed",
                "How fast clouds move with the wind (100% = a few blocks a second in a breeze).");
        shear = config.percent("shear", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Wind shear",
                "High clouds move faster and turn away from the surface wind, as the wind does aloft.");

        config.section("view", "View and shadows", "Distance and look.");
        farDistance = config.slider("far_distance", 6000, 1000, 16000, 250, ChangeTier.LIVE, "Cloud distance",
                "How far clouds are drawn (blocks). Distant clouds cost little; Distant Horizons and Voxy terrain "
                        + "still covers them correctly.");
        curvature = config.slider("planet_radius", 50000, 0, 200000, 5000, ChangeTier.LIVE, "Horizon curvature",
                "Radius of the pretend planet (blocks) that makes distant clouds sink to the horizon. 0 = flat.");
        brightness = config.percent("brightness", 1.0, 0.25, 2.0, ChangeTier.LIVE, "Cloud brightness",
                "Scales the light on the clouds.");
        tint = config.color("tint", "#FFFFFF", ChangeTier.LIVE, "Cloud tint",
                "Multiplies the clouds' colour (TOML only).");
        levelCloudColor = config.toggle("use_level_cloud_color", true, ChangeTier.LIVE, "Biome cloud colour",
                "Take the hue of the game's cloud colour, so mods that tint clouds per biome (Atmospherics) still work.");
        followVanilla = config.toggle("follow_vanilla_cloud_option", false, ChangeTier.LIVE,
                "Follow vanilla cloud setting",
                "On: Atmosphera clouds show only while vanilla's Clouds option is not OFF. Off: they always show.");
        // 0.16.5: Distant Horizons draws its own cloud layer over Atmosphera's (lib 0.13.8 LodHostClouds)
        dhCloudOverride = config.toggle("dh_cloud_override", true, ChangeTier.LIVE, "Hide Distant Horizons' clouds",
                "While Atmosphera's clouds show, Distant Horizons' own clouds are hidden, and they come back when "
                        + "Atmosphera's are off. Off: both draw. Distant Horizons' cloud setting is never changed.");
        // 0.16.2: was distant_horizons_depth (renamed in the file by Atmosphera.renameLodDepth).
        lodDepth = config.toggle("lod_depth", true, ChangeTier.LIVE, "LOD terrain depth",
                "Clouds and haze stop at LOD terrain that is not in the game's depth (Distant Horizons). NeoVoxy's LODs are always in it.");
        config.groupAtEnd("advanced", "Advanced");
        debug = config.slider("debug", 0, 0, 3, 1, ChangeTier.LIVE, "Debug view",
                "0 off, 1 transmittance, 2 march limit, 3 coverage. For testing.");
        config.section("shade", "View and shadows", "Cloud shadows (0.2.0).");
        config.group("view", "View and shadows");
        shadows = config.featureSwitch("shadows", true, "Cloud shadows",
                "Clouds shade the ground, water and distant terrain, and light pours through their gaps (with Lumis: "
                        + "on terrain, LODs, entities and in the light shafts).");
        // 0.16.4: cloud shadows on LOD terrain without Lumis (lib 0.13.0's LOD cloud shade)
        lodCloudShadows = config.toggle("lod_cloud_shadows", true, ChangeTier.LIVE, "Cloud shadows on LODs",
                "Clouds shade distant LOD terrain (NeoVoxy or Distant Horizons) too, without a lighting mod. With "
                        + "Lumis's LOD sun shading on, Lumis draws these shadows instead (never twice).");

        config.section("storm", "Storm clouds", "Storms and regions (0.5.0 \"Storm\"). All on by default (TOML only from 0.6.4 to 0.11.0).");
        stormShapes = config.toggle("storm_shapes", true, ChangeTier.LIVE, "Storm clouds",
                "In thunder, towers spread into anvils with mammatus pouches beneath, and a dark shelf cloud runs ahead "
                        + "of each storm.");
        rainShafts = config.toggle("rain_shafts", true, ChangeTier.LIVE, "Rain shafts",
                "Grey curtains of rain under raining clouds, slanted by the wind; light rain fades out before the "
                        + "ground. Seen from afar before the rain arrives.");
        lightning = config.toggle("lightning", true, ChangeTier.LIVE, "Lightning in clouds",
                "Flashes light storm clouds from within (the same flashes for every player on a server).");
        regional = config.toggle("regional", true, ChangeTier.LIVE, "Regional clouds",
                "Clouds follow the biomes around you, not only your own: fewer over deserts, flatter over snow. "
                        + "Hills and mountains facing the wind gather cloud; their lee sides clear.");

        mammatus = config.toggle("mammatus", true, ChangeTier.LIVE, "Mammatus",
                "Pouches hanging under the anvil and the base of a storm deck, in thunder and for a while after it.");

        config.section("air", "Air and fog", "The air (0.6.0 \"Air\"): biome fog, weather fog, dawn mist and distant haze. All on by default; "
                + "while Atmospherics is installed it keeps the fog unless the overlap option below is off.");
        air = config.featureSwitch("enabled", true, "Atmosphera air",
                "Fog coloured and thickened by the biomes around you (green-grey swamps, dusty deserts, cool taiga, "
                        + "blue sea air), drawn in by rain, with mist at dawn, and a haze over distant terrain and LODs.");
        biomeFog = config.percent("biome_fog", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Biome fog",
                "How strongly biomes colour and thicken the fog. 0% leaves the game's fog.");
        haze = config.percent("haze", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Distant haze",
                "How hazy far terrain and LODs look. 0% turns the haze off.");
        weatherFog = config.toggle("weather_fog", true, ChangeTier.LIVE, "Weather fog",
                "Rain and storms draw the fog in and grey it.");
        morningMist = config.toggle("morning_mist", true, ChangeTier.LIVE, "Dawn mist",
                "Mist low over water and wet ground around sunrise, lifting as the sun climbs.");

        config.section("march", "Advanced", "Cloud march tuning (0.2.0). Each item is measured on its own before it becomes a default.");
        config.groupAtEnd("advanced", "Advanced");
        marchNear = config.toggle("near_disparity", false, ChangeTier.LIVE, "Near steps in 1/distance",
                "With the camera in or just under the clouds, space the near steps evenly in 1/distance, so the first "
                        + "ones are close to the camera.");
        marchThirdOctave = config.toggle("third_octave", false, ChangeTier.LIVE, "Third scattering octave",
                "A softer third light-scattering term that lifts deep cloud cores out of grey.");
        altoVolume = config.toggle("alto_volume", true, ChangeTier.LIVE, "Volumetric altocumulus",
                "The altocumulus is a thin volume with rounded tops and shaded bases, lit like the low clouds. Off: "
                        + "the flat layer of 0.7 and earlier (the blocky style always uses it).");
        quarterMarch = config.toggle("quarter_march", true, ChangeTier.LIVE, "Quarter march (MEDIUM, HIGH)",
                "MEDIUM and HIGH march one pixel in four each frame, a different one each time, and rebuild the rest "
                        + "from the frames before: less than half of their cloud cost for nearly the same picture. Off: "
                        + "every pixel every frame (a little sharper in motion).");

        config.section("sky", "Sky", "The sky (0.3.0 \"Firmament\"): a physically based atmosphere, sun, moon and stars. Every sky "
                + "feature is on by default and has its own switch; chance events are seeded by the day, so every player "
                + "on a server sees the same ones.");
        sky = config.featureSwitch("enabled", true, "Atmosphera sky",
                "Replaces vanilla's sky with Atmosphera's: blue overhead, hazy at the horizon, true sunsets and twilight, "
                        + "the Earth's shadow, a starry night. Off under a shaderpack (it draws its own).");
        skyBrightness = config.percent("brightness", 1.0, 0.25, 4.0, ChangeTier.LIVE, "Sky brightness",
                "Exposure of the daylight sky. (0.12.1: 100% is what about 44% was before; saved settings were "
                        + "rescaled to keep their look.)");
        config.fileOnly(true);
        skyBrightnessScale = config.slider("brightness_scale", 2, 1, 2, 1, ChangeTier.LIVE, "Sky brightness scale",
                "Atmosphera 0.12.1 changed what the sky brightness means; 2 marks this file as converted. Leave it as it is.");
        config.fileOnly(false);
        skySaturation = config.percent("saturation", 1.0, 0.0, 1.5, ChangeTier.LIVE, "Sky saturation",
                "How colourful the sky is. 0% is grey.");
        horizonBlend = config.slider("horizon_blend", 6, 0, 20, 1, ChangeTier.LIVE, "Horizon haze",
                "How far above the horizon (degrees) the sky fades into the fog colour, so distant terrain meets the "
                        + "sky without a seam (biome fog from Atmospherics comes through).");
        packSunMoon = config.toggle("pack_sun_moon", true, ChangeTier.LIVE, "Resource pack sun and moon",
                "Use the resource pack's sun and moon textures instead of Atmosphera's own sun and moon.");
        sunSize = config.percent("sun_size", 1.0, 0.25, 4.0, ChangeTier.LIVE, "Sun size",
                "100% is a disc 1.5 degrees across (the real sun is half that; vanilla's is far larger).");
        moonSize = config.percent("moon_size", 1.0, 0.25, 4.0, ChangeTier.LIVE, "Moon size",
                "100% is a disc 2.3 degrees across.");
        moonDetail = config.choice("moon_detail", com.solarbiscuit.atmosphera.atmosphera.sky.MoonMap.Detail.HIGH, ChangeTier.LIVE,
                "Moon detail", "Size of the moon's surface map (NASA's Lunar Reconnaissance Orbiter photos of the near side), "
                        + "for Atmosphera's own moon: HIGH 4096 (about 22 MB of video memory, sharp when zoomed in), MEDIUM "
                        + "2048, LOW 1024. Not used while the resource pack's moon is on.");
        config.group("night_sky", "Stars and night sky");
        stars = config.percent("stars", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Star brightness", "Brightness of the stars.");
        twinkle = config.percent("twinkle", 0.4, 0.0, 1.0, ChangeTier.LIVE, "Star twinkle",
                "How much the stars twinkle: most near the horizon, less for the brightest (40% by default).");
        twinkleSpeed = config.percent("twinkle_speed", 0.5, 0.1, 2.0, ChangeTier.LIVE, "Twinkle speed",
                "How fast the stars twinkle (50%: a slow shimmer).");
        starAmount = config.percent("star_amount", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Star amount",
                "How many stars there are. 100% is a clear country sky, 300% a mountain-top sky; 0% hides them. "
                        + "(0.12.0: 100% is what 30% was before.)");
        config.fileOnly(true);
        starScale = config.slider("star_scale", 2, 1, 2, 1, ChangeTier.LIVE, "Star amount scale",
                "Atmosphera 0.12.0 changed what the star amount means; 2 marks this file as converted. Leave it as it is.");
        config.fileOnly(false);
        nightStyles = config.toggle("night_styles", true, ChangeTier.LIVE, "Night sky styles",
                "Each night sky has a style from real photographs: violet, blue, teal or ember skies, most with the Milky "
                        + "Way, standing still in the sky while the stars turn. A style lasts 14 to 28 nights (about 21), the same for "
                        + "everyone on a server. Off: the plain procedural night sky.");
        nightStyle = config.choice("night_style", com.solarbiscuit.atmosphera.atmosphera.sky.NightSky.Style.AUTO,
                ChangeTier.LIVE, "Night sky style", "AUTO changes the style every few weeks; or keep one (CLASSIC: the "
                        + "procedural night sky).");
        nightStrength = config.percent("night_strength", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Night sky photo strength",
                "How bright the photograph's sky is.");
        nightDetail = config.choice("night_detail", com.solarbiscuit.atmosphera.atmosphera.sky.NightSky.Detail.ULTRA,
                ChangeTier.LIVE, "Night sky detail", "Size of the night sky photograph: ULTRA up to 6144 (the photo's "
                        + "own size, up to about 90 MB of video memory), HIGH 4096 (about 60 MB), MEDIUM 2048 (15 MB), "
                        + "LOW 1024.");
        milkyWay = config.percent("milky_way", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Milky Way",
                "Brightness of the faint band of the galaxy.");
        airglow = config.percent("airglow", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Airglow",
                "The faint green and amber glow low in a dark night sky.");

        config.section("events", "Sky events", "Sky events (0.7.0 \"Optics\", 0.8.0 \"Night\", 0.9.0 \"Omens\"): the sky's occasional sights. "
                + "Which days and nights have them is a hash of the in-game day, so every player on a server sees the same "
                + "ones. /atmosphera skyeffect <name> on|off|auto shows one at will.");
        events = config.toggle("enabled", true, ChangeTier.LIVE, "Sky events",
                "Halos and sun dogs, rainbows, light pillars, auroras, noctilucent clouds, meteors, nebulae and the blood "
                        + "moon appear now and then. Off: none of them (the command still lists them).");
        config.headerSwitch(events);
        eventFrequency = config.percent("frequency", 1.0, 0.0, 3.0, ChangeTier.LIVE, "Sky event frequency",
                "How often the chance events come, as a multiple of each one's own chance. 100% keeps them rare.");
        config.subheading("day", "Day");
        halo = config.toggle("halo", true, ChangeTier.LIVE, "Halo",
                "A faint ring about 19 degrees round the sun on some days with cirrus.");
        sunDogs = config.toggle("sun_dogs", true, ChangeTier.LIVE, "Sun dogs",
                "Bright spots left and right of a low sun, on rare days (about 1 in 100) with cirrus.");
        circumzenithalArc = config.toggle("circumzenithal_arc", true, ChangeTier.LIVE, "Circumzenithal arc",
                "A short rainbow-coloured arc high overhead, with the sun 5 to 31 degrees up, on a few days with cirrus.");
        greenFlash = config.toggle("green_flash", true, ChangeTier.LIVE, "Green flash",
                "The last sliver of the setting or rising sun flashes green, at about one sunset in ten.");
        rainbow = config.toggle("rainbow", true, ChangeTier.LIVE, "Rainbow",
                "A rainbow opposite a low sun when a shower ends (and a pale moonbow by a bright moon), now and then.");
        rainbowChance = config.percent("rainbow_chance", 0.025, 0.0, 1.0, ChangeTier.LIVE, "Rainbow chance",
                "The chance that a shower's end leaves a rainbow (0.025 = 2.5%).");
        fogbow = config.toggle("fogbow", true, ChangeTier.LIVE, "Fogbow",
                "A broad white bow opposite a low sun in dawn mist, on a few mornings.");
        lightPillars = config.toggle("light_pillars", true, ChangeTier.LIVE, "Light pillars",
                "Columns of light over distant lights on cold, clear nights in snowy biomes, and over a sun at the "
                        + "horizon there.");
        lightPillarChance = config.percent("light_pillar_chance", 0.10, 0.0, 1.0, ChangeTier.LIVE, "Light pillar chance",
                "The share of nights with light pillars in snowy biomes (0.10 = one night in ten).");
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
                "Aurora Australis chance", "The share of dark nights in icy biomes with the southern aurora (0.04 = one in 25).");
        noctilucent = config.toggle("noctilucent", true, ChangeTier.LIVE, "Noctilucent clouds",
                "Rippled blue-white clouds low over the horizon in deep twilight, on some evenings and mornings in "
                        + "snowy biomes.");
        noctilucentChance = config.percent("noctilucent_chance", 0.08, 0.0, 1.0, ChangeTier.LIVE,
                "Noctilucent cloud chance", "The share of twilights with noctilucent clouds in snowy biomes (0.08 = 8%).");
        zodiacalLight = config.toggle("zodiacal_light", true, ChangeTier.LIVE, "Zodiacal light",
                "A faint cone of light along the sun's path, on about one dark, clear night in four.");
        meteors = config.toggle("meteors", true, ChangeTier.LIVE, "Meteors",
                "A shooting star now and then on dark nights, and a meteor shower on a few nights.");
        nebula = config.toggle("nebula", true, ChangeTier.LIVE, "Nebulae",
                "On some clear nights a nebula shows among the stars: a real telescope image (Hubble and Webb), a "
                        + "different one and in a different place each time. Resource packs can add their own.");
        nebulaChance = config.percent("nebula_chance", 0.20, 0.0, 1.0, ChangeTier.LIVE, "Nebula chance",
                "The share of clear nights with a nebula (0.20 = one night in five).");
        nebulaBrightness = config.percent("nebula_brightness", 1.0, 0.0, 2.0, ChangeTier.LIVE, "Nebula brightness",
                "100% is vivid, like a long-exposure photograph; about 25% is what the eye would see.");
        nebulaSize = config.percent("nebula_size", 1.0, 0.5, 2.0, ChangeTier.LIVE, "Nebula size",
                "How much of the sky a nebula covers: 100% is 18 to 72 degrees across, most about 34.");
        nebulaCount = config.slider("nebula_count", 3, 1, 3, 1, ChangeTier.LIVE, "Nebula count",
                "The most nebulae on one night: a second shows on about 30% of nebula nights, a third on 10%.");
        nebulaDetail = config.choice("nebula_detail", com.solarbiscuit.atmosphera.atmosphera.sky.NebulaImages.Detail.HIGH,
                ChangeTier.LIVE, "Nebula detail",
                "The resolution the image is kept at. High: the full image (up to 4096 pixels, about 85 MB of video "
                        + "memory while a nebula shows), sharp under a zoom. Medium: 2048 (21 MB). Low: 1024 (5 MB).");
        bloodMoon = config.toggle("blood_moon", true, ChangeTier.LIVE, "Blood moon",
                "On a rare full-moon night the moon passes through the Earth's shadow and turns copper red (Atmosphera's "
                        + "moon, the resource pack's, vanilla's and skybox moons alike).");
        bloodMoonChance = config.percent("blood_moon_chance", 0.01, 0.0, 1.0, ChangeTier.LIVE, "Blood moon chance",
                "The share of full-moon nights with a lunar eclipse (0.01 = 1%).");
        forceEvents = config.stringList("force", java.util.List.of(), ChangeTier.LIVE, "Forced sky events",
                "Effects to show whatever the day's luck says, by the names of /atmosphera skyeffect: for example "
                        + "[\"aurora\", \"nebula:3\"] (the third nebula image), or \"-rainbow\" to keep one off. Like the command, "
                        + "but kept across sessions; the command wins while it is used.");
        config.register();
    }
}
