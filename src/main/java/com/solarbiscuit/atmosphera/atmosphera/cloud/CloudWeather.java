package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.approach;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;

import com.solarbiscuit.atmosphera.lib.wind.AtmosClock;
import com.solarbiscuit.atmosphera.lib.wind.Wind;
import com.solarbiscuit.atmosphera.lib.wind.WindVector;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.biome.Biome;

/**
 * The CPU side of the clouds, once per frame on the render thread with no allocation: weather and the camera's biome
 * smoothed into deck parameters (coverage, base, thickness, cloud-type weights), and the drift of each deck with the
 * shared wind ({@link Wind#global}, Gale's when installed).
 * <p>
 * The noise fields are the same on every client (fixed seed, world coordinates). The drift is integrated from the wind
 * on each client, like Gale's gust patches, so two players see the same kinds of clouds but not always the same cloud
 * at the same place.
 */
public final class CloudWeather {
    /** Low deck drift (blocks), unwrapped; the pass takes the fraction per noise tile in double precision. */
    static double lowX;
    static double lowZ;
    static double highX;
    static double highZ;
    /** 0.10.0: the shape noise's own drift (clouds form and dissolve instead of sliding as one rigid field). */
    static double evoX;
    static double evoZ;

    /** Smoothed inputs. */
    static float rain;
    static float thunder;
    /**
     * 0.6.4: how heavy the weather is for the clouds, sky and fog, 0..1 ({@link #wetness}). Vanilla rain always reaches
     * level 1, so the level alone made every shower as dark as a downpour.
     */
    static float wet;
    /**
     * How heavy ordinary rain is, 0..1: 0.8 is steady rain, with an overcast, mid-grey deck. 1 is the downpour look
     * every rain had before 0.6.4. (0.65, the first value, measured nearly as bright as a clear sky: 172/255 against
     * 97/255 at 1.) A weather mod (Stratos) will set it per spell.
     */
    private static volatile float rainIntensity = 0.8f;
    private static float dryness;
    private static float coldness;
    private static float targetDry;
    private static float targetCold;
    /** 0.16.8 (PF-X-5): the next biome sample (System.nanoTime); was every 30 frames, so it grew with FPS. */
    private static long nextBiomeSample;

    /** Outputs for the pass. */
    static float coverage;
    static float base;
    static float thickness;
    /** 0 cumulus, 1 flat sheet (stratus/stratocumulus/nimbostratus). */
    static float stratiform;
    /** 0..1 storm towers (cumulonimbus) in thunder. */
    static float towers;
    /** 0.13.0: towers including those a coming storm grows (deck height, cloud tops). */
    static float deckTowers;
    static float darken;
    /** 0.16.7 (AR-3): 1 at night (sun 14 degrees or more below the horizon), 0 by day, eased over dusk. */
    static float night;
    /** 0.16.7 (AR-3): the most a rain deck covers at night, under the shader's closed sheet (from 0.9). */
    private static final float NIGHT_DECK_CAP = 0.86f;
    /** 0.8.0: mammatus under the storm deck, 0..1: with the thunder, and fading over about 3 minutes after it. */
    static float mammatus;
    static float midCover;
    static float highCover;
    static float hazeDistance;
    /** 0.13.0 "Cloud life": share of the heaped deck that is stratocumulus (flat rolls), 0..1. */
    static float scShare;
    /** 0.13.0: convective potential, 0..1: cumulus towering into congestus and cumulonimbus (with anvils). */
    static float conv;
    /** 0.13.0: cirrocumulus cover, 0..1. */
    static float ccCover;
    /** 0.13.0: how far a forecast rain has built the sky (0 none, 1 rain now), eased. */
    static float pre;
    private static float postRain;
    private static float sinceRain = 1e4f;
    private static float warmth;
    /** 0.13.0: a forecast faked by /atmosphera clouds forecast (client only, for testing): game time and kind. */
    private static long fakeAt = -1L;
    private static com.solarbiscuit.atmosphera.lib.world.Weather.Type fakeKind;
    /** 0.13.0: a frozen life phase (0..1) from /atmosphera clouds life, or -1 to run. */
    static float lifeFreeze = -1f;

    /** 0.5.0: the surface wind's direction (unit, xz) for anvils, shelf clouds, rain shafts and orographic lift. */
    static float windX = 1f;
    static float windZ;
    /** 0.16.0: the steering wind's speed (blocks a second) as the field's server integrates it (no drift slider). */
    static float steerSpeed = 1.5f;

