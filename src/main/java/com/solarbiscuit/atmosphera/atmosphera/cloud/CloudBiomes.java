package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;

import java.util.Arrays;

/**
 * What the client has seen of the land's climate (0.23.0): how damp the biome of each 128-block square is. Squares never
 * seen count as ordinary land, and a new one takes effect over a minute, so exploring moves no cloud.
 * <p>
 * The render thread looks ({@link #look}) and hands a copy to the map's thread ({@link #copyTo}); the copy answers
 * {@link #wetness}. Holds nothing of the level.
 */
final class CloudBiomes implements CloudBuilder.Biomes {
    private static final int REGION = 128;
    private static final int SIZE = 128;
    private static final long NOWHERE = Long.MIN_VALUE;
    private static final double EASE = 60.0;
    /** Squares read at most per look: a biome read is cheap, a thousand are not. */
    private static final int READS = 12;

    private final long[] place = new long[SIZE * SIZE];
    private final float[] damp = new float[SIZE * SIZE];
    private final double[] seen = new double[SIZE * SIZE];

    CloudBiomes() {
        forget();
    }

    void forget() {
        Arrays.fill(place, NOWHERE);
    }

    /** What is known counts in full from now on (the sky is drawn anew anyway). */
    void settle() {
        Arrays.fill(seen, Double.NEGATIVE_INFINITY);
    }

    void copyTo(CloudBiomes other) {
        System.arraycopy(place, 0, other.place, 0, place.length);
        System.arraycopy(damp, 0, other.damp, 0, damp.length);
        System.arraycopy(seen, 0, other.seen, 0, seen.length);
    }

    /** Reads the biomes of a few loaded squares round the camera that were not read before. Render thread. */
    void look(ClientLevel level, double cameraX, double cameraZ, int viewChunks, double seconds) {
        int cx = (int) Math.floor(cameraX / REGION);
        int cz = (int) Math.floor(cameraZ / REGION);
        int radius = Math.min(8, viewChunks * 16 / REGION + 1);
        int reads = 0;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                int x = cx + dx;
                int z = cz + dz;
                int i = slot(x, z);
                if (place[i] == key(x, z)) {
                    continue;
                }
                int blockX = x * REGION + REGION / 2;
                int blockZ = z * REGION + REGION / 2;
                ChunkAccess chunk = level.getChunkSource().getChunk(blockX >> 4, blockZ >> 4, ChunkStatus.FULL, false);
                if (chunk == null) {
                    continue;
                }
                damp[i] = damp(chunk.getNoiseBiome(blockX >> 2, 96 >> 2, blockZ >> 2).value());
                seen[i] = seconds;
                place[i] = key(x, z);
                if (++reads >= READS) {
                    return;
                }
            }
        }
    }

    /** 0.5 for plains, more for forests and jungles, little where it never rains. */
    private static float damp(Biome biome) {
        if (!biome.hasPrecipitation()) {
            return biome.getBaseTemperature() > 1f ? 0.05f : 0.3f;
        }
        return clamp01(0.3f + 0.5f * biome.getModifiedClimateSettings().downfall());
    }

    @Override
    public float wetness(double worldX, double worldZ, double seconds) {
        double u = worldX / REGION - 0.5;
        double v = worldZ / REGION - 0.5;
        int x = (int) Math.floor(u);
        int z = (int) Math.floor(v);
        float fx = (float) (u - x);
        float fz = (float) (v - z);
        fx = fx * fx * (3f - 2f * fx);
        fz = fz * fz * (3f - 2f * fz);
        return lerp(lerp(value(x, z, seconds), value(x + 1, z, seconds), fx),
                lerp(value(x, z + 1, seconds), value(x + 1, z + 1, seconds), fx), fz);
    }

    private float value(int x, int z, double seconds) {
        int i = slot(x, z);
        return place[i] != key(x, z) ? 0.5f : lerp(0.5f, damp[i], clamp01((float) ((seconds - seen[i]) / EASE)));
    }

    private static int slot(int x, int z) {
        return (z & SIZE - 1) * SIZE + (x & SIZE - 1);
    }

    private static long key(int x, int z) {
        return (long) x << 32 | z & 0xFFFFFFFFL;
    }
}
