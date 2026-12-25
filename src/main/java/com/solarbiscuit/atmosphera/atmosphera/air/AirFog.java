package com.solarbiscuit.atmosphera.atmosphera.air;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;

import com.mojang.blaze3d.shaders.FogShape;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.feature.AtmosFeature;
import com.solarbiscuit.atmosphera.lib.feature.Capability;
import com.solarbiscuit.atmosphera.lib.wind.AtmosClock;
import com.solarbiscuit.atmosphera.lib.world.SandSignal;
import com.solarbiscuit.atmosphera.lib.world.SnowSignal;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.atmosphera.AtmospheraConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.material.FogType;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.common.MinecraftForge;

/**
 * The air (0.6.0 "Air"): the game's fog shaped by the biomes around the camera, the weather and the time of day,
 * re-implemented from scratch for Atmosphera (Atmospherics, whose fog this replaces, is ARR).
 * <ul>
 *   <li>Biome fog: color tint and fog distance from {@link AirData} profiles, averaged over the camera's biome and
 *       eight around it (48 blocks out), sampled a few times a second and eased over about 3 s, so borders blend.</li>
 *   <li>Weather fog: rain draws the fog in and grays it, thunder more; a blizzard whitens it (0.20.1).</li>
 *   <li>Dawn mist: low over water and wet ground around sunrise, thinning as the sun climbs; rarer in dry biomes.</li>
 * </ul>
 * Only the overworld's kind of sky, only terrain fog (not water, lava, powder snow or blindness, which vanilla and
 * Torrente handle). While Atmospherics is installed the feature defers to it (capability {@code ATMOSPHERIC_FOG}).
 * The distant haze over the terrain and LODs is {@link HazePass}.
 */
public final class AirFog {
    private static AtmosFeature feature;

    // Eased state: the fog tint color and amount, fog distance scale, haze scale, mist scale.
    private static float tintR;
    private static float tintG;
    private static float tintB;
    private static float tint;
    private static float distance = 1f;
    private static float haze = 1f;
    private static float mist = 1f;
    private static float wet;
    /** 0.12.0: the sandstorm look of the biomes around (share of the ring with a storm profile, its color and fog). */
    private static float storm;
    private static float stormR;
    private static float stormG;
    private static float stormB;
    private static float stormFog = 1f;
    private static float stormHaze = 1f;
    private static float tS;
    private static float tSR;
    private static float tSG;
    private static float tSB;
    private static float tSF = 1f;
    private static float tSH = 1f;
    /** The dawn mist's strength now, 0..1 (for the fogbow). */
    private static float mistNow;
    // Targets, from the last biome sampling.
    private static float tR;
    private static float tG;
    private static float tB;
    private static float tT;
    private static float tD = 1f;
    private static float tH = 1f;
    private static float tM = 1f;
    private static float tWet;
    private static long nextSample;
    private static Holder<Biome> lastBiome;
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    private static final int[][] RING = {{0, 0}, {48, 0}, {-48, 0}, {0, 48}, {0, -48}, {34, 34}, {-34, 34}, {34, -34},
            {-34, -34}};

    private AirFog() {
    }

    public static void register() {
        feature = AtmosFeature.builder(Atmosphera.MOD_ID, "air")
                .provides(Capability.ATMOSPHERIC_FOG)
                .uses(AtmosFeature.Uses.OTHER)
                .switchedBy(AtmospheraConfig.air)
                .register();
        MinecraftForge.EVENT_BUS.addListener(AirFog::fogColor);
        MinecraftForge.EVENT_BUS.addListener(AirFog::renderFog);
        HazePass.register(feature);
    }

    public static AtmosFeature feature() {
        return feature;
    }

    /** The dawn mist around the camera now, 0..1. */
    public static float mistNow() {
        return mistNow;
    }

    /** The eased haze scale of the biomes around (1 neutral), for the haze pass. */
    static float hazeScale() {
        return haze;
    }