    /**
     * 0.16.0 "Living sky": the drift integrals of the synoptic field, from the latest snapshot and extrapolated on the
     * client with the server's own formula ({@code FieldCore.beginCycle} in Stratos) since it arrived. While a field
     * is shown the drift above is pulled towards these (time constant {@link #PULL_SECONDS}), so every player's clouds
     * line up and the switch of drift source never jumps.
     */
    private static volatile com.solarbiscuit.atmosphera.lib.world.CloudField.Snapshot pendingField;
    private static boolean extValid;
    private static double extLowX, extLowZ, extHighX, extHighZ, extEvoX, extEvoZ;
    /** Seconds the clouds have been drawn in this level (a field arriving within the first 2 s is taken at once). */
    private static float levelSeconds;
    private static final double PULL_SECONDS = 1.0;
    /** The largest correction of the extrapolated drift at a keyframe (blocks), for the once-a-minute log. */
    private static double maxCorrection;
    private static int corrections;
    private static float correctionSeconds;
    /** The field's high deck turn and speed-up (Stratos's {@code FieldTuning.SHEAR} = 1). */
    private static final double FIELD_COS = Math.cos(Math.toRadians(35.0));
    private static final double FIELD_SIN = Math.sin(Math.toRadians(35.0));

    /** The cirrus deck's cover now, 0..1 (halos and sun dogs form in it). Valid while the clouds are drawn. */
    public static float cirrusCover() {
        return highCover;
    }

    static float dryness() {
        return Math.max(0f, dryness);
    }

    static float coldness() {
        return Math.max(0f, coldness);
    }

    /** Sets how heavy rain is, 0 (drizzle) to 1 (downpour); see {@link #wetness}. Any thread. */
    public static void rainIntensity(float intensity) {
        rainIntensity = clamp01(intensity);
    }

    /**
     * The weather's weight for darkening and thickening, from the game's rain and thunder levels: the rain level times
     * the rain's intensity, with thunder raising it to a full downpour. Shared by the clouds, the sky, the fog and the
     * haze so they agree.
     */
    public static float wetness(float rainLevel, float thunderLevel) {
        float intensity = rainIntensity;
        return clamp01(rainLevel) * clamp01(intensity + (1f - intensity) * clamp01(thunderLevel));
    }

    /** 0.12.0: the weather kind's shift, -1 (drizzle, light rain) .. 1 (heavy rain, storm), eased. */
    public static float kind;
    private static final WindVector WIND = new WindVector();
    private static final com.solarbiscuit.atmosphera.lib.world.Weather.Sample WEATHER =
            new com.solarbiscuit.atmosphera.lib.world.Weather.Sample();
    private static ClientLevel lastLevel;

    private CloudWeather() {
    }

    /** 0.14.1: the client left a level; drop it (it kept the old world in memory at the title screen). */
    public static void forgetLevel() {
        lastLevel = null;
        // 0.15.1: a faked forecast is a game time of the world it was made in.
        fakeAt = -1L;
        pendingField = null;
        extValid = false;
        levelSeconds = 0f;
        FieldCompose.forgetLevel();
    }

    /** 0.16.0: a field snapshot arrived (main thread); its drift integrals are taken at the next frame. */
    static void fieldSnapshot(com.solarbiscuit.atmosphera.lib.world.CloudField.Snapshot snapshot) {
        pendingField = snapshot;
    }

