package com.solarbiscuit.atmosphera.atmosphera;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Atmosphera: the sky and air for the Atmosphera suite. Everything goes through the AtmospheraLib API: the config and
 * options page, a sky feature drawn as a post pass at the lib's sky stage, fog and distant haze, and the lib's sky
 * service, through which Lumis and other mods learn what the sky looks like. Clouds are the game's own since 0.18.0.
 * Client-only; on a dedicated server it does nothing.
 * <p>
 * Copyright (C) 2026 SolarBiscuit. All Rights Reserved (see LICENSE).
 */
@Mod(Atmosphera.MOD_ID)
public final class Atmosphera {
    public static final String MOD_ID = "atmosphera";
    public static final Logger LOGGER = LoggerFactory.getLogger("Atmosphera");

    public Atmosphera() {
        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            LOGGER.info("Atmosphera is client-only; inactive on this dedicated server.");
            return;
        }
        convertStarAmount();
        convertSkyBrightness();
        renameLodDepth();
        convertFogSwitches();
        // 0.19.0 (ATMOS-011): what names client classes is in a class of its own, which a server never loads
        AtmospheraClient.init(FMLJavaModLoadingContext.get().getModEventBus());
    }

    /**
     * 0.16.2: {@code distant_horizons_depth} (section [view]) is now {@code lod_depth}. A file written before keeps its
     * choice: the key is renamed in place, once, before Forge reads the file (which would otherwise drop the old key and
     * add the new one at its default).
     */
    private static void renameLodDepth() {
        com.solarbiscuit.atmosphera.lib.options.ConfigMigration.Change change =
                com.solarbiscuit.atmosphera.lib.options.ConfigMigration.rewrite(MOD_ID + "-client.toml", "lod_depth", "view",
                        java.util.regex.Pattern.compile("(?m)^(\\s*)(distant_horizons_depth)(?=\\s*=)"),
                        key -> "lod_depth", LOGGER, "LOD depth option");
        if (change != null) {
            LOGGER.info("[Atmosphera] Atmosphera 0.16.2 renamed the option {} to {} (same value).",
                    change.before(), change.after());
        }
    }

    /**
     * 0.22.0 (AR-22): the switches {@code weather_fog} and {@code morning_mist} are percentages now. Off stays off: weather fog off means
     * no rain fog and no sandstorm fog, as the one switch meant.
     */
    private static void convertFogSwitches() {
        com.solarbiscuit.atmosphera.lib.options.ConfigMigration.rewrite(MOD_ID + "-client.toml", "rain_fog", "air",
                java.util.regex.Pattern.compile("(?m)^(\\s*)(weather_fog\\s*=\\s*(?:true|false))"),
                old -> old.endsWith("true") ? "rain_fog = 1.0" : "rain_fog = 0.0\n\tsand_fog = 0.0", LOGGER, "weather fog option");
        com.solarbiscuit.atmosphera.lib.options.ConfigMigration.rewrite(MOD_ID + "-client.toml", "dawn_mist", "air",
                java.util.regex.Pattern.compile("(?m)^(\\s*)(morning_mist\\s*=\\s*(?:true|false))"),
                old -> old.endsWith("true") ? "dawn_mist = 1.0" : "dawn_mist = 0.0", LOGGER, "dawn mist option");
    }

    /**
     * 0.12.1: the sky's exposure at 100% is 14 (was 32). A file written before 0.12.1 (no {@code brightness_scale}
     * key) keeps its look: a changed sky brightness v (in the [sky] section only; the old cloud "brightness" is in
     * [view]) becomes v * 32 / 14 (at most 400%). The default 100% stays 100%, the new, darker default.
     */
    private static void convertSkyBrightness() {
        // 0.14.2: AtmospheraLib's one-time rewrite (0.11.0).
        com.solarbiscuit.atmosphera.lib.options.ConfigMigration.Change change =
                com.solarbiscuit.atmosphera.lib.options.ConfigMigration.rewrite(MOD_ID + "-client.toml", "brightness_scale", "sky",
                        java.util.regex.Pattern.compile("(?m)^(\\s*brightness\\s*=\\s*)([0-9.eE+-]+)"), value -> {
                            double old = Double.parseDouble(value);
                            if (Math.abs(old - 1.0) < 1e-6) {
                                return null;
                            }
                            double now = Math.min(4.0, old * 32.0 / 14.0 /* SkyPass.OLD_EXPOSURE / EXPOSURE */);
                            return String.format(java.util.Locale.ROOT, "%.3f", now);
                        }, LOGGER, "sky brightness");
        if (change != null) {
            LOGGER.info("[Atmosphera] Atmosphera 0.12.1 rescaled the sky brightness: {} is now {} (same look).",
                    change.before(), change.after());
        }
    }

    /**
     * 0.12.0: the star amount's 100% is what 30% was before. A file written before 0.12.0 (no {@code star_scale} key)
     * keeps the look it had: a changed amount v becomes v / 0.3 (at most 300%); the default 100% stays 100%, which is
     * the new, sparser default. Runs once, before Forge reads the file; Forge then adds {@code star_scale = 2}.
     */
    private static void convertStarAmount() {
        // 0.14.2: AtmospheraLib's one-time rewrite (0.11.0).
        com.solarbiscuit.atmosphera.lib.options.ConfigMigration.Change change =
                com.solarbiscuit.atmosphera.lib.options.ConfigMigration.rewrite(MOD_ID + "-client.toml", "star_scale", null,
                        java.util.regex.Pattern.compile("(?m)^(\\s*star_amount\\s*=\\s*)([0-9.eE+-]+)"), value -> {
                            double old = Double.parseDouble(value);
                            if (Math.abs(old - 1.0) < 1e-6) {
                                return null;
                            }
                            return String.format(java.util.Locale.ROOT, "%.3f", Math.min(3.0, old / 0.3));
                        }, LOGGER, "star amount");
        if (change != null) {
            LOGGER.info("[Atmosphera] Atmosphera 0.12.0 rescaled the star amount: {} is now {} (same number of stars).",
                    change.before(), change.after());
        }
    }
}
