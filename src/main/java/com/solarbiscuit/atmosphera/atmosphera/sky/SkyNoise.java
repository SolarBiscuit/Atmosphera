package com.solarbiscuit.atmosphera.atmosphera.sky;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.NativeMemory;
import com.solarbiscuit.atmosphera.lib.gpu.Uploads;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

import java.nio.ByteBuffer;

/**
 * The sky's tileable noise texture, 512² RGBA8 with a fixed seed: R long fibers, G broad patches, B small round cells, A
 * a slow field. The Milky Way, the moon, the auroras and the noctilucent clouds read it. 0.18.0: the "layers" texture of
 * the removed cloud code (LegacyCode), texel for texel, so the sky looks the same; its other three textures are gone.
 * <p>
 * About 1.4 MB of texture memory. Generated on a background thread when first asked for, then uploaded on the render
 * thread.
 */
final class SkyNoise {
    private static final int SIZE = 512;
    private static final int SEED = 0x5715A705;

    private static volatile ByteBuffer data;
    private static boolean generating;
    /** 0.19.0 (ATMOS-004): counts the releases; what a generation started before one brings is not wanted any more. */
    private static int run;
    private static int texture;

    private SkyNoise() {
    }

    /** True once the texture is on the GPU. Starts the generation on the first call. Render thread. */
    static boolean ready() {
        if (texture != 0) {
            return true;
        }
        if (data == null) {
            if (!generating) {
                generating = true;
                int mine;
                synchronized (SkyNoise.class) {
                    mine = run;
                }
                Thread thread = new Thread(() -> generate(mine), "Atmosphera sky noise");
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY + 1);
                thread.start();
            }
            return false;
        }
        upload();
        return texture != 0;
    }

    static int texture() {
        return texture;
    }

    /** Frees the texture and the buffer; the next {@link #ready()} generates it again, also after an error (0.19.0). */
    static void release() {
        synchronized (SkyNoise.class) {
            run++;
            if (data != null) {
                NativeMemory.free(data);
                data = null;
            }
        }
        generating = false;
        if (texture != 0) {
            GpuResources.deleteTexture(texture);
            texture = 0;
        }
    }

    private static void generate(int mine) {
        long start = System.nanoTime();
        ByteBuffer out = null;
        try {
            out = NativeMemory.alloc(SIZE * SIZE * 4);
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    float u = (x + 0.5f) / SIZE;
                    float v = (y + 0.5f) / SIZE;
                    // Long along u, fine across v, bent by a slow two-axis warp.
                    float wu = perlinFbm(u, v, 0.25f, 3, 2) - 0.5f;
                    float wv = perlinFbm(u + 0.43f, v + 0.17f, 0.35f, 3, 2) - 0.5f;
                    float fiber = perlinFbmAniso(u + wu * 0.06f, v + wv * 0.05f, 4, 32, 4);
                    float patches = perlinFbm(u + 0.21f, v + 0.73f, 0.6f, 2, 3);
                    float cells = worley2(u, v, 48);
                    float slow = perlinFbm(u + 0.61f, v + 0.29f, 0.9f, 4, 3);
                    int i = (y * SIZE + x) * 4;
                    out.put(i, toByte((fiber - 0.5f) * 1.5f + 0.5f));
                    out.put(i + 1, toByte((patches - 0.5f) * 1.4f + 0.5f));
                    out.put(i + 2, toByte(cells));
                    out.put(i + 3, toByte((slow - 0.5f) * 1.5f + 0.5f));
                }
            }
            synchronized (SkyNoise.class) {
                if (mine != run) {
                    NativeMemory.free(out);
                    return;
                }
                data = out;
            }
            Atmosphera.LOGGER.info("Sky noise generated in {} ms", (System.nanoTime() - start) / 1_000_000);
        } catch (Throwable t) {
            // generating stays true: no new attempt every frame, only after a release (shader reload)
            Atmosphera.LOGGER.error("Sky noise generation failed; the sky stays off", t);
            if (out != null) {
                NativeMemory.free(out);
            }
        }
    }

    private static void upload() {
        ByteBuffer texels = data;
        int made = GpuResources.texture("Atmosphera sky noise");
        try {
            com.solarbiscuit.atmosphera.lib.gpu.Textures.with2D(SkyPass.SCRATCH_UNIT, made, () -> {
                Uploads.begin(1);
                try {
                    GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, SIZE, SIZE, 0, GL11C.GL_RGBA,
                            GL11C.GL_UNSIGNED_BYTE, texels);
                } finally {
                    Uploads.end();
                }
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_REPEAT);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL11C.GL_REPEAT);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR_MIPMAP_LINEAR);
                GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
                GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
            });
            GpuResources.textureBytes(made, SIZE * SIZE * 4L * 4 / 3);
            texture = made;
            generating = false;
        } finally {
            if (texture == 0) {
                GpuResources.deleteTexture(made);
            }
            NativeMemory.free(texels);
            data = null;
        }
    }

    // ---------------------------------------------------------------- tileable noise (pure functions)

    private static int hash(int x, int y, int z, int salt) {
        int h = x * 0x27D4EB2D ^ y * 0x165667B1 ^ z * 0x61C88647 ^ salt * 0x9E3779B9 ^ SEED;
        h ^= h >>> 15;
        h *= 0x2C1B3C6D;
        h ^= h >>> 12;
        h *= 0x297A2D39;
        h ^= h >>> 15;
        return h;
    }

    private static float rand01(int h) {
        return (h >>> 8) * (1f / (1 << 24));
    }

    private static float fade(float t) {
        return t * t * t * (t * (t * 6f - 15f) + 10f);
    }

    /** Gradient noise of the unit cube tiled with {@code px*py*pz} cells, about -1..1. */
    private static float perlin(float u, float v, float w, int px, int py, int pz) {
        float x = u * px;
        float y = v * py;
        float z = w * pz;
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int z0 = (int) Math.floor(z);
        float fx = x - x0;
        float fy = y - y0;
        float fz = z - z0;
        float sx = fade(fx);
        float sy = fade(fy);
        float sz = fade(fz);
        // No array per call (0.2.0: the bake allocated about 100 MB of float[8] at load).
        int xa = Math.floorMod(x0, px);
        int xb = Math.floorMod(x0 + 1, px);
        int ya = Math.floorMod(y0, py);
        int yb = Math.floorMod(y0 + 1, py);
        int za = Math.floorMod(z0, pz);
        int zb = Math.floorMod(z0 + 1, pz);
        float x00 = lerp(grad(hash(xa, ya, za, 1), fx, fy, fz), grad(hash(xb, ya, za, 1), fx - 1, fy, fz), sx);
        float x10 = lerp(grad(hash(xa, yb, za, 1), fx, fy - 1, fz), grad(hash(xb, yb, za, 1), fx - 1, fy - 1, fz), sx);
        float x01 = lerp(grad(hash(xa, ya, zb, 1), fx, fy, fz - 1), grad(hash(xb, ya, zb, 1), fx - 1, fy, fz - 1), sx);
        float x11 = lerp(grad(hash(xa, yb, zb, 1), fx, fy - 1, fz - 1),
                grad(hash(xb, yb, zb, 1), fx - 1, fy - 1, fz - 1), sx);
        return lerp(lerp(x00, x10, sy), lerp(x01, x11, sy), sz);
    }

    private static float grad(int h, float x, float y, float z) {
        switch (h >>> 28) { // the 12 cube-edge directions (and 4 repeats)
            case 0: case 12: return x + y;
            case 1: case 13: return -x + y;
            case 2: return x - y;
            case 3: return -x - y;
            case 4: return x + z;
            case 5: return -x + z;
            case 6: return x - z;
            case 7: return -x - z;
            case 8: return y + z;
            case 9: case 14: return -y + z;
            case 10: return y - z;
            default: return -y - z;
        }
    }

    /** fBm of {@link #perlin}, mapped to 0..1; {@code period} cells at the first octave, doubling each octave. */
    private static float perlinFbm(float u, float v, float w, int period, int octaves) {
        float sum = 0f;
        float amp = 0.5f;
        float norm = 0f;
        int p = period;
        for (int o = 0; o < octaves; o++) {
            sum += perlin(u, v, w, p, p, p) * amp;
            norm += amp;
            amp *= 0.5f;
            p *= 2;
        }
        return clamp01(sum / norm * 0.75f + 0.5f);
    }

    private static float perlinFbmAniso(float u, float v, int periodU, int periodV, int octaves) {
        float sum = 0f;
        float amp = 0.5f;
        float norm = 0f;
        int pu = periodU;
        int pv = periodV;
        for (int o = 0; o < octaves; o++) {
            sum += perlin(u, v, 0f, pu, pv, 1) * amp;
            norm += amp;
            amp *= 0.5f;
            pu *= 2;
            pv *= 2;
        }
        return clamp01(sum / norm * 0.75f + 0.5f);
    }

    private static float worley2(float u, float v, int period) {
        float x = u * period;
        float y = v * period;
        int cx = (int) Math.floor(x);
        int cy = (int) Math.floor(y);
        float best = 9f;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int nx = cx + dx;
                int ny = cy + dy;
                int h = hash(Math.floorMod(nx, period), Math.floorMod(ny, period), 0, 5);
                float px = nx + 0.15f + 0.7f * rand01(h) - x;
                float py = ny + 0.15f + 0.7f * rand01(hash(h, 3, 0, 6)) - y;
                float d = px * px + py * py;
                if (d < best) {
                    best = d;
                }
            }
        }
        return 1f - clamp01((float) Math.sqrt(best) * 1.4f);
    }

    private static byte toByte(float v) {
        return (byte) Math.round(clamp01(v) * 255f);
    }
}
