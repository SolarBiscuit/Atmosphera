package com.solarbiscuit.atmosphera.atmosphera.cloud;

import com.solarbiscuit.atmosphera.atmosphera.Atmosphera;
import com.solarbiscuit.atmosphera.lib.gpu.GlslPrograms;
import com.solarbiscuit.atmosphera.lib.gpu.GpuTimers;
import com.solarbiscuit.atmosphera.lib.gpu.PostProgram;
import com.solarbiscuit.atmosphera.lib.gpu.PostUnits;
import com.solarbiscuit.atmosphera.lib.gpu.RenderTargets;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;

/**
 * The clouds seen from a point, as light for every direction (0.24.0), and the light's own way through them. Both are
 * drawn a strip a frame from one fixed moment and place, and only a finished one is ever shown:
 * <ul>
 *   <li>the sun map: 512² cells over the cloud map, two of them (shown, being drawn), a whole one every second;</li>
 *   <li>the dome: three square maps (two shown and crossfaded, one being drawn), a whole one every quarter of a second.</li>
 * </ul>
 * The work goes by time and not by frames, and never more than twice the share of a frame at 60 fps, so a slow frame gets
 * no slower. Nothing is random and nothing is added up over time. Render thread.
 */
final class CloudDome {
    static final int SUN_SIZE = 512;
    private static final double SUN_SECONDS = 1.0;
    /** Blocks above and below the deck at which the dome shows all directions instead of half of them. */
    private static final float MARGIN = 48f;

    /** What a quality changes: sharpness and work, never a shape. */
    record Quality(int cells, int steps, double seconds, int nearPart, int farPart, int mirror) {
        static final Quality LOW = new Quality(1024, 64, 0.5, 0, 2, 256);
        static final Quality MEDIUM = new Quality(1536, 96, 0.25, 6, 2, 512);
        static final Quality HIGH = new Quality(2048, 128, 0.25, 2, 2, 512);

        /** The same with the player's own choices. {@code often}: 2 draws a dome in half the time. */
        Quality with(boolean close, float often) {
            return new Quality(cells, steps, seconds / often, close ? nearPart : 0, farPart, mirror);
        }

        /** The clouds round the camera are drawn each frame, at the picture's size over {@link #nearPart}. */
        boolean near() {
            return nearPart > 0;
        }
    }

    /**
     * When a strip is due. A strip costs the graphics card 0.05 ms however thin it is (its longest ray sets the time), so at
     * high frame rates it is drawn every second or fourth frame and is wider: 240 fps then pay a quarter of what 60 fps pay.
     */
    static final class Pace {
        /** Seconds between two strips at least: every frame up to 75 fps. */
        static final double LEAST = 1.0 / 75.0;
        /** Seconds of work in a strip at most, two frames at 60 fps: a slow frame is not made slower. */
        static final double MOST = 2.0 / 60.0;
        private double waiting;

        /** Seconds of work to draw now, 0 when it is too early. */
        double take(double passed, boolean atOnce) {
            waiting += passed;
            if (!atOnce && waiting < LEAST) {
                return 0.0;
            }
            double work = Math.max(Math.min(waiting, MOST), 1e-9);
            waiting = 0.0;
            return work;
        }
    }

    /** One moment: where a strip-drawn map is seen from, and the state of the sky it shows. */
    private static final class View {
        RenderTargets.Target target;
        boolean whole;
        double airX;
        double airY;
        double airZ;
        float side;
        /** Where its rays begin: past the near march's ball, or at its middle. */
        float start;
        /** The cloud map's texture pair, mix and key at the moment it was begun. */
        int from;
        int to;
        float mix;
        long key;
        float highest;
        double seconds;
        final float[] light = new float[3];
        final float[] ray = new float[4];
        /** A dome's sun map: the same one from its first strip to its last. */
        View lit;
        double rows;
        int drawn;

        void begin(double x, double y, double z) {
            airX = x;
            airY = y;
            airZ = z;
            from = CloudMap.fromTexture();
            to = CloudMap.toTexture();
            mix = CloudMap.mix();
            key = CloudMap.shown();
            highest = CloudMap.highest();
            seconds = CloudMap.seconds();
            rows = 0.0;
            drawn = 0;
            whole = false;
        }

        /** The cloud map's textures it was begun with still hold the same maps. */
        boolean current() {
            return CloudMap.holds(key);
        }
    }

