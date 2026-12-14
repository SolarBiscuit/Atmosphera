package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.options.AtmosPaths;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 0.16.1: developer switches for measuring the synoptic field's cloud path, read once from the lib's dev properties
 * ({@code config/Atmosphera/atmospheralib-dev.properties}; {@code tools/common/run/smoke_test.py --dev=key=value} writes them).
 * All are off by default and then compile nothing.
 * <ul>
 *   <li>{@code field_ablate=<mask>}: the cloud programs are built with parts of the field path taken out
 *       ({@link CloudPass#ABLATE}), so a smoke batch can tell what each part costs.</li>
 *   <li>{@code field_legacy=true}: the 0.16.0 field path (no per-ray zones, the cloud map keeps the wind, the field
 *       targets every other frame).</li>
 *   <li>{@code field_ab_seconds=N}: while the field is shown at full weight, every N seconds: a screenshot, a switch
 *       between the 0.16.1 and 0.16.0 paths (a recompile), and another screenshot 1.5 s later. Needs the lib's
 *       {@code shot_file=true}. The log names each switch, so the pairs can be compared.</li>
 * </ul>
 * Render thread only.
 */
final class FieldDev {
    static final int ABLATE;
    private static final boolean LEGACY;
    private static final long AB_NANOS;
    private static final long AFTER_NANOS = 1_500_000_000L;

    private static boolean abLegacy;
    /** 0 waiting to request the shot before a switch, 1 waiting for it, 2 waiting to request the one after, 3 waiting for it. */
    private static int abStep;
    private static long abNext;

    static {
        Properties file = new Properties();
        Path path = AtmosPaths.file("atmospheralib-dev.properties");
        if (Files.exists(path)) {
            try (Reader reader = Files.newBufferedReader(path)) {
                file.load(reader);
            } catch (IOException ignored) {
                // No dev switches.
            }
        }
        ABLATE = parse(file.getProperty("field_ablate", "0"));
        LEGACY = Boolean.parseBoolean(file.getProperty("field_legacy", "false").trim());
        AB_NANOS = Math.max(0, parse(file.getProperty("field_ab_seconds", "0"))) * 1_000_000_000L;
        if (ABLATE != 0 || LEGACY || AB_NANOS > 0) {
            Atmosphera.LOGGER.info("[Atmosphera] [dev] Field switches: field_ablate={} field_legacy={} field_ab_seconds={}",
                    ABLATE, LEGACY, AB_NANOS / 1_000_000_000L);
        }
    }

    private FieldDev() {
    }

    private static int parse(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Whether the cloud programs should carry the 0.16.0 field path ({@code ATMOSPHERA_FIELD_LEGACY}). */
    static boolean legacy() {
        return LEGACY || abLegacy;
    }

    /** Once per frame before the cloud programs are checked; drives the A/B while the field is shown. */
    static void tick(boolean fieldShown) {
        if (AB_NANOS <= 0) {
            return;
        }
        long now = System.nanoTime();
        if (!fieldShown) {
            abNext = 0L;
            abStep = 0;
            return;
        }
        if (abNext == 0L) {
            abNext = now + AB_NANOS;
            abStep = 0;
        }
        Path request = Minecraft.getInstance().gameDirectory.toPath().resolve("atmos_shot.request");
        switch (abStep) {
            case 0, 2 -> {
                if (now >= abNext) {
                    try {
                        Files.writeString(request, "shot");
                        abStep++;
                    } catch (IOException e) {
                        Atmosphera.LOGGER.warn("[Atmosphera] [dev] field A/B: no screenshot request: {}", e.toString());
                        abNext = now + AB_NANOS;
                    }
                }
            }
            case 1 -> {
                if (!Files.exists(request)) {
                    abLegacy = !abLegacy;
                    Atmosphera.LOGGER.info("[Atmosphera] [dev] field A/B: shot taken, switching to the {} field path",
                            abLegacy ? "0.16.0" : "0.16.1");
                    abNext = now + AFTER_NANOS;
                    abStep = 2;
                }
            }
            default -> {
                if (!Files.exists(request)) {
                    Atmosphera.LOGGER.info("[Atmosphera] [dev] field A/B: shot taken on the {} field path",
                            abLegacy ? "0.16.0" : "0.16.1");
                    abNext = now + AB_NANOS;
                    abStep = 0;
                }
            }
        }
    }
}
