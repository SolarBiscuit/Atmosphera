package com.solarbiscuit.atmosphera.atmosphera.cloud;

import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.lerp;
import static com.solarbiscuit.atmosphera.lib.util.AtmosMath.clamp01;

import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.Uploads;
import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.NativeMemory;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;

import java.nio.ByteBuffer;
import java.util.stream.IntStream;

/**
 * The clouds' noise textures, all tileable, with a fixed seed so every client gets the same clouds:
 * <ul>
 *   <li>shape, 128³ RGBA8 (0.17.0, baked into the jar by {@code tools/Atmosphera/scripts/cloud-noise/BakeCloudNoise.java}; 64³ computed
 *       here when the file is missing): R Perlin-Worley (billowy base), G/B/A inverted Worley fBm at three
 *       frequencies;</li>
 *   <li>detail, 64³ RGBA8 (0.17.0, baked; 32³ computed here as the fallback): R higher-frequency Worley fBm that erodes
 *       the edges, GBA round billows at 4, 8 and 16 cells that erode between the turrets of heaped tops (0.17.5,
 *       AR-14; a curl vector until 0.17.4);</li>
 *   <li>weather, 256² RGBA8: R coverage (Perlin fBm), G cloud-type variation;</li>
 *   <li>layers, 512² RGBA8 (0.1.1): R cirrus fibres, G cirrus patches, B altocumulus cells, A a slow field for the
 *       altocumulus rows and patches. All smooth and unthresholded: the shader thresholds after filtering, so edges
 *       stay round at every distance (thresholds baked into texels showed up as squares).</li>
 * </ul>
 * About 12 MB of texture memory with the baked cubes (2.5 MB computed). Loaded or generated once on a background thread
 * when first asked for (well under a second on a desktop CPU, in parallel), then uploaded on the render thread.
 */
public final class CloudNoise {
    static final int SHAPE = 64;
    static final int DETAIL = 32;
    /** 0.17.0: the sizes of the textures in use (baked 128 and 64, or the computed SHAPE and DETAIL). */
    private static volatile int shapeSize = SHAPE;
    private static volatile int detailSize = DETAIL;
    static final int WEATHER = 256;
    static final int LAYERS = 512;
    private static final int SEED = 0x5715A705;

    private static volatile ByteBuffer shapeData;
    private static volatile ByteBuffer detailData;
    private static volatile ByteBuffer weatherData;
    private static volatile ByteBuffer layersData;
    private static volatile boolean generating;
    private static int shapeTex;
    private static int detailTex;
    private static int weatherTex;
    private static int layersTex;

    private CloudNoise() {
    }

    /** True once the three textures are on the GPU. Starts the generation on first call. Render thread. */
    public static boolean ready() {
        if (shapeTex != 0) {
            return true;
        }
        if (shapeData == null) {
            if (!generating) {
                generating = true;
                Thread thread = new Thread(CloudNoise::generate, "Atmosphera cloud noise");
                thread.setDaemon(true);
                thread.setPriority(Thread.MIN_PRIORITY + 1);
                thread.start();
            }
            return false;
        }
        upload();
        return shapeTex != 0;
    }

    public static int shape() {
        return shapeTex;
    }

    public static int detail() {
        return detailTex;
    }

    public static int weather() {
        return weatherTex;
    }

    public static int layers() {
        return layersTex;
    }

    /** Frees the GL textures (the CPU data was freed after upload). The next {@link #ready()} generates again. */
    public static void release() {
        if (shapeTex != 0) {
            GpuResources.deleteTexture(shapeTex);
            GpuResources.deleteTexture(detailTex);
            GpuResources.deleteTexture(weatherTex);
            GpuResources.deleteTexture(layersTex);
            shapeTex = detailTex = weatherTex = layersTex = 0;
        }
    }

    // ---------------------------------------------------------------- generation (background thread)

    /**
     * 0.14.1: runs a loop over {@code n} rows on this generation's own pool. The loops ran as parallel streams on the
     * JVM's shared ForkJoin pool, which other mods' parallel streams and async work use too: a 1-2 s generation could
     * stall them, and theirs could stall the clouds.
     */
    private static void parallelFor(java.util.concurrent.ForkJoinPool pool, int n, java.util.function.IntConsumer row) {
        // A parallel stream started inside a pool's task runs on that pool.
        pool.submit(() -> IntStream.range(0, n).parallel().forEach(row)).join();
    }