    static void update(ClientLevel level, float partialTick, double cameraX, double cameraY, double cameraZ) {
        float dt = (float) Math.min(0.25, Math.max(0.0, AtmosClock.deltaSeconds()));
        if (level != lastLevel) {
            lastLevel = level;
            rain = level.getRainLevel(partialTick);
            thunder = level.getThunderLevel(partialTick);
            nextBiomeSample = 0L;
            dryness = coldness = -1f;
        }
        boolean followWeather = AtmospheraConfig.weather.get();
        float rainNow = followWeather ? level.getRainLevel(partialTick) : 0f;
        float thunderNow = followWeather ? level.getThunderLevel(partialTick) : 0f;
        // 0.8.3: how heavy the rain is, from the library's Weather service when a weather mod (Stratos) states it;
        // otherwise ordinary rain (0.8).
        com.solarbiscuit.atmosphera.lib.world.Weather.current(level, partialTick, WEATHER);
        rainIntensity = WEATHER.modelled && rainNow > 0.05f ? clamp01(WEATHER.intensity / rainNow) : 0.8f;
        // 0.12.0 (Stratos 0.4.0 "Kinds"): heavy rain and storms under darker, closer, lower decks; drizzle and light
        // rain under paler ones. Eased like the rain itself.
        float kindTarget = !WEATHER.modelled ? 0f : switch (WEATHER.type) {
            case HEAVY_RAIN, STORM -> 1f;
            case DRIZZLE, LIGHT_RAIN -> -1f;
            default -> 0f;
        };
        rain = approach(rain, rainNow, dt, 6f);
        thunder = approach(thunder, thunderNow, dt, 6f);
        wet = wetness(rain, thunder);
        kind = approach(kind, kindTarget, dt, 10f);
        // Share of a full downpour, for terms that are not zero in clear weather.
        float heavy = rain > 1e-3f ? wet / rain : 0f;

        long now = System.nanoTime();
        if (now - nextBiomeSample >= 0L) {
            nextBiomeSample = now + 250_000_000L;
            BlockPos pos = BlockPos.containing(cameraX, Math.min(cameraY, level.getMaxBuildHeight() - 1), cameraZ);
            Biome biome = level.getBiome(pos).value();
            Biome.Precipitation precipitation = biome.getPrecipitationAt(pos);
            float temperature = biome.getBaseTemperature();
            targetDry = !followWeather ? 0f : precipitation == Biome.Precipitation.NONE ? (temperature > 1.0f ? 1f : 0.6f) : 0f;
            warmth = precipitation == Biome.Precipitation.RAIN ? clamp01((temperature - 0.5f) * 2f) : 0f;
            targetCold = !followWeather ? 0f : precipitation == Biome.Precipitation.SNOW ? 1f : clamp01(0.4f - temperature);
            if (dryness < 0f) {
                dryness = targetDry;
                coldness = targetCold;
            }
        }
        // Across a biome border the sky changes over about 20 s, not at the line.
        dryness = approach(dryness, targetDry, dt, 20f);
        coldness = approach(coldness, targetCold, dt, 20f);

        CloudStyle style = CloudStyle.current();
        float amount = AtmospheraConfig.coverage.get().floatValue();
        // 0.9.0: amounts per cloud type (cumulus is the main amount; stratus beyond 100% also closes the sky a little).
        float stratus = AtmospheraConfig.stratusAmount.get().floatValue();
        float alto = AtmospheraConfig.altocumulusAmount.get().floatValue();
        float cirrus = AtmospheraConfig.cirrusAmount.get().floatValue();
        float clear = clamp01(style.coverage() * amount * (1f - 0.55f * dryness) + 0.2f * Math.max(stratus - 1f, 0f));
        // 0.6.4: steady rain is an overcast deck with thinner, brighter patches (0.92); a downpour closes it (0.95).
        // 0.17.7 (AR-16): the Nimbostratus switch takes the rain deck (its cover and its sheet); the Stratus switch the
        // dry-weather sheets.
        float rainDeck = AtmospheraConfig.nimbostratus.get() ? rain : 0f;
        float dryStratus = AtmospheraConfig.stratus.get() ? 1f : 0f;
        coverage = clamp01(clear + rainDeck * (0.78f + 0.17f * heavy - clear) + thunder * 0.03f
                + 0.05f * rainDeck * Math.max(kind, 0f));
        stratiform = clamp01(rainDeck * (1f - thunder) * (0.6f + 0.3f * heavy)
                + dryStratus * (coldness * 0.35f * Math.min(stratus, 1f) + 0.45f * Math.max(stratus - 1f, 0f))
                * (1f - thunder));
        // 0.13.0 "Cloud life": the forecast builds the sky ahead of rain (cirrus, then cirrocumulus, an altostratus veil,
        // stratus and nimbostratus; towers before a storm), and the deck breaks into stratocumulus after it.
        forecast(level, dt, followWeather, heavy);
        coverage = clamp01(coverage + preLow);
        // 0.16.7 (AR-3): at night a rain deck stops short of a closed sheet, so stars show through its gaps instead of
        // a black lid over the whole sky. Day storms stay closed; the cap eases in over dusk (sun 3 to 14 degrees down).
        night = 1f - smoothstep(-0.25f, -0.05f, com.solarbiscuit.atmosphera.lib.world.SunSource.dirY());
        coverage = Math.min(coverage, 1f - (1f - NIGHT_DECK_CAP) * night * rain);
        stratiform = clamp01(Math.max(stratiform, AtmospheraConfig.nimbostratus.get() ? preStrat : 0f));
        // Thunder alone drives the storm extras (shelf cloud, mammatus, rain shafts); the forecast's convection only
        // grows the towers and the deck (deckTowers).
        towers = clamp01(thunder * 1.2f);
        deckTowers = clamp01(Math.max(towers, AtmospheraConfig.towersOutsideThunder.get() ? 0.9f * conv : 0f));
        if (!AtmospheraConfig.cumulonimbus.get()) {
            // 0.17.7 (AR-16): no towers (the storm extras below still follow the thunder; CloudPass keeps the anvils out).
            deckTowers = 0f;
        }
        // 0.10.0: mammatus follow the thunder, building over about 20 s and gone within a minute after it ends (was a
        // 3-minute linear fade, and the shader then hung pouches under any large fair-weather cloud). Below 10% they
        // are cut (CloudPass), so the fading tail does not linger.
        mammatus = approach(mammatus, towers, dt, towers > mammatus ? 20f : 25f);
        float maxDepth = AtmospheraConfig.lowThickness.get();
        base = AtmospheraConfig.lowBase.get() - 25f * rain - 10f * rain * Math.max(kind, 0f) - preBase;
        // Fair-weather cumulus use part of the deck, sheets less, storm towers all of it.
        // Nimbostratus in rain is thick too (0.1.1: was thinned, which left a featureless film).
        thickness = maxDepth * (0.62f + 0.38f * deckTowers + 0.1f * wet) * (1f - 0.4f * preThin);
        // 0.16.7 (AR-3): half as much at night (the deck's base went black against the night sky).
        darken = style.rainDarken() * clamp01(wet * 0.8f + thunder * 0.4f + rain * (kind > 0f ? 0.15f : 0.1f) * kind)
                * (1f - 0.5f * night);
        // In rain the altocumulus melts into a thin veil (the shader blends it by the stratiform weight).
        midCover = AtmospheraConfig.midDeck.get() ? clamp01((0.5f - 0.3f * dryness) * alto) * (1f - 0.3f * wet) : 0f;
        highCover = AtmospheraConfig.highDeck.get() ? clamp01((0.6f + 0.2f * coldness - 0.4f * wet) * cirrus + preHigh) : 0f;
        ccCover = AtmospheraConfig.cirrocumulus.get()
                ? clamp01((0.15f * cirrus + preCc) * AtmospheraConfig.cirrocumulusAmount.get().floatValue()) : 0f;
        hazeDistance = 3200f - 2100f * wet;

        // Drift: the low deck with the surface wind; the high deck faster and turned (wind shear aloft).
        Wind.global(level, partialTick, WIND);
        float speed = (float) (1.5 + 6.0 * WIND.strength + 3.0 * WIND.gust) * AtmospheraConfig.drift.get().floatValue();
        float windLen = (float) Math.sqrt(WIND.dirX * WIND.dirX + WIND.dirZ * WIND.dirZ);
        if (windLen > 1e-4f) {
            windX = (float) (WIND.dirX / windLen);
            windZ = (float) (WIND.dirZ / windLen);
        }
        lowX += WIND.dirX * speed * dt;
        lowZ += WIND.dirZ * speed * dt;
        float shear = AtmospheraConfig.shear.get().floatValue();
        double angle = Math.toRadians(35.0 * shear);
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        float highSpeed = speed * (1f + 1.5f * shear);
        highX += (WIND.dirX * cos - WIND.dirZ * sin) * highSpeed * dt;
        highZ += (WIND.dirX * sin + WIND.dirZ * cos) * highSpeed * dt;
        // 0.10.0: the cloud shapes drift a little slower than the cover map and at an angle to it (60 degrees), so each
        // cloud changes as it travels, as real cumulus do; with the drift slider at 0 nothing moves.
        double evoSpeed = (0.6 + 0.25 * speed) * AtmospheraConfig.drift.get();
        evoX += (WIND.dirX * 0.5 - WIND.dirZ * 0.866) * evoSpeed * dt;
        evoZ += (WIND.dirX * 0.866 + WIND.dirZ * 0.5) * evoSpeed * dt;
        fieldDrift(level, dt);
    }