    private static boolean applies(Camera camera, ClientLevel level) {
        return feature != null && feature.isActive() && level != null
                && level.effects().skyType() == DimensionSpecialEffects.SkyType.NORMAL
                && com.solarbiscuit.atmosphera.lib.client.CameraFluid.get(camera) == FogType.NONE;
    }

    /** 0.16.8: drops the left world's biome holder (lib leave-level hook). */
    public static void forgetLevel() {
        lastBiome = null;
        nextSample = 0;
        arrived = true;
        mistNow = 0f;
    }

    /** 0.19.0 (ATMOS-006): the next sample is a new world's first: taken at once, not eased from the last world's air. */
    private static boolean arrived = true;

    /**
     * Samples the biomes around the camera (four times a second) and eases the state. Called from the color event.
     * 0.16.8 (PF-ATM-4, PF-X-5): by time, not every 10 frames (the old comment said ticks; at 260 fps that was 26
     * samples of 9 biomes a second).
     */
    private static void update(ClientLevel level, Camera camera) {
        long now = System.nanoTime();
        if (arrived || now - nextSample >= 0) {
            nextSample = now + 250_000_000L;
            float r = 0f, g = 0f, b = 0f, t = 0f, d = 0f, h = 0f, m = 0f, w = 0f;
            float sr = 0f, sg = 0f, sb = 0f, ss = 0f, sf = 0f, sh = 0f;
            BlockPos at = camera.getBlockPosition();
            for (int[] off : RING) {
                POS.set(at.getX() + off[0], at.getY(), at.getZ() + off[1]);
                Holder<Biome> biome = level.getBiome(POS);
                AirData.Profile p = AirData.of(biome);
                r += p.r() * p.tint();
                g += p.g() * p.tint();
                b += p.b() * p.tint();
                t += p.tint();
                d += p.fogDistance();
                h += p.haze();
                m += p.mist();
                sr += p.stormR() * p.storm();
                sg += p.stormG() * p.storm();
                sb += p.stormB() * p.storm();
                ss += p.storm();
                sf += p.storm() > 0f ? p.stormFog() : 1f;
                sh += p.storm() > 0f ? p.stormHaze() : 1f;
                boolean water = biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER)
                        || biome.is(BiomeTags.IS_BEACH) || biome.value().getBaseTemperature() < 0.95f
                        && biome.value().getModifiedClimateSettings().downfall() > 0.7f;
                w += water ? 1f : 0f;
            }
            // The camera's biome and its profile, logged when it changes (support logs and tests).
            // 0.16.8 (PF-ATM-4): compared by holder (registry holders are unique), so no id string per sample.
            Holder<Biome> hereBiome = level.getBiome(at);
            if (hereBiome != lastBiome) {
                lastBiome = hereBiome;
                String here = hereBiome.unwrapKey().map(k -> k.location().toString()).orElse("?");
                AirData.Profile p = AirData.of(hereBiome);
                Atmosphera.LOGGER.info("[air] {}: tint {} fog distance {} haze {} mist {}", here, p.tint(), p.fogDistance(),
                        p.haze(), p.mist());
            }
            float n = RING.length;
            tT = t / n;
            if (t > 1e-4f) {
                tR = r / t;
                tG = g / t;
                tB = b / t;
            }
            tD = d / n;
            tH = h / n;
            tM = m / n;
            tWet = w / n;
            tS = ss / n;
            if (ss > 1e-4f) {
                tSR = sr / ss;
                tSG = sg / ss;
                tSB = sb / ss;
            }
            tSF = sf / n;
            tSH = sh / n;
        }
        float dt = (float) Math.min(0.25, Math.max(0.0, AtmosClock.deltaSeconds()));
        float k = arrived ? 1f : 1f - (float) Math.exp(-dt / 3f);
        arrived = false;
        tintR += (tR - tintR) * k;
        tintG += (tG - tintG) * k;
        tintB += (tB - tintB) * k;
        tint += (tT - tint) * k;
        distance += (tD - distance) * k;
        haze += (tH - haze) * k;
        mist += (tM - mist) * k;
        wet += (tWet - wet) * k;
        if (storm < 0.01f) {
            // 0.18.7: no storm land around until now: start from its color, not from black or the last desert's.
            stormR = tSR;
            stormG = tSG;
            stormB = tSB;
        }
        storm += (tS - storm) * k;
        stormR += (tSR - stormR) * k;
        stormG += (tSG - stormG) * k;
        stormB += (tSB - stormB) * k;
        stormFog += (tSF - stormFog) * k;
        stormHaze += (tSH - stormHaze) * k;
    }

    /**
     * 0.12.0: how much a sandstorm (a rain spell over dry sandy biomes with a storm profile) shapes the air now, 0..1,
     * from the rain's wetness and the share of storm biomes around. The weather mod draws the blowing sand.
     * 0.18.7: while a weather mod draws it (Stratos 0.7.0, {@link SandSignal}), its level counts instead, so the fog rises
     * and falls with the grains; only where there is a storm profile to take a color from.
     */
    public static float sandstorm(float wetness) {
        long frame = AtmosClient.frame();
        return SandSignal.live(frame) ? SandSignal.level(frame) * profileShare() : Math.min(1f, storm * wetness * 1.25f);
    }

    /** 0.18.7: 1 where enough of the land around has a storm profile, 0 where none has. */
    private static float profileShare() {
        return smoothstep(0.02f, 0.25f, storm);
    }

    /** 0.12.0: the distant haze's extra thickness in a sandstorm (1 = none). */
    static float stormHazeScale(float wetness) {
        return 1f + (stormHaze - 1f) * sandstorm(wetness);
    }

    /**
     * 0.20.1: how much of a whiteout the air is, 0 to 1.5: what the weather mod's snow states ({@link SnowSignal}; Stratos 0.8.0)
     * times the option. 0 without such a mod: vanilla's snow says nothing about how heavy it is.
     */
    static float whiteout() {
        return SnowSignal.level(AtmosClient.frame()) * AtmospheraConfig.whiteout.get().floatValue();
    }

    /** 0.20.1: the share of the fog's distance left in a whiteout: under half at its full strength. */
    static float whiteoutDistance(float whiteout) {
        return 1f - 0.55f * whiteout;
    }

    /** 0.20.1: the share of the fog's start left in a whiteout: it begins close by and thickens gradually, without an edge. */
    static float whiteoutStart(float whiteout) {
        return 1f - 0.9f * Math.min(1f, whiteout);
    }

    private static void fogColor(ViewportEvent.ComputeFogColor event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        Camera camera = event.getCamera();
        if (!applies(camera, level)) {
            return;
        }
        update(level, camera);
        float strength = AtmospheraConfig.biomeFog.get().floatValue();
        float a = Math.min(1f, tint * strength);
        float red = event.getRed() + (tintR * brightness(event) - event.getRed()) * a;
        float green = event.getGreen() + (tintG * brightness(event) - event.getGreen()) * a;
        float blue = event.getBlue() + (tintB * brightness(event) - event.getBlue()) * a;
        float rainFog = AtmospheraConfig.rainFog.get().floatValue();
        float sandFog = AtmospheraConfig.sandFog.get().floatValue();
        if (rainFog > 0f || sandFog > 0f) {
            // Rain and thunder gray the fog (towards its own brightness).
            float partial = (float) event.getPartialTick();
            float wetNow = Wetness.now(level, partial);
            float gray = Math.min(1f, (0.5f * wetNow + 0.2f * level.getThunderLevel(partial)) * rainFog);
            float l = 0.3f * red + 0.59f * green + 0.11f * blue;
            // 0.12.0: in a sandstorm the fog turns the storm profile's sand color instead of gray.
            float sand = Math.min(1f, sandstorm(wetNow) * sandFog);
            float bright = brightness(event);
            red += (l - red) * gray * (1f - sand);
            green += (l - green) * gray * (1f - sand);
            blue += (l - blue) * gray * (1f - sand);
            red += (stormR * bright - red) * sand * 0.85f;
            green += (stormG * bright - green) * sand * 0.85f;
            blue += (stormB * bright - blue) * sand * 0.85f;
        }
        float white = Math.min(1f, whiteout());
        if (white > 0f) {
            // 0.20.1: a blizzard whitens the fog at the fog's own brightness, so nights stay dark.
            float bright = brightness(event);
            red += (0.93f * bright - red) * white * 0.85f;
            green += (0.96f * bright - green) * white * 0.85f;
            blue += (bright - blue) * white * 0.85f;
        }
        // 0.19.0 (ATMOS-007)
        event.setRed(clamp01(red));
        event.setGreen(clamp01(green));
        event.setBlue(clamp01(blue));
    }

    /** The fog color's own brightness (day/night): the biome color is scaled to it, so nights stay dark. */
    private static float brightness(ViewportEvent.ComputeFogColor event) {
        float max = Math.max(event.getRed(), Math.max(event.getGreen(), event.getBlue()));
        return Math.min(1f, max * 1.15f);
    }

    private static void renderFog(ViewportEvent.RenderFog event) {
        if (event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        Camera camera = event.getCamera();
        if (!applies(camera, level)) {
            mistNow = 0f; // 0.19.0: under water or in the Nether the last dawn's mist stayed, and a fogbow with it
            return;
        }
        if (event.getFogShape() != FogShape.CYLINDER && event.getFogShape() != FogShape.SPHERE) {
            return;
        }
        float partial = (float) event.getPartialTick();
        float scale = 1f + (distance - 1f) * AtmospheraConfig.biomeFog.get().floatValue();
        float wetNow = Wetness.now(level, partial);
        scale *= 1f - (0.35f * wetNow + 0.2f * level.getThunderLevel(partial)) * AtmospheraConfig.rainFog.get().floatValue();
        float sandFog = AtmospheraConfig.sandFog.get().floatValue();
        if (sandFog > 0f) {
            // 0.12.0: a sandstorm closes the fog in to the storm profile's distance.
            scale *= Math.max(0.05f, 1f + (stormFog - 1f) * Math.min(1.5f, sandstorm(wetNow) * sandFog));
            // 0.18.7: Stratos then leaves the distance to this fog (one haze, not two).
            SandSignal.setFogShare(AtmosClient.frame(), profileShare() * Math.min(1f, sandFog));
        }
        // 0.20.1: an option of its own, so it does not follow "Weather fog". The share: one haze, as with the sand.
        scale *= whiteoutDistance(whiteout());
        SnowSignal.setFogShare(AtmosClient.frame(), AtmospheraConfig.whiteout.get().floatValue());
        float mistOption = AtmospheraConfig.dawnMist.get().floatValue();
        if (mistOption > 0f) {
            // Dawn mist: from just before sunrise until the sun is about 20 degrees up, low over wet ground.
            float dawn = dawn(level.getDayTime());
            float low = 1f - smoothstep(64f, 110f, (float) camera.getPosition().y);
            float m = dawn * low * wet * Math.min(1.5f, mist) * mistOption;
            mistNow = Math.min(1f, m);
            scale *= 1f - 0.6f * Math.min(1f, m);
        } else {
            mistNow = 0f;
        }
        if (Math.abs(scale - 1f) < 0.002f) {
            return;
        }
        // 0.19.0 (ATMOS-007): biome fog at 200% took a dense biome's distance below zero
        scale = Math.max(0.03f, scale);
        float far = event.getFarPlaneDistance();
        event.setNearPlaneDistance(Math.min(event.getNearPlaneDistance() * scale, far * scale * 0.9f) * whiteoutStart(whiteout()));
        event.setFarPlaneDistance(far * scale);
        event.setCanceled(true);
    }

    /** How far the morning mist is there, 0 to 1. 0.20.0 (CN-ATM-5): a day time below 0 gave mist all day. */
    static float dawn(long dayTime) {
        long time = Math.floorMod(dayTime, 24000L);
        return time > 22500L ? (time - 22500L) / 1500f : time < 2500L ? 1f - time / 2500f : 0f;
    }
}