    private static void generate() {
        long start = System.nanoTime();
        // 0.14.1: the buffers made so far, freed if generation fails (they leaked before).
        ByteBuffer[] owned = new ByteBuffer[4];
        java.util.concurrent.ForkJoinPool pool = new java.util.concurrent.ForkJoinPool(
                Math.max(1, Runtime.getRuntime().availableProcessors() - 2));
        try {
            // 0.17.0: the baked shape and detail from the jar when both are there.
            ByteBuffer bakedShape = owned[0] = loadBaked("shape128.bin", 4);
            ByteBuffer bakedDetail = owned[1] = bakedShape != null ? loadBaked("detail64.bin", 4) : null;
            if (bakedShape == null || bakedDetail == null) {
                if (bakedShape != null) {
                    NativeMemory.free(bakedShape);
                }
                owned[0] = owned[1] = null;
                computeShapeAndDetail(pool, owned);
            } else {
                shapeSize = cubeSize(bakedShape, 4);
                detailSize = cubeSize(bakedDetail, 4);
            }
            ByteBuffer shape = owned[0];
            ByteBuffer detail = owned[1];
            ByteBuffer weather = owned[2] = NativeMemory.alloc(WEATHER * WEATHER * 4);
            parallelFor(pool, WEATHER, y -> {
                for (int x = 0; x < WEATHER; x++) {
                    float u = (x + 0.5f) / WEATHER;
                    float v = (y + 0.5f) / WEATHER;
                    // Coverage: large fields with ragged edges; stretched so both clear and overcast areas exist.
                    float cov = clamp01((perlinFbm(u, v, 0f, 4, 5) - 0.5f) * 1.6f + 0.5f);
                    // Type: slow variation between flatter and taller clouds.
                    float type = clamp01(perlinFbm(u + 0.37f, v + 0.11f, 0.5f, 3, 2) * 1.2f - 0.1f);
                    int i = (y * WEATHER + x) * 4;
                    weather.put(i, toByte(cov));
                    weather.put(i + 1, toByte(type));
                    // 0.13.0 "Cloud life": B, A: each cloud-sized cell's life phase as a unit vector (cos, sin), blended
                    // across cell borders (where it weakens, the shader keeps the cloud neutral). Was coverage again.
                    float[] life = lifePhase(u, v);
                    weather.put(i + 2, toByte(0.5f + 0.5f * life[0]));
                    weather.put(i + 3, toByte(0.5f + 0.5f * life[1]));
                }
            });
            ByteBuffer layers = owned[3] = NativeMemory.alloc(LAYERS * LAYERS * 4);
            parallelFor(pool, LAYERS, y -> {
                for (int x = 0; x < LAYERS; x++) {
                    float u = (x + 0.5f) / LAYERS;
                    float v = (y + 0.5f) / LAYERS;
                    // Cirrus fibres: long along u, fine across v, bent by a slow two-axis warp (hooks and curls).
                    float wu = perlinFbm(u, v, 0.25f, 3, 2) - 0.5f;
                    float wv = perlinFbm(u + 0.43f, v + 0.17f, 0.35f, 3, 2) - 0.5f;
                    float fibre = perlinFbmAniso(u + wu * 0.06f, v + wv * 0.05f, 4, 32, 4);
                    // Where cirrus forms: broad patches.
                    float cirrusField = perlinFbm(u + 0.21f, v + 0.73f, 0.6f, 2, 3);
                    // Altocumulus: small rounded cells (inverted distance to the nearest feature point).
                    float cells = worley2(u, v, 48);
                    // A slow field: bends the altocumulus rows, and (at a larger scale) groups them in patches.
                    float slow = perlinFbm(u + 0.61f, v + 0.29f, 0.9f, 4, 3);
                    int i = (y * LAYERS + x) * 4;
                    layers.put(i, toByte((fibre - 0.5f) * 1.5f + 0.5f));
                    layers.put(i + 1, toByte((cirrusField - 0.5f) * 1.4f + 0.5f));
                    layers.put(i + 2, toByte(cells));
                    layers.put(i + 3, toByte((slow - 0.5f) * 1.5f + 0.5f));
                }
            });
            detailData = detail;
            weatherData = weather;
            layersData = layers;
            shapeData = shape; // last: ready() keys on it
            Atmosphera.LOGGER.info("Cloud noise generated in {} ms", (System.nanoTime() - start) / 1_000_000);
        } catch (Throwable t) {
            Atmosphera.LOGGER.error("Cloud noise generation failed; clouds stay off", t);
            if (shapeData == null) {
                for (ByteBuffer buffer : owned) {
                    if (buffer != null) {
                        NativeMemory.free(buffer);
                    }
                }
            }
        } finally {
            pool.shutdown();
        }
    }