    private static final PostProgram SUN = new PostProgram(Atmosphera.LOGGER, "Atmosphera cloud sun map", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.MAP + CloudGlsl.DENSITY + CloudGlsl.SUN_DRAW,
            "u_CloudFrom", "u_CloudTo", "u_CloudMap", "u_CloudDeck", "u_CloudShape", "u_CloudDetail", "u_CloudAir", "u_CloudRay")
            .early(CloudPass::wantsPrograms);
    private static final PostProgram DOME = new PostProgram(Atmosphera.LOGGER, "Atmosphera cloud dome", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.MAP + CloudGlsl.DENSITY + CloudGlsl.SUN
            + CloudGlsl.DOME + CloudGlsl.MARCH + CloudGlsl.DOME_DRAW,
            "u_CloudFrom", "u_CloudTo", "u_CloudMap", "u_CloudDeck", "u_CloudShape", "u_CloudDetail", "u_CloudAir", "u_CloudRay",
            "u_CloudSun", "u_CloudLight", "u_Dome")
            .early(CloudPass::wantsPrograms);

    private static final PostProgram FAR = new PostProgram(Atmosphera.LOGGER, "Atmosphera far clouds", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.DOME + CloudGlsl.LOOK + CloudGlsl.READ + CloudGlsl.FAR_DRAW,
            "u_DomeFrom", "u_DomeTo", "u_NearMap", "u_DomeAtFrom", "u_DomeAtTo", "u_DomeMix", "u_CloudLight", "u_InvViewProj",
            "u_CloudSunColor", "u_CloudSkyColor", "u_CloudHaze", "u_Bolt", "u_BoltReach")
            .early(CloudPass::wantsPrograms);
    private static final PostProgram NEAR = new PostProgram(Atmosphera.LOGGER, "Atmosphera near clouds", "Atmosphera clouds",
            () -> GlslPrograms.FULLSCREEN_VERTEX, () -> GlslPrograms.header() + CloudGlsl.MAP + CloudGlsl.DENSITY + CloudGlsl.SUN
            + CloudGlsl.LOOK + CloudGlsl.MARCH + CloudGlsl.NEAR_DRAW,
            "u_CloudFrom", "u_CloudTo", "u_CloudMap", "u_CloudDeck", "u_CloudShape", "u_CloudDetail", "u_CloudAir", "u_CloudRay",
            "u_CloudSun", "u_CloudLight", "u_Depth", "u_InvViewProj", "u_Near", "u_NearCell",
            "u_Glow", "u_CloudSunColor", "u_CloudSkyColor", "u_Bolt", "u_BoltReach")
            .early(CloudPass::wantsPrograms);
    /** Blocks round the camera the dome leaves to the near march, while the deck is closer than that. */
    static final float NEAR_RADIUS = 192f;
    /** Enough for a ray that stays in thin cloud all the way: with 24 it ended there and left holes. */
    private static final int NEAR_STEPS = 32;
    private static RenderTargets.Target near;
    private static RenderTargets.Target far;
    private static final CloudMotion MOTION = new CloudMotion();
    /** Drawing times from a dome's first strip to the middle of its time on show. */
    private static final double SHOWN_AFTER = 2.0;
    private static final float[] AT = new float[4];

    private static final View[] SUNS = {new View(), new View()};
    private static final View[] DOMES = {new View(), new View(), new View()};
    private static View sun;
    private static View from;
    private static View to;
    private static View drawing;
    private static View drawingSun;
    private static long shownNanos;
    private static long lastNanos;
    private static final Pace PACE = new Pace();
    private static int cuts;
    private static long finished;
    private static long suns;
    private static Quality quality = Quality.MEDIUM;
    private static CloudOptions.Shape shape = CloudOptions.Shape.DEFAULT;

    private CloudDome() {
    }

    /** 0.25.16: loads this class at the start, which names its programs for the title screen ({@code PostProgram.early}). */
    static void register() {
    }

    static boolean ready() {
        return from != null;
    }

