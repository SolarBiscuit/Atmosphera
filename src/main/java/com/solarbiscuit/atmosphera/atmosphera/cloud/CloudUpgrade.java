package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosConfig;
import com.solarbiscuit.atmosphera.lib.options.AtmosPaths;
import com.solarbiscuit.atmosphera.lib.options.Profiles;
import com.solarbiscuit.atmosphera.lib.options.Profiles.Preset;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The first start with cloud settings (0.25.0). A file from before has none, so Forge fills in the defaults: clouds on, at MEDIUM. A
 * player whose family is on a preset gets that preset's clouds instead: on Potato none, and the settings still match the preset.
 */
public final class CloudUpgrade {
    private static final Pattern SECTION = Pattern.compile("(?m)^\\s*\\[clouds\\]");
    private static boolean waiting;

    private CloudUpgrade() {
    }

    /** In the mod's constructor, before Forge reads the file and writes the new settings into it. */
    public static void register() {
        Path file = AtmosPaths.file(Atmosphera.MOD_ID + "-client.toml");
        try {
            waiting = Files.exists(file) && !SECTION.matcher(Files.readString(file)).find();
        } catch (IOException | RuntimeException e) {
            waiting = false;
        }
        if (waiting) {
            MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent e) -> {
                // the presets come with the resources
                if (waiting && e.phase == TickEvent.Phase.END && Profiles.anyPresets() && Minecraft.getInstance().getOverlay() == null) {
                    waiting = false;
                    carry();
                }
            });
        }
    }

    private static void carry() {
        if (Profiles.locked()) {
            return; // the lock puts its own values back
        }
        AtmosConfig own = null;
        Set<Preset> others = EnumSet.noneOf(Preset.class);
        for (AtmosConfig config : AtmosConfig.ordered()) {
            if (config.modId().equals(Atmosphera.MOD_ID)) {
                own = config;
            } else if (Profiles.hasPresets(config.modId())) {
                others.add(Profiles.current(config));
            }
        }
        if (own == null) {
            return;
        }
        Preset preset = preset(others, AtmospheraConfig.nightDetail.get().name(), AtmospheraConfig.moonDetail.get().name(),
                AtmospheraConfig.nebulaDetail.get().name());
        if (preset != Preset.CUSTOM && Profiles.apply(own, preset) > 0) {
            AtmosConfig.saveAndApply();
            Atmosphera.LOGGER.info("[Atmosphera] the new cloud settings follow the preset in use: {}", preset);
        }
    }

    /**
     * The preset the player was on, by the presets the family's other mods match and Atmosphera's own three older settings, or CUSTOM.
     * A mod whose Potato is the same as its Low says Low.
     */
    static Preset preset(Set<Preset> others, String night, String moon, String nebula) {
        boolean low = night.equals("LOW") && moon.equals("LOW") && nebula.equals("LOW");
        boolean high = night.equals("ULTRA") && moon.equals("HIGH") && nebula.equals("HIGH");
        if (low && others.contains(Preset.POTATO) && EnumSet.of(Preset.POTATO, Preset.LOW).containsAll(others)) {
            return Preset.POTATO;
        }
        if (low && Set.of(Preset.LOW).containsAll(others)) {
            return Preset.LOW;
        }
        // these are also the defaults, so the others have to say it
        return high && others.equals(Set.of(Preset.HIGH)) ? Preset.HIGH : Preset.CUSTOM;
    }
}
