package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.gpu.GlCalls;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import com.solarbiscuit.atmosphera.lib.world.SkyView;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;

/**
 * Clouds in the water (0.25.11): the sky as {@link SkyView} hands it to lakes, puddles and far water, with the far clouds over it. Drawn
 * whole twenty times a second from the domes that are there anyway, and only while something reads it. The water's own shader is unchanged.
 */
final class CloudMirror {
    /** Seconds between two drawings. */
    private static final double EVERY = 0.05;
    private static final PostProgram MIRROR = new PostProgram(Atmosphera.LOGGER, "Atmosphera clouds in water", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.DOME + CloudGlsl.LOOK + CloudGlsl.READ + CloudGlsl.MIRROR,
            "u_DomeTo", "u_Sky", "u_DomeAtTo", "u_DomeMix", "u_CloudLight", "u_CloudSunColor", "u_CloudSkyColor", "u_CloudHaze", "u_Bolt",
            "u_BoltReach")
            .early(CloudPass::wantsPrograms);
    private static RenderTargets.Target map;
    private static long drawnNanos;
    private static final float[] AT = new float[4];

    private CloudMirror() {
    }

    /** 0.25.16: loads this class at the start, which names its programs for the title screen ({@code PostProgram.early}). */
    static void register() {
    }

    /** The map, or 0 while it is not kept up. */
    static int texture() {
        return map != null && drawnNanos != 0L && CloudPass.shown() && System.nanoTime() - drawnNanos < 500_000_000L ? map.texture() : 0;
    }

    /** In the clouds' pass, after the domes; the caller restores the state. */
    static void draw(double airX, double airY, double airZ, float under, CloudLight light, float haze, int width) {
        long now = System.nanoTime();
        if (width <= 0 || !SkyView.wanted()) {
            if (map != null && drawnNanos != 0L) {
                map.release();
                drawnNanos = 0L;
            }
            return;
        }
        if (now - drawnNanos < (long) (EVERY * 1e9) && drawnNanos != 0L && map.width() == width || !MIRROR.ready()) {
            return;
        }
        if (map == null) {
            map = RenderTargets.sized("atmosphera_clouds_mirror", GL30C.GL_RGBA16F, true);
        }
        boolean fresh = drawnNanos == 0L || map.width() != width;
        if (!map.ensure(width, width / 2)) {
            return;
        }
        if (fresh) {
            CloudPass.repeat(map.texture(), true, false);
        }
        map.bindWrite();
        GlCalls.useProgram(MIRROR.id());
        int sky = SkyView.plain();
        CloudPass.bind(0, CloudDome.toTexture());
        CloudPass.bind(1, sky);
        GL20C.glUniform1i(MIRROR.u(0), PostUnits.unit(0));
        GL20C.glUniform1i(MIRROR.u(1), PostUnits.unit(1));
        CloudDome.place(true, airX, airY, airZ, AT);
        GL20C.glUniform4fv(MIRROR.u(2), AT);
        GL20C.glUniform4f(MIRROR.u(3), sky != 0 ? 1f : 0f, 0f, under, CloudMap.reach());
        GL20C.glUniform4f(MIRROR.u(4), light.glow[0], light.glow[1], light.glow[2], CloudOptions.shape().curve());
        GL20C.glUniform4fv(MIRROR.u(5), light.sun);
        GL20C.glUniform4fv(MIRROR.u(6), light.sky);
        GL20C.glUniform1f(MIRROR.u(7), haze);
        CloudPass.bolts(MIRROR, 8);
        GpuTimers.begin("atmosphera_clouds_mirror");
        GlslPrograms.drawFullscreen();
        GpuTimers.end("atmosphera_clouds_mirror");
        drawnNanos = now;
    }

    static void releasePrograms() {
        MIRROR.release();
    }

    static void releaseTextures() {
        if (map != null) {
            map.release();
        }
        drawnNanos = 0L;
    }
}