    /**
     * Draws this frame's strips.
     *
     * @param airX   the camera in air coordinates (x, z) and over the deck's base (y, negative below it)
     * @param light  towards the sun or moon, unit length, never flatter than the caller allows for the clouds
     * @param look   the clouds' height, density and curve
     */
    static void update(double airX, double airY, double airZ, float[] light, Quality wanted, CloudOptions.Shape look) {
        long now = System.nanoTime();
        double since = (now - lastNanos) / 1e9;
        double passed = Math.min(0.1, since);
        lastNanos = now;
        if (cuts != CloudMap.cuts() || !wanted.equals(quality) || !look.equals(shape)) {
            cuts = CloudMap.cuts();
            quality = wanted;
            shape = look;
            cut();
            if (near != null && !quality.near()) {
                near.release();
            }
        }
        if (MOTION.see(airX, airY, airZ, since)) {
            cut(); // teleported: what the domes show was seen from elsewhere
        }
        boolean cold = from == null;
        double work = PACE.take(passed, cold);
        if (work <= 0.0) {
            return;
        }
        double sunShare = cold ? 1.0 : work / SUN_SECONDS;
        double share = cold ? 1.0 : work / quality.seconds;

        if (drawingSun != null && !drawingSun.current()) {
            drawingSun = null;
        }
        // the older sun map may still light the dome being drawn
        if (drawingSun == null && (drawing == null || drawing.lit == sun)) {
            drawingSun = SUNS[0] == sun ? SUNS[1] : SUNS[0];
            drawingSun.begin(airX, airY, airZ);
            System.arraycopy(light, 0, drawingSun.light, 0, 3);
            drawingSun.ray[0] = -light[0] / light[1] * CloudPass.THICKNESS;
            drawingSun.ray[1] = -light[2] / light[1] * CloudPass.THICKNESS;
            drawingSun.ray[2] = CloudPass.THICKNESS / light[1];
        }
        if (drawingSun != null && strip(drawingSun, SUN, "atmosphera_clouds_sun", SUN_SIZE, sunShare)) {
            sun = drawingSun;
            suns++;
            drawingSun = null;
        }
        if (sun == null) {
            return;
        }
        if (drawing != null && !drawing.current()) {
            drawing = null;
        }
        if (drawing == null) {
            for (View view : DOMES) {
                if (view != from && view != to) {
                    drawing = view;
                }
            }
            // aimed at where the camera is in the middle of its time on show
            double later = cold ? 0.0 : SHOWN_AFTER * quality.seconds;
            airX += MOTION.ahead(0, later);
            airY += MOTION.ahead(1, later);
            airZ += MOTION.ahead(2, later);
            drawing.begin(airX, airY, airZ);
            drawing.lit = sun;
            drawing.side = airY < -MARGIN ? 0f : airY > CloudPass.THICKNESS + MARGIN ? 1f : 2f;
            // from a little farther than the ball reaches, so that both domes on show agree with the march when it begins
            drawing.start = quality.near() && airY > -NEAR_RADIUS - 40 && airY < CloudPass.THICKNESS + NEAR_RADIUS + 40 ? NEAR_RADIUS : 0f;
        }
        if (strip(drawing, DOME, "atmosphera_clouds_dome", quality.cells, share)) {
            from = to == null ? drawing : to;
            to = drawing;
            drawing = null;
            shownNanos = now;
            finished++;
        }
    }

    /** Draws the next rows of a map; true when it is whole. */
    private static boolean strip(View view, PostProgram program, String timer, int cells, double share) {
        if (!program.ready()) {
            return false;
        }
        if (view.target == null) {
            view.target = RenderTargets.sized(timer, GL11C.GL_RGBA8, true);
        }
        if (!view.target.ensure(cells, cells)) {
            return false;
        }
        if (program == SUN && view.drawn == 0) {
            // 0.25.2: the map repeats like the clouds it is of; a target of the library ends at its edge, and clouds beyond it had the edge's shade
            CloudPass.repeat(view.target.texture(), true, true);
        }
        view.rows += share * cells;
        int rows = Math.min(cells, (int) Math.ceil(view.rows)) - view.drawn;
        if (rows <= 0) {
            return false;
        }
        view.target.bindWrite();
        GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
        GL11C.glScissor(0, view.drawn, cells, rows);
        com.solarbiscuit.atmosphera.lib.gpu.GlCalls.useProgram(program.id());
        field(program, view);
        if (program == DOME) {
            View sun = view.lit;
            CloudPass.bind(4, sun.target.texture());
            GL20C.glUniform1i(program.u(8), PostUnits.unit(4));
            GL20C.glUniform4f(program.u(7), sun.ray[0], sun.ray[1], sun.ray[2], 0f);
            GL20C.glUniform4f(program.u(9), sun.light[0], sun.light[1], sun.light[2], shape.curve());
            GL20C.glUniform4f(program.u(10), view.side, quality.steps, view.start, (view.side == 2f ? 3.0f : 2.2f) / cells);
        } else {
            GL20C.glUniform4f(program.u(7), view.ray[0], view.ray[1], view.ray[2], 0f);
        }
        GpuTimers.begin(timer);
        GlslPrograms.drawFullscreen();
        GpuTimers.end(timer);
        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        view.drawn += rows;
        view.whole = view.drawn >= cells;
        return view.whole;
    }