    /** 0.16.0: the field's drift integrals, extrapolated, and the pull of the drawn drift towards them. */
    private static void fieldDrift(ClientLevel level, float dt) {
        levelSeconds += dt;
        steerSpeed = (float) (1.5 + 6.0 * WIND.strength + 3.0 * WIND.gust);
        com.solarbiscuit.atmosphera.lib.world.CloudField.Snapshot s = pendingField;
        boolean fresh = false;
        if (s != null) {
            pendingField = null;
            if (s.dimension().equals(level.dimension())) {
                fresh = !extValid;
                if (!fresh && !s.jump()) {
                    // How far the client's extrapolation had drifted from the server's integral: two clients with the
                    // same snapshot draw the same sky up to this (logged once a minute, the agreement check).
                    double err = Math.hypot(extLowX - s.lowX(), extLowZ - s.lowZ());
                    maxCorrection = Math.max(maxCorrection, err);
                    corrections++;
                }
                extValid = true;
                extLowX = s.lowX();
                extLowZ = s.lowZ();
                extHighX = s.highX();
                extHighZ = s.highZ();
                extEvoX = s.evoX();
                extEvoZ = s.evoZ();
            }
        } else if (extValid) {
            // The server's formula: low deck with the steering wind, high deck 2.5x faster and turned 35 degrees,
            // the shape noise at 0.6 + 0.25 speed and 60 degrees.
            double v = steerSpeed;
            extLowX += WIND.dirX * v * dt;
            extLowZ += WIND.dirZ * v * dt;
            double hs = v * 2.5;
            extHighX += (WIND.dirX * FIELD_COS - WIND.dirZ * FIELD_SIN) * hs * dt;
            extHighZ += (WIND.dirX * FIELD_SIN + WIND.dirZ * FIELD_COS) * hs * dt;
            double evo = 0.6 + 0.25 * v;
            extEvoX += (WIND.dirX * 0.5 - WIND.dirZ * 0.866) * evo * dt;
            extEvoZ += (WIND.dirX * 0.866 + WIND.dirZ * 0.5) * evo * dt;
        }
        FieldCompose.tick(level, dt);
        if (!extValid || FieldCompose.current(level) == null) {
            return;
        }
        correctionSeconds += dt;
        if (correctionSeconds >= 60f && corrections > 0) {
            com.solarbiscuit.atmosphera.atmosphera.Atmosphera.LOGGER.info(
                    "[Atmosphera] Cloud field drift: largest correction {} blocks over {} keyframes in the last minute",
                    String.format(java.util.Locale.ROOT, "%.2f", maxCorrection), corrections);
            correctionSeconds = 0f;
            maxCorrection = 0.0;
            corrections = 0;
        }
        // A field that arrives as the world opens is taken at once (nothing was drawn yet); later, the drawn drift
        // slides to it over about 3 s. 0.16.7 (AR-4): while the field catches up (it runs faster than real time, so
        // each keyframe's drift is further ahead), over the keyframe interval instead, so the corrections spread out
        // rather than sliding in a second.
        double pull = Math.max(PULL_SECONDS, FieldCompose.catchUpGap());
        double a = fresh && levelSeconds < 2f ? 1.0 : 1.0 - Math.exp(-dt / pull);
        lowX += (extLowX - lowX) * a;
        lowZ += (extLowZ - lowZ) * a;
        highX += (extHighX - highX) * a;
        highZ += (extHighZ - highZ) * a;
        evoX += (extEvoX - evoX) * a;
        evoZ += (extEvoZ - evoZ) * a;
    }