    /** The computed shape (64³) and detail (32³) of 0.16 and earlier, with 0.17.5's billows: the fallback (0.17.0). */
    private static void computeShapeAndDetail(java.util.concurrent.ForkJoinPool pool, ByteBuffer[] owned) {
        ByteBuffer shape = owned[0] = NativeMemory.alloc(SHAPE * SHAPE * SHAPE * 4);
        parallelFor(pool, SHAPE, z -> {
            for (int y = 0; y < SHAPE; y++) {
                for (int x = 0; x < SHAPE; x++) {
                    float u = (x + 0.5f) / SHAPE;
                    float v = (y + 0.5f) / SHAPE;
                    float w = (z + 0.5f) / SHAPE;
                    float perlin = perlinFbm(u, v, w, 4, 3);
                    float worley = worleyFbm(u, v, w, 4);
                    float pw = clamp01(remap(perlin, worley - 1f, 1f, 0f, 1f));
                    int i = ((z * SHAPE + y) * SHAPE + x) * 4;
                    shape.put(i, toByte(pw));
                    shape.put(i + 1, toByte(worleyFbm(u, v, w, 8)));
                    shape.put(i + 2, toByte(worleyFbm(u, v, w, 16)));
                    shape.put(i + 3, toByte(worleyFbm(u, v, w, 32)));
                }
            }
        });
        // RGBA like the baked detail: R Worley fBm, GBA the billows (0.17.5).
        ByteBuffer detail = owned[1] = NativeMemory.alloc(DETAIL * DETAIL * DETAIL * 4);
        parallelFor(pool, DETAIL, z -> {
            for (int y = 0; y < DETAIL; y++) {
                for (int x = 0; x < DETAIL; x++) {
                    float u = (x + 0.5f) / DETAIL;
                    float v = (y + 0.5f) / DETAIL;
                    float w = (z + 0.5f) / DETAIL;
                    int i = ((z * DETAIL + y) * DETAIL + x) * 4;
                    detail.put(i, toByte(worleyFbm(u, v, w, 4)));
                    detail.put(i + 1, toByte(billow(u, v, w, 4)));
                    detail.put(i + 2, toByte(billow(u, v, w, 8)));
                    detail.put(i + 3, toByte(billow(u, v, w, 16)));
                }
            }
        });
        shapeSize = SHAPE;
        detailSize = DETAIL;
    }

    /**
     * 0.17.0: a baked noise cube from {@code assets/atmosphera/textures/cloud/}: "ACN1", int size, int channels, then the
     * deflated texels. Null (logged) when it is missing or does not match.
     */
    private static ByteBuffer loadBaked(String name, int channels) {
        String path = "/assets/atmosphera/textures/cloud/" + name;
        try (java.io.InputStream raw = CloudNoise.class.getResourceAsStream(path)) {
            if (raw == null) {
                Atmosphera.LOGGER.warn("Baked cloud noise {} not found; computing it instead", path);
                return null;
            }
            java.io.DataInputStream in = new java.io.DataInputStream(new java.io.BufferedInputStream(raw));
            byte[] magic = new byte[4];
            in.readFully(magic);
            int size = in.readInt();
            int ch = in.readInt();
            if (!"ACN1".equals(new String(magic, java.nio.charset.StandardCharsets.US_ASCII)) || ch != channels
                    || size < 8 || size > 256) {
                Atmosphera.LOGGER.warn("Baked cloud noise {} has an unknown format; computing it instead", path);
                return null;
            }
            int bytes = size * size * size * channels;
            byte[] data = new java.util.zip.InflaterInputStream(in).readNBytes(bytes);
            if (data.length != bytes) {
                Atmosphera.LOGGER.warn("Baked cloud noise {} is short; computing it instead", path);
                return null;
            }
            ByteBuffer buffer = NativeMemory.alloc(bytes);
            buffer.put(0, data);
            return buffer;
        } catch (java.io.IOException | RuntimeException e) {
            Atmosphera.LOGGER.warn("Could not read baked cloud noise {}: {}", path, e.toString());
            return null;
        }
    }

    private static int cubeSize(ByteBuffer data, int channels) {
        return (int) Math.round(Math.cbrt(data.capacity() / (double) channels));
    }

