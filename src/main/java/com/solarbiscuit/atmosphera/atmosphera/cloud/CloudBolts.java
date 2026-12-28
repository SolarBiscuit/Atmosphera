package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.lib.util.AtmosMath;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;

/**
 * Lightning inside the clouds (0.25.11): each bolt that strikes near the player lights the clouds round the place it came from, for the few
 * flashes of about half a second. Off with the game's "Hide Lightning Flashes". The two newest bolts count.
 */
final class CloudBolts {
    static final int MOST = 2;
    /** Seconds after which nothing of a bolt is left. */
    static final double LASTS = 0.9;
    /** Where in the clouds it is brightest, as a share of their depth. */
    private static final float HEIGHT = 0.35f;

    private static final double[] X = new double[MOST];
    private static final double[] Z = new double[MOST];
    private static final long[] SINCE = new long[MOST];
    private static final int[] SEED = new int[MOST];
    private static int next;
    /** For tests: one bolt that stays, blocks from the camera; NaN for none. */
    private static double heldX = Double.NaN;
    private static double heldZ;

    private CloudBolts() {
    }

    static void seen(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() && event.getEntity() instanceof LightningBolt bolt) {
            strike(bolt.getX(), bolt.getZ(), bolt.getId(), System.nanoTime());
        }
    }

    static void strike(double x, double z, int seed, long now) {
        X[next] = x;
        Z[next] = z;
        SEED[next] = seed;
        SINCE[next] = now | 1L; // never 0, which is "none"
        next = (next + 1) % MOST;
    }

    static void hold(double x, double z) {
        heldX = x;
        heldZ = z;
    }

    /** How bright a bolt's light is, 0..1, so many seconds after it struck: two to four flashes, each gone in a tenth of a second. */
    static float flash(double seconds, int seed) {
        if (seconds < 0.0 || seconds >= LASTS) {
            return 0f;
        }
        int bits = seed * 0x9E3779B1;
        double bright = pulse(seconds, 1.0);
        double at = 0.0;
        for (int i = 0; i < 1 + (bits >>> 30); i++) {
            at += 0.07 + 0.11 * (bits >>> 4 + 5 * i & 31) / 31.0;
            bright += pulse(seconds - at, 0.45 + 0.4 * (bits >>> 6 + 5 * i & 31) / 31.0);
        }
        // ends at nothing, not at a step
        return (float) Math.min(1.0, bright) * (1f - AtmosMath.smoothstep((float) LASTS - 0.2f, (float) LASTS, (float) seconds));
    }

    private static double pulse(double seconds, double strength) {
        return seconds < 0.0 ? 0.0 : strength * Math.exp(-seconds / 0.07);
    }

    /** Fills xyz (blocks from the camera) and strength of each; true if any is there. */
    static boolean fill(float[] out, Vec3 camera, double baseY, float strength, long now) {
        java.util.Arrays.fill(out, 0f);
        if (strength <= 0f || Minecraft.getInstance().options.hideLightningFlash().get()) {
            return false;
        }
        boolean any = false;
        for (int i = 0; i < MOST; i++) {
            float bright = SINCE[i] == 0L ? 0f : flash((now - SINCE[i]) / 1e9, SEED[i]) * strength;
            if (bright > 0.002f) {
                put(out, i, X[i] - camera.x, baseY - camera.y, Z[i] - camera.z, bright);
                any = true;
            }
        }
        if (!Double.isNaN(heldX)) {
            put(out, 0, heldX, baseY - camera.y, heldZ, strength);
            any = true;
        }
        return any;
    }

    private static void put(float[] out, int i, double x, double base, double z, float bright) {
        out[4 * i] = (float) x;
        out[4 * i + 1] = (float) base + HEIGHT * CloudPass.THICKNESS;
        out[4 * i + 2] = (float) z;
        out[4 * i + 3] = bright;
    }

    static void forget() {
        java.util.Arrays.fill(SINCE, 0L);
        heldX = Double.NaN;
    }
}