    /** This frame's forecast terms (see {@link #forecast}). */
    private static float preLow, preStrat, preBase, preThin, preHigh, preCc;

    /**
     * 0.13.0: the forecast's terms. Stratos publishes the next spell's kind and when it comes (lib Weather); within the
     * lead time (5 minutes, 6 before a storm) the sky builds towards it: cirrus thickening, cirrocumulus, an altostratus
     * veil (the altocumulus melting), then a lowering, closing stratus deck, nimbostratus as the rain starts. Before a
     * storm, cumulus grow into towers (congestus, then cumulonimbus with anvils) instead. During rain, thunder that is
     * due ramps the towers up over the 3 minutes before it. After rain, the deck breaks up into stratocumulus over 4
     * minutes. Without a forecast (vanilla server), warm wet afternoons grow cumulus congestus.
     */
    private static void forecast(ClientLevel level, float dt, boolean followWeather, float heavy) {
        com.solarbiscuit.atmosphera.lib.world.Weather.Type next = WEATHER.next;
        long ticks = WEATHER.ticksToChange;
        boolean clear = rain < 0.05f;
        if (fakeAt >= 0L) {
            long left = fakeAt - level.getGameTime();
            if (left < -2400L) {
                fakeAt = -1L;
            } else if (clear) {
                next = fakeKind;
                ticks = Math.max(0L, left);
            }
        }
        boolean use = followWeather && AtmospheraConfig.forecast.get();
        float preTarget = 0f;
        boolean storm = next == com.solarbiscuit.atmosphera.lib.world.Weather.Type.STORM;
        if (use && clear && ticks >= 0L && next != com.solarbiscuit.atmosphera.lib.world.Weather.Type.CLEAR) {
            float lead = storm ? 7200f : 6000f;
            preTarget = smoothstep(lead, 0f, ticks);
        }
        pre = approach(pre, preTarget, dt, 8f);
        float rainKind = !storm ? pre : 0f;
        boolean drizzle = next == com.solarbiscuit.atmosphera.lib.world.Weather.Type.DRIZZLE;
        float late = smoothstep(0.6f, 1f, rainKind);
        if (drizzle) {
            // Drizzle: low stratus only, at the end.
            preHigh = 0f;
            preCc = 0f;
            preLow = 0.2f * late;
            preStrat = late;
            preBase = 20f * late;
            preThin = late;
        } else {
            preHigh = 0.35f * smoothstep(0f, 0.4f, rainKind) + 0.2f * smoothstep(0f, 0.3f, storm ? pre : 0f);
            preCc = 0.8f * smoothstep(0.1f, 0.35f, rainKind) * (1f - smoothstep(0.45f, 0.7f, rainKind));
            preLow = 0.25f * smoothstep(0.5f, 1f, rainKind) + (storm ? 0.1f * pre : 0f);
            preStrat = late;
            preBase = 15f * late;
            preThin = 0f;
        }
        // Convection: a coming storm, heavy rain coming, thunder due within the spell, thunder itself.
        float convTarget = 0f;
        if (use) {
            if (storm) {
                convTarget = smoothstep(0.2f, 1f, pre);
            } else if (next == com.solarbiscuit.atmosphera.lib.world.Weather.Type.HEAVY_RAIN) {
                convTarget = 0.4f * smoothstep(0.3f, 1f, pre);
            }
            if (!clear && WEATHER.ticksToStorm >= 0L) {
                convTarget = Math.max(convTarget, smoothstep(3600f, 0f, WEATHER.ticksToStorm));
            }
            if (!WEATHER.modelled) {
                // Vanilla server: warm, wet afternoons grow congestus (not cumulonimbus: below the anvil gate).
                long day = Math.floorMod(level.getDayTime(), 24000L);
                float afternoon = smoothstep(6000f, 8000f, day) * (1f - smoothstep(10000f, 11500f, day));
                convTarget = Math.max(convTarget, 0.3f * afternoon * warmth * (1f - dryness()));
            }
        }
        convTarget = Math.max(convTarget, thunder);
        conv = approach(conv, convTarget, dt, 12f);
        // After rain: the deck breaks up into stratocumulus over about 4 minutes.
        sinceRain = rain > 0.1f ? 0f : sinceRain + dt;
        postRain = use ? 1f - clamp01(sinceRain / 240f) : 0f;
        scShare = AtmospheraConfig.stratocumulus.get() ? clamp01(0.2f + 0.3f * coldness() + 0.8f * postRain) * (1f - rain) : 0f;
    }

    /** /atmosphera clouds forecast: fakes a coming spell of {@code kind} in {@code seconds} (client only). */
    public static void fakeForecast(ClientLevel level, int seconds, com.solarbiscuit.atmosphera.lib.world.Weather.Type kind) {
        fakeKind = kind;
        fakeAt = kind == null || level == null ? -1L : level.getGameTime() + seconds * 20L;
    }

    /** /atmosphera clouds life: holds the life cycle at a phase 0..1, or runs it (-1). */
    public static void freezeLife(float phase) {
        lifeFreeze = phase;
    }

    /** For /atmosphera status. */
    public static String describe() {
        return String.format(java.util.Locale.ROOT, "Clouds: coverage %.2f, stratiform %.2f, towers %.2f, convection %.2f, "
                        + "stratocumulus %.2f, cirrocumulus %.2f, forecast build-up %.2f%s", coverage, stratiform, towers,
                conv, scShare, ccCover, pre, fakeAt >= 0L ? " (faked)" : "") + ". " + FieldCompose.describe();
    }

    /** Exponential approach with time constant {@code tau} seconds. */}
