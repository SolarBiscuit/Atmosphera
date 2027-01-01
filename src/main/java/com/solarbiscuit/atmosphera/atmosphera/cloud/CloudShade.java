package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.client.AtmosClient;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuResources;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.lib.util.AtmosMath;
import com.solarbiscuit.atmosphera.lib.world.CloudCover;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;

/**
 * What the clouds do to the light of other mods (0.25.8), handed out through {@link CloudCover}: their shadows, made once a second
 * from the sun map the clouds draw for themselves, and how much of the sun they hide from the camera. For the second, one pixel is drawn and read back a
 * frame or more later, when the graphics card says that it is there: the game never waits for it. Nothing is drawn unless somebody asks.
 */
final class CloudShade implements CloudCover.Provider {
    static final CloudShade INSTANCE = new CloudShade();
    /** Heights of the light (0..1) between which shadows fade in: lower rays would throw them farther than a cloud is wide each second. */
    static final float LOW = 0.10f;
    static final float FULL = 0.22f;
    /** Seconds over which a new reading settles. */
    private static final float EASE = 0.15f;
    /**
     * Nanoseconds between two readings (0.25.9). Each makes the driver hand its work to the card early, about 0.1 ms, and the card then waits for the
     * rest of the frame; clouds need seconds to pass the sun.
     */
    private static final long EVERY = 100_000_000L;
    /** Frames after the last question for which the pixel is still drawn. */
    private static final long ASKED_FOR = 40L;

    private static final PostProgram PROBE = new PostProgram(Atmosphera.LOGGER, "Atmosphera cloud probe", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.DOME + CloudGlsl.PROBE,
            "u_DomeTo", "u_CloudShade", "u_DomeAtTo", "u_CloudLight", "u_Place", "u_Ray")
            .early(CloudPass::wantsPrograms);

    private static final PostProgram SHADE = new PostProgram(Atmosphera.LOGGER, "Atmosphera cloud shadows", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.SHADE_DRAW, "u_CloudSun")
            .early(CloudPass::wantsPrograms);

    private static RenderTargets.Target shade;
    /** The sun map the shadows were last made from, as {@link CloudDome#suns}. */
    private static long shadeOf;
    private static RenderTargets.Target pixel;
    private static int buffer;
    private static long fence;
    private static long drawnNanos;
    private static long asked = -1000L;
    private static float seenCover;
    private static float seenLight = 1f;
    private static float cover;
    private static float light = 1f;
    private static boolean known;
    private static final float[] PLACE = new float[4];
    private static final float[] RAY = new float[4];
    private static final float[] DOME = new float[4];

    private CloudShade() {
    }

    /** The strength of the shadows under this light, 0..1. */
    static float strength(float natural, boolean moon, float lightUp, boolean day) {
        return day || moon ? AtmosMath.clamp01(natural) * AtmosMath.smoothstep(LOW, FULL, lightUp) : 0f;
    }

    /**
     * Fills the frame slots of {@link CloudCover}.
     *
     * @param airX   the camera's place among the drifting clouds
     * @param base   the clouds' base over the camera, blocks
     * @param toward the direction of the light, unit length and well above the horizon
     */
    static void fill(double airX, double airZ, float base, float[] toward, float strength, float[] place, float[] ray) {
        double size = CloudBuilder.SIZE * (double) CloudBuilder.CELL;
        place[0] = CloudDome.part(airX / size);
        place[1] = CloudDome.part(airZ / size);
        place[2] = (float) (1.0 / size);
        place[3] = strength;
        ray[0] = base;
        ray[1] = toward[0] / toward[1];
        ray[2] = toward[2] / toward[1];
        ray[3] = 1f / CloudPass.THICKNESS;
    }

    /** The shadows on the ground, or 0 before the first. */
    private static int shadeTexture() {
        return shadeOf == 0L || CloudDome.sunTexture() == 0 ? 0 : shade.texture();
    }

