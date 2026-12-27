package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.mix;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.smoothstep;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.unit;

import com.solarbiscuit.atmosphera.lib.world.Weather;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Draws one cloud map (0.23.0): the whole sky round the player at one moment, decided once per column of air, so that the
 * clouds, their light, their shadows and their reflection cannot disagree.
 * <p>
 * A map has {@link #SIZE}² cells of {@link #CELL} blocks in air coordinates ({@link CloudClimate}). Each cell holds, as
 * bytes: cover, type (0 a flat sheet, 0.25 rolls, 0.5 heaps, 1 storm towers), top height (0..1 of the deck's thickness)
 * and rain. A cell's place in the buffer is its number modulo the size, so two maps made for different places hold their
 * common cells in the same spots with the same values.
 * <p>
 * Fair-weather clouds are drawn one by one: each has a place, a size and a life of about half an hour in which it grows and
 * fades. Sheets, rain decks and storms come from the climate, worked out at every eighth cell.
 * <p>
 * One instance per thread; it keeps about 2 MB of working memory. No game objects, no allocation per map.
 */
public final class CloudBuilder {
    public static final int SIZE = 512;
    public static final int CELL = 24;
    public static final int BYTES = SIZE * SIZE * 4;
    /** Cells between two climate nodes; windows start at multiples of {@link #SNAP} cells, so nodes never move. */
    private static final int NODE = 8;
    static final int SNAP = 16;
    /** Nodes beyond the window's edge, for clouds whose middle lies outside it. */
    private static final int MARGIN = 4;
    private static final int NODES = SIZE / NODE + 1 + 2 * MARGIN;
    /** Seconds a fair-weather cloud lives, at the ordinary speed of change. */
    private static final float LIFE_MIN = 1500f;
    private static final float LIFE_MAX = 2300f;

    /** The dampness of the land's biome at a place in the world, 0..1; 0.5 is ordinary or unknown land. Any thread. */
    @FunctionalInterface
    public interface Biomes {
        Biomes NONE = (x, z, seconds) -> 0.5f;

        float wetness(double worldX, double worldZ, double seconds);
    }

    /**
     * What a map is made from. {@code cellX}, {@code cellZ}: the window's first cell, a multiple of {@link #SNAP};
     * {@code cells}: the weather mod's state, for its regional showers, or null.
     */
    public record Input(long seed, double seconds, double driftX, double driftZ, long cellX, long cellZ,
                        CloudClimate.Front front, Weather.State cells, CloudClimate.Settings settings, Biomes biomes) {
    }

    private final float[] mass = new float[SIZE * SIZE];
    private final float[] tall = new float[SIZE * SIZE];
    private final float[] share = new float[NODES * NODES];
    private final float[] cover = new float[NODES * NODES];
    private final float[] type = new float[NODES * NODES];
    private final float[] top = new float[NODES * NODES];
    private final float[] rain = new float[NODES * NODES];
    private final float[] storm = new float[NODES * NODES];
    private final float[] row = new float[NODES * 5];
    private long cellX;
    private long cellZ;
    private float meanCover;
    private float highest;

    /** The top of the last map's highest cloud, 0..1 of the deck's thickness: above it there is nothing to look for. */
    public float highest() {
        return highest;
    }

    /** The mean cover of the last map, 0..1. */
    public float meanCover() {
        return meanCover;
    }

    /** The window's first cell for a camera at an air coordinate: the camera is within {@link #SNAP} cells of the middle. */
    public static long origin(double air) {
        return Math.floorDiv((long) Math.floor(air / CELL) - SIZE / 2 + SNAP / 2, SNAP) * (long) SNAP;
    }

    /** Draws the map into {@code out} ({@link #BYTES} from position 0; the position is not moved). */
    public void build(Input in, ByteBuffer out) {
        cellX = in.cellX;
        cellZ = in.cellZ;
        climate(in);
        Arrays.fill(mass, 0f);
        Arrays.fill(tall, 0f);
        float size = Math.max(0.25f, in.settings.size());
        CloudClimate.Kinds kinds = in.settings.kinds();
        clouds(in, 0x3C6EF372L, 430.0 * size, 95f * size, 285f * size, true, kinds.heaps());
        if (kinds.small() > 0f) {
            clouds(in, 0x1F83D9ABL, 230.0 * size, 36f * size, 90f * size, false, kinds.small());
        }
        combine(out);
    }

    private void climate(Input in) {
        CloudClimate.Settings s = in.settings;
        CloudClimate.Front front = in.front;
        float wet = clamp01(front.front() * s.weather());
        boolean regional = in.cells != null && in.cells.contrast() > 0f;
        for (int nz = 0; nz < NODES; nz++) {
            double airZ = (cellZ + (long) (nz - MARGIN) * NODE) * (double) CELL;
            for (int nx = 0; nx < NODES; nx++) {
                double airX = (cellX + (long) (nx - MARGIN) * NODE) * (double) CELL;
                double worldX = airX + in.driftX;
                double worldZ = airZ + in.driftZ;
                int n = nz * NODES + nx;
                float damp = CloudClimate.damp(in.seed, airX, airZ, in.seconds * s.change());
                float wetness = in.biomes.wetness(worldX, worldZ, in.seconds);
                share[n] = CloudClimate.share(damp, wetness, s);
                float here = 0f;
                if (wet > 0f) {
                    here = regional ? Weather.intensityAt(in.cells, worldX, worldZ, in.seconds, front.rain())
                            : clamp01(front.rain() * (0.85f + 0.3f * CloudClimate.noise2(airX / 900.0, airZ / 900.0, in.seed ^ 77L)));
                }
                // rain has a closed deck over it, a drizzle one with thin places
                float deck = wet * lerp(0.6f, 1f, smoothstep(0f, 0.35f, here)) * s.kinds().rainDeck();
                float sheet = CloudClimate.sheet(damp, wetness, s);
                float tower = wet * front.storm() * smoothstep(0.5f, 0.85f, here) * s.kinds().towers();
                float deckShare = deck / (deck + sheet * (1f - deck) + 1e-4f);
                cover[n] = 1f - (1f - deck) * (1f - sheet);
                type[n] = lerp(lerp(0.25f, 0.08f, deckShare), 1f, tower);
                top[n] = clamp01(lerp(lerp(0.17f, 0.3f + 0.25f * here, deckShare), 0.95f, tower) * s.thickness());
                rain[n] = wet * here;
                storm[n] = tower;
            }
        }
    }

    /** One of the climate's fields at an air coordinate, between its four nodes. */
    private float at(float[] field, double airX, double airZ) {
        double u = airX / (NODE * CELL);
        double v = airZ / (NODE * CELL);
        long nodeX = (long) Math.floor(u);
        long nodeZ = (long) Math.floor(v);
        // the fractions before the window's place comes in, so that every window gets the same bits
        float fx = (float) (u - nodeX);
        float fz = (float) (v - nodeZ);
        int x = (int) Math.max(0L, Math.min(NODES - 2L, nodeX - cellX / NODE + MARGIN));
        int z = (int) Math.max(0L, Math.min(NODES - 2L, nodeZ - cellZ / NODE + MARGIN));
        int n = z * NODES + x;
        return lerp(lerp(field[n], field[n + 1], fx), lerp(field[n + NODES], field[n + NODES + 1], fx), fz);
    }

    /** One population of heap clouds: at most one per square of {@code pitch} blocks. {@code much}: the player's share of them, 1 the default. */
    private void clouds(Input in, long salt, double pitch, float smallest, float largest, boolean big, float much) {
        double reach = largest * 2.1; // the farthest billow of the largest storm tower
        long firstX = (long) Math.floor((cellX * (double) CELL - reach) / pitch);
        long lastX = (long) Math.floor(((cellX + SIZE) * (double) CELL + reach) / pitch);
        long firstZ = (long) Math.floor((cellZ * (double) CELL - reach) / pitch);
        long lastZ = (long) Math.floor(((cellZ + SIZE) * (double) CELL + reach) / pitch);
        long seed = mix(in.seed ^ salt * 0x9E3779B97F4A7C15L);
        double seconds = in.seconds * Math.max(0.01f, in.settings.change());
        float thick = in.settings.thickness();
        for (long cz = firstZ; cz <= lastZ; cz++) {
            for (long cx = firstX; cx <= lastX; cx++) {
                long h = mix(cx * 0x9E3779B97F4A7C15L ^ cz * 0xC2B2AE3D27D4EB4FL ^ seed);
                double age = seconds / lerp(LIFE_MIN, LIFE_MAX, unit(h)) + unit(mix(h + 1));
                double generation = Math.floor(age);
                float u = (float) (age - generation);
                // grows for over a third of its life, stands, and fades again
                float life = smoothstep(0f, 0.38f, u) * (1f - smoothstep(0.62f, 1f, u));
                if (life <= 0f) {
                    continue;
                }
                long g = mix(h ^ (long) generation * 0xD6E8FEB86659FD93L);
                double x = (cx + 0.5 + 0.8 * (unit(mix(g + 1)) - 0.5)) * pitch;
                double z = (cz + 0.5 + 0.8 * (unit(mix(g + 2)) - 0.5)) * pitch;
                // the damper the air, the more of them there are: each has its own threshold, passed gradually
                float needs = unit(mix(g + 3));
                float tower = big ? at(storm, x, z) : 0f;
                // a storm's towers stand whatever the player wants of fair-weather clouds
                float strength = life * smoothstep(needs, needs + 0.32f, at(share, x, z) * 1.32f * lerp(much, Math.max(1f, much), tower));
                if (strength < 0.0005f) {
                    continue; // so little that several billows on one spot still start below one step of a byte
                }
                float r = unit(mix(g + 4));
                r = 0.45f * r + 0.55f * r * r;
                float radius = lerp(smallest, largest, r) * (0.5f + 0.5f * (float) Math.sqrt(strength)) * (1f + 0.4f * tower);
                float height = big ? lerp(0.26f, 0.5f, unit(mix(g + 5))) + 0.24f * r : lerp(0.1f, 0.22f, unit(mix(g + 5)));
                height = clamp01(lerp(height, 1f, tower) * (0.5f + 0.5f * strength) * thick);
                // a few billows round a middle one, not a disc
                splat(x, z, radius * 0.8f, strength, height);
                int billows = 2 + (int) (unit(mix(g + 6)) * 3f);
                double turn = unit(mix(g + 7)) * Math.PI * 2.0;
                for (int k = 0; k < billows; k++) {
                    long b = mix(g + 16 + k);
                    double angle = turn + k * 2.4;
                    double off = radius * (0.45 + 0.35 * unit(b));
                    splat(x + Math.cos(angle) * off, z + Math.sin(angle) * off, radius * (0.42f + 0.26f * unit(mix(b))),
                            strength, height * 0.78f);
                }
            }
        }
    }

    /** Adds one round billow, thickest in its middle. */
    private void splat(double x, double z, float radius, float strength, float height) {
        int x0 = (int) Math.max(0L, (long) Math.ceil((x - radius) / CELL - 0.5) - cellX);
        int x1 = (int) Math.min(SIZE - 1L, (long) Math.floor((x + radius) / CELL - 0.5) - cellX);
        int z0 = (int) Math.max(0L, (long) Math.ceil((z - radius) / CELL - 0.5) - cellZ);
        int z1 = (int) Math.min(SIZE - 1L, (long) Math.floor((z + radius) / CELL - 0.5) - cellZ);
        float inverse = 1f / (radius * radius);
        for (int j = z0; j <= z1; j++) {
            float dz = (float) ((cellZ + j + 0.5) * CELL - z);
            float left = 1f - dz * dz * inverse;
            for (int i = x0; i <= x1; i++) {
                float dx = (float) ((cellX + i + 0.5) * CELL - x);
                float w = left - dx * dx * inverse;
                if (w > 0f) {
                    w = w * w * strength;
                    int n = j * SIZE + i;
                    mass[n] += w;
                    tall[n] += w * height;
                }
            }
        }
    }

    private void combine(ByteBuffer out) {
        double sum = 0.0;
        float most = 0f;
        for (int j = 0; j < SIZE; j++) {
            // the climate's fields on this row of cells, still at their nodes along x
            int nz = j / NODE + MARGIN;
            float fz = (j % NODE + 0.5f) / NODE;
            for (int nx = 0; nx < NODES; nx++) {
                int n = nz * NODES + nx;
                row[nx * 5] = lerp(cover[n], cover[n + NODES], fz);
                row[nx * 5 + 1] = lerp(type[n], type[n + NODES], fz);
                row[nx * 5 + 2] = lerp(top[n], top[n + NODES], fz);
                row[nx * 5 + 3] = lerp(rain[n], rain[n + NODES], fz);
                row[nx * 5 + 4] = lerp(storm[n], storm[n + NODES], fz);
            }
            int outRow = (int) (cellZ + j & SIZE - 1) * SIZE;
            for (int i = 0; i < SIZE; i++) {
                int nx = (i / NODE + MARGIN) * 5;
                float fx = (i % NODE + 0.5f) / NODE;
                float sheet = lerp(row[nx], row[nx + 5], fx);
                float m = mass[j * SIZE + i];
                float heap = 0f;
                float heapTop = 0f;
                if (m > 0f) {
                    float q = 2.4f * m;
                    heap = Math.min(1f, 1.15f * q / (1f + q));
                    float full = Math.min(1f, m);
                    heapTop = tall[j * SIZE + i] / m * (0.28f + 0.72f * full * (2f - full));
                }
                float c = 1f - (1f - heap) * (1f - sheet);
                float heapWeight = heap * (1f - 0.7f * sheet);
                float kind = (heapWeight * (0.5f + 0.5f * lerp(row[nx + 4], row[nx + 9], fx)) + sheet * lerp(row[nx + 1], row[nx + 6], fx)
                        + 1e-4f * 0.5f) / (heapWeight + sheet + 1e-4f);
                float high = lerp(heapTop, Math.max(heapTop, lerp(row[nx + 2], row[nx + 7], fx)), sheet);
                float wet = lerp(row[nx + 3], row[nx + 8], fx);
                sum += c;
                if (c > 0.04f && high > most) {
                    most = high;
                }
                int at = (outRow + (int) (cellX + i & SIZE - 1)) * 4;
                out.put(at, (byte) (int) (c * 255f + 0.5f));
                out.put(at + 1, (byte) (int) (clamp01(kind) * 255f + 0.5f));
                out.put(at + 2, (byte) (int) (clamp01(high) * 255f + 0.5f));
                out.put(at + 3, (byte) (int) (clamp01(wet) * 255f + 0.5f));
            }
        }
        meanCover = (float) (sum / (SIZE * SIZE));
        highest = clamp01(most + 0.01f);
    }
}