    /** The cloud map and the noise as they are for a view's middle and moment (uniforms 0 to 6). */
    private static void field(PostProgram program, View view) {
        CloudPass.bind(0, view.from);
        CloudPass.bind(1, view.to);
        CloudPass.bind3(2, CloudNoise.shapeTexture());
        CloudPass.bind3(3, CloudNoise.detailTexture());
        for (int i = 0; i < 2; i++) {
            GL20C.glUniform1i(program.u(i), PostUnits.unit(i));
            GL20C.glUniform1i(program.u(4 + i), PostUnits.unit(2 + i));
        }
        double size = CloudBuilder.SIZE * (double) CloudBuilder.CELL;
        GL20C.glUniform4f(program.u(2), part(view.airX / size), part(view.airZ / size), view.mix, (float) (1.0 / size));
        GL20C.glUniform4f(program.u(3), (float) -view.airY, CloudPass.THICKNESS, CloudMap.reach(), view.highest);
        GL20C.glUniform4f(program.u(6), part(view.airX / CloudPass.BILLOWS), part((view.airY - CloudPass.CHURN * view.seconds) / CloudPass.BILLOWS),
                part(view.airZ / CloudPass.BILLOWS), shape.density());
    }

    /**
     * Draws the clouds inside the ball round the camera, smaller than the scene; false when there are none to draw (the
     * deck is farther off, or the quality has no near march). The scene's framebuffer has to be bound again afterward.
     */
    static boolean near(double airX, double airY, double airZ, int depth, int width, int height, float[] inverse, float cell, CloudLight light) {
        // the ball round the dome's middle does not reach the deck: from the ground nothing is drawn
        if (to == null || !quality.near() || to.start == 0f || to.airY <= -NEAR_RADIUS || to.airY >= CloudPass.THICKNESS + NEAR_RADIUS || !NEAR.ready()) {
            return false;
        }
        if (near == null) {
            near = RenderTargets.sized("atmosphera_clouds_near", GL11C.GL_RGBA8, true);
        }
        int part = quality.nearPart();
        int w = (width + part - 1) / part;
        int h = (height + part - 1) / part;
        if (!near.ensure(w, h)) {
            return false;
        }
        near.bindWrite();
        com.solarbiscuit.atmosphera.lib.gpu.GlCalls.useProgram(NEAR.id());
        MOMENT.begin(airX, airY, airZ);
        field(NEAR, MOMENT);
        View sun = to.lit;
        CloudPass.bind(4, sun.target.texture());
        CloudPass.bind(5, depth);
        GL20C.glUniform1i(NEAR.u(8), PostUnits.unit(4));
        GL20C.glUniform1i(NEAR.u(10), PostUnits.unit(5));
        GL20C.glUniform4f(NEAR.u(7), sun.ray[0], sun.ray[1], sun.ray[2], 0f);
        GL20C.glUniform4f(NEAR.u(9), sun.light[0], sun.light[1], sun.light[2], shape.curve());
        GL20C.glUniformMatrix4fv(NEAR.u(11), false, inverse);
        // Each dome leaves out the ball round its own middle. Ended between the two by the fade, what the march draws twice for one and not at all
        // for the other cancels out; ended at the newer one's, a layer of cloud was missing in flight (up to 7 blocks at 30 a second).
        double old = 1.0 - fade();
        GL20C.glUniform4f(NEAR.u(12), (float) (airX - to.airX - (from.airX - to.airX) * old), (float) (airY - to.airY - (from.airY - to.airY) * old),
                (float) (airZ - to.airZ - (from.airZ - to.airZ) * old), NEAR_RADIUS);
        GL20C.glUniform2f(NEAR.u(13), NEAR_STEPS, cell * part);
        GL20C.glUniform4f(NEAR.u(14), light.glow[0], light.glow[1], light.glow[2], 0f);
        GL20C.glUniform4fv(NEAR.u(15), light.sun);
        GL20C.glUniform4fv(NEAR.u(16), light.sky);
        CloudPass.bolts(NEAR, 17);
        GpuTimers.begin("atmosphera_clouds_near");
        GlslPrograms.drawFullscreen();
        GpuTimers.end("atmosphera_clouds_near");
        return true;
    }

