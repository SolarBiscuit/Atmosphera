package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.NativeMemory;
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
import com.solarbiscuit.atmosphera.lib.gpu.Uploads;
import com.solarbiscuit.atmosphera.lib.util.AtmosMath;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * The billows (0.24.0): two blocks of noise that repeat without a seam, worked out once on a thread of its own when clouds
 * are first drawn. {@code shape} ({@link #SHAPE}³) has the round heads of a cloud, {@code detail} ({@link #DETAIL}³) the
 * wisps on them. Both are spread evenly over 0..1, so a share x of the volume lies below x and "cover" means cover.
 * 2.4 MB of video memory with their smaller copies for far clouds; nothing in the jar.
 */
public final class CloudNoise {
    static final int SHAPE = 128;
    static final int DETAIL = 32;

    record Made(byte[] shape, byte[] detail) {
    }

    private static Made made;
    /** 0.25.14 (AR-28): the number of the build whose result is wanted, 0 for none. */
    private static int wanted;
    private static int builds;
    private static int shapeTexture;
    private static int detailTexture;

    private CloudNoise() {
    }

    /** Uploads the noise once it is worked out; false until then. Render thread. */
    static boolean ready() {
        if (shapeTexture != 0) {
            return true;
        }
        int number = order();
        if (number != 0) {
            Thread thread = new Thread(() -> {
                long t0 = System.nanoTime();
                byte[] d = detail();
                byte[] s = shape();
                if (store(number, new Made(s, d))) {
                    Atmosphera.LOGGER.info("[Atmosphera] cloud noise made in {} ms", (System.nanoTime() - t0) / 1_000_000L);
                }
            }, "Atmosphera cloud noise");
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 2);
            thread.start();
        }
        Made blocks = take();
        if (blocks == null) {
            return false;
        }
        shapeTexture = upload("Atmosphera cloud shape", blocks.shape(), SHAPE);
        detailTexture = upload("Atmosphera cloud detail", blocks.detail(), DETAIL);
        return true;
    }

    /** The number of a build to start now, or 0 while one is on its way. */
    static synchronized int order() {
        return wanted != 0 ? 0 : (wanted = ++builds);
    }

    /** A finished build's result, unless the build was given up in the meantime: then it is dropped. */
    static synchronized boolean store(int number, Made result) {
        if (number != wanted) {
            return false;
        }
        made = result;
        return true;
    }

    /** The finished result, once; null until then. */
    static synchronized Made take() {
        Made result = made;
        if (result != null) {
            giveUp();
        }
        return result;
    }

    static synchronized void giveUp() {
        wanted = 0;
        made = null;
    }

    static int shapeTexture() {
        return shapeTexture;
    }

    static int detailTexture() {
        return detailTexture;
    }

    static void release() {
        if (shapeTexture != 0) {
            GpuResources.deleteTexture(shapeTexture);
            GpuResources.deleteTexture(detailTexture);
            shapeTexture = detailTexture = 0;
        }
        giveUp(); // a running thread ends by itself
    }

    private static int upload(String owner, byte[] voxels, int size) {
        int texture = GpuResources.texture(owner);
        ByteBuffer pixels = NativeMemory.alloc(voxels.length);
        int unit = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL13C.glActiveTexture(PostUnits.texture(2));
        int before = GL11C.glGetInteger(GL12C.GL_TEXTURE_BINDING_3D);
        try {
            pixels.put(0, voxels);
            GlCalls.bindTexture(GL12C.GL_TEXTURE_3D, texture);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR_MIPMAP_LINEAR);
            GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
            Uploads.begin(1);
            try {
                GlCalls.texImage3D(GL12C.GL_TEXTURE_3D, 0, GL30C.GL_R8, size, size, size, 0, GL11C.GL_RED,
                        GL11C.GL_UNSIGNED_BYTE, pixels);
            } finally {
                Uploads.end();
            }
            GL30C.glGenerateMipmap(GL12C.GL_TEXTURE_3D);
            GpuResources.textureBytes(texture, voxels.length * 8L / 7L);
        } finally {
            NativeMemory.free(pixels);
            GlCalls.bindTexture(GL12C.GL_TEXTURE_3D, before);
            GL13C.glActiveTexture(unit);
        }
        return texture;
    }

    /** Round heads of three sizes, broken up by smooth noise so that they do not look like a honeycomb. */
    public static byte[] shape() {
        int n = SHAPE;
        float[] v = new float[n * n * n];
        Cells large = new Cells(6, 0x51A7L);
        Cells middle = new Cells(12, 0x7C31L);
        Cells small = new Cells(24, 0x2E95L);
        for (int z = 0; z < n; z++) {
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    float px = (x + 0.5f) / n;
                    float py = (y + 0.5f) / n;
                    float pz = (z + 0.5f) / n;
                    float heads = 0.46f * large.head(px, py, pz) + 0.32f * middle.head(px, py, pz) + 0.22f * small.head(px, py, pz);
                    float smooth = 0.65f * smooth(px, py, pz, 4, 0x1B7L) + 0.35f * smooth(px, py, pz, 8, 0x94DL);
                    v[(z * n + y) * n + x] = heads * 0.8f + smooth * 0.36f;
                }
            }
        }
        return even(v);
    }

    /** Finer heads and holes for the edges. */
    public static byte[] detail() {
        int n = DETAIL;
        float[] v = new float[n * n * n];
        Cells large = new Cells(4, 0x3D11L);
        Cells small = new Cells(8, 0x68FBL);
        for (int z = 0; z < n; z++) {
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    float px = (x + 0.5f) / n;
                    float py = (y + 0.5f) / n;
                    float pz = (z + 0.5f) / n;
                    v[(z * n + y) * n + x] = 0.65f * large.head(px, py, pz) + 0.35f * small.head(px, py, pz);
                }
            }
        }
        return even(v);
    }

    /** Spreads the values evenly over 0..255, keeping their order. */
    private static byte[] even(float[] v) {
        float low = Float.MAX_VALUE;
        float high = -Float.MAX_VALUE;
        for (float f : v) {
            low = Math.min(low, f);
            high = Math.max(high, f);
        }
        int[] count = new int[4096];
        float scale = (count.length - 1) / Math.max(1e-6f, high - low);
        for (float f : v) {
            count[(int) ((f - low) * scale)]++;
        }
        float[] rank = new float[count.length + 1];
        for (int i = 0; i < count.length; i++) {
            rank[i + 1] = rank[i] + count[i] / (float) v.length;
        }
        byte[] out = new byte[v.length];
        for (int i = 0; i < v.length; i++) {
            float at = (v[i] - low) * scale;
            int b = (int) at;
            out[i] = (byte) (int) (AtmosMath.clamp01(rank[b] + (rank[b + 1] - rank[b]) * (at - b)) * 255f + 0.5f);
        }
        return out;
    }

    /** One random point in each of {@code n}³ cubes, repeating at the edges. */
    private static final class Cells {
        final int n;
        final float[] points;

        Cells(int n, long seed) {
            this.n = n;
            points = new float[n * n * n * 3];
            for (int i = 0; i < points.length; i++) {
                points[i] = AtmosMath.unit(AtmosMath.mix(seed * 0x9E3779B97F4A7C15L + i));
            }
        }

        /** 1 at a point, falling to 0 a cube's width away: a round head. */
        float head(float x, float y, float z) {
            x *= n;
            y *= n;
            z *= n;
            int cx = (int) x;
            int cy = (int) y;
            int cz = (int) z;
            float best = 9f;
            for (int k = -1; k <= 1; k++) {
                int wz = Math.floorMod(cz + k, n) * n;
                for (int j = -1; j <= 1; j++) {
                    int wy = (wz + Math.floorMod(cy + j, n)) * n;
                    for (int i = -1; i <= 1; i++) {
                        int p = (wy + Math.floorMod(cx + i, n)) * 3;
                        float dx = cx + i + points[p] - x;
                        float dy = cy + j + points[p + 1] - y;
                        float dz = cz + k + points[p + 2] - z;
                        best = Math.min(best, dx * dx + dy * dy + dz * dz);
                    }
                }
            }
            return 1f - Math.min(1f, (float) Math.sqrt(best));
        }
    }

    /** Smooth value noise that repeats after {@code n} lattice points. */
    private static float smooth(float x, float y, float z, int n, long seed) {
        x *= n;
        y *= n;
        z *= n;
        int cx = (int) x;
        int cy = (int) y;
        int cz = (int) z;
        float fx = fade(x - cx);
        float fy = fade(y - cy);
        float fz = fade(z - cz);
        float sum = 0f;
        for (int k = 0; k <= 1; k++) {
            for (int j = 0; j <= 1; j++) {
                for (int i = 0; i <= 1; i++) {
                    long h = ((cz + k) % n * (long) n + (cy + j) % n) * n + (cx + i) % n;
                    sum += AtmosMath.unit(AtmosMath.mix(h * 0x9E3779B97F4A7C15L ^ seed)) * (i == 0 ? 1f - fx : fx)
                            * (j == 0 ? 1f - fy : fy) * (k == 0 ? 1f - fz : fz);
                }
            }
        }
        return sum;
    }

    private static float fade(float t) {
        return t * t * t * (t * (t * 6f - 15f) + 10f);
    }

    /** For tests: the share of values below {@code x}. */
    static double below(byte[] v, double x) {
        int limit = (int) (x * 255.0);
        long count = 0;
        for (byte b : v) {
            count += (b & 255) < limit ? 1 : 0;
        }
        return count / (double) v.length;
    }

    static {
        assert Integer.bitCount(SHAPE) == 1 && Integer.bitCount(DETAIL) == 1 : Arrays.toString(new int[] {SHAPE, DETAIL});
    }
}
