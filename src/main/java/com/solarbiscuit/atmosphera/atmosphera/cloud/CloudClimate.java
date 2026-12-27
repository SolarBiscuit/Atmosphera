package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.mix;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.unit;

import com.solarbiscuit.atmosphera.lib.world.Weather;

/**
 * The rules of the sky (0.23.0 "Cloud map"): which clouds belong to a place, a time and the weather. Pure functions of
 * their arguments, with no game objects behind them, so every player on a server gets the same sky and a test can check
 * the rules without a game.
 * <p>
 * Places are in <em>air coordinates</em>: the world's, less the drift. The air moves over the world, and what lives in it
 * (clouds, damp and dry regions) keeps its air coordinates, so drifting changes no value.
 */
public final class CloudClimate {
    /** Seconds the weather's clouds need to arrive, and to leave again. */
    static final float ARRIVE = 30f;
    static final float LEAVE = 60f;
    /** Seconds before a forecast rain at which its clouds start to gather. */
    static final float GATHER = 90f;
    /** The most of a coming rain's cloud there can be before it rains. */
    static final float GATHERED = 0.6f;
    /** Blocks a second the air drifts at speed 1, and how far to the side it swings, over how long. */
    static final double DRIFT = 2.5;
    static final double SWING = 420.0;
    static final double SWING_SECONDS = 1700.0;

    private CloudClimate() {
    }

    /**
     * What a player can choose. Every value 1 is the default look. {@code gather}: clouds come before a forecast rain;
     * {@code seed}: another number, another arrangement (0: the world's own).
     */
    public record Settings(float amount, float thickness, float size, float drift, float change, float weather,
                           float biomes, Kinds kinds, boolean gather, int seed) {
        public static final Settings DEFAULT = new Settings(1f, 1f, 1f, 1f, 1f, 1f, 1f);

        public Settings(float amount, float thickness, float size, float drift, float change, float weather, float biomes) {
            this(amount, thickness, size, drift, change, weather, biomes, Kinds.ALL, true, 0);
        }
    }

    /** How much there is of each kind of cloud (0.25.0): 1 the default, 0 none. */
    public record Kinds(float heaps, float small, float sheets, float rainDeck, float towers) {
        public static final Kinds ALL = new Kinds(1f, 1f, 1f, 1f, 1f);
    }

    /**
     * The weather's clouds at one moment: {@code front} 0..1 how much of them is there, {@code rain} how heavy the
     * weather is that they belong to, {@code storm} how much of it is thunderstorm. They change at limited rates
     * ({@link #step}), however suddenly the weather does.
     */
    public record Front(float front, float rain, float storm) {
        public static final Front NONE = new Front(0f, 0f, 0f);
    }

    /** What the weather service says now, as the front's target. Times are in seconds; negative ones are unknown. */
    public record Forecast(boolean raining, boolean storming, float intensity, float nextIntensity, boolean nextStorm,
                           float toChange, float toStorm, float since) {
        public static final Forecast DRY = new Forecast(false, false, 0f, 0f, false, -1f, -1f, -1f);

        /** The same weather with nothing known of what comes. */
        Forecast blind() {
            return new Forecast(raining, storming, intensity, 0f, false, -1f, -1f, since);
        }
    }

    /** The front this weather leads to: all of it in rain, a part shortly before a forecast rain, none otherwise. */
    static Front target(Forecast f) {
        if (f.raining) {
            float storm = f.storming ? 1f : f.toStorm >= 0f ? 0.7f * (1f - smoothstep(0f, GATHER, f.toStorm)) : 0f;
            return new Front(1f, clamp01(f.intensity), storm);
        }
        if (f.toChange >= 0f && f.nextIntensity > 0f) {
            float near = GATHERED * (1f - smoothstep(0f, GATHER, f.toChange));
            return new Front(near, clamp01(f.nextIntensity), f.nextStorm ? 0.5f * near : 0f);
        }
        return new Front(0f, 0f, 0f);
    }

    /**
     * The front for someone who sees the sky for the first time now. With the time the weather has lasted, it is where
     * the others see it; without, the weather is taken as settled.
     */
    public static Front enter(Forecast f) {
        Front to = target(f);
        if (f.since < 0f) {
            return to;
        }
        if (f.raining) {
            return new Front(Math.max(clamp01(f.since / ARRIVE), Math.min(GATHERED, to.front)), to.rain, to.storm);
        }
        float left = clamp01(1f - f.since / LEAVE);
        return left > to.front ? new Front(left, Math.max(to.rain, 0.6f), 0f) : to;
    }