    /** Makes the shadows anew when the sun map is. In the clouds' pass, after the domes; the caller restores the state. */
    static void renew() {
        if (shadeOf == CloudDome.suns() || CloudDome.sunTexture() == 0
                || CloudOptions.links().shadows() <= 0f && AtmosClient.frame() - asked > ASKED_FOR || !SHADE.ready()) {
            return;
        }
        if (shade == null) {
            shade = RenderTargets.sized("atmosphera_clouds_shade", GL30C.GL_R8, true);
        }
        if (!shade.ensure(2 * CloudDome.SUN_SIZE, 2 * CloudDome.SUN_SIZE)) {
            return;
        }
        if (shadeOf == 0L) { // it repeats, as the clouds do
            CloudPass.bind(0, shade.texture());
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_REPEAT);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL11C.GL_REPEAT);
        }
        shade.bindWrite();
        GlCalls.useProgram(SHADE.id());
        CloudPass.bind(0, CloudDome.sunTexture());
        GL20C.glUniform1i(SHADE.u(0), PostUnits.unit(0));
        GpuTimers.begin("atmosphera_clouds_shade");
        GlslPrograms.drawFullscreen();
        GpuTimers.end("atmosphera_clouds_shade");
        shadeOf = CloudDome.suns();
    }

    private static float strengthNow() {
        CloudOptions.Links links = CloudOptions.links();
        CloudLight now = CloudPass.light();
        return CloudPass.shown() && shadeTexture() != 0 ? strength(links.shadows(), links.moon(), now.glow[1], now.day) : 0f;
    }

    @Override
    public int shadowTexture() {
        return strengthNow() > 0f ? shadeTexture() : 0;
    }

    @Override
    public boolean shadow(float[] place, float[] ray) {
        float strength = strengthNow();
        if (strength <= 0f) {
            return false;
        }
        Vec3 camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        fill(camera.x - CloudMap.driftX(), camera.z - CloudMap.driftZ(), (float) (CloudPass.baseY() - camera.y), CloudPass.light().shade, strength,
                place, ray);
        return true;
    }

    @Override
    public float cover() {
        asked = AtmosClient.frame();
        return CloudPass.shown() ? cover : 0f;
    }

    @Override
    public float light() {
        asked = AtmosClient.frame();
        return CloudPass.shown() ? 1f - strengthNow() * (1f - light) : 1f;
    }

    /** Reads the last pixel if it has arrived and draws the next. In the clouds' pass, after the domes; the caller restores the state. */
    static void probe(double airX, double airY, double airZ, float base, CloudLight now, float passed) {
        if (AtmosClient.frame() - asked > ASKED_FOR || shadeTexture() == 0 || !PROBE.ready()) {
            return;
        }
        read();
        float part = known ? 1f - (float) Math.exp(-passed / EASE) : 1f;
        cover += (seenCover - cover) * part;
        light += (seenLight - light) * part;
        long time = System.nanoTime();
        if (fence != 0L || known && time - drawnNanos < EVERY) {
            return; // one at a time, and not each frame
        }
        if (pixel == null) {
            pixel = RenderTargets.sized("atmosphera_clouds_probe", GL11C.GL_RGBA8, false);
        }
        if (!pixel.ensure(1, 1)) {
            return;
        }
        if (buffer == 0) {
            buffer = GpuResources.buffer("atmosphera clouds probe");
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, buffer);
            GL15C.glBufferData(GL21C.GL_PIXEL_PACK_BUFFER, 4L, GL15C.GL_STREAM_READ);
            GpuResources.bufferBytes(buffer, 4L);
        } else {
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, buffer);
        }
        pixel.bindWrite();
        GlCalls.useProgram(PROBE.id());
        CloudPass.bind(0, CloudDome.toTexture());
        CloudPass.bind(1, shadeTexture());
        GL20C.glUniform1i(PROBE.u(0), PostUnits.unit(0));
        GL20C.glUniform1i(PROBE.u(1), PostUnits.unit(1));
        CloudDome.place(true, airX, airY, airZ, DOME);
        GL20C.glUniform4fv(PROBE.u(2), DOME);
        // from among the clouds the dome lacks the ones close by: there the shadows tell of them
        GL20C.glUniform4f(PROBE.u(3), now.glow[0], now.glow[1], now.glow[2], CloudDome.nearIsOut() ? 1f : 0f);
        fill(airX, airZ, base, now.shade, 1f, PLACE, RAY);
        GL20C.glUniform4fv(PROBE.u(4), PLACE);
        GL20C.glUniform4fv(PROBE.u(5), RAY);
        GpuTimers.begin("atmosphera_clouds_probe");
        GlslPrograms.drawFullscreen();
        GpuTimers.end("atmosphera_clouds_probe");
        GL11C.glPixelStorei(GL11C.GL_PACK_SKIP_PIXELS, 0);
        GL11C.glPixelStorei(GL11C.GL_PACK_SKIP_ROWS, 0);
        GL11C.glReadPixels(0, 0, 1, 1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, 0L);
        drawnNanos = time;
        fence = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
    }

    private static final int[] BYTES = new int[1];

    private static void read() {
        if (fence == 0L) {
            return;
        }
        int state = GL32C.glClientWaitSync(fence, 0, 0L);
        if (state == GL32C.GL_TIMEOUT_EXPIRED) {
            return;
        }
        GL32C.glDeleteSync(fence);
        fence = 0L;
        if (state == GL32C.GL_WAIT_FAILED) {
            return; // 0.25.14: it was asked again every frame, and nothing was read any more
        }
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, buffer);
        GL15C.glGetBufferSubData(GL21C.GL_PIXEL_PACK_BUFFER, 0L, BYTES);
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
        seenCover = (BYTES[0] & 255) / 255f;
        seenLight = (BYTES[0] >> 8 & 255) / 255f;
        if (!known) {
            known = true;
            cover = seenCover;
            light = seenLight;
        }
    }

    static void releasePrograms() {
        PROBE.release();
        SHADE.release();
    }

    static void releaseTextures() {
        if (shade != null) {
            shade.release();
        }
        shadeOf = 0L;
        if (pixel != null) {
            pixel.release();
        }
        if (fence != 0L) {
            GL32C.glDeleteSync(fence);
            fence = 0L;
        }
        if (buffer != 0) {
            GpuResources.deleteBuffer(buffer);
            buffer = 0;
        }
        known = false;
        cover = seenCover = 0f;
        light = seenLight = 1f;
    }
}
