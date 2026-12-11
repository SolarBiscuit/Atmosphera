package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.options.AtmosPaths;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * 0.17.5 (AR-14, the "Cumulus" look lab): temporary switches for each piece of the new cloud look, so the user can judge
 * them one at a time. Read once from the lib's dev properties ({@code config/Atmosphera/atmospheralib-dev.properties};
 * {@code tools/smoke_test.py --dev=look_billow=false} writes them). Every piece is on unless switched off. Each is a
 * define in the cloud programs ({@code ATMOSPHERA_LOOK_<NAME>}), so a piece that is off costs nothing. The switches are
 * removed once the user has chosen.
 * <ul>
 *   <li>{@code look_billow}: round billowing tops and sides, wispy bases (the detail texture's baked billows).</li>
 *   <li>{@code look_mip}: near clouds read the noise at full resolution.</li>
 *   <li>{@code look_variety}: neighbouring heaped clouds differ in top and base height.</li>
 *   <li>{@code look_ao}: sky light shaded by the cloud above a sample (blue-grey cores and bases).</li>
 *   <li>{@code look_multi}: two scattering octaves on every tier.</li>
 *   <li>{@code look_reach}: the light march reaches about 320 blocks with the same 4 steps (was 190).</li>
 * </ul>
 */
final class LookDev {
    static final String[] NAMES = {"billow", "mip", "variety", "ao", "multi", "reach"};
    private static final String DEFINES;

    static {
        Properties file = new Properties();
        try {
            Path path = AtmosPaths.file("atmospheralib-dev.properties");
            if (Files.exists(path)) {
                try (Reader reader = Files.newBufferedReader(path)) {
                    file.load(reader);
                }
            }
        } catch (Throwable ignored) {
            // No switches (or no game directory, as in the offline GLSL check): the whole look.
        }
        StringBuilder defines = new StringBuilder();
        StringBuilder off = new StringBuilder();
        for (String name : NAMES) {
            if (Boolean.parseBoolean(file.getProperty("look_" + name, "true").trim())) {
                defines.append("#define ATMOSPHERA_LOOK_").append(name.toUpperCase(java.util.Locale.ROOT)).append('\n');
            } else {
                off.append(off.length() > 0 ? ", " : "").append(name);
            }
        }
        DEFINES = defines.toString();
        if (off.length() > 0) {
            try {
                Atmosphera.LOGGER.info("[Atmosphera] [dev] Cloud look pieces off: {}", off);
            } catch (Throwable ignored) {
                // offline
            }
        }
    }

    private LookDev() {
    }

    /** The cloud programs' look defines, one line each. */
    static String defines() {
        return DEFINES;
    }
}