    /** The front {@code seconds} later. */
    public static Front step(Front from, Forecast f, float seconds) {
        Front to = target(f);
        float dt = Math.max(0f, seconds);
        float front = towards(from.front, to.front, dt / ARRIVE, dt / LEAVE);
        // clouds that leave keep their kind: only what arrives says how heavy they are
        float rain = to.front > 0f ? towards(from.front <= 0f ? to.rain : from.rain, to.rain, dt / 20f, dt / 20f)
                : front > 0f ? from.rain : 0f;
        return new Front(front, rain, towards(from.storm, to.storm, dt / ARRIVE, dt / LEAVE));
    }

    private static float towards(float from, float to, float up, float down) {
        return to > from ? Math.min(to, from + up) : Math.max(to, from - down);
    }

    /**
     * How far the air has drifted (blocks) after {@code seconds} of world time: a steady drift along {@code heading},
     * swinging slowly to both sides. A closed form, so it needs no history and is the same for everyone.
     */
    public static void drift(double heading, double seconds, double speed, double[] out) {
        double along = DRIFT * speed * seconds;
        double across = SWING * speed * Math.sin(seconds * 2.0 * Math.PI / SWING_SECONDS);
        double x = Math.cos(heading);
        double z = Math.sin(heading);
        out[0] = x * along - z * across;
        out[1] = z * along + x * across;
    }

    /** The dampness of the air at a place, 0..1 (0.5 on average): large regions that change over an hour and more. */
    static float damp(long seed, double airX, double airZ, double seconds) {
        double t = seconds / 4200.0;
        float n = 0.62f * noise3(airX / 4600.0, airZ / 4600.0, t, seed)
                + 0.38f * noise3(airX / 1700.0 + 31.0, airZ / 1700.0 - 17.0, t * 1.5, seed ^ 0x5851F42D4C957F2DL);
        // two octaves of value noise stay close to their middle: stretched so that dry and damp regions both exist
        return clamp01(0.5f + (n - 0.5f) * 1.7f);
    }

    /** The share of possible fair-weather clouds that exist: in damp air most, in dry air few. */
    static float share(float damp, float wetness, Settings s) {
        float base = lerp(0.2f, 1f, smoothstep(0.1f, 0.85f, damp));
        // a jungle gathers clouds, a desert loses them; 0.5 is ordinary land
        float w = clamp01(wetness);
        float biome = lerp(1f, w < 0.5f ? lerp(0.3f, 1f, w * 2f) : lerp(1f, 1.3f, w * 2f - 1f), clamp01(s.biomes));
        return clamp01(base * biome * s.amount);
    }

    /** The cover of a flat sheet in dry weather: only in the dampest air, unless the player asks for more. */
    static float sheet(float damp, float wetness, Settings s) {
        float wanted = s.kinds.sheets;
        float drier = 0.35f * Math.max(0f, wanted - 1f);
        return 0.85f * smoothstep(0.72f - drier, 0.95f - drier, damp) * Math.min(1f, wanted) * Math.min(1f, s.amount)
                * smoothstep(0.1f, 0.5f, wetness);
    }

    /** Value noise in three dimensions, 0..1, one lattice point per unit. */
    static float noise3(double x, double y, double z, long seed) {
        long zi = (long) Math.floor(z);
        float fz = (float) (z - zi);
        fz = fz * fz * (3f - 2f * fz);
        return lerp(noise2(x, y, seed ^ zi * 0xD6E8FEB86659FD93L), noise2(x, y, seed ^ (zi + 1) * 0xD6E8FEB86659FD93L), fz);
    }

    static float noise2(double x, double y, long seed) {
        long xi = (long) Math.floor(x);
        long yi = (long) Math.floor(y);
        float fx = (float) (x - xi);
        float fy = (float) (y - yi);
        fx = fx * fx * (3f - 2f * fx);
        fy = fy * fy * (3f - 2f * fy);
        return lerp(lerp(lattice(xi, yi, seed), lattice(xi + 1, yi, seed), fx),
                lerp(lattice(xi, yi + 1, seed), lattice(xi + 1, yi + 1, seed), fx), fy);
    }

    static float lattice(long x, long y, long seed) {
        return unit(mix(x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ seed));
    }

    /** The forecast in a reading of the weather service. */
    public static Forecast forecast(Weather.Sample w, float since) {
        boolean raining = w.type != Weather.Type.CLEAR && w.intensity > 0f;
        return new Forecast(raining, raining && w.type == Weather.Type.STORM, w.intensity,
                w.next == Weather.Type.CLEAR ? 0f : w.nextIntensity, w.next == Weather.Type.STORM,
                w.ticksToChange < 0 ? -1f : w.ticksToChange / 20f, w.ticksToStorm < 0 ? -1f : w.ticksToStorm / 20f, since);
    }
}