    /**
     * Draws the far clouds with this frame's light at a part of the picture's size; false when they could not be drawn. The scene's framebuffer
     * has to be bound again afterward.
     *
     * @param under  the deck's base over the camera, -1 above the deck, 0 inside
     */
    static boolean far(double airX, double airY, double airZ, float under, boolean nearDrawn, int width, int height, float[] inverse, CloudLight light,
                       float haze) {
        if (!FAR.ready()) {
            return false;
        }
        if (far == null) {
            far = RenderTargets.sized("atmosphera_clouds_far", GL11C.GL_RGBA8, true);
        }
        int part = quality.farPart();
        if (!far.ensure((width + part - 1) / part, (height + part - 1) / part)) {
            return false;
        }
        far.bindWrite();
        com.solarbiscuit.atmosphera.lib.gpu.GlCalls.useProgram(FAR.id());
        CloudPass.bind(0, from.target.texture());
        CloudPass.bind(1, to.target.texture());
        CloudPass.bind(2, nearDrawn ? near.texture() : 0);
        for (int i = 0; i < 3; i++) {
            GL20C.glUniform1i(FAR.u(i), PostUnits.unit(i));
        }
        place(false, airX, airY, airZ, AT);
        GL20C.glUniform4fv(FAR.u(3), AT);
        place(true, airX, airY, airZ, AT);
        GL20C.glUniform4fv(FAR.u(4), AT);
        GL20C.glUniform4f(FAR.u(5), fade(), nearDrawn ? 1f : 0f, under, CloudMap.reach());
        GL20C.glUniform4f(FAR.u(6), light.glow[0], light.glow[1], light.glow[2], shape.curve());
        GL20C.glUniformMatrix4fv(FAR.u(7), false, inverse);
        GL20C.glUniform4fv(FAR.u(8), light.sun);
        GL20C.glUniform4fv(FAR.u(9), light.sky);
        GL20C.glUniform1f(FAR.u(10), haze);
        CloudPass.bolts(FAR, 11);
        GpuTimers.begin("atmosphera_clouds_far");
        GlslPrograms.drawFullscreen();
        GpuTimers.end("atmosphera_clouds_far");
        return true;
    }

    static int farTexture() {
        return far == null ? 0 : far.texture();
    }

    static int nearTexture() {
        return near == null ? 0 : near.texture();
    }

    private static final View MOMENT = new View();

    /** The fraction: large coordinates are reduced here, in double precision. */
    static float part(double x) {
        return (float) (x - Math.floor(x));
    }

    /** The sun map, or 0. */
    static int sunTexture() {
        return sun == null ? 0 : sun.target.texture();
    }

    /** Sun maps finished since the start: the ground's shadows are made anew with each. */
    static long suns() {
        return suns;
    }

    /** The newest dome lacks the clouds round the camera, which the near march draws. */
    static boolean nearIsOut() {
        return to != null && to.start > 0f;
    }

    static int toTexture() {
        return to.target.texture();
    }

    /** Camera minus a dome's middle, and the dome's side, for the composite. */
    static void place(boolean newer, double airX, double airY, double airZ, float[] out) {
        View view = newer ? to : from;
        out[0] = (float) (airX - view.airX);
        out[1] = (float) (airY - view.airY);
        out[2] = (float) (airZ - view.airZ);
        out[3] = view.side;
    }

    /** How far the crossfade to the newest dome has come. */
    static float fade() {
        return (float) Math.min(1.0, (System.nanoTime() - shownNanos) / 1e9 / quality.seconds);
    }

    /** Seconds of world time since the newest dome's moment, or -1 without one. */
    static double age() {
        return to == null ? -1.0 : CloudMap.seconds() - to.seconds;
    }

    /** Domes finished since the start, for tests. */
    static long drawn() {
        return finished;
    }

    private static void cut() {
        from = to = drawing = drawingSun = sun = null;
    }

    static void releasePrograms() {
        SUN.release();
        DOME.release();
        NEAR.release();
        FAR.release();
    }

    static void releaseTextures() {
        if (near != null) {
            near.release();
        }
        if (far != null) {
            far.release();
        }
        for (View[] views : new View[][] {SUNS, DOMES}) {
            for (View view : views) {
                if (view.target != null) {
                    view.target.release();
                }
            }
        }
        cut();
        MOTION.forget();
    }
}