    private static void upload() {
        ByteBuffer shape = shapeData;
        ByteBuffer detail = detailData;
        ByteBuffer weather = weatherData;
        ByteBuffer layers = layersData;
        int previousUnit = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE15);
        Uploads.begin(1);
        try {
            shapeTex = texture3d("Atmosphera cloud shape", shapeSize, GL11C.GL_RGBA8, GL11C.GL_RGBA, shape, 4);
            // 0.17.0: RGBA (R the detail, GBA the curl); was R8.
            detailTex = texture3d("Atmosphera cloud detail", detailSize, GL11C.GL_RGBA8, GL11C.GL_RGBA, detail, 4);
            weatherTex = GpuResources.texture("Atmosphera cloud weather");
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, weatherTex);
            GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, WEATHER, WEATHER, 0, GL11C.GL_RGBA,
                    GL11C.GL_UNSIGNED_BYTE, weather);
            params(GL11C.GL_TEXTURE_2D);
            uploadWeatherMips(weather);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
            GpuResources.textureBytes(weatherTex, WEATHER * WEATHER * 4L * 4 / 3);
            layersTex = GpuResources.texture("Atmosphera cloud layers");
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, layersTex);
            GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, LAYERS, LAYERS, 0, GL11C.GL_RGBA,
                    GL11C.GL_UNSIGNED_BYTE, layers);
            params(GL11C.GL_TEXTURE_2D);
            GL30C.glGenerateMipmap(GL11C.GL_TEXTURE_2D);
            GlCalls.bindTexture(GL11C.GL_TEXTURE_2D, 0);
            GpuResources.textureBytes(layersTex, LAYERS * LAYERS * 4L * 4 / 3);
        } finally {
            Uploads.end();
            GL13C.glActiveTexture(previousUnit);
            NativeMemory.free(shape);
            NativeMemory.free(detail);
            NativeMemory.free(weather);
            NativeMemory.free(layers);
            shapeData = detailData = weatherData = layersData = null;
            generating = false;
        }
    }

    /**
     * The weather map's mip chain, built here instead of by the driver (0.2.0); every channel averaged (0.13.0: B held
     * the maximum of its four children for an empty-space skip that no shader reads; B and A hold the life phase now).
     */
    private static void uploadWeatherMips(ByteBuffer level0) {
        ByteBuffer previous = level0;
        int size = WEATHER;
        for (int level = 1; size > 1; level++) {
            int half = size / 2;
            ByteBuffer next = NativeMemory.alloc(half * half * 4);
            for (int y = 0; y < half; y++) {
                for (int x = 0; x < half; x++) {
                    int a = ((2 * y) * size + 2 * x) * 4;
                    int b = a + 4;
                    int c = a + size * 4;
                    int d = c + 4;
                    int o = (y * half + x) * 4;
                    for (int ch = 0; ch < 4; ch++) {
                        int va = previous.get(a + ch) & 0xFF;
                        int vb = previous.get(b + ch) & 0xFF;
                        int vc = previous.get(c + ch) & 0xFF;
                        int vd = previous.get(d + ch) & 0xFF;
                        int v = (va + vb + vc + vd + 2) / 4;
                        next.put(o + ch, (byte) v);
                    }
                }
            }
            GlCalls.texImage2D(GL11C.GL_TEXTURE_2D, level, GL11C.GL_RGBA8, half, half, 0, GL11C.GL_RGBA,
                    GL11C.GL_UNSIGNED_BYTE, next);
            if (previous != level0) {
                NativeMemory.free(previous);
            }
            previous = next;
            size = half;
        }
        if (previous != level0) {
            NativeMemory.free(previous);
        }
    }

    private static int texture3d(String owner, int n, int internal, int format, ByteBuffer data, int bytes) {
        int tex = GpuResources.texture(owner);
        GlCalls.bindTexture(GL12C.GL_TEXTURE_3D, tex);
        GlCalls.texImage3D(GL12C.GL_TEXTURE_3D, 0, internal, n, n, n, 0, format, GL11C.GL_UNSIGNED_BYTE, data);
        params(GL12C.GL_TEXTURE_3D);
        GL11C.glTexParameteri(GL12C.GL_TEXTURE_3D, GL12C.GL_TEXTURE_WRAP_R, GL11C.GL_REPEAT);
        GL30C.glGenerateMipmap(GL12C.GL_TEXTURE_3D);
        GlCalls.bindTexture(GL12C.GL_TEXTURE_3D, 0);
        GpuResources.textureBytes(tex, (long) n * n * n * bytes * 8 / 7);
        return tex;
    }

    private static void params(int target) {
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_REPEAT);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_T, GL11C.GL_REPEAT);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR_MIPMAP_LINEAR);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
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

    /** Inverted cellular noise (1 at feature points, 0 one cell away), tiled with {@code period} cells per axis. */
    private static float worley(float u, float v, float w, int period) {
        float x = u * period;
        float y = v * period;
        float z = w * period;
        int cx = (int) Math.floor(x);
        int cy = (int) Math.floor(y);
        int cz = (int) Math.floor(z);
        float best = 9f;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = cx + dx;
                    int ny = cy + dy;
                    int nz = cz + dz;
                    int h = hash(Math.floorMod(nx, period), Math.floorMod(ny, period), Math.floorMod(nz, period), 2);
                    float px = nx + rand01(h) - x;
                    float py = ny + rand01(hash(h, 7, 0, 3)) - y;
                    float pz = nz + rand01(hash(h, 0, 11, 4)) - z;
                    float d = px * px + py * py + pz * pz;
                    if (d < best) {
                        best = d;
                    }
                }
            }
        }
        return 1f - clamp01((float) Math.sqrt(best));
    }

    /**
     * 0.17.5 (AR-14): round billows, 1 at a feature point falling as the square of the distance (domes, where the
     * inverted Worley has cones), with feature points of their own (salt 5). The same as
     * {@code tools/Atmosphera/scripts/cloud-noise/BakeCloudNoise.java}: keep them in step.
     */
    private static float billow(float u, float v, float w, int period) {
        float x = u * period;
        float y = v * period;
        float z = w * period;
        int cx = (int) Math.floor(x);
        int cy = (int) Math.floor(y);
        int cz = (int) Math.floor(z);
        float best = 9f;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    int nx = cx + dx;
                    int ny = cy + dy;
                    int nz = cz + dz;
                    int h = hash(Math.floorMod(nx, period), Math.floorMod(ny, period), Math.floorMod(nz, period), 5);
                    float px = nx + rand01(h) - x;
                    float py = ny + rand01(hash(h, 7, 0, 3)) - y;
                    float pz = nz + rand01(hash(h, 0, 11, 4)) - z;
                    best = Math.min(best, px * px + py * py + pz * pz);
                }
            }
        }
        return 1f - clamp01(best * 1.6f);
    }

    private static float worleyFbm(float u, float v, float w, int period) {
        return worley(u, v, w, period) * 0.625f + worley(u, v, w, period * 2) * 0.25f
                + worley(u, v, w, period * 4) * 0.125f;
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

    /** Cloud-sized cells per weather tile (about 154 blocks each in the default style). */
    private static final int LIFE_CELLS = 40;

    /**
     * 0.13.0: the life phase at (u, v): each jittered cell has a random phase; the result is the Gaussian-weighted mean
     * of the nearby cells' phase vectors, so it is a unit vector inside a cell and shrinks across borders. Tiles.
     */
    private static float[] lifePhase(float u, float v) {
        float x = u * LIFE_CELLS;
        float y = v * LIFE_CELLS;
        int cx = (int) Math.floor(x);
        int cy = (int) Math.floor(y);
        float sc = 0f, ss = 0f, sw = 0f;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int nx = cx + dx;
                int ny = cy + dy;
                int h = hash(Math.floorMod(nx, LIFE_CELLS), Math.floorMod(ny, LIFE_CELLS), 0, 11);
                float px = nx + 0.15f + 0.7f * rand01(h) - x;
                float py = ny + 0.15f + 0.7f * rand01(hash(h, 3, 0, 12)) - y;
                float w = (float) Math.exp(-(px * px + py * py) / 0.18f);
                double phase = 2.0 * Math.PI * rand01(hash(h, 7, 0, 13));
                sc += w * (float) Math.cos(phase);
                ss += w * (float) Math.sin(phase);
                sw += w;
            }
        }
        return new float[]{sc / Math.max(sw, 1e-6f), ss / Math.max(sw, 1e-6f)};
    }

    private static float remap(float value, float lo, float hi, float newLo, float newHi) {
        return newLo + (value - lo) / Math.max(1e-6f, hi - lo) * (newHi - newLo);
    }

    private static byte toByte(float v) {
        return (byte) Math.round(clamp01(v) * 255f);
    }
}
